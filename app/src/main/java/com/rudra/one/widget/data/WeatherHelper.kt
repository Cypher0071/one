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
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume

data class WeatherInfo(
    val temperature: String,
    @DrawableRes val iconRes: Int
)

object WeatherHelper {
    // Default fallback weather matching recent conditions
    var cachedWeather: WeatherInfo = WeatherInfo("26°", R.drawable.ic_weather_rain)

    /** How long a fresh location fix may take before falling back to last-known coords. */
    private const val FRESH_LOCATION_TIMEOUT_MS = 10_000L

    /** A resolved fix is reused this long so back-to-back fetches don't each wait on GPS/radio. */
    private const val FIX_REUSE_MS = 10 * 60 * 1000L

    @Volatile private var lastFix: Location? = null
    @Volatile private var lastFixAt: Long = 0L

    /** True when a fix taken at [fixAtMs] is still fresh enough to reuse at [nowMs]. Pure — unit-tested. */
    fun isFixReusable(fixAtMs: Long, nowMs: Long): Boolean = nowMs - fixAtMs < FIX_REUSE_MS

    suspend fun fetchWeather(context: Context): WeatherInfo = withContext(Dispatchers.IO) {
        try {
            var lat = 28.6139
            var lon = 77.2090

            val locManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            if (locManager != null) {
                try {
                    // Reused fix first (re-resolved at most every 10 min),
                    // then a fresh fix, then the last-known chain, then the
                    // Delhi default above — so stacked triggers don't each
                    // pay the up-to-10s location wait.
                    val nowMs = System.currentTimeMillis()
                    val reusedFix = lastFix?.takeIf { isFixReusable(lastFixAt, nowMs) }
                    val fix: Location? = reusedFix
                        ?: freshLocation(context, locManager)?.also {
                            lastFix = it
                            lastFixAt = nowMs
                        }
                        ?: locManager.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
                        ?: locManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                    if (fix != null) {
                        lat = fix.latitude
                        lon = fix.longitude
                    }
                } catch (_: SecurityException) {}
            }

            val urlString = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,weather_code,is_day"
            val url = URL(urlString)
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 4000
            conn.readTimeout = 4000
            conn.requestMethod = "GET"

            if (conn.responseCode == 200) {
                val reader = BufferedReader(InputStreamReader(conn.inputStream))
                val response = reader.readText()
                reader.close()

                val json = JSONObject(response)
                val current = json.getJSONObject("current")
                val temp = current.getDouble("temperature_2m").toInt()
                val code = current.getInt("weather_code")
                val isDay = current.optInt("is_day", 1) == 1

                val iconRes = getWeatherDrawableRes(code, isDay)
                val result = WeatherInfo("${temp}°", iconRes)
                cachedWeather = result
                result
            } else {
                cachedWeather
            }
        } catch (e: Exception) {
            cachedWeather
        }
    }

    /**
     * One-shot fresh location fix. Network provider is preferred: it resolves
     * in seconds, works indoors, and matches our coarse permission. Returns
     * null on denial, disabled providers, or [FRESH_LOCATION_TIMEOUT_MS]
     * expiry — the caller then falls back to last-known coordinates.
     */
    private suspend fun freshLocation(context: Context, locManager: LocationManager): Location? {
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
        if (coarse != PackageManager.PERMISSION_GRANTED && fine != PackageManager.PERMISSION_GRANTED) return null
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
