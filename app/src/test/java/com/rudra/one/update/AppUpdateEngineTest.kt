package com.rudra.one.update

import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppUpdateEngineTest {

    private val apkUrl = "https://github.com/Cypher0071/one/releases/download/v1.0.40/One-1.0.40-release.apk"
    private val releasePageUrl = "https://github.com/Cypher0071/one/releases/tag/v1.0.40"

    @Test
    fun normalizeVersion_acceptsValidVersions() {
        assertEquals("1.0.40", AppUpdateEngine.normalizeVersion("1.0.40"))
        assertEquals("1.0.40", AppUpdateEngine.normalizeVersion("v1.0.40"))
        assertEquals("1.0.40", AppUpdateEngine.normalizeVersion("V1.0.40"))
        assertEquals("1.0.40", AppUpdateEngine.normalizeVersion("  v1.0.40 \t\n"))
        assertEquals("1.2", AppUpdateEngine.normalizeVersion("1.2"))
        assertEquals("1.0.40.1", AppUpdateEngine.normalizeVersion("v1.0.40.1"))
        assertEquals("0.0.1", AppUpdateEngine.normalizeVersion("0.0.1"))
        assertEquals("1", AppUpdateEngine.normalizeVersion("1"))
    }

    @Test
    fun normalizeVersion_rejectsInvalidVersions() {
        val invalid = listOf(
            "",
            "   ",
            "v",
            "V",
            "vv1.0.40",
            "v 1.0.40",
            "nightly",
            "1.0.40-beta",
            "1.0.40-rc.1",
            "1.0.40+build.1",
            "1..0",
            ".1.0",
            "1.0.",
            "1.0.a",
            "1.-2.3",
            "1.99999999999999999.0",
            "1.0 2",
            "١.٢.٣",
        )
        for (raw in invalid) {
            assertNull(AppUpdateEngine.normalizeVersion(raw), "Expected '$raw' to be rejected")
        }
    }

    @Test
    fun compareVersions_comparesNumericallyWithZeroPadding() {
        assertEquals(0, AppUpdateEngine.compareVersions("1.0.0", "1.0"))
        assertEquals(0, AppUpdateEngine.compareVersions("1.0", "1.0.0.0"))
        assertEquals(0, AppUpdateEngine.compareVersions("v1.0.39", "1.0.39"))
        assertTrue(AppUpdateEngine.compareVersions("1.0.10", "1.0.9")!! > 0)
        assertTrue(AppUpdateEngine.compareVersions("1.0.40", "1.0.39")!! > 0)
        assertTrue(AppUpdateEngine.compareVersions("1.0.39", "1.0.40")!! < 0)
        assertTrue(AppUpdateEngine.compareVersions("2.0", "1.99.99")!! > 0)
        assertTrue(AppUpdateEngine.compareVersions("1.0.0.1", "1.0")!! > 0)
        assertNull(AppUpdateEngine.compareVersions("1.0.40-beta", "1.0.39"))
        assertNull(AppUpdateEngine.compareVersions("1.0.40", "invalid"))
        assertNull(AppUpdateEngine.compareVersions("", "1.0"))
    }

    @Test
    fun isNewerVersion_handlesValidAndInvalidInputs() {
        assertTrue(AppUpdateEngine.isNewerVersion("1.0.40", "1.0.39"))
        assertTrue(AppUpdateEngine.isNewerVersion("v1.0.40", "1.0.39"))
        assertFalse(AppUpdateEngine.isNewerVersion("1.0.39", "1.0.39"))
        assertFalse(AppUpdateEngine.isNewerVersion("1.0.0", "1.0"))
        assertFalse(AppUpdateEngine.isNewerVersion("1.0.38", "1.0.39"))
        assertFalse(AppUpdateEngine.isNewerVersion("nightly", "1.0.39"))
        assertFalse(AppUpdateEngine.isNewerVersion("1.0.40", "bad"))
    }

    @Test
    fun isAllowedUpdateUrl_acceptsOnlyHttpsAllowedGitHubHostsWithPath() {
        val allowed = listOf(
            apkUrl,
            releasePageUrl,
            "https://GITHUB.COM/Cypher0071/one/releases/tag/v1.0.40",
            "https://objects.githubusercontent.com/github-production-release-asset-2e65be/123?X-Amz-Signature=abc",
            "https://release-assets.githubusercontent.com/github-production-release-asset/123?sp=r",
            "https://github.com:443/Cypher0071/one/releases/tag/v1.0.40",
        )
        for (url in allowed) {
            assertTrue(AppUpdateEngine.isAllowedUpdateUrl(url), "Expected allowed URL: $url")
        }

        val rejected = listOf(
            "",
            "http://github.com/Cypher0071/one/releases/download/v1.0.40/One.apk",
            "https://github.com.evil.com/Cypher0071/one/One.apk",
            "https://evil-github.com/Cypher0071/one/One.apk",
            "https://sub.github.com/Cypher0071/one/One.apk",
            "https://github.com./Cypher0071/one/releases/tag/v1.0.40",
            "https://evil.githubusercontent.com/One.apk",
            "https://github.com@evil.com/One.apk",
            "https://user:pass@github.com/One.apk",
            "https://@github.com/One.apk",
            "https://github.com:8443/Cypher0071/one/releases/tag/v1.0.40",
            "https://github.com",
            "https://github.com/",
            "https://github.com/Cypher0071/one/One.apk\n",
            " https://github.com/Cypher0071/one/One.apk",
            "https://github.com/Cypher0071/one/One apk.apk",
            "https://evil.com\\@github.com/One.apk",
            "javascript:alert(1)",
            "file:///sdcard/Download/One.apk",
        )
        for (url in rejected) {
            assertFalse(AppUpdateEngine.isAllowedUpdateUrl(url), "Expected rejected URL: $url")
        }
    }

    @Test
    fun isAllowedUpdateUrl_scopesGithubComPathsToRepoReleases() {
        val allowed = listOf(
            "https://github.com/Cypher0071/one/releases/download/v1.0.40/One.apk",
            "https://github.com/cypher0071/one/releases/tag/v1.0.40",
            "https://GITHUB.COM/Cypher0071/ONE/RELEASES/latest",
        )
        for (url in allowed) {
            assertTrue(AppUpdateEngine.isAllowedUpdateUrl(url), "Expected allowed repo URL: $url")
        }

        val rejected = listOf(
            "https://github.com/other/repo/releases/download/v1.0.40/One.apk",
            "https://github.com/Cypher0071/other/releases/tag/v1.0.40",
            "https://github.com/Cypher0071/one/issues/1",
            "https://github.com/Cypher0071/one/releases/../../other/repo/releases/tag/v1.0.40",
            "https://github.com/Cypher0071/one/releases/%2e%2e/%2e%2e/other/repo/releases/tag/v1.0.40",
        )
        for (url in rejected) {
            assertFalse(AppUpdateEngine.isAllowedUpdateUrl(url), "Expected rejected repo URL: $url")
        }
    }

    @Test
    fun selectRelease_filtersDraftPrereleaseInvalidAndNonNewer() {
        val base = RawRelease(
            tagName = "v1.0.40",
            htmlUrl = releasePageUrl,
            body = "Bug fixes",
            draft = false,
            prerelease = false,
            assets = listOf(ReleaseAsset("One-1.0.40.apk", apkUrl)),
        )
        assertNull(AppUpdateEngine.selectRelease(base.copy(draft = true), "1.0.39"))
        assertNull(AppUpdateEngine.selectRelease(base.copy(prerelease = true), "1.0.39"))
        assertNull(AppUpdateEngine.selectRelease(base.copy(tagName = "v1.0.40-beta"), "1.0.39"))
        assertNull(AppUpdateEngine.selectRelease(base.copy(tagName = "nightly"), "1.0.39"))
        assertNull(AppUpdateEngine.selectRelease(base, "1.0.40"))
        assertNull(AppUpdateEngine.selectRelease(base, "1.0.41"))
    }

    @Test
    fun selectRelease_prefersReleaseApkAndValidUrls() {
        val debugUrl = "https://github.com/Cypher0071/one/releases/download/v1.0.40/One-debug.apk"
        val badUrl = "https://evil.example.com/One-release.apk"
        val releaseUrl = "https://objects.githubusercontent.com/assets/One-1.0.40-release.apk?sig=1"

        val selected = AppUpdateEngine.selectRelease(
            RawRelease(
                tagName = "v1.0.40",
                htmlUrl = releasePageUrl,
                body = "Notes",
                draft = false,
                prerelease = false,
                assets = listOf(
                    ReleaseAsset("One-release.apk", badUrl),
                    ReleaseAsset("One-debug.apk", debugUrl),
                    ReleaseAsset("One-1.0.40-RELEASE.APK", releaseUrl),
                ),
            ),
            currentVersion = "1.0.39",
        )
        assertNotNull(selected)
        assertEquals("1.0.40", selected.versionName)
        assertEquals("v1.0.40", selected.tagName)
        assertEquals(releaseUrl, selected.downloadUrl)
        assertTrue(selected.isDirectApk)
    }

    @Test
    fun selectRelease_fallsBackToFirstValidApkOrReleasePage() {
        val firstValidUrl = "https://release-assets.githubusercontent.com/assets/One-1.0.40.apk?sp=r"
        val withFirstApk = AppUpdateEngine.selectRelease(
            RawRelease(
                tagName = "v1.0.40",
                htmlUrl = releasePageUrl,
                body = "",
                draft = false,
                prerelease = false,
                assets = listOf(
                    ReleaseAsset("One-1.0.40.apk.sha256", "https://github.com/Cypher0071/one/releases/download/v1.0.40/One-1.0.40.apk.sha256"),
                    ReleaseAsset("One-1.0.40.apk", firstValidUrl),
                ),
            ),
            currentVersion = "1.0.39",
        )
        assertNotNull(withFirstApk)
        assertEquals(firstValidUrl, withFirstApk.downloadUrl)
        assertTrue(withFirstApk.isDirectApk)

        val fallbackPage = AppUpdateEngine.selectRelease(
            RawRelease(
                tagName = "v1.0.40",
                htmlUrl = releasePageUrl,
                body = "See page",
                draft = false,
                prerelease = false,
                assets = listOf(
                    ReleaseAsset("One-1.0.40.apk", "https://evil.example.com/One.apk"),
                ),
            ),
            currentVersion = "1.0.39",
        )
        assertNotNull(fallbackPage)
        assertEquals(releasePageUrl, fallbackPage.downloadUrl)
        assertFalse(fallbackPage.isDirectApk)

        val noValidUrls = AppUpdateEngine.selectRelease(
            RawRelease(
                tagName = "v1.0.40",
                htmlUrl = "https://evil.example.com/release",
                body = "See page",
                draft = false,
                prerelease = false,
                assets = listOf(
                    ReleaseAsset("One-1.0.40.apk", "http://github.com/Cypher0071/one/One.apk"),
                ),
            ),
            currentVersion = "1.0.39",
        )
        assertNull(noValidUrls)
    }

    @Test
    fun selectRelease_cleansAndTruncatesReleaseNotes() {
        val longBody = "  First   line\r\n\r\n" + "Detail word ".repeat(30)
        val selected = AppUpdateEngine.selectRelease(
            RawRelease(
                tagName = "v1.0.40",
                htmlUrl = releasePageUrl,
                body = longBody,
                draft = false,
                prerelease = false,
                assets = listOf(ReleaseAsset("One-release.apk", apkUrl)),
            ),
            currentVersion = "1.0.39",
        )
        assertNotNull(selected)
        assertTrue(selected.releaseNotes.length <= AppUpdateEngine.MAX_RELEASE_NOTES_CHARS)
        assertTrue(selected.releaseNotes.endsWith("…"))
        assertFalse(selected.releaseNotes.contains("\r"))
        assertFalse(selected.releaseNotes.contains("\n\n"))
        assertFalse(selected.releaseNotes.removeSuffix("…").last().isWhitespace())

        val blankNotes = AppUpdateEngine.selectRelease(
            RawRelease(
                tagName = "v1.0.40",
                htmlUrl = releasePageUrl,
                body = "  \r\n\t  ",
                draft = false,
                prerelease = false,
                assets = listOf(ReleaseAsset("One-release.apk", apkUrl)),
            ),
            currentVersion = "1.0.39",
        )
        assertNotNull(blankNotes)
        assertEquals("", blankNotes.releaseNotes)
    }

    @Test
    fun selectRelease_doesNotSplitUtf16SurrogatePairWhenTruncatingNotes() {
        val boundaryEmojiBody = "a".repeat(AppUpdateEngine.MAX_RELEASE_NOTES_CHARS - 2) + "\uD83D\uDE80!"
        val selected = AppUpdateEngine.selectRelease(
            RawRelease(
                tagName = "v1.0.40",
                htmlUrl = releasePageUrl,
                body = boundaryEmojiBody,
                draft = false,
                prerelease = false,
                assets = listOf(ReleaseAsset("One-release.apk", apkUrl)),
            ),
            currentVersion = "1.0.39",
        )
        assertNotNull(selected)
        assertEquals("a".repeat(AppUpdateEngine.MAX_RELEASE_NOTES_CHARS - 2) + "…", selected.releaseNotes)
        assertFalse(selected.releaseNotes.any { it.isHighSurrogate() || it.isLowSurrogate() })
    }

    @Test
    fun shouldCheckNow_handlesForceCooldownAndClockRollback() {
        val interval = AppUpdateEngine.CHECK_INTERVAL_MS
        assertTrue(AppUpdateEngine.shouldCheckNow(lastCheckAtMs = 0L, nowMs = 1_000L, intervalMs = interval))
        assertTrue(AppUpdateEngine.shouldCheckNow(lastCheckAtMs = -5L, nowMs = 1_000L, intervalMs = interval))
        assertTrue(AppUpdateEngine.shouldCheckNow(lastCheckAtMs = 10_000L, nowMs = 10_001L, intervalMs = interval, force = true))
        assertFalse(AppUpdateEngine.shouldCheckNow(lastCheckAtMs = 10_000L, nowMs = 10_000L, intervalMs = interval))
        assertFalse(AppUpdateEngine.shouldCheckNow(lastCheckAtMs = 10_000L, nowMs = 10_000L + interval - 1, intervalMs = interval))
        assertTrue(AppUpdateEngine.shouldCheckNow(lastCheckAtMs = 10_000L, nowMs = 10_000L + interval, intervalMs = interval))
        assertTrue(AppUpdateEngine.shouldCheckNow(lastCheckAtMs = 10_000L, nowMs = 9_999L, intervalMs = interval))
        assertTrue(AppUpdateEngine.shouldCheckNow(lastCheckAtMs = 10_000L, nowMs = 10_001L, intervalMs = 0L))
    }

    @Test
    fun shouldShowCached_respectsDismissalAndVersionChanges() {
        assertTrue(AppUpdateEngine.shouldShowCached("1.0.40", "1.0.39", null))
        assertFalse(AppUpdateEngine.shouldShowCached("1.0.40", "1.0.39", "1.0.40"))
        assertFalse(AppUpdateEngine.shouldShowCached("1.0.40", "1.0.39", "v1.0.40"))
        assertFalse(AppUpdateEngine.shouldShowCached("1.0.40", "1.0.39", "1.0.40.0"))
        assertFalse(AppUpdateEngine.shouldShowCached("1.0.40", "1.0.39", "1.00.40"))
        assertTrue(AppUpdateEngine.shouldShowCached("1.0.40", "1.0.39", "invalid"))
        assertTrue(AppUpdateEngine.shouldShowCached("1.0.41", "1.0.39", "1.0.40"))
        assertFalse(AppUpdateEngine.shouldShowCached("1.0.40", "1.0.40", null))
        assertFalse(AppUpdateEngine.shouldShowCached("1.0.39", "1.0.40", null))
        assertFalse(AppUpdateEngine.shouldShowCached("invalid", "1.0.39", null))
    }

    @Test
    fun manifestDoesNotRequestInstallPackagesPermission() {
        val manifest = File("src/main/AndroidManifest.xml").let {
            if (it.exists()) it else File("app/src/main/AndroidManifest.xml")
        }
        assertTrue(manifest.exists(), "AndroidManifest.xml must exist at ${manifest.path}")
        assertFalse(
            manifest.readText().contains("REQUEST_INSTALL_PACKAGES"),
            "Option B must not declare REQUEST_INSTALL_PACKAGES permission",
        )
    }
}
