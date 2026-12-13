package com.example.razornav.routing

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

class OverpassSpeedLimitProvider(
    private val endpointUrl: String = "https://overpass-api.de/api/interpreter"
) {

    suspend fun fetchSpeedLimitMph(point: GeoPoint, radiusMeters: Int = 35): Double? =
        withContext(Dispatchers.IO) {
            runCatching {
                val query = """
                    [out:json][timeout:6];
                    way(around:$radiusMeters,${point.latitude},${point.longitude})["maxspeed"];
                    out tags;
                """.trimIndent()

                val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
                val conn = (URL("$endpointUrl?data=$encoded").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 4000
                    readTimeout = 5000
                    setRequestProperty("User-Agent", "RazorNav-AndroidAuto/1.0")
                }

                try {
                    if (conn.responseCode !in 200..299) return@runCatching null
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    parseMaxSpeedMph(body)
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
        }

    private fun parseMaxSpeedMph(jsonText: String): Double? {
        val root = JSONObject(jsonText)
        val elements = root.optJSONArray("elements") ?: return null
        for (i in 0 until elements.length()) {
            val tags = elements.optJSONObject(i)?.optJSONObject("tags") ?: continue
            val raw = tags.optString("maxspeed", "").trim().lowercase()
            if (raw.isBlank()) continue

            val numberMatch = Regex("""(\d+(?:\.\d+)?)""").find(raw) ?: continue
            val value = numberMatch.groupValues[1].toDoubleOrNull() ?: continue

            val mph = if (raw.contains("km/h") || raw.contains("kph")) {
                value * 0.621371
            } else {
                value
            }
            if (mph in 5.0..130.0) {
                return mph.roundToInt().toDouble()
            }
        }
        return null
    }
}