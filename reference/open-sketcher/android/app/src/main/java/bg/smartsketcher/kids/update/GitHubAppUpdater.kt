package bg.smartsketcher.kids.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import bg.smartsketcher.kids.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class ReleaseUpdateInfo(
    val tagName: String,
    val versionName: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val sha256DownloadUrl: String?,
)

/**
 * Pure-Kotlin version, URL allowlist, and release-JSON parser for GitHub Releases self-update.
 * Separated cleanly so all security & semver logic is covered by JVM unit tests.
 */
object GitHubReleaseParser {
    private val SEMVER_REGEX = Regex("""^[vV]?(\d+)\.(\d+)(?:\.(\d+))?(?:-(.+))?$""")
    private val SHA256_REGEX = Regex("""\b([0-9a-fA-F]{64})\b""")

    private val ALLOWED_HOSTS = setOf(
        "api.github.com",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

    data class SemVer(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val isPreRelease: Boolean = false,
    ) : Comparable<SemVer> {
        override fun compareTo(other: SemVer): Int {
            if (major != other.major) return major.compareTo(other.major)
            if (minor != other.minor) return minor.compareTo(other.minor)
            if (patch != other.patch) return patch.compareTo(other.patch)
            // Stable release is newer than a pre-release of the same version
            return when {
                !isPreRelease && other.isPreRelease -> 1
                isPreRelease && !other.isPreRelease -> -1
                else -> 0
            }
        }
    }

    fun parseSemVer(raw: String): SemVer? {
        val m = SEMVER_REGEX.matchEntire(raw.trim()) ?: return null
        val major = m.groupValues[1].toIntOrNull() ?: return null
        val minor = m.groupValues[2].toIntOrNull() ?: return null
        val patch = m.groupValues[3].ifEmpty { "0" }.toIntOrNull() ?: 0
        val pre = m.groupValues[4].isNotEmpty()
        return SemVer(major, minor, patch, pre)
    }

    fun isNewerRelease(remoteTag: String, currentVersion: String): Boolean {
        val remote = parseSemVer(remoteTag) ?: return false
        if (remote.isPreRelease) return false
        val current = parseSemVer(currentVersion) ?: return false
        return remote > current
    }

    fun isTrustedHttpsUrl(urlStr: String): Boolean {
        val parsed = runCatching { URL(urlStr) }.getOrNull() ?: return false
        if (!parsed.protocol.equals("https", ignoreCase = true)) return false
        val host = parsed.host.lowercase()
        return host in ALLOWED_HOSTS || host.endsWith(".githubusercontent.com")
    }

    fun parseSha256Hex(rawText: String): String? =
        SHA256_REGEX.find(rawText)?.groupValues?.get(1)?.lowercase()

    fun parseLatestReleaseJson(rawJson: String): ReleaseUpdateInfo? {
        val root = JSONObject(rawJson)
        if (root.optBoolean("draft", false) || root.optBoolean("prerelease", false)) {
            return null
        }
        val tag = root.optString("tag_name", "").trim()
        if (tag.isEmpty()) return null

        val assets = root.optJSONArray("assets") ?: return null
        var chosenApkName: String? = null
        var chosenApkUrl: String? = null
        var chosenApkSize = 0L
        val shaCandidates = HashMap<String, String>()

        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            val name = a.optString("name", "").trim()
            val dlUrl = a.optString("browser_download_url", "").trim()
            if (name.isEmpty() || !isTrustedHttpsUrl(dlUrl)) continue

            when {
                name.endsWith(".apk", ignoreCase = true) -> {
                    // Prefer signed release APK over any debug APK if multiple exist
                    val isBetter = chosenApkName == null ||
                        (chosenApkName.contains("debug", ignoreCase = true) && !name.contains("debug", ignoreCase = true))
                    if (isBetter) {
                        chosenApkName = name
                        chosenApkUrl = dlUrl
                        chosenApkSize = a.optLong("size", 0L)
                    }
                }
                name.endsWith(".sha256", ignoreCase = true) || name.endsWith(".sha256.txt", ignoreCase = true) -> {
                    shaCandidates[name.lowercase()] = dlUrl
                }
            }
        }

        val apkName = chosenApkName ?: return null
        val apkUrl = chosenApkUrl ?: return null
        val matchedSha = shaCandidates["${apkName.lowercase()}.sha256"]
            ?: shaCandidates["${apkName.lowercase()}.sha256.txt"]
            ?: shaCandidates.values.firstOrNull()

        return ReleaseUpdateInfo(
            tagName = tag,
            versionName = tag.removePrefix("v").removePrefix("V"),
            releaseNotes = root.optString("body", "").trim(),
            htmlUrl = root.optString("html_url", "https://github.com/${BuildConfig.GITHUB_REPO}/releases/latest"),
            apkName = apkName,
            apkDownloadUrl = apkUrl,
            apkSizeBytes = chosenApkSize,
            sha256DownloadUrl = matchedSha,
        )
    }
}

/**
 * Self-updater backed by GitHub Releases (HTTPS-only host allowlist, SHA-256 integrity verification,
 * scoped cache/updates/ storage, FileProvider content URI, and Android 8+ unknown-sources flow).
 */
