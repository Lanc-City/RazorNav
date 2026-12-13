package com.example.razornav.routing

import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

class OsrmRouteProvider : RouteProvider {

    override suspend fun calculateRoute(origin: GeoPoint, destination: GeoPoint): Result<RoutePlan> =
        withContext(Dispatchers.IO) {
            runCatching {
                val urlString =
                    "https://router.project-osrm.org/route/v1/driving/" +
                            "${origin.longitude},${origin.latitude};" +
                            "${destination.longitude},${destination.latitude}" +
                            "?overview=full&geometries=geojson&steps=true"

                val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "RazorNav-AndroidAuto/0.1")
                    connectTimeout = 8000
                    readTimeout = 8000
                }

                try {
                    val responseBody = connection.inputStream.bufferedReader().use { it.readText() }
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

                    val waypoints = buildList(coordinates.length()) {
                        for (i in 0 until coordinates.length()) {
                            val pair = coordinates.getJSONArray(i)
                            val lon = pair.getDouble(0)
                            val lat = pair.getDouble(1)
                            add(GeoPoint(latitude = lat, longitude = lon))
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
                            maneuverLocation = GeoPoint(latitude = lat, longitude = lon)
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