package com.example.razornav.map

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sinh
import kotlin.math.tan

/**
 * Driving camera rules ported from kite-maps (NavZoom, MapCam and NavGlide).
 * It keeps free-drive, active navigation, route preview, padding and recenter
 * behaviour in one pure place for the phone and Android Auto controllers.
 */
enum class DrivingMapZoom(val title: String, val scale: Double) {
    CLOSER("Closer", 0.7),
    NORMAL("Normal", 1.0),
    WIDER("Wider", 1.4);

    companion object {
        fun of(name: String?): DrivingMapZoom =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: NORMAL
    }
}

/** Which way the map looks: tilted, flat, or flat with north up. */
enum class DrivingMapLook {
    TILTED, FLAT, NORTH;

    val next: DrivingMapLook
        get() = when (this) {
            TILTED -> FLAT
            FLAT -> NORTH
            NORTH -> TILTED
        }

    companion object {
        fun of(name: String?): DrivingMapLook =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: TILTED
    }
}

/** Phone map 2D/3D button state: 3D keeps the driving tilt, 2D flattens to 0°. */
enum class DrivingMapDimension(val label: String) {
    THREE_D("3D"),
    TWO_D("2D");

    val is3D: Boolean get() = this == THREE_D
    val next: DrivingMapDimension get() = if (this == THREE_D) TWO_D else THREE_D
    val look: DrivingMapLook get() = if (this == THREE_D) DrivingMapLook.TILTED else DrivingMapLook.FLAT

    companion object {
        fun of(is3D: Boolean): DrivingMapDimension = if (is3D) THREE_D else TWO_D
        fun of(name: String?): DrivingMapDimension =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: THREE_D
    }
}

/** Maneuver kinds that change the kite-maps driving view. */
enum class DrivingManeuverType {
    STRAIGHT, TURN, ROUNDABOUT, ARRIVE, DEPART, UNKNOWN
}

/** Meters across the screen and camera pitch in degrees. */
data class DrivingView(
    val acrossMeters: Double,
    val pitchDegrees: Double
)

/** MapLibre zoom and tilt for the camera. */
data class DrivingCameraTarget(
    val zoom: Double,
    val tilt: Double
)

/** Result of fitting a route preview into the visible viewport. */
data class PreviewCamera(
    val latitude: Double,
    val longitude: Double,
    val zoom: Double
)

/** Left, top, right and bottom camera padding in screen pixels. */
data class ViewportPadding(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
)

object DrivingCameraConfig {
    /** The driving map sits much closer than the raw speed view; same share as kite-maps. */
    const val CLOSE = 0.26
    const val CLOSEST = 110.0

    /** Where zoom starts closing in before a turn, and where it is fully in. */
    const val NEAR_START = 300.0
    const val NEAR_END = 60.0

    const val MIN_ZOOM = 1.0
    const val MAX_ZOOM = 20.0
    const val MAX_PREVIEW_ZOOM = 17.5
    const val PITCHED_ZOOM_BOOST = 0.35
    const val DEFAULT_WIDTH_DP = 400.0

    /** Free-drive camera: same trip curve, pulled back with speed. */
    const val FREE_DRIVE_BASE_METERS = 240.0
    const val FREE_DRIVE_ACROSS_FACTOR = 1.3

    /** Phone following view: puck sits 70% down, with a 170 dp bottom inset. */
    const val PHONE_TOP_FRACTION = 0.7
    const val PHONE_BOTTOM_INSET_DP = 170.0
    const val SHORT_SCREEN_DP = 500.0
    const val SHORT_SCREEN_RESERVE_DP = 100.0

    /** Car following view: puck goes 45% into the clear part, plus a 24 dp inset. */
    const val CAR_TOP_FRACTION = 0.45
    const val CAR_BOTTOM_INSET_DP = 24.0

    /** Animation time constants from kite-maps NavGlide (seconds). */
    const val ZOOM_IN_TIME_SECONDS = 1.0
    const val ZOOM_OUT_TIME_SECONDS = 2.0
    const val BEARING_TIME_SECONDS = 0.4
    const val TARGET_TIME_SECONDS = 0.35

