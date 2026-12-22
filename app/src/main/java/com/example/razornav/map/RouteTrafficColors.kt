package com.example.razornav.map

import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.SpeedCameraGeo
import com.example.razornav.routing.WazeTrafficJam
import kotlin.math.max

/** One contiguous piece of the route with the worst Waze jam level that hits it. */
data class RouteTrafficSegment(
    val points: List<GeoPoint>,
    val level: Int
) {
    val colorHex: String? get() = RouteTrafficColors.levelColorHex(level)
}

/**
 * Pure mapping of live Waze jam levels onto the active route line.
 * Level 0 is a clear segment. Levels 1..2 are amber, 3 is orange and 4..5
 * are dark red, same as the live traffic jam lines.
 */
object RouteTrafficColors {
    const val CLEAR_LEVEL = 0
    const val AMBER_HEX = "#F59E0B"
    const val ORANGE_HEX = "#F97316"
    const val RED_HEX = "#DC2626"
    const val CORRIDOR_METERS = 25.0

    fun normalizedLevel(level: Int): Int = level.coerceIn(0, 5)

    fun levelColorHex(level: Int): String? = when (level) {
        in 1..2 -> AMBER_HEX
        3 -> ORANGE_HEX
        in 4..5 -> RED_HEX
        else -> null
    }

    /**
     * Splits [route] into contiguous clear and jam-colored segments. A route
     * segment matches a jam when any sample along it is within
     * [corridorMeters] of that jam's polyline.
     */
    fun segmentRoute(
        route: List<GeoPoint>,
        jams: List<WazeTrafficJam>,
        corridorMeters: Double = CORRIDOR_METERS
    ): List<RouteTrafficSegment> {
        if (route.size < 2) return emptyList()
        val activeJams = jams.filter { it.level > 0 && it.points.size >= 2 }
        val out = ArrayList<RouteTrafficSegment>()
        var currentLevel = -1
        var currentPoints = ArrayList<GeoPoint>()

        fun flush() {
            if (currentPoints.size >= 2) {
                out.add(RouteTrafficSegment(currentPoints.toList(), currentLevel))
            }
            currentPoints = ArrayList()
        }

        for (i in 0 until route.lastIndex) {
            val a = route[i]
            val b = route[i + 1]
            var level = CLEAR_LEVEL
            if (activeJams.isNotEmpty()) {
                for (jam in activeJams) {
                    val overlap = SAMPLES.any { t ->
                        SpeedCameraGeo.distanceToPolylineMeters(
                            interpolate(a, b, t),
                            jam.points
                        ) <= corridorMeters
                    }
                    if (overlap) {
                        level = max(level, normalizedLevel(jam.level))
                    }
                }
            }
            if (currentPoints.isEmpty()) {
                currentLevel = level
                currentPoints.add(a)
                currentPoints.add(b)
            } else if (level == currentLevel) {
                currentPoints.add(b)
            } else {
                flush()
                currentLevel = level
                currentPoints.add(a)
                currentPoints.add(b)
            }
        }
        flush()
        return out
    }

    private val SAMPLES = doubleArrayOf(0.0, 0.25, 0.5, 0.75, 1.0)

    private fun interpolate(a: GeoPoint, b: GeoPoint, t: Double): GeoPoint = GeoPoint(
        latitude = a.latitude + (b.latitude - a.latitude) * t,
        longitude = a.longitude + (b.longitude - a.longitude) * t
    )
}
