@file:Suppress("SpellCheckingInspection")

package com.example.razornav.map

import android.Manifest
import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.car.app.SurfaceContainer
import androidx.car.app.navigation.model.Maneuver
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import androidx.core.graphics.withTranslation
import androidx.core.view.isVisible
import com.example.razornav.R
import com.example.razornav.data.SettingsManager
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.NearbyHazard
import com.example.razornav.routing.PlaceCandidate
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.LocationComponentOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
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
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

class MapLibreCarMapEngine(
    private val context: Context,
    styleUrl: String = DEFAULT_OSM_STYLE_URL
) : CarMapEngine {

    enum class CameraViewMode {
        MODE_2D,
        MODE_3D
    }

    private data class ManeuverApproachInfo(
        val distanceToNextManeuverMeters: Double?,
        val isTurn: Boolean
    )

    private data class TurnArrowPoint(
        val location: GeoPoint,
        val bearingDeg: Double
    )

    private data class MotionSegment(
        val startLat: Double,
        val startLng: Double,
        val endLat: Double,
        val endLng: Double,
        val startBearing: Double,
        val deltaBearing: Double,
        val speedMps: Float,
        val distanceToManeuverMeters: Double?,
        val isNavigating: Boolean,
        val startElapsedMs: Long,
        val durationMs: Long
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var displayContextRef: Context? = null
    private var mapView: MapView? = null
    private var mapLibreMap: MapLibreMap? = null
    private var activeStyle: Style? = null
    private var boundLocationStyle: Style? = null
    private var styleGeneration: Int = 0

    private val cameraController = RazorNavCameraController()
    private val trafficMapOverlay = TrafficMapOverlay()
    private val mapBrandingOverlay = MapBrandingOverlay()
    private var currentManeuverApproach: ManeuverApproachInfo? = null

    private var surfaceWidthPx: Int = 0
    private var surfaceHeightPx: Int = 0
    private var lastVisibleArea: Rect? = null
    private var cachedPadding: CameraPaddingInsets = CameraPaddingInsets(0, 0, 0, 0)

    private var weatherEffectView: WeatherEffectView? = null
    private var pendingWeatherCondition: WeatherEffectView.Condition = WeatherEffectView.Condition.CLEAR

    private var turnBannerOverlay: TurnBannerOverlay? = null
    private var turnBannerActive: Boolean = false
    private var pendingTurnInstruction: String? = null
    private var pendingTurnDistance: String? = null
    private var pendingTurnSecondary: String? = null
    private var pendingManeuverType: Int = Maneuver.TYPE_STRAIGHT

    private var speedClusterContainer: LinearLayout? = null
    private var speedValueView: TextView? = null
    private var speedPillBackground: GradientDrawable? = null
    private var speedLimitSignView: LinearLayout? = null
    private var speedLimitValueView: TextView? = null
    private var pendingSpeedMph: Double? = null
    private var pendingSpeedLimitMph: Double? = null
    private var confirmedSpeedLimitMph: Double? = null
    private var candidateSpeedLimitInt: Int? = null
    private var candidateSpeedLimitStreak: Int = 0
    private var speedAlertThresholdMph: Int = SettingsManager.DEFAULT_SPEED_THRESHOLD_MPH

    private var tripBannerOverlay: TripBannerOverlay? = null
    private var tripBannerActive: Boolean = false
    private var pendingTripEta: String? = null
    private var pendingTripSummary: String? = null
    private var pendingTripDestination: String? = null
    private var onCancelRouteClick: (() -> Unit)? = null
    private var onSecondaryTripActionClick: (() -> Unit)? = null

    private var currentStreetBannerOverlay: CurrentStreetBannerOverlay? = null
    private var currentStreetName: String? = null
    private var lastNonBlankStreetName: String? = null
    private var lastStreetSeenElapsedMs: Long = 0L
    private val clearStreetRunnable = Runnable {
        if (SystemClock.elapsedRealtime() - lastStreetSeenElapsedMs >= STREET_HOLD_MS) {
            currentStreetName = null
            syncCurrentStreetBannerOverlay()
        }
    }

    private val trafficSignalOverlay = TrafficSignalOverlay(::distanceMetersBetween)

    private var currentLatLng: LatLng = LatLng(40.0379, -76.3055)
    private var currentBearing: Double = 0.0
    private var renderedLatLng: LatLng = LatLng(40.0379, -76.3055)
    private var renderedBearing: Double = 0.0

    private var smoothedTargetLatLng: LatLng = LatLng(40.0379, -76.3055)
    private var desiredTargetLatLng: LatLng = LatLng(40.0379, -76.3055)
    private var smoothedBearing: Double = 0.0
    private var desiredBearing: Double = 0.0
    private var smoothedZoom: Double = 16.50
    private var desiredZoom: Double = 16.50
    private var smoothedTilt: Double = 0.0
    private var desiredTilt: Double = 0.0

    private var lastRouteTrimPos: LatLng? = null
    private var lastRouteTrimSegmentIdx: Int = -1
    private var hasInitialFix: Boolean = false
    private var isVehicleStationary: Boolean = true
    private var lastLocationUpdateMs: Long = 0L
    private var lastGpsIntervalMs: Long = 1000L

    private var activeMotionSegment: MotionSegment? = null
    private var frameLoopActive: Boolean = false
    private var lastFrameNanos: Long = 0L
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!frameLoopActive) return
            stepFrameLoop(frameTimeNanos)
            if (frameLoopActive) {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }

    private var cameraViewMode: CameraViewMode = CameraViewMode.MODE_3D
    private var manualStyleMode: SettingsManager.MapStyleMode = styleModeFromUrl(styleUrl)
    private var autoMapStyleEnabled: Boolean = false
    private var lastAutoStyleCheckMs: Long = 0L
    private var currentStyleUrl: String = styleUrl
    private var isDarkMode: Boolean = isDarkOrDuskStyleUrl(styleUrl)
    private var darkModeLightsEnabled: Boolean = true
    private var fullRouteWaypoints: List<GeoPoint> = emptyList()
    private var currentRouteWaypoints: List<GeoPoint> = emptyList()
    private var savedHomePlace: PlaceCandidate? = null
    private var savedWorkPlace: PlaceCandidate? = null

    private val isNavigatingActive: Boolean
        get() = currentRouteWaypoints.size >= 2

    init {
        MapLibre.getInstance(context)
        cameraController.set3DEnabled(cameraViewMode == CameraViewMode.MODE_3D)
        trafficMapOverlay.setDarkMode(isDarkMode)
    }

    private fun hasLocationPermission(): Boolean {
        val ctx = displayContextRef ?: context
        val fineGranted = ContextCompat.checkSelfPermission(
            ctx,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseGranted = ContextCompat.checkSelfPermission(
            ctx,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fineGranted || coarseGranted
    }

    private fun startFrameLoop() {
        if (frameLoopActive) return
        frameLoopActive = true
        lastFrameNanos = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun stopFrameLoop() {
        frameLoopActive = false
        lastFrameNanos = 0L
        Choreographer.getInstance().removeFrameCallback(frameCallback)
    }

    private fun cancelMotionAnimation() {
        activeMotionSegment = null
        stopFrameLoop()
    }

    private fun hasCameraConverged(): Boolean {
        val zoomDiff = abs(desiredZoom - smoothedZoom)
        val tiltDiff = abs(desiredTilt - smoothedTilt)
        val brgDiff = abs(cameraController.shortestAngleDelta(smoothedBearing, desiredBearing))
        val posDiff = distanceMetersBetween(
            GeoPoint(smoothedTargetLatLng.latitude, smoothedTargetLatLng.longitude),
            GeoPoint(desiredTargetLatLng.latitude, desiredTargetLatLng.longitude)
        )
        return zoomDiff <= 0.002 && tiltDiff <= 0.05 && brgDiff <= 0.05 && posDiff <= 0.25
    }

    private fun stepFrameLoop(frameTimeNanos: Long) {
        val dtSec = if (lastFrameNanos == 0L) {
            0.016
        } else {
            ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0).coerceIn(0.001, 0.05)
        }
        lastFrameNanos = frameTimeNanos

        val nowElapsedMs = SystemClock.elapsedRealtime()
        val segment = activeMotionSegment

        if (segment != null) {
            val rawFrac = if (segment.durationMs > 0L) {
                ((nowElapsedMs - segment.startElapsedMs).toDouble() / segment.durationMs.toDouble())
                    .coerceIn(0.0, 1.0)
            } else {
                1.0
            }
            val nextLat = segment.startLat + (segment.endLat - segment.startLat) * rawFrac
            val nextLng = segment.startLng + (segment.endLng - segment.startLng) * rawFrac
            val nextBrg = normalizeAngle360(segment.startBearing + segment.deltaBearing * rawFrac)

            renderedLatLng = LatLng(nextLat, nextLng)
            renderedBearing = nextBrg
            pushLocationToPuck(renderedLatLng, renderedBearing, segment.speedMps)
            syncCurrentStreetBannerOverlay()

            if (rawFrac >= 1.0) {
                activeMotionSegment = null
            }
        }

        val map = mapLibreMap
        val following = cameraController.isFollowing()
        if (map != null && following) {
            syncLocationCameraMode(map)
            val speedMps = segment?.speedMps ?: currentSpeedMps()
            val distManeuver = segment?.distanceToManeuverMeters
                ?: currentManeuverApproach?.distanceToNextManeuverMeters
            val navigating = segment?.isNavigating ?: isNavigatingActive

            val (computedZoom, computedTilt) = cameraController.computeWazeTargets(
                speedMps = speedMps,
                distanceToNextManeuverMeters = distManeuver,
                isNavigating = navigating
            )
            desiredZoom = computedZoom
            desiredTilt = computedTilt
            desiredBearing = normalizeAngle360(renderedBearing)
            desiredTargetLatLng = renderedLatLng

            val zoomAlpha = (1.0 - exp(-ZOOM_FOLLOW_RATE * dtSec)).coerceIn(0.0, 1.0)
            val tiltAlpha = (1.0 - exp(-TILT_FOLLOW_RATE * dtSec)).coerceIn(0.0, 1.0)
            val bearingAlpha = (1.0 - exp(-BEARING_FOLLOW_RATE * dtSec)).coerceIn(0.0, 1.0)
            val posAlpha = (1.0 - exp(-TARGET_FOLLOW_RATE * dtSec)).coerceIn(0.0, 1.0)

            smoothedZoom += (desiredZoom - smoothedZoom) * zoomAlpha
            smoothedTilt += (desiredTilt - smoothedTilt) * tiltAlpha
            val brgDelta = cameraController.shortestAngleDelta(smoothedBearing, desiredBearing)
            smoothedBearing = normalizeAngle360(smoothedBearing + brgDelta * bearingAlpha)
            smoothedTargetLatLng = LatLng(
                smoothedTargetLatLng.latitude + (desiredTargetLatLng.latitude - smoothedTargetLatLng.latitude) * posAlpha,
                smoothedTargetLatLng.longitude + (desiredTargetLatLng.longitude - smoothedTargetLatLng.longitude) * posAlpha
            )

            try {
                val cameraPos = CameraPosition.Builder()
                    .target(smoothedTargetLatLng)
                    .bearing(smoothedBearing)
                    .zoom(smoothedZoom)
                    .tilt(smoothedTilt)
                    .build()
                map.moveCamera(CameraUpdateFactory.newCameraPosition(cameraPos))
                Log.d(
                    "RazorNavCamera",
                    "[STEP_CAMERA] zoom=$smoothedZoom tilt=$smoothedTilt brg=$smoothedBearing target=$smoothedTargetLatLng"
                )
            } catch (_: Exception) {
            }
        }

        if (activeMotionSegment == null && (!following || hasCameraConverged())) {
            stopFrameLoop()
        }
    }

    private fun styleUrlForMode(mode: SettingsManager.MapStyleMode): String = when (mode) {
        SettingsManager.MapStyleMode.DAY -> DEFAULT_OSM_STYLE_URL
        SettingsManager.MapStyleMode.DUSK -> DUSK_OSM_STYLE_URL
        SettingsManager.MapStyleMode.NIGHT -> DARK_OSM_STYLE_URL
    }

    private fun resolveAutoStyleMode(nowMillis: Long = System.currentTimeMillis()): SettingsManager.MapStyleMode {
        val sunElevationDeg = computeSolarElevationDegrees(
            utcMillis = nowMillis,
            latitudeDeg = renderedLatLng.latitude,
            longitudeDeg = renderedLatLng.longitude
        )
        return when {
            sunElevationDeg > 4.0 -> SettingsManager.MapStyleMode.DAY
            sunElevationDeg > -6.0 -> SettingsManager.MapStyleMode.DUSK
            else -> SettingsManager.MapStyleMode.NIGHT
        }
    }

    private fun computeSolarElevationDegrees(
        utcMillis: Long,
        latitudeDeg: Double,
        longitudeDeg: Double
    ): Double {
        val daysSinceJ2000 = (utcMillis / 86_400_000.0) - 10957.5
        val meanLongitudeDeg = (280.460 + 0.9856474 * daysSinceJ2000) % 360.0
        val meanAnomalyRad = Math.toRadians((357.528 + 0.9856003 * daysSinceJ2000) % 360.0)
        val eclipticLongitudeRad = Math.toRadians(
            meanLongitudeDeg + 1.915 * sin(meanAnomalyRad) + 0.020 * sin(2.0 * meanAnomalyRad)
        )
        val obliquityRad = Math.toRadians(23.439 - 0.0000004 * daysSinceJ2000)
        val sinDeclination = sin(obliquityRad) * sin(eclipticLongitudeRad)
        val declinationRad = asin(sinDeclination.coerceIn(-1.0, 1.0))

        val gmstHours = (18.697374558 + 24.06570982441908 * daysSinceJ2000) % 24.0
        val lmstHours = (gmstHours + longitudeDeg / 15.0 + 24.0) % 24.0
        val rightAscensionHours = (Math.toDegrees(
            atan2(cos(obliquityRad) * sin(eclipticLongitudeRad), cos(eclipticLongitudeRad))
        ) / 15.0 + 24.0) % 24.0

        var hourAngleHours = lmstHours - rightAscensionHours
        if (hourAngleHours > 12.0) hourAngleHours -= 24.0
        if (hourAngleHours < -12.0) hourAngleHours += 24.0
        val hourAngleRad = Math.toRadians(hourAngleHours * 15.0)

        val latRad = Math.toRadians(latitudeDeg)
        val sinElevation = sin(latRad) * sin(declinationRad) +
                cos(latRad) * cos(declinationRad) * cos(hourAngleRad)
        return Math.toDegrees(asin(sinElevation.coerceIn(-1.0, 1.0)))
    }

    private fun applyResolvedStyleMode(targetMode: SettingsManager.MapStyleMode) {
        val nextUrl = styleUrlForMode(targetMode)
        val nextIsDarkOrDusk = isDarkOrDuskStyleUrl(nextUrl)
        val styleChanged = currentStyleUrl != nextUrl

        currentStyleUrl = nextUrl
        isDarkMode = nextIsDarkOrDusk
        trafficMapOverlay.setDarkMode(nextIsDarkOrDusk)

        mainHandler.post {
            weatherEffectView?.setDarkMode(nextIsDarkOrDusk)
            syncCurrentStreetBannerOverlay()
            val map = mapLibreMap ?: return@post
            if (styleChanged || activeStyle == null) {
                loadStyle(map, currentStyleUrl)
            }
        }
    }

    private fun maybeRefreshAutoStyleOnMainThread(nowElapsedMs: Long) {
        if (!autoMapStyleEnabled) return
        if (nowElapsedMs - lastAutoStyleCheckMs < AUTO_STYLE_CHECK_INTERVAL_MS) return
        lastAutoStyleCheckMs = nowElapsedMs
        val targetMode = resolveAutoStyleMode()
        val targetUrl = styleUrlForMode(targetMode)
        if (targetUrl != currentStyleUrl) {
            applyResolvedStyleMode(targetMode)
        }
    }

    fun updateTrafficSlowdowns(marks: List<TrafficSlowdownMark>) {
        mainHandler.post {
            trafficMapOverlay.setDarkMode(isDarkMode)
            trafficMapOverlay.updateTrafficMarks(activeStyle, marks)
        }
    }

    fun updateMapHazards(hazards: List<NearbyHazard>) {
        mainHandler.post {
            trafficMapOverlay.setDarkMode(isDarkMode)
            trafficMapOverlay.updateHazards(activeStyle, hazards)
        }
    }

    fun clearTrafficAndHazardMarks() {
        mainHandler.post {
            trafficMapOverlay.clear(activeStyle)
        }
    }

    fun updateManeuverApproach(distanceMeters: Double?, isTurn: Boolean) {
        mainHandler.post {
            currentManeuverApproach = if (isNavigatingActive && distanceMeters != null) {
                ManeuverApproachInfo(distanceToNextManeuverMeters = distanceMeters, isTurn = isTurn)
            } else {
                null
            }
        }
    }

    fun setWeatherCondition(condition: WeatherEffectView.Condition) {
        pendingWeatherCondition = condition
        mainHandler.post {
            weatherEffectView?.setDarkMode(isDarkMode)
            weatherEffectView?.setCondition(condition)
        }
    }

    @Suppress("unused")
    fun setCameraViewMode(mode: CameraViewMode) {
        if (cameraViewMode == mode) return
        cameraViewMode = mode
        cameraController.set3DEnabled(mode == CameraViewMode.MODE_3D)
        if (mode == CameraViewMode.MODE_2D) {
            desiredTilt = 0.0
        }
        mainHandler.post {
            activeStyle?.getLayerAs<FillExtrusionLayer>(BUILDINGS_3D_LAYER_ID)?.setProperties(
                PropertyFactory.fillExtrusionOpacity(0.0f)
            )
            activeStyle?.getLayerAs<FillExtrusionLayer>(JSON_3D_BUILDINGS_LAYER_ID)?.setProperties(
                PropertyFactory.fillExtrusionOpacity(0.0f)
            )
            if (cameraController.isFollowing()) {
                updateWazeCamera(
                    renderedLatLng = renderedLatLng,
                    rawBearing = renderedBearing,
                    speedMps = currentSpeedMps(),
                    distanceToManeuverMeters = currentManeuverApproach?.distanceToNextManeuverMeters,
                    isNavigating = isNavigatingActive,
                    force = true,
                    snapImmediate = false,
                    callerReason = "setCameraViewMode"
                )
            }
            syncCurrentStreetBannerOverlay()
        }
    }

    fun setOnCancelRouteListener(listener: (() -> Unit)?) {
        onCancelRouteClick = listener
        mainHandler.post {
            tripBannerOverlay?.setOnCancelListener(listener)
        }
    }

    fun setOnSecondaryTripActionListener(listener: (() -> Unit)?) {
        onSecondaryTripActionClick = listener
        mainHandler.post {
            tripBannerOverlay?.setOnSecondaryActionListener(listener)
        }
    }

    fun handleSurfaceClick(x: Float, y: Float): Boolean {
        return tripBannerOverlay?.handleSurfaceClick(x, y) == true
    }

    fun updateCurrentStreet(streetName: String?) {
        val normalized = CurrentStreetBannerOverlay.normalizeStreetName(streetName)
        mainHandler.post {
            mainHandler.removeCallbacks(clearStreetRunnable)
            if (!normalized.isNullOrBlank()) {
                currentStreetName = normalized
                lastNonBlankStreetName = normalized
                lastStreetSeenElapsedMs = SystemClock.elapsedRealtime()
                syncCurrentStreetBannerOverlay()
            } else if (!lastNonBlankStreetName.isNullOrBlank()) {
                currentStreetName = lastNonBlankStreetName
                syncCurrentStreetBannerOverlay()
                mainHandler.postDelayed(clearStreetRunnable, STREET_HOLD_MS)
            } else {
                currentStreetName = null
                syncCurrentStreetBannerOverlay()
            }
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            (displayContextRef ?: context).resources.displayMetrics
        ).toInt()

    private fun configureMapUiControls(map: MapLibreMap) {
        map.setMinZoomPreference(3.0)
        map.setMaxZoomPreference(RazorNavCameraController.MAX_ZOOM)
        map.uiSettings.apply {
            isCompassEnabled = false
            isLogoEnabled = false
            isAttributionEnabled = false
            isRotateGesturesEnabled = true
            isTiltGesturesEnabled = true
        }
    }

    private fun currentSpeedMps(): Float {
        val mph = pendingSpeedMph ?: 0.0
        return (mph / RazorNavCameraController.MPS_TO_MPH).toFloat().coerceAtLeast(0f)
    }

    private fun resolveStationaryState(
        currentlyStationary: Boolean,
        speedMps: Float,
        movedMeters: Double
    ): Boolean {
        return if (currentlyStationary) {
            speedMps < STATIONARY_EXIT_SPEED_MPS && movedMeters < 2.0
        } else {
            speedMps < STATIONARY_ENTER_SPEED_MPS && movedMeters < 1.0
        }
    }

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

    private fun planarFactors(latitudeDeg: Double): Pair<Double, Double>? {
        val refLatRad = Math.toRadians(latitudeDeg)
        val metersPerDegLat = 111_132.92 - 559.82 * cos(2.0 * refLatRad) + 1.175 * cos(4.0 * refLatRad)
        val metersPerDegLng = 111_412.84 * cos(refLatRad) - 93.5 * cos(3.0 * refLatRad)
        if (abs(metersPerDegLng) < 1.0) return null
        return metersPerDegLat to metersPerDegLng
    }

    private fun findNearestSegmentIndex(
        point: LatLng,
        waypoints: List<GeoPoint>,
        maxMeters: Double
    ): Int {
        if (waypoints.size < 2 || maxMeters <= 0.0) return -1
        val (metersPerDegLat, metersPerDegLng) = planarFactors(point.latitude) ?: return -1
        val originLat = waypoints.first().latitude
        val originLng = waypoints.first().longitude

        val maxDistSq = maxMeters * maxMeters
        var bestDistSq = maxDistSq
        var bestIdx = -1

        for (i in 0 until waypoints.lastIndex) {
            val proj = cameraController.projectOntoSegment(
                pointLat = point.latitude,
                pointLng = point.longitude,
                originLat = originLat,
                originLng = originLng,
                start = waypoints[i],
                end = waypoints[i + 1],
                metersPerDegLat = metersPerDegLat,
                metersPerDegLng = metersPerDegLng
            )
            if (proj.distSqMeters <= bestDistSq) {
                bestDistSq = proj.distSqMeters
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun snapToRouteIfNear(
        point: LatLng,
        waypoints: List<GeoPoint>,
        maxSnapMeters: Double = 18.0
    ): LatLng {
        if (waypoints.size < 2 || maxSnapMeters <= 0.0) return point
        val (metersPerDegLat, metersPerDegLng) = planarFactors(point.latitude) ?: return point
        val originLat = waypoints.first().latitude
        val originLng = waypoints.first().longitude

        var bestDistSq = maxSnapMeters * maxSnapMeters
        var bestLat = point.latitude
        var bestLng = point.longitude

        for (i in 0 until waypoints.lastIndex) {
            val proj = cameraController.projectOntoSegment(
                pointLat = point.latitude,
                pointLng = point.longitude,
                originLat = originLat,
                originLng = originLng,
                start = waypoints[i],
                end = waypoints[i + 1],
                metersPerDegLat = metersPerDegLat,
                metersPerDegLng = metersPerDegLng
            )
            if (proj.distSqMeters <= bestDistSq) {
                bestDistSq = proj.distSqMeters
                bestLat = proj.projectedLat
                bestLng = proj.projectedLng
            }
        }
        return LatLng(bestLat, bestLng)
    }

    private fun normalizeAngle360(deg: Double): Double {
        val mod = deg % 360.0
        return if (mod < 0.0) mod + 360.0 else mod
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
            val turnAngle = abs(cameraController.shortestAngleDelta(incoming, outgoing))
            if (turnAngle >= 25.0) {
                if (arrows.none { existing -> distanceMetersBetween(existing.location, curr) < 20.0 }) {
                    arrows.add(TurnArrowPoint(location = curr, bearingDeg = outgoing))
                }
            }
        }
        return arrows
    }

    private fun resolveRouteAheadBearing(waypoints: List<GeoPoint>): Double? {
        if (waypoints.size < 2) return null
        val lookAheadMeters = 35.0
        var accumulated = 0.0
        var fallbackSegmentBearing: Double? = null
        for (i in 0 until waypoints.lastIndex) {
            val a = waypoints[i]
            val b = waypoints[i + 1]
            val segLen = distanceMetersBetween(a, b)
            if (segLen > 2.0) {
                val segBearing = bearingBetween(a, b)
                if (fallbackSegmentBearing == null) {
                    fallbackSegmentBearing = segBearing
                }
                if (accumulated + segLen >= lookAheadMeters) {
                    return segBearing
                }
            }
            accumulated += segLen
        }
        return fallbackSegmentBearing ?: bearingBetween(waypoints.first(), waypoints.last())
    }

    private fun resolveHeadingForLocation(
        anchor: LatLng,
        target: LatLng,
        gpsBearing: Float?,
        fallbackBearing: Double,
        speedMps: Float,
        forceRouteHeading: Boolean = false
    ): Double {
        if (forceRouteHeading && currentRouteWaypoints.size >= 2) {
            resolveRouteAheadBearing(currentRouteWaypoints)?.let { return it }
        }

        if (speedMps < RazorNavCameraController.HEADING_FREEZE_SPEED_MPS && !forceRouteHeading) {
            return fallbackBearing
        }

        if (currentRouteWaypoints.size >= 2) {
            val routeHeading = resolveRouteAheadBearing(currentRouteWaypoints)
            if (routeHeading != null) {
                val gpsHeading = if (gpsBearing != null && gpsBearing >= 0f && !gpsBearing.isNaN()) {
                    normalizeAngle360(gpsBearing.toDouble())
                } else {
                    null
                }
                if (gpsHeading == null) return routeHeading
                val diff = cameraController.shortestAngleDelta(gpsHeading, routeHeading)
                if (abs(diff) < 45.0) {
                    return normalizeAngle360(gpsHeading + diff * 0.75)
                }
            }
        }

        val gpsHeading = if (gpsBearing != null && gpsBearing >= 0f && !gpsBearing.isNaN()) {
            normalizeAngle360(gpsBearing.toDouble())
        } else {
            null
        }
        if (gpsHeading != null) {
            return gpsHeading
        }

        val movedMeters = distanceMetersBetween(
            GeoPoint(anchor.latitude, anchor.longitude),
            GeoPoint(target.latitude, target.longitude)
        )
        if (movedMeters >= 1.2) {
            return bearingBetween(
                GeoPoint(anchor.latitude, anchor.longitude),
                GeoPoint(target.latitude, target.longitude)
            )
        }

        return fallbackBearing
    }

    private fun syncCameraControllerState() {
        cameraController.updateSurfaceSize(surfaceWidthPx, surfaceHeightPx)
        cameraController.updateVisibleArea(lastVisibleArea)
        cameraController.setNavigating(isNavigatingActive)
        cameraController.set3DEnabled(cameraViewMode == CameraViewMode.MODE_3D)
    }

    @Suppress("DEPRECATION")
    private fun applyVisibleAreaCameraPadding(force: Boolean = false) {
        val map = mapLibreMap ?: return
        syncCameraControllerState()
        val padding = cameraController.computePadding()
        if (!force && padding == cachedPadding) return
        cachedPadding = padding
        map.setPadding(padding.left, padding.top, padding.right, padding.bottom)
    }

    private fun syncLocationCameraMode(map: MapLibreMap) {
        try {
            if (map.locationComponent.isLocationComponentActivated &&
                map.locationComponent.cameraMode != CameraMode.NONE
            ) {
                map.locationComponent.cameraMode = CameraMode.NONE
            }
        } catch (_: Exception) {
        }
    }

    private fun updateWazeCamera(
        renderedLatLng: LatLng = this.renderedLatLng,
        rawBearing: Double = this.renderedBearing,
        speedMps: Float,
        distanceToManeuverMeters: Double?,
        isNavigating: Boolean,
        force: Boolean = false,
        snapImmediate: Boolean = false,
        callerReason: String = "unspecified"
    ) {
        val map = mapLibreMap ?: return
        if (!force && !cameraController.isFollowing()) return

        syncLocationCameraMode(map)
        syncCameraControllerState()

        val (targetZoom, targetTilt) = cameraController.computeWazeTargets(
            speedMps = speedMps,
            distanceToNextManeuverMeters = distanceToManeuverMeters,
            isNavigating = isNavigating
        )
        val normalizedBearing = normalizeAngle360(rawBearing)

        desiredZoom = targetZoom
        desiredTilt = targetTilt
        desiredBearing = normalizedBearing
        desiredTargetLatLng = renderedLatLng

        if (snapImmediate) {
            smoothedZoom = targetZoom
            smoothedTilt = targetTilt
            smoothedBearing = normalizedBearing
            smoothedTargetLatLng = renderedLatLng
            try {
                val cameraPos = CameraPosition.Builder()
                    .target(smoothedTargetLatLng)
                    .bearing(smoothedBearing)
                    .zoom(smoothedZoom)
                    .tilt(smoothedTilt)
                    .build()
                map.moveCamera(CameraUpdateFactory.newCameraPosition(cameraPos))
            } catch (_: Exception) {
            }
        } else if (cameraController.isFollowing()) {
            Log.d(
                "RazorNavCamera",
                "[CAMERA_TRANSITION] caller=$callerReason nav=$isNavigating zoom=$targetZoom tilt=$targetTilt brg=$normalizedBearing"
            )
            startFrameLoop()
        }
    }

    private fun animateMotionAndCameraTo(
        targetLatLng: LatLng,
        targetBearing: Double,
        speedMps: Float,
        distanceToManeuverMeters: Double?,
        isNavigating: Boolean,
        durationMs: Long
    ) {
        val startLat = renderedLatLng.latitude
        val startLng = renderedLatLng.longitude
        val endLat = targetLatLng.latitude
        val endLng = targetLatLng.longitude
        val startBrg = normalizeAngle360(renderedBearing)
        val deltaBrg = cameraController.shortestAngleDelta(startBrg, normalizeAngle360(targetBearing))
        val clampedDuration = durationMs.coerceIn(250L, 1100L)

        Log.d(
            "RazorNavCamera",
            "[ANIMATION_START] duration=$clampedDuration ms target=$targetLatLng brg=$targetBearing"
        )

        activeMotionSegment = MotionSegment(
            startLat = startLat,
            startLng = startLng,
            endLat = endLat,
            endLng = endLng,
            startBearing = startBrg,
            deltaBearing = deltaBrg,
            speedMps = speedMps,
            distanceToManeuverMeters = distanceToManeuverMeters,
            isNavigating = isNavigating,
            startElapsedMs = SystemClock.elapsedRealtime(),
            durationMs = clampedDuration
        )
        startFrameLoop()
    }

    private fun formatWazeTurnHeadline(rawInstruction: String?): String? {
        val text = rawInstruction?.trim().orEmpty()
        if (text.isBlank()) return null
        val prefixes = listOf(
            "Head slight left onto ",
            "Head slight right onto ",
            "Head sharp left onto ",
            "Head sharp right onto ",
            "Turn slight left onto ",
            "Turn slight right onto ",
            "Turn sharp left onto ",
            "Turn sharp right onto ",
            "Head left onto ",
            "Head right onto ",
            "Turn left onto ",
            "Turn right onto ",
            "Continue onto ",
            "Head onto ",
            "Merge onto ",
            "Keep left onto ",
            "Keep right onto ",
            "Take ramp onto ",
            "Exit onto "
        )
        for (prefix in prefixes) {
            if (text.startsWith(prefix, ignoreCase = true)) {
                val stripped = text.substring(prefix.length).trim()
                if (stripped.isNotBlank()) return stripped
            }
        }
        return text
    }

    override fun updateTurnBanner(instruction: String?, distanceText: String?) {
        updateTurnGuidance(
            active = !instruction.isNullOrBlank() || !distanceText.isNullOrBlank(),
            instruction = instruction,
            distanceText = distanceText,
            maneuverType = Maneuver.TYPE_STRAIGHT,
            secondaryText = null
        )
    }

    fun updateTurnGuidance(
        active: Boolean,
        instruction: String?,
        distanceText: String?,
        maneuverType: Int = Maneuver.TYPE_STRAIGHT,
        secondaryText: String? = null
    ) {
        val cleanInstruction = formatWazeTurnHeadline(instruction)
        val cleanSecondary = secondaryText?.trim()?.takeIf { it.isNotBlank() }
        turnBannerActive = active && (!cleanInstruction.isNullOrBlank() || !distanceText.isNullOrBlank())
        pendingTurnInstruction = cleanInstruction
        pendingTurnDistance = distanceText?.trim()
        pendingManeuverType = maneuverType
        pendingTurnSecondary = cleanSecondary
        mainHandler.post {
            syncTurnBannerOverlay()
        }
    }

    private fun syncTurnBannerOverlay() {
        val overlay = turnBannerOverlay ?: return
        overlay.updateMetrics(surfaceWidthPx, surfaceHeightPx, lastVisibleArea)
        overlay.updateGuidance(
            active = turnBannerActive,
            instruction = pendingTurnInstruction,
            distanceText = pendingTurnDistance,
            maneuverType = pendingManeuverType,
            secondaryText = pendingTurnSecondary
        )
    }

    override fun updateVisibleArea(visibleArea: Rect) {
        val previous = lastVisibleArea
        lastVisibleArea = Rect(visibleArea)
        cameraController.updateVisibleArea(visibleArea)
        val areaChanged = previous == null || previous != visibleArea
        mainHandler.post {
            syncTurnBannerOverlay()
            applySpeedClusterPlacement()
            syncTripBannerOverlay()
            if (areaChanged) {
                applyVisibleAreaCameraPadding(force = false)
                if (cameraController.isFollowing()) {
                    updateWazeCamera(
                        renderedLatLng = renderedLatLng,
                        rawBearing = renderedBearing,
                        speedMps = currentSpeedMps(),
                        distanceToManeuverMeters = currentManeuverApproach?.distanceToNextManeuverMeters,
                        isNavigating = isNavigatingActive,
                        force = true,
                        snapImmediate = false,
                        callerReason = "updateVisibleArea"
                    )
                }
            }
            syncCurrentStreetBannerOverlay()
        }
    }

    private fun computeSpeedClusterReservedWidthPx(): Int {
        return speedClusterContainer
            ?.takeIf { it.isVisible && surfaceWidthPx > 0 && surfaceHeightPx > 0 }
            ?.let { cluster ->
                cluster.measure(
                    View.MeasureSpec.makeMeasureSpec(surfaceWidthPx, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(surfaceHeightPx, View.MeasureSpec.AT_MOST)
                )
                cluster.measuredWidth + dp(22)
            } ?: dp(96)
    }

    private fun syncTripBannerOverlay() {
        val overlay = tripBannerOverlay ?: return
        overlay.setOnCancelListener(onCancelRouteClick)
        overlay.setOnSecondaryActionListener(onSecondaryTripActionClick)
        overlay.updateMetrics(surfaceWidthPx, surfaceHeightPx, lastVisibleArea)
        overlay.updateTrip(
            active = tripBannerActive,
            etaText = pendingTripEta,
            summaryText = pendingTripSummary,
            destinationText = pendingTripDestination
        )
        overlay.applyPlacement(computeSpeedClusterReservedWidthPx())
    }

    private fun applyTripBannerPlacement() {
        val overlay = tripBannerOverlay ?: return
        overlay.updateMetrics(surfaceWidthPx, surfaceHeightPx, lastVisibleArea)
        overlay.applyPlacement(computeSpeedClusterReservedWidthPx())
    }

    private fun syncCurrentStreetBannerOverlay() {
        val overlay = currentStreetBannerOverlay ?: return
        val screenPt = mapLibreMap?.projection?.toScreenLocation(renderedLatLng)
        val fallbackX = surfaceWidthPx * 0.5f
        val fallbackY = surfaceHeightPx * 0.70f
        overlay.updateMetrics(surfaceWidthPx, surfaceHeightPx, lastVisibleArea)
        overlay.updatePuckScreenPosition(
            screenPt?.x ?: fallbackX,
            screenPt?.y ?: fallbackY
        )
        overlay.setDarkMode(isDarkMode)
        val effectiveStreet = currentStreetName ?: lastNonBlankStreetName
        val showStreet = !effectiveStreet.isNullOrBlank()
        overlay.updateStreet(active = showStreet, street = effectiveStreet)
        overlay.applyPlacement(computeSpeedClusterReservedWidthPx())
    }

    override fun updateTripBanner(
        active: Boolean,
        etaText: String?,
        summaryText: String?,
        destinationText: String?
    ) {
        val hasContent = !summaryText.isNullOrBlank() || !etaText.isNullOrBlank() || !destinationText.isNullOrBlank()
        tripBannerActive = active && hasContent
        pendingTripEta = etaText
        pendingTripSummary = summaryText
        pendingTripDestination = destinationText
        mainHandler.post {
            syncTripBannerOverlay()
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
        val clusterW = cluster.measuredWidth.coerceAtLeast(dp(56))
        val clusterH = cluster.measuredHeight.coerceAtLeast(dp(56))

        val rect = lastVisibleArea
        val hasValidRect = rect != null && rect.width() > clusterW && rect.height() > clusterH

        val safeLeft = if (hasValidRect) rect.left else dp(16)
        val safeTop = if (hasValidRect) rect.top else dp(16)
        val safeRight = if (hasValidRect) rect.right else surfaceWidthPx
        val safeBottom = if (hasValidRect) rect.bottom else surfaceHeightPx

        val targetLeft = (safeRight - dp(14) - clusterW)
            .coerceIn(safeLeft + dp(8), (surfaceWidthPx - clusterW - dp(8)).coerceAtLeast(dp(8)))
        val targetTop = (safeBottom - dp(14) - clusterH)
            .coerceIn(safeTop + dp(8), (surfaceHeightPx - clusterH - dp(8)).coerceAtLeast(dp(8)))

        if (
            lp.gravity != (Gravity.TOP or Gravity.START) ||
            lp.leftMargin != targetLeft ||
            lp.topMargin != targetTop
        ) {
            lp.gravity = Gravity.TOP or Gravity.START
            lp.leftMargin = targetLeft
            lp.topMargin = targetTop
            cluster.layoutParams = lp
        }
    }

    private fun buildSpeedCluster(displayContext: Context): LinearLayout {
        val circleDiameter = dp(56)
        val pillBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor("#121417".toColorInt())
            setStroke(dp(2), "#2E3440".toColorInt())
        }
        speedPillBackground = pillBg

        val speedNumber = TextView(displayContext).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
        }

        val mphLabel = TextView(displayContext).apply {
            text = displayContext.getString(R.string.hud_mph)
            setTextColor("#B0B8C4".toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
        }

        val speedPill = LinearLayout(displayContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = pillBg
            setPadding(dp(4), dp(4), dp(4), dp(4))
            addView(speedNumber)
            addView(
                mphLabel,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(1)
                }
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }

        val signLimitNumber = TextView(displayContext).apply {
            setTextColor("#121417".toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
        }

        val limitSign = LinearLayout(displayContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = signBg
            setPadding(dp(4), dp(4), dp(4), dp(4))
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
                    leftMargin = dp(8)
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

    private fun resolveStabilizedSpeedLimit(rawLimitMph: Double?): Double? {
        if (rawLimitMph == null || rawLimitMph <= 0.0) {
            candidateSpeedLimitInt = null
            candidateSpeedLimitStreak = 0
            confirmedSpeedLimitMph = null
            return null
        }
        val rounded = rawLimitMph.roundToInt()
        val currentConfirmed = confirmedSpeedLimitMph?.roundToInt()
        if (currentConfirmed == null) {
            confirmedSpeedLimitMph = rounded.toDouble()
            candidateSpeedLimitInt = rounded
            candidateSpeedLimitStreak = 1
            return confirmedSpeedLimitMph
        }
        if (rounded == currentConfirmed) {
            candidateSpeedLimitInt = rounded
            candidateSpeedLimitStreak = 0
            return confirmedSpeedLimitMph
        }
        if (candidateSpeedLimitInt == rounded) {
            candidateSpeedLimitStreak++
        } else {
            candidateSpeedLimitInt = rounded
            candidateSpeedLimitStreak = 1
        }
        val jumpDelta = abs(rounded - currentConfirmed)
        if (candidateSpeedLimitStreak >= 2 || jumpDelta >= 10) {
            confirmedSpeedLimitMph = rounded.toDouble()
            candidateSpeedLimitStreak = 0
        }
        return confirmedSpeedLimitMph
    }

    private fun applySpeedState() {
        val speedTextView = speedValueView ?: return
        val limitSign = speedLimitSignView ?: return
        val limitTextView = speedLimitValueView ?: return
        val pillBg = speedPillBackground
        val resContext = displayContextRef ?: context

        val speedMph = pendingSpeedMph
        val displaySpeed = if (speedMph != null && speedMph >= 0.0) {
            speedMph.roundToInt()
        } else {
            0
        }
        speedTextView.text = resContext.getString(R.string.hud_speed_value, displaySpeed)

        val limitMph = resolveStabilizedSpeedLimit(pendingSpeedLimitMph)
        if (limitMph != null && limitMph > 0.0) {
            val displayLimit = limitMph.roundToInt()
            limitTextView.text = resContext.getString(R.string.hud_speed_limit_value, displayLimit)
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
        currentStreetBannerOverlay?.applyPlacement(computeSpeedClusterReservedWidthPx())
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
            syncCameraControllerState()

            if (autoMapStyleEnabled) {
                lastAutoStyleCheckMs = SystemClock.elapsedRealtime()
                val resolvedAuto = resolveAutoStyleMode()
                currentStyleUrl = styleUrlForMode(resolvedAuto)
                isDarkMode = isDarkOrDuskStyleUrl(currentStyleUrl)
                trafficMapOverlay.setDarkMode(isDarkMode)
            }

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
            displayContextRef = displayContext
            val pres = Presentation(displayContext, vd.display)
            presentation = pres

            val (initZoom, initTilt) = cameraController.computeWazeTargets(
                speedMps = currentSpeedMps(),
                distanceToNextManeuverMeters = currentManeuverApproach?.distanceToNextManeuverMeters,
                isNavigating = isNavigatingActive
            )
            smoothedZoom = initZoom
            desiredZoom = initZoom
            smoothedTilt = initTilt
            desiredTilt = initTilt
            smoothedBearing = normalizeAngle360(renderedBearing)
            desiredBearing = smoothedBearing
            smoothedTargetLatLng = renderedLatLng
            desiredTargetLatLng = renderedLatLng

            val initCamera = CameraPosition.Builder()
                .target(smoothedTargetLatLng)
                .bearing(smoothedBearing)
                .zoom(smoothedZoom)
                .tilt(smoothedTilt)
                .build()

            val options = MapLibreMapOptions.createFromAttributes(displayContext, null)
                .compassEnabled(false)
                .logoEnabled(false)
                .attributionEnabled(false)
                .rotateGesturesEnabled(true)
                .tiltGesturesEnabled(true)
                .camera(initCamera)

            val mv = MapView(displayContext, options)
            mapView = mv

            val weatherView = WeatherEffectView(displayContext).also {
                it.setDarkMode(isDarkMode)
                it.setCondition(pendingWeatherCondition)
                weatherEffectView = it
            }

            val overlay = TurnBannerOverlay(displayContext).also { turnBannerOverlay = it }
            val turnBanner = overlay.createView()
            val speedCluster = buildSpeedCluster(displayContext)
            val tripOverlay = TripBannerOverlay(displayContext).also {
                it.setOnCancelListener(onCancelRouteClick)
                it.setOnSecondaryActionListener(onSecondaryTripActionClick)
                tripBannerOverlay = it
            }
            val tripBanner = tripOverlay.createView()
            val streetOverlay = CurrentStreetBannerOverlay(displayContext).also {
                currentStreetBannerOverlay = it
            }
            val streetBanner = streetOverlay.createView()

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
                    turnBanner,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.START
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
                    streetBanner,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.START
                    )
                )
                addView(
                    weatherView,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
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
            syncTurnBannerOverlay()
            applySpeedClusterPlacement()
            syncTripBannerOverlay()
            syncCurrentStreetBannerOverlay()

            mv.onCreate(null)
            mv.onStart()
            mv.onResume()

            mv.getMapAsync { map ->
                if (mapView !== mv) return@getMapAsync
                mapLibreMap = map
                configureMapUiControls(map)
                applyVisibleAreaCameraPadding(force = true)
                loadStyle(map, currentStyleUrl)
            }
        }
    }

    override fun panBy(dx: Float, dy: Float) {
        cameraController.onUserGesture()
        mainHandler.post {
            cancelMotionAnimation()
            val map = mapLibreMap ?: return@post
            syncLocationCameraMode(map)
            map.scrollBy(dx, dy)
        }
    }

    override fun zoomBy(zoomDelta: Double) {
        cameraController.onUserGesture()
        mainHandler.post {
            cancelMotionAnimation()
            val map = mapLibreMap ?: return@post
            syncLocationCameraMode(map)
            val nextZoom = (map.cameraPosition.zoom + zoomDelta)
                .coerceIn(RazorNavCameraController.MIN_ZOOM, RazorNavCameraController.MAX_ZOOM)
            map.moveCamera(CameraUpdateFactory.zoomTo(nextZoom))
        }
    }

    private fun isCustomSymbolLayer(layerId: String): Boolean =
        layerId == TURN_ARROW_LAYER_ID ||
                layerId == TrafficSignalOverlay.LAYER_ID ||
                layerId == SAVED_PLACES_LAYER_ID ||
                layerId == POI_ICONS_LAYER_ID ||
                MapBrandingOverlay.isOverlaySymbolLayer(layerId)

    private fun findFirstLabelLayerId(style: Style): String? {
        for (layer in style.layers) {
            if (layer is SymbolLayer && !isCustomSymbolLayer(layer.id)) {
                return layer.id
            }
        }
        return null
    }

    private fun resolveVectorSourceId(style: Style): String? {
        style.getSource(OPENMAPTILES_SOURCE_ID)?.let { return it.id }
        return style.sources.firstOrNull { it is VectorSource }?.id
    }

    private fun loadStyle(map: MapLibreMap, url: String) {
        activeStyle = null
        boundLocationStyle = null
        val gen = ++styleGeneration
        map.setStyle(Style.Builder().fromUri(url)) { style ->
            if (gen != styleGeneration || mapLibreMap !== map) return@setStyle
            configureMapUiControls(map)
            activeStyle = style
            applyVelaNightBasePalette(style)
            installOrUpdate3dBuildings(style)
            installOrUpdateDarkModeLights(style)
            installOrUpdatePoiIcons(style)
            mapBrandingOverlay.installOrUpdate(style, isDarkOrDuskStyleUrl(currentStyleUrl))
            installOrUpdateRoute(style)
            installOrUpdateTurnArrows(style)
            trafficSignalOverlay.installOrUpdate(style)
            trafficMapOverlay.setDarkMode(isDarkMode)
            trafficMapOverlay.render(style)
            installOrUpdateSavedMarkers(style)
            installOrUpdatePuck(style)
            applyVisibleAreaCameraPadding(force = true)
            if (cameraController.isFollowing()) {
                updateWazeCamera(
                    renderedLatLng = renderedLatLng,
                    rawBearing = renderedBearing,
                    speedMps = currentSpeedMps(),
                    distanceToManeuverMeters = currentManeuverApproach?.distanceToNextManeuverMeters,
                    isNavigating = isNavigatingActive,
                    force = true,
                    snapImmediate = true,
                    callerReason = "loadStyle"
                )
            }
            syncCurrentStreetBannerOverlay()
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
        style.getLayerAs<FillExtrusionLayer>(JSON_3D_BUILDINGS_LAYER_ID)?.setProperties(
            PropertyFactory.fillExtrusionOpacity(0.0f)
        )
        val existing = style.getLayerAs<FillExtrusionLayer>(BUILDINGS_3D_LAYER_ID)
        if (existing != null) {
            existing.setProperties(PropertyFactory.fillExtrusionOpacity(0.0f))
            return
        }
        val sourceId = resolveVectorSourceId(style) ?: return

        val extrusionColor: Int = when (currentStyleUrl) {
            DARK_OSM_STYLE_URL -> "#2A4A73".toColorInt()
            DUSK_OSM_STYLE_URL -> "#334169".toColorInt()
            else -> "#CBD5E1".toColorInt()
        }

        val extrusionLayer = FillExtrusionLayer(BUILDINGS_3D_LAYER_ID, sourceId).apply {
            sourceLayer = "building"
            minZoom = 13.5f
            setProperties(
                PropertyFactory.fillExtrusionColor(extrusionColor),
                PropertyFactory.fillExtrusionHeight(
                    Expression.coalesce(
                        Expression.get("render_height"),
                        Expression.get("height"),
                        Expression.literal(8.5)
                    )
                ),
                PropertyFactory.fillExtrusionBase(
                    Expression.coalesce(
                        Expression.get("render_min_height"),
                        Expression.get("min_height"),
                        Expression.literal(0.0)
                    )
                ),
                PropertyFactory.fillExtrusionOpacity(0.0f)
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
        val supportsStreetLights = isDarkOrDuskStyleUrl(currentStyleUrl)
        val targetVisibility = if (supportsStreetLights && darkModeLightsEnabled) {
            Property.VISIBLE
        } else {
            Property.NONE
        }

        style.getLayer(STREET_LIGHTS_HALO_LAYER_ID)?.setProperties(
            PropertyFactory.visibility(targetVisibility)
        )
        style.getLayer(STREET_LIGHTS_CORE_LAYER_ID)?.setProperties(
            PropertyFactory.visibility(targetVisibility)
        )

        val existingGlow = style.getLayerAs<CircleLayer>(DARK_LIGHTS_GLOW_LAYER_ID)
        val existingCore = style.getLayerAs<CircleLayer>(DARK_LIGHTS_CORE_LAYER_ID)
        if (!supportsStreetLights || !darkModeLightsEnabled) {
            existingGlow?.let { style.removeLayer(it) }
            existingCore?.let { style.removeLayer(it) }
        }
    }

    @Suppress("UsePropertyAccessSyntax")
    private fun installOrUpdatePoiIcons(style: Style) {
        if (style.getLayerAs<SymbolLayer>(POI_ICONS_LAYER_ID) != null) return
        val sourceId = resolveVectorSourceId(style) ?: return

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

        val poiLayer = SymbolLayer(POI_ICONS_LAYER_ID, sourceId).apply {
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

        val clippedWaypoints = cameraController.clipRouteBehindPuck(
            puckPos = renderedLatLng,
            waypoints = currentRouteWaypoints
        )
        val arrowPoints = extractTurnArrowPoints(clippedWaypoints)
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

    override fun setTrafficSignals(signals: List<GeoPoint>) {
        mainHandler.post {
            val anchor = GeoPoint(renderedLatLng.latitude, renderedLatLng.longitude)
            trafficSignalOverlay.updateSignals(signals, anchor, activeStyle)
        }
    }

    private fun installOrUpdateRoute(style: Style) {
        val visibleWaypoints = cameraController.clipRouteBehindPuck(
            puckPos = renderedLatLng,
            waypoints = currentRouteWaypoints
        )
        val points: List<Point> = visibleWaypoints.map { Point.fromLngLat(it.longitude, it.latitude) }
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

        val isDarkOrDusk = isDarkOrDuskStyleUrl(currentStyleUrl)
        val casingColorInt: Int = if (isDarkOrDusk) {
            Color.argb(255, 8, 51, 68)
        } else {
            Color.argb(255, 13, 71, 161)
        }
        val routeColorInt: Int = if (isDarkOrDusk) {
            Color.argb(255, 34, 211, 238)
        } else {
            Color.argb(255, 41, 121, 255)
        }
        val casingWidth = if (isDarkOrDusk) 19f else 16f
        val routeWidth = if (isDarkOrDusk) 13f else 11f

        val existingCasing = style.getLayerAs<LineLayer>(ROUTE_CASING_LAYER_ID)
        if (existingCasing != null) {
            existingCasing.setProperties(
                PropertyFactory.lineColor(casingColorInt),
                PropertyFactory.lineWidth(casingWidth),
                PropertyFactory.lineOpacity(1.0f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
        } else {
            val casingLayer = LineLayer(ROUTE_CASING_LAYER_ID, ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(casingColorInt),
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
                PropertyFactory.lineColor(routeColorInt),
                PropertyFactory.lineWidth(routeWidth),
                PropertyFactory.lineOpacity(1.0f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
        } else {
            val layer = LineLayer(ROUTE_LAYER_ID, ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(routeColorInt),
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

    private fun trimPassedRoutePoints(pos: LatLng, force: Boolean = false) {
        if (fullRouteWaypoints.size < 2) return
        val speedMps = currentSpeedMps()
        if (!force && speedMps < 1.0f) return

        val lastPos = lastRouteTrimPos
        if (!force && lastPos != null) {
            val movedSinceTrim = distanceMetersBetween(
                GeoPoint(lastPos.latitude, lastPos.longitude),
                GeoPoint(pos.latitude, pos.longitude)
            )
            if (movedSinceTrim < ROUTE_TRIM_MIN_MOVE_METERS) return
        }

        val maxSnap = if (speedMps < 2.0f) 35.0 else 25.0
        val segIdx = findNearestSegmentIndex(pos, fullRouteWaypoints, maxMeters = maxSnap)
        if (segIdx in 0 until fullRouteWaypoints.lastIndex) {
            lastRouteTrimPos = pos
            val segmentAdvanced = segIdx != lastRouteTrimSegmentIdx
            lastRouteTrimSegmentIdx = segIdx

            val snapped = snapToRouteIfNear(pos, fullRouteWaypoints, maxSnapMeters = maxSnap)
            val posGeo = GeoPoint(snapped.latitude, snapped.longitude)
            val nextVertex = fullRouteWaypoints[segIdx + 1]
            val remaining = mutableListOf<GeoPoint>()
            if (distanceMetersBetween(posGeo, nextVertex) > 4.0) {
                remaining.add(posGeo)
            }
            remaining.addAll(fullRouteWaypoints.subList(segIdx + 1, fullRouteWaypoints.size))
            currentRouteWaypoints = remaining
            if (force || segmentAdvanced) {
                activeStyle?.let { style ->
                    installOrUpdateRoute(style)
                    installOrUpdateTurnArrows(style)
                }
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

    @SuppressLint("MissingPermission")
    private fun installOrUpdatePuck(style: Style) {
        val map = mapLibreMap ?: return
        val resContext = displayContextRef ?: context

        style.removeImage(PUCK_IMAGE_ID)
        val puckBitmap = createNavigationPuckBitmap()
        style.addImage(PUCK_IMAGE_ID, puckBitmap)

        val options = LocationComponentOptions.builder(resContext)
            .pulseEnabled(false)
            .accuracyAlpha(0.0f)
            .gpsName(PUCK_IMAGE_ID)
            .bearingName(PUCK_IMAGE_ID)
            .compassAnimationEnabled(false)
            .accuracyAnimationEnabled(false)
            .trackingAnimationDurationMultiplier(0.55f)
            .elevation(8f)
            .maxZoomIconScale(0.76f)
            .minZoomIconScale(0.62f)
            .build()

        val locationComponent = map.locationComponent
        val styleChanged = boundLocationStyle !== style
        if (styleChanged && locationComponent.isLocationComponentActivated) {
            try {
                locationComponent.isLocationComponentEnabled = false
            } catch (_: SecurityException) {
            }
        }
        if (!locationComponent.isLocationComponentActivated || styleChanged) {
            val activationOptions = LocationComponentActivationOptions.builder(resContext, style)
                .locationComponentOptions(options)
                .useDefaultLocationEngine(false)
                .build()
            locationComponent.activateLocationComponent(activationOptions)
            boundLocationStyle = style
        } else {
            locationComponent.applyStyle(options)
        }

        if (hasLocationPermission()) {
            try {
                locationComponent.isLocationComponentEnabled = true
                locationComponent.renderMode = RenderMode.GPS
                locationComponent.cameraMode = CameraMode.NONE
                pushLocationToPuck(renderedLatLng, renderedBearing, currentSpeedMps())
            } catch (_: SecurityException) {
            }
        }
    }

    private fun pushLocationToPuck(latLng: LatLng, bearingDeg: Double, speedMps: Float) {
        val normalizedBearing = normalizeAngle360(bearingDeg)
        val locationComponent = mapLibreMap?.locationComponent ?: return
        if (!locationComponent.isLocationComponentActivated || !hasLocationPermission()) return

        val syntheticLocation = Location("razornav").apply {
            latitude = latLng.latitude
            longitude = latLng.longitude
            bearing = normalizedBearing.toFloat()
            speed = speedMps
            accuracy = 4f
            time = System.currentTimeMillis()
        }
        try {
            locationComponent.forceLocationUpdate(syntheticLocation)
        } catch (_: SecurityException) {
        }
    }

    private fun applyPuckPose(
        latLng: LatLng,
        bearingDeg: Double,
        speedMps: Float = currentSpeedMps()
    ) {
        renderedLatLng = latLng
        renderedBearing = normalizeAngle360(bearingDeg)
        pushLocationToPuck(renderedLatLng, renderedBearing, speedMps)
        syncCurrentStreetBannerOverlay()
    }

    override fun setRoute(waypoints: List<GeoPoint>) {
        if (waypoints.size < 2) return
        cameraController.resumeFollowing()
        fullRouteWaypoints = waypoints
        currentRouteWaypoints = waypoints
        lastRouteTrimPos = null
        lastRouteTrimSegmentIdx = -1
        cameraController.setNavigating(true)

        val routeStart = LatLng(waypoints.first().latitude, waypoints.first().longitude)
        val basePos = if (!hasInitialFix) {
            hasInitialFix = true
            routeStart
        } else {
            renderedLatLng
        }
        val snappedStart = snapToRouteIfNear(basePos, waypoints, maxSnapMeters = 120.0)
        val resolved = resolveHeadingForLocation(
            anchor = snappedStart,
            target = snappedStart,
            gpsBearing = null,
            fallbackBearing = renderedBearing,
            speedMps = currentSpeedMps(),
            forceRouteHeading = true
        )
        currentLatLng = snappedStart
        currentBearing = resolved
        mainHandler.post {
            activeMotionSegment = null
            syncCurrentStreetBannerOverlay()
            applyVisibleAreaCameraPadding(force = true)
            trimPassedRoutePoints(snappedStart, force = true)
            applyPuckPose(snappedStart, resolved)
            activeStyle?.let { style ->
                installOrUpdateRoute(style)
                installOrUpdateTurnArrows(style)
                trafficSignalOverlay.installOrUpdate(style)
                trafficMapOverlay.render(style)
            }
            if (cameraController.isFollowing()) {
                updateWazeCamera(
                    renderedLatLng = snappedStart,
                    rawBearing = resolved,
                    speedMps = currentSpeedMps(),
                    distanceToManeuverMeters = currentManeuverApproach?.distanceToNextManeuverMeters,
                    isNavigating = true,
                    force = true,
                    snapImmediate = false,
                    callerReason = "setRoute"
                )
            }
        }
    }

    override fun clearRoute() {
        fullRouteWaypoints = emptyList()
        currentRouteWaypoints = emptyList()
        lastRouteTrimPos = null
        lastRouteTrimSegmentIdx = -1
        currentManeuverApproach = null
        cameraController.setNavigating(false)
        cameraController.resumeFollowing()
        tripBannerActive = false
        pendingTripEta = null
        pendingTripSummary = null
        pendingTripDestination = null
        turnBannerActive = false
        pendingTurnInstruction = null
        pendingTurnDistance = null
        pendingTurnSecondary = null
        pendingManeuverType = Maneuver.TYPE_STRAIGHT
        mainHandler.post {
            activeMotionSegment = null
            syncTripBannerOverlay()
            syncTurnBannerOverlay()
            syncCurrentStreetBannerOverlay()
            trafficSignalOverlay.clearSignals(activeStyle)
            trafficMapOverlay.clear(activeStyle)
            activeStyle?.let { style ->
                installOrUpdateRoute(style)
                installOrUpdateTurnArrows(style)
            }
            applyVisibleAreaCameraPadding(force = true)
            updateWazeCamera(
                renderedLatLng = renderedLatLng,
                rawBearing = renderedBearing,
                speedMps = currentSpeedMps(),
                distanceToManeuverMeters = null,
                isNavigating = false,
                force = true,
                snapImmediate = false,
                callerReason = "clearRoute"
            )
        }
    }

    override fun fitBounds(points: List<GeoPoint>) {
        if (points.size < 2) return
        cameraController.onRoutePreviewRequested()
        mainHandler.post {
            cancelMotionAnimation()
            val map = mapLibreMap ?: return@post
            syncLocationCameraMode(map)
            val bounds = cameraController.buildBounds(
                points.map { LatLng(it.latitude, it.longitude) }
            ) ?: return@post
            val padding = cameraController.computePadding()
            cachedPadding = padding
            val extraPad = (60 * (displayContextRef ?: context).resources.displayMetrics.density).toInt()
            map.animateCamera(
                CameraUpdateFactory.newLatLngBounds(
                    bounds,
                    padding.left + extraPad,
                    padding.top + extraPad,
                    padding.right + extraPad,
                    padding.bottom + extraPad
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
        mainHandler.removeCallbacks(clearStreetRunnable)
        cancelMotionAnimation()
        styleGeneration++
        currentManeuverApproach = null
        boundLocationStyle = null
        try {
            mapLibreMap?.locationComponent?.isLocationComponentEnabled = false
        } catch (_: SecurityException) {
        }
        activeStyle = null
        mapLibreMap = null
        displayContextRef = null
        surfaceWidthPx = 0
        surfaceHeightPx = 0
        cachedPadding = CameraPaddingInsets(0, 0, 0, 0)
        cameraController.updateSurfaceSize(0, 0)
        lastRouteTrimPos = null
        lastRouteTrimSegmentIdx = -1
        weatherEffectView = null
        turnBannerOverlay?.clear()
        turnBannerOverlay = null
        tripBannerOverlay?.clear()
        tripBannerOverlay = null
        currentStreetBannerOverlay?.clear()
        currentStreetBannerOverlay = null
        speedClusterContainer = null
        speedValueView = null
        speedPillBackground = null
        speedLimitSignView = null
        speedLimitValueView = null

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

    override fun updateLocation(latitude: Double, longitude: Double, bearing: Float?) {
        val rawLatLng = LatLng(latitude, longitude)

        mainHandler.post {
            val nowMs = SystemClock.elapsedRealtime()
            maybeRefreshAutoStyleOnMainThread(nowMs)

            val speedMps = currentSpeedMps()

            if (!hasInitialFix) {
                hasInitialFix = true
                isVehicleStationary = true
                lastLocationUpdateMs = nowMs
                val initialLatLng = if (fullRouteWaypoints.size >= 2) {
                    snapToRouteIfNear(rawLatLng, fullRouteWaypoints, maxSnapMeters = 35.0)
                } else {
                    rawLatLng
                }
                val initialBearing = resolveHeadingForLocation(
                    anchor = initialLatLng,
                    target = initialLatLng,
                    gpsBearing = bearing,
                    fallbackBearing = currentBearing,
                    speedMps = speedMps,
                    forceRouteHeading = isNavigatingActive
                )
                smoothedBearing = initialBearing
                desiredBearing = initialBearing
                val (initZoom, initTilt) = cameraController.computeWazeTargets(
                    speedMps = speedMps,
                    distanceToNextManeuverMeters = currentManeuverApproach?.distanceToNextManeuverMeters,
                    isNavigating = isNavigatingActive
                )
                smoothedZoom = initZoom
                desiredZoom = initZoom
                smoothedTilt = initTilt
                desiredTilt = initTilt
                smoothedTargetLatLng = initialLatLng
                desiredTargetLatLng = initialLatLng

                currentLatLng = initialLatLng
                currentBearing = initialBearing
                renderedLatLng = initialLatLng
                renderedBearing = initialBearing

                trimPassedRoutePoints(initialLatLng, force = true)
                applyVisibleAreaCameraPadding(force = false)
                applyPuckPose(initialLatLng, initialBearing, speedMps)
                if (cameraController.isFollowing()) {
                    updateWazeCamera(
                        renderedLatLng = initialLatLng,
                        rawBearing = initialBearing,
                        speedMps = speedMps,
                        distanceToManeuverMeters = currentManeuverApproach?.distanceToNextManeuverMeters,
                        isNavigating = isNavigatingActive,
                        force = true,
                        snapImmediate = true,
                        callerReason = "initialFix"
                    )
                }
                syncCurrentStreetBannerOverlay()
                return@post
            }

            val deltaMs = if (lastLocationUpdateMs > 0L) (nowMs - lastLocationUpdateMs) else 1000L
            if (deltaMs in 200L..2000L) {
                lastGpsIntervalMs = deltaMs
            }
            lastLocationUpdateMs = nowMs

            val startLatLng = renderedLatLng
            val startBearing = renderedBearing

            val rawMovedMeters = distanceMetersBetween(
                GeoPoint(startLatLng.latitude, startLatLng.longitude),
                GeoPoint(rawLatLng.latitude, rawLatLng.longitude)
            )

            val stationaryNow = resolveStationaryState(isVehicleStationary, speedMps, rawMovedMeters)
            isVehicleStationary = stationaryNow

            Log.d("RazorNavCamera", "[GPS_FIX] speedMps=$speedMps, movedMeters=$rawMovedMeters, stationary=$stationaryNow")

            if (stationaryNow) {
                currentLatLng = rawLatLng
                activeMotionSegment = null
                pushLocationToPuck(renderedLatLng, renderedBearing, 0f)
                syncCurrentStreetBannerOverlay()
                if (cameraController.isFollowing()) {
                    updateWazeCamera(
                        renderedLatLng = renderedLatLng,
                        rawBearing = renderedBearing,
                        speedMps = 0f,
                        distanceToManeuverMeters = currentManeuverApproach?.distanceToNextManeuverMeters,
                        isNavigating = isNavigatingActive,
                        force = true,
                        snapImmediate = false,
                        callerReason = "stationaryFollow"
                    )
                }
                return@post
            }

            val snapLimitMeters = if (fullRouteWaypoints.size >= 2 && speedMps >= 1.2f) 20.0 else 0.0
            val targetLatLng = if (snapLimitMeters > 0.0) {
                snapToRouteIfNear(rawLatLng, fullRouteWaypoints, maxSnapMeters = snapLimitMeters)
            } else {
                rawLatLng
            }

            val movedMeters = distanceMetersBetween(
                GeoPoint(startLatLng.latitude, startLatLng.longitude),
                GeoPoint(targetLatLng.latitude, targetLatLng.longitude)
            )
            if (movedMeters < 0.8 && speedMps < STATIONARY_ENTER_SPEED_MPS) {
                isVehicleStationary = true
                currentLatLng = targetLatLng
                activeMotionSegment = null
                pushLocationToPuck(renderedLatLng, renderedBearing, 0f)
                syncCurrentStreetBannerOverlay()
                return@post
            }

            val resolvedBearing = resolveHeadingForLocation(
                anchor = startLatLng,
                target = targetLatLng,
                gpsBearing = bearing,
                fallbackBearing = startBearing,
                speedMps = speedMps
            )

            currentLatLng = targetLatLng
            currentBearing = resolvedBearing

            trimPassedRoutePoints(targetLatLng, force = false)

            animateMotionAndCameraTo(
                targetLatLng = targetLatLng,
                targetBearing = resolvedBearing,
                speedMps = speedMps,
                distanceToManeuverMeters = currentManeuverApproach?.distanceToNextManeuverMeters,
                isNavigating = isNavigatingActive,
                durationMs = (lastGpsIntervalMs * 0.95).toLong()
            )
        }
    }

    override fun zoomIn() {
        zoomBy(0.5)
    }

    override fun zoomOut() {
        zoomBy(-0.5)
    }

    override fun recenter() {
        cameraController.resumeFollowing()
        mainHandler.post {
            activeMotionSegment = null
            applyVisibleAreaCameraPadding(force = true)
            updateWazeCamera(
                renderedLatLng = renderedLatLng,
                rawBearing = renderedBearing,
                speedMps = currentSpeedMps(),
                distanceToManeuverMeters = currentManeuverApproach?.distanceToNextManeuverMeters,
                isNavigating = isNavigatingActive,
                force = true,
                snapImmediate = false,
                callerReason = "recenter"
            )
            syncCurrentStreetBannerOverlay()
        }
    }

    override fun setMapStyleMode(mode: SettingsManager.MapStyleMode) {
        manualStyleMode = mode
        if (!autoMapStyleEnabled) {
            applyResolvedStyleMode(mode)
        }
    }

    override fun setAutoMapStyleEnabled(enabled: Boolean) {
        autoMapStyleEnabled = enabled
        lastAutoStyleCheckMs = SystemClock.elapsedRealtime()
        val effectiveMode = if (enabled) resolveAutoStyleMode() else manualStyleMode
        applyResolvedStyleMode(effectiveMode)
    }

    override fun setDarkMode(enabled: Boolean) {
        setMapStyleMode(if (enabled) SettingsManager.MapStyleMode.NIGHT else SettingsManager.MapStyleMode.DAY)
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
        val size = 180
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val cy = size / 2f

        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(72, 56, 189, 248)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, 68f, haloPaint)

        val shadowPath = Path().apply {
            moveTo(cx, cy - 48f)
            lineTo(cx + 38f, cy + 38f)
            lineTo(cx, cy + 18f)
            lineTo(cx - 38f, cy + 38f)
            close()
        }
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#66020617".toColorInt()
            style = Paint.Style.FILL
        }
        canvas.withTranslation(y = 5f) {
            drawPath(shadowPath, shadowPaint)
        }

        val chevronPath = Path().apply {
            moveTo(cx, cy - 50f)
            lineTo(cx + 38f, cy + 36f)
            lineTo(cx, cy + 16f)
            lineTo(cx - 38f, cy + 36f)
            close()
        }

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                cx, cy - 50f, cx, cy + 36f,
                "#38BDF8".toColorInt(),
                "#0284C7".toColorInt(),
                Shader.TileMode.CLAMP
            )
            style = Paint.Style.FILL
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 6.5f
            strokeJoin = Paint.Join.ROUND
        }

        canvas.drawPath(chevronPath, fillPaint)
        canvas.drawPath(chevronPath, strokePaint)

        return bitmap
    }

    companion object {
        private const val ROUTE_TRIM_MIN_MOVE_METERS = 8.0
        private const val STATIONARY_ENTER_SPEED_MPS = 0.7f
        private const val STATIONARY_EXIT_SPEED_MPS = 1.2f
        private const val ZOOM_FOLLOW_RATE = 5.5
        private const val TILT_FOLLOW_RATE = 5.0
        private const val BEARING_FOLLOW_RATE = 7.5
        private const val TARGET_FOLLOW_RATE = 9.0

        private const val PUCK_IMAGE_ID = "razornav-puck"
        private const val ROUTE_SOURCE_ID = "razornav-route-source"
        private const val ROUTE_CASING_LAYER_ID = "razornav-route-casing-layer"
        private const val ROUTE_LAYER_ID = "razornav-route-layer"
        private const val TURN_ARROW_ICON_ID = "razornav-turn-arrow-icon"
        private const val TURN_ARROW_SOURCE_ID = "razornav-turn-arrow-source"
        private const val TURN_ARROW_LAYER_ID = "razornav-turn-arrow-layer"
        private const val ARROW_BEARING_PROP = "arrow_bearing"
        private const val BUILDINGS_3D_LAYER_ID = "razornav-3d-buildings"
        private const val JSON_3D_BUILDINGS_LAYER_ID = "building-3d"
        private const val DARK_MINOR_ROADS_LAYER_ID = "razornav-dark-minor-roads"
        private const val DARK_ROADS_LAYER_ID = "razornav-dark-roads"
        private const val DARK_LIGHTS_GLOW_LAYER_ID = "razornav-dark-lights-glow"
        private const val DARK_LIGHTS_CORE_LAYER_ID = "razornav-dark-lights-core"
        private const val STREET_LIGHTS_HALO_LAYER_ID = "street_lights_halo"
        private const val STREET_LIGHTS_CORE_LAYER_ID = "street_lights_core"
        private const val POI_ICONS_LAYER_ID = "razornav-poi-icons-layer"
        private const val POI_FUEL_ICON_ID = "razornav-poi-fuel"
        private const val POI_GROCERY_ICON_ID = "razornav-poi-grocery"
        private const val POI_FOOD_ICON_ID = "razornav-poi-food"
        private const val POI_SHOP_ICON_ID = "razornav-poi-shop"
        private const val OPENMAPTILES_SOURCE_ID = "openmaptiles"
        private const val SAVED_PLACES_SOURCE_ID = "razornav-saved-places-source"
        private const val SAVED_PLACES_LAYER_ID = "razornav-saved-places-layer"
        private const val HOME_ICON_ID = "razornav-home-marker"
        private const val WORK_ICON_ID = "razornav-work-marker"
        private const val MARKER_ICON_PROP = "marker_icon"

        private const val STREET_HOLD_MS = 2500L
        private const val AUTO_STYLE_CHECK_INTERVAL_MS = 30_000L

        const val DEFAULT_OSM_STYLE_URL = "asset://razornav_day.json"
        const val DUSK_OSM_STYLE_URL = "asset://razornav_dusk.json"
        const val DARK_OSM_STYLE_URL = "asset://razornav_night.json"

        fun styleModeFromUrl(url: String): SettingsManager.MapStyleMode = when (url) {
            DUSK_OSM_STYLE_URL -> SettingsManager.MapStyleMode.DUSK
            DARK_OSM_STYLE_URL -> SettingsManager.MapStyleMode.NIGHT
            else -> SettingsManager.MapStyleMode.DAY
        }

        fun isDarkOrDuskStyleUrl(url: String): Boolean =
            url == DARK_OSM_STYLE_URL || url == DUSK_OSM_STYLE_URL
    }
}