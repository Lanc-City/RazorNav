package com.example.razornav.routing

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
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
                    (
                      way(around:$radiusMeters,${point.latitude},${point.longitude})["highway"]["maxspeed"];
                      way(around:$radiusMeters,${point.latitude},${point.longitude})["highway"]["maxspeed:forward"];
                      way(around:$radiusMeters,${point.latitude},${point.longitude})["highway"]["maxspeed:backward"];
                    );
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
            val limit = SpeedLimitResolver.parseSpeedMph(tags.optString("maxspeed"))
                ?: SpeedLimitResolver.parseSpeedMph(tags.optString("maxspeed:forward"))
                ?: SpeedLimitResolver.parseSpeedMph(tags.optString("maxspeed:backward"))
            if (limit != null) return limit.toDouble()
        }
        return null
    }
}