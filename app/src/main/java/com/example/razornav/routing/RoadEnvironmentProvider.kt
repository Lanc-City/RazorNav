package com.example.razornav.routing

import android.location.Location
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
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
    val trafficSignals: List<GeoPoint> = emptyList(),
    val currentStreetName: String? = null,
    val speedEdges: List<SpeedLimitEdge> = emptyList()
)

private data class CachedEntry<T>(
    val value: T,
    val timestampMs: Long
)

class RoadEnvironmentProvider(
    private val endpoints: List<String> = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
        "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
        "https://overpass.private.coffee/api/interpreter",
        "https://overpass.openstreetmap.fr/api/interpreter"
    )
) {

    private val snapshotCache = ConcurrentHashMap<String, CachedEntry<RoadEnvironmentSnapshot>>()
    private val routeSignalsCache = ConcurrentHashMap<String, CachedEntry<List<GeoPoint>>>()
    private val endpointCooldownUntilMs = ConcurrentHashMap<String, Long>()

    private val snapshotTtlMs = 6_000L
    private val routeSignalsTtlMs = 120_000L

    suspend fun fetchSignalsAlongRoute(
        waypoints: List<GeoPoint>,
        maxCorridorDistanceMeters: Double = 45.0
    ): List<GeoPoint> = withContext(Dispatchers.IO) {
        if (waypoints.size < 2) return@withContext emptyList()

        val first = waypoints.first()
        val last = waypoints.last()
        val cacheKey = routeKey(first, last, waypoints.size)
        val now = System.currentTimeMillis()
        routeSignalsCache[cacheKey]?.let { cached ->
            if (now - cached.timestampMs < routeSignalsTtlMs) {
                return@withContext cached.value
            }
        }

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

        val pad = 0.0045
        val s = minLat - pad
        val w = minLon - pad
        val n = maxLat + pad
        val e = maxLon + pad

        val query = """
            [out:json][timeout:6];
            node($s,$w,$n,$e)["highway"="traffic_signals"];
            out body;
        """.trimIndent()

        val responseText = executeOverpassQuery(query)
            ?: return@withContext routeSignalsCache[cacheKey]?.value ?: emptyList()

        val parsed = runCatching {
            val root = JSONObject(responseText)
            val elements = root.optJSONArray("elements") ?: return@runCatching emptyList()
            val results = mutableListOf<GeoPoint>()
            val degPad = (maxCorridorDistanceMeters / 111_000.0) + 0.0002

            for (i in 0 until elements.length()) {
                val el = elements.optJSONObject(i) ?: continue
                val pt = extractGeoPoint(el) ?: continue
                val nearRoute = waypoints.any { wp ->
                    kotlin.math.abs(wp.latitude - pt.latitude) <= degPad &&
                            kotlin.math.abs(wp.longitude - pt.longitude) <= degPad &&
                            distanceMeters(wp, pt) <= maxCorridorDistanceMeters
                }
                if (nearRoute && results.none { existing -> distanceMeters(existing, pt) < 15.0 }) {
                    results.add(pt)
                }
            }
            results
        }.getOrElse { emptyList() }

        routeSignalsCache[cacheKey] = CachedEntry(parsed, now)
        parsed
    }

    suspend fun fetchEnvironment(
        point: GeoPoint,
        speedRadiusMeters: Int = 35,
        hazardRadiusMeters: Int = 220,
        signalRadiusMeters: Int = 600
    ): RoadEnvironmentSnapshot = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val key = pointKey(point)
        snapshotCache[key]?.let { cached ->
            if (now - cached.timestampMs < snapshotTtlMs) {
                return@withContext cached.value
            }
        }

        val query = """
            [out:json][timeout:6];
            (
              way(around:$speedRadiusMeters,${point.latitude},${point.longitude})["highway"]["maxspeed"];
              way(around:$speedRadiusMeters,${point.latitude},${point.longitude})["highway"]["maxspeed:forward"];
              way(around:$speedRadiusMeters,${point.latitude},${point.longitude})["highway"]["maxspeed:backward"];
              way(around:$speedRadiusMeters,${point.latitude},${point.longitude})["highway"]["name"];
              way(around:$speedRadiusMeters,${point.latitude},${point.longitude})["highway"]["ref"];
            );
            out body geom;
        """.trimIndent()

        val responseText = executeOverpassQuery(query)
            ?: return@withContext snapshotCache[key]?.value
                ?: RoadEnvironmentSnapshot(null, emptyList(), emptyList(), null)

        val snapshot = runCatching {
            parseSnapshot(point, responseText)
        }.getOrElse {
            snapshotCache[key]?.value
                ?: RoadEnvironmentSnapshot(null, emptyList(), emptyList(), null)
        }

        snapshotCache[key] = CachedEntry(snapshot, now)
        snapshot
    }

    private fun executeOverpassQuery(query: String): String? {
        val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
        val now = System.currentTimeMillis()

        for (baseUrl in endpoints) {
            val cooldownUntil = endpointCooldownUntilMs[baseUrl] ?: 0L
            if (now < cooldownUntil) continue

            val conn = (URL("$baseUrl?data=$encoded").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5_000
                readTimeout = 10_000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "RazorNav-AndroidAuto/0.2")
            }
            try {
                val code = conn.responseCode
                if (code in 200..299) {
                    val text = conn.inputStream.bufferedReader().use { it.readText() }
                    val trimmed = text.trimStart()
                    if (trimmed.startsWith("{") && trimmed.contains("\"elements\"")) return text
                    endpointCooldownUntilMs[baseUrl] = now + 10_000L
                    continue
                }
                if (code == 429 || code in 500..599) {
                    endpointCooldownUntilMs[baseUrl] = now + 25_000L
                }
            } catch (_: Exception) {
                endpointCooldownUntilMs[baseUrl] = now + 10_000L
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    private fun parseSnapshot(origin: GeoPoint, jsonText: String): RoadEnvironmentSnapshot {
        val root = JSONObject(jsonText)
        val elements = root.optJSONArray("elements")
            ?: return RoadEnvironmentSnapshot(null, emptyList(), emptyList(), null)

        var parsedLimit: Double? = null
        var closestLimitDist = Double.MAX_VALUE
        var closestStreet: String? = null
        var closestStreetDist = Double.MAX_VALUE
        val hazards = mutableListOf<NearbyHazard>()
        val signals = mutableListOf<GeoPoint>()
        val speedEdges = mutableListOf<SpeedLimitEdge>()

        for (i in 0 until elements.length()) {
            val el = elements.optJSONObject(i) ?: continue
            val tags = el.optJSONObject("tags") ?: continue
            val kindTag = el.optString("type", "obj")
            val osmId = el.optLong("id", i.toLong())
            val geometry = parseGeometry(el)
            val coords = extractGeoPoint(el) ?: continue
            val dist = distanceMeters(origin, coords)

            if (kindTag == "way") {
                val edge = SpeedLimitResolver.edgeFromTags(osmId, tags, geometry, coords)
                if (edge != null) {
                    speedEdges.add(edge)
                    val edgeLimit = edge.baseLimitMph
                        ?: edge.forwardLimitMph
                        ?: edge.backwardLimitMph
                    if (edgeLimit != null && dist < closestLimitDist) {
                        closestLimitDist = dist
                        parsedLimit = edgeLimit.toDouble()
                    }
                }
            }

            val roadName = tags.optString("name").trim().takeIf { it.isNotEmpty() }
            if (kindTag == "way" && tags.optString("highway").isNotBlank() && roadName != null) {
                if (dist < closestStreetDist) {
                    closestStreetDist = dist
                    closestStreet = roadName
                }
            }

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
            trafficSignals = signals,
            currentStreetName = closestStreet,
            speedEdges = speedEdges.distinctBy { it.id }
        )
    }

    private fun parseGeometry(el: JSONObject): List<GeoPoint> {
        val geometry = el.optJSONArray("geometry") ?: return emptyList()
        val points = ArrayList<GeoPoint>(geometry.length())
        for (i in 0 until geometry.length()) {
            val pt = geometry.optJSONObject(i) ?: continue
            if (!pt.has("lat") || !pt.has("lon")) continue
            points.add(GeoPoint(pt.getDouble("lat"), pt.getDouble("lon")))
        }
        return points
    }

    private fun extractGeoPoint(el: JSONObject): GeoPoint? {
        if (el.has("lat") && el.has("lon")) {
            return GeoPoint(el.getDouble("lat"), el.getDouble("lon"))
        }
        val center = el.optJSONObject("center")
        if (center != null && center.has("lat") && center.has("lon")) {
            return GeoPoint(center.getDouble("lat"), center.getDouble("lon"))
        }
        val geometry = parseGeometry(el)
        if (geometry.isNotEmpty()) {
            return geometry[geometry.size / 2]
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

    private fun pointKey(pt: GeoPoint): String {
        val latBucket = (pt.latitude * 1000.0).roundToInt()
        val lonBucket = (pt.longitude * 1000.0).roundToInt()
        return "$latBucket,$lonBucket"
    }

    private fun routeKey(start: GeoPoint, end: GeoPoint, count: Int): String =
        "${pointKey(start)}->${pointKey(end)}#$count"
}