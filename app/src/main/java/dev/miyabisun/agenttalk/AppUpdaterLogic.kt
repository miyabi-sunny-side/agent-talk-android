package dev.miyabisun.agenttalk

import org.json.JSONObject
import java.util.Locale

/** Metadata for a published Android APK release fetched from GitHub Releases. */
data class ReleaseInfo(
    val tag: String,
    val version: String,
    val apkName: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val checksumUrl: String?,
    val notes: String,
)

/** Pure, side-effect-free version comparison and GitHub Releases parsing helpers. */
object AppUpdaterLogic {
    private val SEMVER = Regex("""^[vV]?(\d+)\.(\d+)\.(\d+)$""")
    private val SHA256_LINE = Regex("""^([0-9a-fA-F]{64})\s+\*?(.+)$""")

    fun parseSemver(raw: String): Triple<Int, Int, Int>? {
        val m = SEMVER.matchEntire(raw.trim()) ?: return null
        val major = m.groupValues[1].toIntOrNull() ?: return null
        val minor = m.groupValues[2].toIntOrNull() ?: return null
        val patch = m.groupValues[3].toIntOrNull() ?: return null
        return Triple(major, minor, patch)
    }

    fun isNewerVersion(current: String, candidate: String): Boolean {
        val cur = parseSemver(current) ?: return false
        val next = parseSemver(candidate) ?: return false
        if (next.first != cur.first) return next.first > cur.first
        if (next.second != cur.second) return next.second > cur.second
        return next.third > cur.third
    }

    fun parseLatestRelease(json: String): ReleaseInfo? {
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return null
        if (obj.optBoolean("draft", false) || obj.optBoolean("prerelease", false)) return null
        val tag = obj.optString("tag_name", "").trim()
        val parsed = parseSemver(tag) ?: return null
        val version = "${parsed.first}.${parsed.second}.${parsed.third}"

        val assets = obj.optJSONArray("assets") ?: return null
        var apkName: String? = null
        var apkUrl: String? = null
        var apkSize = 0L
        var checksumUrl: String? = null

        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "").trim()
            val url = asset.optString("browser_download_url", "").trim()
            if (name.isEmpty() || url.isEmpty()) continue
            val lower = name.lowercase(Locale.US)
            if (lower.endsWith(".apk") && !lower.contains("unsigned")) {
                if (apkUrl == null) {
                    apkName = name
                    apkUrl = url
                    apkSize = asset.optLong("size", 0L).coerceAtLeast(0L)
                }
            } else if (lower == "sha256sums" || lower == "sha256sums.txt" || lower.endsWith(".sha256")) {
                if (checksumUrl == null) {
                    checksumUrl = url
                }
            }
        }
        val finalApkName = apkName ?: return null
        val finalApkUrl = apkUrl ?: return null
        return ReleaseInfo(
            tag = tag,
            version = version,
            apkName = finalApkName,
            apkUrl = finalApkUrl,
            apkSizeBytes = apkSize,
            checksumUrl = checksumUrl,
            notes = obj.optString("body", "").trim(),
        )
    }

    fun parseChecksumFor(sumsText: String, fileName: String): String? {
        val target = fileName.trim()
        if (target.isEmpty()) return null
        for (rawLine in sumsText.lines()) {
            val match = SHA256_LINE.matchEntire(rawLine.trim()) ?: continue
            val digest = match.groupValues[1].lowercase(Locale.US)
            val listed = match.groupValues[2].trim().substringAfterLast('/')
            if (listed == target) return digest
        }
        return null
    }

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
            safe >= 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
            else -> "$safe B"
        }
    }
}
