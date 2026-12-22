package com.example.razornav.map

import android.graphics.Rect
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.JunctionCloseUpState
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds

class AndroidAutoCameraController {

    private var surfaceWidthPx: Int = 0
    private var surfaceHeightPx: Int = 0
    private var visibleArea: Rect? = null

    private var isFollowingUser: Boolean = true
    private var isNavigating: Boolean = false
    private var is3DEnabled: Boolean = true

    fun isFollowing(): Boolean = isFollowingUser

    fun setNavigating(navigating: Boolean) {
        isNavigating = navigating
    }

    fun set3DEnabled(enabled: Boolean) {
        is3DEnabled = enabled
    }

    fun updateSurfaceSize(widthPx: Int, heightPx: Int) {
        surfaceWidthPx = max(0, widthPx)
        surfaceHeightPx = max(0, heightPx)
    }

    fun updateVisibleArea(rect: Rect?) {
        visibleArea = rect?.let { Rect(it) }
    }

    fun onUserGesture() {
        isFollowingUser = false
    }

    fun onRoutePreviewRequested() {
        isFollowingUser = false
    }

    fun resumeFollowing() {
        isFollowingUser = true
    }

    private fun lerp(from: Double, to: Double, fraction: Double): Double {
        return from + (to - from) * fraction.coerceIn(0.0, 1.0)
    }

    fun computeWazeTargets(
        speedMps: Float,
        distanceToNextManeuverMeters: Double?,
        isNavigating: Boolean,
        junctionCloseUpState: JunctionCloseUpState = JunctionCloseUpState()
    ): Pair<Double, Double> {
        val speedMph = max(0.0, speedMps.toDouble() * MPS_TO_MPH)

        val rawBaseZoom = when {
            speedMph <= 25.0 -> ZOOM_RESIDENTIAL
            speedMph < 29.0 -> lerp(ZOOM_RESIDENTIAL, ZOOM_CITY, (speedMph - 25.0) / 4.0)
            speedMph <= 45.0 -> ZOOM_CITY
            speedMph < 49.0 -> lerp(ZOOM_CITY, ZOOM_HIGHWAY, (speedMph - 45.0) / 4.0)
            else -> ZOOM_HIGHWAY
        }
        val baseZoom = if (isNavigating && is3DEnabled) {
            rawBaseZoom + ACTIVE_3D_ZOOM_BOOST
        } else {
            rawBaseZoom
        }

        val baseTilt = if (!is3DEnabled) {
            0.0
        } else if (speedMph <= STOPPED_TILT_MAX_MPH) {
            TILT_STOPPED
        } else if (speedMph < DRIVING_TILT_FULL_MPH) {
            lerp(
                TILT_STOPPED,
                TILT_DRIVING,
                (speedMph - STOPPED_TILT_MAX_MPH) /
                        (DRIVING_TILT_FULL_MPH - STOPPED_TILT_MAX_MPH)
            )
        } else {
            TILT_DRIVING
        }

        val junctionCloseUpActive = junctionCloseUpState.active &&
            isNavigating && isFollowingUser && is3DEnabled
        fun finishTargets(zoom: Double, tilt: Double): Pair<Double, Double> {
            val clampedZoom = zoom.coerceIn(MIN_ZOOM, MAX_NAV_ZOOM)
            val clampedTilt = if (is3DEnabled) tilt.coerceIn(0.0, MAX_TILT) else 0.0
            if (!junctionCloseUpActive) return clampedZoom to clampedTilt
            val closeUpMaxZoom = visibleAreaMaxNavZoom()
            val closeUpZoom = (clampedZoom + JUNCTION_CLOSE_UP_ZOOM_BOOST)
                .coerceIn(MIN_ZOOM, minOf(MAX_NAV_ZOOM, closeUpMaxZoom))
            return closeUpZoom to JUNCTION_CLOSE_UP_TILT.coerceIn(0.0, MAX_TILT)
        }

        val maneuverDistance = distanceToNextManeuverMeters
        val inManeuverZone = isNavigating &&
                maneuverDistance != null &&
                maneuverDistance in 0.0..MANEUVER_PUNCH_DISTANCE_M

        if (!inManeuverZone) {
            val targetZoom = baseZoom.coerceIn(MIN_ZOOM, MAX_NAV_ZOOM)
            val targetTilt = if (is3DEnabled) baseTilt.coerceIn(0.0, MAX_TILT) else 0.0
            return finishTargets(targetZoom, targetTilt)
        }

        val closeness = 1.0 - (maneuverDistance!! / MANEUVER_PUNCH_DISTANCE_M).coerceIn(0.0, 1.0)
        val strength = closeness * closeness * (3.0 - 2.0 * closeness)
        val maneuverZoom = maxOf(baseZoom + 0.7, ZOOM_MANEUVER)
        val maneuverTilt = if (is3DEnabled) TILT_MANEUVER else 0.0

        val targetZoom = lerp(baseZoom, maneuverZoom, strength)
        val targetTilt = lerp(baseTilt, maneuverTilt, strength)

        return finishTargets(targetZoom, targetTilt)
    }

