package com.rudra.one.widget.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import com.rudra.one.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume
import kotlin.math.roundToInt

data class WeatherInfo(
    val temperature: String,
    @DrawableRes val iconRes: Int,
    /** WMO weather code (persisted instead of [iconRes]); -1 when unknown. */
    val code: Int = -1,
    val isDay: Boolean = true
) {
    companion object {
        /** Shown only before any real reading exists: no icon, no invented number. */
        val UNKNOWN = WeatherInfo("--°", 0)
    }
}

object WeatherHelper {
    private const val PREFS = "weather_location"

    /** How long a fresh location fix may take before falling back to last-known coords. */
    private const val FRESH_LOCATION_TIMEOUT_MS = 10_000L

    /** A resolved fix is reused this long so back-to-back fetches don't each wait on GPS/radio. */
    private const val FIX_REUSE_MS = 10 * 60 * 1000L

    @Volatile private var lastFix: Location? = null
    @Volatile private var lastFixAt: Long = 0L

    /** True when a fix taken at [fixAtMs] is still fresh enough to reuse at [nowMs]. Pure — unit-tested. */
    fun isFixReusable(fixAtMs: Long, nowMs: Long): Boolean = nowMs - fixAtMs in 0 until FIX_REUSE_MS

    /** True when cached coordinates may be read/reused. Pure — unit-tested. */
    fun shouldUseSavedCoords(hasPermission: Boolean): Boolean = hasPermission

    /** True when either coarse or fine location permission is currently granted. */
    fun hasLocationPermission(context: Context): Boolean {
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
        return coarse == PackageManager.PERMISSION_GRANTED || fine == PackageManager.PERMISSION_GRANTED
    }

    /** Rounds like the system weather apps (26.6 -> 27, -0.4 -> 0, never "-0"). Pure — unit-tested. */
    fun formatTemperature(celsius: Double): String {
        val rounded = celsius.roundToInt()
        return "${if (rounded == 0) 0 else rounded}°"
    }

    /**
     * Current weather for the device location, or null when it cannot be known
     * (no location at all, network/HTTP/parse failure). Never invents a value:
     * the caller keeps showing the last real reading instead.
     */
    suspend fun fetchWeather(context: Context): WeatherInfo? = withContext(Dispatchers.IO) {
        val coords = resolveCoordinates(context) ?: return@withContext null
        var conn: HttpURLConnection? = null
        try {
            val url = URL(
                "https://api.open-meteo.com/v1/forecast?latitude=${coords.first}&longitude=${coords.second}" +
                    "&current=temperature_2m,weather_code,is_day"
            )
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000
                readTimeout = 4000
                requestMethod = "GET"
            }
            if (conn.responseCode != 200) return@withContext null
            val response = conn.inputStream.bufferedReader().use { it.readText() }
            val current = JSONObject(response).getJSONObject("current")
            val temp = current.getDouble("temperature_2m")
            val code = current.getInt("weather_code")
            val isDay = current.optInt("is_day", 1) == 1
            WeatherInfo(formatTemperature(temp), getWeatherDrawableRes(code, isDay), code, isDay)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Fresh/reused fix -> last-known fix -> last coordinates that produced a real
     * reading. Null when none exist (e.g. location never granted): no guessed city.
     */
    private suspend fun resolveCoordinates(context: Context): Pair<Double, Double>? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!shouldUseSavedCoords(hasLocationPermission(context))) {
            lastFix = null
            lastFixAt = 0L
            prefs.edit().remove("lat").remove("lon").apply()
            return null
        }
        val locManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val fix: Location? = if (locManager == null) null else try {
            val nowMs = System.currentTimeMillis()
            lastFix?.takeIf { isFixReusable(lastFixAt, nowMs) }
                ?: freshLocation(context, locManager)?.also {
                    lastFix = it
                    lastFixAt = nowMs
                }
                ?: locManager.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
                ?: locManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
        if (fix != null) {
            prefs.edit()
                .putString("lat", fix.latitude.toString())
                .putString("lon", fix.longitude.toString())
                .apply()
            return fix.latitude to fix.longitude
        }
        val lat = prefs.getString("lat", null)?.toDoubleOrNull() ?: return null
        val lon = prefs.getString("lon", null)?.toDoubleOrNull() ?: return null
        return lat to lon
    }

    /**
     * One-shot fresh location fix. Network provider is preferred: it resolves
     * in seconds, works indoors, and matches our coarse permission. Returns
     * null on denial, disabled providers, or [FRESH_LOCATION_TIMEOUT_MS]
     * expiry — the caller then falls back to last-known coordinates.
     */
    private suspend fun freshLocation(context: Context, locManager: LocationManager): Location? {
        if (!hasLocationPermission(context)) return null
        val provider = pickFreshProvider(
            networkEnabled = try {
                locManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            } catch (_: Exception) {
                false
            },
            gpsEnabled = try {
                locManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
            } catch (_: Exception) {
                false
            }
        ) ?: return null
        var listener: LocationListener? = null
        return try {
            withTimeoutOrNull(FRESH_LOCATION_TIMEOUT_MS) {
                suspendCancellableCoroutine { cont ->
                    val cb = object : LocationListener {
                        override fun onLocationChanged(location: Location) {
                            if (cont.isActive) cont.resume(location)
                        }

                        override fun onProviderDisabled(provider: String) {
                            if (cont.isActive) cont.resume(null)
                        }

                        // Abstract (no default) on API 26-29: without these overrides the
                        // system calling them throws AbstractMethodError.
                        override fun onProviderEnabled(provider: String) = Unit

                        @Deprecated("Required on API 26-29")
                        @Suppress("OVERRIDE_DEPRECATION")
                        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit
                    }
                    listener = cb
                    try {
                        @Suppress("DEPRECATION")
                        locManager.requestSingleUpdate(provider, cb, Looper.getMainLooper())
                    } catch (_: SecurityException) {
                        if (cont.isActive) cont.resume(null)
                    } catch (_: Exception) {
                        if (cont.isActive) cont.resume(null)
                    }
                    cont.invokeOnCancellation {
                        try {
                            locManager.removeUpdates(cb)
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        } catch (_: SecurityException) {
            null
        } finally {
            try {
                listener?.let { locManager.removeUpdates(it) }
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Provider pick order for a one-shot fix: network first (fast, indoor,
     * suits coarse accuracy), GPS only when network is off.
     * Pure logic — unit-tested (provider names are compile-time constants).
     */
    fun pickFreshProvider(networkEnabled: Boolean, gpsEnabled: Boolean): String? {
        return when {
            networkEnabled -> LocationManager.NETWORK_PROVIDER
            gpsEnabled -> LocationManager.GPS_PROVIDER
            else -> null
        }
    }

    @DrawableRes
    fun getWeatherDrawableRes(code: Int, isDay: Boolean): Int {
        return when (code) {
            0 -> if (isDay) R.drawable.ic_weather_clear_day else R.drawable.ic_weather_clear_night
            1, 2 -> if (isDay) R.drawable.ic_weather_partly_cloudy_day else R.drawable.ic_weather_partly_cloudy_night
            3 -> R.drawable.ic_weather_cloudy
            45, 48 -> R.drawable.ic_weather_fog
            51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82 -> R.drawable.ic_weather_rain
            71, 73, 75, 77, 85, 86 -> R.drawable.ic_weather_snow
            95, 96, 99 -> R.drawable.ic_weather_thunder
            else -> if (isDay) R.drawable.ic_weather_clear_day else R.drawable.ic_weather_clear_night
        }
    }
}
