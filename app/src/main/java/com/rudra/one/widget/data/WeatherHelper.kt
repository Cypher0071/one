package com.rudra.one.widget.data

import android.content.Context
import android.location.Location
import android.location.LocationManager
import androidx.annotation.DrawableRes
import com.rudra.one.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class WeatherInfo(
    val temperature: String,
    @DrawableRes val iconRes: Int,
    val conditionIcon: String = ""
)

object WeatherHelper {
    // Default fallback weather matching recent conditions
    var cachedWeather: WeatherInfo = WeatherInfo("26°", R.drawable.ic_weather_rain)

    suspend fun fetchWeather(context: Context): WeatherInfo = withContext(Dispatchers.IO) {
        try {
            var lat = 28.6139
            var lon = 77.2090

            val locManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            if (locManager != null) {
                try {
                    val lastLoc: Location? = locManager.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
                        ?: locManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                    if (lastLoc != null) {
                        lat = lastLoc.latitude
                        lon = lastLoc.longitude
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
