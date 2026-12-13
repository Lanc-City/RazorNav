package com.example.razornav.routing

import android.location.Location
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

class TrafficSignalProvider(
    private val endpointUrl: String = "https://overpass-api.de/api/interpreter"
) {

    suspend fun fetchSignalsAlongRoute(
        waypoints: List<GeoPoint>,
        paddingDeg: Double = 0.006,
        maxDistanceMetersFromRoute: Double = 35.0
    ): List<GeoPoint> = withContext(Dispatchers.IO) {
        if (waypoints.size < 2) return@withContext emptyList()

        var minLat = waypoints.first().latitude
        var maxLat = waypoints.first().latitude
        var minLon = waypoints.first().longitude
        var maxLon = waypoints.first().longitude

        for (pt in waypoints) {
            minLat = min(minLat, pt.latitude)
            maxLat = max(maxLat, pt.latitude)
            minLon = min(minLon, pt.longitude)
            maxLon = max(maxLon, pt.longitude)
        }

        val s = minLat - paddingDeg
        val w = minLon - paddingDeg
        val n = maxLat + paddingDeg
        val e = maxLon + paddingDeg

        val overpassQuery = """
            [out:json][timeout:12];
            node["highway"="traffic_signals"]($s,$w,$n,$e);
            out body;
        """.trimIndent()

        val encoded = URLEncoder.encode(overpassQuery, Charsets.UTF_8.name())
        val url = URL("$endpointUrl?data=$encoded")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 12_000
            setRequestProperty("User-Agent", "RazorNav-AndroidAuto/1.0")
        }

        try {
            if (conn.responseCode !in 200..299) {
                return@withContext emptyList()
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val elements = json.optJSONArray("elements") ?: return@withContext emptyList()

            val results = mutableListOf<GeoPoint>()
            for (i in 0 until elements.length()) {
                val item = elements.optJSONObject(i) ?: continue
                if (item.has("lat") && item.has("lon")) {
                    val candidate = GeoPoint(
                        latitude = item.getDouble("lat"),
                        longitude = item.getDouble("lon")
                    )
                    val nearRoute = waypoints.any { wp ->
                        distanceMeters(wp, candidate) <= maxDistanceMetersFromRoute
                    }
                    if (nearRoute && results.none { existing -> distanceMeters(existing, candidate) < 15.0 }) {
                        results.add(candidate)
                    }
                }
            }
            results
        } catch (_: Exception) {
            emptyList()
        } finally {
            conn.disconnect()
        }
    }

    private fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val locA = Location("").apply {
            latitude = a.latitude
            longitude = a.longitude
        }
        val locB = Location("").apply {
            latitude = b.latitude
            longitude = b.longitude
        }
        return locA.distanceTo(locB).toDouble()
    }
}