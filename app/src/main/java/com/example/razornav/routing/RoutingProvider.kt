package com.example.razornav.routing

data class GeoPoint(
    val latitude: Double,
    val longitude: Double
)

data class RouteStep(
    val instruction: String,
    val distanceMeters: Double,
    val maneuverLocation: GeoPoint
)

data class RoutePlan(
    val waypoints: List<GeoPoint>,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val steps: List<RouteStep> = emptyList()
)

interface RouteProvider {
    suspend fun calculateRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        bearingDegrees: Float? = null,
        isReroute: Boolean = false
    ): Result<RoutePlan>
}