    private fun visibleAreaMaxNavZoom(): Double {
        val rect = visibleArea ?: return MAX_NAV_ZOOM
        if (surfaceWidthPx <= 0 || surfaceHeightPx <= 0) return MAX_NAV_ZOOM
        val visibleW = rect.width().coerceAtLeast(0)
        val visibleH = rect.height().coerceAtLeast(0)
        if (visibleW <= 0 || visibleH <= 0) return MAX_NAV_ZOOM
        val widthFraction = visibleW.toDouble() / surfaceWidthPx.toDouble()
        val heightFraction = visibleH.toDouble() / surfaceHeightPx.toDouble()
        val visibleFraction = minOf(1.0, widthFraction, heightFraction)
        if (visibleFraction >= SPLIT_SCREEN_FULL_VISIBLE_FRACTION) return MAX_NAV_ZOOM
        val reduction = (SPLIT_SCREEN_FULL_VISIBLE_FRACTION - visibleFraction) *
            SPLIT_SCREEN_ZOOM_REDUCTION
        return (MAX_NAV_ZOOM - reduction).coerceIn(ZOOM_HIGHWAY, MAX_NAV_ZOOM)
    }

    fun computePadding(): CameraPaddingInsets {
        val w = surfaceWidthPx
        val h = surfaceHeightPx
        if (w <= 0 || h <= 0) {
            return CameraPaddingInsets(0, 0, 0, 0)
        }

        val rect = visibleArea
        val hasValidRect = rect != null && rect.width() > 0 && rect.height() > 0

        val safeLeft = if (hasValidRect) rect.left.coerceIn(0, w / 2) else 0
        val safeTop = if (hasValidRect) rect.top.coerceIn(0, h / 2) else 0
        val safeRight = if (hasValidRect) (w - rect.right).coerceIn(0, w / 2) else 0
        val safeBottom = if (hasValidRect) (h - rect.bottom).coerceIn(0, h / 2) else 0

        val visibleW = (w - safeLeft - safeRight).coerceAtLeast(0)
        val visibleH = (h - safeTop - safeBottom).coerceAtLeast(0)

        val drivingFollow = isFollowingUser && is3DEnabled
        val extraTop = if (drivingFollow) {
            (visibleH * PUCK_TOP_PADDING_FRACTION).toInt()
        } else {
            0
        }
        val carLeftPad = if (drivingFollow) {
            (visibleW * CAR_LEFT_PADDING_FRACTION).toInt()
        } else {
            0
        }

        return CameraPaddingInsets(
            left = (safeLeft + carLeftPad).coerceIn(0, w / 2),
            top = (safeTop + extraTop).coerceIn(0, (h * 0.75).toInt()),
            right = safeRight,
            bottom = safeBottom
        )
    }

