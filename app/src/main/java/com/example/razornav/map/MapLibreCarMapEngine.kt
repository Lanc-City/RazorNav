@file:Suppress("SpellCheckingInspection")

package com.example.razornav.map

import android.animation.ValueAnimator
import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.car.app.SurfaceContainer
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import androidx.core.view.isVisible
import com.example.razornav.R
import com.example.razornav.data.SettingsManager
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.PlaceCandidate
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

class MapLibreCarMapEngine(
    private val context: Context,
    styleUrl: String = DEFAULT_OSM_STYLE_URL
) : CarMapEngine {

    private data class TurnArrowPoint(
        val location: GeoPoint,
        val bearingDeg: Double
    )

    private data class CameraPadding(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var mapView: MapView? = null
    private var mapLibreMap: MapLibreMap? = null
    private var activeStyle: Style? = null
    private var styleGeneration: Int = 0
    private var motionAnimator: ValueAnimator? = null

    private var surfaceWidthPx: Int = 0
    private var surfaceHeightPx: Int = 0
    private var lastVisibleArea: Rect? = null

    private var speedClusterContainer: LinearLayout? = null
    private var speedValueView: TextView? = null
    private var speedPillBackground: GradientDrawable? = null
    private var speedLimitSignView: LinearLayout? = null
    private var speedLimitValueView: TextView? = null
    private var pendingSpeedMph: Double? = null
    private var pendingSpeedLimitMph: Double? = null
    private var speedAlertThresholdMph: Int = SettingsManager.DEFAULT_SPEED_THRESHOLD_MPH

    private var tripBannerContainer: LinearLayout? = null
    private var tripEtaView: TextView? = null
    private var tripSummaryView: TextView? = null
    private var tripDestinationView: TextView? = null
    private var tripBannerActive: Boolean = false
    private var pendingTripEta: String? = null
    private var pendingTripSummary: String? = null
    private var pendingTripDestination: String? = null

    private var currentLatLng: LatLng = LatLng(40.0379, -76.3055)
    private var currentBearing: Double = 0.0
    private var followLocation: Boolean = true
    private var currentStyleUrl: String = styleUrl
    private var darkModeLightsEnabled: Boolean = true
    private var fullRouteWaypoints: List<GeoPoint> = emptyList()
    private var currentRouteWaypoints: List<GeoPoint> = emptyList()
    private var trafficSignalPoints: List<GeoPoint> = emptyList()
    private var savedHomePlace: PlaceCandidate? = null
    private var savedWorkPlace: PlaceCandidate? = null

    init {
        MapLibre.getInstance(context)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()

    private fun bearingBetween(from: GeoPoint, to: GeoPoint): Double {
        val lat1 = Math.toRadians(from.latitude)
        val lat2 = Math.toRadians(to.latitude)
        val dLon = Math.toRadians(to.longitude - from.longitude)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    private fun distanceMetersBetween(a: GeoPoint, b: GeoPoint): Double {
        val locA = Location("").apply {
            latitude = a.latitude
            longitude = a.longitude
        }
        val locB = Location("").apply {
            latitude = b.latitude
            longitude = b.longitude
        }
        return locA.distanceTo(locB).toDouble()
    }

    private fun extractTurnArrowPoints(waypoints: List<GeoPoint>): List<TurnArrowPoint> {
        if (waypoints.size < 3) return emptyList()
        val arrows = mutableListOf<TurnArrowPoint>()
        for (i in 1 until waypoints.lastIndex) {
            val prev = waypoints[i - 1]
            val curr = waypoints[i]
            val next = waypoints[i + 1]
            if (distanceMetersBetween(prev, curr) < 6.0 || distanceMetersBetween(curr, next) < 6.0) {
                continue
            }
            val incoming = bearingBetween(prev, curr)
            val outgoing = bearingBetween(curr, next)
            val turnAngle = abs(((outgoing - incoming + 540.0) % 360.0) - 180.0)
            if (turnAngle >= 25.0) {
                if (arrows.none { existing -> distanceMetersBetween(existing.location, curr) < 20.0 }) {
                    arrows.add(TurnArrowPoint(location = curr, bearingDeg = outgoing))
                }
            }
        }
        return arrows
    }

    private fun resolveHeadingForLocation(target: LatLng, gpsBearing: Float?): Double {
        if (gpsBearing != null && gpsBearing >= 0f) {
            return gpsBearing.toDouble()
        }
        val movedMeters = distanceMetersBetween(
            GeoPoint(currentLatLng.latitude, currentLatLng.longitude),
            GeoPoint(target.latitude, target.longitude)
        )
        if (movedMeters >= 2.0) {
            return bearingBetween(
                GeoPoint(currentLatLng.latitude, currentLatLng.longitude),
                GeoPoint(target.latitude, target.longitude)
            )
        }
        if (currentRouteWaypoints.size >= 2) {
            for (i in 0 until currentRouteWaypoints.lastIndex) {
                if (distanceMetersBetween(currentRouteWaypoints[i], currentRouteWaypoints[i + 1]) >= 15.0) {
                    return bearingBetween(currentRouteWaypoints[i], currentRouteWaypoints[i + 1])
                }
            }
        }
        return currentBearing
    }

    private fun resolveDrivingZoom(speedMph: Double?, movedMeters: Double): Double {
        val effectiveSpeed = when {
            speedMph != null && speedMph >= 0.0 -> speedMph
            movedMeters > 0.5 -> movedMeters * 2.23694
            else -> 0.0
        }
        return if (effectiveSpeed >= 5.0) DRIVING_ACTIVE_ZOOM else DRIVING_CAMERA_ZOOM
    }

    private fun offsetTargetAhead(
        origin: LatLng,
        bearingDeg: Double,
        distanceMeters: Double = CAMERA_LOOK_AHEAD_METERS
    ): LatLng {
        val rect = lastVisibleArea
        val effectiveLookAhead = if (rect != null && rect.width() > 0 && surfaceWidthPx > 0 && rect.width() < (surfaceWidthPx * 0.55f)) {
            distanceMeters * 0.45
        } else {
            distanceMeters
        }
        val earthRadius = 6_371_000.0
        val angularDist = effectiveLookAhead / earthRadius
        val bearingRad = Math.toRadians(bearingDeg)
        val lat1 = Math.toRadians(origin.latitude)
        val lon1 = Math.toRadians(origin.longitude)

        val lat2 = asin(
            sin(lat1) * cos(angularDist) +
                    cos(lat1) * sin(angularDist) * cos(bearingRad)
        )
        val lon2 = lon1 + atan2(
            sin(bearingRad) * sin(angularDist) * cos(lat1),
            cos(angularDist) - sin(lat1) * sin(lat2)
        )
        return LatLng(Math.toDegrees(lat2), Math.toDegrees(lon2))
    }

    private fun computeVisibleCameraPadding(): CameraPadding {
        val rect = lastVisibleArea
        if (rect == null || surfaceWidthPx <= 0 || surfaceHeightPx <= 0 || rect.width() <= 0 || rect.height() <= 0) {
            return CameraPadding(0, 0, 0, 0)
        }
        val padLeft = rect.left.coerceIn(0, (surfaceWidthPx - 1).coerceAtLeast(0))
        val padTop = rect.top.coerceIn(0, (surfaceHeightPx - 1).coerceAtLeast(0))
        val padRight = (surfaceWidthPx - rect.right).coerceIn(0, (surfaceWidthPx - padLeft - 1).coerceAtLeast(0))
        val padBottom = (surfaceHeightPx - rect.bottom).coerceIn(0, (surfaceHeightPx - padTop - 1).coerceAtLeast(0))
        return CameraPadding(padLeft, padTop, padRight, padBottom)
    }

    @Suppress("DEPRECATION")
    private fun applyVisibleAreaCameraPadding() {
        val map = mapLibreMap ?: return
        val (padLeft, padTop, padRight, padBottom) = computeVisibleCameraPadding()
        map.setPadding(padLeft, padTop, padRight, padBottom)
    }

    override fun updateTurnBanner(instruction: String?, distanceText: String?) {
        // Turn banner rendering is handled natively by Android Auto's NavigationTemplate
        // RoutingInfo card to prevent overlapping host controls or split-screen media panels.
    }

    override fun updateVisibleArea(visibleArea: Rect) {
        lastVisibleArea = Rect(visibleArea)
        mainHandler.post {
            applySpeedClusterPlacement()
            applyTripBannerPlacement()
            applyVisibleAreaCameraPadding()
            if (followLocation) {
                val lookAheadTarget = offsetTargetAhead(currentLatLng, currentBearing)
                val (padLeft, padTop, padRight, padBottom) = computeVisibleCameraPadding()
                mapLibreMap?.moveCamera(
                    CameraUpdateFactory.newCameraPosition(
                        CameraPosition.Builder()
                            .target(lookAheadTarget)
                            .zoom(mapLibreMap?.cameraPosition?.zoom ?: DRIVING_CAMERA_ZOOM)
                            .bearing(currentBearing)
                            .tilt(DRIVING_CAMERA_TILT)
                            .padding(
                                padLeft.toDouble(),
                                padTop.toDouble(),
                                padRight.toDouble(),
                                padBottom.toDouble()
                            )
                            .build()
                    )
                )
            }
        }
    }

    private fun buildTripBanner(displayContext: Context): LinearLayout {
        val pillBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(16).toFloat()
            setColor("#F0181A1F".toColorInt())
            setStroke(dp(1), "#2E3440".toColorInt())
        }

        // Primary row: prominent green duration + distance (Google Maps "11 min • 4.4 mi" style)
        val summaryView = TextView(displayContext).apply {
            setTextColor("#4ADE80".toColorInt())
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            includeFontPadding = false
        }

        // Secondary row: ETA clock + destination ("12:08 AM • PA Fitness")
        val etaView = TextView(displayContext).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            includeFontPadding = false
        }

        val destinationView = TextView(displayContext).apply {
            setTextColor("#9AA4B2".toColorInt())
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }

        val metaRow = LinearLayout(displayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                etaView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                destinationView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    leftMargin = dp(6)
                }
            )
        }

        val banner = LinearLayout(displayContext).apply {
            orientation = LinearLayout.VERTICAL
            background = pillBg
            setPadding(dp(14), dp(9), dp(14), dp(9))
            isClickable = false
            isFocusable = false
            isVisible = false
            addView(
                summaryView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                metaRow,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(2)
                }
            )
        }

        tripBannerContainer = banner
        tripEtaView = etaView
        tripSummaryView = summaryView
        tripDestinationView = destinationView
        applyTripBannerState()
        return banner
    }

    private fun applyTripBannerState() {
        val banner = tripBannerContainer ?: return
        val etaView = tripEtaView ?: return
        val summaryView = tripSummaryView ?: return
        val destView = tripDestinationView ?: return

        if (!tripBannerActive) {
            banner.isVisible = false
            return
        }

        val summary = pendingTripSummary.orEmpty()
        summaryView.text = summary
        summaryView.isVisible = summary.isNotBlank()

        val eta = pendingTripEta.orEmpty()
        etaView.text = eta
        etaView.isVisible = eta.isNotBlank()

        val dest = pendingTripDestination.orEmpty()
        destView.text = if (eta.isNotBlank() && dest.isNotBlank()) "•  $dest" else dest
        destView.isVisible = dest.isNotBlank()

        banner.isVisible = summaryView.isVisible || etaView.isVisible || destView.isVisible
        applyTripBannerPlacement()
    }

    private fun applyTripBannerPlacement() {
        val banner = tripBannerContainer ?: return
        if (!banner.isVisible) return
        val lp = banner.layoutParams as? FrameLayout.LayoutParams ?: return
        if (surfaceWidthPx <= 0 || surfaceHeightPx <= 0) return

        val rect = lastVisibleArea
        val hasValidRect = rect != null && rect.width() > dp(64) && rect.height() > dp(32)
        val isLandscape = surfaceWidthPx >= surfaceHeightPx
        val isRightSideSplitMap = hasValidRect && rect.left > (surfaceWidthPx * 0.50f)

        val targetLeft = when {
            isRightSideSplitMap -> rect.left + dp(8)
            isLandscape -> dp(84)
            else -> dp(12)
        }

        val safeTop = if (hasValidRect) rect.top else dp(12)
        val safeRight = if (hasValidRect) rect.right else surfaceWidthPx
        val safeBottom = if (hasValidRect) rect.bottom else surfaceHeightPx

        // Reserve room on the right so the trip banner never collides with the speed cluster
        val speedClusterReservedWidth = speedClusterContainer
            ?.takeIf { it.isVisible }
            ?.let { cluster ->
                cluster.measure(
                    View.MeasureSpec.makeMeasureSpec(surfaceWidthPx, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(surfaceHeightPx, View.MeasureSpec.AT_MOST)
                )
                cluster.measuredWidth + dp(18)
            } ?: dp(56)

        val maxBannerRight = (safeRight - speedClusterReservedWidth)
            .coerceAtLeast(targetLeft + dp(80))
        val maxAvailableWidth = (maxBannerRight - targetLeft)
            .coerceIn(dp(80), (surfaceWidthPx * 0.65f).toInt().coerceAtLeast(dp(80)))

        banner.measure(
            View.MeasureSpec.makeMeasureSpec(maxAvailableWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(surfaceHeightPx, View.MeasureSpec.AT_MOST)
        )
        val bannerW = banner.measuredWidth.coerceAtLeast(dp(64))
        val bannerH = banner.measuredHeight.coerceAtLeast(dp(32))

        val clampedLeft = targetLeft
            .coerceAtLeast(dp(8))
            .coerceAtMost((maxBannerRight - bannerW).coerceAtLeast(dp(8)))
        val targetTop = (safeBottom - dp(12) - bannerH)
            .coerceAtLeast(safeTop + dp(8))
            .coerceAtMost((surfaceHeightPx - bannerH - dp(8)).coerceAtLeast(dp(8)))

        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = clampedLeft
        lp.topMargin = targetTop
        lp.rightMargin = 0
        lp.bottomMargin = 0
        banner.layoutParams = lp
    }

    override fun updateTripBanner(
        active: Boolean,
        etaText: String?,
        summaryText: String?,
        destinationText: String?
    ) {
        tripBannerActive = active
        pendingTripEta = etaText
        pendingTripSummary = summaryText
        pendingTripDestination = destinationText
        mainHandler.post {
            applyTripBannerState()
        }
    }

    private fun applySpeedClusterPlacement() {
        val cluster = speedClusterContainer ?: return
        val lp = cluster.layoutParams as? FrameLayout.LayoutParams ?: return
        if (surfaceWidthPx <= 0 || surfaceHeightPx <= 0) return

        cluster.measure(
            View.MeasureSpec.makeMeasureSpec(surfaceWidthPx, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(surfaceHeightPx, View.MeasureSpec.AT_MOST)
        )
        val clusterW = cluster.measuredWidth.coerceAtLeast(dp(32))
        val clusterH = cluster.measuredHeight.coerceAtLeast(dp(32))

        val rect = lastVisibleArea
        val hasValidRect = rect != null && rect.width() > clusterW && rect.height() > clusterH

        val safeLeft = if (hasValidRect) rect.left else dp(16)
        val safeTop = if (hasValidRect) rect.top else dp(16)
        val safeRight = if (hasValidRect) rect.right else surfaceWidthPx
        val safeBottom = if (hasValidRect) rect.bottom else surfaceHeightPx

        val targetLeft = (safeRight - dp(10) - clusterW)
            .coerceIn(safeLeft + dp(8), (surfaceWidthPx - clusterW - dp(8)).coerceAtLeast(dp(8)))
        val targetTop = (safeBottom - dp(12) - clusterH)
            .coerceIn(safeTop + dp(8), (surfaceHeightPx - clusterH - dp(8)).coerceAtLeast(dp(8)))

        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = targetLeft
        lp.topMargin = targetTop
        cluster.layoutParams = lp
    }

    private fun buildSpeedCluster(displayContext: Context): LinearLayout {
        val circleDiameter = dp(32)
        val pillBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor("#121417".toColorInt())
            setStroke(dp(2), "#2E3440".toColorInt())
        }
        speedPillBackground = pillBg

        val speedNumber = TextView(displayContext).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
        }

        val mphLabel = TextView(displayContext).apply {
            text = displayContext.getString(R.string.hud_mph)
            setTextColor("#9AA4B2".toColorInt())
            textSize = 6.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
        }

        val speedPill = LinearLayout(displayContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = pillBg
            setPadding(0, 0, 0, 0)
            addView(speedNumber)
            addView(
                mphLabel,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }

        val signBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
            setStroke(dp(2), "#121417".toColorInt())
        }

        val signHeader = TextView(displayContext).apply {
            text = displayContext.getString(R.string.hud_speed_limit_label)
            setTextColor("#121417".toColorInt())
            textSize = 5.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }

        val signLimitNumber = TextView(displayContext).apply {
            setTextColor("#121417".toColorInt())
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
        }

        val limitSign = LinearLayout(displayContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = signBg
            setPadding(dp(2), dp(2), dp(2), dp(2))
            addView(signHeader)
            addView(
                signLimitNumber,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }

        val row = LinearLayout(displayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                speedPill,
                LinearLayout.LayoutParams(circleDiameter, circleDiameter)
            )
            addView(
                limitSign,
                LinearLayout.LayoutParams(circleDiameter, circleDiameter).apply {
                    leftMargin = dp(6)
                }
            )
        }

        speedClusterContainer = row
        speedValueView = speedNumber
        speedLimitSignView = limitSign
        speedLimitValueView = signLimitNumber
        applySpeedState()
        return row
    }

    private fun applySpeedState() {
        val speedTextView = speedValueView ?: return
        val limitSign = speedLimitSignView ?: return
        val limitTextView = speedLimitValueView ?: return
        val pillBg = speedPillBackground

        val speedMph = pendingSpeedMph
        val displaySpeed = if (speedMph != null && speedMph >= 0.0) {
            speedMph.roundToInt()
        } else {
            0
        }
        speedTextView.text = context.getString(R.string.hud_speed_value, displaySpeed)

        val limitMph = pendingSpeedLimitMph
        if (limitMph != null && limitMph > 0.0) {
            val displayLimit = limitMph.roundToInt()
            limitTextView.text = context.getString(R.string.hud_speed_limit_value, displayLimit)
            limitSign.isVisible = true
            val speeding = speedMph != null && speedMph > (limitMph + speedAlertThresholdMph.toDouble())
            if (speeding) {
                pillBg?.setColor("#7F1D1D".toColorInt())
                pillBg?.setStroke(dp(2), "#EF4444".toColorInt())
                speedTextView.setTextColor("#FEF2F2".toColorInt())
            } else {
                pillBg?.setColor("#121417".toColorInt())
                pillBg?.setStroke(dp(2), "#2E3440".toColorInt())
                speedTextView.setTextColor(Color.WHITE)
            }
        } else {
            limitSign.isVisible = false
            pillBg?.setColor("#121417".toColorInt())
            pillBg?.setStroke(dp(2), "#2E3440".toColorInt())
            speedTextView.setTextColor(Color.WHITE)
        }
        applySpeedClusterPlacement()
        applyTripBannerPlacement()
    }

    override fun updateSpeedTelemetry(speedMph: Double?, speedLimitMph: Double?) {
        pendingSpeedMph = speedMph
        pendingSpeedLimitMph = speedLimitMph
        mainHandler.post {
            applySpeedState()
        }
    }

    override fun setSpeedAlertThresholdMph(thresholdMph: Int) {
        speedAlertThresholdMph = thresholdMph
        mainHandler.post {
            applySpeedState()
        }
    }

    override fun attachSurface(surfaceContainer: SurfaceContainer) {
        val surface = surfaceContainer.surface ?: return
        val width = surfaceContainer.width
        val height = surfaceContainer.height
        val densityDpi = if (surfaceContainer.dpi > 0) {
            surfaceContainer.dpi
        } else {
            context.resources.displayMetrics.densityDpi
        }
        if (width <= 0 || height <= 0) return

        mainHandler.post {
            detachSurfaceInternal()
            surfaceWidthPx = width
            surfaceHeightPx = height

            val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            val vd = displayManager.createVirtualDisplay(
                "RazorNavCarDisplay",
                width,
                height,
                densityDpi,
                surface,
                flags
            )
            virtualDisplay = vd

            val displayContext = context.createDisplayContext(vd.display)
            val pres = Presentation(displayContext, vd.display)
            presentation = pres

            val initialLookAhead = offsetTargetAhead(currentLatLng, currentBearing)
            val (padLeft, padTop, padRight, padBottom) = computeVisibleCameraPadding()
            val options = MapLibreMapOptions.createFromAttributes(displayContext, null)
                .camera(
                    CameraPosition.Builder()
                        .target(initialLookAhead)
                        .zoom(DRIVING_CAMERA_ZOOM)
                        .tilt(DRIVING_CAMERA_TILT)
                        .bearing(currentBearing)
                        .padding(
                            padLeft.toDouble(),
                            padTop.toDouble(),
                            padRight.toDouble(),
                            padBottom.toDouble()
                        )
                        .build()
                )

            val mv = MapView(displayContext, options)
            mapView = mv

            val speedCluster = buildSpeedCluster(displayContext)
            val tripBanner = buildTripBanner(displayContext)
            val container = FrameLayout(displayContext).apply {
                clipChildren = false
                clipToPadding = false
                addView(
                    mv,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
                addView(
                    tripBanner,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.START
                    )
                )
                addView(
                    speedCluster,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.START
                    )
                )
            }
            pres.setContentView(container)
            try {
                pres.show()
            } catch (_: Exception) {
                detachSurfaceInternal()
                return@post
            }
            applySpeedClusterPlacement()
            applyTripBannerPlacement()

            mv.onCreate(null)
            mv.onStart()
            mv.onResume()

            mv.getMapAsync { map ->
                if (mapView !== mv) return@getMapAsync
                mapLibreMap = map
                applyVisibleAreaCameraPadding()
                loadStyle(map, currentStyleUrl)
            }
        }
    }

    override fun panBy(dx: Float, dy: Float) {
        followLocation = false
        mainHandler.post {
            motionAnimator?.cancel()
            mapLibreMap?.scrollBy(dx, dy)
        }
    }

    override fun zoomBy(zoomDelta: Double) {
        followLocation = false
        mainHandler.post {
            motionAnimator?.cancel()
            val map = mapLibreMap ?: return@post
            val nextZoom = (map.cameraPosition.zoom + zoomDelta).coerceIn(3.0, 20.0)
            map.moveCamera(CameraUpdateFactory.zoomTo(nextZoom))
        }
    }

    private fun isCustomSymbolLayer(layerId: String): Boolean =
        layerId == PUCK_LAYER_ID ||
                layerId == TURN_ARROW_LAYER_ID ||
                layerId == TRAFFIC_SIGNALS_LAYER_ID ||
                layerId == SAVED_PLACES_LAYER_ID ||
                layerId == POI_ICONS_LAYER_ID

    private fun findFirstLabelLayerId(style: Style): String? {
        for (layer in style.layers) {
            if (layer is SymbolLayer && !isCustomSymbolLayer(layer.id)) {
                return layer.id
            }
        }
        return null
    }

    private fun loadStyle(map: MapLibreMap, url: String) {
        activeStyle = null
        val gen = ++styleGeneration
        map.setStyle(Style.Builder().fromUri(url)) { style ->
            if (gen != styleGeneration || mapLibreMap !== map) return@setStyle
            activeStyle = style
            applyVelaNightBasePalette(style)
            installOrUpdate3dBuildings(style)
            installOrUpdateDarkModeLights(style)
            installOrUpdatePoiIcons(style)
            installOrUpdateRoute(style)
            installOrUpdateTurnArrows(style)
            installOrUpdateTrafficSignals(style)
            installOrUpdateSavedMarkers(style)
            installOrUpdatePuck(style)
        }
    }

    private fun applyVelaNightBasePalette(style: Style) {
        if (currentStyleUrl != DARK_OSM_STYLE_URL) return
        for (layer in style.layers) {
            if (layer is SymbolLayer && !isCustomSymbolLayer(layer.id)) {
                layer.setProperties(
                    PropertyFactory.textColor("#F1F6FF".toColorInt()),
                    PropertyFactory.textHaloColor("#0B1628".toColorInt()),
                    PropertyFactory.textHaloWidth(2.2f)
                )
            }
        }
    }

    private fun installOrUpdate3dBuildings(style: Style) {
        if (style.getLayerAs<FillExtrusionLayer>(BUILDINGS_3D_LAYER_ID) != null) return
        val source = style.getSource(OPENMAPTILES_SOURCE_ID) ?: return

        val extrusionColor = if (currentStyleUrl == DARK_OSM_STYLE_URL) {
            "#2A4A73".toColorInt()
        } else {
            "#D6DCE5".toColorInt()
        }

        val extrusionLayer = FillExtrusionLayer(BUILDINGS_3D_LAYER_ID, source.id).apply {
            sourceLayer = "building"
            minZoom = 13.5f
            setProperties(
                PropertyFactory.fillExtrusionColor(extrusionColor),
                PropertyFactory.fillExtrusionHeight(
                    Expression.coalesce(
                        Expression.get("render_height"),
                        Expression.get("height"),
                        Expression.literal(7.5)
                    )
                ),
                PropertyFactory.fillExtrusionBase(
                    Expression.coalesce(
                        Expression.get("render_min_height"),
                        Expression.get("min_height"),
                        Expression.literal(0.0)
                    )
                ),
                PropertyFactory.fillExtrusionOpacity(0.9f)
            )
        }
        val beforeLabel = findFirstLabelLayerId(style)
        if (beforeLabel != null) {
            style.addLayerBelow(extrusionLayer, beforeLabel)
        } else {
            style.addLayer(extrusionLayer)
        }
    }

    private fun installOrUpdateDarkModeLights(style: Style) {
        val isDark = currentStyleUrl == DARK_OSM_STYLE_URL
        val existingGlow = style.getLayerAs<CircleLayer>(DARK_LIGHTS_GLOW_LAYER_ID)
        val existingCore = style.getLayerAs<CircleLayer>(DARK_LIGHTS_CORE_LAYER_ID)

        if (!isDark || !darkModeLightsEnabled) {
            existingGlow?.let { style.removeLayer(it) }
            existingCore?.let { style.removeLayer(it) }
            return
        }

        val source = style.getSource(OPENMAPTILES_SOURCE_ID) ?: return
        val beforeLabel = findFirstLabelLayerId(style)

        if (existingGlow == null) {
            val glowLayer = CircleLayer(DARK_LIGHTS_GLOW_LAYER_ID, source.id).apply {
                sourceLayer = "transportation"
                minZoom = 14.0f
                setProperties(
                    PropertyFactory.circleColor("#FFB74D".toColorInt()),
                    PropertyFactory.circleRadius(7.5f),
                    PropertyFactory.circleBlur(1.1f),
                    PropertyFactory.circleOpacity(0.25f)
                )
            }
            if (beforeLabel != null) {
                style.addLayerBelow(glowLayer, beforeLabel)
            } else {
                style.addLayer(glowLayer)
            }
        }

        if (existingCore == null) {
            val coreLayer = CircleLayer(DARK_LIGHTS_CORE_LAYER_ID, source.id).apply {
                sourceLayer = "transportation"
                minZoom = 14.0f
                setProperties(
                    PropertyFactory.circleColor("#FFF5CC".toColorInt()),
                    PropertyFactory.circleRadius(2.2f),
                    PropertyFactory.circleBlur(0.15f),
                    PropertyFactory.circleOpacity(0.85f)
                )
            }
            if (beforeLabel != null) {
                style.addLayerBelow(coreLayer, beforeLabel)
            } else {
                style.addLayer(coreLayer)
            }
        }
    }

    @Suppress("UsePropertyAccessSyntax")
    private fun installOrUpdatePoiIcons(style: Style) {
        if (style.getLayerAs<SymbolLayer>(POI_ICONS_LAYER_ID) != null) return
        val source = style.getSource(OPENMAPTILES_SOURCE_ID) ?: return

        if (style.getImage(POI_FUEL_ICON_ID) == null) {
            style.addImage(POI_FUEL_ICON_ID, createFuelBadgeBitmap())
        }
        if (style.getImage(POI_GROCERY_ICON_ID) == null) {
            style.addImage(POI_GROCERY_ICON_ID, createGroceryBadgeBitmap())
        }
        if (style.getImage(POI_FOOD_ICON_ID) == null) {
            style.addImage(POI_FOOD_ICON_ID, createFoodBadgeBitmap())
        }
        if (style.getImage(POI_SHOP_ICON_ID) == null) {
            style.addImage(POI_SHOP_ICON_ID, createShopBadgeBitmap())
        }

        val poiLayer = SymbolLayer(POI_ICONS_LAYER_ID, source.id).apply {
            sourceLayer = "poi"
            minZoom = 14.5f
            setFilter(
                Expression.all(
                    Expression.eq(
                        Expression.match(
                            Expression.get("class"),
                            Expression.literal(false),
                            Expression.stop("fuel", true),
                            Expression.stop("grocery", true),
                            Expression.stop("fast_food", true),
                            Expression.stop("cafe", true),
                            Expression.stop("shop", true),
                            Expression.stop("clothing_store", true)
                        ),
                        Expression.literal(true)
                    ),
                    Expression.lt(
                        Expression.coalesce(Expression.get("rank"), Expression.literal(99)),
                        12
                    )
                )
            )
            setProperties(
                PropertyFactory.iconImage(
                    Expression.match(
                        Expression.get("class"),
                        Expression.literal(POI_SHOP_ICON_ID),
                        Expression.stop("fuel", POI_FUEL_ICON_ID),
                        Expression.stop("grocery", POI_GROCERY_ICON_ID),
                        Expression.stop("fast_food", POI_FOOD_ICON_ID),
                        Expression.stop("cafe", POI_FOOD_ICON_ID)
                    )
                ),
                PropertyFactory.iconSize(0.85f),
                PropertyFactory.iconAllowOverlap(false),
                PropertyFactory.iconIgnorePlacement(false),
                PropertyFactory.iconPadding(6f)
            )
        }

        val beforeLabel = findFirstLabelLayerId(style)
        if (beforeLabel != null) {
            style.addLayerBelow(poiLayer, beforeLabel)
        } else {
            style.addLayer(poiLayer)
        }
    }

    private fun installOrUpdateTurnArrows(style: Style) {
        if (style.getImage(TURN_ARROW_ICON_ID) == null) {
            style.addImage(TURN_ARROW_ICON_ID, createTurnArrowMarkerBitmap())
        }

        val arrowPoints = extractTurnArrowPoints(currentRouteWaypoints)
        val features = arrowPoints.map { arrow ->
            Feature.fromGeometry(
                Point.fromLngLat(arrow.location.longitude, arrow.location.latitude)
            ).apply {
                addNumberProperty(ARROW_BEARING_PROP, arrow.bearingDeg)
            }
        }
        val collection = FeatureCollection.fromFeatures(features)

        val existingSource = style.getSourceAs<GeoJsonSource>(TURN_ARROW_SOURCE_ID)
        if (existingSource != null) {
            existingSource.setGeoJson(collection)
        } else {
            style.addSource(GeoJsonSource(TURN_ARROW_SOURCE_ID, collection))
        }

        if (style.getLayerAs<SymbolLayer>(TURN_ARROW_LAYER_ID) == null) {
            val layer = SymbolLayer(TURN_ARROW_LAYER_ID, TURN_ARROW_SOURCE_ID).withProperties(
                PropertyFactory.iconImage(TURN_ARROW_ICON_ID),
                PropertyFactory.iconRotate(Expression.get(ARROW_BEARING_PROP)),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconSize(1.15f),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
            style.addLayer(layer)
        }
    }

    private fun installOrUpdateTrafficSignals(style: Style) {
        if (style.getImage(TRAFFIC_SIGNAL_ICON_ID) == null) {
            style.addImage(TRAFFIC_SIGNAL_ICON_ID, createTrafficSignalBitmap())
        }

        val realSignals = buildList {
            for (pt in trafficSignalPoints) {
                if (none { existing -> distanceMetersBetween(existing, pt) < 15.0 }) {
                    add(pt)
                }
            }
        }

        val features = realSignals.map { pt ->
            Feature.fromGeometry(Point.fromLngLat(pt.longitude, pt.latitude))
        }
        val collection = FeatureCollection.fromFeatures(features)

        val existingSource = style.getSourceAs<GeoJsonSource>(TRAFFIC_SIGNALS_SOURCE_ID)
        if (existingSource != null) {
            existingSource.setGeoJson(collection)
        } else {
            style.addSource(GeoJsonSource(TRAFFIC_SIGNALS_SOURCE_ID, collection))
        }

        if (style.getLayerAs<SymbolLayer>(TRAFFIC_SIGNALS_LAYER_ID) == null) {
            val layer = SymbolLayer(TRAFFIC_SIGNALS_LAYER_ID, TRAFFIC_SIGNALS_SOURCE_ID).withProperties(
                PropertyFactory.iconImage(TRAFFIC_SIGNAL_ICON_ID),
                PropertyFactory.iconSize(1.05f),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
            style.addLayer(layer)
        }
    }

    override fun setTrafficSignals(signals: List<GeoPoint>) {
        trafficSignalPoints = signals
        mainHandler.post {
            val style = activeStyle ?: return@post
            installOrUpdateTrafficSignals(style)
        }
    }

    private fun installOrUpdateRoute(style: Style) {
        val points: List<Point> = currentRouteWaypoints.map { Point.fromLngLat(it.longitude, it.latitude) }
        val lineFeature = if (points.size >= 2) {
            Feature.fromGeometry(LineString.fromLngLats(points))
        } else {
            Feature.fromGeometry(LineString.fromLngLats(emptyList<Point>()))
        }

        val existingSource = style.getSourceAs<GeoJsonSource>(ROUTE_SOURCE_ID)
        if (existingSource != null) {
            existingSource.setGeoJson(lineFeature)
        } else {
            style.addSource(GeoJsonSource(ROUTE_SOURCE_ID, lineFeature))
        }

        val isDark = currentStyleUrl == DARK_OSM_STYLE_URL
        val casingColor = if (isDark) "#0A192F".toColorInt() else "#0D47A1".toColorInt()
        val routeColor = if (isDark) "#38BDF8".toColorInt() else "#2979FF".toColorInt()
        val casingWidth = if (isDark) 17f else 16f
        val routeWidth = if (isDark) 12f else 11f

        val existingCasing = style.getLayerAs<LineLayer>(ROUTE_CASING_LAYER_ID)
        if (existingCasing != null) {
            existingCasing.setProperties(
                PropertyFactory.lineColor(casingColor),
                PropertyFactory.lineWidth(casingWidth),
                PropertyFactory.lineOpacity(1.0f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
        } else {
            val casingLayer = LineLayer(ROUTE_CASING_LAYER_ID, ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(casingColor),
                PropertyFactory.lineWidth(casingWidth),
                PropertyFactory.lineOpacity(1.0f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
            addRouteLayerAtProperZOrder(style, casingLayer, aboveLayerId = null)
        }

        val existingRoute = style.getLayerAs<LineLayer>(ROUTE_LAYER_ID)
        if (existingRoute != null) {
            existingRoute.setProperties(
                PropertyFactory.lineColor(routeColor),
                PropertyFactory.lineWidth(routeWidth),
                PropertyFactory.lineOpacity(1.0f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
        } else {
            val layer = LineLayer(ROUTE_LAYER_ID, ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(routeColor),
                PropertyFactory.lineWidth(routeWidth),
                PropertyFactory.lineOpacity(1.0f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
            addRouteLayerAtProperZOrder(
                style,
                layer,
                aboveLayerId = if (style.getLayer(ROUTE_CASING_LAYER_ID) != null) ROUTE_CASING_LAYER_ID else null
            )
        }
    }

    private fun addRouteLayerAtProperZOrder(style: Style, layer: LineLayer, aboveLayerId: String?) {
        if (aboveLayerId != null && style.getLayer(aboveLayerId) != null) {
            style.addLayerAbove(layer, aboveLayerId)
            return
        }

        val aboveDarkLayer = listOf(
            DARK_LIGHTS_CORE_LAYER_ID,
            DARK_LIGHTS_GLOW_LAYER_ID,
            DARK_ROADS_LAYER_ID,
            DARK_MINOR_ROADS_LAYER_ID
        ).firstOrNull { id -> style.getLayer(id) != null }

        if (aboveDarkLayer != null) {
            style.addLayerAbove(layer, aboveDarkLayer)
            return
        }

        val beforeLabel = findFirstLabelLayerId(style)
        if (beforeLabel != null) {
            style.addLayerBelow(layer, beforeLabel)
        } else {
            style.addLayer(layer)
        }
    }

    private fun trimPassedRoutePoints(pos: LatLng) {
        if (fullRouteWaypoints.size < 2) return
        val userLoc = Location("").apply {
            latitude = pos.latitude
            longitude = pos.longitude
        }
        var nearestIdx = 0
        var bestDist = Float.MAX_VALUE
        for (i in fullRouteWaypoints.indices) {
            val pt = fullRouteWaypoints[i]
            val ptLoc = Location("").apply {
                latitude = pt.latitude
                longitude = pt.longitude
            }
            val d = userLoc.distanceTo(ptLoc)
            if (d < bestDist) {
                bestDist = d
                nearestIdx = i
            }
        }
        if (bestDist <= 45f && nearestIdx < fullRouteWaypoints.lastIndex) {
            val remaining = mutableListOf(GeoPoint(pos.latitude, pos.longitude))
            remaining.addAll(fullRouteWaypoints.subList(nearestIdx + 1, fullRouteWaypoints.size))
            currentRouteWaypoints = remaining
            activeStyle?.let { style ->
                installOrUpdateRoute(style)
                installOrUpdateTurnArrows(style)
            }
        }
    }

    private fun installOrUpdateSavedMarkers(style: Style) {
        if (style.getImage(HOME_ICON_ID) == null) {
            style.addImage(HOME_ICON_ID, createHomeMarkerBitmap())
        }
        if (style.getImage(WORK_ICON_ID) == null) {
            style.addImage(WORK_ICON_ID, createWorkMarkerBitmap())
        }

        val features = buildList {
            savedHomePlace?.let { home ->
                add(
                    Feature.fromGeometry(
                        Point.fromLngLat(home.location.longitude, home.location.latitude)
                    ).apply {
                        addStringProperty(MARKER_ICON_PROP, HOME_ICON_ID)
                    }
                )
            }
            savedWorkPlace?.let { work ->
                add(
                    Feature.fromGeometry(
                        Point.fromLngLat(work.location.longitude, work.location.latitude)
                    ).apply {
                        addStringProperty(MARKER_ICON_PROP, WORK_ICON_ID)
                    }
                )
            }
        }

        val collection = FeatureCollection.fromFeatures(features)
        val existingSource = style.getSourceAs<GeoJsonSource>(SAVED_PLACES_SOURCE_ID)
        if (existingSource != null) {
            existingSource.setGeoJson(collection)
        } else {
            style.addSource(GeoJsonSource(SAVED_PLACES_SOURCE_ID, collection))
        }

        if (style.getLayerAs<SymbolLayer>(SAVED_PLACES_LAYER_ID) == null) {
            val layer = SymbolLayer(SAVED_PLACES_LAYER_ID, SAVED_PLACES_SOURCE_ID).withProperties(
                PropertyFactory.iconImage(Expression.get(MARKER_ICON_PROP)),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
            style.addLayer(layer)
        }
    }

    override fun setSavedPlaces(home: PlaceCandidate?, work: PlaceCandidate?) {
        savedHomePlace = home
        savedWorkPlace = work
        mainHandler.post {
            val style = activeStyle ?: return@post
            installOrUpdateSavedMarkers(style)
        }
    }

    private fun applyPuckPose(latLng: LatLng, bearingDeg: Double) {
        val style = activeStyle ?: return
        val point = Point.fromLngLat(latLng.longitude, latLng.latitude)
        val existingSource = style.getSourceAs<GeoJsonSource>(PUCK_SOURCE_ID)
        if (existingSource != null) {
            existingSource.setGeoJson(Feature.fromGeometry(point))
        } else {
            style.addSource(GeoJsonSource(PUCK_SOURCE_ID, Feature.fromGeometry(point)))
        }

        val existingLayer = style.getLayerAs<SymbolLayer>(PUCK_LAYER_ID)
        if (existingLayer != null) {
            existingLayer.setProperties(PropertyFactory.iconRotate(bearingDeg.toFloat()))
        } else {
            val layer = SymbolLayer(PUCK_LAYER_ID, PUCK_SOURCE_ID).withProperties(
                PropertyFactory.iconImage(PUCK_IMAGE_ID),
                PropertyFactory.iconRotate(bearingDeg.toFloat()),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
            style.addLayer(layer)
        }
    }

    private fun installOrUpdatePuck(style: Style) {
        if (style.getImage(PUCK_IMAGE_ID) == null) {
            style.addImage(PUCK_IMAGE_ID, createNavigationPuckBitmap())
        }
        applyPuckPose(currentLatLng, currentBearing)
    }

    override fun setRoute(waypoints: List<GeoPoint>) {
        if (waypoints.size < 2) return
        fullRouteWaypoints = waypoints
        currentRouteWaypoints = waypoints
        currentBearing = resolveHeadingForLocation(currentLatLng, null)
        mainHandler.post {
            val style = activeStyle ?: return@post
            installOrUpdateRoute(style)
            installOrUpdateTurnArrows(style)
            installOrUpdateTrafficSignals(style)
            applyPuckPose(currentLatLng, currentBearing)
            if (followLocation) {
                applyVisibleAreaCameraPadding()
                val lookAhead = offsetTargetAhead(currentLatLng, currentBearing)
                val (padLeft, padTop, padRight, padBottom) = computeVisibleCameraPadding()
                mapLibreMap?.animateCamera(
                    CameraUpdateFactory.newCameraPosition(
                        CameraPosition.Builder()
                            .target(lookAhead)
                            .zoom(DRIVING_CAMERA_ZOOM)
                            .bearing(currentBearing)
                            .tilt(DRIVING_CAMERA_TILT)
                            .padding(
                                padLeft.toDouble(),
                                padTop.toDouble(),
                                padRight.toDouble(),
                                padBottom.toDouble()
                            )
                            .build()
                    ),
                    400
                )
            }
        }
    }

    override fun clearRoute() {
        fullRouteWaypoints = emptyList()
        currentRouteWaypoints = emptyList()
        trafficSignalPoints = emptyList()
        tripBannerActive = false
        pendingTripEta = null
        pendingTripSummary = null
        pendingTripDestination = null
        mainHandler.post {
            applyTripBannerState()
            val style = activeStyle ?: return@post
            installOrUpdateRoute(style)
            installOrUpdateTurnArrows(style)
            installOrUpdateTrafficSignals(style)
        }
    }

    override fun fitBounds(points: List<GeoPoint>) {
        if (points.size < 2) return
        followLocation = false
        mainHandler.post {
            motionAnimator?.cancel()
            val map = mapLibreMap ?: return@post
            val boundsBuilder = LatLngBounds.Builder()
            for (pt in points) {
                boundsBuilder.include(LatLng(pt.latitude, pt.longitude))
            }
            val bounds = boundsBuilder.build()
            val (padLeft, padTop, padRight, padBottom) = computeVisibleCameraPadding()
            val extraPad = (60 * context.resources.displayMetrics.density).toInt()
            map.animateCamera(
                CameraUpdateFactory.newLatLngBounds(
                    bounds,
                    padLeft + extraPad,
                    padTop + extraPad,
                    padRight + extraPad,
                    padBottom + extraPad
                ),
                500
            )
        }
    }

    override fun detachSurface() {
        mainHandler.post {
            detachSurfaceInternal()
        }
    }

    private fun detachSurfaceInternal() {
        styleGeneration++
        motionAnimator?.cancel()
        motionAnimator = null
        activeStyle = null
        mapLibreMap = null
        surfaceWidthPx = 0
        surfaceHeightPx = 0
        speedClusterContainer = null
        speedValueView = null
        speedPillBackground = null
        speedLimitSignView = null
        speedLimitValueView = null
        tripBannerContainer = null
        tripEtaView = null
        tripSummaryView = null
        tripDestinationView = null

        mapView?.let { mv ->
            try {
                mv.onPause()
                mv.onStop()
                mv.onDestroy()
            } catch (_: Exception) {
            }
        }
        mapView = null

        try {
            presentation?.dismiss()
        } catch (_: Exception) {
        }
        presentation = null

        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        virtualDisplay = null
    }

    private fun shortestBearingDelta(fromDeg: Double, toDeg: Double): Double =
        ((toDeg - fromDeg + 540.0) % 360.0) - 180.0

    override fun updateLocation(latitude: Double, longitude: Double, bearing: Float?) {
        val startLatLng = currentLatLng
        val targetLatLng = LatLng(latitude, longitude)
        val movedMeters = distanceMetersBetween(
            GeoPoint(startLatLng.latitude, startLatLng.longitude),
            GeoPoint(targetLatLng.latitude, targetLatLng.longitude)
        )
        val startBearing = currentBearing
        val targetBearing = resolveHeadingForLocation(targetLatLng, bearing)
        val deltaBearing = shortestBearingDelta(startBearing, targetBearing)
        val startZoom = mapLibreMap?.cameraPosition?.zoom ?: DRIVING_CAMERA_ZOOM
        val targetZoom = resolveDrivingZoom(pendingSpeedMph, movedMeters)

        currentLatLng = targetLatLng
        currentBearing = targetBearing

        mainHandler.post {
            trimPassedRoutePoints(targetLatLng)
            motionAnimator?.cancel()

            val animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 950L
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener { anim ->
                    val frac = anim.animatedValue as Float
                    val blendedLat = startLatLng.latitude + (targetLatLng.latitude - startLatLng.latitude) * frac
                    val blendedLon = startLatLng.longitude + (targetLatLng.longitude - startLatLng.longitude) * frac
                    val blendedBearing = (startBearing + deltaBearing * frac + 360.0) % 360.0
                    val blendedZoom = startZoom + (targetZoom - startZoom) * frac
                    val blendedPos = LatLng(blendedLat, blendedLon)

                    applyPuckPose(blendedPos, blendedBearing)
                    if (followLocation) {
                        val lookAheadTarget = offsetTargetAhead(blendedPos, blendedBearing)
                        val (padLeft, padTop, padRight, padBottom) = computeVisibleCameraPadding()
                        mapLibreMap?.moveCamera(
                            CameraUpdateFactory.newCameraPosition(
                                CameraPosition.Builder()
                                    .target(lookAheadTarget)
                                    .zoom(blendedZoom)
                                    .bearing(blendedBearing)
                                    .tilt(DRIVING_CAMERA_TILT)
                                    .padding(
                                        padLeft.toDouble(),
                                        padTop.toDouble(),
                                        padRight.toDouble(),
                                        padBottom.toDouble()
                                    )
                                    .build()
                            )
                        )
                    }
                }
            }
            motionAnimator = animator
            animator.start()
        }
    }

    override fun zoomIn() {
        followLocation = false
        mainHandler.post {
            motionAnimator?.cancel()
            mapLibreMap?.animateCamera(CameraUpdateFactory.zoomIn(), 200)
        }
    }

    override fun zoomOut() {
        followLocation = false
        mainHandler.post {
            motionAnimator?.cancel()
            mapLibreMap?.animateCamera(CameraUpdateFactory.zoomOut(), 200)
        }
    }

    override fun recenter() {
        followLocation = true
        mainHandler.post {
            motionAnimator?.cancel()
            applyVisibleAreaCameraPadding()
            val lookAheadTarget = offsetTargetAhead(currentLatLng, currentBearing)
            val (padLeft, padTop, padRight, padBottom) = computeVisibleCameraPadding()
            val cameraUpdate = CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder()
                    .target(lookAheadTarget)
                    .zoom(DRIVING_CAMERA_ZOOM)
                    .bearing(currentBearing)
                    .tilt(DRIVING_CAMERA_TILT)
                    .padding(
                        padLeft.toDouble(),
                        padTop.toDouble(),
                        padRight.toDouble(),
                        padBottom.toDouble()
                    )
                    .build()
            )
            mapLibreMap?.animateCamera(cameraUpdate, 350)
        }
    }

    override fun setDarkMode(enabled: Boolean) {
        currentStyleUrl = if (enabled) DARK_OSM_STYLE_URL else DEFAULT_OSM_STYLE_URL
        val map = mapLibreMap ?: return
        mainHandler.post {
            loadStyle(map, currentStyleUrl)
        }
    }

    override fun setDarkModeLightsEnabled(enabled: Boolean) {
        darkModeLightsEnabled = enabled
        mainHandler.post {
            val style = activeStyle ?: return@post
            installOrUpdateDarkModeLights(style)
        }
    }

    override fun destroy() {
        detachSurface()
    }

    private fun createBadgeShell(fillColorHex: String): Pair<Bitmap, Canvas> {
        val size = 76
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val cy = size / 2f

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fillColorHex.toColorInt()
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, size * 0.42f, fillPaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        canvas.drawCircle(cx, cy, size * 0.42f, borderPaint)
        return bitmap to canvas
    }

    private fun createFuelBadgeBitmap(): Bitmap {
        val (bitmap, canvas) = createBadgeShell("#F59E0B")
        val whitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawRoundRect(RectF(24f, 24f, 44f, 52f), 4f, 4f, whitePaint)
        canvas.drawLine(44f, 32f, 51f, 38f, strokePaint)
        canvas.drawLine(51f, 38f, 51f, 49f, strokePaint)
        return bitmap
    }

    private fun createGroceryBadgeBitmap(): Bitmap {
        val (bitmap, canvas) = createBadgeShell("#10B981")
        val cartPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 3.6f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val wheelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val basketPath = Path().apply {
            moveTo(20f, 26f)
            lineTo(27f, 26f)
            lineTo(31f, 44f)
            lineTo(50f, 44f)
            lineTo(54f, 31f)
            lineTo(28f, 31f)
        }
        canvas.drawPath(basketPath, cartPaint)
        canvas.drawCircle(33f, 51f, 3.2f, wheelPaint)
        canvas.drawCircle(48f, 51f, 3.2f, wheelPaint)
        return bitmap
    }

    private fun createFoodBadgeBitmap(): Bitmap {
        val (bitmap, canvas) = createBadgeShell("#EC4899")
        val utensilPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(29f, 24f, 29f, 52f, utensilPaint)
        canvas.drawLine(25f, 24f, 25f, 33f, utensilPaint)
        canvas.drawLine(33f, 24f, 33f, 33f, utensilPaint)
        canvas.drawLine(46f, 24f, 46f, 52f, utensilPaint)
        canvas.drawLine(46f, 24f, 50f, 31f, utensilPaint)
        canvas.drawLine(50f, 31f, 46f, 36f, utensilPaint)
        return bitmap
    }

    private fun createShopBadgeBitmap(): Bitmap {
        val (bitmap, canvas) = createBadgeShell("#8B5CF6")
        val bagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawRoundRect(RectF(24f, 31f, 52f, 53f), 4f, 4f, bagPaint)
        val handlePath = Path().apply {
            moveTo(31f, 31f)
            quadTo(38f, 20f, 45f, 31f)
        }
        canvas.drawPath(handlePath, handlePaint)
        return bitmap
    }

    private fun createTurnArrowMarkerBitmap(): Bitmap {
        val size = 84
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val cy = size / 2f

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#0B1628".toColorInt()
            style = Paint.Style.STROKE
            strokeWidth = 14f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 9f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        val path = Path().apply {
            moveTo(cx, cy + 22f)
            lineTo(cx, cy - 22f)
            moveTo(cx - 16f, cy - 6f)
            lineTo(cx, cy - 22f)
            lineTo(cx + 16f, cy - 6f)
        }

        canvas.drawPath(path, shadowPaint)
        canvas.drawPath(path, arrowPaint)
        return bitmap
    }

    private fun createTrafficSignalBitmap(): Bitmap {
        val width = 56
        val height = 116
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        val rect = RectF(4f, 4f, width - 4f, height - 4f)

        val housingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#1A202C".toColorInt()
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(rect, 16f, 16f, housingPaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#FFFFFF".toColorInt()
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        canvas.drawRoundRect(rect, 16f, 16f, borderPaint)

        val cx = width / 2f
        val lensRadius = 11f
        val redPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = "#EF4444".toColorInt() }
        val yellowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = "#FACC15".toColorInt() }
        val greenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = "#22C55E".toColorInt() }

        canvas.drawCircle(cx, 30f, lensRadius, redPaint)
        canvas.drawCircle(cx, 58f, lensRadius, yellowPaint)
        canvas.drawCircle(cx, 86f, lensRadius, greenPaint)
        return bitmap
    }

    private fun createHomeMarkerBitmap(): Bitmap {
        val size = 112
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val cy = size / 2f

        val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#2E7D32".toColorInt()
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, size * 0.42f, circlePaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 5f
        }
        canvas.drawCircle(cx, cy, size * 0.42f, borderPaint)

        val housePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val roof = Path().apply {
            moveTo(cx, cy - 22f)
            lineTo(cx + 22f, cy - 2f)
            lineTo(cx - 22f, cy - 2f)
            close()
        }
        canvas.drawPath(roof, housePaint)
        canvas.drawRect(RectF(cx - 14f, cy - 2f, cx + 14f, cy + 18f), housePaint)
        return bitmap
    }

    private fun createWorkMarkerBitmap(): Bitmap {
        val size = 112
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val cy = size / 2f

        val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#EF6C00".toColorInt()
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, size * 0.42f, circlePaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 5f
        }
        canvas.drawCircle(cx, cy, size * 0.42f, borderPaint)

        val bagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(cx - 18f, cy - 8f, cx + 18f, cy + 17f), 4f, 4f, bagPaint)

        val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        canvas.drawRoundRect(RectF(cx - 8f, cy - 16f, cx + 8f, cy - 6f), 3f, 3f, handlePaint)
        return bitmap
    }

    private fun createNavigationPuckBitmap(): Bitmap {
        val size = 128
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val cy = size / 2f

        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#1976D2".toColorInt()
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, size * 0.42f, ringPaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        canvas.drawCircle(cx, cy, size * 0.42f, borderPaint)

        val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val arrowPath = Path().apply {
            moveTo(cx, cy - size * 0.26f)
            lineTo(cx + size * 0.18f, cy + size * 0.18f)
            lineTo(cx, cy + size * 0.08f)
            lineTo(cx - size * 0.18f, cy + size * 0.18f)
            close()
        }
        canvas.drawPath(arrowPath, arrowPaint)
        return bitmap
    }

    companion object {
        private const val PUCK_IMAGE_ID = "razornav-puck"
        private const val PUCK_SOURCE_ID = "razornav-puck-source"
        private const val PUCK_LAYER_ID = "razornav-puck-layer"
        private const val ROUTE_SOURCE_ID = "razornav-route-source"
        private const val ROUTE_CASING_LAYER_ID = "razornav-route-casing-layer"
        private const val ROUTE_LAYER_ID = "razornav-route-layer"
        private const val TURN_ARROW_ICON_ID = "razornav-turn-arrow-icon"
        private const val TURN_ARROW_SOURCE_ID = "razornav-turn-arrow-source"
        private const val TURN_ARROW_LAYER_ID = "razornav-turn-arrow-layer"
        private const val ARROW_BEARING_PROP = "arrow_bearing"
        private const val BUILDINGS_3D_LAYER_ID = "razornav-3d-buildings"
        private const val DARK_MINOR_ROADS_LAYER_ID = "razornav-dark-minor-roads"
        private const val DARK_ROADS_LAYER_ID = "razornav-dark-roads"
        private const val DARK_LIGHTS_GLOW_LAYER_ID = "razornav-dark-lights-glow"
        private const val DARK_LIGHTS_CORE_LAYER_ID = "razornav-dark-lights-core"
        private const val POI_ICONS_LAYER_ID = "razornav-poi-icons-layer"
        private const val POI_FUEL_ICON_ID = "razornav-poi-fuel"
        private const val POI_GROCERY_ICON_ID = "razornav-poi-grocery"
        private const val POI_FOOD_ICON_ID = "razornav-poi-food"
        private const val POI_SHOP_ICON_ID = "razornav-poi-shop"
        private const val TRAFFIC_SIGNAL_ICON_ID = "razornav-traffic-signal-icon"
        private const val TRAFFIC_SIGNALS_SOURCE_ID = "razornav-traffic-signals-source"
        private const val TRAFFIC_SIGNALS_LAYER_ID = "razornav-traffic-signals-layer"
        private const val OPENMAPTILES_SOURCE_ID = "openmaptiles"
        private const val SAVED_PLACES_SOURCE_ID = "razornav-saved-places-source"
        private const val SAVED_PLACES_LAYER_ID = "razornav-saved-places-layer"
        private const val HOME_ICON_ID = "razornav-home-marker"
        private const val WORK_ICON_ID = "razornav-work-marker"
        private const val MARKER_ICON_PROP = "marker_icon"

        private const val DRIVING_CAMERA_ZOOM = 17.85
        private const val DRIVING_ACTIVE_ZOOM = 18.35
        private const val DRIVING_CAMERA_TILT = 58.0
        private const val CAMERA_LOOK_AHEAD_METERS = 38.0

        const val DEFAULT_OSM_STYLE_URL = "https://tiles.openfreemap.org/styles/bright"
        const val DARK_OSM_STYLE_URL = "https://tiles.openfreemap.org/styles/fiord"
    }
}