    /** The raw speed and next-turn view, before the close share is applied. */
    fun view(
        speedMps: Double,
        toNextMeters: Double?,
        next: DrivingManeuverType?,
        driving: Boolean
    ): DrivingView {
        if (!driving) return DrivingView(300.0, 50.0)
        val v = max(0.0, speedMps)
        var across = min(1400.0, max(450.0, 300 + v * 30))
        var pitch = 50.0
        if (toNextMeters != null && next != null) {
            val d = toNextMeters
            val turning = next != DrivingManeuverType.STRAIGHT &&
                next != DrivingManeuverType.ARRIVE &&
                next != DrivingManeuverType.DEPART &&
                next != DrivingManeuverType.UNKNOWN
            if (turning && d < NEAR_START) {
                // 1 at 300 m out, 0 from 60 m in: slide from the normal view to the close one.
                val f = max(0.0, min(1.0, (d - NEAR_END) / (NEAR_START - NEAR_END)))
                val close = max(330.0, v * 14)
                if (close < across) across = close + (across - close) * f
                pitch = 35 + 15 * f
            } else {
                // A long way to the next turn: pull back and look further ahead.
                val f = max(0.0, min(1.0, (d - 600) / 800))
                across = min(1800.0, across * (1 + 0.25 * f))
                pitch = 50 + 5 * f
            }
            // Close to a roundabout, the whole of it and its exits fill the view.
            if (next == DrivingManeuverType.ROUNDABOUT && d < 350) across = min(across, 380.0)
        }
        return DrivingView(across, pitch)
    }

    /** Apply the close share, zoom preset and 3D/2D/north look, same as kite-maps. */
    fun applying(view: DrivingView, zoom: DrivingMapZoom, look: DrivingMapLook): DrivingView =
        DrivingView(
            acrossMeters = max(CLOSEST, view.acrossMeters * CLOSE) * zoom.scale,
            pitchDegrees = if (look == DrivingMapLook.TILTED) view.pitchDegrees else 0.0
        )

    /** Same as [applying] using the phone 2D/3D button state. */
    fun applying(view: DrivingView, zoom: DrivingMapZoom, dimension: DrivingMapDimension): DrivingView =
        applying(view, zoom, dimension.look)

    /** Pitch for the current 2D/3D button state. 2D is always flat (0°). */
    fun pitchFor(view: DrivingView, dimension: DrivingMapDimension): Double =
        if (dimension.is3D) view.pitchDegrees else 0.0

    /** The MapLibre zoom at which [meters] fill [widthDp] of screen at latitude [lat]. */
    fun zoomFor(meters: Double, lat: Double, widthDp: Float = DEFAULT_WIDTH_DP.toFloat()): Double {
        val z = log2(
            40_075_016.686 * cos(lat * PI / 180.0) * widthDp /
                (512.0 * max(meters, 1.0))
        )
        return z.coerceIn(MIN_ZOOM, MAX_ZOOM)
    }

    /** Active navigation target: speed and next turn decide zoom and pitch. */
    fun activeTargets(
        speedMps: Double,
        toNextMeters: Double?,
        next: DrivingManeuverType,
        latitude: Double,
        zoom: DrivingMapZoom = DrivingMapZoom.NORMAL,
        look: DrivingMapLook = DrivingMapLook.TILTED,
        widthDp: Float = DEFAULT_WIDTH_DP.toFloat()
    ): DrivingCameraTarget {
        val applied = applying(view(speedMps, toNextMeters, next, driving = true), zoom, look)
        return DrivingCameraTarget(
            zoom = (zoomFor(applied.acrossMeters, latitude, widthDp) + PITCHED_ZOOM_BOOST)
                .coerceIn(MIN_ZOOM, MAX_ZOOM),
            tilt = applied.pitchDegrees
        )
    }

    /** Free-drive target: same speed curve, pulled back with speed like a trip. */
    fun freeDriveTargets(
        speedMps: Double,
        latitude: Double,
        zoom: DrivingMapZoom = DrivingMapZoom.NORMAL,
        look: DrivingMapLook = DrivingMapLook.TILTED,
        widthDp: Float = DEFAULT_WIDTH_DP.toFloat()
    ): DrivingCameraTarget {
        val trip = applying(view(speedMps, null, null, driving = true), zoom, look)
        val across = max(FREE_DRIVE_BASE_METERS * zoom.scale, trip.acrossMeters * FREE_DRIVE_ACROSS_FACTOR)
        return DrivingCameraTarget(
            zoom = (zoomFor(across, latitude, widthDp) + PITCHED_ZOOM_BOOST)
                .coerceIn(MIN_ZOOM, MAX_ZOOM),
            tilt = trip.pitchDegrees
        )
    }