    fun projectOntoSegment(
        pointLat: Double,
        pointLng: Double,
        originLat: Double,
        originLng: Double,
        start: GeoPoint,
        end: GeoPoint,
        metersPerDegLat: Double,
        metersPerDegLng: Double
    ): SegmentProjection {
        val px = (pointLng - originLng) * metersPerDegLng
        val py = (pointLat - originLat) * metersPerDegLat
        val ax = (start.longitude - originLng) * metersPerDegLng
        val ay = (start.latitude - originLat) * metersPerDegLat
        val bx = (end.longitude - originLng) * metersPerDegLng
        val by = (end.latitude - originLat) * metersPerDegLat

        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        val t = if (lenSq > 1e-6) {
            (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        val projX = ax + t * dx
        val projY = ay + t * dy
        val distSq = (px - projX) * (px - projX) + (py - projY) * (py - projY)
        return SegmentProjection(
            t = t,
            projectedLat = originLat + projY / metersPerDegLat,
            projectedLng = originLng + projX / metersPerDegLng,
            distSqMeters = distSq
        )
    }

    fun clipRouteBehindPuck(
        puckPos: LatLng,
        waypoints: List<GeoPoint>
    ): List<GeoPoint> {
        if (waypoints.size < 2) return waypoints

        val latRad = Math.toRadians(puckPos.latitude)
        val metersPerDegLat = 111_132.92 - 559.82 * cos(2.0 * latRad) +
                1.175 * cos(4.0 * latRad)
        val metersPerDegLng = 111_412.84 * cos(latRad) -
                93.5 * cos(3.0 * latRad)
        if (abs(metersPerDegLng) < 1.0) return waypoints

        val originLat = waypoints.first().latitude
        val originLng = waypoints.first().longitude

        var bestSegIdx = 0
        var bestProjection: SegmentProjection? = null

        for (i in 0 until waypoints.lastIndex) {
            val proj = projectOntoSegment(
                pointLat = puckPos.latitude,
                pointLng = puckPos.longitude,
                originLat = originLat,
                originLng = originLng,
                start = waypoints[i],
                end = waypoints[i + 1],
                metersPerDegLat = metersPerDegLat,
                metersPerDegLng = metersPerDegLng
            )
            if (bestProjection == null || proj.distSqMeters < bestProjection.distSqMeters) {
                bestSegIdx = i
                bestProjection = proj
            }
        }

        val best = bestProjection ?: return waypoints
        if (best.distSqMeters > MAX_ROUTE_CLIP_DIST_SQ) {
            return waypoints
        }

        val clippedStart = GeoPoint(best.projectedLat, best.projectedLng)

        val result = ArrayList<GeoPoint>(waypoints.size - bestSegIdx + 1)
        result.add(clippedStart)
        for (i in (bestSegIdx + 1) until waypoints.size) {
            val candidate = waypoints[i]
            val dLat = (candidate.latitude - clippedStart.latitude) * metersPerDegLat
            val dLng = (candidate.longitude - clippedStart.longitude) * metersPerDegLng
            if (dLat * dLat + dLng * dLng > 4.0) {
                result.add(candidate)
            }
        }
        if (result.size < 2) {
            result.add(waypoints.last())
        }
        return result
    }

    fun buildBounds(points: List<LatLng>): LatLngBounds? {
        if (points.isEmpty()) return null
        val builder = LatLngBounds.Builder()
        for (pt in points) {
            builder.include(pt)
        }
        return try {
            builder.build()
        } catch (_: Exception) {
            null
        }
    }

    fun shortestAngleDelta(fromDeg: Double, toDeg: Double): Double {
        var diff = ((toDeg - fromDeg + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
        if (diff < -180.0) diff += 360.0
        return diff
    }

    companion object {
        const val MIN_ZOOM: Double = 4.0
        const val MAX_ZOOM: Double = 19.60
        const val MAX_NAV_ZOOM: Double = 19.20
        const val MAX_TILT: Double = 60.0

        // Close-up Waze-like car display framing
        const val PUCK_TOP_PADDING_FRACTION: Double = 0.50
        const val ACTIVE_3D_ZOOM_BOOST: Double = 0.8
        const val CAR_LEFT_PADDING_FRACTION: Double = 0.04
        const val ZOOM_RESIDENTIAL: Double = 17.4
        const val ZOOM_CITY: Double = 16.7
        const val ZOOM_HIGHWAY: Double = 15.8
        const val ZOOM_MANEUVER: Double = 18.4
        const val JUNCTION_CLOSE_UP_ZOOM_BOOST: Double = 0.9
        const val JUNCTION_CLOSE_UP_TILT: Double = 45.0
        const val SPLIT_SCREEN_FULL_VISIBLE_FRACTION: Double = 0.75
        const val SPLIT_SCREEN_ZOOM_REDUCTION: Double = 4.0

        const val TILT_STOPPED: Double = 48.0
        const val TILT_DRIVING: Double = 60.0
        const val TILT_MANEUVER: Double = 55.0
        const val STOPPED_TILT_MAX_MPH: Double = 3.0
        const val DRIVING_TILT_FULL_MPH: Double = 15.0
        const val MANEUVER_PUNCH_DISTANCE_M: Double = 150.0
        const val MPS_TO_MPH: Double = 2.236936
        private const val MAX_ROUTE_CLIP_DIST_SQ: Double = 35.0 * 35.0
    }
}