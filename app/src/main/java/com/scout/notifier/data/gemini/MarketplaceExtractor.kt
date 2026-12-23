package com.scout.notifier.data.gemini

import com.scout.notifier.util.HashUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.util.concurrent.TimeUnit

data class ExtractedListing(
    val idHash: String,
    val title: String,
    val url: String,
    val price: String? = null,
    val snippet: String? = null
)

data class MarketplaceFetchResult(
    val finalUrl: String,
    val pageTitle: String,
    val listings: List<ExtractedListing>
)

class MarketplaceExtractor(
    private val httpClient: OkHttpClient = defaultHttpClient()
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun fetchAndExtract(targetUrl: String): MarketplaceFetchResult = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(targetUrl.trim())
            .header(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
            )
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Marketplace HTTP ${response.code} when fetching $targetUrl")
            }
            val bodyBytes = response.body?.bytes()
                ?: throw IOException("Empty response body from $targetUrl")

            val cappedHtml = if (bodyBytes.size > MAX_HTML_BYTES) {
                String(bodyBytes, 0, MAX_HTML_BYTES, Charsets.UTF_8)
            } else {
                String(bodyBytes, Charsets.UTF_8)
            }

            val finalUrl = response.request.url.toString()
            val doc = Jsoup.parse(cappedHtml, finalUrl)
            val listings = extractListingsFromDocument(doc, finalUrl)

            MarketplaceFetchResult(
                finalUrl = finalUrl,
                pageTitle = doc.title().trim(),
                listings = listings
            )
        }
    }

    internal fun extractListingsFromDocument(doc: Document, baseUrl: String): List<ExtractedListing> {
        val results = LinkedHashMap<String, ExtractedListing>()

        // 1. Extract structured Schema.org JSON-LD ItemList / Product entries if available
        for (script in doc.select("script[type=application/ld+json]")) {
            val rawJson = script.data().trim()
            if (rawJson.isEmpty()) continue
            runCatching {
                val element = json.parseToJsonElement(rawJson)
                collectJsonLdListings(element, baseUrl, results)
            }
        }

        // 2. Extract card-like DOM containers (classifieds, e-commerce, FINN, eBay, Craigslist, etc.)
        val cardSelectors = listOf(
            "article",
            "[data-testid*=ad]",
            "[data-testid*=listing]",
            "[data-testid*=item]",
            "[data-testid*=result]",
            "li.s-item",
            "li.cl-static-search-result",
            "li.cl-search-result",
            "[class*=listing-card]",
            "[class*=ad-card]",
            "[class*=product-card]",
            "[class*=search-result]",
            "[class*=result-item]"
        )

        for (selector in cardSelectors) {
            val cards = doc.select(selector)
            for (card in cards) {
                if (results.size >= MAX_EXTRACTED_LISTINGS) break
                val extracted = extractFromCard(card, baseUrl) ?: continue
                results.putIfAbsent(extracted.idHash, extracted)
            }
            if (results.size >= MAX_EXTRACTED_LISTINGS) break
        }

        // 3. Fallback: scan distinct item-looking anchor tags if structured cards yielded very few items
        if (results.size < 5) {
            for (anchor in doc.select("main a[href], #main a[href], body a[href]")) {
                if (results.size >= MAX_EXTRACTED_LISTINGS) break
                val href = anchor.absUrl("href").trim()
                if (!isLikelyContentLink(href, baseUrl)) continue
                val title = cleanWhitespace(
                    anchor.selectFirst("h1, h2, h3, h4")?.text()
                        ?: anchor.attr("aria-label").takeIf { it.length >= 8 }
                        ?: anchor.text()
                )
                if (title.length < 6 || title.length > 220) continue
                val parentText = cleanWhitespace(anchor.parent()?.text().orEmpty())
                val price = extractPriceString(parentText)
                val idHash = computeListingHash(href, title)
                results.putIfAbsent(
                    idHash,
                    ExtractedListing(
                        idHash = idHash,
                        title = title,
                        url = href,
                        price = price,
                        snippet = parentText.takeIf { it != title }?.take(200)
                    )
                )
            }
        }

        return results.values.take(MAX_EXTRACTED_LISTINGS)
    }

    private fun extractFromCard(card: Element, baseUrl: String): ExtractedListing? {
        val primaryAnchor = card.select("a[href]")
            .firstOrNull { a ->
                val href = a.absUrl("href")
                isLikelyContentLink(href, baseUrl) &&
                    (a.text().trim().length >= 4 || card.selectFirst("h1, h2, h3, h4") != null)
            } ?: return null

        val url = primaryAnchor.absUrl("href").trim()
        val headingText = card.selectFirst("h1, h2, h3, h4, [class*=title], [data-testid*=title]")?.text()
        val title = cleanWhitespace(
            headingText?.takeIf { it.isNotBlank() }
                ?: primaryAnchor.attr("aria-label").takeIf { it.isNotBlank() }
                ?: primaryAnchor.text()
        )
        if (title.length < 4) return null

        val fullCardText = cleanWhitespace(card.text())
        val priceElementText = card.selectFirst("[class*=price], [data-testid*=price]")?.text()
        val price = cleanWhitespace(priceElementText.orEmpty()).takeIf { it.isNotEmpty() && it.length <= 40 }
            ?: extractPriceString(fullCardText)

        val snippet = fullCardText
            .replace(title, "")
            .trim()
            .takeIf { it.isNotEmpty() }
            ?.take(220)

        val idHash = computeListingHash(url, title)
        return ExtractedListing(
            idHash = idHash,
            title = title.take(180),
            url = url,
            price = price,
            snippet = snippet
        )
    }

    private fun collectJsonLdListings(
        element: JsonElement,
        baseUrl: String,
        sink: LinkedHashMap<String, ExtractedListing>
    ) {
        if (sink.size >= MAX_EXTRACTED_LISTINGS) return
        when (element) {
            is JsonArray -> element.forEach { collectJsonLdListings(it, baseUrl, sink) }
            is JsonObject -> {
                val type = element["@type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (type.equals("ItemList", ignoreCase = true)) {
                    val items = element["itemListElement"]
                    if (items != null) collectJsonLdListings(items, baseUrl, sink)
                } else if (type.equals("ListItem", ignoreCase = true)) {
                    val inner = element["item"]
                    if (inner is JsonObject) {
                        collectJsonLdListings(inner, baseUrl, sink)
                    } else {
                        extractProductObject(element, baseUrl)?.let { sink.putIfAbsent(it.idHash, it) }
                    }
                } else if (
                    type.equals("Product", ignoreCase = true) ||
                    type.equals("Offer", ignoreCase = true) ||
                    (element.containsKey("name") && element.containsKey("url"))
                ) {
                    extractProductObject(element, baseUrl)?.let { sink.putIfAbsent(it.idHash, it) }
                }
                element["@graph"]?.let { collectJsonLdListings(it, baseUrl, sink) }
            }
            else -> Unit
        }
    }

    private fun extractProductObject(obj: JsonObject, baseUrl: String): ExtractedListing? {
        val name = cleanWhitespace(obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty())
        val rawUrl = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (name.length < 3 || rawUrl.isEmpty()) return null
        val resolvedUrl = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) {
            rawUrl
        } else {
            runCatching { java.net.URI(baseUrl).resolve(rawUrl).toString() }.getOrDefault(rawUrl)
        }

        val offers = obj["offers"] as? JsonObject
        val priceVal = offers?.get("price")?.jsonPrimitive?.contentOrNull
            ?: obj["price"]?.jsonPrimitive?.contentOrNull
        val currency = offers?.get("priceCurrency")?.jsonPrimitive?.contentOrNull
            ?: obj["priceCurrency"]?.jsonPrimitive?.contentOrNull
        val priceText = when {
            !priceVal.isNullOrBlank() && !currency.isNullOrBlank() -> "$priceVal $currency"
            !priceVal.isNullOrBlank() -> priceVal
            else -> null
        }
        val desc = cleanWhitespace(obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty())
            .takeIf { it.isNotEmpty() }
            ?.take(200)

        val idHash = computeListingHash(resolvedUrl, name)
        return ExtractedListing(
            idHash = idHash,
            title = name.take(180),
            url = resolvedUrl,
            price = priceText,
            snippet = desc
        )
    }

    private fun computeListingHash(url: String, title: String): String {
        val explicitIdMatch = EXPLICIT_ID_REGEX.find(url)
        if (explicitIdMatch != null) {
            val host = HashUtils.extractSourceName(url, "site")
            return HashUtils.sha256Short("$host:${explicitIdMatch.groupValues[1]}")
        }
        return HashUtils.computeItemHash(url, title)
    }

    private fun isLikelyContentLink(href: String, baseUrl: String): Boolean {
        if (!href.startsWith("http://") && !href.startsWith("https://")) return false
        if (href == baseUrl || href.startsWith("$baseUrl#")) return false
        val lower = href.lowercase()
        val excludedTokens = listOf(
            "/login", "/signin", "/signup", "/register", "/privacy", "/terms",
            "/help", "/contact", "/cookies", "javascript:", "mailto:"
        )
        return excludedTokens.none { lower.contains(it) }
    }

    private fun extractPriceString(text: String): String? {
        if (text.isBlank()) return null
        return PRICE_REGEX.find(text)?.value?.trim()?.take(36)
    }

    private fun cleanWhitespace(raw: String): String {
        return raw.replace(WHITESPACE_REGEX, " ").trim()
    }

    companion object {
        private const val MAX_HTML_BYTES = 2 * 1024 * 1024 // 2 MB cap
        private const val MAX_EXTRACTED_LISTINGS = 60

        private val WHITESPACE_REGEX = Regex("\\s+")
        private val EXPLICIT_ID_REGEX = Regex(
            "(?:finnkode=|/itm/|/item/|/ad/|/ads/|/listings?/|/p/|id=)([A-Za-z0-9_-]{5,24})",
            RegexOption.IGNORE_CASE
        )
        private val PRICE_REGEX = Regex(
            "(?:(?:USD|EUR|GBP|NOK|SEK|DKK|CAD|AUD|\\$|€|£|kr\\.?)[\\s\\u00A0]*\\d[\\d\\s\\u00A0.,]{0,14}|\\d[\\d\\s\\u00A0.,]{1,14}[\\s\\u00A0]*(?:kr\\.?|NOK|SEK|DKK|USD|EUR|GBP|\\$|€|£))",
            RegexOption.IGNORE_CASE
        )

        fun defaultHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }
    }
}
