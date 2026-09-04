package com.rudra.one.widget.data

import android.content.Context
import android.location.Location
import android.location.LocationManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar

data class WeatherInfo(
    val temperature: String,
    val conditionIcon: String
)

object WeatherHelper {
    // Default fallback weather when offline or awaiting fetch
    var cachedWeather: WeatherInfo = WeatherInfo("31°", "🌙")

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

                val icon = getWeatherIcon(code, isDay)
                val result = WeatherInfo("${temp}°", icon)
                cachedWeather = result
                result
            } else {
                cachedWeather
            }
        } catch (e: Exception) {
            cachedWeather
        }
    }

    private fun getWeatherIcon(code: Int, isDay: Boolean): String {
        return when (code) {
            0 -> if (isDay) "☀️" else "🌙"
            1, 2 -> if (isDay) "⛅" else "☁️"
            3 -> "☁️"
            45, 48 -> "🌫️"
            51, 53, 55, 61, 63, 65 -> "🌧️"
            71, 73, 75, 77 -> "❄️"
            80, 81, 82 -> "🌦️"
            95, 96, 99 -> "⛈️"
            else -> if (isDay) "☀️" else "🌙"
        }
    }
}
