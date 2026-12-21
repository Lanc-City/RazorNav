package com.example.razorgps.car

import android.util.Log
import com.mapbox.api.directions.v5.models.DirectionsRoute
import com.mapbox.api.directions.v5.models.RouteOptions
import com.mapbox.geojson.LineString
import com.mapbox.geojson.Point
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

class TomTomRoutingClient(private val apiKey: String) {
    private val client = OkHttpClient()

    data class NavigationStep(
        val instruction: String,
        val street: String,
        val distanceMeters: Double,
        val maneuverType: String,
        val pointIndex: Int
    )

    data class RouteResult(
        val points: List<Pair<Double, Double>>,
        val steps: List<NavigationStep>,
        val distanceMeters: Double,
        val durationSeconds: Int
    )

    suspend fun fetchRoute(startLat: Double, startLon: Double, endLat: Double, endLon: Double): RouteResult? =
        withContext(Dispatchers.IO) {
            if (apiKey.isBlank()) return@withContext null
            val url = "https://api.tomtom.com/routing/1/calculateRoute/$startLat,$startLon:$endLat,$endLon/json?key=$apiKey&traffic=true&travelMode=car"
            val request = Request.Builder().url(url).build()

            try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@withContext null
                    val body = response.body?.string() ?: return@withContext null
                    val points = parseRouteCoordinates(body)
                    val steps = parseTomTomInstructions(body)
                    val summary = JSONObject(body).getJSONArray("routes").getJSONObject(0).getJSONObject("summary")
                    val distanceMeters = summary.optDouble("lengthInMeters", 0.0)
                    val durationSeconds = summary.optInt("travelTimeInSeconds", 0)
                    RouteResult(points, steps, distanceMeters, durationSeconds)
                }
            } catch (e: Exception) {
                Log.e("TomTomRouting", "Error fetching route", e)
                null
            }
        }

    private fun parseRouteCoordinates(jsonResponse: String): List<Pair<Double, Double>> {
        val coordinates = mutableListOf<Pair<Double, Double>>()
        val root = JSONObject(jsonResponse)
        val routes = root.getJSONArray("routes")
        val legs = routes.getJSONObject(0).getJSONArray("legs")
        val points = legs.getJSONObject(0).getJSONArray("points")

        for (i in 0 until points.length()) {
            val pt = points.getJSONObject(i)
            coordinates.add(Pair(pt.getDouble("latitude"), pt.getDouble("longitude")))
        }
        return coordinates
    }

    private fun parseTomTomInstructions(jsonResponse: String): List<NavigationStep> {
        val steps = mutableListOf<NavigationStep>()
        try {
            val root = JSONObject(jsonResponse)
            val routes = root.optJSONArray("routes") ?: return steps
            if (routes.length() == 0) return steps

            val route = routes.getJSONObject(0)
            val guidance = route.optJSONObject("guidance") ?: return steps
            val instructions = guidance.optJSONArray("instructions") ?: return steps

            for (i in 0 until instructions.length()) {
                val inst = instructions.getJSONObject(i)
                val message = inst.optString("message", "")
                val street = inst.optString("street", "")
                val distance = inst.optDouble("routeOffsetInMeters", 0.0)
                val type = inst.optString("maneuver", "STRAIGHT")
                val pointIdx = inst.optInt("pointIndex", 0)

                steps.add(NavigationStep(message, street, distance, type, pointIdx))
            }
        } catch (e: Exception) {
            Log.e("TomTomParser", "Error parsing instructions", e)
        }
        return steps
    }

    fun convertTomTomToMapboxDirections(result: RouteResult, originPoint: Point, destPoint: Point): DirectionsRoute {
        val mapboxPoints = result.points.map { Point.fromLngLat(it.second, it.first) }
        val lineString = LineString.fromLngLats(mapboxPoints)

        return DirectionsRoute.builder()
            .geometry(lineString.toPolyline(6))
            .duration(result.durationSeconds.toDouble())
            .distance(result.distanceMeters)
            .routeOptions(
                RouteOptions.builder()
                    .profile(com.mapbox.api.directions.v5.DirectionsCriteria.PROFILE_DRIVING)
                    .coordinatesList(listOf(originPoint, destPoint))
                    .build()
            )
            .build()
    }
}
