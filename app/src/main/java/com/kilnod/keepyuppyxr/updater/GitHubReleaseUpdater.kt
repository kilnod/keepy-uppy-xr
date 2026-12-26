package com.kilnod.keepyuppyxr.updater

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class ReleaseUpdateInfo(
    val tagName: String,
    val versionName: String,
    val versionCode: Int,
    val apkDownloadUrl: String,
    val apkAssetName: String,
    val releaseNotes: String
)

/**
 * Checks GitHub Releases for a newer signed APK of Keepy Uppy XR and launches
 * Android's native package installer so the user can update in-place without
 * uninstalling (guaranteed by consistent release keystore + monotonic versionCode).
 */
object GitHubReleaseUpdater {

    /**
     * Deterministic SemVer-to-versionCode mapping matching CI/CD release tags:
     * vMAJOR.MINOR.PATCH -> MAJOR * 10000 + MINOR * 100 + PATCH.
     * Example: v1.0.0 -> 10000, v1.2.3 -> 10203.
     */
    fun parseVersionCodeFromTag(tag: String): Int? {
        val cleaned = tag.trim().removePrefix("v").removePrefix("V").substringBefore("-")
        val parts = cleaned.split(".")
        if (parts.size < 2 || parts.size > 3) return null
        val major = parts[0].toIntOrNull() ?: return null
        val minor = parts[1].toIntOrNull() ?: return null
        val patch = if (parts.size == 3) parts[2].toIntOrNull() ?: return null else 0
        if (major < 0 || minor !in 0..99 || patch !in 0..99) return null
        return major * 10000 + minor * 100 + patch
    }

    fun parseLatestReleaseJson(jsonText: String): ReleaseUpdateInfo? {
        val root = JSONObject(jsonText)
        val tagName = root.optString("tag_name", "").trim()
        if (tagName.isEmpty()) return null
        val versionCode = parseVersionCodeFromTag(tagName) ?: return null
        val versionName = tagName.removePrefix("v").removePrefix("V")
        val body = root.optString("body", "").trim()
        val assets = root.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "")
            val url = asset.optString("browser_download_url", "")
            if (name.endsWith(".apk", ignoreCase = true) && url.startsWith("https://")) {
                return ReleaseUpdateInfo(
                    tagName = tagName,
                    versionName = versionName,
                    versionCode = versionCode,
                    apkDownloadUrl = url,
                    apkAssetName = name,
                    releaseNotes = body
                )
            }
        }
        return null
    }

    suspend fun checkForUpdate(
        githubRepo: String,
        currentVersionCode: Int
    ): Result<ReleaseUpdateInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            val url = URL("https://api.github.com/repos/$githubRepo/releases/latest")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "KeepyUppyXR-Updater")
            }
            try {
                val code = conn.responseCode
                if (code == 404) return@runCatching null
                if (code !in 200..299) {
                    error("GitHub API returned HTTP $code")
                }
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                val latest = parseLatestReleaseJson(text) ?: return@runCatching null
                if (latest.versionCode > currentVersionCode) latest else null
            } finally {
                conn.disconnect()
            }
        }
    }

    suspend fun downloadUpdateApk(
        context: Context,
        release: ReleaseUpdateInfo,
        onProgress: (Float) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            // Clean old cached APKs
            updatesDir.listFiles()?.forEach { it.delete() }
            val safeName = release.apkAssetName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val targetFile = File(updatesDir, safeName)

            val conn = (URL(release.apkDownloadUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "KeepyUppyXR-Updater")
            }
            try {
                if (conn.responseCode !in 200..299) {
                    error("APK download failed with HTTP ${conn.responseCode}")
                }
                val totalBytes = conn.contentLengthLong
                var downloaded = 0L
                conn.inputStream.use { input ->
                    targetFile.outputStream().use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (totalBytes > 0) {
                                onProgress((downloaded.toFloat() / totalBytes).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
                onProgress(1f)
                targetFile
            } finally {
                conn.disconnect()
            }
        }
    }

    fun buildInstallIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
