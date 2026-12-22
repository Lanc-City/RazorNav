package com.example.razornav.map

import com.example.razornav.routing.GeoPoint
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Rolls the puck along the active route line between GPS fixes.
 *
 * Fixes are projected onto the route and stored with their GPS time. The puck
 * plays back this route timeline with a delay of about one fix interval, so it
 * moves at a steady pace, follows curves on the route, and does not stop or
 * restart at each fix.
 */
class RouteGlide {

    data class Pose(
        val latitude: Double,
        val longitude: Double,
        val bearingDeg: Double,
        val speedMps: Float
    )

    private data class RoutePoint(
        val latitude: Double,
        val longitude: Double,
        val distanceM: Double
    )

    private data class TimelineEntry(
        val distanceM: Double,
        val timeMs: Long
    )

    private data class RouteProjection(
        val distanceM: Double,
        val distSqMeters: Double
    )

    private data class RouteSample(
        val latitude: Double,
        val longitude: Double,
        val targetBearingDeg: Double
    )

    private data class TimelineSample(
        val distanceM: Double,
        val speedMps: Float
    )

    private var routePoints: List<RoutePoint> = emptyList()
    private var totalLengthM: Double = 0.0
    private val timeline = ArrayDeque<TimelineEntry>()
    private var bearingDeg: Double = 0.0
    private var expectedIntervalMs: Double = DEFAULT_INTERVAL_MS
    private var lagMs: Double = DEFAULT_INTERVAL_MS
    private var lastPoseUpdateMs: Long = 0L
    private var currentDistanceM: Double = 0.0
    private var lastFixDistanceM: Double = 0.0

    fun reset() {
        routePoints = emptyList()
        totalLengthM = 0.0
        timeline.clear()
        bearingDeg = 0.0
        expectedIntervalMs = DEFAULT_INTERVAL_MS
        lagMs = DEFAULT_INTERVAL_MS
        lastPoseUpdateMs = 0L
        currentDistanceM = 0.0
        lastFixDistanceM = 0.0
    }

    fun setRoute(waypoints: List<GeoPoint>) {
        val built = ArrayList<RoutePoint>(waypoints.size)
        var cumulative = 0.0
        for (waypoint in waypoints) {
            if (built.isEmpty()) {
                built.add(RoutePoint(waypoint.latitude, waypoint.longitude, 0.0))
                continue
            }
            val previous = built.last()
            val step = distanceMeters(
                previous.latitude,
                previous.longitude,
                waypoint.latitude,
                waypoint.longitude
            )
            if (step < MIN_ROUTE_STEP_M) continue
            cumulative += step
            built.add(RoutePoint(waypoint.latitude, waypoint.longitude, cumulative))
        }
        routePoints = built
        totalLengthM = cumulative
        timeline.clear()
        expectedIntervalMs = DEFAULT_INTERVAL_MS
        lagMs = DEFAULT_INTERVAL_MS
        lastPoseUpdateMs = 0L
        currentDistanceM = 0.0
        lastFixDistanceM = 0.0
    }

    fun seed(
        latitude: Double,
        longitude: Double,
        nowMs: Long,
        initialBearingDeg: Double
    ) {
        timeline.clear()
        bearingDeg = normalizeAngle360(initialBearingDeg)
        expectedIntervalMs = DEFAULT_INTERVAL_MS
        lagMs = DEFAULT_INTERVAL_MS
        lastPoseUpdateMs = nowMs
        if (routePoints.size < 2) return
        val projection = projectPoint(latitude, longitude, null, 0.0, 0.0) ?: return
        val distance = projection.distanceM.coerceIn(0.0, totalLengthM)
        timeline.addLast(TimelineEntry(distance, nowMs))
        currentDistanceM = distance
        lastFixDistanceM = distance
    }

