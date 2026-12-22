package com.example.razornav.map

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Smooths puck motion in drive mode with no active route.
 *
 * The puck rolls along a short trail of recent GPS fixes at a steady pace.
 * The trail is played back with a delay of about one GPS fix interval, so the
 * puck reaches each fix about when the next fix arrives. Because it moves
 * along the recorded trail, it stays on the road and does not cut corners.
 */
class NavGlide {

    data class Pose(
        val latitude: Double,
        val longitude: Double,
        val bearingDeg: Double,
        val speedMps: Float
    )

    private data class TrailPoint(
        val latitude: Double,
        val longitude: Double,
        val timeMs: Long,
        val distanceM: Double
    )

    private val points = ArrayDeque<TrailPoint>()
    private var bearingDeg: Double = 0.0
    private var expectedIntervalMs: Double = DEFAULT_INTERVAL_MS
    private var lagMs: Double = DEFAULT_INTERVAL_MS
    private var lastPoseUpdateMs: Long = 0L

    fun reset(initialBearingDeg: Double = 0.0) {
        points.clear()
        bearingDeg = normalizeAngle360(initialBearingDeg)
        expectedIntervalMs = DEFAULT_INTERVAL_MS
        lagMs = DEFAULT_INTERVAL_MS
        lastPoseUpdateMs = 0L
    }

    /** Current playback delay along the trail, in milliseconds. */
    fun delayMs(): Long = lagMs.coerceIn(MIN_LAG_MS, MAX_LAG_MS).toLong()

    fun addFix(latitude: Double, longitude: Double, nowMs: Long) {
        val last = points.lastOrNull()
        if (last == null) {
            points.addLast(TrailPoint(latitude, longitude, nowMs, 0.0))
            lastPoseUpdateMs = nowMs
            return
        }

        val intervalMs = nowMs - last.timeMs
        if (intervalMs > MAX_INTERVAL_MS) {
            // Long GPS gap: start a fresh trail at the new fix instead of
            // drawing a straight line across the missing road.
            points.clear()
            points.addLast(TrailPoint(latitude, longitude, nowMs, 0.0))
            lastPoseUpdateMs = nowMs
            return
        }
        if (intervalMs >= MIN_INTERVAL_MS) {
            expectedIntervalMs = expectedIntervalMs * (1.0 - INTERVAL_SMOOTHING) +
                intervalMs.toDouble() * INTERVAL_SMOOTHING
        }

        val stepM = distanceMeters(last.latitude, last.longitude, latitude, longitude)
        if (stepM < MIN_FIX_STEP_M) {
            // Jittered or repeated fix: keep the point but move its time forward,
            // so the next real fix sees the correct GPS interval.
            points.removeLast()
            points.addLast(TrailPoint(last.latitude, last.longitude, nowMs, last.distanceM))
            return
        }

        // If the puck already reached the previous fix while waiting for this
        // late fix, pull that fix's time forward to the current playback time.
        // The new segment then starts at the puck and rolls without a jump.
        val trailTimeNowMs = nowMs - lagMs.toLong()
        if (last.timeMs < trailTimeNowMs) {
            points.removeLast()
            points.addLast(
                TrailPoint(last.latitude, last.longitude, trailTimeNowMs, last.distanceM)
            )
        }

        points.addLast(TrailPoint(latitude, longitude, nowMs, last.distanceM + stepM))
        while (points.size > MAX_TRAIL_POINTS) {
            points.removeFirst()
        }
    }

    fun poseAt(nowMs: Long): Pose? {
        val newest = points.lastOrNull() ?: return null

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

        trimPassedPoints(trailTimeMs)

        val sample = sampleAt(trailTimeMs)
        if (sample.targetBearingDeg != null) {
            val delta = shortestAngleDelta(bearingDeg, sample.targetBearingDeg)
            val bearingAlpha = 1.0 - exp(-BEARING_SMOOTH_RATE * dtSec)
            bearingDeg = normalizeAngle360(bearingDeg + delta * bearingAlpha)
        }

        return Pose(
            latitude = sample.latitude,
            longitude = sample.longitude,
            bearingDeg = bearingDeg,
            speedMps = sample.speedMps
        )
    }

    fun isSettled(): Boolean {
        val newest = points.lastOrNull() ?: return true
        if (lastPoseUpdateMs <= 0L) return false
        return newest.timeMs <= lastPoseUpdateMs - lagMs.toLong()
    }

    private fun trimPassedPoints(trailTimeMs: Long) {
        while (points.size > 2 && points[1].timeMs < trailTimeMs) {
            points.removeFirst()
        }
        val newestTimeMs = points.lastOrNull()?.timeMs ?: return
        while (points.size > 2 && newestTimeMs - points.first().timeMs > TRAIL_MAX_AGE_MS) {
            points.removeFirst()
        }
    }