class GitHubAppUpdater(private val context: Context) {
    private val prefs = context.getSharedPreferences("app_updater_prefs", Context.MODE_PRIVATE)
    private val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }

    enum class InstallOutcome {
        LAUNCHED_INSTALLER,
        NEEDS_UNKNOWN_SOURCES_PERMISSION,
    }

    sealed class CheckResult {
        data class UpdateAvailable(val release: ReleaseUpdateInfo) : CheckResult()
        data class UpToDate(val currentVersion: String) : CheckResult()
        data class NoApkInLatestRelease(val latestTag: String, val htmlUrl: String) : CheckResult()
        data class Error(val message: String) : CheckResult()
    }

    fun shouldRunStartupAutoCheck(nowMs: Long = System.currentTimeMillis()): Boolean {
        val last = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        return (nowMs - last) >= AUTO_CHECK_INTERVAL_MS
    }

    fun getDismissedTag(): String = prefs.getString(KEY_DISMISSED_TAG, "").orEmpty()

    fun dismissTag(tag: String) {
        prefs.edit().putString(KEY_DISMISSED_TAG, tag).apply()
    }

    suspend fun checkForUpdate(
        repo: String = BuildConfig.GITHUB_REPO,
        currentVersion: String = BuildConfig.VERSION_NAME,
    ): CheckResult = withContext(Dispatchers.IO) {
        prefs.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()
        val apiUrl = "https://api.github.com/repos/$repo/releases/latest"
        runCatching {
            val conn = openTrustedGet(apiUrl, accept = "application/vnd.github+json")
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                .orEmpty()
            conn.disconnect()

            if (code == 404) {
                return@withContext CheckResult.UpToDate(currentVersion)
            }
            if (code !in 200..299) {
                return@withContext CheckResult.Error("GitHub API HTTP $code")
            }

            val root = JSONObject(body)
            val tag = root.optString("tag_name", "").trim()
            val htmlUrl = root.optString("html_url", "https://github.com/$repo/releases/latest")
            if (tag.isEmpty() || !GitHubReleaseParser.isNewerRelease(tag, currentVersion)) {
                return@withContext CheckResult.UpToDate(currentVersion)
            }

            val release = GitHubReleaseParser.parseLatestReleaseJson(body)
                ?: return@withContext CheckResult.NoApkInLatestRelease(tag, htmlUrl)

            CheckResult.UpdateAvailable(release)
        }.getOrElse { err ->
            CheckResult.Error(err.message ?: "Update check failed")
        }
    }

    suspend fun downloadAndVerifyApk(
        release: ReleaseUpdateInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(GitHubReleaseParser.isTrustedHttpsUrl(release.apkDownloadUrl)) {
                "Refusing untrusted download URL"
            }
            // Clean previous cached update APKs
            updatesDir.listFiles()?.forEach { runCatching { it.delete() } }

            // 1. Fetch optional SHA-256 digest from the same release before/after download
            val expectedSha256 = release.sha256DownloadUrl?.let { shaUrl ->
                require(GitHubReleaseParser.isTrustedHttpsUrl(shaUrl)) { "Refusing untrusted SHA-256 URL" }
                val shaConn = openTrustedGet(shaUrl)
                val code = shaConn.responseCode
                val text = if (code in 200..299) {
                    shaConn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                } else {
                    ""
                }
                shaConn.disconnect()
                GitHubReleaseParser.parseSha256Hex(text)
            }

            // 2. Download APK following only HTTPS trusted redirects
            val safeFileName = release.apkName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val tmpFile = File(updatesDir, "$safeFileName.part")
            val finalFile = File(updatesDir, safeFileName)

            val conn = openTrustedGet(release.apkDownloadUrl, accept = "application/octet-stream")
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                throw IllegalStateException("APK download failed (HTTP $code)")
            }
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
            var downloaded = 0L
            conn.inputStream.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        downloaded += read
                        onProgress(downloaded, total)
                    }
                }
            }
            conn.disconnect()

            if (downloaded < 100_000L) {
                tmpFile.delete()
                throw IllegalStateException("Downloaded APK is unexpectedly small ($downloaded bytes)")
            }

            // 3. Verify SHA-256 integrity if published alongside the release
            if (expectedSha256 != null) {
                val actualSha256 = computeFileSha256(tmpFile)
                if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
                    tmpFile.delete()
                    throw SecurityException("APK SHA-256 verification failed! Expected $expectedSha256, got $actualSha256")
                }
            }

            if (finalFile.exists()) finalFile.delete()
            check(tmpFile.renameTo(finalFile)) { "Failed to finalize downloaded APK" }
            finalFile
        }
    }

    fun launchInstaller(apkFile: File): InstallOutcome {
        if (!context.packageManager.canRequestPackageInstalls()) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(settingsIntent)
            return InstallOutcome.NEEDS_UNKNOWN_SOURCES_PERMISSION
        }

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        return InstallOutcome.LAUNCHED_INSTALLER
    }

    /** Manually follow up to 5 HTTPS redirects while validating every redirect target host. */
    private fun openTrustedGet(initialUrl: String, accept: String? = null): HttpURLConnection {
        var currentUrl = initialUrl
        for (hop in 0 until 5) {
            require(GitHubReleaseParser.isTrustedHttpsUrl(currentUrl)) {
                "Blocked untrusted redirect host: $currentUrl"
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", "OpenSketcher/${BuildConfig.VERSION_NAME}")
                if (accept != null) setRequestProperty("Accept", accept)
            }
            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                require(!loc.isNullOrBlank()) { "Redirect missing Location header" }
                currentUrl = URL(URL(currentUrl), loc).toString()
                continue
            }
            return conn
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun computeFileSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val KEY_LAST_CHECK_MS = "last_update_check_ms"
        private const val KEY_DISMISSED_TAG = "dismissed_update_tag"
        private const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L // 6 hours
    }
}
