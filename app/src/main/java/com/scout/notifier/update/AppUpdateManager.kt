package com.scout.notifier.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.scout.notifier.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class ReleaseUpdateInfo(
    val tagName: String,
    val versionName: String,
    val remoteVersionCode: Int?,
    val releaseTitle: String,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val apkFileName: String,
    val apkSizeBytes: Long,
    val htmlUrl: String,
    val publishedAt: String?
)

data class UpdateCheckResult(
    val currentVersionName: String,
    val currentVersionCode: Int,
    val latestRelease: ReleaseUpdateInfo,
    val isUpdateAvailable: Boolean
)

class AppUpdateManager(
    private val appContext: Context,
    private val httpClient: OkHttpClient = defaultHttpClient()
) {

    suspend fun checkForUpdates(): UpdateCheckResult = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(LATEST_RELEASE_API_URL)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "Scout-Android/${BuildConfig.VERSION_NAME}")
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            val bodyText = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val msg = when (response.code) {
                    404 -> "No published GitHub releases found yet on $GITHUB_OWNER/$GITHUB_REPO."
                    403, 429 -> "GitHub API rate limit reached. Please try again in a few minutes."
                    else -> "GitHub update check failed (HTTP ${response.code})."
                }
                throw IOException(msg)
            }

            val latest = parseLatestReleaseJson(bodyText)
            val isNewer = isRemoteReleaseNewer(
                currentVersionName = BuildConfig.VERSION_NAME,
                currentVersionCode = BuildConfig.VERSION_CODE,
                release = latest
            )

            UpdateCheckResult(
                currentVersionName = cleanVersionString(BuildConfig.VERSION_NAME),
                currentVersionCode = BuildConfig.VERSION_CODE,
                latestRelease = latest,
                isUpdateAvailable = isNewer
            )
        }
    }

    suspend fun downloadUpdateApk(
        release: ReleaseUpdateInfo,
        onProgress: (Int) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val updatesDir = File(appContext.cacheDir, UPDATES_CACHE_DIR).apply {
            if (!exists()) mkdirs()
        }

        // Clean up any stale APK or partial temp files before downloading
        updatesDir.listFiles()?.forEach { existing ->
            runCatching { existing.delete() }
        }

        val tempFile = File(updatesDir, "scout_download.tmp")
        val safeVersion = release.versionName.replace(Regex("[^0-9A-Za-z._-]"), "_")
        val targetFile = File(updatesDir, "Scout-v$safeVersion.apk")

        val request = Request.Builder()
            .url(release.apkDownloadUrl)
            .header("Accept", "application/octet-stream")
            .header("User-Agent", "Scout-Android/${BuildConfig.VERSION_NAME}")
            .get()
            .build()

        onProgress(0)

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Failed to download APK (HTTP ${response.code}).")
            }
            val body = response.body ?: throw IOException("Empty APK download response.")
            val totalBytes = body.contentLength().takeIf { it > 0L }
                ?: release.apkSizeBytes.takeIf { it > 0L }
                ?: -1L

            var downloadedBytes = 0L
            var lastReportedPercent = 0

            body.byteStream().use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloadedBytes += read
                        if (totalBytes > 0L) {
                            val pct = ((downloadedBytes * 100L) / totalBytes)
                                .toInt()
                                .coerceIn(0, 99)
                            if (pct != lastReportedPercent) {
                                lastReportedPercent = pct
                                onProgress(pct)
                            }
                        }
                    }
                    output.flush()
                }
            }
        }

        validateApkArchive(tempFile)

        if (targetFile.exists()) {
            targetFile.delete()
        }
        if (!tempFile.renameTo(targetFile)) {
            tempFile.copyTo(targetFile, overwrite = true)
            tempFile.delete()
        }

        onProgress(100)
        targetFile
    }

    fun canInstallPackages(): Boolean {
        return appContext.packageManager.canRequestPackageInstalls()
    }

    fun openUnknownSourcesSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${appContext.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
    }

    fun launchApkInstaller(apkFile: File) {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            throw IOException("Downloaded APK file is missing. Tap Update to download again.")
        }
        val authority = "${appContext.packageName}.fileprovider"
        val apkUri = FileProvider.getUriForFile(appContext, authority, apkFile)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(installIntent)
    }

    private fun validateApkArchive(file: File) {
        if (!file.exists() || file.length() < MIN_VALID_APK_BYTES) {
            file.delete()
            throw IOException("Downloaded file is incomplete or invalid.")
        }
        val header = ByteArray(4)
        val readCount = FileInputStream(file).use { it.read(header) }
        val isZipHeader = readCount == 4 &&
            header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            header[2] == 0x03.toByte() &&
            header[3] == 0x04.toByte()
        if (!isZipHeader) {
            file.delete()
            throw IOException("Downloaded file is not a valid Android APK package.")
        }
    }

    companion object {
        const val GITHUB_OWNER = "donkeyhigh"
        const val GITHUB_REPO = "NewsScout"
        const val LATEST_RELEASE_API_URL =
            "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
        const val RELEASES_PAGE_URL =
            "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"

        private const val UPDATES_CACHE_DIR = "updates"
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        private const val MIN_VALID_APK_BYTES = 64 * 1024L

        private val jsonParser = Json { ignoreUnknownKeys = true }

        private val EXPLICIT_BUILD_CODE_REGEX = Regex(
            pattern = """(?:\[build:(\d+)]|\(Build\s+(\d+)\)|versionCode\s*[:=]\s*(\d+)|[-_+]b(\d+)(?=\.apk\b|$))""",
            option = RegexOption.IGNORE_CASE
        )

        private fun defaultHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }

        fun parseLatestReleaseJson(rawJson: String): ReleaseUpdateInfo {
            val root = jsonParser.parseToJsonElement(rawJson).jsonObject
            val isDraft = root["draft"]?.jsonPrimitive?.booleanOrNull ?: false
            if (isDraft) {
                throw IOException("Latest GitHub release is still a draft.")
            }

            val tagName = root["tag_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (tagName.isEmpty()) {
                throw IOException("GitHub release is missing tag_name.")
            }

            val releaseName = root["name"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() } ?: tagName
            val releaseNotes = root["body"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val htmlUrl = root["html_url"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() } ?: RELEASES_PAGE_URL
            val publishedAt = root["published_at"]?.jsonPrimitive?.contentOrNull?.trim()

            val assets = root["assets"] as? JsonArray ?: JsonArray(emptyList())
            val apkAsset = assets
                .map { it.jsonObject }
                .firstOrNull { assetObj ->
                    val name = assetObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val url = assetObj["browser_download_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    name.endsWith(".apk", ignoreCase = true) && url.startsWith("https://")
                }
                ?: throw IOException("No .apk file found in latest GitHub release ($tagName).")

            val apkName = apkAsset["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val apkUrl = apkAsset["browser_download_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val apkSize = apkAsset["size"]?.jsonPrimitive?.longOrNull ?: 0L

            val versionName = cleanVersionString(tagName)
            val remoteVersionCode = extractExplicitBuildCode(
                tagName = tagName,
                apkFileName = apkName,
                releaseTitle = releaseName,
                releaseNotes = releaseNotes
            )

            return ReleaseUpdateInfo(
                tagName = tagName,
                versionName = versionName,
                remoteVersionCode = remoteVersionCode,
                releaseTitle = releaseName,
                releaseNotes = releaseNotes,
                apkDownloadUrl = apkUrl,
                apkFileName = apkName,
                apkSizeBytes = apkSize,
                htmlUrl = htmlUrl,
                publishedAt = publishedAt
            )
        }

        fun extractExplicitBuildCode(
            tagName: String,
            apkFileName: String,
            releaseTitle: String,
            releaseNotes: String
        ): Int? {
            val sources = listOf(tagName, apkFileName, releaseTitle, releaseNotes)
            for (source in sources) {
                val match = EXPLICIT_BUILD_CODE_REGEX.find(source) ?: continue
                val digits = match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
                val parsed = digits?.toIntOrNull()
                if (parsed != null && parsed > 0) {
                    return parsed
                }
            }
            return null
        }

        fun isRemoteReleaseNewer(
            currentVersionName: String,
            currentVersionCode: Int,
            release: ReleaseUpdateInfo
        ): Boolean {
            release.remoteVersionCode?.let { remoteCode ->
                return remoteCode > currentVersionCode
            }
            return compareSemanticVersions(release.versionName, currentVersionName) > 0
        }

        fun cleanVersionString(rawVersion: String): String {
            val strippedPrefix = rawVersion.trim().removePrefix("v").removePrefix("V").trim()
            val coreMatch = Regex("""^\d+(?:\.\d+)*""").find(strippedPrefix)
            return coreMatch?.value ?: strippedPrefix.substringBefore('-')
        }

        fun compareSemanticVersions(remoteVersion: String, localVersion: String): Int {
            val remoteParts = cleanVersionString(remoteVersion)
                .split('.')
                .map { it.toIntOrNull() ?: 0 }
            val localParts = cleanVersionString(localVersion)
                .split('.')
                .map { it.toIntOrNull() ?: 0 }
            val maxLen = maxOf(remoteParts.size, localParts.size)
            for (i in 0 until maxLen) {
                val r = remoteParts.getOrElse(i) { 0 }
                val l = localParts.getOrElse(i) { 0 }
                if (r != l) return r.compareTo(l)
            }
            return 0
        }
    }
}
