package com.example.razornav.routing

import android.location.Location
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class NearbyHazard(
    val id: String,
    val type: HazardKind,
    val name: String?,
    val location: GeoPoint,
    val distanceMeters: Double
)

enum class HazardKind {
    SCHOOL_ZONE,
    RAILROAD_CROSSING
}

data class RoadEnvironmentSnapshot(
    val speedLimitMph: Double?,
    val hazards: List<NearbyHazard>,
    val trafficSignals: List<GeoPoint> = emptyList()
)

class RoadEnvironmentProvider(
    private val endpoints: List<String> = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter"
    )
) {

    suspend fun fetchSignalsAlongRoute(
        waypoints: List<GeoPoint>,
        maxCorridorDistanceMeters: Double = 45.0
    ): List<GeoPoint> = withContext(Dispatchers.IO) {
        if (waypoints.size < 2) return@withContext emptyList()

        val minLat = waypoints.minOf { it.latitude } - 0.005
        val maxLat = waypoints.maxOf { it.latitude } + 0.005
        val minLon = waypoints.minOf { it.longitude } - 0.005
        val maxLon = waypoints.maxOf { it.longitude } + 0.005

        val query = """
            [out:json][timeout:10];
            node($minLat,$minLon,$maxLat,$maxLon)["highway"="traffic_signals"];
            out body;
        """.trimIndent()

        val responseText = executeOverpassQuery(query) ?: return@withContext emptyList()

        runCatching {
            val root = JSONObject(responseText)
            val elements = root.optJSONArray("elements") ?: return@runCatching emptyList()
            val results = mutableListOf<GeoPoint>()

            for (i in 0 until elements.length()) {
                val el = elements.optJSONObject(i) ?: continue
                val pt = extractGeoPoint(el) ?: continue
                val nearRoute = waypoints.any { wp ->
                    distanceMeters(wp, pt) <= maxCorridorDistanceMeters
                }
                if (nearRoute && results.none { existing -> distanceMeters(existing, pt) < 15.0 }) {
                    results.add(pt)
                }
            }
            results
        }.getOrElse { emptyList() }
    }

    suspend fun fetchEnvironment(
        point: GeoPoint,
        speedRadiusMeters: Int = 35,
        hazardRadiusMeters: Int = 220,
        signalRadiusMeters: Int = 750
    ): RoadEnvironmentSnapshot = withContext(Dispatchers.IO) {
        val query = """
            [out:json][timeout:10];
            (
              way(around:$speedRadiusMeters,${point.latitude},${point.longitude})["maxspeed"];
              nwr(around:$hazardRadiusMeters,${point.latitude},${point.longitude})["amenity"="school"];
              nwr(around:$hazardRadiusMeters,${point.latitude},${point.longitude})["railway"~"^(level_crossing|crossing)${'$'}"];
              node(around:$signalRadiusMeters,${point.latitude},${point.longitude})["highway"="traffic_signals"];
            );
            out center tags;
        """.trimIndent()

        val responseText = executeOverpassQuery(query)
            ?: return@withContext RoadEnvironmentSnapshot(null, emptyList(), emptyList())

        runCatching {
            parseSnapshot(point, responseText)
        }.getOrElse {
            RoadEnvironmentSnapshot(null, emptyList(), emptyList())
        }
    }

    private fun executeOverpassQuery(query: String): String? {
        val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
        for (baseUrl in endpoints) {
            val conn = (URL("$baseUrl?data=$encoded").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 8_000
                setRequestProperty("User-Agent", "RazorNav-AndroidAuto/1.0")
            }
            try {
                if (conn.responseCode in 200..299) {
                    return conn.inputStream.bufferedReader().use { it.readText() }
                }
            } catch (_: Exception) {
                // Try next Overpass endpoint
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    private fun parseSnapshot(origin: GeoPoint, jsonText: String): RoadEnvironmentSnapshot {
        val root = JSONObject(jsonText)
        val elements = root.optJSONArray("elements")
            ?: return RoadEnvironmentSnapshot(null, emptyList(), emptyList())

        var parsedLimit: Double? = null
        val hazards = mutableListOf<NearbyHazard>()
        val signals = mutableListOf<GeoPoint>()

        for (i in 0 until elements.length()) {
            val el = elements.optJSONObject(i) ?: continue
            val tags = el.optJSONObject("tags") ?: continue
            val kindTag = el.optString("type", "obj")
            val osmId = el.optLong("id", i.toLong())

            val maxSpeedRaw = tags.optString("maxspeed", "").trim().lowercase()
            if (parsedLimit == null && maxSpeedRaw.isNotBlank()) {
                parsedLimit = parseMaxSpeedMph(maxSpeedRaw)
            }

            val coords = extractGeoPoint(el) ?: continue
            val dist = distanceMeters(origin, coords)

            when {
                tags.optString("highway") == "traffic_signals" -> {
                    if (signals.none { existing -> distanceMeters(existing, coords) < 15.0 }) {
                        signals.add(coords)
                    }
                }

                tags.optString("amenity") == "school" -> {
                    val schoolName = tags.optString("name").takeIf { it.isNotBlank() }
                    hazards.add(
                        NearbyHazard(
                            id = "school_${kindTag}_$osmId",
                            type = HazardKind.SCHOOL_ZONE,
                            name = schoolName,
                            location = coords,
                            distanceMeters = dist
                        )
                    )
                }

                tags.optString("railway") in setOf("level_crossing", "crossing") -> {
                    val railName = tags.optString("name").takeIf { it.isNotBlank() }
                    hazards.add(
                        NearbyHazard(
                            id = "rail_${kindTag}_$osmId",
                            type = HazardKind.RAILROAD_CROSSING,
                            name = railName,
                            location = coords,
                            distanceMeters = dist
                        )
                    )
                }
            }
        }

        hazards.sortBy { it.distanceMeters }
        return RoadEnvironmentSnapshot(
            speedLimitMph = parsedLimit,
            hazards = hazards,
            trafficSignals = signals
        )
    }

    private fun extractGeoPoint(el: JSONObject): GeoPoint? {
        if (el.has("lat") && el.has("lon")) {
            return GeoPoint(el.getDouble("lat"), el.getDouble("lon"))
        }
        val center = el.optJSONObject("center") ?: return null
        if (center.has("lat") && center.has("lon")) {
            return GeoPoint(center.getDouble("lat"), center.getDouble("lon"))
        }
        return null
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

    private fun parseMaxSpeedMph(raw: String): Double? {
        val numberMatch = Regex("""(\d+(?:\.\d+)?)""").find(raw) ?: return null
        val value = numberMatch.groupValues[1].toDoubleOrNull() ?: return null
        val mph = if (raw.contains("km/h") || raw.contains("kph")) {
            value * 0.621371
        } else {
            value
        }
        return if (mph in 5.0..130.0) mph.roundToInt().toDouble() else null
    }
}