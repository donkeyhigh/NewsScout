package com.scout.notifier.data.gemini

import com.scout.notifier.util.HashUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class WebSearchSnippet(
    val title: String,
    val url: String,
    val sourceName: String,
    val publishedAt: String? = null,
    val snippet: String? = null
)

/**
 * Lightweight, zero-quota live web & news retriever used automatically whenever Google AI Studio's
 * paid `google_search` grounding tool is unavailable or has 0 quota on Free Tier API keys.
 */
class WebSearchRetriever(
    private val httpClient: OkHttpClient = defaultSearchHttpClient()
) {

    suspend fun searchLiveWeb(
        title: String,
        criteria: String,
        preferredUrl: String? = null
    ): List<WebSearchSnippet> = withContext(Dispatchers.IO) {
        val primaryQuery = buildSearchQuery(title, criteria)
        val collected = LinkedHashMap<String, WebSearchSnippet>()

        // 1. Optional direct reference page check if user attached a URL to a news watch
        if (!preferredUrl.isNullOrBlank() &&
            (preferredUrl.startsWith("http://") || preferredUrl.startsWith("https://"))
        ) {
            runCatching { fetchDirectReferencePage(preferredUrl.trim()) }
                .getOrNull()
                ?.forEach { item -> collected.putIfAbsent(itemKey(item), item) }
        }

        // 2. Google News RSS feed (fast, structured timestamps + publisher metadata)
        runCatching { fetchGoogleNewsRss(primaryQuery) }
            .getOrNull()
            ?.forEach { item ->
                if (collected.size < MAX_RESULTS) {
                    collected.putIfAbsent(itemKey(item), item)
                }
            }

        // 3. Bing News RSS feed (catches additional tech, gaming, and blog releases)
        runCatching { fetchBingRss(primaryQuery, newsVertical = true) }
            .getOrNull()
            ?.forEach { item ->
                if (collected.size < MAX_RESULTS) {
                    collected.putIfAbsent(itemKey(item), item)
                }
            }

        // 4. General Web Search (Bing Web RSS + DuckDuckGo HTML for GitHub, Reddit, mods, forums)
        runCatching { fetchBingRss(primaryQuery, newsVertical = false) }
            .getOrNull()
            ?.forEach { item ->
                if (collected.size < MAX_RESULTS) {
                    collected.putIfAbsent(itemKey(item), item)
                }
            }

        if (collected.size < 8) {
            runCatching { fetchDuckDuckGoHtml(primaryQuery) }
                .getOrNull()
                ?.forEach { item ->
                    if (collected.size < MAX_RESULTS) {
                        collected.putIfAbsent(itemKey(item), item)
                    }
                }
        }

        collected.values.take(MAX_RESULTS)
    }

    internal fun buildSearchQuery(title: String, criteria: String): String {
        val cleanTitle = title
            .replace(Regex("(?i)^(watching:|watch:|monitor:|notify me when|alert when)\\s*"), "")
            .trim()
        if (cleanTitle.split(WHITESPACE_REGEX).size >= 4) {
            return cleanTitle.take(110)
        }
        val extraTerms = criteria
            .replace(Regex("[^\\p{L}\\p{N}\\s.+-]"), " ")
            .split(WHITESPACE_REGEX)
            .filter { word ->
                word.length >= 3 && word.lowercase() !in STOP_WORDS &&
                    !cleanTitle.contains(word, ignoreCase = true)
            }
            .take(5)
            .joinToString(" ")
        return "$cleanTitle $extraTerms".trim().take(120)
    }

    private fun fetchGoogleNewsRss(query: String): List<WebSearchSnippet> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://news.google.com/rss/search?q=$encoded&hl=en-US&gl=US&ceid=US:en"
        val xml = executeGetText(url) ?: return emptyList()
        return parseRssItems(xml, defaultSource = "Google News")
    }

    private fun fetchBingRss(query: String, newsVertical: Boolean): List<WebSearchSnippet> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = if (newsVertical) {
            "https://www.bing.com/news/search?q=$encoded&format=rss"
        } else {
            "https://www.bing.com/search?q=$encoded&format=rss"
        }
        val xml = executeGetText(url) ?: return emptyList()
        return parseRssItems(xml, defaultSource = if (newsVertical) "Bing News" else "Web")
    }

    internal fun parseRssItems(xmlText: String, defaultSource: String): List<WebSearchSnippet> {
        if (xmlText.isBlank()) return emptyList()
        val doc = Jsoup.parse(xmlText, "", Parser.xmlParser())
        val results = mutableListOf<WebSearchSnippet>()

        for (item in doc.select("item")) {
            if (results.size >= 10) break
            val rawTitle = cleanText(item.selectFirst("title")?.text().orEmpty())
            val link = item.selectFirst("link")?.text()?.trim()
                ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                ?: continue
            if (rawTitle.length < 4) continue

            val sourceTag = cleanText(
                item.selectFirst("source")?.text()
                    ?: item.selectFirst("News\\:Source")?.text()
                    ?: ""
            )
            // Google News titles often end with " - Publisher"
            val titleDashIdx = rawTitle.lastIndexOf(" - ")
            val cleanedTitle = if (sourceTag.isNotEmpty() && rawTitle.endsWith(" - $sourceTag")) {
                rawTitle.removeSuffix(" - $sourceTag").trim()
            } else if (titleDashIdx > 18 && sourceTag.isEmpty()) {
                rawTitle.substring(0, titleDashIdx).trim()
            } else {
                rawTitle
            }

            val inferredSource = when {
                sourceTag.isNotEmpty() -> sourceTag
                titleDashIdx > 18 -> rawTitle.substring(titleDashIdx + 3).trim()
                else -> HashUtils.extractSourceName(link, defaultSource)
            }

            val pubDate = cleanText(item.selectFirst("pubDate")?.text().orEmpty())
                .takeIf { it.isNotEmpty() }
            val rawDesc = item.selectFirst("description")?.text().orEmpty()
            val plainDesc = cleanText(Jsoup.parse(rawDesc).text())
                .takeIf { it.isNotEmpty() && !it.equals(cleanedTitle, ignoreCase = true) }
                ?.take(240)

            results += WebSearchSnippet(
                title = cleanedTitle.take(180),
                url = link,
                sourceName = inferredSource.take(60),
                publishedAt = pubDate,
                snippet = plainDesc
            )
        }
        return results
    }

    private fun fetchDuckDuckGoHtml(query: String): List<WebSearchSnippet> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val html = executeGetText("https://html.duckduckgo.com/html/?q=$encoded") ?: return emptyList()
        return parseDuckDuckGoHtml(html)
    }

    internal fun parseDuckDuckGoHtml(html: String): List<WebSearchSnippet> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, "https://html.duckduckgo.com")
        val results = mutableListOf<WebSearchSnippet>()

        for (block in doc.select(".result, .web-result")) {
            if (results.size >= 8) break
            val anchor = block.selectFirst("a.result__a") ?: continue
            val title = cleanText(anchor.text())
            if (title.length < 4) continue

            val rawHref = anchor.attr("href").trim()
            val resolvedUrl = unwrapRedirectUrl(rawHref)
                ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                ?: continue
            if (resolvedUrl.contains("duckduckgo.com/y.js")) continue

            val snippet = cleanText(block.selectFirst(".result__snippet")?.text().orEmpty())
                .takeIf { it.isNotEmpty() }
                ?.take(240)

            results += WebSearchSnippet(
                title = title.take(180),
                url = resolvedUrl,
                sourceName = HashUtils.extractSourceName(resolvedUrl, "Web"),
                publishedAt = null,
                snippet = snippet
            )
        }
        return results
    }

    private fun fetchDirectReferencePage(targetUrl: String): List<WebSearchSnippet> {
        val html = executeGetText(targetUrl) ?: return emptyList()
        val doc = Jsoup.parse(html, targetUrl)
        val pageTitle = cleanText(doc.title()).ifEmpty { "Reference Page" }
        val source = HashUtils.extractSourceName(targetUrl, "Reference")

        val items = mutableListOf<WebSearchSnippet>()
        for (heading in doc.select("article h1, article h2, article h3, main h1, main h2, main h3, h1, h2")) {
            if (items.size >= 5) break
            val text = cleanText(heading.text())
            if (text.length < 8 || text.length > 180) continue
            val link = heading.selectFirst("a[href]")?.absUrl("href")
                ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                ?: heading.parent()?.selectFirst("a[href]")?.absUrl("href")
                    ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                ?: targetUrl
            val siblingSnippet = cleanText(heading.parent()?.text().orEmpty())
                .replace(text, "")
                .trim()
                .takeIf { it.isNotEmpty() }
                ?.take(200)
            items += WebSearchSnippet(
                title = text,
                url = link,
                sourceName = source,
                snippet = siblingSnippet
            )
        }

        if (items.isEmpty()) {
            val bodyPreview = cleanText(doc.body()?.text().orEmpty()).take(260)
            if (bodyPreview.isNotEmpty()) {
                items += WebSearchSnippet(
                    title = pageTitle,
                    url = targetUrl,
                    sourceName = source,
                    snippet = bodyPreview
                )
            }
        }
        return items
    }

    private fun unwrapRedirectUrl(rawHref: String): String? {
        if (rawHref.startsWith("http://") || rawHref.startsWith("https://")) {
            val uddgMatch = Regex("[?&]uddg=([^&]+)").find(rawHref)
            if (uddgMatch != null) {
                return runCatching { URLDecoder.decode(uddgMatch.groupValues[1], "UTF-8") }.getOrNull()
            }
            return rawHref
        }
        val uddgMatch = Regex("[?&]uddg=([^&]+)").find(rawHref)
        if (uddgMatch != null) {
            return runCatching { URLDecoder.decode(uddgMatch.groupValues[1], "UTF-8") }.getOrNull()
        }
        return null
    }

    private fun executeGetText(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Mobile Safari/537.36"
            )
            .header("Accept", "application/rss+xml, application/xml, text/xml, text/html;q=0.9, */*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .get()
            .build()

        return httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val bytes = resp.body?.bytes() ?: return@use null
            val cap = bytes.size.coerceAtMost(MAX_DOWNLOAD_BYTES)
            String(bytes, 0, cap, Charsets.UTF_8)
        }
    }

    private fun itemKey(item: WebSearchSnippet): String {
        return HashUtils.computeItemHash(item.url, item.title)
    }

    private fun cleanText(raw: String): String {
        return raw.replace(WHITESPACE_REGEX, " ").trim()
    }

    companion object {
        private const val MAX_RESULTS = 14
        private const val MAX_DOWNLOAD_BYTES = 1024 * 1024 // 1 MB cap
        private val WHITESPACE_REGEX = Regex("\\s+")

        private val STOP_WORDS = setOf(
            "the", "and", "for", "with", "that", "this", "from", "when", "only",
            "confirmed", "official", "notify", "watch", "updates", "update", "news",
            "release", "announced", "announcement", "any", "new", "about", "into"
        )

        fun defaultSearchHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }
    }
}
