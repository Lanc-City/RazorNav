package com.example.razornav.map

import android.graphics.Rect
import com.example.razornav.routing.GeoPoint
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds

data class CameraPaddingInsets(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
)

data class SegmentProjection(
    val t: Double,
    val projectedLat: Double,
    val projectedLng: Double,
    val distSqMeters: Double
)

class RazorNavCameraController {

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

    fun computeWazeTargets(
        speedMps: Float,
        distanceToNextManeuverMeters: Double?,
        isNavigating: Boolean
    ): Pair<Double, Double> {
        if (!isNavigating) {
            return 16.50 to (if (is3DEnabled) 20.0 else 0.0)
        }

        val speedMph = max(0.0, speedMps.toDouble() * MPS_TO_MPH)

        val baseZoom = when {
            speedMph < 15.0 -> 17.85
            speedMph < 45.0 -> 17.85 - ((speedMph - 15.0) / 30.0) * 0.80
            speedMph < 70.0 -> 17.05 - ((speedMph - 45.0) / 25.0) * 0.95
            else -> 16.10
        }

        val baseTilt = if (!is3DEnabled) {
            0.0
        } else {
            when {
                speedMph < 30.0 -> 60.0
                speedMph < 60.0 -> 60.0 - ((speedMph - 30.0) / 30.0) * 3.0
                else -> 57.0
            }
        }

        val (proximityZoom, proximityTilt) = if (
            speedMph >= 2.0 &&
            distanceToNextManeuverMeters != null &&
            distanceToNextManeuverMeters in 10.0..150.0
        ) {
            val proximity = 1.0 - (distanceToNextManeuverMeters / 150.0)
            (proximity * 0.20) to (-proximity * 1.5)
        } else {
            0.0 to 0.0
        }

        val targetZoom = (baseZoom + proximityZoom).coerceIn(MIN_ZOOM, MAX_NAV_ZOOM)
        val targetTilt = if (is3DEnabled) (baseTilt + proximityTilt).coerceIn(0.0, MAX_TILT) else 0.0

        return targetZoom to targetTilt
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

        val extraTopForLookahead = if (isNavigating && is3DEnabled) {
            val visibleH = (h - safeTop - safeBottom).coerceAtLeast(0)
            (visibleH * 0.42).toInt().coerceAtMost((h * 0.55).toInt())
        } else {
            0
        }

        return CameraPaddingInsets(
            left = safeLeft,
            top = (safeTop + extraTopForLookahead).coerceIn(0, (h * 0.70).toInt()),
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
        const val MAX_ZOOM: Double = 18.60
        const val MAX_NAV_ZOOM: Double = 18.20
        const val MAX_TILT: Double = 60.0
        const val MPS_TO_MPH: Double = 2.236936
        const val HEADING_FREEZE_SPEED_MPS: Float = 1.2f
        const val STATIONARY_ENTER_SPEED_MPS: Float = 0.7f
        const val STATIONARY_EXIT_SPEED_MPS: Float = 1.2f
        const val BEARING_UPDATE_THRESHOLD_DEG: Double = 3.5
        const val ZOOM_UPDATE_THRESHOLD: Double = 0.14
        const val TILT_UPDATE_THRESHOLD_DEG: Double = 2.0
        const val POSITION_UPDATE_THRESHOLD_METERS: Double = 2.0
        private const val MAX_ROUTE_CLIP_DIST_SQ: Double = 35.0 * 35.0
    }
}