    fun addFix(latitude: Double, longitude: Double, nowMs: Long) {
        if (routePoints.size < 2 || timeline.isEmpty()) return
        val last = timeline.last()
        val intervalMs = nowMs - last.timeMs

        if (intervalMs > MAX_INTERVAL_MS) {
            val projection = projectPoint(latitude, longitude, null, 0.0, 0.0) ?: return
            val distance = projection.distanceM.coerceIn(0.0, totalLengthM)
            timeline.clear()
            timeline.addLast(TimelineEntry(distance, nowMs))
            currentDistanceM = distance
            lastFixDistanceM = distance
            lastPoseUpdateMs = nowMs
            return
        }

        if (intervalMs >= MIN_INTERVAL_MS) {
            expectedIntervalMs = expectedIntervalMs * (1.0 - INTERVAL_SMOOTHING) +
                intervalMs.toDouble() * INTERVAL_SMOOTHING
        }

        val projection = projectPoint(
            latitude,
            longitude,
            lastFixDistanceM,
            BACK_TRACK_TOLERANCE_M,
            FORWARD_SEARCH_M
        ) ?: return
        var distance = projection.distanceM.coerceIn(0.0, totalLengthM)
        if (distance < lastFixDistanceM) {
            distance = lastFixDistanceM
        }

        val step = distance - last.distanceM
        if (step < MIN_FIX_STEP_M) {
            timeline.removeLast()
            timeline.addLast(TimelineEntry(last.distanceM, nowMs))
            return
        }

        val trailTimeNowMs = nowMs - lagMs.toLong()
        if (last.timeMs < trailTimeNowMs) {
            timeline.removeLast()
            timeline.addLast(TimelineEntry(last.distanceM, trailTimeNowMs))
        }

        timeline.addLast(TimelineEntry(distance, nowMs))
        lastFixDistanceM = distance
        while (timeline.size > MAX_TIMELINE_POINTS) {
            timeline.removeFirst()
        }
    }

    /**
     * Prepares a smooth roll along the route to a stop position.
     * Returns true when the puck still needs animation frames to reach it.
     */
    fun settleAt(latitude: Double, longitude: Double, nowMs: Long): Boolean {
        if (routePoints.size < 2 || timeline.isEmpty()) return false
        poseAt(nowMs)
        val current = currentDistanceM
        val projection = projectPoint(
            latitude,
            longitude,
            current,
            STOP_BACK_TOLERANCE_M,
            STOP_FORWARD_TOLERANCE_M
        ) ?: return false
        val stopDistance = maxOf(projection.distanceM.coerceIn(0.0, totalLengthM), current)
        val remainingM = stopDistance - current
        if (remainingM > STOP_SETTLE_MIN_METERS) {
            val delay = lagMs.coerceIn(MIN_LAG_MS, MAX_LAG_MS).toLong()
            timeline.clear()
            timeline.addLast(TimelineEntry(current, nowMs - delay))
            timeline.addLast(TimelineEntry(stopDistance, nowMs))
            lastFixDistanceM = stopDistance
            lastPoseUpdateMs = nowMs - delay
            return true
        }
        timeline.clear()
        timeline.addLast(TimelineEntry(current, nowMs))
        lastFixDistanceM = current
        return false
    }