    /**
     * Following camera padding. The phone puts the puck 70% down with a 170 dp
     * bottom inset; Android Auto puts it 45% into the clear area with a 24 dp
     * bottom inset. When following is off, only the safe visible insets apply.
     */
    fun followingPadding(
        surfaceWidthPx: Int,
        surfaceHeightPx: Int,
        safeLeftPx: Int,
        safeTopPx: Int,
        safeRightPx: Int,
        safeBottomPx: Int,
        isPhone: Boolean,
        density: Float,
        following: Boolean = true,
        northBlend: Double = 0.0
    ): ViewportPadding {
        if (surfaceWidthPx <= 0 || surfaceHeightPx <= 0) return ViewportPadding(0, 0, 0, 0)
        val d = max(0.5f, density).toDouble()
        val left = safeLeftPx.coerceIn(0, surfaceWidthPx / 2)
        val topSafe = safeTopPx.coerceIn(0, surfaceHeightPx / 2)
        val right = safeRightPx.coerceIn(0, surfaceWidthPx / 2)
        val bottomSafe = safeBottomPx.coerceIn(0, surfaceHeightPx / 2)
        if (!following) return ViewportPadding(left, topSafe, right, bottomSafe)

        val visibleW = (surfaceWidthPx - left - right).coerceAtLeast(0)
        val visibleH = (surfaceHeightPx - topSafe - bottomSafe).coerceAtLeast(0)
        val north = northBlend.coerceIn(0.0, 1.0)
        if (isPhone) {
            val heightDp = visibleH / d
            val topInsetDp = if (heightDp < SHORT_SCREEN_DP) {
                max(
                    0.0,
                    min(
                        heightDp * PHONE_TOP_FRACTION,
                        heightDp - PHONE_BOTTOM_INSET_DP - SHORT_SCREEN_RESERVE_DP
                    )
                )
            } else {
                heightDp * PHONE_TOP_FRACTION
            }
            return ViewportPadding(
                left = left,
                top = (topSafe + topInsetDp * d * (1.0 - north)).toInt().coerceAtLeast(0),
                right = right,
                bottom = (bottomSafe + PHONE_BOTTOM_INSET_DP * d).toInt().coerceAtLeast(0)
            )
        }
        // Android Auto: on a wide screen the turn card sits at the side, so the
        // arrow goes low in the part left clear, same as kite-maps carInsets.
        return ViewportPadding(
            left = left,
            top = (topSafe + visibleH * CAR_TOP_FRACTION * (1.0 - north)).toInt().coerceAtLeast(0),
            right = right,
            bottom = (bottomSafe + CAR_BOTTOM_INSET_DP * d).toInt().coerceAtLeast(0)
        )
    }

    /**
     * Fits a route preview into the viewport with given padding, caps zoom at
     * 17.5 and returns a flat, north-up target (kite-maps MapCam.fit).
     */
    fun previewCamera(
        south: Double,
        west: Double,
        north: Double,
        east: Double,
        viewportWidthPx: Int,
        viewportHeightPx: Int,
        leftPadPx: Int = 0,
        topPadPx: Int = 0,
        rightPadPx: Int = 0,
        bottomPadPx: Int = 0
    ): PreviewCamera? {
        if (viewportWidthPx <= 0 || viewportHeightPx <= 0) return null
        if (south > north || west > east) return null
        val availW = (viewportWidthPx - leftPadPx - rightPadPx).coerceAtLeast(1)
        val availH = (viewportHeightPx - topPadPx - bottomPadPx).coerceAtLeast(1)
        val xW = mercatorX(west)
        var xE = mercatorX(east)
        if (xE < xW) xE += 1.0
        val yN = mercatorY(north)
        val yS = mercatorY(south)
        val dx = (xE - xW).coerceAtLeast(1e-12)
        val dy = (yS - yN).coerceAtLeast(1e-12)
        val zx = log2(availW / (512.0 * dx))
        val zy = log2(availH / (512.0 * dy))
        val zoom = min(zx, zy).coerceIn(MIN_ZOOM, MAX_PREVIEW_ZOOM)
        val cx = ((xW + xE) / 2.0) % 1.0
        val cy = (yN + yS) / 2.0
        val lat = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * cy))))
        val lon = cx * 360.0 - 180.0
        return PreviewCamera(lat, lon, zoom)
    }

    private fun mercatorX(lon: Double): Double = (lon + 180.0) / 360.0

    private fun mercatorY(lat: Double): Double {
        val clamped = lat.coerceIn(-85.05112878, 85.05112878)
        val rad = Math.toRadians(clamped)
        return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0
    }
}
