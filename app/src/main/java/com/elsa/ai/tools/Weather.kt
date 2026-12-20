package com.elsa.ai.tools

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Open-Meteo: no key needed (free tier is for non-commercial use). */
object Weather {
    fun forecast(city: String): JSONObject {
        val q = URLEncoder.encode(city, "UTF-8")
        val place = get("https://geocoding-api.open-meteo.com/v1/search?count=1&name=$q")
            .optJSONArray("results")?.optJSONObject(0) ?: error("City not found")
        val data = get("https://api.open-meteo.com/v1/forecast?latitude=${place.getDouble("latitude")}" +
            "&longitude=${place.getDouble("longitude")}&current=temperature_2m,relative_humidity_2m,weather_code,wind_speed_10m" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max&forecast_days=3&timezone=auto")
        return JSONObject().put("place", place.optString("name") + ", " + place.optString("country"))
            .put("current", data.getJSONObject("current")).put("daily", data.getJSONObject("daily"))
            .put("source", "Open-Meteo.com")
    }

    private fun get(url: String): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 15_000
        return try { JSONObject(c.inputStream.bufferedReader().use { it.readText() }) } finally { c.disconnect() }
    }
}