    fun poseAt(nowMs: Long): Pose? {
        if (routePoints.size < 2 || timeline.isEmpty()) return null
        val newest = timeline.last()

        val dtSec = if (lastPoseUpdateMs > 0L) {
            ((nowMs - lastPoseUpdateMs) / 1000.0).coerceIn(0.0, MAX_STEP_SECONDS)
        } else {
            0.0
        }
        lastPoseUpdateMs = nowMs

        val lagAlpha = 1.0 - exp(-LAG_ADAPT_RATE * dtSec)
        val desiredLagMs = expectedIntervalMs.coerceIn(MIN_LAG_MS, MAX_LAG_MS)
        val maxLagDeltaMs = MAX_LAG_CHANGE_RATE * dtSec * 1000.0
        val lagDeltaMs = ((desiredLagMs - lagMs) * lagAlpha)
            .coerceIn(-maxLagDeltaMs, maxLagDeltaMs)
        lagMs = (lagMs + lagDeltaMs).coerceIn(MIN_LAG_MS, MAX_LAG_MS)

        val trailTimeMs = nowMs - lagMs.toLong()
        trimPassedEntries(trailTimeMs)
        val sample = sampleTimeline(trailTimeMs)
        currentDistanceM = sample.distanceM.coerceIn(0.0, totalLengthM)
        val routeSample = sampleRoute(currentDistanceM)

        val delta = shortestAngleDelta(bearingDeg, routeSample.targetBearingDeg)
        val bearingAlpha = 1.0 - exp(-BEARING_SMOOTH_RATE * dtSec)
        bearingDeg = normalizeAngle360(bearingDeg + delta * bearingAlpha)

        return Pose(
            latitude = routeSample.latitude,
            longitude = routeSample.longitude,
            bearingDeg = bearingDeg,
            speedMps = sample.speedMps
        )
    }

    fun isSettled(): Boolean {
        val newest = timeline.lastOrNull() ?: return true
        if (lastPoseUpdateMs <= 0L) return false
        return newest.timeMs <= lastPoseUpdateMs - lagMs.toLong()
    }

    private fun trimPassedEntries(trailTimeMs: Long) {
        while (timeline.size > 2 && timeline[1].timeMs < trailTimeMs) {
            timeline.removeFirst()
        }
    }

    private fun sampleTimeline(trailTimeMs: Long): TimelineSample {
        val first = timeline.first()
        val newest = timeline.last()
        if (trailTimeMs <= first.timeMs) {
            return TimelineSample(first.distanceM, 0f)
        }
        if (trailTimeMs >= newest.timeMs) {
            return TimelineSample(newest.distanceM, 0f)
        }
        for (i in 0 until timeline.lastIndex) {
            val a = timeline[i]
            val b = timeline[i + 1]
            if (trailTimeMs < a.timeMs || trailTimeMs > b.timeMs) continue
            val spanMs = (b.timeMs - a.timeMs).toDouble()
            if (spanMs <= 0.0) continue
            val frac = ((trailTimeMs - a.timeMs) / spanMs).coerceIn(0.0, 1.0)
            val distance = a.distanceM + (b.distanceM - a.distanceM) * frac
            val speedMps = ((b.distanceM - a.distanceM) / (spanMs / 1000.0)).toFloat()
            return TimelineSample(distance, speedMps)
        }
        return TimelineSample(newest.distanceM, 0f)
    }

