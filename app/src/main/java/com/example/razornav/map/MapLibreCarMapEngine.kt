@file:Suppress("SpellCheckingInspection")

package com.example.razornav.map

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import androidx.car.app.navigation.model.Maneuver
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import androidx.core.graphics.withTranslation
import androidx.core.view.isVisible
import com.example.razornav.R
import com.example.razornav.data.SettingsManager
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.JunctionCloseUpState
import com.example.razornav.routing.LaneGuideline
import com.example.razornav.routing.NearbyHazard
import com.example.razornav.routing.PlaceCandidate
import com.example.razornav.routing.RoadFeature
import com.example.razornav.routing.RoadFeatureKind
import com.example.razornav.routing.SpeedCamera
import com.example.razornav.routing.WazeBounds
import com.example.razornav.routing.WazeLiveAlert
import com.example.razornav.routing.WazeTrafficJam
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
import org.maplibre.android.geometry.LatLngBounds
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

/** Phone-only POI data taken from a rendered map feature. */
data class PhonePoiHit(
    val name: String,
    val category: String,
    val subtitle: String,
    val location: GeoPoint?,
    val details: Map<String, String>,
    val layerId: String
)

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

    private val mainHandler = Handler(Looper.getMainLooper())
    private var displayContextRef: Context? = null
    private var mapContainer: FrameLayout? = null
    private var mapView: MapView? = null
    private var mapTouchListener: View.OnTouchListener? = null
    private var mapLibreMap: MapLibreMap? = null
    private var activeStyle: Style? = null
    private var boundLocationStyle: Style? = null
    private var styleGeneration: Int = 0

    private val phoneCameraController = RazorNavCameraController()
    private val carCameraController = AndroidAutoCameraController()
    private val trafficMapOverlay = TrafficMapOverlay()
    private val speedCameraOverlay = SpeedCameraOverlay()
    private val wazeTrafficOverlay = WazeTrafficOverlay()
    private val wazeAlertOverlay = WazeAlertOverlay()
    private val mapBrandingOverlay = MapBrandingOverlay()
    private var onMapViewportChanged: ((GeoPoint?, WazeBounds?) -> Unit)? = null
    private var currentManeuverApproach: ManeuverApproachInfo? = null
    private var junctionCloseUpState: JunctionCloseUpState = JunctionCloseUpState()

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
    private var pendingTurnExitNumber: String? = null
    private var pendingTurnRoundaboutExitCount: Int = 0
    private var pendingTurnLanes: List<LaneGuideline> = emptyList()
    private var pendingManeuverType: Int = Maneuver.TYPE_STRAIGHT

    private var speedClusterContainer: LinearLayout? = null
    private var speedValueView: TextView? = null
    private var speedPillBackground: GradientDrawable? = null
    private var speedLimitSignView: LinearLayout? = null
    private var speedLimitValueView: TextView? = null
    private var pendingSpeedMph: Double? = null
    private var pendingSpeedLimitMph: Double? = null
    private var renderedSpeedLimitMph: Int? = null
    private var speedAlertThresholdMph: Int = SettingsManager.DEFAULT_SPEED_THRESHOLD_MPH
    private var speedAlertEnabled: Boolean = true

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

    private val intersectionSignLayerController = IntersectionSignLayerController()
    private val trafficSignalOverlay = TrafficSignalOverlay()
    private val streetCalloutOverlay = StreetNameCalloutOverlay()
    private var pendingCalloutActive: Boolean = false
    private var pendingCalloutLabel: String? = null
    private var pendingCalloutLocation: GeoPoint? = null
    private var lastCalloutLabel: String? = null
    private var lastCalloutGeo: GeoPoint? = null
    private var parkedCarPin: ParkedCarPin? = null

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
    private var lastRouteRenderPuck: LatLng? = null
    private var lastRouteRenderMs: Long = 0L
    private var hasInitialFix: Boolean = false
    private var isVehicleStationary: Boolean = true
    private val navGlide = NavGlide()
    private val trustedHeading = TrustedHeadingTracker()
    private var glideActive: Boolean = false
    private val routeGlide = RouteGlide()
    private var routeMotionActive: Boolean = false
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
    private var buildings3DEnabled: Boolean = true
    private var wazePuckOnCarEnabled: Boolean = false
    private var routeTrafficColorsEnabled: Boolean = true
    private var wazeJams: List<WazeTrafficJam> = emptyList()
    private var phoneThemeEnabled: Boolean = false
    private var phoneCloseUpEnabled: Boolean = false
    private var phonePuckBitmapProvider: (() -> Bitmap)? = null
    private var phoneRouteArrowBitmapProvider: (() -> Bitmap)? = null
    private var onPhoneStreetChanged: ((String?) -> Unit)? = null
    private var onPhonePuckAnchorChanged: ((Float, Float) -> Unit)? = null
    private var phoneDroppedPin: GeoPoint? = null
    private var phonePreviewWaypoints: List<GeoPoint> = emptyList()
    private var phonePreviewRoutes: List<List<GeoPoint>> = emptyList()
    private var phonePreviewSelectedIndex: Int = 0
    private var mapOverlaysVisible: Boolean = true
    private var fullRouteWaypoints: List<GeoPoint> = emptyList()
    private var currentRouteWaypoints: List<GeoPoint> = emptyList()
    private var savedHomePlace: PlaceCandidate? = null
    private var savedWorkPlace: PlaceCandidate? = null

    private val isNavigatingActive: Boolean
        get() = currentRouteWaypoints.size >= 2

    private fun isCameraFollowing(): Boolean =
        if (phoneThemeEnabled) phoneCameraController.isFollowing()
        else carCameraController.isFollowing()

    private fun setCamera3DEnabled(enabled: Boolean) {
        phoneCameraController.set3DEnabled(enabled)
        carCameraController.set3DEnabled(enabled)
    }

    private fun setCameraDisplayDensity(density: Float) {
        phoneCameraController.updateDensity(density)
        carCameraController.updateDensity(density)
    }

    private fun setCameraNavigating(navigating: Boolean) {
        phoneCameraController.setNavigating(navigating)
        carCameraController.setNavigating(navigating)
    }

    private fun updateCameraSurfaceSize(widthPx: Int, heightPx: Int) {
        phoneCameraController.updateSurfaceSize(widthPx, heightPx)
        carCameraController.updateSurfaceSize(widthPx, heightPx)
    }

    private fun updateCameraVisibleArea(rect: Rect?) {
        phoneCameraController.updateVisibleArea(rect)
        carCameraController.updateVisibleArea(rect)
    }

    private fun onCameraUserGesture() {
        phoneCameraController.onUserGesture()
        carCameraController.onUserGesture()
    }

    private fun onCameraRoutePreviewRequested() {
        phoneCameraController.onRoutePreviewRequested()
        carCameraController.onRoutePreviewRequested()
    }

    private fun resumeCameraFollowing() {
        phoneCameraController.resumeFollowing()
        carCameraController.resumeFollowing()
    }

    private fun computeCameraTargets(
        speedMps: Float,
        distanceToNextManeuverMeters: Double?,
        isNavigating: Boolean
    ): Pair<Double, Double> {
        val latitude = renderedLatLng.latitude
        val maneuver = when {
            currentManeuverApproach?.isTurn == true -> DrivingManeuverType.TURN
            else -> DrivingManeuverType.STRAIGHT
        }
        return if (phoneThemeEnabled) {
            phoneCameraController.computeWazeTargets(
                speedMps = speedMps,
                distanceToNextManeuverMeters = distanceToNextManeuverMeters,
                isNavigating = isNavigating,
                junctionCloseUpState = junctionCloseUpState,
                latitude = latitude,
                maneuver = maneuver
            )
        } else {
            carCameraController.computeWazeTargets(
                speedMps = speedMps,
                distanceToNextManeuverMeters = distanceToNextManeuverMeters,
                isNavigating = isNavigating,
                junctionCloseUpState = junctionCloseUpState,
                latitude = latitude,
                maneuver = maneuver
            )
        }
    }

    private fun computeCameraPadding(): CameraPaddingInsets {
        if (phoneThemeEnabled) return phoneCameraController.computePadding()
        return carCameraController.computePadding()
    }

    private fun projectCameraSegment(
        pointLat: Double,
        pointLng: Double,
        originLat: Double,
        originLng: Double,
        start: GeoPoint,
        end: GeoPoint,
        metersPerDegLat: Double,
        metersPerDegLng: Double
    ): SegmentProjection =
        if (phoneThemeEnabled) {
            phoneCameraController.projectOntoSegment(
                pointLat, pointLng, originLat, originLng, start, end, metersPerDegLat, metersPerDegLng
            )
        } else {
            carCameraController.projectOntoSegment(
                pointLat, pointLng, originLat, originLng, start, end, metersPerDegLat, metersPerDegLng
            )
        }

    private fun clipCameraRouteBehindPuck(
        puckPos: LatLng,
        waypoints: List<GeoPoint>
    ): List<GeoPoint> =
        if (phoneThemeEnabled) phoneCameraController.clipRouteBehindPuck(puckPos, waypoints)
        else carCameraController.clipRouteBehindPuck(puckPos, waypoints)

    private fun buildCameraBounds(points: List<LatLng>): LatLngBounds? =
        if (phoneThemeEnabled) phoneCameraController.buildBounds(points)
        else carCameraController.buildBounds(points)

    private fun cameraAngleDelta(fromDeg: Double, toDeg: Double): Double =
        if (phoneThemeEnabled) phoneCameraController.shortestAngleDelta(fromDeg, toDeg)
        else carCameraController.shortestAngleDelta(fromDeg, toDeg)

    init {
        MapLibre.getInstance(context)
        setCameraDisplayDensity(context.resources.displayMetrics.density)
        setCamera3DEnabled(cameraViewMode == CameraViewMode.MODE_3D)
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
        routeMotionActive = false
        glideActive = false
        stopFrameLoop()
    }

    private fun hasCameraConverged(): Boolean {
        val zoomDiff = abs(desiredZoom - smoothedZoom)
        val tiltDiff = abs(desiredTilt - smoothedTilt)
        val brgDiff = abs(cameraAngleDelta(smoothedBearing, desiredBearing))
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
        var motionSpeedMps: Float? = null

        if (routeMotionActive) {
            val pose = routeGlide.poseAt(nowElapsedMs)
            if (pose != null) {
                renderedLatLng = LatLng(pose.latitude, pose.longitude)
                renderedBearing = trustedHeading.headingForSpeed(pose.speedMps, pose.bearingDeg)
                motionSpeedMps = pose.speedMps
                pushLocationToPuck(renderedLatLng, renderedBearing, pose.speedMps)
                syncCurrentStreetBannerOverlay()
                if (isNavigatingActive) {
                    updateRouteLineForPuck(renderedLatLng)
                }
            }
            if (pose == null || routeGlide.isSettled()) {
                routeMotionActive = false
            }
        } else if (glideActive) {
            val pose = navGlide.poseAt(nowElapsedMs)
            if (pose != null) {
                renderedLatLng = LatLng(pose.latitude, pose.longitude)
                renderedBearing = trustedHeading.headingForSpeed(pose.speedMps, pose.bearingDeg)
                motionSpeedMps = pose.speedMps
                pushLocationToPuck(renderedLatLng, renderedBearing, pose.speedMps)
                syncCurrentStreetBannerOverlay()
                if (isNavigatingActive) {
                    updateRouteLineForPuck(renderedLatLng)
                }
            }
            if (pose == null || navGlide.isSettled()) {
                glideActive = false
            }
        }

        val map = mapLibreMap
        val following = isCameraFollowing()
        if (map != null && following) {
            syncLocationCameraMode(map)
            val speedMps = motionSpeedMps ?: currentSpeedMps()
            val distManeuver = currentManeuverApproach?.distanceToNextManeuverMeters
            val navigating = isNavigatingActive

            val (computedZoom, computedTilt) = computeCameraTargets(
                speedMps = speedMps,
                distanceToNextManeuverMeters = distManeuver,
                isNavigating = navigating
            )
            desiredZoom = computedZoom
            desiredTilt = computedTilt
            desiredBearing = normalizeAngle360(renderedBearing)
            desiredTargetLatLng = renderedLatLng

            // Same easing shape as kite-maps NavGlide: zoom in takes 1 s, easing back out 2 s.
            val zoomTime = if (desiredZoom > smoothedZoom) {
                DrivingCameraConfig.ZOOM_IN_TIME_SECONDS
            } else {
                DrivingCameraConfig.ZOOM_OUT_TIME_SECONDS
            }
            val zoomAlpha = (1.0 - exp(-dtSec / zoomTime)).coerceIn(0.0, 1.0)
            val tiltAlpha = zoomAlpha
            val bearingAlpha = (1.0 - exp(-dtSec / DrivingCameraConfig.BEARING_TIME_SECONDS)).coerceIn(0.0, 1.0)
            val posAlpha = (1.0 - exp(-dtSec / DrivingCameraConfig.TARGET_TIME_SECONDS)).coerceIn(0.0, 1.0)

            smoothedZoom += (desiredZoom - smoothedZoom) * zoomAlpha
            smoothedTilt += (desiredTilt - smoothedTilt) * tiltAlpha
            val brgDelta = cameraAngleDelta(smoothedBearing, desiredBearing)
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

        if (phoneThemeEnabled) {
            postPhonePuckAnchor()
        }

        if (!routeMotionActive && !glideActive && (!following || hasCameraConverged())) {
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
        val resolvedMode = targetMode
        val nextUrl = styleUrlForMode(resolvedMode)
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

    fun updateSpeedCameras(cameras: List<SpeedCamera>) {
        mainHandler.post {
            speedCameraOverlay.updateCameras(cameras, activeStyle)
        }
    }

    fun clearTrafficAndHazardMarks() {
        mainHandler.post {
            trafficMapOverlay.clear(activeStyle)
        }
    }

    fun updateWazeAlerts(alerts: List<WazeLiveAlert>) {
        mainHandler.post {
            wazeAlertOverlay.updateAlerts(alerts, activeStyle)
        }
    }

    fun clearWazeAlerts() {
        mainHandler.post {
            wazeAlertOverlay.clear(activeStyle)
        }
    }

    fun updateWazeTraffic(jams: List<WazeTrafficJam>) {
        wazeJams = jams
        mainHandler.post {
            wazeTrafficOverlay.updateJams(jams, activeStyle)
            if (activeStyle != null && routeTrafficColorsEnabled && fullRouteWaypoints.size >= 2) {
                installOrUpdateRoute(activeStyle!!)
            }
        }
    }

    fun clearWazeTraffic() {
        wazeJams = emptyList()
        mainHandler.post {
            wazeTrafficOverlay.clear(activeStyle)
            if (activeStyle != null && routeTrafficColorsEnabled && fullRouteWaypoints.size >= 2) {
                installOrUpdateRoute(activeStyle!!)
            }
        }
    }

    override fun setRouteTrafficColorsEnabled(enabled: Boolean) {
        if (routeTrafficColorsEnabled == enabled) return
        routeTrafficColorsEnabled = enabled
        mainHandler.post {
            if (activeStyle != null && fullRouteWaypoints.size >= 2) {
                installOrUpdateRoute(activeStyle!!)
            }
        }
    }

    fun setOnMapViewportChangedListener(listener: ((GeoPoint?, WazeBounds?) -> Unit)?) {
        onMapViewportChanged = listener
        if (listener != null) {
            mainHandler.post { notifyMapViewportChanged() }
        }
    }

    fun currentMapCenter(): GeoPoint? {
        val map = mapLibreMap ?: return null
        return try {
            val target = map.cameraPosition.target ?: return null
            GeoPoint(target.latitude, target.longitude)
        } catch (_: Exception) {
            null
        }
    }

    fun currentVisibleMapBounds(): WazeBounds? {
        val map = mapLibreMap ?: return null
        return try {
            val bounds = map.projection.visibleRegion.latLngBounds
            WazeBounds(
                top = bounds.latitudeNorth,
                bottom = bounds.latitudeSouth,
                left = bounds.longitudeWest,
                right = bounds.longitudeEast
            ).takeIf { it.isValid }
        } catch (_: Exception) {
            null
        }
    }

    private fun notifyMapViewportChanged() {
        onMapViewportChanged?.invoke(currentMapCenter(), currentVisibleMapBounds())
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

    fun updateJunctionCloseUpState(state: JunctionCloseUpState) {
        val changed = junctionCloseUpState != state
        junctionCloseUpState = state
        if (!changed) return
        mainHandler.post {
            if (isCameraFollowing()) {
                updateWazeCamera(
                    renderedLatLng = renderedLatLng,
                    rawBearing = renderedBearing,
                    speedMps = currentSpeedMps(),
                    distanceToManeuverMeters = currentManeuverApproach?.distanceToNextManeuverMeters,
                    isNavigating = isNavigatingActive,
                    force = true,
                    snapImmediate = false,
                    callerReason = "junctionCloseUp"
                )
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

    /**
     * Phone 2D/3D button. It tilts the map camera only: 2D is flat (0°) and
     * 3D uses the driving pitch from [DrivingCameraConfig] (about 50°). It does
     * not change the separate 3D buildings setting. The tilt animates even at
     * 0 MPH and even when the camera is not following the puck.
     */
    fun setCameraViewMode(mode: CameraViewMode) {
        if (cameraViewMode == mode) return
        cameraViewMode = mode
        setCamera3DEnabled(mode == CameraViewMode.MODE_3D)
        mainHandler.post {
            val (_, targetTilt) = computeCameraTargets(
                speedMps = currentSpeedMps(),
                distanceToNextManeuverMeters = currentManeuverApproach?.distanceToNextManeuverMeters,
                isNavigating = isNavigatingActive
            )
            desiredTilt = targetTilt
            val map = mapLibreMap
            if (isCameraFollowing() && map != null) {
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
            } else if (map != null) {
                smoothedTilt = targetTilt
                try {
                    val current = map.cameraPosition
                    val animated = CameraPosition.Builder(current)
                        .tilt(targetTilt)
                        .build()
                    map.animateCamera(
                        CameraUpdateFactory.newCameraPosition(animated),
                        320
                    )
                } catch (_: Exception) {
                }
            }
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
            val proj = projectCameraSegment(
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
            val proj = projectCameraSegment(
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
            val turnAngle = abs(cameraAngleDelta(incoming, outgoing))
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

        if (!forceRouteHeading) {
            val gpsValid = gpsBearing != null && !gpsBearing.isNaN() && gpsBearing >= 0f
            if (speedMps < TrustedHeadingTracker.MIN_TRUSTED_HEADING_SPEED_MPS) {
                return trustedHeading.resolveHeading(speedMps, gpsBearing, fallbackBearing)
            }
            if (gpsValid) {
                trustedHeading.resolveHeading(speedMps, gpsBearing, fallbackBearing)
            }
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
                val diff = cameraAngleDelta(gpsHeading, routeHeading)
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
        updateCameraSurfaceSize(surfaceWidthPx, surfaceHeightPx)
        updateCameraVisibleArea(lastVisibleArea)
        setCameraNavigating(isNavigatingActive)
        setCamera3DEnabled(cameraViewMode == CameraViewMode.MODE_3D)
    }

    @Suppress("DEPRECATION")
    private fun applyVisibleAreaCameraPadding() {
        val map = mapLibreMap ?: return
        syncCameraControllerState()
        val padding = computeCameraPadding()
        if (padding == cachedPadding) return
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
        intersectionSignLayerController.updateApproach(
            location = GeoPoint(renderedLatLng.latitude, renderedLatLng.longitude),
            headingDeg = normalizeAngle360(rawBearing),
            speedMps = speedMps,
            routeWaypoints = currentRouteWaypoints,
            isNavigating = isNavigating
        )
        if (!force && !isCameraFollowing()) return

        syncLocationCameraMode(map)
        syncCameraControllerState()

        val (targetZoom, targetTilt) = computeCameraTargets(
            speedMps = speedMps,
            distanceToNextManeuverMeters = distanceToManeuverMeters,
            isNavigating = isNavigating
        )
        val normalizedBearing = normalizeAngle360(rawBearing)

        desiredZoom = targetZoom
        desiredTilt = targetTilt
        desiredBearing = normalizedBearing
        desiredTargetLatLng = renderedLatLng
        applyVisibleAreaCameraPadding()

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
        } else if (isCameraFollowing()) {
            Log.d(
                "RazorNavCamera",
                "[CAMERA_TRANSITION] caller=$callerReason nav=$isNavigating zoom=$targetZoom tilt=$targetTilt brg=$normalizedBearing"
            )
            startFrameLoop()
        }
    }

    private fun formatWazeTurnHeadline(rawInstruction: String?): String? =
        StreetNameFormatter.formatManeuver(rawInstruction)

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
        secondaryText: String? = null,
        exitNumber: String? = null,
        roundaboutExitCount: Int = 0,
        lanes: List<LaneGuideline> = emptyList(),
        calloutLabel: String? = null,
        calloutLocation: GeoPoint? = null
    ) {
        val cleanInstruction = formatWazeTurnHeadline(instruction)
        val cleanSecondary = secondaryText?.trim()?.takeIf { it.isNotBlank() }
        turnBannerActive = active && (!cleanInstruction.isNullOrBlank() || !distanceText.isNullOrBlank())
        pendingTurnInstruction = cleanInstruction
        pendingTurnDistance = distanceText?.trim()
        pendingManeuverType = maneuverType
        pendingTurnSecondary = cleanSecondary
        pendingTurnExitNumber = exitNumber?.trim()?.takeIf { it.isNotBlank() }
        pendingTurnRoundaboutExitCount = roundaboutExitCount.coerceAtLeast(0)
        pendingTurnLanes = lanes
        val cleanCallout = calloutLabel?.trim()?.takeIf { it.isNotBlank() }
        pendingCalloutActive = active && cleanCallout != null && calloutLocation != null
        pendingCalloutLabel = cleanCallout
        pendingCalloutLocation = if (pendingCalloutActive) calloutLocation else null
        mainHandler.post {
            syncTurnBannerOverlay()
            syncStreetCallout()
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
            secondaryText = pendingTurnSecondary,
            exitNumber = pendingTurnExitNumber,
            roundaboutExitCount = pendingTurnRoundaboutExitCount,
            lanes = pendingTurnLanes
        )
    }

    override fun updateVisibleArea(visibleArea: Rect) {
        val previous = lastVisibleArea
        lastVisibleArea = Rect(visibleArea)
        updateCameraVisibleArea(visibleArea)
        val areaChanged = previous == null || previous != visibleArea
        mainHandler.post {
            syncTurnBannerOverlay()
            applySpeedClusterPlacement()
            syncTripBannerOverlay()
            if (areaChanged) {
                if (isCameraFollowing()) {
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
        if (phoneThemeEnabled) {
            onPhoneStreetChanged?.invoke(currentStreetName ?: lastNonBlankStreetName)
        }
        syncStreetCallout()
        val overlay = currentStreetBannerOverlay ?: return
        val screenPt = mapLibreMap?.projection?.toScreenLocation(renderedLatLng)
        val fallbackX = surfaceWidthPx * 0.5f
        val fallbackY = surfaceHeightPx * 0.75f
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

    /**
     * Places the rounded street-name pill at the exact upcoming turn corner
     * along the route polyline. It is hidden in free drive and idle, because
     * the black current-road chip under the puck already names the active road.
     */
    private fun syncStreetCallout() {
        val navigatingTurn = pendingCalloutActive && isNavigatingActive &&
            !pendingCalloutLabel.isNullOrBlank() && pendingCalloutLocation != null
        if (!navigatingTurn) {
            if (lastCalloutLabel != null || lastCalloutGeo != null) {
                lastCalloutLabel = null
                lastCalloutGeo = null
                streetCalloutOverlay.update(null, null)
            }
            return
        }
        val label = pendingCalloutLabel!!
        val maneuver = pendingCalloutLocation!!
        val route = if (fullRouteWaypoints.size >= 2) fullRouteWaypoints else currentRouteWaypoints
        val cornerPoint = if (route.size >= 2) {
            StreetCalloutText.turnPointOnRoute(route, maneuver)
        } else {
            maneuver
        }
        // Shift the point forward along the approach road so the box floats
        // above the signal with zero icon/text offsets.
        val point = StreetCalloutText.offsetBeyondTurn(route, cornerPoint, 22.0)
        val previous = lastCalloutGeo
        if (label == lastCalloutLabel && previous != null &&
            distanceMetersBetween(previous, point) < CALLOUT_MOVE_MIN_METERS
        ) return
        lastCalloutLabel = label
        lastCalloutGeo = point
        streetCalloutOverlay.update(label, point)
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
        val circleDiameter = if (phoneThemeEnabled) dp(50) else dp(56)
        val pillBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor((if (phoneThemeEnabled) "#121212" else "#121417").toColorInt())
            setStroke(dp(2), (if (phoneThemeEnabled) "#3B82F6" else "#2E3440").toColorInt())
        }
        speedPillBackground = pillBg

        val speedNumber = TextView(displayContext).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (phoneThemeEnabled) 21f else 24f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
        }

        val mphLabel = TextView(displayContext).apply {
            text = displayContext.getString(R.string.hud_mph)
            setTextColor((if (phoneThemeEnabled) "#60A5FA" else "#B0B8C4").toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (phoneThemeEnabled) 9f else 9.5f)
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
            setColor(if (phoneThemeEnabled) "#121212".toColorInt() else Color.WHITE)
            setStroke(dp(2), (if (phoneThemeEnabled) "#3B82F6" else "#121417").toColorInt())
        }

        val signHeader = TextView(displayContext).apply {
            text = displayContext.getString(R.string.hud_speed_limit_label)
            setTextColor((if (phoneThemeEnabled) "#60A5FA" else "#121417").toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }

        val signLimitNumber = TextView(displayContext).apply {
            setTextColor(if (phoneThemeEnabled) Color.WHITE else "#121417".toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (phoneThemeEnabled) 18f else 20f)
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

        val normalFill = if (phoneThemeEnabled) "#121212" else "#121417"
        val normalStroke = if (phoneThemeEnabled) "#3B82F6" else "#2E3440"
        val limitMph = pendingSpeedLimitMph?.takeIf { it > 0.0 }?.roundToInt()
        renderedSpeedLimitMph = limitMph
        if (limitMph != null && limitMph > 0) {
            limitTextView.text = resContext.getString(R.string.hud_speed_limit_value, limitMph)
            limitSign.isVisible = true
            val speeding = speedAlertEnabled && speedMph != null &&
                speedMph > (limitMph + speedAlertThresholdMph.toDouble())
            if (speeding) {
                pillBg?.setColor("#7F1D1D".toColorInt())
                pillBg?.setStroke(dp(2), "#EF4444".toColorInt())
                speedTextView.setTextColor("#FEF2F2".toColorInt())
            } else {
                pillBg?.setColor(normalFill.toColorInt())
                pillBg?.setStroke(dp(2), normalStroke.toColorInt())
                speedTextView.setTextColor(Color.WHITE)
            }
        } else {
            limitSign.isVisible = false
            pillBg?.setColor(normalFill.toColorInt())
            pillBg?.setStroke(dp(2), normalStroke.toColorInt())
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

    override fun setSpeedAlertEnabled(enabled: Boolean) {
        speedAlertEnabled = enabled
        mainHandler.post {
            applySpeedState()
        }
    }

    fun setMapTouchListener(listener: View.OnTouchListener?) {
        mapTouchListener = listener
        mainHandler.post {
            mapView?.setOnTouchListener(listener)
        }
    }

    /**
     * Phone side only. It turns on the blue phone theme for the map overlays
     * and phone-only markers. The map style itself follows the shared map
     * style settings, so Day, Dusk, Night and Automatic all work on the phone.
     * Android Auto leaves this off.
     */
    fun setPhoneThemeEnabled(enabled: Boolean) {
        phoneThemeEnabled = enabled
    }

    /**
     * Phone side only. The phone screen draws its own turn-by-turn HUD and
     * controls, so it hides the Android Auto map overlays. Android Auto leaves
     * this on.
     */
    fun setPhoneMapOverlaysVisible(visible: Boolean) {
        mapOverlaysVisible = visible
    }

    /** Phone side only. Supplies the 3D puck bitmap used on the phone map. */
    fun setPhonePuckBitmapProvider(provider: (() -> Bitmap)?) {
        phonePuckBitmapProvider = provider
        mainHandler.post {
            activeStyle?.let { style -> installOrUpdatePuck(style) }
        }
    }

    /** Phone side only. Supplies the big white route turn arrow bitmap. */
    fun setPhoneRouteArrowBitmapProvider(provider: (() -> Bitmap)?) {
        phoneRouteArrowBitmapProvider = provider
        mainHandler.post {
            activeStyle?.let { style -> installOrUpdateTurnArrows(style) }
        }
    }

    /** Phone side only. Sends the current street name to the phone banner. */
    fun setPhoneStreetListener(listener: ((String?) -> Unit)?) {
        onPhoneStreetChanged = listener
        if (phoneThemeEnabled) {
            listener?.invoke(currentStreetName ?: lastNonBlankStreetName)
        }
    }

    /** Phone side only. Sends the puck screen point so the banner sits below it. */
    fun setPhonePuckAnchorListener(listener: ((Float, Float) -> Unit)?) {
        onPhonePuckAnchorChanged = listener
        postPhonePuckAnchor()
    }

    /** Phone side only. It makes the driving camera closer while navigating. */
    fun setPhoneCloseUpEnabled(enabled: Boolean) {
        phoneCloseUpEnabled = enabled
        phoneCameraController.setPhoneCloseUpEnabled(enabled)
        mainHandler.post {
            updateWazeCamera(
                renderedLatLng = renderedLatLng,
                rawBearing = renderedBearing,
                speedMps = currentSpeedMps(),
                distanceToManeuverMeters = currentManeuverApproach?.distanceToNextManeuverMeters,
                isNavigating = isNavigatingActive,
                force = true,
                snapImmediate = false,
                callerReason = "phoneCloseUp"
            )
        }
    }

    /** Phone side only. Shows one dropped pin on top of the map style. */
    fun showPhoneDroppedPin(point: GeoPoint) {
        phoneDroppedPin = point
        mainHandler.post {
            activeStyle?.let { style -> installOrUpdatePhoneDroppedPin(style) }
        }
    }

    /** Phone side only. Centers the map on a tapped or selected place pin. */
    fun centerPhoneMapOn(point: GeoPoint, zoom: Double = 16.5) {
        onCameraRoutePreviewRequested()
        mainHandler.post {
            cancelMotionAnimation()
            val map = mapLibreMap ?: return@post
            syncLocationCameraMode(map)
            applyVisibleAreaCameraPadding()
            map.animateCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder()
                        .target(LatLng(point.latitude, point.longitude))
                        .zoom(zoom)
                        .tilt(0.0)
                        .bearing(0.0)
                        .build()
                ),
                350
            )
        }
    }

    /** Phone side only. Removes the dropped pin from the map style. */
    fun clearPhoneDroppedPin() {
        phoneDroppedPin = null
        mainHandler.post {
            activeStyle?.let { style -> installOrUpdatePhoneDroppedPin(style) }
        }
    }

    /**
     * Phone side only. Finds the best POI or symbol feature near a tapped
     * point. It converts the tap to screen pixels, queries the style's real
     * POI and label layers with a small touch rect, and returns the feature
     * name, category, address fields and tile metadata.
     */
    fun queryPhonePoi(tapPoint: GeoPoint, touchRadiusPx: Float): PhonePoiHit? {
        val map = mapLibreMap ?: return null
        val style = activeStyle ?: return null
        return try {
            val screen = map.projection.toScreenLocation(
                LatLng(tapPoint.latitude, tapPoint.longitude)
            )
            val radius = touchRadiusPx.coerceAtLeast(12f)
            val rect = RectF(
                screen.x - radius,
                screen.y - radius,
                screen.x + radius,
                screen.y + radius
            )
            val poiLayers = collectPhonePoiLayerIds(style, poiOnly = true)
            val symbolLayers = collectPhonePoiLayerIds(style, poiOnly = false)
            val features = LinkedHashSet<Feature>()
            if (poiLayers.isNotEmpty()) {
                features.addAll(map.queryRenderedFeatures(rect, *poiLayers.toTypedArray()))
            }
            if (features.isEmpty() && symbolLayers.isNotEmpty()) {
                features.addAll(map.queryRenderedFeatures(rect, *symbolLayers.toTypedArray()))
            }
            val hits = features.mapNotNull { feature -> parsePhonePoiHit(feature, tapPoint) }
            hits.maxByOrNull { hit ->
                (if (hit.name.isNotBlank() && hit.name != hit.category) 4 else 0) +
                        (if (hit.location != null) 2 else 0) +
                        (if (hit.subtitle.isNotBlank() && hit.subtitle != hit.category) 1 else 0) +
                        hit.details.size
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Phone side only. Draws a route preview line and destination on the map. */
    fun showPhoneRoutePreview(waypoints: List<GeoPoint>) {
        showPhoneRoutePreviewRoutes(listOf(waypoints), selectedIndex = 0, fitCamera = true)
    }

    /** Phone side only. Draws the selected route and muted alternate routes. */
    fun showPhoneRoutePreviewRoutes(
        routes: List<List<GeoPoint>>,
        selectedIndex: Int,
        fitCamera: Boolean = true,
        topInsetPx: Int = 0,
        bottomInsetPx: Int = 0
    ) {
        val safeIndex = if (routes.isEmpty()) 0 else selectedIndex.coerceIn(0, routes.lastIndex)
        val selectedWaypoints = routes.getOrNull(safeIndex).orEmpty()
        phonePreviewRoutes = routes
        phonePreviewSelectedIndex = safeIndex
        phonePreviewWaypoints = selectedWaypoints
        if (fitCamera) onCameraRoutePreviewRequested()
        mainHandler.post {
            if (fitCamera) cancelMotionAnimation()
            activeStyle?.let { style -> installOrUpdatePhonePreviewRoute(style) }
            if (!fitCamera || selectedWaypoints.size < 2) return@post
            val map = mapLibreMap ?: return@post
            syncLocationCameraMode(map)
            applyVisibleAreaCameraPadding()
            val bounds = buildCameraBounds(
                routes.flatMap { route ->
                    route.map { LatLng(it.latitude, it.longitude) }
                }
            ) ?: return@post
            val resContext = displayContextRef ?: context
            val density = resContext.resources.displayMetrics.density
            val width = mapView?.width ?: surfaceWidthPx
            val height = mapView?.height ?: surfaceHeightPx
            if (width <= 0 || height <= 0) return@post
            val sidePad = (36f * density).toInt()
            val gapPx = (12f * density).toInt()
            var safeTop = (topInsetPx + gapPx).coerceAtLeast(0)
            var safeBottom = (bottomInsetPx + gapPx).coerceAtLeast(0)
            val maxTotalPad = (height * 0.82f).toInt()
            if (safeTop + safeBottom > maxTotalPad && maxTotalPad > 0) {
                val scale = maxTotalPad.toFloat() / (safeTop + safeBottom).toFloat()
                safeTop = (safeTop * scale).toInt()
                safeBottom = (safeBottom * scale).toInt()
            }
            val safeSide = sidePad.coerceIn(0, (width * 0.15f).toInt())
            val preview = DrivingCameraConfig.previewCamera(
                south = bounds.latitudeSouth,
                west = bounds.longitudeWest,
                north = bounds.latitudeNorth,
                east = bounds.longitudeEast,
                viewportWidthPx = width,
                viewportHeightPx = height,
                leftPadPx = safeSide,
                topPadPx = safeTop,
                rightPadPx = safeSide,
                bottomPadPx = safeBottom
            ) ?: return@post
            map.animateCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder()
                        .target(LatLng(preview.latitude, preview.longitude))
                        .zoom(preview.zoom)
                        .tilt(0.0)
                        .bearing(0.0)
                        .build()
                ),
                600
            )
        }
    }

    /** Returns the route index of an unselected alternate line at the screen tap. */
    fun findPhonePreviewRouteIndexAt(x: Float, y: Float): Int? {
        val map = mapLibreMap ?: return null
        val style = activeStyle ?: return null
        if (style.getLayerAs<LineLayer>(PHONE_PREVIEW_ALT_LAYER_ID) == null) return null
        return try {
            val radius = dp(18).toFloat().coerceAtLeast(18f)
            val rect = RectF(x - radius, y - radius, x + radius, y + radius)
            val features = map.queryRenderedFeatures(rect, PHONE_PREVIEW_ALT_LAYER_ID)
            val property = features.firstOrNull()
                ?.properties()
                ?.get(PHONE_PREVIEW_ROUTE_INDEX_PROP)
                ?: return null
            if (!property.isJsonPrimitive) return null
            property.asInt
        } catch (_: Exception) {
            null
        }
    }

    /** Phone side only. Removes the route preview line and destination. */
    fun clearPhoneRoutePreview(resetCamera: Boolean = false) {
        phonePreviewWaypoints = emptyList()
        phonePreviewRoutes = emptyList()
        phonePreviewSelectedIndex = 0
        mainHandler.post {
            activeStyle?.let { style -> installOrUpdatePhonePreviewRoute(style) }
            if (resetCamera) recenter()
        }
    }

    /** Phone side helper: maps a screen touch point to a map location. */
    fun screenToGeoPoint(x: Float, y: Float): GeoPoint? {
        val map = mapLibreMap ?: return null
        return try {
            val latLng = map.projection.fromScreenLocation(PointF(x, y))
            GeoPoint(latLng.latitude, latLng.longitude)
        } catch (_: Exception) {
            null
        }
    }

    /** Phone side helper: shows a north-up 2D overview until recenter runs. */
    fun snapNorthUp() {
        onCameraUserGesture()
        mainHandler.post {
            cancelMotionAnimation()
            val map = mapLibreMap ?: return@post
            syncLocationCameraMode(map)
            val pos = map.cameraPosition
            map.animateCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder()
                        .target(pos.target)
                        .zoom(pos.zoom)
                        .tilt(0.0)
                        .bearing(0.0)
                        .build()
                ),
                350
            )
        }
    }

    override fun attachMapView(
        container: FrameLayout,
        displayContext: Context,
        width: Int,
        height: Int
    ) {
        if (width <= 0 || height <= 0) return

        mainHandler.post {
            detachMapViewInternal()
            displayContextRef = displayContext
            surfaceWidthPx = width
            surfaceHeightPx = height
            setCameraDisplayDensity(displayContext.resources.displayMetrics.density)
            syncCameraControllerState()

            if (autoMapStyleEnabled) {
                lastAutoStyleCheckMs = SystemClock.elapsedRealtime()
                val resolvedAuto = resolveAutoStyleMode()
                currentStyleUrl = styleUrlForMode(resolvedAuto)
                isDarkMode = isDarkOrDuskStyleUrl(currentStyleUrl)
                trafficMapOverlay.setDarkMode(isDarkMode)
            }

            val (initZoom, initTilt) = computeCameraTargets(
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
            mapTouchListener?.let { mv.setOnTouchListener(it) }

            val weatherView = WeatherEffectView(displayContext).also {
                it.setDarkMode(isDarkMode)
                it.setCondition(pendingWeatherCondition)
                weatherEffectView = it
            }

            container.removeAllViews()
            container.clipChildren = false
            container.clipToPadding = false
            mapContainer = container
            container.addView(
                mv,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )

            var speedCluster: LinearLayout? = null
            if (mapOverlaysVisible) {
                val overlay = TurnBannerOverlay(displayContext, phoneThemeEnabled).also { turnBannerOverlay = it }
                val turnBanner = overlay.createView()
                speedCluster = buildSpeedCluster(displayContext)
                val tripOverlay = TripBannerOverlay(displayContext, phoneThemeEnabled).also {
                    it.setOnCancelListener(onCancelRouteClick)
                    it.setOnSecondaryActionListener(onSecondaryTripActionClick)
                    tripBannerOverlay = it
                }
                val tripBanner = tripOverlay.createView()
                val streetOverlay = CurrentStreetBannerOverlay(displayContext, phoneThemeEnabled).also {
                    currentStreetBannerOverlay = it
                }
                val streetBanner = streetOverlay.createView()

                container.addView(
                    turnBanner,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.START
                    )
                )
                container.addView(
                    tripBanner,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.START
                    )
                )
                container.addView(
                    streetBanner,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.START
                    )
                )
            }
            container.addView(
                weatherView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            speedCluster?.let { cluster ->
                container.addView(
                    cluster,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.START
                    )
                )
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
                map.addOnCameraIdleListener {
                    postPhonePuckAnchor()
                    notifyMapViewportChanged()
                }
                applyVisibleAreaCameraPadding()
                loadStyle(map, currentStyleUrl)
            }
        }
    }

    override fun panBy(dx: Float, dy: Float) {
        onCameraUserGesture()
        mainHandler.post {
            cancelMotionAnimation()
            val map = mapLibreMap ?: return@post
            syncLocationCameraMode(map)
            map.scrollBy(dx, dy)
        }
    }

    override fun zoomBy(zoomDelta: Double) {
        onCameraUserGesture()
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
                layerId == IntersectionSignLayerController.LAYER_ID ||
                layerId == SpeedCameraOverlay.LAYER_ID ||
                layerId == WazeAlertOverlay.LAYER_ID ||
                layerId == ParkedCarPinRenderer.LAYER_ID ||
                layerId == SAVED_PLACES_LAYER_ID ||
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
            mapBrandingOverlay.installOrUpdate(style, isDarkOrDuskStyleUrl(currentStyleUrl))
            installOrUpdateRoute(style)
            wazeTrafficOverlay.installOrUpdate(style)
            installOrUpdateTurnArrows(style)
            intersectionSignLayerController.installOrUpdate(style)
            trafficMapOverlay.setDarkMode(isDarkMode)
            trafficMapOverlay.render(style)
            wazeAlertOverlay.installOrUpdate(style)
            speedCameraOverlay.installOrUpdate(style)
            installOrUpdateSavedMarkers(style)
            ParkedCarPinRenderer.installOrUpdate(style, parkedCarPin)
            if (phoneThemeEnabled) {
                installOrUpdatePhonePreviewRoute(style)
                installOrUpdatePhoneDroppedPin(style)
            }
            installOrUpdatePuck(style)
            // Signals sit above road casings, road names and the active route
            // line. The street callout is added last, above the signal icon.
            trafficSignalOverlay.installOrUpdate(style)
            if (style.getLayer(StreetNameCalloutOverlay.LAYER_ID) != null) {
                style.removeLayer(StreetNameCalloutOverlay.LAYER_ID)
            }
            streetCalloutOverlay.installOrUpdate(style)
            val calloutLabel = streetCalloutOverlay.currentLabel()
            val calloutLocation = streetCalloutOverlay.currentLocation()
            val calloutLayerPresent = style.layers.any {
                it.id == StreetNameCalloutOverlay.LAYER_ID
            }
            Log.d(
                "StreetCallout",
                "loadStyle label=${calloutLabel ?: "none"} " +
                    "lat=${calloutLocation?.latitude ?: 0.0} " +
                    "lon=${calloutLocation?.longitude ?: 0.0} " +
                    "layerPresent=$calloutLayerPresent"
            )
            applyVisibleAreaCameraPadding()
            if (isCameraFollowing()) {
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
            notifyMapViewportChanged()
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
        // 3D buildings follow their own setting, separate from the 2D/3D camera button.
        val opacity = if (buildings3DEnabled) {
            BUILDINGS_3D_OPACITY
        } else {
            0.0f
        }
        val jsonLayer = style.getLayerAs<FillExtrusionLayer>(JSON_3D_BUILDINGS_LAYER_ID)
        if (jsonLayer != null) {
            jsonLayer.setProperties(PropertyFactory.fillExtrusionOpacity(opacity))
            style.getLayer(BUILDINGS_3D_LAYER_ID)?.let { style.removeLayer(it) }
            return
        }
        val existing = style.getLayerAs<FillExtrusionLayer>(BUILDINGS_3D_LAYER_ID)
        if (existing != null) {
            existing.setProperties(PropertyFactory.fillExtrusionOpacity(opacity))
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
                PropertyFactory.fillExtrusionOpacity(opacity)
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

    private fun installOrUpdateTurnArrows(style: Style) {
        val arrowBitmap = if (phoneThemeEnabled) {
            phoneRouteArrowBitmapProvider?.invoke() ?: createTurnArrowMarkerBitmap()
        } else {
            createTurnArrowMarkerBitmap()
        }
        if (style.getImage(TURN_ARROW_ICON_ID) == null || phoneThemeEnabled) {
            style.removeImage(TURN_ARROW_ICON_ID)
            style.addImage(TURN_ARROW_ICON_ID, arrowBitmap)
        }

        val routeWaypoints = if (fullRouteWaypoints.size >= 2) fullRouteWaypoints else currentRouteWaypoints
        val clippedWaypoints = clipCameraRouteBehindPuck(
            puckPos = renderedLatLng,
            waypoints = routeWaypoints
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

        val arrowIconSize = if (phoneThemeEnabled) 1.95f else 1.15f
        val existingArrowLayer = style.getLayerAs<SymbolLayer>(TURN_ARROW_LAYER_ID)
        if (existingArrowLayer == null) {
            val layer = SymbolLayer(TURN_ARROW_LAYER_ID, TURN_ARROW_SOURCE_ID).withProperties(
                PropertyFactory.iconImage(TURN_ARROW_ICON_ID),
                PropertyFactory.iconRotate(Expression.get(ARROW_BEARING_PROP)),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconSize(arrowIconSize),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
            style.addLayer(layer)
        } else if (phoneThemeEnabled) {
            existingArrowLayer.setProperties(
                PropertyFactory.iconImage(TURN_ARROW_ICON_ID),
                PropertyFactory.iconSize(arrowIconSize)
            )
        }
    }

    override fun setTrafficSignals(signals: List<GeoPoint>) {
        mainHandler.post {
            trafficSignalOverlay.setSignals(signals)
        }
    }

    override fun setIntersectionControls(controls: List<RoadFeature>) {
        mainHandler.post {
            intersectionSignLayerController.setControls(controls)
        }
    }

    override fun setIntersectionIconsEnabled(enabled: Boolean) {
        mainHandler.post {
            intersectionSignLayerController.setEnabled(enabled)
        }
    }

    override fun setTrafficSignalsEnabled(enabled: Boolean) {
        mainHandler.post {
            trafficSignalOverlay.setEnabled(enabled)
        }
    }

    override fun setParkedCar(pin: ParkedCarPin?) {
        if (parkedCarPin == pin) return
        parkedCarPin = pin
        mainHandler.post {
            val style = activeStyle ?: return@post
            ParkedCarPinRenderer.installOrUpdate(style, parkedCarPin)
        }
    }

    private fun installOrUpdateRoute(style: Style) {
        val routeWaypoints = if (fullRouteWaypoints.size >= 2) fullRouteWaypoints else currentRouteWaypoints
        val visibleWaypoints = clipCameraRouteBehindPuck(
            puckPos = renderedLatLng,
            waypoints = routeWaypoints
        )
        val points: List<Point> = visibleWaypoints.map { Point.fromLngLat(it.longitude, it.latitude) }
        val lineFeature = if (points.size >= 2) {
            Feature.fromGeometry(LineString.fromLngLats(points))
        } else {
            Feature.fromGeometry(LineString.fromLngLats(emptyList<Point>()))
        }
        val segments = if (routeTrafficColorsEnabled && wazeJams.isNotEmpty()) {
            RouteTrafficColors.segmentRoute(visibleWaypoints, wazeJams)
        } else {
            emptyList()
        }
        val hasTrafficColors = segments.any { it.level > 0 }
        val routeCollection: FeatureCollection? = if (hasTrafficColors) {
            val features = segments.mapNotNull { segment ->
                if (segment.points.size < 2) return@mapNotNull null
                val segPoints = segment.points.map { Point.fromLngLat(it.longitude, it.latitude) }
                Feature.fromGeometry(LineString.fromLngLats(segPoints)).apply {
                    addNumberProperty(PROP_ROUTE_TRAFFIC_LEVEL, segment.level)
                }
            }
            FeatureCollection.fromFeatures(features)
        } else {
            null
        }

        val existingSource = style.getSourceAs<GeoJsonSource>(ROUTE_SOURCE_ID)
        if (existingSource != null) {
            if (routeCollection != null) {
                existingSource.setGeoJson(routeCollection)
            } else {
                existingSource.setGeoJson(lineFeature)
            }
        } else {
            if (routeCollection != null) {
                style.addSource(GeoJsonSource(ROUTE_SOURCE_ID, routeCollection))
            } else {
                style.addSource(GeoJsonSource(ROUTE_SOURCE_ID, lineFeature))
            }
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
        val casingWidth: Float
        val routeWidth: Float
        val finalRouteColor: Int
        val finalCasingColor: Int
        if (phoneThemeEnabled) {
            finalRouteColor = Color.argb(255, 34, 211, 238)
            finalCasingColor = Color.argb(255, 11, 74, 94)
            casingWidth = 26f
            routeWidth = 18f
        } else {
            finalRouteColor = routeColorInt
            finalCasingColor = casingColorInt
            casingWidth = if (isDarkOrDusk) 19f else 16f
            routeWidth = if (isDarkOrDusk) 13f else 11f
        }

        val existingCasing = style.getLayerAs<LineLayer>(ROUTE_CASING_LAYER_ID)
        if (existingCasing != null) {
            existingCasing.setProperties(
                PropertyFactory.lineColor(finalCasingColor),
                PropertyFactory.lineWidth(casingWidth),
                PropertyFactory.lineOpacity(1.0f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
        } else {
            val casingLayer = LineLayer(ROUTE_CASING_LAYER_ID, ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(finalCasingColor),
                PropertyFactory.lineWidth(casingWidth),
                PropertyFactory.lineOpacity(1.0f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
            addRouteLayerAtProperZOrder(style, casingLayer, aboveLayerId = null)
        }

        val routeColorExpression: Expression? = if (hasTrafficColors) {
            val amber = RouteTrafficColors.AMBER_HEX.toColorInt()
            val orange = RouteTrafficColors.ORANGE_HEX.toColorInt()
            val darkRed = RouteTrafficColors.RED_HEX.toColorInt()
            Expression.match(
                Expression.get(PROP_ROUTE_TRAFFIC_LEVEL),
                Expression.literal(finalRouteColor),
                Expression.stop(1, amber),
                Expression.stop(2, amber),
                Expression.stop(3, orange),
                Expression.stop(4, darkRed),
                Expression.stop(5, darkRed)
            )
        } else {
            null
        }
        val existingRoute = style.getLayerAs<LineLayer>(ROUTE_LAYER_ID)
        if (existingRoute != null) {
            existingRoute.setProperties(
                if (routeColorExpression != null) {
                    PropertyFactory.lineColor(routeColorExpression)
                } else {
                    PropertyFactory.lineColor(finalRouteColor)
                },
                PropertyFactory.lineWidth(routeWidth),
                PropertyFactory.lineOpacity(1.0f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
        } else {
            val layer = LineLayer(ROUTE_LAYER_ID, ROUTE_SOURCE_ID).withProperties(
                if (routeColorExpression != null) {
                    PropertyFactory.lineColor(routeColorExpression)
                } else {
                    PropertyFactory.lineColor(finalRouteColor)
                },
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

        // Road names stay above the active route line, so the cyan line never
        // covers the street names we just made bigger and bolder.
        if (style.getLayer(ROAD_LABEL_LAYER_ID) != null) {
            style.addLayerBelow(layer, ROAD_LABEL_LAYER_ID)
            return
        }

        val beforeLabel = findFirstLabelLayerId(style)
        if (beforeLabel != null) {
            style.addLayerBelow(layer, beforeLabel)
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
        } else {
            style.addLayer(layer)
        }
    }

    private fun updateRouteLineForPuck(pos: LatLng, force: Boolean = false) {
        val style = activeStyle ?: return
        val nowMs = SystemClock.elapsedRealtime()
        if (!force) {
            val previous = lastRouteRenderPuck
            if (previous != null) {
                val movedMeters = distanceMetersBetween(
                    GeoPoint(previous.latitude, previous.longitude),
                    GeoPoint(pos.latitude, pos.longitude)
                )
                if (movedMeters < ROUTE_LINE_UPDATE_MIN_METERS ||
                    nowMs - lastRouteRenderMs < ROUTE_LINE_UPDATE_MIN_MS
                ) return
            }
        }
        lastRouteRenderPuck = pos
        lastRouteRenderMs = nowMs
        installOrUpdateRoute(style)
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
        val puckBitmap = when {
            phoneThemeEnabled -> phonePuckBitmapProvider?.invoke()
                ?: WazePuckRenderer.createPuckBitmap()
            wazePuckOnCarEnabled -> WazePuckRenderer.createPuckBitmap()
            else -> createNavigationPuckBitmap()
        }
        style.addImage(PUCK_IMAGE_ID, puckBitmap)
        val maxIconScale = if (phoneThemeEnabled) PHONE_PUCK_MAX_SCALE else CAR_PUCK_MAX_SCALE
        val minIconScale = if (phoneThemeEnabled) PHONE_PUCK_MIN_SCALE else CAR_PUCK_MIN_SCALE

        val options = LocationComponentOptions.builder(resContext)
            .pulseEnabled(false)
            .accuracyAlpha(0.0f)
            .gpsName(PUCK_IMAGE_ID)
            .bearingName(PUCK_IMAGE_ID)
            .compassAnimationEnabled(false)
            .accuracyAnimationEnabled(false)
            .trackingAnimationDurationMultiplier(0.55f)
            .elevation(8f)
            .maxZoomIconScale(maxIconScale)
            .minZoomIconScale(minIconScale)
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

    private fun settleGlideAtStop(targetLatLng: LatLng, nowMs: Long) {
        if (fullRouteWaypoints.size >= 2) {
            glideActive = false
            val needsMotion = routeGlide.settleAt(
                targetLatLng.latitude,
                targetLatLng.longitude,
                nowMs
            )
            val pose = routeGlide.poseAt(nowMs)
            if (pose != null) {
                renderedLatLng = LatLng(pose.latitude, pose.longitude)
                renderedBearing = normalizeAngle360(pose.bearingDeg)
            }
            routeMotionActive = needsMotion
            if (needsMotion) {
                startFrameLoop()
            }
            return
        }
        routeMotionActive = false
        val movedMeters = distanceMetersBetween(
            GeoPoint(renderedLatLng.latitude, renderedLatLng.longitude),
            GeoPoint(targetLatLng.latitude, targetLatLng.longitude)
        )
        navGlide.reset(renderedBearing)
        if (movedMeters > STOP_SETTLE_MIN_METERS) {
            val delayMs = navGlide.delayMs()
            navGlide.addFix(
                renderedLatLng.latitude,
                renderedLatLng.longitude,
                nowMs - delayMs
            )
            navGlide.addFix(targetLatLng.latitude, targetLatLng.longitude, nowMs)
            glideActive = true
            startFrameLoop()
        } else {
            navGlide.addFix(targetLatLng.latitude, targetLatLng.longitude, nowMs)
            glideActive = false
            renderedLatLng = targetLatLng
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
        postPhonePuckAnchor()
    }

    private fun postPhonePuckAnchor() {
        if (!phoneThemeEnabled) return
        val listener = onPhonePuckAnchorChanged ?: return
        val map = mapLibreMap ?: return
        try {
            val point = map.projection.toScreenLocation(renderedLatLng)
            listener(point.x, point.y)
        } catch (_: Exception) {
        }
    }

    override fun setRoute(waypoints: List<GeoPoint>) {
        if (waypoints.size < 2) return
        resumeCameraFollowing()
        fullRouteWaypoints = waypoints
        currentRouteWaypoints = waypoints
        lastRouteTrimPos = null
        lastRouteTrimSegmentIdx = -1
        lastRouteRenderPuck = null
        lastRouteRenderMs = 0L
        setCameraNavigating(true)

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
        trustedHeading.seed(resolved)
        mainHandler.post {
            routeMotionActive = false
            glideActive = false
            navGlide.reset(resolved)
            routeGlide.setRoute(waypoints)
            routeGlide.seed(
                snappedStart.latitude,
                snappedStart.longitude,
                SystemClock.elapsedRealtime(),
                resolved
            )
            syncCurrentStreetBannerOverlay()
            trimPassedRoutePoints(snappedStart, force = true)
            applyPuckPose(snappedStart, resolved)
            activeStyle?.let { style ->
                installOrUpdateRoute(style)
                installOrUpdateTurnArrows(style)
                intersectionSignLayerController.installOrUpdate(style)
                trafficMapOverlay.render(style)
            }
            if (isCameraFollowing()) {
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
        lastRouteRenderPuck = null
        lastRouteRenderMs = 0L
        currentManeuverApproach = null
        junctionCloseUpState = JunctionCloseUpState()
        setCameraNavigating(false)
        resumeCameraFollowing()
        tripBannerActive = false
        pendingTripEta = null
        pendingTripSummary = null
        pendingTripDestination = null
        turnBannerActive = false
        pendingTurnInstruction = null
        pendingTurnDistance = null
        pendingTurnSecondary = null
        pendingTurnExitNumber = null
        pendingTurnRoundaboutExitCount = 0
        pendingTurnLanes = emptyList()
        pendingManeuverType = Maneuver.TYPE_STRAIGHT
        pendingCalloutActive = false
        pendingCalloutLabel = null
        pendingCalloutLocation = null
        lastCalloutLabel = null
        lastCalloutGeo = null
        mainHandler.post {
            routeMotionActive = false
            glideActive = false
            routeGlide.reset()
            trustedHeading.seed(renderedBearing)
            navGlide.reset(renderedBearing)
            navGlide.addFix(
                renderedLatLng.latitude,
                renderedLatLng.longitude,
                SystemClock.elapsedRealtime()
            )
            syncTripBannerOverlay()
            syncTurnBannerOverlay()
            syncCurrentStreetBannerOverlay()
            trafficMapOverlay.clear(activeStyle)
            intersectionSignLayerController.updateApproach(
                location = GeoPoint(renderedLatLng.latitude, renderedLatLng.longitude),
                headingDeg = renderedBearing,
                speedMps = currentSpeedMps(),
                routeWaypoints = emptyList(),
                isNavigating = false
            )
            activeStyle?.let { style ->
                installOrUpdateRoute(style)
                installOrUpdateTurnArrows(style)
            }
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
        onCameraRoutePreviewRequested()
        mainHandler.post {
            cancelMotionAnimation()
            val map = mapLibreMap ?: return@post
            syncLocationCameraMode(map)
            val bounds = buildCameraBounds(
                points.map { LatLng(it.latitude, it.longitude) }
            ) ?: return@post
            val padding = computeCameraPadding()
            cachedPadding = padding
            val extraPad = (60 * (displayContextRef ?: context).resources.displayMetrics.density).toInt()
            val preview = DrivingCameraConfig.previewCamera(
                south = bounds.latitudeSouth,
                west = bounds.longitudeWest,
                north = bounds.latitudeNorth,
                east = bounds.longitudeEast,
                viewportWidthPx = mapView?.width ?: surfaceWidthPx,
                viewportHeightPx = mapView?.height ?: surfaceHeightPx,
                leftPadPx = padding.left + extraPad,
                topPadPx = padding.top + extraPad,
                rightPadPx = padding.right + extraPad,
                bottomPadPx = padding.bottom + extraPad
            ) ?: return@post
            map.animateCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder()
                        .target(LatLng(preview.latitude, preview.longitude))
                        .zoom(preview.zoom)
                        .tilt(0.0)
                        .bearing(0.0)
                        .build()
                ),
                600
            )
        }
    }

    override fun detachMapView() {
        mainHandler.post {
            detachMapViewInternal()
        }
    }

    private fun detachMapViewInternal() {
        mainHandler.removeCallbacks(clearStreetRunnable)
        cancelMotionAnimation()
        styleGeneration++
        currentManeuverApproach = null
        junctionCloseUpState = JunctionCloseUpState()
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
        updateCameraSurfaceSize(0, 0)
        lastRouteTrimPos = null
        lastRouteTrimSegmentIdx = -1
        lastRouteRenderPuck = null
        lastRouteRenderMs = 0L
        routeMotionActive = false
        routeGlide.reset()
        navGlide.reset()
        trustedHeading.reset()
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
        mapContainer?.removeAllViews()
        mapContainer = null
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
                syncCameraControllerState()
                val (initZoom, initTilt) = computeCameraTargets(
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

                glideActive = false
                navGlide.reset(initialBearing)
                navGlide.addFix(initialLatLng.latitude, initialLatLng.longitude, nowMs)
                routeMotionActive = false
                if (fullRouteWaypoints.size >= 2) {
                    routeGlide.seed(
                        initialLatLng.latitude,
                        initialLatLng.longitude,
                        nowMs,
                        initialBearing
                    )
                } else {
                    routeGlide.reset()
                }

                currentLatLng = initialLatLng
                currentBearing = initialBearing
                if (isNavigatingActive) {
                    trustedHeading.seed(initialBearing)
                }
                renderedLatLng = initialLatLng
                renderedBearing = initialBearing

                trimPassedRoutePoints(initialLatLng, force = true)
                applyPuckPose(initialLatLng, initialBearing, speedMps)
                if (isCameraFollowing()) {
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
                settleGlideAtStop(rawLatLng, nowMs)
                pushLocationToPuck(renderedLatLng, renderedBearing, 0f)
                syncCurrentStreetBannerOverlay()
                if (isCameraFollowing()) {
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
                settleGlideAtStop(targetLatLng, nowMs)
                pushLocationToPuck(renderedLatLng, renderedBearing, 0f)
                syncCurrentStreetBannerOverlay()
                if (isNavigatingActive) {
                    updateRouteLineForPuck(renderedLatLng, force = true)
                }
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

            if (fullRouteWaypoints.size < 2) {
                routeMotionActive = false
                navGlide.addFix(targetLatLng.latitude, targetLatLng.longitude, nowMs)
                glideActive = true
                startFrameLoop()
                return@post
            }

            glideActive = false
            routeGlide.addFix(targetLatLng.latitude, targetLatLng.longitude, nowMs)
            routeMotionActive = true
            startFrameLoop()
        }
    }

    override fun zoomIn() {
        zoomBy(0.5)
    }

    override fun zoomOut() {
        zoomBy(-0.5)
    }

    override fun recenter() {
        resumeCameraFollowing()
        mainHandler.post {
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

    /** Turns 3D building extrusions on or off on the map. */
    override fun setBuildings3DEnabled(enabled: Boolean) {
        buildings3DEnabled = enabled
        mainHandler.post {
            val style = activeStyle ?: return@post
            installOrUpdate3dBuildings(style)
        }
    }

    /** Android Auto side. Switches the car puck to the teal Waze puck. */
    override fun setWazePuckOnCarEnabled(enabled: Boolean) {
        wazePuckOnCarEnabled = enabled
        mainHandler.post {
            if (phoneThemeEnabled) return@post
            val style = activeStyle ?: return@post
            installOrUpdatePuck(style)
        }
    }

    override fun destroy() {
        detachMapView()
    }

    private fun collectPhonePoiLayerIds(style: Style, poiOnly: Boolean): List<String> {
        val ids = mutableListOf<String>()
        for (layer in style.layers) {
            if (layer !is SymbolLayer) continue
            val id = layer.id ?: continue
            val idLower = id.lowercase(java.util.Locale.US)
            val srcLower = (layer.sourceLayer ?: "").lowercase(java.util.Locale.US)
            val isOverlay = idLower == SAVED_PLACES_LAYER_ID ||
                    idLower == TURN_ARROW_LAYER_ID ||
                    idLower == IntersectionSignLayerController.LAYER_ID ||
                    idLower == SpeedCameraOverlay.LAYER_ID ||
                    idLower == ParkedCarPinRenderer.LAYER_ID ||
                    MapBrandingOverlay.isOverlaySymbolLayer(id)
            if (isOverlay) continue
            val isPoi = idLower.contains("poi") || srcLower.contains("poi")
            val isLabel = idLower.contains("label") ||
                    idLower.contains("place") ||
                    srcLower == "place"
            if (isPoi || (!poiOnly && isLabel)) {
                ids.add(id)
            }
        }
        return ids.distinct()
    }

    private fun parsePhonePoiHit(feature: Feature, tapPoint: GeoPoint): PhonePoiHit? {
        val props = feature.properties() ?: return null
        fun propText(vararg keys: String): String {
            for (key in keys) {
                val element = props.get(key) ?: continue
                if (element.isJsonPrimitive) {
                    val value = element.asString.trim()
                    if (value.isNotEmpty() && !value.equals("null", ignoreCase = true)) {
                        return value
                    }
                }
            }
            return ""
        }

        val name = propText("name:en", "name", "name:latin", "brand", "operator", "ref")
        val rawClass = propText("class", "amenity", "tourism", "shop", "leisure", "office")
        val subclass = propText("subclass")
        val category = humanizePoiToken(rawClass).ifBlank { humanizePoiToken(subclass) }
        if (name.isBlank() && category.isBlank()) return null

        var location: GeoPoint? = null
        val geometry = feature.geometry()
        if (geometry is Point) {
            val lat = geometry.latitude()
            val lon = geometry.longitude()
            if (lat in -90.0..90.0 && lon in -180.0..180.0) {
                val candidate = GeoPoint(lat, lon)
                if (distanceMetersBetween(candidate, tapPoint) <= 1500.0) {
                    location = candidate
                }
            }
        }

        val street = propText("street")
        val houseNumber = propText("housenumber")
        val city = propText("city", "town", "village")
        val state = propText("state")
        val postcode = propText("postcode")
        val streetLine = listOf(houseNumber, street)
            .filter { it.isNotBlank() }
            .joinToString(" ")
        val subtitle = listOf(streetLine, city, state, postcode)
            .filter { it.isNotBlank() }
            .joinToString(", ")
            .ifBlank { category }

        val details = LinkedHashMap<String, String>()
        val fields = listOf(
            "brand" to "Brand",
            "operator" to "Operator",
            "street" to "Street",
            "housenumber" to "House number",
            "city" to "City",
            "state" to "State",
            "postcode" to "Postcode",
            "country" to "Country",
            "website" to "Website",
            "phone" to "Phone",
            "opening_hours" to "Open hours",
            "wikipedia" to "Wikipedia",
            "description" to "Description",
            "wheelchair" to "Wheelchair access",
            "level" to "Level",
            "ele" to "Elevation",
            "ref" to "Reference",
            "layer" to "Layer"
        )
        for ((key, label) in fields) {
            val value = propText(key)
            if (value.isNotBlank() && value != name) {
                details[label] = value
            }
        }
        if (subclass.isNotBlank() && !subclass.equals(rawClass, ignoreCase = true)) {
            val extraCategory = humanizePoiToken(subclass)
            if (extraCategory.isNotBlank() && extraCategory != category) {
                details["Subclass"] = extraCategory
            }
        }

        return PhonePoiHit(
            name = name.ifBlank { category.ifBlank { "Place" } },
            category = category,
            subtitle = subtitle,
            location = location,
            details = details,
            layerId = "poi"
        )
    }

    private fun humanizePoiToken(raw: String): String = raw
        .trim()
        .replace('_', ' ')
        .split(' ')
        .filter { it.isNotBlank() }
        .joinToString(" ") { word ->
            word.replaceFirstChar { ch ->
                if (ch.isLowerCase()) ch.titlecase(java.util.Locale.US) else ch.toString()
            }
        }

    private fun installOrUpdatePhoneDroppedPin(style: Style) {
        if (!phoneThemeEnabled) return
        if (style.getImage(PHONE_PIN_ICON_ID) == null) {
            style.addImage(PHONE_PIN_ICON_ID, createPhoneDroppedPinBitmap())
        }
        val pin = phoneDroppedPin
        val feature = if (pin != null) {
            Feature.fromGeometry(Point.fromLngLat(pin.longitude, pin.latitude))
        } else {
            null
        }
        val collection = FeatureCollection.fromFeatures(listOfNotNull(feature))
        val existingSource = style.getSourceAs<GeoJsonSource>(PHONE_PIN_SOURCE_ID)
        if (existingSource != null) {
            existingSource.setGeoJson(collection)
        } else {
            style.addSource(GeoJsonSource(PHONE_PIN_SOURCE_ID, collection))
        }
        if (style.getLayerAs<SymbolLayer>(PHONE_PIN_LAYER_ID) == null) {
            val layer = SymbolLayer(PHONE_PIN_LAYER_ID, PHONE_PIN_SOURCE_ID).withProperties(
                PropertyFactory.iconImage(PHONE_PIN_ICON_ID),
                PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
            style.addLayer(layer)
        }
    }

    private fun installOrUpdatePhonePreviewRoute(style: Style) {
        if (!phoneThemeEnabled) return
        val routes = phonePreviewRoutes
        val selectedIndex = if (routes.isEmpty()) 0 else phonePreviewSelectedIndex.coerceIn(0, routes.lastIndex)
        val waypoints = routes.getOrNull(selectedIndex) ?: phonePreviewWaypoints
        val points = waypoints.map { Point.fromLngLat(it.longitude, it.latitude) }
        val lineFeature = if (points.size >= 2) {
            Feature.fromGeometry(LineString.fromLngLats(points))
        } else {
            Feature.fromGeometry(LineString.fromLngLats(emptyList<Point>()))
        }
        val altFeatures = routes.mapIndexedNotNull { index, routeWaypoints ->
            if (index == selectedIndex || routeWaypoints.size < 2) return@mapIndexedNotNull null
            val routePoints = routeWaypoints.map { Point.fromLngLat(it.longitude, it.latitude) }
            Feature.fromGeometry(LineString.fromLngLats(routePoints)).apply {
                addNumberProperty(PHONE_PREVIEW_ROUTE_INDEX_PROP, index)
            }
        }
        val altSource = style.getSourceAs<GeoJsonSource>(PHONE_PREVIEW_ALT_SOURCE_ID)
        val altCollection = FeatureCollection.fromFeatures(altFeatures)
        if (altSource != null) {
            altSource.setGeoJson(altCollection)
        } else {
            style.addSource(GeoJsonSource(PHONE_PREVIEW_ALT_SOURCE_ID, altCollection))
        }
        val existingSource = style.getSourceAs<GeoJsonSource>(PHONE_PREVIEW_SOURCE_ID)
        if (existingSource != null) {
            existingSource.setGeoJson(lineFeature)
        } else {
            style.addSource(GeoJsonSource(PHONE_PREVIEW_SOURCE_ID, lineFeature))
        }

        if (style.getLayerAs<LineLayer>(PHONE_PREVIEW_ALT_LAYER_ID) == null) {
            val altLayer = LineLayer(PHONE_PREVIEW_ALT_LAYER_ID, PHONE_PREVIEW_ALT_SOURCE_ID).withProperties(
                PropertyFactory.lineColor("#64748B".toColorInt()),
                PropertyFactory.lineWidth(11f),
                PropertyFactory.lineOpacity(0.92f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
            if (style.getLayerAs<LineLayer>(PHONE_PREVIEW_CASING_LAYER_ID) != null) {
                style.addLayerBelow(altLayer, PHONE_PREVIEW_CASING_LAYER_ID)
            } else {
                style.addLayer(altLayer)
            }
        }
        if (style.getLayerAs<LineLayer>(PHONE_PREVIEW_CASING_LAYER_ID) == null) {
            val casing = LineLayer(PHONE_PREVIEW_CASING_LAYER_ID, PHONE_PREVIEW_SOURCE_ID).withProperties(
                PropertyFactory.lineColor("#0B4A5E".toColorInt()),
                PropertyFactory.lineWidth(22f),
                PropertyFactory.lineOpacity(0.95f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
            style.addLayer(casing)
        }
        if (style.getLayerAs<LineLayer>(PHONE_PREVIEW_LAYER_ID) == null) {
            val line = LineLayer(PHONE_PREVIEW_LAYER_ID, PHONE_PREVIEW_SOURCE_ID).withProperties(
                PropertyFactory.lineColor("#22D3EE".toColorInt()),
                PropertyFactory.lineWidth(14f),
                PropertyFactory.lineOpacity(1.0f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
            style.addLayer(line)
        }

        val destination = waypoints.lastOrNull()
        val destFeature = if (destination != null) {
            Feature.fromGeometry(Point.fromLngLat(destination.longitude, destination.latitude))
        } else {
            null
        }
        val destCollection = FeatureCollection.fromFeatures(listOfNotNull(destFeature))
        val existingDestSource = style.getSourceAs<GeoJsonSource>(PHONE_PREVIEW_DEST_SOURCE_ID)
        if (existingDestSource != null) {
            existingDestSource.setGeoJson(destCollection)
        } else {
            style.addSource(GeoJsonSource(PHONE_PREVIEW_DEST_SOURCE_ID, destCollection))
        }
        if (style.getLayerAs<CircleLayer>(PHONE_PREVIEW_DEST_LAYER_ID) == null) {
            val destLayer = CircleLayer(PHONE_PREVIEW_DEST_LAYER_ID, PHONE_PREVIEW_DEST_SOURCE_ID).withProperties(
                PropertyFactory.circleRadius(9f),
                PropertyFactory.circleColor("#2563EB".toColorInt()),
                PropertyFactory.circleStrokeColor(Color.WHITE),
                PropertyFactory.circleStrokeWidth(3.5f)
            )
            style.addLayer(destLayer)
        }
    }

    private fun createPhoneDroppedPinBitmap(): Bitmap {
        val width = 96
        val height = 128
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        val cx = width / 2f
        val cy = 42f
        val radius = 28f

        val tail = Path().apply {
            moveTo(cx - radius * 0.62f, cy + radius * 0.55f)
            lineTo(cx, height - 8f)
            lineTo(cx + radius * 0.62f, cy + radius * 0.55f)
            close()
        }
        val bluePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#2563EB".toColorInt()
            style = Paint.Style.FILL
        }
        val whiteStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 5f
        }
        canvas.drawPath(tail, bluePaint)
        canvas.drawPath(tail, whiteStroke)
        canvas.drawCircle(cx, cy, radius, bluePaint)
        canvas.drawCircle(cx, cy, radius, whiteStroke)
        val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, radius * 0.38f, innerPaint)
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
        private const val ROUTE_LINE_UPDATE_MIN_METERS = 1.5
        private const val ROUTE_LINE_UPDATE_MIN_MS = 70L
        private const val STATIONARY_ENTER_SPEED_MPS = 0.7f
        private const val STATIONARY_EXIT_SPEED_MPS = 1.2f
        private const val STOP_SETTLE_MIN_METERS = 0.6

        private const val PUCK_IMAGE_ID = "razornav-puck"
        private const val PHONE_PUCK_MAX_SCALE = 1.18f
        private const val PHONE_PUCK_MIN_SCALE = 0.98f
        private const val CAR_PUCK_MAX_SCALE = 0.76f
        private const val CAR_PUCK_MIN_SCALE = 0.62f
        private const val BUILDINGS_3D_OPACITY = 0.92f
        private const val ROUTE_SOURCE_ID = "razornav-route-source"
    private const val PROP_ROUTE_TRAFFIC_LEVEL = "trafficLevel"
        private const val ROAD_LABEL_LAYER_ID = "road_label"
        private const val CALLOUT_MOVE_MIN_METERS = 2.0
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
        private const val PHONE_PIN_ICON_ID = "razornav-phone-pin-icon"
        private const val PHONE_PIN_SOURCE_ID = "razornav-phone-pin-source"
        private const val PHONE_PIN_LAYER_ID = "razornav-phone-pin-layer"
        private const val PHONE_PREVIEW_SOURCE_ID = "razornav-phone-preview-source"
        private const val PHONE_PREVIEW_ALT_SOURCE_ID = "razornav-phone-preview-alt-source"
        private const val PHONE_PREVIEW_ALT_LAYER_ID = "razornav-phone-preview-alt-layer"
        private const val PHONE_PREVIEW_ROUTE_INDEX_PROP = "route_index"
        private const val PHONE_PREVIEW_CASING_LAYER_ID = "razornav-phone-preview-casing-layer"
        private const val PHONE_PREVIEW_LAYER_ID = "razornav-phone-preview-layer"
        private const val PHONE_PREVIEW_DEST_SOURCE_ID = "razornav-phone-preview-dest-source"
        private const val PHONE_PREVIEW_DEST_LAYER_ID = "razornav-phone-preview-dest-layer"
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