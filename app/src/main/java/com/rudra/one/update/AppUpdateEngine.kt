package com.rudra.one.update

import java.net.URI
import java.util.Locale

data class ReleaseInfo(
    val versionName: String,
    val tagName: String,
    val downloadUrl: String,
    val isDirectApk: Boolean,
    val releaseNotes: String,
)

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val release: ReleaseInfo) : UpdateCheckResult
    data object UpToDate : UpdateCheckResult
    data object Skipped : UpdateCheckResult
    data class NoRelease(val message: String) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
)

data class RawRelease(
    val tagName: String,
    val htmlUrl: String,
    val body: String,
    val draft: Boolean,
    val prerelease: Boolean,
    val assets: List<ReleaseAsset>,
)

/**
 * Pure Kotlin decision logic for in-app GitHub Releases update checks.
 */
object AppUpdateEngine {
    const val CHECK_INTERVAL_MS = 6 * 60 * 60_000L
    const val MAX_RELEASE_NOTES_CHARS = 240

    private const val ALLOWED_GITHUB_RELEASE_PREFIX = "/cypher0071/one/releases/"

    private val ALLOWED_HOSTS = setOf(
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

    private val VERSION_PATTERN = Regex("""^[0-9]+(\.[0-9]+)*$""")

    fun normalizeVersion(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val stripped = if (trimmed[0] == 'v' || trimmed[0] == 'V') {
            trimmed.substring(1)
        } else {
            trimmed
        }
        if (!VERSION_PATTERN.matches(stripped)) return null
        if (stripped.split('.').any { it.toIntOrNull() == null }) return null
        return stripped
    }

    fun compareVersions(a: String, b: String): Int? {
        val normA = normalizeVersion(a) ?: return null
        val normB = normalizeVersion(b) ?: return null
        val partsA = normA.split('.').map { it.toInt() }
        val partsB = normB.split('.').map { it.toInt() }
        val maxLen = maxOf(partsA.size, partsB.size)
        for (i in 0 until maxLen) {
            val segA = partsA.getOrElse(i) { 0 }
            val segB = partsB.getOrElse(i) { 0 }
            if (segA != segB) return segA.compareTo(segB)
        }
        return 0
    }

    fun isNewerVersion(candidate: String, current: String): Boolean {
        val cmp = compareVersions(candidate, current) ?: return false
        return cmp > 0
    }

    fun isAllowedUpdateUrl(url: String): Boolean {
        if (url.isEmpty()) return false
        if (url.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return false
        val uri = try {
            URI(url)
        } catch (_: Exception) {
            return false
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme != "https") return false
        if (uri.userInfo != null || uri.rawUserInfo != null) return false
        if (uri.port != -1 && uri.port != 443) return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        if (host !in ALLOWED_HOSTS) return false
        val path = uri.path
        if (path.isNullOrEmpty() || path == "/") return false
        if (host == "github.com") {
            val rawLower = uri.rawPath?.lowercase(Locale.ROOT) ?: return false
            val normLower = uri.normalize().rawPath?.lowercase(Locale.ROOT) ?: return false
            val decodedLower = path.lowercase(Locale.ROOT)
            if (
                !rawLower.startsWith(ALLOWED_GITHUB_RELEASE_PREFIX) ||
                !normLower.startsWith(ALLOWED_GITHUB_RELEASE_PREFIX) ||
                !decodedLower.startsWith(ALLOWED_GITHUB_RELEASE_PREFIX) ||
                decodedLower.contains("/../") ||
                decodedLower.endsWith("/..")
            ) {
                return false
            }
        }
        return true
    }

    fun selectRelease(raw: RawRelease, currentVersion: String): ReleaseInfo? {
        if (raw.draft || raw.prerelease) return null
        val normalizedTag = normalizeVersion(raw.tagName) ?: return null
        if (!isNewerVersion(normalizedTag, currentVersion)) return null

        val validApkAssets = raw.assets.filter { asset ->
            asset.name.trim().lowercase(Locale.ROOT).endsWith(".apk") &&
                isAllowedUpdateUrl(asset.downloadUrl)
        }
        val chosenAsset = validApkAssets.firstOrNull {
            it.name.lowercase(Locale.ROOT).contains("release")
        } ?: validApkAssets.firstOrNull()

        val tag = raw.tagName.trim()
        val notes = cleanReleaseNotes(raw.body)

        if (chosenAsset != null) {
            return ReleaseInfo(
                versionName = normalizedTag,
                tagName = tag,
                downloadUrl = chosenAsset.downloadUrl,
                isDirectApk = true,
                releaseNotes = notes,
            )
        }

        if (!isAllowedUpdateUrl(raw.htmlUrl)) return null
        return ReleaseInfo(
            versionName = normalizedTag,
            tagName = tag,
            downloadUrl = raw.htmlUrl,
            isDirectApk = false,
            releaseNotes = notes,
        )
    }

    fun shouldCheckNow(
        lastCheckAtMs: Long,
        nowMs: Long,
        intervalMs: Long = CHECK_INTERVAL_MS,
        force: Boolean = false,
    ): Boolean {
        if (force || lastCheckAtMs <= 0L || intervalMs <= 0L) return true
        return (nowMs - lastCheckAtMs) !in 0L until intervalMs
    }

    fun shouldShowCached(
        cachedVersion: String,
        currentVersion: String,
        dismissedVersion: String?,
    ): Boolean {
        if (!isNewerVersion(cachedVersion, currentVersion)) return false
        if (dismissedVersion == null) return true
        return compareVersions(cachedVersion, dismissedVersion) != 0
    }

    private fun cleanReleaseNotes(rawBody: String): String {
        val cleaned = rawBody
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .lineSequence()
            .map { line -> line.trim().replace(Regex("""[ \t]+"""), " ") }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .trimEnd()
        if (cleaned.length <= MAX_RELEASE_NOTES_CHARS) return cleaned
        var truncated = cleaned.take(MAX_RELEASE_NOTES_CHARS - 1)
        if (truncated.isNotEmpty() && Character.isHighSurrogate(truncated.last())) {
            truncated = truncated.dropLast(1)
        }
        return truncated.trimEnd() + "…"
    }
}