    private fun sampleRoute(distanceM: Double): RouteSample {
        val d = distanceM.coerceIn(0.0, totalLengthM)
        var lo = 0
        var hi = routePoints.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (routePoints[mid].distanceM <= d) {
                lo = mid
            } else {
                hi = mid - 1
            }
        }
        val index = lo.coerceIn(0, routePoints.size - 2)
        val a = routePoints[index]
        val b = routePoints[index + 1]
        val segmentLength = b.distanceM - a.distanceM
        if (segmentLength <= 1e-6) {
            return RouteSample(a.latitude, a.longitude, bearingDeg)
        }
        val frac = ((d - a.distanceM) / segmentLength).coerceIn(0.0, 1.0)
        val latitude = a.latitude + (b.latitude - a.latitude) * frac
        val longitude = a.longitude + (b.longitude - a.longitude) * frac
        val bearing = bearingBetween(a.latitude, a.longitude, b.latitude, b.longitude)
        return RouteSample(latitude, longitude, bearing)
    }

    private fun projectPoint(
        latitude: Double,
        longitude: Double,
        refDistanceM: Double?,
        backToleranceM: Double,
        forwardToleranceM: Double
    ): RouteProjection? {
        if (routePoints.size < 2) return null
        val refLatRad = Math.toRadians(latitude)
        val metersPerDegLat = 111_132.92 - 559.82 * cos(2.0 * refLatRad) + 1.175 * cos(4.0 * refLatRad)
        val metersPerDegLng = 111_412.84 * cos(refLatRad) - 93.5 * cos(3.0 * refLatRad)
        if (kotlin.math.abs(metersPerDegLng) < 1.0) return null

        var bestNear: RouteProjection? = null
        var bestAny: RouteProjection? = null
        for (i in 0 until routePoints.lastIndex) {
            val a = routePoints[i]
            val b = routePoints[i + 1]
            val ax = (a.longitude - longitude) * metersPerDegLng
            val ay = (a.latitude - latitude) * metersPerDegLat
            val bx = (b.longitude - longitude) * metersPerDegLng
            val by = (b.latitude - latitude) * metersPerDegLat
            val dx = bx - ax
            val dy = by - ay
            val lenSq = dx * dx + dy * dy
            val t = if (lenSq > 1e-6) {
                ((-ax) * dx + (-ay) * dy) / lenSq
            } else {
                0.0
            }.coerceIn(0.0, 1.0)
            val projX = ax + t * dx
            val projY = ay + t * dy
            val distSq = projX * projX + projY * projY
            val distanceAlong = a.distanceM + t * (b.distanceM - a.distanceM)
            val candidate = RouteProjection(distanceAlong, distSq)
            if (bestAny == null || distSq < bestAny.distSqMeters) {
                bestAny = candidate
            }
            if (refDistanceM != null) {
                if (distanceAlong < refDistanceM - backToleranceM ||
                    distanceAlong > refDistanceM + forwardToleranceM
                ) {
                    continue
                }
            }
            if (bestNear == null || distSq < bestNear.distSqMeters) {
                bestNear = candidate
            }
        }
        return bestNear ?: bestAny
    }

    private fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val refLatRad = Math.toRadians((lat1 + lat2) * 0.5)
        val dLatRad = Math.toRadians(lat2 - lat1)
        val dLngRad = Math.toRadians(lng2 - lng1)
        val x = dLngRad * cos(refLatRad)
        val y = dLatRad
        return EARTH_RADIUS_M * hypot(x, y)
    }

    private fun bearingBetween(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dLng = Math.toRadians(lng2 - lng1)
        val y = sin(dLng) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLng)
        return normalizeAngle360(Math.toDegrees(atan2(y, x)))
    }

    private fun normalizeAngle360(deg: Double): Double {
        val mod = deg % 360.0
        return if (mod < 0.0) mod + 360.0 else mod
    }

    private fun shortestAngleDelta(fromDeg: Double, toDeg: Double): Double {
        return ((toDeg - fromDeg + 540.0) % 360.0) - 180.0
    }

    private companion object {
        const val EARTH_RADIUS_M = 6_371_000.0
        const val DEFAULT_INTERVAL_MS = 1000.0
        const val MIN_INTERVAL_MS = 300L
        const val MAX_INTERVAL_MS = 4000L
        const val MIN_LAG_MS = 250.0
        const val MAX_LAG_MS = 3000.0
        const val INTERVAL_SMOOTHING = 0.35
        const val MIN_FIX_STEP_M = 0.3
        const val MIN_ROUTE_STEP_M = 0.05
        const val MAX_TIMELINE_POINTS = 24
        const val MAX_STEP_SECONDS = 0.05
        const val LAG_ADAPT_RATE = 1.5
        const val MAX_LAG_CHANGE_RATE = 0.6
        const val BEARING_SMOOTH_RATE = 8.0
        const val BACK_TRACK_TOLERANCE_M = 30.0
        const val FORWARD_SEARCH_M = 800.0
        const val STOP_BACK_TOLERANCE_M = 40.0
        const val STOP_FORWARD_TOLERANCE_M = 120.0
        const val STOP_SETTLE_MIN_METERS = 0.6
    }
}
