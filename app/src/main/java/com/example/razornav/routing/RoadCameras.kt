package com.example.razornav.routing

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Account-free DeFlock license-plate-reader (ALPR) cameras. DeFlock maps them
 * into OpenStreetMap with `surveillance:type=ALPR`; we read the same public
 * Overpass data as kite-maps. No account, token, or device identifier is used.
 */
object DeFlockCameras {
    val endpoints = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
        "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
        "https://overpass.private.coffee/api/interpreter"
    )

    const val FREE_DRIVE_RADIUS_METERS = 5_000
    const val ROUTE_CORRIDOR_METERS = 150
    private const val USER_AGENT = "RazorNavAndroid/1.0"
    private const val MAX_ROUTE_POINTS = 400

    /** Query for ALPR nodes around a free-drive point. */
    fun buildAroundQuery(point: GeoPoint, radiusMeters: Int = FREE_DRIVE_RADIUS_METERS): String =
        "[out:json][timeout:25];(node[\"surveillance:type\"=\"ALPR\"](around:$radiusMeters,${point.latitude},${point.longitude}););out body;"

    /** Query for ALPR nodes along a route, as a padded bounding box. */
    fun buildRouteQuery(waypoints: List<GeoPoint>): String? {
        if (waypoints.size < 2) return null
        var minLat = waypoints.first().latitude
        var maxLat = waypoints.first().latitude
        var minLon = waypoints.first().longitude
        var maxLon = waypoints.first().longitude
        for (p in waypoints) {
            if (p.latitude < minLat) minLat = p.latitude
            if (p.latitude > maxLat) maxLat = p.latitude
            if (p.longitude < minLon) minLon = p.longitude
            if (p.longitude > maxLon) maxLon = p.longitude
        }
        val pad = 0.0065
        val south = minLat - pad
        val west = minLon - pad
        val north = maxLat + pad
        val east = maxLon + pad
        return "[out:json][timeout:25];(node[\"surveillance:type\"=\"ALPR\"]($south,$west,$north,$east););out body;"
    }

    /** Parses an Overpass JSON response into ALPR [SpeedCamera] entries. */
    fun parse(jsonText: String): List<SpeedCamera> {
        val trimmed = jsonText.trimStart()
        if (!trimmed.startsWith("{")) return emptyList()
        return runCatching {
            val root = JSONObject(jsonText)
            val elements = root.optJSONArray("elements") ?: return emptyList()
            val out = ArrayList<SpeedCamera>()
            for (i in 0 until elements.length()) {
                val element = elements.optJSONObject(i) ?: continue
                val tags = element.optJSONObject("tags") ?: continue
                val surveillance = tags.optString("surveillance:type").trim()
                val surveillanceMain = tags.optString("surveillance").trim()
                val isAlpr = surveillance.equals("ALPR", ignoreCase = true) ||
                    surveillanceMain.equals("ALPR", ignoreCase = true)
                if (!isAlpr) continue
                val lat = element.optDouble("lat", Double.NaN)
                val lon = element.optDouble("lon", Double.NaN)
                if (lat.isNaN() || lon.isNaN() || lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
                val osmId = element.optLong("id", Long.MIN_VALUE)
                if (osmId == Long.MIN_VALUE) continue
                val operator = tags.optString("operator").trim().ifEmpty {
                    tags.optString("manufacturer").trim()
                }.takeIf { it.isNotBlank() }
                out.add(
                    SpeedCamera(
                        id = "deflock_$osmId",
                        location = GeoPoint(lat, lon),
                        maxSpeedMph = null,
                        directionDegrees = null,
                        kind = CameraKind.ALPR,
                        operatorName = operator
                    )
                )
            }
            out.distinctBy { it.id }
        }.getOrDefault(emptyList())
    }

    suspend fun fetchNear(point: GeoPoint): List<SpeedCamera>? =
        withContext(Dispatchers.IO) {
            fetchQuery(buildAroundQuery(point))?.let { parse(it) }
        }

    suspend fun fetchAlongRoute(waypoints: List<GeoPoint>): List<SpeedCamera>? =
        withContext(Dispatchers.IO) {
            val query = buildRouteQuery(waypoints) ?: return@withContext emptyList()
            fetchQuery(query)?.let { parse(it) }
        }

    /** One keyless Overpass POST, failing over across the public mirrors. */
    private fun fetchQuery(query: String): String? {
        val body = ("data=" + URLEncoder.encode(query, Charsets.UTF_8.name()))
            .toByteArray(Charsets.UTF_8)
        for (endpoint in endpoints) {
            val connection = try {
                (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 4_000
                    readTimeout = 6_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    setRequestProperty("User-Agent", USER_AGENT)
                }
            } catch (_: Exception) {
                continue
            }
            try {
                connection.outputStream.use { it.write(body) }
                val code = connection.responseCode
                if (code in 200..299) {
                    val text = connection.inputStream.bufferedReader().use { it.readText() }
                    if (text.trimStart().startsWith("{")) return text
                }
            } catch (_: Exception) {
                // Try the next mirror.
            } finally {
                connection.disconnect()
            }
        }
        return null
    }
}
