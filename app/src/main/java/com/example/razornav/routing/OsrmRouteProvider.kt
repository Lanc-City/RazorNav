package com.example.razornav.routing

import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

class OsrmRouteProvider(
    private val baseUrl: String = "https://router.project-osrm.org"
) : RouteProvider {

    override suspend fun calculateRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        bearingDegrees: Float?,
        isReroute: Boolean,
        avoidTolls: Boolean,
        avoidHighways: Boolean
    ): Result<RoutePlan> = withContext(Dispatchers.IO) {
        runCatching {
            val originCoord = "${origin.longitude},${origin.latitude}"
            val destCoord = "${destination.longitude},${destination.latitude}"
            val validBearing = bearingDegrees?.takeIf { it in 0f..360f }
            val bearingParam = if (validBearing != null) {
                "&bearings=${validBearing.toInt()},45;"
            } else {
                ""
            }

            val urlString =
                "$baseUrl/route/v1/driving/$originCoord;$destCoord" +
                        "?overview=full&geometries=geojson&steps=true&alternatives=false$bearingParam"

            val connectTimeoutMs = if (isReroute) 3500 else 6000
            val readTimeoutMs = if (isReroute) 5000 else 7500

            val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("User-Agent", "RazorNav-AndroidAuto/0.2")
                setRequestProperty("Accept-Encoding", "gzip")
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
            }

            try {
                val responseCode = connection.responseCode
                require(responseCode in 200..299) { "OSRM HTTP $responseCode" }

                val stream = if (connection.contentEncoding.equals("gzip", ignoreCase = true)) {
                    java.util.zip.GZIPInputStream(connection.inputStream)
                } else {
                    connection.inputStream
                }
                val responseBody = stream.bufferedReader().use { it.readText() }
                val root = JSONObject(responseBody)
                val code = root.optString("code")
                require(code == "Ok") { "OSRM routing failed with code: $code" }

                val routes = root.optJSONArray("routes")
                require(routes != null && routes.length() > 0) { "No routes returned" }

                val primaryRoute = routes.getJSONObject(0)
                val distanceMeters = primaryRoute.optDouble("distance", 0.0)
                val durationSeconds = primaryRoute.optDouble("duration", 0.0)

                val geometry = primaryRoute.getJSONObject("geometry")
                val coordinates = geometry.getJSONArray("coordinates")

                val waypoints = ArrayList<GeoPoint>(coordinates.length())
                var prevLat: Double? = null
                var prevLon: Double? = null
                for (i in 0 until coordinates.length()) {
                    val pair = coordinates.getJSONArray(i)
                    val lon = pair.getDouble(0)
                    val lat = pair.getDouble(1)
                    if (prevLat == null || prevLon == null ||
                        abs(lat - prevLat) > 1e-6 || abs(lon - prevLon) > 1e-6
                    ) {
                        waypoints.add(GeoPoint(latitude = lat, longitude = lon))
                        prevLat = lat
                        prevLon = lon
                    }
                }

                val steps = parseSteps(primaryRoute)

                RoutePlan(
                    waypoints = waypoints,
                    distanceMeters = distanceMeters,
                    durationSeconds = durationSeconds,
                    steps = steps
                )
            } finally {
                connection.disconnect()
            }
        }
    }

    /**
     * Phone route preview helper. It returns all routes that OSRM sends,
     * so the phone preview can show alternate routes. Android Auto keeps
     * using calculateRoute(), which is not changed.
     */
    suspend fun calculateRoutePlans(
        origin: GeoPoint,
        destination: GeoPoint,
        alternatives: Boolean = true,
        exclude: String? = null
    ): Result<List<RoutePlan>> = withContext(Dispatchers.IO) {
        runCatching {
            val originCoord = "${origin.longitude},${origin.latitude}"
            val destCoord = "${destination.longitude},${destination.latitude}"
            val altParam = if (alternatives) "true" else "false"
            val excludeParam = exclude
                ?.takeIf { it.isNotBlank() }
                ?.let { "&exclude=$it" }
                .orEmpty()

            val urlString =
                "$baseUrl/route/v1/driving/$originCoord;$destCoord" +
                        "?overview=full&geometries=geojson&steps=true&alternatives=$altParam$excludeParam"

            val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("User-Agent", "RazorNav-Phone/0.2")
                setRequestProperty("Accept-Encoding", "gzip")
                connectTimeout = 6000
                readTimeout = 7500
            }

            try {
                val responseCode = connection.responseCode
                require(responseCode in 200..299) { "OSRM HTTP $responseCode" }

                val stream = if (connection.contentEncoding.equals("gzip", ignoreCase = true)) {
                    java.util.zip.GZIPInputStream(connection.inputStream)
                } else {
                    connection.inputStream
                }
                val responseBody = stream.bufferedReader().use { it.readText() }
                val root = JSONObject(responseBody)
                val code = root.optString("code")
                require(code == "Ok") { "OSRM routing failed with code: $code" }

                val routes = root.optJSONArray("routes")
                require(routes != null && routes.length() > 0) { "No routes returned" }

                val plans = mutableListOf<RoutePlan>()
                for (routeIdx in 0 until routes.length()) {
                    val route = routes.getJSONObject(routeIdx)
                    val distanceMeters = route.optDouble("distance", 0.0)
                    val durationSeconds = route.optDouble("duration", 0.0)
                    val geometry = route.optJSONObject("geometry") ?: continue
                    val coordinates = geometry.optJSONArray("coordinates") ?: continue

                    val waypoints = ArrayList<GeoPoint>(coordinates.length())
                    var prevLat: Double? = null
                    var prevLon: Double? = null
                    for (i in 0 until coordinates.length()) {
                        val pair = coordinates.getJSONArray(i)
                        val lon = pair.getDouble(0)
                        val lat = pair.getDouble(1)
                        if (prevLat == null || prevLon == null ||
                            abs(lat - prevLat) > 1e-6 || abs(lon - prevLon) > 1e-6
                        ) {
                            waypoints.add(GeoPoint(latitude = lat, longitude = lon))
                            prevLat = lat
                            prevLon = lon
                        }
                    }
                    if (waypoints.size < 2) continue
                    plans.add(
                        RoutePlan(
                            waypoints = waypoints,
                            distanceMeters = distanceMeters,
                            durationSeconds = durationSeconds,
                            steps = parseSteps(route)
                        )
                    )
                }
                require(plans.isNotEmpty()) { "No routes returned" }
                plans
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun parseSteps(route: JSONObject): List<RouteStep> {
        val legs = route.optJSONArray("legs") ?: return emptyList()
        val parsed = mutableListOf<RouteStep>()

        for (legIdx in 0 until legs.length()) {
            val leg = legs.optJSONObject(legIdx) ?: continue
            val stepsArray = leg.optJSONArray("steps") ?: continue

            for (stepIdx in 0 until stepsArray.length()) {
                val stepObj = stepsArray.optJSONObject(stepIdx) ?: continue
                val stepDistance = stepObj.optDouble("distance", 0.0)
                val streetName = stepObj.optString("name").takeIf { it.isNotBlank() }
                val maneuver = stepObj.optJSONObject("maneuver") ?: JSONObject()
                val type = maneuver.optString("type").lowercase(Locale.US)
                val modifier = maneuver.optString("modifier").lowercase(Locale.US)
                val locArray = maneuver.optJSONArray("location")
                if (locArray == null || locArray.length() < 2) continue

                val lon = locArray.getDouble(0)
                val lat = locArray.getDouble(1)

                val instruction = buildInstruction(type, modifier, streetName)
                if (instruction.isNotBlank()) {
                    parsed.add(
                        RouteStep(
                            instruction = instruction,
                            distanceMeters = stepDistance,
                            maneuverLocation = GeoPoint(latitude = lat, longitude = lon),
                            lanes = ValhallaLaneSignParser.parseLanes(maneuver),
                            sign = ValhallaLaneSignParser.parseSign(maneuver),
                            maneuverType = type,
                            maneuverModifier = modifier,
                            roundaboutExitCount = RoundaboutExitHelper.parseExitCount(maneuver)
                        )
                    )
                }
            }
        }
        return parsed
    }

    private fun buildInstruction(type: String, modifier: String, streetName: String?): String {
        val roadSuffix = streetName?.let { " onto $it" } ?: ""
        return when (type) {
            "depart" -> "Head${if (modifier.isNotBlank()) " $modifier" else ""}$roadSuffix"
            "arrive" -> "You have arrived at your destination"
            "roundabout", "rotary" -> "Enter the roundabout$roadSuffix"
            "merge" -> "Merge${if (modifier.isNotBlank()) " $modifier" else ""}$roadSuffix"
            "fork" -> "Keep ${modifier.ifBlank { "right" }}$roadSuffix"
            "ramp", "on ramp", "off ramp" -> "Take the ${modifier.ifBlank { "" }} ramp$roadSuffix"
                .replace("  ", " ")
                .trim()
            else -> {
                val dir = modifier.ifBlank { type.replace("-", " ") }
                "Turn $dir$roadSuffix".trim()
            }
        }
    }
}