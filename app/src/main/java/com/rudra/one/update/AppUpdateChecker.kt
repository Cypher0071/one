package com.rudra.one.update

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.edit
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

object AppUpdateChecker {
    const val REPO = "Cypher0071/one"
    const val CHECK_INTERVAL_MS = AppUpdateEngine.CHECK_INTERVAL_MS

    private const val PREFS_NAME = "app_updates"
    private const val LATEST_RELEASE_URL = "https://api.github.com/repos/$REPO/releases/latest"
    private const val CONNECT_TIMEOUT_MS = 4000
    private const val READ_TIMEOUT_MS = 4000
    private const val MAX_RESPONSE_BYTES = 256 * 1024

    private const val KEY_LAST_CHECK_AT = "last_check_at"
    private const val KEY_CACHED_VERSION = "cached_version"
    private const val KEY_CACHED_TAG = "cached_tag"
    private const val KEY_CACHED_URL = "cached_url"
    private const val KEY_CACHED_IS_DIRECT_APK = "cached_is_direct_apk"
    private const val KEY_CACHED_NOTES = "cached_notes"
    private const val KEY_DISMISSED_VERSION = "dismissed_version"

    fun currentVersionName(context: Context): String {
        val appContext = context.applicationContext ?: context
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.getPackageInfo(
                    appContext.packageName,
                    PackageManager.PackageInfoFlags.of(0L),
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            }
            info.versionName?.takeIf { it.isNotBlank() } ?: "0.0.0"
        } catch (_: Exception) {
            "0.0.0"
        }
    }

    fun cachedAvailableUpdate(context: Context): ReleaseInfo? {
        val appContext = context.applicationContext ?: context
        val p = prefs(appContext)
        val cachedVersion = p.getString(KEY_CACHED_VERSION, null)
        val cachedTag = p.getString(KEY_CACHED_TAG, null)
        val cachedUrl = p.getString(KEY_CACHED_URL, null)
        if (cachedVersion.isNullOrBlank() || cachedTag.isNullOrBlank() || cachedUrl.isNullOrBlank()) {
            return null
        }

        val currentVersion = currentVersionName(appContext)
        val normalizedVersion = AppUpdateEngine.normalizeVersion(cachedVersion)
        if (
            normalizedVersion == null ||
            !AppUpdateEngine.isNewerVersion(normalizedVersion, currentVersion) ||
            !AppUpdateEngine.isAllowedUpdateUrl(cachedUrl)
        ) {
            clearCachedRelease(p)
            return null
        }

        val dismissedVersion = p.getString(KEY_DISMISSED_VERSION, null)
        if (!AppUpdateEngine.shouldShowCached(normalizedVersion, currentVersion, dismissedVersion)) {
            return null
        }

        return ReleaseInfo(
            versionName = normalizedVersion,
            tagName = cachedTag,
            downloadUrl = cachedUrl,
            isDirectApk = p.getBoolean(KEY_CACHED_IS_DIRECT_APK, false),
            releaseNotes = p.getString(KEY_CACHED_NOTES, "") ?: "",
        )
    }

    fun dismissUpdate(context: Context, versionName: String) {
        val normalized = AppUpdateEngine.normalizeVersion(versionName) ?: return
        prefs(context).edit {
            putString(KEY_DISMISSED_VERSION, normalized)
        }
    }

    suspend fun checkForUpdate(context: Context, force: Boolean = false): UpdateCheckResult {
        val appContext = context.applicationContext ?: context
        return withContext(Dispatchers.IO) {
            val p = prefs(appContext)
            val nowMs = System.currentTimeMillis()
            val lastCheckAtMs = p.getLong(KEY_LAST_CHECK_AT, 0L)
            if (!AppUpdateEngine.shouldCheckNow(lastCheckAtMs, nowMs, CHECK_INTERVAL_MS, force)) {
                return@withContext UpdateCheckResult.Skipped
            }

            val currentVersion = currentVersionName(appContext)
            var conn: HttpURLConnection? = null
            try {
                val url = URL(LATEST_RELEASE_URL)
                conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                    setRequestProperty("User-Agent", "One-Android/$currentVersion")
                }

                val code = conn.responseCode
                if (
                    !conn.url.protocol.equals("https", ignoreCase = true) ||
                    !conn.url.host.equals("api.github.com", ignoreCase = true)
                ) {
                    return@withContext UpdateCheckResult.Error("Unexpected redirect host.")
                }

                when {
                    code == HttpURLConnection.HTTP_NOT_FOUND -> {
                        clearCachedRelease(p, lastCheckAtMs = nowMs)
                        return@withContext UpdateCheckResult.NoRelease("No published release found yet.")
                    }
                    code == HttpURLConnection.HTTP_FORBIDDEN || code == 429 -> {
                        p.edit { putLong(KEY_LAST_CHECK_AT, nowMs) }
                        return@withContext UpdateCheckResult.Error("GitHub rate limit reached. Try again later.")
                    }
                    code != HttpURLConnection.HTTP_OK -> {
                        return@withContext UpdateCheckResult.Error("HTTP $code")
                    }
                }

                val body = readStreamBounded(conn.inputStream, MAX_RESPONSE_BYTES)
                    ?: return@withContext UpdateCheckResult.Error("Response too large.")
                val rawRelease = parseReleaseJson(body)
                val selected = AppUpdateEngine.selectRelease(rawRelease, currentVersion)
                if (selected != null) {
                    p.edit {
                        putLong(KEY_LAST_CHECK_AT, nowMs)
                        putString(KEY_CACHED_VERSION, selected.versionName)
                        putString(KEY_CACHED_TAG, selected.tagName)
                        putString(KEY_CACHED_URL, selected.downloadUrl)
                        putBoolean(KEY_CACHED_IS_DIRECT_APK, selected.isDirectApk)
                        putString(KEY_CACHED_NOTES, selected.releaseNotes)
                    }
                    UpdateCheckResult.UpdateAvailable(selected)
                } else {
                    clearCachedRelease(p, lastCheckAtMs = nowMs)
                    UpdateCheckResult.UpToDate
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                UpdateCheckResult.Error("Could not check for updates.")
            } finally {
                conn?.disconnect()
            }
        }
    }

    fun openUpdateDownload(context: Context, release: ReleaseInfo): Boolean {
        if (!AppUpdateEngine.isAllowedUpdateUrl(release.downloadUrl)) return false
        return try {
            val intent = Intent(Intent.ACTION_VIEW, release.downloadUrl.toUri())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun prefs(context: Context): SharedPreferences {
        val appContext = context.applicationContext ?: context
        return appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun clearCachedRelease(prefs: SharedPreferences, lastCheckAtMs: Long? = null) {
        prefs.edit {
            if (lastCheckAtMs != null) putLong(KEY_LAST_CHECK_AT, lastCheckAtMs)
            remove(KEY_CACHED_VERSION)
            remove(KEY_CACHED_TAG)
            remove(KEY_CACHED_URL)
            remove(KEY_CACHED_IS_DIRECT_APK)
            remove(KEY_CACHED_NOTES)
        }
    }

    private fun readStreamBounded(input: InputStream, maxBytes: Int): String? {
        input.use { stream ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val read = stream.read(buffer)
                if (read == -1) break
                total += read
                if (total > maxBytes) return null
                out.write(buffer, 0, read)
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }

    private fun parseReleaseJson(jsonText: String): RawRelease {
        val json = JSONObject(jsonText)
        val assetsArray = json.optJSONArray("assets")
        val assets = buildList {
            if (assetsArray != null) {
                for (i in 0 until assetsArray.length()) {
                    val obj = assetsArray.optJSONObject(i) ?: continue
                    add(
                        ReleaseAsset(
                            name = obj.safeString("name"),
                            downloadUrl = obj.safeString("browser_download_url"),
                        )
                    )
                }
            }
        }
        return RawRelease(
            tagName = json.safeString("tag_name"),
            htmlUrl = json.safeString("html_url"),
            body = json.safeString("body"),
            draft = json.optBoolean("draft", false),
            prerelease = json.optBoolean("prerelease", false),
            assets = assets,
        )
    }

    private fun JSONObject.safeString(key: String): String =
        if (isNull(key)) "" else optString(key, "")
}
