package com.scout.notifier.rss

import android.content.Context
import com.scout.notifier.data.db.AlertWithWatcher
import com.scout.notifier.data.db.ScoutDatabase
import com.scout.notifier.data.db.WatcherEntity
import com.scout.notifier.data.prefs.AppSettings
import com.scout.notifier.data.prefs.SettingsStore
import java.io.File
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class GistSyncSummary(
    val gistId: String,
    val owner: String,
    val masterRawUrl: String,
    val watcherCount: Int,
    val itemCount: Int,
    val syncedAt: Long
)

/**
 * Generates standard RSS 2.0 feeds and OPML 2.0 feed lists compatible with Beaky News
 * and standard RSS widgets, and optionally syncs AI-verified Scout findings to a private
 * (secret) GitHub Gist with permanent raw HTTPS URLs.
 */
class ScoutRssManager(
    private val appContext: Context,
    private val db: ScoutDatabase,
    private val settingsStore: SettingsStore,
    private val httpClient: OkHttpClient = defaultHttpClient()
) {

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun syncGistFeeds(): GistSyncSummary = withContext(Dispatchers.IO) {
        val token = settingsStore.getGithubGistToken().trim()
        require(token.isNotBlank()) {
            "Add a GitHub Personal Access Token (with 'gist' scope) first."
        }

        val settings = settingsStore.getSnapshot()
        val watchers = db.watcherDao().getAllWatchers()
        val feedAlerts = db.alertDao().getRecentFeedAlertsWithWatcher(limit = 60)
        val now = System.currentTimeMillis()

        val existingMasterUrl = settings.rssGistMasterUrl.takeIf { it.isNotBlank() }
        val masterXml = generateRssXml(
            channelTitle = "Scout — AI Findings",
            channelDescription = "Confirmed AI-filtered updates across your active Scout watches.",
            selfUrl = existingMasterUrl,
            items = feedAlerts,
            prefixWatcherTitle = true,
            generatedAtMillis = now
        )

        val filesMap = LinkedHashMap<String, String>()
        filesMap[MASTER_FEED_FILENAME] = masterXml

        for (watcher in watchers) {
            val watcherItems = feedAlerts.filter { it.alert.watcherId == watcher.id }
            val perWatcherUrl = buildWatcherAiGistUrl(settings, watcher.id)
            val watcherXml = generateRssXml(
                channelTitle = "Scout — ${watcher.title}",
                channelDescription = watcher.summary.ifBlank { watcher.criteria },
                selfUrl = perWatcherUrl,
                items = watcherItems,
                prefixWatcherTitle = false,
                generatedAtMillis = now
            )
            filesMap[watcherFeedFilename(watcher.id)] = watcherXml
        }

        val payload = buildJsonObject {
            put("description", "Scout AI Notifier — Private RSS Feeds for Beaky News")
            put("public", false)
            putJsonObject("files") {
                for ((fileName, content) in filesMap) {
                    putJsonObject(fileName) {
                        put("content", content)
                    }
                }
            }
        }.toString()

        val existingGistId = settings.rssGistId.trim()
        val responseJson = if (existingGistId.isNotBlank()) {
            val patchAttempt = executeGistRequest(
                url = "$GITHUB_API_BASE/gists/$existingGistId",
                method = "PATCH",
                token = token,
                jsonBody = payload
            )
            if (patchAttempt.code == 404) {
                executeGistRequest(
                    url = "$GITHUB_API_BASE/gists",
                    method = "POST",
                    token = token,
                    jsonBody = payload
                ).requireSuccessBody()
            } else {
                patchAttempt.requireSuccessBody()
            }
        } else {
            executeGistRequest(
                url = "$GITHUB_API_BASE/gists",
                method = "POST",
                token = token,
                jsonBody = payload
            ).requireSuccessBody()
        }

        val root = json.parseToJsonElement(responseJson).jsonObject
        val gistId = root["id"]?.jsonPrimitive?.content?.trim().orEmpty()
        check(gistId.isNotBlank()) { "GitHub Gist response did not contain a valid Gist ID." }

        val owner = root["owner"]?.jsonObject?.get("login")?.jsonPrimitive?.content?.trim().orEmpty()
        val rawFromApi = root["files"]
            ?.jsonObject
            ?.get(MASTER_FEED_FILENAME)
            ?.jsonObject
            ?.get("raw_url")
            ?.jsonPrimitive
            ?.content
            ?.trim()
            .orEmpty()

        val permanentMasterUrl = normalizePermanentGistRawUrl(
            owner = owner,
            gistId = gistId,
            fileName = MASTER_FEED_FILENAME,
            fallbackRawUrl = rawFromApi
        )

        settingsStore.saveRssGistMetadata(
            gistId = gistId,
            owner = owner,
            masterRawUrl = permanentMasterUrl,
            syncedAt = now
        )

        GistSyncSummary(
            gistId = gistId,
            owner = owner,
            masterRawUrl = permanentMasterUrl,
            watcherCount = watchers.size,
            itemCount = feedAlerts.size,
            syncedAt = now
        )
    }

    suspend fun syncGistFeedsBestEffort() {
        if (settingsStore.getGithubGistToken().isBlank()) return
        runCatching { syncGistFeeds() }
    }

    suspend fun buildOpmlForCurrentWatchers(): String = withContext(Dispatchers.IO) {
        val settings = settingsStore.getSnapshot()
        val watchers = db.watcherDao().getAllWatchers()
        generateOpmlXml(watchers, settings)
    }

    suspend fun writeOpmlExportFile(): File = withContext(Dispatchers.IO) {
        val xml = buildOpmlForCurrentWatchers()
        val exportDir = File(appContext.cacheDir, "exports").apply { mkdirs() }
        val targetFile = File(exportDir, OPML_EXPORT_FILENAME)
        targetFile.writeText(xml, Charsets.UTF_8)
        targetFile
    }

    private data class HttpOutcome(
        val code: Int,
        val body: String
    ) {
        fun requireSuccessBody(): String {
            if (code in 200..299) return body
            val hint = when (code) {
                401 -> "Invalid GitHub token (401 Unauthorized). Check that your token is active."
                403 -> "GitHub token lacks 'gist' permission or hit rate limit (403 Forbidden)."
                422 -> "GitHub rejected Gist payload (422 Unprocessable Entity)."
                else -> "GitHub Gist sync failed (HTTP $code)."
            }
            throw IllegalStateException(hint)
        }
    }

    private fun executeGistRequest(
        url: String,
        method: String,
        token: String,
        jsonBody: String
    ): HttpOutcome {
        val body = jsonBody.toRequestBody(JSON_MEDIA_TYPE)
        val requestBuilder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "Scout-Android-Notifier")

        val request = when (method) {
            "PATCH" -> requestBuilder.patch(body).build()
            else -> requestBuilder.post(body).build()
        }

        httpClient.newCall(request).execute().use { resp ->
            return HttpOutcome(
                code = resp.code,
                body = resp.body?.string().orEmpty()
            )
        }
    }

    companion object {
        const val MASTER_FEED_FILENAME = "scout-ai-findings.xml"
        const val OPML_EXPORT_FILENAME = "scout-feeds.opml"
        private const val GITHUB_API_BASE = "https://api.github.com"
        private const val FALLBACK_CHANNEL_LINK = "https://github.com/donkeyhigh/NewsScout"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val SHA_RAW_REGEX = Regex("""/raw/[0-9a-fA-F]{7,64}/""")

        private val rfc1123Formatter: DateTimeFormatter =
            DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
                .withZone(ZoneOffset.UTC)

        private val QUERY_STOP_WORDS = setOf(
            "notify", "me", "when", "whenever", "alert", "watch", "track", "tracking",
            "monitor", "monitoring", "confirmed", "confirm", "only", "official", "officially",
            "news", "update", "updates", "about", "for", "the", "and", "with", "that", "this",
            "from", "into", "please", "any", "new", "release", "released", "launches", "launch"
        )

        fun watcherFeedFilename(watcherId: Long): String = "scout-watcher-$watcherId.xml"

        fun normalizePermanentGistRawUrl(
            owner: String,
            gistId: String,
            fileName: String,
            fallbackRawUrl: String = ""
        ): String {
            if (owner.isNotBlank() && gistId.isNotBlank()) {
                return "https://gist.githubusercontent.com/${owner.trim()}/${gistId.trim()}/raw/$fileName"
            }
            if (fallbackRawUrl.isNotBlank()) {
                return fallbackRawUrl.replace(SHA_RAW_REGEX, "/raw/")
            }
            return "https://gist.githubusercontent.com/raw/${gistId.trim()}/$fileName"
        }

        fun buildWatcherAiGistUrl(settings: AppSettings, watcherId: Long): String? {
            val fileName = watcherFeedFilename(watcherId)
            if (settings.rssGistOwner.isNotBlank() && settings.rssGistId.isNotBlank()) {
                return "https://gist.githubusercontent.com/${settings.rssGistOwner}/${settings.rssGistId}/raw/$fileName"
            }
            val master = settings.rssGistMasterUrl.trim()
            if (master.endsWith("/$MASTER_FEED_FILENAME")) {
                return master.removeSuffix(MASTER_FEED_FILENAME) + fileName
            }
            return null
        }

        /**
         * Builds an instant zero-setup standard HTTPS RSS feed URL for any watcher, ready to paste
         * directly into Beaky News or any RSS widget.
         */
        fun buildDirectWatcherRssUrl(watcher: WatcherEntity): String {
            val target = watcher.targetUrl?.trim().orEmpty()
            if (isLikelyDirectRssFeedUrl(target)) {
                return target
            }
            val query = buildWatcherSearchQuery(watcher)
            val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
            return "https://news.google.com/rss/search?q=$encoded&hl=en-US&gl=US&ceid=US:en"
        }

        fun buildBingWatcherRssUrl(watcher: WatcherEntity): String {
            val query = buildWatcherSearchQuery(watcher)
            val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
            return "https://www.bing.com/news/search?q=$encoded&format=rss"
        }

        fun bestWatcherRssUrl(watcher: WatcherEntity, settings: AppSettings): String {
            return buildWatcherAiGistUrl(settings, watcher.id) ?: buildDirectWatcherRssUrl(watcher)
        }

        internal fun isLikelyDirectRssFeedUrl(url: String): Boolean {
            if (!url.startsWith("http://") && !url.startsWith("https://")) return false
            val lower = url.lowercase(Locale.US)
            return lower.endsWith(".xml") ||
                lower.endsWith(".rss") ||
                lower.endsWith(".atom") ||
                lower.contains("/rss") ||
                lower.contains("/feed") ||
                lower.contains("format=rss") ||
                lower.contains("feeds.feedburner.com")
        }

        internal fun buildWatcherSearchQuery(watcher: WatcherEntity): String {
            val baseTitle = watcher.title.trim()
            val extraTokens = watcher.criteria
                .replace(Regex("""https?://\S+"""), " ")
                .split(Regex("""[^A-Za-z0-9+.#-]+"""))
                .map { it.trim() }
                .filter { token ->
                    token.length >= 3 &&
                        token.lowercase(Locale.US) !in QUERY_STOP_WORDS &&
                        !baseTitle.contains(token, ignoreCase = true)
                }
                .distinctBy { it.lowercase(Locale.US) }
                .take(4)

            return buildString {
                append(baseTitle.ifBlank { "News" })
                if (extraTokens.isNotEmpty()) {
                    append(' ')
                    append(extraTokens.joinToString(" "))
                }
            }.trim().take(110)
        }

        fun generateRssXml(
            channelTitle: String,
            channelDescription: String,
            selfUrl: String?,
            items: List<AlertWithWatcher>,
            prefixWatcherTitle: Boolean = true,
            generatedAtMillis: Long = System.currentTimeMillis()
        ): String {
            val safeChannelTitle = sanitizeXmlText(channelTitle).ifBlank { "Scout AI Findings" }
            val safeChannelDesc = sanitizeXmlText(channelDescription).ifBlank {
                "Verified updates from Scout custom AI watchers."
            }
            val buildDate = formatRfc1123(generatedAtMillis)

            return buildString(capacity = 2048 + items.size * 512) {
                append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                append("<rss version=\"2.0\" xmlns:atom=\"http://www.w3.org/2005/Atom\">\n")
                append("  <channel>\n")
                append("    <title>").append(escapeXml(safeChannelTitle)).append("</title>\n")
                append("    <link>").append(escapeXml(FALLBACK_CHANNEL_LINK)).append("</link>\n")
                append("    <description>").append(escapeXml(safeChannelDesc)).append("</description>\n")
                append("    <language>en-us</language>\n")
                append("    <generator>Scout Android AI Notifier</generator>\n")
                append("    <lastBuildDate>").append(buildDate).append("</lastBuildDate>\n")
                if (!selfUrl.isNullOrBlank()) {
                    append("    <atom:link href=\"")
                        .append(escapeXml(selfUrl.trim()))
                        .append("\" rel=\"self\" type=\"application/rss+xml\" />\n")
                }

                if (items.isEmpty()) {
                    append("    <item>\n")
                    append("      <title>")
                        .append(escapeXml("$safeChannelTitle — Connected"))
                        .append("</title>\n")
                    append("      <link>").append(escapeXml(FALLBACK_CHANNEL_LINK)).append("</link>\n")
                    append("      <guid isPermaLink=\"false\">scout-welcome-placeholder</guid>\n")
                    append("      <pubDate>").append(buildDate).append("</pubDate>\n")
                    append("      <description>")
                        .append(
                            escapeXml(
                                "Scout RSS sync is active. Confirmed AI findings will appear here automatically as soon as your watchers detect genuine updates."
                            )
                        )
                        .append("</description>\n")
                    append("    </item>\n")
                } else {
                    for (entry in items) {
                        val alert = entry.alert
                        val displayTitle = if (prefixWatcherTitle && entry.watcherTitle.isNotBlank()) {
                            "[${entry.watcherTitle}] ${alert.title}"
                        } else {
                            alert.title
                        }
                        val validLink = alert.sourceUrl
                            ?.trim()
                            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                            ?: "$FALLBACK_CHANNEL_LINK#finding-${alert.id}"

                        val fullDescription = buildString {
                            append(alert.summary.trim())
                            append("\n\nSource: ")
                            append(alert.sourceName.ifBlank { "Web" })
                            append(" • Watch: ")
                            append(entry.watcherTitle)
                            append(" • Confidence: ")
                            append(alert.confidence.uppercase(Locale.US))
                        }

                        append("    <item>\n")
                        append("      <title>")
                            .append(escapeXml(sanitizeXmlText(displayTitle)))
                            .append("</title>\n")
                        append("      <link>").append(escapeXml(validLink)).append("</link>\n")
                        append("      <guid isPermaLink=\"false\">scout-alert-${alert.id}</guid>\n")
                        append("      <pubDate>").append(formatRfc1123(alert.createdAt)).append("</pubDate>\n")
                        if (entry.watcherTitle.isNotBlank()) {
                            append("      <category>")
                                .append(escapeXml(sanitizeXmlText(entry.watcherTitle)))
                                .append("</category>\n")
                        }
                        append("      <description>")
                            .append(escapeXml(sanitizeXmlText(fullDescription)))
                            .append("</description>\n")
                        append("    </item>\n")
                    }
                }

                append("  </channel>\n")
                append("</rss>\n")
            }
        }

        fun generateOpmlXml(
            watchers: List<WatcherEntity>,
            settings: AppSettings,
            generatedAtMillis: Long = System.currentTimeMillis()
        ): String {
            val buildDate = formatRfc1123(generatedAtMillis)
            val hasGistMaster = settings.rssGistMasterUrl.isNotBlank()

            return buildString {
                append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                append("<opml version=\"2.0\">\n")
                append("  <head>\n")
                append("    <title>Scout Feeds</title>\n")
                append("    <dateCreated>").append(buildDate).append("</dateCreated>\n")
                append("  </head>\n")
                append("  <body>\n")

                if (hasGistMaster) {
                    val masterUrl = escapeXml(settings.rssGistMasterUrl.trim())
                    append("    <outline type=\"rss\" text=\"Scout — All AI Findings\" title=\"Scout — All AI Findings\" xmlUrl=\"")
                        .append(masterUrl)
                        .append("\" htmlUrl=\"")
                        .append(escapeXml(FALLBACK_CHANNEL_LINK))
                        .append("\" />\n")
                }

                for (watcher in watchers) {
                    val feedUrl = bestWatcherRssUrl(watcher, settings)
                    val title = sanitizeXmlText("Scout: ${watcher.title}")
                    val htmlLink = watcher.targetUrl
                        ?.trim()
                        ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                        ?: FALLBACK_CHANNEL_LINK

                    append("    <outline type=\"rss\" text=\"")
                        .append(escapeXml(title))
                        .append("\" title=\"")
                        .append(escapeXml(title))
                        .append("\" xmlUrl=\"")
                        .append(escapeXml(feedUrl))
                        .append("\" htmlUrl=\"")
                        .append(escapeXml(htmlLink))
                        .append("\" />\n")
                }

                append("  </body>\n")
                append("</opml>\n")
            }
        }

        internal fun formatRfc1123(epochMillis: Long): String {
            val safeMillis = if (epochMillis > 0L) epochMillis else System.currentTimeMillis()
            return rfc1123Formatter.format(Instant.ofEpochMilli(safeMillis))
        }

        internal fun sanitizeXmlText(input: String): String {
            if (input.isEmpty()) return ""
            val sb = StringBuilder(input.length)
            for (ch in input) {
                val code = ch.code
                val validXmlChar = code == 0x09 ||
                    code == 0x0A ||
                    code == 0x0D ||
                    (code in 0x20..0xD7FF) ||
                    (code in 0xE000..0xFFFD)
                if (validXmlChar) {
                    sb.append(ch)
                }
            }
            return sb.toString()
        }

        internal fun escapeXml(input: String): String {
            if (input.isEmpty()) return ""
            val sb = StringBuilder(input.length + 16)
            for (ch in input) {
                when (ch) {
                    '&' -> sb.append("&amp;")
                    '<' -> sb.append("&lt;")
                    '>' -> sb.append("&gt;")
                    '"' -> sb.append("&quot;")
                    '\'' -> sb.append("&apos;")
                    else -> sb.append(ch)
                }
            }
            return sb.toString()
        }

        private fun defaultHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .build()
        }
    }
}