    private data class TrailSample(
        val latitude: Double,
        val longitude: Double,
        val targetBearingDeg: Double?,
        val speedMps: Float
    )

    private fun sampleAt(trailTimeMs: Long): TrailSample {
        val first = points.first()
        val newest = points.last()
        if (trailTimeMs <= first.timeMs) {
            val targetBearing = if (points.size >= 2) {
                bearingBetween(
                    first.latitude,
                    first.longitude,
                    points[1].latitude,
                    points[1].longitude
                )
            } else {
                null
            }
            return TrailSample(first.latitude, first.longitude, targetBearing, 0f)
        }
        if (trailTimeMs >= newest.timeMs) {
            return TrailSample(newest.latitude, newest.longitude, null, 0f)
        }

        for (i in 0 until points.lastIndex) {
            val a = points[i]
            val b = points[i + 1]
            if (trailTimeMs < a.timeMs || trailTimeMs > b.timeMs) continue
            val spanMs = (b.timeMs - a.timeMs).toDouble()
            if (spanMs <= 0.0) continue
            val frac = ((trailTimeMs - a.timeMs) / spanMs).coerceIn(0.0, 1.0)
            val latitude = a.latitude + (b.latitude - a.latitude) * frac
            val longitude = a.longitude + (b.longitude - a.longitude) * frac
            val targetBearing = bearingBetween(a.latitude, a.longitude, b.latitude, b.longitude)
            val speedMps = ((b.distanceM - a.distanceM) / (spanMs / 1000.0)).toFloat()
            return TrailSample(latitude, longitude, targetBearing, speedMps)
        }

        return TrailSample(newest.latitude, newest.longitude, null, 0f)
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
        const val MAX_TRAIL_POINTS = 12
        const val TRAIL_MAX_AGE_MS = 15_000L
        const val MAX_STEP_SECONDS = 0.05
        const val LAG_ADAPT_RATE = 1.5
        const val MAX_LAG_CHANGE_RATE = 0.6
        const val BEARING_SMOOTH_RATE = 8.0
    }
}

/**
 * Keeps the last GPS heading that was backed by real forward motion. At low
 * speed the puck and the driving camera use this heading instead of noisy
 * stationary GPS bearings that can flip 180 degrees at a red light.
 */
class TrustedHeadingTracker(initialHeadingDeg: Double = 0.0) {
    var lastTrustedHeadingDeg: Double = normalizeHeading(initialHeadingDeg)
        private set

    private var hasTrustedHeading: Boolean = false

    fun seed(initialHeadingDeg: Double) {
        lastTrustedHeadingDeg = normalizeHeading(initialHeadingDeg)
        hasTrustedHeading = true
    }

    fun reset(initialHeadingDeg: Double = 0.0) {
        lastTrustedHeadingDeg = normalizeHeading(initialHeadingDeg)
        hasTrustedHeading = false
    }

    /**
     * Updates the trusted heading only when speed is at least 2.2 m/s and
     * the GPS fix has a valid bearing. Below that speed it returns the last
     * trusted heading.
     */
    fun resolveHeading(
        speedMps: Float,
        gpsBearing: Float?,
        fallbackBearingDeg: Double
    ): Double {
        val validBearing = gpsBearing != null &&
            !gpsBearing.isNaN() &&
            gpsBearing >= 0f
        if (speedMps >= MIN_TRUSTED_HEADING_SPEED_MPS && validBearing) {
            lastTrustedHeadingDeg = normalizeHeading(gpsBearing!!.toDouble())
            hasTrustedHeading = true
            return lastTrustedHeadingDeg
        }
        if (speedMps < MIN_TRUSTED_HEADING_SPEED_MPS && hasTrustedHeading) {
            return lastTrustedHeadingDeg
        }
        return if (hasTrustedHeading) {
            lastTrustedHeadingDeg
        } else {
            normalizeHeading(fallbackBearingDeg)
        }
    }

    /** Keeps a smoothed pose heading on the trusted heading while creeping. */
    fun headingForSpeed(speedMps: Float, proposedBearingDeg: Double): Double {
        if (speedMps < MIN_TRUSTED_HEADING_SPEED_MPS && hasTrustedHeading) {
            return lastTrustedHeadingDeg
        }
        return normalizeHeading(proposedBearingDeg)
    }

    companion object {
        const val MIN_TRUSTED_HEADING_SPEED_MPS = 2.2f

        fun normalizeHeading(deg: Double): Double {
            val mod = deg % 360.0
            return if (mod < 0.0) mod + 360.0 else mod
        }
    }
}
