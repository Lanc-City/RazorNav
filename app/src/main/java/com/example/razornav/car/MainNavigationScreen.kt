@file:Suppress("SpellCheckingInspection")

package com.example.razornav.car

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.location.Location
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.annotations.RequiresCarApi
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Distance
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.Lane
import androidx.car.app.navigation.model.LaneDirection
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.razornav.TurnNotificationController
import com.example.razornav.alerts.AlertEngine
import com.example.razornav.alerts.AlertType
import com.example.razornav.alerts.SpeedAlertEngine
import com.example.razornav.data.SettingsManager
import com.example.razornav.map.CarMapEngine
import com.example.razornav.map.LaneArrowRenderer
import com.example.razornav.map.MapLibreCarMapEngine
import com.example.razornav.map.ParkedCarPin
import com.example.razornav.map.ParkedCarTracker
import com.example.razornav.map.StreetCalloutText
import com.example.razornav.map.StreetNameFormatter
import com.example.razornav.map.TrafficSeverity
import com.example.razornav.map.TrafficSlowdownMark
import com.example.razornav.map.TurnBannerStepSelector
import com.example.razornav.map.TurnCallout
import com.example.razornav.map.WeatherEffectView
import com.example.razornav.routing.CameraDiskCache
import com.example.razornav.routing.CameraKind
import com.example.razornav.routing.DeFlockCameras
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.HazardKind
import com.example.razornav.routing.JunctionCloseUpState
import com.example.razornav.routing.JunctionCloseUpTrigger
import com.example.razornav.routing.JunctionManeuverInfo
import com.example.razornav.routing.LaneArrow
import com.example.razornav.routing.LaneGuidanceEvaluator
import com.example.razornav.routing.LaneGuidanceState
import com.example.razornav.routing.LaneGuideline
import com.example.razornav.routing.LaneUse
import com.example.razornav.routing.NearbyHazard
import com.example.razornav.routing.ValhallaRouteProvider
import com.example.razornav.routing.PhotonPlaceSearchProvider
import com.example.razornav.routing.PlaceCandidate
import com.example.razornav.routing.PlaceSearchProvider
import com.example.razornav.routing.RoadEnvironmentProvider
import com.example.razornav.routing.RoadFeature
import com.example.razornav.routing.RoadFeatureKind
import com.example.razornav.routing.RoadFeatureSnapshot
import com.example.razornav.routing.RouteLane
import com.example.razornav.routing.RoutePlan
import com.example.razornav.routing.RouteProvider
import com.example.razornav.routing.RouteStep
import com.example.razornav.routing.RoundaboutExitHelper
import com.example.razornav.routing.SpeedLimitEdge
import com.example.razornav.routing.SpeedLimitResolver
import com.example.razornav.routing.SchoolZoneRailEvaluator
import com.example.razornav.routing.SpeedCamera
import com.example.razornav.routing.SpeedCameraAlertHistoryEntry
import com.example.razornav.routing.CameraAlertEvaluator
import com.example.razornav.routing.SpeedCameraDedup
import com.example.razornav.routing.SpeedCameraGeo
import com.example.razornav.routing.TrafficSignal
import com.example.razornav.routing.TrafficSignalRepository
import com.example.razornav.routing.OverpassCameraRepository
import com.example.razornav.routing.WazeAlertCategory
import com.example.razornav.routing.WazeAlertFilter
import com.example.razornav.routing.WazeAlertParser
import com.example.razornav.routing.WazeCameraDeduplicator
import com.example.razornav.routing.WazeLiveAlert
import com.example.razornav.routing.WazeLiveAlertPoller
import com.example.razornav.routing.WazeTrafficJam
import com.example.razornav.routing.WeatherProvider
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@RequiresCarApi(7)
class MainNavigationScreen(carContext: CarContext) : Screen(carContext) {

    private val settingsManager = SettingsManager(carContext)
    private val mapEngine: CarMapEngine = MapLibreCarMapEngine(
        context = carContext.applicationContext,
        styleUrl = resolveStyleUrl(settingsManager.resolveEffectiveMapStyleMode())
    )
    private val mapSurfaceHost = CarSurfaceMapHost(
        context = carContext.applicationContext,
        mapEngine = mapEngine
    )
    private val fusedLocationClient = LocationServices.getFusedLocationProviderClient(carContext)
    private val placeSearchProvider: PlaceSearchProvider = PhotonPlaceSearchProvider()
    private val routeProvider: RouteProvider = ValhallaRouteProvider()
    private val roadEnvironmentProvider = RoadEnvironmentProvider()
    private val speedCameraProvider = OverpassCameraRepository(carContext)
    private val weatherProvider = WeatherProvider()
    private val alertEngine: AlertEngine = SpeedAlertEngine(carContext, settingsManager)
    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val audioManager = carContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private var tts: TextToSpeech? = null
    private var ttsReady: Boolean = false

    private var lastLocation: Location? = null
    private var currentSpeedLimitMph: Double? = null
    private var roadEnvironmentSpeedLimitMph: Double? = null
    private val speedLimitResolver = SpeedLimitResolver()
    private var latestSpeedEdges: List<SpeedLimitEdge> = emptyList()
    private var nearbyHazards: List<NearbyHazard> = emptyList()
    private var nearbyRoadFeatures: RoadFeatureSnapshot = RoadFeatureSnapshot()
    private var schoolRailAlertHistory: Map<String, Long> = emptyMap()
    private var lastParkedPin: ParkedCarPin? = null
    private val parkedCarTracker = ParkedCarTracker(carContext, settingsManager)
    private val roadCameraDiskCache = CameraDiskCache(carContext.applicationContext)
    private val trafficSignalRepository = TrafficSignalRepository(carContext.applicationContext)
    private var nearbyTrafficSignals: List<TrafficSignal> = emptyList()
    private var trafficSignalFetchJob: Job? = null
    private var lastTrafficSignalLookupPoint: GeoPoint? = null
    private var lastTrafficSignalLookupTimeMs: Long = 0L
    private var nearbySpeedCameras: List<SpeedCamera> = SpeedCameraDedup.dedupe(roadCameraDiskCache.load())
    private var speedCameraAlertHistory: Map<String, SpeedCameraAlertHistoryEntry> = emptyMap()
    private var speedCameraFetchJob: Job? = null
    private var camerasActive: Boolean =
        settingsManager.speedCamerasEnabled ||
            settingsManager.redLightCamerasEnabled ||
            settingsManager.alprCamerasEnabled
    private var lastSpeedCameraLookupPoint: GeoPoint? = null
    private var lastSpeedCameraLookupTimeMs: Long = 0L
    private var activeRouteSignals: List<GeoPoint> = emptyList()
    private var activeSlowdownMark: TrafficSlowdownMark? = null
    private var wazeAlerts: List<WazeLiveAlert> = emptyList()
    private var wazeJams: List<WazeTrafficJam> = emptyList()
    private var wazeSpeedCameras: List<SpeedCamera> = emptyList()
    private var wazeAlertHistory: Map<String, Long> = emptyMap()
    private val wazeAlertPoller = WazeLiveAlertPoller(
        context = carContext.applicationContext,
        settingsManager = settingsManager,
        onDataUpdated = { alerts, jams -> onWazeDataUpdated(alerts, jams) }
    )
    private val alertedHazardTimestamps = mutableMapOf<String, Long>()
    private var lastTrafficFlowAlertTimeMs: Long = 0L
    private var lastLightTrafficAlertTimeMs: Long = 0L
    private var consecutiveSlowFixes: Int = 0
    private var currentWeatherCondition: WeatherEffectView.Condition = WeatherEffectView.Condition.CLEAR

    private var lastEnvironmentLookupPoint: GeoPoint? = null
    private var lastEnvironmentLookupTimeMs: Long = 0L

    private val settingsChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        syncMapStyleSettings()
        mapEngine.setIntersectionIconsEnabled(settingsManager.intersectionIconsEnabled)
        mapEngine.setTrafficSignalsEnabled(settingsManager.isTrafficSignalsEnabled)
        mapEngine.setIntersectionControls(nearbyRoadFeatures.intersectionControls())
        mapEngine.setSpeedAlertThresholdMph(settingsManager.speedAlertThresholdMph)
        alertEngine.resetCooldowns()
        syncMapHazards()
        onSpeedCameraSettingsChanged()
        onWazeAlertSettingsChanged()
        syncSavedMarkers()
        syncParkedCarPin()
        updateJunctionCloseUpState(lastLocation)
        maybeRerouteForRoutingPrefsChange()
        updateTurnNotification()
        laneGuidanceState = LaneGuidanceState()
        invalidate()
    }

    private var activeDestination: PlaceCandidate? = null
    private var activeRouteWaypoints: List<GeoPoint> = emptyList()
    private var calloutTurns: List<TurnCallout> = emptyList()
    private var activeRoutePlan: RoutePlan? = null
    private var activeDestinationTitle: String? = null
    private var currentStepIndex: Int = 0
    private var laneGuidanceState: LaneGuidanceState = LaneGuidanceState()
    private var junctionCloseUpState: JunctionCloseUpState = JunctionCloseUpState()
    private val spokenStepIndices = mutableSetOf<Int>()
    private var lastRerouteTimeMs: Long = 0L
    private var offRouteStreak: Int = 0
    private var activeRouteJob: Job? = null
    private var previewBuildJob: Job? = null
    private var isRerouting: Boolean = false
    private var routeRequestGeneration: Long = 0L
    private var lastRouteAvoidTolls: Boolean = settingsManager.avoidTollsEnabled
    private var lastRouteAvoidHighways: Boolean = settingsManager.avoidHighwaysEnabled

    private fun resolveStyleUrl(mode: SettingsManager.MapStyleMode): String = when (mode) {
        SettingsManager.MapStyleMode.DAY -> MapLibreCarMapEngine.DEFAULT_OSM_STYLE_URL
        SettingsManager.MapStyleMode.DUSK -> MapLibreCarMapEngine.DUSK_OSM_STYLE_URL
        SettingsManager.MapStyleMode.NIGHT -> MapLibreCarMapEngine.DARK_OSM_STYLE_URL
    }

    private fun syncMapStyleSettings() {
        mapEngine.setMapStyleMode(settingsManager.mapStyleMode)
        mapEngine.setAutoMapStyleEnabled(settingsManager.isAutoMapStyleEnabled)
        mapEngine.setDarkModeLightsEnabled(settingsManager.isDarkModeLightsEnabled)
        mapEngine.setBuildings3DEnabled(settingsManager.isBuildings3DEnabled)
        mapEngine.setWazePuckOnCarEnabled(settingsManager.isWazePuckOnAndroidAutoEnabled)
        mapEngine.setRouteTrafficColorsEnabled(settingsManager.isRouteTrafficColorsEnabled)
        mapEngine.setSpeedAlertEnabled(settingsManager.isSpeedAlertEnabled)
    }

    private fun bindSurfaceOverlayCallbacks() {
        (mapEngine as? MapLibreCarMapEngine)?.setOnCancelRouteListener {
            clearActiveRoute()
        }
        (mapEngine as? MapLibreCarMapEngine)?.setOnSecondaryTripActionListener {
            mapEngine.recenter()
            invalidate()
        }
        (mapEngine as? MapLibreCarMapEngine)?.setOnMapViewportChangedListener { center, bounds ->
            wazeAlertPoller.updateViewport(center, bounds)
        }
    }

    private fun resolveEffectiveSpeedLimitMph(): Double? {
        val direct = currentSpeedLimitMph
        if (direct != null && direct > 0.0) return direct
        val fallback = roadEnvironmentSpeedLimitMph
        return if (fallback != null && fallback > 0.0) fallback else null
    }

    private fun updateSpeedLimitForLocation(loc: Location, point: GeoPoint) {
        val headingDeg = if (loc.hasBearing()) loc.bearing.toDouble() else null
        val resolution = speedLimitResolver.update(
            point = point,
            headingDeg = headingDeg,
            edges = latestSpeedEdges,
            routeWaypoints = if (activeRoutePlan != null) activeRouteWaypoints else emptyList(),
            isNavigating = activeRoutePlan != null,
            nowMs = System.currentTimeMillis()
        )
        currentSpeedLimitMph = resolution.speedLimitMph?.toDouble()
    }

    private suspend fun buildPreviewOptionsFor(
        origin: GeoPoint,
        destination: PlaceCandidate
    ): List<PreviewRouteOption> {
        val bearingDeg = lastLocation?.takeIf { it.hasBearing() }?.bearing
        val planResult = routeProvider.calculateRoute(
            origin = origin,
            destination = destination.location,
            bearingDegrees = bearingDeg,
            isReroute = false,
            avoidTolls = settingsManager.avoidTollsEnabled,
            avoidHighways = settingsManager.avoidHighwaysEnabled
        )
        return planResult.fold(
            onSuccess = { plan ->
                val minutes = max(1, (plan.durationSeconds / 60.0).roundToInt())
                val miles = plan.distanceMeters / 1609.344
                val distText = if (miles < 0.2) {
                    "${max(50, plan.distanceMeters.roundToInt())} m"
                } else {
                    String.format(Locale.US, "%.1f mi", miles)
                }
                val title = destination.subtitle.ifBlank { "Fastest route" }
                listOf(
                    PreviewRouteOption(
                        title = title,
                        etaText = "$minutes min",
                        distanceText = distText,
                        waypoints = if (plan.waypoints.size >= 2) {
                            plan.waypoints
                        } else {
                            listOf(origin, destination.location)
                        }
                    )
                )
            },
            onFailure = {
                val distMeters = FloatArray(1)
                Location.distanceBetween(
                    origin.latitude,
                    origin.longitude,
                    destination.location.latitude,
                    destination.location.longitude,
                    distMeters
                )
                val meters = max(50.0, distMeters[0].toDouble())
                val miles = meters / 1609.344
                val etaMinutes = max(1, ((meters / 1000.0) / 45.0 * 60.0).roundToInt())
                val distText = if (miles < 0.2) {
                    "${meters.roundToInt()} m"
                } else {
                    String.format(Locale.US, "%.1f mi", miles)
                }
                listOf(
                    PreviewRouteOption(
                        title = destination.subtitle.ifBlank { "Direct route" },
                        etaText = "$etaMinutes min",
                        distanceText = distText,
                        waypoints = listOf(origin, destination.location)
                    )
                )
            }
        )
    }

    private fun openRoutePreviewForPlace(candidate: PlaceCandidate) {
        previewBuildJob?.cancel()
        previewBuildJob = screenScope.launch {
            val origin = currentGeoPoint()
            val routes = withContext(Dispatchers.IO) {
                buildPreviewOptionsFor(origin, candidate)
            }
            screenManager.push(
                RoutePreviewCarScreen(
                    carContext = carContext,
                    destinationTitle = candidate.title.ifBlank { "Destination" },
                    routes = routes,
                    mapEngine = mapEngine,
                    onStartNavigation = { selectedRoute ->
                        val updatedDestination = if (selectedRoute.waypoints.size >= 2) {
                            candidate.copy(location = selectedRoute.waypoints.last())
                        } else {
                            candidate
                        }
                        routeToPlace(updatedDestination, precomputedWaypoints = selectedRoute.waypoints)
                        screenManager.popToRoot()
                    }
                )
            )
        }
    }

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            lastLocation = loc

            val speedMph: Double? = if (loc.hasSpeed()) {
                (loc.speed * 2.236936).coerceAtLeast(0.0)
            } else {
                null
            }
            val bearing = if (loc.hasBearing()) loc.bearing else null
            mapEngine.updateLocation(loc.latitude, loc.longitude, bearing)

            val point = GeoPoint(loc.latitude, loc.longitude)
            maybeRefreshRoadEnvironment(point)
            maybeRefreshWeather(point)
            maybeRefreshTrafficSignals(point)
            updateSpeedLimitForLocation(loc, point)
            val effectiveLimit = resolveEffectiveSpeedLimitMph()
            mapEngine.updateSpeedTelemetry(
                speedMph = speedMph,
                speedLimitMph = effectiveLimit
            )

            if (speedMph != null) {
                alertEngine.evaluateSpeed(
                    currentSpeedMph = speedMph,
                    speedLimitMph = effectiveLimit
                )
            }

            parkedCarTracker.observeLocation(loc)
            syncParkedCarPin()
            evaluateNearbyHazards(loc, speedMph)
            maybeRefreshSpeedCameras(point)
            evaluateSpeedCameras(loc, speedMph)
            wazeAlertPoller.updatePosition(point)
            wazeAlertPoller.updateRoute(activeRouteWaypoints)
            evaluateWazeAlerts(loc)
            if (activeRoutePlan != null) {
                checkOffRouteAndReroute(loc)
                evaluateTurnGuidance(loc)
                val previousLaneState = laneGuidanceState
                val nextLaneState = evaluateLaneGuidanceState()
                if (nextLaneState != previousLaneState) {
                    invalidate()
                }
            }
            updateJunctionCloseUpState(loc)
            updateTurnNotification()
        }
    }

    private val surfaceCallback = object : SurfaceCallback {
        override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
            bindSurfaceOverlayCallbacks()
            syncMapStyleSettings()
            mapSurfaceHost.attach(surfaceContainer)
            mapEngine.setSpeedAlertThresholdMph(settingsManager.speedAlertThresholdMph)
            (mapEngine as? MapLibreCarMapEngine)?.setWeatherCondition(currentWeatherCondition)
            syncMapHazards()
            syncWazeMapAlerts()
            syncSpeedCameras()
            refreshWazeViewport()
            mapEngine.setIntersectionIconsEnabled(settingsManager.intersectionIconsEnabled)
        mapEngine.setTrafficSignalsEnabled(settingsManager.isTrafficSignalsEnabled)
            mapEngine.setIntersectionControls(nearbyRoadFeatures.intersectionControls())
            syncParkedCarPin()
            activeSlowdownMark?.let { mark ->
                (mapEngine as? MapLibreCarMapEngine)?.updateTrafficSlowdowns(listOf(mark))
            }
            maybeRefreshWeather(currentGeoPoint())
            syncSavedMarkers()

            if (activeRouteWaypoints.isNotEmpty()) {
                mapEngine.setRoute(activeRouteWaypoints)
            } else {
                mapEngine.updateTripBanner(active = false)
                (mapEngine as? MapLibreCarMapEngine)?.updateTurnGuidance(
                    active = false,
                    instruction = null,
                    distanceText = null
                )
            }

            lastLocation?.let { loc ->
                val speedMph: Double? = if (loc.hasSpeed()) {
                    (loc.speed * 2.236936).coerceAtLeast(0.0)
                } else {
                    null
                }
                mapEngine.updateSpeedTelemetry(
                    speedMph = speedMph,
                    speedLimitMph = resolveEffectiveSpeedLimitMph()
                )
                val bearing = if (loc.hasBearing()) loc.bearing else null
                mapEngine.updateLocation(loc.latitude, loc.longitude, bearing)
                maybeRefreshWeather(GeoPoint(loc.latitude, loc.longitude))
            }

            if (activeRoutePlan != null) {
                invalidate()
            }
        }

        override fun onVisibleAreaChanged(visibleArea: Rect) {
            mapEngine.updateVisibleArea(visibleArea)
        }

        override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
            mapSurfaceHost.detach()
        }

        override fun onScroll(distanceX: Float, distanceY: Float) {
            mapEngine.panBy(-distanceX, -distanceY)
        }

        override fun onFling(velocityX: Float, velocityY: Float) {
            mapEngine.panBy(-velocityX * 0.15f, -velocityY * 0.15f)
        }

        override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
            val delta = if (scaleFactor > 0f) ln(scaleFactor.toDouble()) / ln(2.0) else 0.0
            mapEngine.zoomBy(delta)
        }

        override fun onClick(x: Float, y: Float) {
            if ((mapEngine as? MapLibreCarMapEngine)?.handleSurfaceClick(x, y) == true) {
                invalidate()
            }
        }
    }

    init {
        initTts()
        syncMapStyleSettings()
        bindSurfaceOverlayCallbacks()

        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                carContext.getCarService(AppManager::class.java).setSurfaceCallback(surfaceCallback)
            }

            override fun onResume(owner: LifecycleOwner) {
                settingsManager.registerChangeListener(settingsChangeListener)
                maybeRerouteForRoutingPrefsChange()
                updateTurnNotification()
                startLocationUpdates()
                mapEngine.setSpeedAlertThresholdMph(settingsManager.speedAlertThresholdMph)
                syncMapStyleSettings()
                syncMapHazards()
                onWazeAlertSettingsChanged()
                wazeAlertPoller.start()
                wazeAlertPoller.updateRoute(activeRouteWaypoints)
                refreshWazeViewport()
                mapEngine.setIntersectionIconsEnabled(settingsManager.intersectionIconsEnabled)
        mapEngine.setTrafficSignalsEnabled(settingsManager.isTrafficSignalsEnabled)
                mapEngine.setIntersectionControls(nearbyRoadFeatures.intersectionControls())
                if (nearbyTrafficSignals.isEmpty()) {
                    nearbyTrafficSignals = trafficSignalRepository.cached()
                }
                mapEngine.setTrafficSignals(nearbyTrafficSignals.map { it.location })
                lastLocation?.let { loc ->
                    maybeRefreshTrafficSignals(GeoPoint(loc.latitude, loc.longitude))
                }
                syncSavedMarkers()
                syncParkedCarPin()
                invalidate()
            }

            override fun onPause(owner: LifecycleOwner) {
                wazeAlertPoller.stop()
                settingsManager.unregisterChangeListener(settingsChangeListener)
                fusedLocationClient.removeLocationUpdates(locationCallback)
                parkedCarTracker.onAndroidAutoDisconnected(lastLocation)
            }

            override fun onDestroy(owner: LifecycleOwner) {
                parkedCarTracker.onAndroidAutoDisconnected(lastLocation)
                wazeAlertPoller.destroy()
                (mapEngine as? MapLibreCarMapEngine)?.setOnMapViewportChangedListener(null)
                previewBuildJob?.cancel()
                activeRouteJob?.cancel()
                screenScope.cancel()
                alertEngine.release()
                TurnNotificationController.stop(carContext)
                mapEngine.destroy()
                abandonNavAudioFocus()
                tts?.stop()
                tts?.shutdown()
                tts = null
            }
        })
    }

    private fun initTts() {
        tts = TextToSpeech(carContext.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.apply {
                    language = Locale.US
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) {
                            abandonNavAudioFocus()
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            abandonNavAudioFocus()
                        }
                    })
                }
                ttsReady = true
            }
        }
    }

    private fun requestNavAudioFocus() {
        val req = audioFocusRequest ?: AudioFocusRequest.Builder(
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        )
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .build()
            .also { audioFocusRequest = it }
        audioManager.requestAudioFocus(req)
    }

    private fun abandonNavAudioFocus() {
        audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
    }

    private fun speakInstruction(text: String) {
        if (!settingsManager.isVoiceGuidanceEnabled || !ttsReady) return
        requestNavAudioFocus()
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "nav_${System.nanoTime()}")
    }

    private fun speakSpeedCameraWarning(text: String) {
        if (!anyCameraAlertsEnabled() ||
            !settingsManager.speedCameraVoiceEnabled ||
            !ttsReady
        ) return
        requestNavAudioFocus()
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "camera_${System.nanoTime()}")
    }

    private fun osmCameraKindEnabled(kind: CameraKind): Boolean = when (kind) {
        CameraKind.SPEED -> settingsManager.speedCamerasEnabled
        CameraKind.RED_LIGHT -> settingsManager.redLightCamerasEnabled
        CameraKind.ALPR -> settingsManager.alprCamerasEnabled
    }

    private fun wazeCameraKindEnabled(kind: CameraKind): Boolean =
        settingsManager.isWazeLiveActive && when (kind) {
            CameraKind.SPEED -> settingsManager.isWazeSpeedCamerasEnabled
            CameraKind.RED_LIGHT -> settingsManager.isWazeRedLightCamerasEnabled
            CameraKind.ALPR -> false
        }

    private fun anyOsmCameraAlertsEnabled(): Boolean =
        settingsManager.speedCamerasEnabled ||
            settingsManager.redLightCamerasEnabled ||
            settingsManager.alprCamerasEnabled

    private fun anyCameraAlertsEnabled(): Boolean =
        anyOsmCameraAlertsEnabled() ||
            wazeCameraKindEnabled(CameraKind.SPEED) ||
            wazeCameraKindEnabled(CameraKind.RED_LIGHT)

    private fun activeSpeedCameras(): List<SpeedCamera> {
        val osm = nearbySpeedCameras.filter { osmCameraKindEnabled(it.kind) }
        val waze = wazeSpeedCameras.filter { wazeCameraKindEnabled(it.kind) }
        return SpeedCameraDedup.dedupe(osm + waze, nearbyHazards.map { it.location })
    }

    private fun refreshWazeViewport() {
        val engine = mapEngine as? MapLibreCarMapEngine ?: return
        wazeAlertPoller.updateViewport(
            engine.currentMapCenter(),
            engine.currentVisibleMapBounds()
        )
    }

    private fun onWazeAlertSettingsChanged() {
        wazeAlertPoller.onSettingsChanged()
        val mapLibreEngine = mapEngine as? MapLibreCarMapEngine
        if (!settingsManager.hasAnyWazeFeedEnabled()) {
            wazeAlerts = emptyList()
            wazeJams = emptyList()
            wazeSpeedCameras = emptyList()
            wazeAlertHistory = emptyMap()
            mapLibreEngine?.clearWazeAlerts()
            mapLibreEngine?.clearWazeTraffic()
        } else {
            recomputeWazeSpeedCameras()
            syncWazeMapAlerts()
            syncWazeTraffic()
        }
        syncSpeedCameras()
    }

    private fun onWazeDataUpdated(alerts: List<WazeLiveAlert>, jams: List<WazeTrafficJam>) {
        val mapLibreEngine = mapEngine as? MapLibreCarMapEngine
        if (!settingsManager.hasAnyWazeFeedEnabled()) {
            wazeAlerts = emptyList()
            wazeJams = emptyList()
            wazeSpeedCameras = emptyList()
            wazeAlertHistory = emptyMap()
            mapLibreEngine?.clearWazeAlerts()
            mapLibreEngine?.clearWazeTraffic()
            syncSpeedCameras()
            return
        }
        wazeAlerts = alerts
        wazeJams = jams
        recomputeWazeSpeedCameras()
        syncWazeMapAlerts()
        syncWazeTraffic()
        syncSpeedCameras()
        lastLocation?.let { loc -> evaluateWazeAlerts(loc) }
    }

    private fun recomputeWazeSpeedCameras() {
        val categories = settingsManager.enabledWazeCategories()
        val wazeCams = wazeAlerts
            .filter {
                (it.category == WazeAlertCategory.SPEED_CAMERA ||
                    it.category == WazeAlertCategory.RED_LIGHT_CAMERA) &&
                    it.category in categories
            }
            .mapNotNull { WazeAlertParser.toSpeedCamera(it) }
        wazeSpeedCameras = WazeCameraDeduplicator.dedupeAgainstExisting(
            wazeCams,
            nearbySpeedCameras
        )
    }

    private fun syncWazeMapAlerts() {
        val mapLibreEngine = mapEngine as? MapLibreCarMapEngine ?: return
        if (!settingsManager.isWazeLiveActive) {
            mapLibreEngine.clearWazeAlerts()
            return
        }
        val enabled = settingsManager.enabledWazeCategories()
        val mapAlerts = WazeAlertFilter.byCategories(wazeAlerts, enabled)
            .filter {
                it.category != WazeAlertCategory.SPEED_CAMERA &&
                    it.category != WazeAlertCategory.RED_LIGHT_CAMERA
            }
        mapLibreEngine.updateWazeAlerts(mapAlerts)
    }

    private fun syncWazeTraffic() {
        val mapLibreEngine = mapEngine as? MapLibreCarMapEngine ?: return
        if (!settingsManager.isWazeLiveActive || !settingsManager.isWazeTrafficEnabled) {
            mapLibreEngine.clearWazeTraffic()
            return
        }
        mapLibreEngine.updateWazeTraffic(wazeJams)
    }

    private fun evaluateWazeAlerts(currentLoc: Location) {
        if (!settingsManager.isWazeLiveActive || wazeAlerts.isEmpty()) return
        val now = System.currentTimeMillis()
        wazeAlertHistory = wazeAlertHistory.filterValues {
            now - it < WazeAlertFilter.WARNING_COOLDOWN_MS
        }
        val point = GeoPoint(currentLoc.latitude, currentLoc.longitude)
        val heading = if (currentLoc.hasBearing()) currentLoc.bearing.toDouble() else null
        val nonCameraAlerts = wazeAlerts.filter {
            it.category != WazeAlertCategory.SPEED_CAMERA &&
                it.category != WazeAlertCategory.RED_LIGHT_CAMERA
        }
        val warnings = WazeAlertFilter.drivingWarnings(
            alerts = nonCameraAlerts,
            vehicleLocation = point,
            travelHeadingDeg = heading,
            routeWaypoints = activeRouteWaypoints,
            isNavigating = activeRoutePlan != null,
            enabledCategories = settingsManager.enabledWazeCategories()
        )
        val candidate = warnings.firstOrNull { alert ->
            (wazeAlertHistory[alert.id] ?: 0L) + WazeAlertFilter.WARNING_COOLDOWN_MS <= now
        } ?: return
        wazeAlertHistory = wazeAlertHistory + (candidate.id to now)
        alertEngine.triggerAlert(
            AlertType.ROAD_ALERT,
            WazeAlertFilter.warningMessage(candidate),
            playChime = true
        )
    }

    private fun maybeRefreshWeather(point: GeoPoint) {
        screenScope.launch(Dispatchers.IO) {
            val condition = weatherProvider.fetchIfNeeded(point) ?: return@launch
            withContext(Dispatchers.Main.immediate) {
                if (condition != currentWeatherCondition) {
                    currentWeatherCondition = condition
                    (mapEngine as? MapLibreCarMapEngine)?.setWeatherCondition(condition)
                }
            }
        }
    }

    private fun maybeRefreshRoadEnvironment(point: GeoPoint) {
        if (isRerouting) return
        val now = System.currentTimeMillis()
        val lastPt = lastEnvironmentLookupPoint
        val movedMeters = if (lastPt != null) {
            val a = Location("").apply {
                latitude = lastPt.latitude
                longitude = lastPt.longitude
            }
            val b = Location("").apply {
                latitude = point.latitude
                longitude = point.longitude
            }
            a.distanceTo(b).toDouble()
        } else {
            Double.MAX_VALUE
        }

        val minIntervalMs = 6_000L
        if (now - lastEnvironmentLookupTimeMs < minIntervalMs && movedMeters < 50.0) return
        lastEnvironmentLookupTimeMs = now
        lastEnvironmentLookupPoint = point

        screenScope.launch(Dispatchers.IO) {
            val snapshot = roadEnvironmentProvider.fetchEnvironment(
                point = point,
                speedRadiusMeters = 60,
                hazardRadiusMeters = if (activeRoutePlan != null) 260 else 90
            )
            withContext(Dispatchers.Main.immediate) {
                latestSpeedEdges = snapshot.speedEdges
                roadEnvironmentSpeedLimitMph = snapshot.speedLimitMph
                (mapEngine as? MapLibreCarMapEngine)?.updateCurrentStreet(snapshot.currentStreetName)
                lastLocation?.let { loc ->
                    updateSpeedLimitForLocation(
                        loc,
                        GeoPoint(loc.latitude, loc.longitude)
                    )
                }
                val speedMph: Double? = lastLocation?.let { loc ->
                    if (loc.hasSpeed()) (loc.speed * 2.236936).coerceAtLeast(0.0) else null
                }
                mapEngine.updateSpeedTelemetry(
                    speedMph = speedMph,
                    speedLimitMph = resolveEffectiveSpeedLimitMph()
                )
                invalidate()
            }
        }
    }

    private fun evaluateNearbyHazards(currentLoc: Location, currentSpeedMph: Double?) {
        val now = System.currentTimeMillis()
        schoolRailAlertHistory = SchoolZoneRailEvaluator.pruneHistory(schoolRailAlertHistory, now)
        val point = GeoPoint(currentLoc.latitude, currentLoc.longitude)
        val heading = if (currentLoc.hasBearing()) currentLoc.bearing.toDouble() else null
        val speedMps = when {
            currentLoc.hasSpeed() -> currentLoc.speed.toDouble()
            currentSpeedMph != null -> currentSpeedMph * 0.44704
            else -> 0.0
        }
        val event = SchoolZoneRailEvaluator.evaluate(
            schoolZoneAlertsEnabled = settingsManager.isSchoolZoneAlertEnabled,
            railroadAlertsEnabled = settingsManager.isRailroadAlertEnabled,
            vehicleLocation = point,
            travelHeadingDeg = heading,
            speedMps = speedMps,
            features = nearbyRoadFeatures.features,
            routeWaypoints = activeRouteWaypoints,
            isNavigating = activeRoutePlan != null,
            nowMs = now,
            alertHistory = schoolRailAlertHistory
        ) ?: return
        schoolRailAlertHistory = SchoolZoneRailEvaluator.recordAlert(
            schoolRailAlertHistory,
            event,
            now
        )
        when (event.feature.kind) {
            RoadFeatureKind.SCHOOL -> {
                alertEngine.triggerAlert(AlertType.SCHOOL_ZONE, event.message, playChime = true)
                speakInstruction("School zone ahead")
            }
            RoadFeatureKind.RAILROAD_CROSSING -> {
                alertEngine.triggerAlert(AlertType.RAILROAD_CROSSING, event.message, playChime = true)
                speakInstruction("Railroad crossing ahead")
            }
            else -> Unit
        }
    }

    private fun syncMapHazards() {
        val mapLibreEngine = mapEngine as? MapLibreCarMapEngine ?: return
        mapLibreEngine.updateMapHazards(visibleMapHazards())
    }

    private fun visibleMapHazards(): List<NearbyHazard> =
        nearbyHazards.filter { hazard ->
            when (hazard.type) {
                HazardKind.SCHOOL_ZONE -> settingsManager.isSchoolZoneAlertEnabled
                HazardKind.RAILROAD_CROSSING -> settingsManager.isRailroadAlertEnabled
            }
        }

    private fun onSpeedCameraSettingsChanged() {
        val enabled = anyCameraAlertsEnabled()
        if (!enabled) {
            camerasActive = false
            speedCameraFetchJob?.cancel()
            speedCameraFetchJob = null
            nearbySpeedCameras = emptyList()
            wazeSpeedCameras = emptyList()
            speedCameraAlertHistory = emptyMap()
            syncSpeedCameras()
            return
        }
        val wasDisabled = !camerasActive
        camerasActive = true
        syncSpeedCameras()
        if (wasDisabled) {
            lastLocation?.let { loc ->
                val point = GeoPoint(loc.latitude, loc.longitude)
                if (activeRoutePlan != null && activeRouteWaypoints.size >= 2) {
                    refreshSpeedCamerasForRoute(activeRouteWaypoints, routeRequestGeneration)
                } else {
                    lastSpeedCameraLookupPoint = point
                    lastSpeedCameraLookupTimeMs = System.currentTimeMillis()
                    refreshSpeedCamerasNear(point, routeRequestGeneration)
                }
            }
        }
    }

    private fun syncSpeedCameras() {
        val mapLibreEngine = mapEngine as? MapLibreCarMapEngine ?: return
        if (!anyCameraAlertsEnabled()) {
            mapLibreEngine.updateSpeedCameras(emptyList())
            return
        }
        mapLibreEngine.updateSpeedCameras(activeSpeedCameras())
    }

    private fun refreshSpeedCamerasForRoute(
        waypoints: List<GeoPoint>,
        requestId: Long
    ) {
        if (!anyRoadFeaturesEnabled() || waypoints.size < 2) return
        speedCameraFetchJob?.cancel()
        speedCameraFetchJob = screenScope.launch {
            val (snapshot, deFlock) = withContext(Dispatchers.IO) {
                val features = speedCameraProvider.fetchFeaturesForRoute(waypoints)
                val plateReaders = DeFlockCameras.fetchAlongRoute(waypoints).orEmpty()
                features to plateReaders
            }
            if (requestId != routeRequestGeneration || !anyRoadFeaturesEnabled()) {
                return@launch
            }
            applyRoadFeatures(snapshot, deFlock)
        }
    }

    private fun refreshSpeedCamerasNear(point: GeoPoint, requestId: Long) {
        if (!anyRoadFeaturesEnabled()) return
        speedCameraFetchJob?.cancel()
        speedCameraFetchJob = screenScope.launch {
            val (snapshot, deFlock) = withContext(Dispatchers.IO) {
                val features = speedCameraProvider.fetchFeaturesNear(point)
                val plateReaders = DeFlockCameras.fetchNear(point).orEmpty()
                features to plateReaders
            }
            if (requestId != routeRequestGeneration ||
                activeRoutePlan != null ||
                !anyRoadFeaturesEnabled()
            ) return@launch
            applyRoadFeatures(snapshot, deFlock)
        }
    }

    private fun applyRoadFeatures(
        snapshot: RoadFeatureSnapshot,
        deFlockCameras: List<SpeedCamera> = emptyList()
    ) {
        val mapLibreEngine = mapEngine as? MapLibreCarMapEngine ?: return
        nearbyRoadFeatures = snapshot
        val loc = lastLocation
        nearbyHazards = snapshot.features.mapNotNull { feature ->
            val kind = when (feature.kind) {
                RoadFeatureKind.SCHOOL -> HazardKind.SCHOOL_ZONE
                RoadFeatureKind.RAILROAD_CROSSING -> HazardKind.RAILROAD_CROSSING
                else -> null
            } ?: return@mapNotNull null
            val distance = loc?.let { current ->
                SpeedCameraGeo.distanceMeters(
                    GeoPoint(current.latitude, current.longitude),
                    feature.location
                )
            } ?: 0.0
            NearbyHazard(
                id = feature.id,
                type = kind,
                name = feature.name,
                location = feature.location,
                distanceMeters = distance
            )
        }
        mapLibreEngine.updateMapHazards(visibleMapHazards())
        mapLibreEngine.setIntersectionIconsEnabled(settingsManager.intersectionIconsEnabled)
        mapLibreEngine.setTrafficSignalsEnabled(settingsManager.isTrafficSignalsEnabled)
        mapLibreEngine.setIntersectionControls(snapshot.intersectionControls())
        val mergedCameras = roadCameraDiskCache.merge(
            snapshot.speedCameras(),
            deFlockCameras
        )
        nearbySpeedCameras = SpeedCameraDedup.dedupe(
            mergedCameras,
            nearbyHazards.map { it.location }
        )
        recomputeWazeSpeedCameras()
        syncSpeedCameras()
    }

    private fun anyRoadFeaturesEnabled(): Boolean =
        anyOsmCameraAlertsEnabled() ||
            settingsManager.isSchoolZoneAlertEnabled ||
            settingsManager.isRailroadAlertEnabled ||
            settingsManager.intersectionIconsEnabled

    private fun maybeRefreshTrafficSignals(point: GeoPoint) {
        if (!settingsManager.isTrafficSignalsEnabled || activeRoutePlan != null || isRerouting) return
        if (trafficSignalFetchJob?.isActive == true) return
        val now = System.currentTimeMillis()
        val lastPoint = lastTrafficSignalLookupPoint
        val movedMeters = if (lastPoint != null) {
            SpeedCameraGeo.distanceMeters(lastPoint, point)
        } else {
            Double.MAX_VALUE
        }
        if (lastPoint != null && now - lastTrafficSignalLookupTimeMs < 10_000L && movedMeters < 150.0) {
            return
        }
        lastTrafficSignalLookupPoint = point
        lastTrafficSignalLookupTimeMs = now
        val requestId = routeRequestGeneration
        trafficSignalFetchJob = screenScope.launch {
            val signals = withContext(Dispatchers.IO) {
                trafficSignalRepository.refreshNear(point)
            }
            if (requestId != routeRequestGeneration || activeRoutePlan != null) return@launch
            nearbyTrafficSignals = signals
            mapEngine.setTrafficSignalsEnabled(settingsManager.isTrafficSignalsEnabled)
            mapEngine.setTrafficSignals(signals.map { it.location })
        }
    }

    private fun refreshTrafficSignalsForRoute(waypoints: List<GeoPoint>, requestId: Long) {
        if (!settingsManager.isTrafficSignalsEnabled || waypoints.size < 2) return
        trafficSignalFetchJob?.cancel()
        trafficSignalFetchJob = screenScope.launch {
            val signals = withContext(Dispatchers.IO) {
                trafficSignalRepository.refreshAlongRoute(waypoints)
            }
            if (requestId != routeRequestGeneration) return@launch
            nearbyTrafficSignals = signals
            mapEngine.setTrafficSignalsEnabled(settingsManager.isTrafficSignalsEnabled)
            mapEngine.setTrafficSignals(signals.map { it.location })
        }
    }

    private fun maybeRefreshSpeedCameras(point: GeoPoint) {
        if (!anyRoadFeaturesEnabled() || activeRoutePlan != null || isRerouting) return
        if (speedCameraFetchJob?.isActive == true) return
        val now = System.currentTimeMillis()
        val lastPoint = lastSpeedCameraLookupPoint
        val movedMeters = if (lastPoint != null) {
            SpeedCameraGeo.distanceMeters(lastPoint, point)
        } else {
            Double.MAX_VALUE
        }
        if (lastPoint != null && now - lastSpeedCameraLookupTimeMs < 10_000L && movedMeters < 150.0) {
            return
        }
        lastSpeedCameraLookupPoint = point
        lastSpeedCameraLookupTimeMs = now
        refreshSpeedCamerasNear(point, routeRequestGeneration)
    }

    private fun evaluateSpeedCameras(currentLoc: Location, currentSpeedMph: Double?) {
        if (!anyCameraAlertsEnabled()) return
        val now = System.currentTimeMillis()
        val point = GeoPoint(currentLoc.latitude, currentLoc.longitude)
        val heading = if (currentLoc.hasBearing()) currentLoc.bearing.toDouble() else null
        speedCameraAlertHistory = CameraAlertEvaluator.pruneHistory(
            speedCameraAlertHistory,
            point,
            heading,
            now
        )
        val speedMps = when {
            currentLoc.hasSpeed() -> currentLoc.speed.toDouble()
            currentSpeedMph != null -> currentSpeedMph * 0.44704
            else -> null
        }
        val event = CameraAlertEvaluator.evaluate(
            speedCamerasEnabled = settingsManager.speedCamerasEnabled ||
                wazeCameraKindEnabled(CameraKind.SPEED),
            redLightCamerasEnabled = settingsManager.redLightCamerasEnabled ||
                wazeCameraKindEnabled(CameraKind.RED_LIGHT),
            speedMps = speedMps,
            vehicleLocation = point,
            travelHeadingDeg = heading,
            cameras = activeSpeedCameras(),
            routeWaypoints = activeRouteWaypoints,
            isNavigating = activeRoutePlan != null,
            nowMs = now,
            alertHistory = speedCameraAlertHistory,
            existingAlertLocations = nearbyHazards.map { it.location },
            alprCamerasEnabled = settingsManager.alprCamerasEnabled
        ) ?: return
        speedCameraAlertHistory = CameraAlertEvaluator.recordAlert(
            speedCameraAlertHistory,
            event,
            now
        )
        // Android Auto distance/warning banner.
        alertEngine.triggerAlert(
            type = AlertType.ROAD_ALERT,
            message = CameraAlertEvaluator.buildBannerMessage(event),
            playChime = false
        )
        CameraAlertEvaluator.buildVoiceCallout(
            event = event,
            speedCameraVoiceEnabled = settingsManager.speedCameraVoiceEnabled
        )?.let { callout -> speakSpeedCameraWarning(callout) }
    }

    private fun syncTrafficSlowdownMark(
        loc: Location,
        severity: TrafficSeverity?,
        label: String? = null
    ) {
        val mapLibreEngine = mapEngine as? MapLibreCarMapEngine ?: return
        if (severity == null) {
            if (activeSlowdownMark != null) {
                activeSlowdownMark = null
                mapLibreEngine.updateTrafficSlowdowns(emptyList())
            }
            return
        }

        val segmentPoints = buildUpcomingRouteSlice(
            fromLoc = loc,
            waypoints = activeRouteWaypoints
        )
        if (segmentPoints.size < 2) return

        val mark = TrafficSlowdownMark(
            id = "live_slowdown_${severity.name.lowercase(Locale.US)}",
            severity = severity,
            points = segmentPoints,
            label = label
        )
        activeSlowdownMark = mark
        mapLibreEngine.updateTrafficSlowdowns(listOf(mark))
    }

    private fun buildUpcomingRouteSlice(
        fromLoc: Location,
        waypoints: List<GeoPoint>,
        targetLengthMeters: Double = 220.0
    ): List<GeoPoint> {
        if (waypoints.size < 2) return emptyList()

        var closestIdx = 0
        var bestDist = Float.MAX_VALUE
        for ((index, wp) in waypoints.withIndex()) {
            val wpLoc = Location("").apply {
                latitude = wp.latitude
                longitude = wp.longitude
            }
            val d = fromLoc.distanceTo(wpLoc)
            if (d < bestDist) {
                bestDist = d
                closestIdx = index
            }
        }

        val slice = mutableListOf(GeoPoint(fromLoc.latitude, fromLoc.longitude))
        var accumulatedMeters = 0.0
        for (i in closestIdx until waypoints.size) {
            val prev = slice.last()
            val curr = waypoints[i]
            val pLoc = Location("").apply {
                latitude = prev.latitude
                longitude = prev.longitude
            }
            val cLoc = Location("").apply {
                latitude = curr.latitude
                longitude = curr.longitude
            }
            val stepDist = pLoc.distanceTo(cLoc).toDouble()
            if (stepDist > 1.0) {
                slice.add(curr)
                accumulatedMeters += stepDist
                if (accumulatedMeters >= targetLengthMeters) break
            }
        }
        return if (slice.size >= 2) slice else emptyList()
    }

    private fun syncSavedMarkers() {
        mapEngine.setSavedPlaces(
            home = settingsManager.homeLocation,
            work = settingsManager.workLocation
        )
    }

    private fun syncParkedCarPin() {
        val pin = parkedCarTracker.currentPin()
        mapEngine.setParkedCar(pin)
        lastParkedPin = pin
    }

    private fun checkOffRouteAndReroute(loc: Location) {
        val dest = activeDestination ?: return
        if (activeRouteWaypoints.size < 2 || isRerouting) return

        if (loc.hasAccuracy() && loc.accuracy > 35f) {
            offRouteStreak = 0
            return
        }

        var minDistMeters = Float.MAX_VALUE
        for (pt in activeRouteWaypoints) {
            val ptLoc = Location("").apply {
                latitude = pt.latitude
                longitude = pt.longitude
            }
            val d = loc.distanceTo(ptLoc)
            if (d < minDistMeters) {
                minDistMeters = d
            }
        }

        val offRouteThresholdMeters = if (loc.hasSpeed() && loc.speed > 18f) 95f else 80f
        if (minDistMeters > offRouteThresholdMeters) {
            offRouteStreak++
        } else {
            offRouteStreak = 0
            return
        }

        val now = System.currentTimeMillis()
        if (offRouteStreak >= 2 && now - lastRerouteTimeMs >= 10_000L) {
            offRouteStreak = 0
            lastRerouteTimeMs = now
            speakInstruction("Rerouting")
            routeToPlace(dest, isReroute = true)
        }
    }

    private fun isTurningManeuver(step: RouteStep, isLastStep: Boolean): Boolean {
        val maneuverType = resolveManeuverType(step.instruction, isLastStep)
        return maneuverType != Maneuver.TYPE_STRAIGHT
    }

    private fun currentStepDistanceMeters(loc: Location?, step: RouteStep?, fallbackMeters: Double): Double {
        if (step != null && loc != null) {
            val targetLoc = Location("").apply {
                latitude = step.maneuverLocation.latitude
                longitude = step.maneuverLocation.longitude
            }
            return loc.distanceTo(targetLoc).toDouble().coerceAtLeast(0.0)
        }
        return step?.distanceMeters ?: fallbackMeters
    }

    private fun updateJunctionCloseUpState(loc: Location?) {
        val plan = activeRoutePlan
        val step = plan?.steps?.getOrNull(currentStepIndex)
        if (plan == null || step == null || loc == null) {
            setJunctionCloseUpState(JunctionCloseUpState())
            return
        }
        val speedMps = if (loc.hasSpeed()) loc.speed.toDouble() else 0.0
        val distanceMeters = currentStepDistanceMeters(loc, step, plan.distanceMeters)
        val previousStep = plan.steps.getOrNull(currentStepIndex - 1)
        val gapFromPrevious = previousStep?.let { previous ->
            previous.distanceMeters.takeIf { it > 0.0 }
                ?: distanceBetweenGeoPoints(previous.maneuverLocation, step.maneuverLocation)
        }
        val upcoming = JunctionManeuverInfo(
            index = currentStepIndex,
            type = step.maneuverType,
            modifier = step.maneuverModifier,
            distanceMeters = distanceMeters,
            gapFromPreviousManeuverMeters = gapFromPrevious
        )
        val nextState = JunctionCloseUpTrigger.evaluate(
            junctionCloseUpsEnabled = settingsManager.isJunctionCloseUpsEnabled,
            isNavigating = true,
            speedMps = speedMps,
            upcoming = upcoming,
            previous = junctionCloseUpState
        )
        setJunctionCloseUpState(nextState)
    }

    private fun setJunctionCloseUpState(state: JunctionCloseUpState) {
        if (junctionCloseUpState == state) return
        junctionCloseUpState = state
        (mapEngine as? MapLibreCarMapEngine)?.updateJunctionCloseUpState(state)
    }

    private fun distanceBetweenGeoPoints(a: GeoPoint, b: GeoPoint): Double {
        val results = FloatArray(1)
        Location.distanceBetween(a.latitude, a.longitude, b.latitude, b.longitude, results)
        return results[0].toDouble()
    }

    private fun syncManeuverApproachTelemetry(loc: Location?, plan: RoutePlan) {
        val activeStep = plan.steps.getOrNull(currentStepIndex)
        if (activeStep == null) {
            (mapEngine as? MapLibreCarMapEngine)?.updateManeuverApproach(null, isTurn = false)
            return
        }
        val isLastStep = plan.steps.isNotEmpty() && currentStepIndex >= plan.steps.lastIndex
        val distMeters = currentStepDistanceMeters(loc, activeStep, plan.distanceMeters)
        (mapEngine as? MapLibreCarMapEngine)?.updateManeuverApproach(
            distanceMeters = distMeters,
            isTurn = isTurningManeuver(activeStep, isLastStep)
        )
    }

    private fun evaluateTurnGuidance(loc: Location) {
        val plan = activeRoutePlan ?: return
        val steps = plan.steps
        if (steps.isEmpty()) {
            (mapEngine as? MapLibreCarMapEngine)?.updateManeuverApproach(null, isTurn = false)
            return
        }

        syncManeuverApproachTelemetry(loc, plan)

        for (idx in currentStepIndex until steps.size) {
            if (spokenStepIndices.contains(idx)) continue
            val step = steps[idx]
            val targetLoc = Location("").apply {
                latitude = step.maneuverLocation.latitude
                longitude = step.maneuverLocation.longitude
            }
            val distanceToManeuver = loc.distanceTo(targetLoc)
            val isFinalStep = idx == steps.lastIndex
            val thresholdMeters = if (isFinalStep) 45f else 120f

            if (distanceToManeuver <= thresholdMeters) {
                spokenStepIndices.add(idx)
                speakInstruction(
                    LaneGuidanceEvaluator.buildSpokenInstruction(
                        instruction = step.instruction,
                        lanes = step.lanes,
                        laneGuidanceEnabled = settingsManager.laneGuidanceEnabled,
                        voiceGuidanceEnabled = settingsManager.isVoiceGuidanceEnabled
                    )
                )
                if (isFinalStep && distanceToManeuver <= 25f) {
                    clearActiveRoute()
                    return
                }
                currentStepIndex = (idx + 1).coerceAtMost(steps.lastIndex)
                laneGuidanceState = LaneGuidanceState()
                syncManeuverApproachTelemetry(loc, plan)
                invalidate()
                break
            }
        }
    }

    private fun evaluateLaneGuidanceState(): LaneGuidanceState {
        val plan = activeRoutePlan
        if (plan == null) {
            laneGuidanceState = LaneGuidanceState()
            return laneGuidanceState
        }
        val loc = lastLocation
        val activeStep = plan.steps.getOrNull(currentStepIndex)
        val stepMeters = if (activeStep != null && loc != null) {
            currentStepDistanceMeters(loc, activeStep, plan.distanceMeters).coerceAtLeast(5.0)
        } else {
            activeStep?.distanceMeters ?: plan.distanceMeters
        }
        val speedMps = if (loc?.hasSpeed() == true) loc.speed.toDouble() else 0.0
        val next = LaneGuidanceEvaluator.evaluate(
            laneGuidanceEnabled = settingsManager.laneGuidanceEnabled,
            isNavigating = true,
            stepIndex = currentStepIndex,
            distanceMeters = stepMeters,
            speedMps = speedMps,
            lanes = activeStep?.lanes.orEmpty(),
            previous = laneGuidanceState
        )
        laneGuidanceState = next
        return next
    }

    private fun currentGeoPoint(): GeoPoint {
        val loc = lastLocation
        return if (loc != null) {
            GeoPoint(loc.latitude, loc.longitude)
        } else {
            GeoPoint(40.0379, -76.3055)
        }
    }

    private fun routeToPlace(
        candidate: PlaceCandidate,
        isReroute: Boolean = false,
        precomputedWaypoints: List<GeoPoint>? = null
    ) {
        if (!isReroute &&
            !candidate.title.equals("Home", ignoreCase = true) &&
            !candidate.title.equals("Work", ignoreCase = true)
        ) {
            settingsManager.recordRecentPlace(candidate)
        }

        activeRouteJob?.cancel()
        activeDestination = candidate
        offRouteStreak = 0
        isRerouting = true
        if (!isReroute) {
            speedLimitResolver.reset()
            currentSpeedLimitMph = null
        }
        val requestId = ++routeRequestGeneration
        val origin = currentGeoPoint()
        val bearingDeg = lastLocation?.takeIf { it.hasBearing() }?.bearing
        lastRouteAvoidTolls = settingsManager.avoidTollsEnabled
        lastRouteAvoidHighways = settingsManager.avoidHighwaysEnabled

        if (!isReroute && precomputedWaypoints != null && precomputedWaypoints.size >= 2) {
            activeRouteWaypoints = precomputedWaypoints
            mapEngine.setRoute(precomputedWaypoints)
        }

        activeRouteJob = screenScope.launch {
            val result = withContext(Dispatchers.IO) {
                routeProvider.calculateRoute(
                    origin = origin,
                    destination = candidate.location,
                    bearingDegrees = bearingDeg,
                    isReroute = isReroute,
                    avoidTolls = lastRouteAvoidTolls,
                    avoidHighways = lastRouteAvoidHighways
                )
            }
            if (requestId != routeRequestGeneration) return@launch
            isRerouting = false
            result.onSuccess { plan ->
                activeRoutePlan = plan
                activeDestinationTitle = candidate.title
                activeRouteWaypoints = plan.waypoints
                calloutTurns = StreetCalloutText.buildTurnCallouts(plan.waypoints, plan.steps)
                if (!isReroute) {
                    activeRouteSignals = emptyList()
                    mapEngine.setIntersectionControls(emptyList())
                }
                currentStepIndex = 0
                laneGuidanceState = LaneGuidanceState()
                spokenStepIndices.clear()
                mapEngine.setRoute(plan.waypoints)
                wazeAlertPoller.updateRoute(plan.waypoints)
                refreshSpeedCamerasForRoute(plan.waypoints, requestId)
                refreshTrafficSignalsForRoute(plan.waypoints, requestId)
                syncManeuverApproachTelemetry(lastLocation, plan)
                setJunctionCloseUpState(JunctionCloseUpState())
                updateJunctionCloseUpState(lastLocation)

                if (!isReroute) {
                    plan.steps.firstOrNull()?.let { firstStep ->
                        spokenStepIndices.add(0)
                        speakInstruction(
                            LaneGuidanceEvaluator.buildSpokenInstruction(
                                instruction = firstStep.instruction,
                                lanes = firstStep.lanes,
                                laneGuidanceEnabled = settingsManager.laneGuidanceEnabled,
                                voiceGuidanceEnabled = settingsManager.isVoiceGuidanceEnabled
                            )
                        )
                    }
                }

                invalidate()
            }.onFailure {
                val fallbackWps = precomputedWaypoints?.takeIf { it.size >= 2 }
                if (fallbackWps != null) {
                    activeRouteWaypoints = fallbackWps
                    activeDestinationTitle = candidate.title
                    activeRoutePlan = RoutePlan(
                        waypoints = fallbackWps,
                        steps = emptyList(),
                        distanceMeters = 0.0,
                        durationSeconds = 0.0
                    )
                    calloutTurns = emptyList()
                    laneGuidanceState = LaneGuidanceState()
                    mapEngine.setRoute(fallbackWps)
                    wazeAlertPoller.updateRoute(fallbackWps)
                    refreshSpeedCamerasForRoute(fallbackWps, requestId)
                    refreshTrafficSignalsForRoute(fallbackWps, requestId)
                }
                updateJunctionCloseUpState(lastLocation)
                invalidate()
            }
        }
    }

    private fun clearActiveRoute() {
        routeRequestGeneration++
        activeRouteJob?.cancel()
        activeRouteJob = null
        offRouteStreak = 0
        isRerouting = false
        activeSlowdownMark = null
        activeDestination = null
        activeRoutePlan = null
        activeDestinationTitle = null
        activeRouteWaypoints = emptyList()
        calloutTurns = emptyList()
        activeRouteSignals = emptyList()
        nearbyHazards = emptyList()
        nearbyRoadFeatures = RoadFeatureSnapshot()
        schoolRailAlertHistory = emptyMap()
        mapEngine.setIntersectionControls(emptyList())
        (mapEngine as? MapLibreCarMapEngine)?.updateMapHazards(emptyList())
        currentStepIndex = 0
        laneGuidanceState = LaneGuidanceState()
        spokenStepIndices.clear()
        setJunctionCloseUpState(JunctionCloseUpState())
        (mapEngine as? MapLibreCarMapEngine)?.updateManeuverApproach(null, isTurn = false)
        (mapEngine as? MapLibreCarMapEngine)?.clearTrafficAndHazardMarks()
        tts?.stop()
        abandonNavAudioFocus()
        mapEngine.updateTripBanner(active = false)
        (mapEngine as? MapLibreCarMapEngine)?.updateTurnGuidance(
            active = false,
            instruction = null,
            distanceText = null
        )
        mapEngine.clearRoute()
        wazeAlertPoller.updateRoute(emptyList())
        wazeAlertHistory = emptyMap()
        speedLimitResolver.reset()
        currentSpeedLimitMph = null
        roadEnvironmentSpeedLimitMph = null
        TurnNotificationController.stop(carContext)
        lastEnvironmentLookupPoint = null
        lastSpeedCameraLookupPoint = null
        lastSpeedCameraLookupTimeMs = 0L
        speedCameraFetchJob?.cancel()
        speedCameraFetchJob = null
        trafficSignalFetchJob?.cancel()
        trafficSignalFetchJob = null
        lastTrafficSignalLookupPoint = null
        lastTrafficSignalLookupTimeMs = 0L
        speedCameraAlertHistory = emptyMap()
        nearbySpeedCameras = emptyList()
        syncSpeedCameras()
        lastLocation?.let { loc ->
            val point = GeoPoint(loc.latitude, loc.longitude)
            maybeRefreshRoadEnvironment(point)
            refreshSpeedCamerasNear(point, routeRequestGeneration)
            maybeRefreshTrafficSignals(point)
        }
        invalidate()
    }

    private fun maybeRerouteForRoutingPrefsChange() {
        val tolls = settingsManager.avoidTollsEnabled
        val highways = settingsManager.avoidHighwaysEnabled
        val changed = tolls != lastRouteAvoidTolls || highways != lastRouteAvoidHighways
        if (!changed) return
        lastRouteAvoidTolls = tolls
        lastRouteAvoidHighways = highways
        val dest = activeDestination ?: return
        if (activeRoutePlan == null || isRerouting) return
        routeToPlace(dest, isReroute = true)
    }

    private fun updateTurnNotification() {
        val plan = activeRoutePlan
        if (plan == null) {
            TurnNotificationController.stop(carContext)
            return
        }
        val selection = TurnBannerStepSelector.select(plan.steps, currentStepIndex)
        val bannerStep = selection?.step ?: plan.steps.getOrNull(currentStepIndex)
        val rawStepText = bannerStep?.instruction
            ?: "Head to ${activeDestinationTitle ?: "Destination"}"
        val title = StreetNameFormatter.formatManeuver(rawStepText) ?: rawStepText
        val totalRemainingMeters = computeRemainingMeters(lastLocation, plan)
        TurnNotificationController.updateGuidance(
            context = carContext,
            enabled = settingsManager.turnNotificationEnabled,
            title = title,
            distanceText = formatDistanceRemainingText(totalRemainingMeters)
        )
    }

    private fun formatDistanceRemainingText(totalMeters: Double): String {
        val miles = totalMeters / 1609.344
        return if (miles < 0.1) {
            val feet = (totalMeters * 3.28084).roundToInt().coerceAtLeast(10)
            "$feet ft"
        } else {
            String.format(Locale.US, "%.1f mi", miles)
        }
    }

    private fun formatStepDistanceText(meters: Double): String {
        val miles = meters / 1609.344
        return if (miles < 0.1) {
            val feet = (meters * 3.28084).roundToInt().coerceAtLeast(10)
            "$feet ft"
        } else {
            String.format(Locale.US, "%.1f mi", miles)
        }
    }

    private fun formatRemainingSummary(totalMeters: Double, remainingSeconds: Long): String {
        val minutes = (remainingSeconds / 60.0).roundToInt().coerceAtLeast(1)
        val miles = totalMeters / 1609.344
        val distText = if (miles < 0.1) {
            val feet = (totalMeters * 3.28084).roundToInt().coerceAtLeast(10)
            "$feet ft"
        } else {
            String.format(Locale.US, "%.1f mi", miles)
        }
        return "$minutes min • $distText"
    }

    private fun formatEtaClock(remainingSeconds: Long): String {
        val formatter = SimpleDateFormat("h:mm a", Locale.US)
        return formatter.format(Date(System.currentTimeMillis() + remainingSeconds * 1000L))
    }

    private fun buildCarDistance(meters: Double): Distance {
        val miles = meters / 1609.344
        return if (miles < 0.1) {
            Distance.create((meters * 3.28084).coerceAtLeast(1.0), Distance.UNIT_FEET)
        } else {
            Distance.create(miles, Distance.UNIT_MILES)
        }
    }

    private fun mapLaneArrow(arrow: LaneArrow): Int = when (arrow) {
        LaneArrow.NONE -> LaneDirection.SHAPE_UNKNOWN
        LaneArrow.THROUGH -> LaneDirection.SHAPE_STRAIGHT
        LaneArrow.SHARP_LEFT -> LaneDirection.SHAPE_SHARP_LEFT
        LaneArrow.LEFT -> LaneDirection.SHAPE_NORMAL_LEFT
        LaneArrow.SLIGHT_LEFT, LaneArrow.MERGE_LEFT -> LaneDirection.SHAPE_SLIGHT_LEFT
        LaneArrow.SLIGHT_RIGHT, LaneArrow.MERGE_RIGHT -> LaneDirection.SHAPE_SLIGHT_RIGHT
        LaneArrow.RIGHT -> LaneDirection.SHAPE_NORMAL_RIGHT
        LaneArrow.SHARP_RIGHT -> LaneDirection.SHAPE_SHARP_RIGHT
        LaneArrow.REVERSE -> LaneDirection.SHAPE_U_TURN_LEFT
    }

    private fun buildCarLane(lane: LaneGuideline): Lane {
        val builder = Lane.Builder()
        val recommended = lane.use == LaneUse.ACTIVE
        val arrows = lane.arrows.ifEmpty { listOf(LaneArrow.NONE) }
        arrows.distinct().forEach { arrow ->
            builder.addDirection(
                LaneDirection.create(mapLaneArrow(arrow), recommended)
            )
        }
        return builder.build()
    }

    private fun attachLanes(builder: Step.Builder, lanes: List<LaneGuideline>) {
        if (!settingsManager.laneGuidanceEnabled) return
        val shown = lanes.take(8)
        if (shown.isEmpty()) return
        val lanesImage = CarLaneImageRenderer.build(shown) ?: return
        val carLanes = runCatching {
            shown.map { lane -> buildCarLane(lane) }
        }.getOrNull() ?: return
        if (carLanes.isEmpty()) return
        runCatching {
            builder.setLanesImage(lanesImage)
            carLanes.forEach { lane -> builder.addLane(lane) }
        }
    }

    private fun buildCarStep(
        step: RouteStep?,
        instruction: String,
        isLastStep: Boolean,
        laneGuidelines: List<LaneGuideline> = emptyList()
    ): Step {
        val roundabout = RoundaboutExitHelper.display(
            step,
            settingsManager.roundaboutDiagramsEnabled
        )
        val maneuverType = roundabout?.maneuverType
            ?: resolveManeuverType(instruction, isLastStep)
        val maneuverBuilder = Maneuver.Builder(maneuverType)
        if (roundabout != null && roundabout.exitCount >= 1) {
            maneuverBuilder.setRoundaboutExitNumber(roundabout.exitCount)
        }
        val formattedInstruction = StreetNameFormatter.formatManeuver(instruction) ?: instruction
        val builder = Step.Builder()
            .setManeuver(maneuverBuilder.build())
            .setCue(buildManeuverCue(step, formattedInstruction))
        attachLanes(builder, laneGuidelines)
        return builder.build()
    }

    private fun buildManeuverCue(step: RouteStep?, fallbackInstruction: String): String {
        val sign = step?.sign ?: return fallbackInstruction
        val parts = mutableListOf<String>()
        val exitNumber = sign.exitNumber
        if (exitNumber.isNotBlank()) {
            parts.add(
                if (exitNumber.startsWith("Exit ", ignoreCase = true)) {
                    exitNumber
                } else {
                    "Exit $exitNumber"
                }
            )
        }
        val signText = sign.primaryText
        if (signText.isNotBlank()) {
            parts.add(StreetNameFormatter.formatManeuver(signText) ?: signText)
        }
        if (parts.isEmpty()) return fallbackInstruction
        return "${parts.joinToString(" ")} — $fallbackInstruction"
    }

    private fun buildRoutingInfo(
        activeStep: RouteStep?,
        nextStep: RouteStep?,
        activeInstruction: String,
        isLastStep: Boolean,
        stepMeters: Double,
        laneGuidance: LaneGuidanceState = LaneGuidanceState()
    ): RoutingInfo {
        val laneGuidelines = if (laneGuidance.visible) laneGuidance.lanes else emptyList()
        val currentStep = buildCarStep(
            activeStep,
            activeInstruction,
            isLastStep,
            laneGuidelines
        )
        val builder = RoutingInfo.Builder()
            .setCurrentStep(currentStep, buildCarDistance(stepMeters))
        if (nextStep != null) {
            builder.setNextStep(
                buildCarStep(nextStep, nextStep.instruction, false)
            )
        }
        return builder.build()
    }

    private fun resolveManeuverType(instruction: String, isLastStep: Boolean): Int {
        val lower = instruction.lowercase(Locale.US)
        return when {
            isLastStep || lower.contains("arrive") || lower.contains("destination") ->
                Maneuver.TYPE_DESTINATION
            lower.contains("u-turn") ->
                Maneuver.TYPE_U_TURN_LEFT
            lower.contains("roundabout") || lower.contains("rotary") ->
                Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
            lower.contains("sharp left") ->
                Maneuver.TYPE_TURN_SHARP_LEFT
            lower.contains("slight left") || lower.contains("keep left") ->
                Maneuver.TYPE_TURN_SLIGHT_LEFT
            lower.contains("left") ->
                Maneuver.TYPE_TURN_NORMAL_LEFT
            lower.contains("sharp right") ->
                Maneuver.TYPE_TURN_SHARP_RIGHT
            lower.contains("slight right") || lower.contains("keep right") ->
                Maneuver.TYPE_TURN_SLIGHT_RIGHT
            lower.contains("right") ->
                Maneuver.TYPE_TURN_NORMAL_RIGHT
            lower.contains("merge") ->
                Maneuver.TYPE_MERGE_SIDE_UNSPECIFIED
            lower.contains("exit") || lower.contains("ramp") ->
                Maneuver.TYPE_OFF_RAMP_NORMAL_RIGHT
            else ->
                Maneuver.TYPE_STRAIGHT
        }
    }

    private fun createZoomInBitmap(): Bitmap {
        val size = 72
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 5.5f
            strokeCap = Paint.Cap.ROUND
        }

        val lensCx = size * 0.44f
        val lensCy = size * 0.44f
        val lensR = size * 0.24f
        val arm = size * 0.11f

        canvas.drawCircle(lensCx, lensCy, lensR, paint)
        canvas.drawLine(
            lensCx + lensR * 0.72f,
            lensCy + lensR * 0.72f,
            size * 0.84f,
            size * 0.84f,
            paint
        )
        canvas.drawLine(lensCx - arm, lensCy, lensCx + arm, lensCy, paint)
        canvas.drawLine(lensCx, lensCy - arm, lensCx, lensCy + arm, paint)
        return bitmap
    }

    private fun createZoomOutBitmap(): Bitmap {
        val size = 72
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 5.5f
            strokeCap = Paint.Cap.ROUND
        }

        val lensCx = size * 0.44f
        val lensCy = size * 0.44f
        val lensR = size * 0.24f
        val arm = size * 0.11f

        canvas.drawCircle(lensCx, lensCy, lensR, paint)
        canvas.drawLine(
            lensCx + lensR * 0.72f,
            lensCy + lensR * 0.72f,
            size * 0.84f,
            size * 0.84f,
            paint
        )
        canvas.drawLine(lensCx - arm, lensCy, lensCx + arm, lensCy, paint)
        return bitmap
    }

    private fun createRecenterTargetBitmap(): Bitmap {
        val size = 72
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val cy = size / 2f

        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 5.5f
        }
        val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 5.5f
            strokeCap = Paint.Cap.ROUND
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }

        val outerR = 16f
        val innerR = 5f
        canvas.drawCircle(cx, cy, outerR, ringPaint)
        canvas.drawCircle(cx, cy, innerR, dotPaint)

        canvas.drawLine(cx, cy - outerR - 8f, cx, cy - outerR + 1f, tickPaint)
        canvas.drawLine(cx, cy + outerR - 1f, cx, cy + outerR + 8f, tickPaint)
        canvas.drawLine(cx - outerR - 8f, cy, cx - outerR + 1f, cy, tickPaint)
        canvas.drawLine(cx + outerR - 1f, cy, cx + outerR + 8f, cy, tickPaint)
        return bitmap
    }

    private fun computeRemainingMeters(loc: Location?, plan: RoutePlan): Double {
        val steps = plan.steps
        if (steps.isEmpty()) return plan.distanceMeters
        val currentStep = steps.getOrNull(currentStepIndex) ?: return plan.distanceMeters

        var total = if (loc != null) {
            val targetLoc = Location("").apply {
                latitude = currentStep.maneuverLocation.latitude
                longitude = currentStep.maneuverLocation.longitude
            }
            loc.distanceTo(targetLoc).toDouble()
        } else {
            currentStep.distanceMeters
        }

        for (i in (currentStepIndex + 1) until steps.size) {
            total += steps[i].distanceMeters
        }
        return total.coerceAtLeast(10.0)
    }

    private fun startLocationUpdates() {
        val hasFine = ContextCompat.checkSelfPermission(
            carContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            carContext,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasFine && !hasCoarse) return

        try {
            @SuppressLint("MissingPermission")
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L)
                .setMinUpdateIntervalMillis(500L)
                .build()
            fusedLocationClient.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())

            fusedLocationClient.lastLocation.addOnSuccessListener { loc ->
                if (loc != null && lastLocation == null) {
                    lastLocation = loc
                    val speedMph: Double? = if (loc.hasSpeed()) {
                        (loc.speed * 2.236936).coerceAtLeast(0.0)
                    } else {
                        null
                    }
                    mapEngine.updateSpeedTelemetry(
                        speedMph = speedMph,
                        speedLimitMph = resolveEffectiveSpeedLimitMph()
                    )
                    val bearing = if (loc.hasBearing()) loc.bearing else null
                    mapEngine.updateLocation(loc.latitude, loc.longitude, bearing)
                }
            }
        } catch (_: Exception) {
        }
    }

    override fun onGetTemplate(): Template {
        val currentPlan = activeRoutePlan
        val actionStripBuilder = ActionStrip.Builder()

        if (currentPlan != null) {
            val isVoiceEnabled = settingsManager.isVoiceGuidanceEnabled
            val muteToggleAction = Action.Builder()
                .setTitle(if (isVoiceEnabled) "Mute" else "Unmute")
                .setOnClickListener {
                    val nextEnabled = !settingsManager.isVoiceGuidanceEnabled
                    settingsManager.isVoiceGuidanceEnabled = nextEnabled
                    if (!nextEnabled) {
                        tts?.stop()
                        abandonNavAudioFocus()
                    }
                    invalidate()
                }
                .build()

            actionStripBuilder.addAction(muteToggleAction)
        } else {
            val searchAction = Action.Builder()
                .setTitle("Search")
                .setOnClickListener {
                    screenManager.push(
                        PlaceSearchScreen(
                            carContext = carContext,
                            nearProvider = { currentGeoPoint() },
                            searchProvider = placeSearchProvider,
                            useGoogleSearch = { !settingsManager.isOpenDataOnlyEnabled },
                            onPlaceSelected = { candidate ->
                                routeToPlace(candidate)
                            },
                            mapEngine = mapEngine,
                            routeOptionsProvider = { origin, destination ->
                                buildPreviewOptionsFor(origin, destination)
                            },
                            onStartRoutePreview = { destination, routes ->
                                screenManager.push(
                                    RoutePreviewCarScreen(
                                        carContext = carContext,
                                        destinationTitle = destination.title.ifBlank { "Destination" },
                                        routes = routes,
                                        mapEngine = mapEngine,
                                        onStartNavigation = { chosenRoute ->
                                            val target = if (chosenRoute.waypoints.size >= 2) {
                                                destination.copy(location = chosenRoute.waypoints.last())
                                            } else {
                                                destination
                                            }
                                            routeToPlace(target, precomputedWaypoints = chosenRoute.waypoints)
                                            screenManager.popToRoot()
                                        }
                                    )
                                )
                            },
                            homeProvider = { settingsManager.homeLocation },
                            workProvider = { settingsManager.workLocation },
                            recentProvider = { settingsManager.getRecentPlaces() }
                        )
                    )
                }
                .build()

            val savedAction = Action.Builder()
                .setTitle("Saved")
                .setOnClickListener {
                    screenManager.push(
                        SavedPlacesScreen(
                            carContext = carContext,
                            settingsManager = settingsManager,
                            currentLocationProvider = { currentGeoPoint() },
                            onPlaceSelected = { candidate ->
                                openRoutePreviewForPlace(candidate)
                            }
                        )
                    )
                }
                .build()

            val settingsAction = Action.Builder()
                .setTitle("Settings")
                .setOnClickListener {
                    screenManager.push(
                        SettingsScreen(
                            carContext = carContext,
                            settingsManager = settingsManager,
                            currentLocationProvider = { currentGeoPoint() },
                            onMapStyleChanged = { _, _ ->
                                syncMapStyleSettings()
                            },
                            onDarkLightsChanged = { enabled ->
                                mapEngine.setDarkModeLightsEnabled(enabled)
                            },
                            onTrafficSignalsChanged = { _ -> },
                            onBuildings3DChanged = { enabled ->
                                mapEngine.setBuildings3DEnabled(enabled)
                            },
                            onWazePuckChanged = { enabled ->
                                mapEngine.setWazePuckOnCarEnabled(enabled)
                            },
                            onJunctionCloseUpsChanged = { _ ->
                                updateJunctionCloseUpState(lastLocation)
                            },
                            onSpeedCameraSettingsChanged = {
                                onSpeedCameraSettingsChanged()
                            },
                            onSpeedAlertSettingsChanged = {
                                mapEngine.setSpeedAlertThresholdMph(settingsManager.speedAlertThresholdMph)
                                alertEngine.resetCooldowns()
                                syncMapHazards()
                            },
                            onRoutingSettingsChanged = {
                                maybeRerouteForRoutingPrefsChange()
                                updateTurnNotification()
                            },
                            onRoadAlertSettingsChanged = {
                                mapEngine.setRouteTrafficColorsEnabled(settingsManager.isRouteTrafficColorsEnabled)
                                onWazeAlertSettingsChanged()
                            }
                        )
                    )
                }
                .build()

            actionStripBuilder
                .addAction(searchAction)
                .addAction(savedAction)
                .addAction(settingsAction)
        }

        val panAction = Action.Builder(Action.PAN).build()

        val zoomInAction = Action.Builder()
            .setIcon(
                CarIcon.Builder(
                    IconCompat.createWithBitmap(createZoomInBitmap())
                ).build()
            )
            .setOnClickListener { mapEngine.zoomIn() }
            .build()

        val zoomOutAction = Action.Builder()
            .setIcon(
                CarIcon.Builder(
                    IconCompat.createWithBitmap(createZoomOutBitmap())
                ).build()
            )
            .setOnClickListener { mapEngine.zoomOut() }
            .build()

        val recenterAction = Action.Builder()
            .setIcon(
                CarIcon.Builder(
                    IconCompat.createWithBitmap(createRecenterTargetBitmap())
                ).build()
            )
            .setOnClickListener { mapEngine.recenter() }
            .build()

        val mapActionStrip = ActionStrip.Builder()
            .addAction(panAction)
            .addAction(zoomInAction)
            .addAction(zoomOutAction)
            .addAction(recenterAction)
            .build()

        val templateBuilder = NavigationTemplate.Builder()
            .setActionStrip(actionStripBuilder.build())
            .setMapActionStrip(mapActionStrip)

        if (currentPlan != null) {
            val loc = lastLocation
            val activeStep = currentPlan.steps.getOrNull(currentStepIndex)
            val isLastStep = currentPlan.steps.isNotEmpty() &&
                    currentStepIndex >= currentPlan.steps.lastIndex

            val stepMeters: Double = if (activeStep != null && loc != null) {
                currentStepDistanceMeters(loc, activeStep, currentPlan.distanceMeters).coerceAtLeast(5.0)
            } else {
                activeStep?.distanceMeters ?: currentPlan.distanceMeters
            }

            val totalRemainingMeters = computeRemainingMeters(loc, currentPlan)
            val fractionRemaining = if (currentPlan.distanceMeters > 0.0) {
                (totalRemainingMeters / currentPlan.distanceMeters).coerceIn(0.05, 1.0)
            } else {
                1.0
            }
            val remainingSeconds = (currentPlan.durationSeconds * fractionRemaining)
                .roundToInt()
                .coerceAtLeast(1)
                .toLong()

            val remainingSummary = formatRemainingSummary(totalRemainingMeters, remainingSeconds)

            mapEngine.updateTripBanner(
                active = true,
                etaText = formatEtaClock(remainingSeconds),
                summaryText = remainingSummary,
                destinationText = null
            )

            val selection = TurnBannerStepSelector.select(currentPlan.steps, currentStepIndex)
            val bannerStep = selection?.step ?: activeStep
            val bannerPromoted = selection?.promoted == true
            val bannerStepMeters = if (bannerPromoted && activeStep != null && bannerStep != null) {
                stepMeters + distanceBetweenGeoPoints(
                    activeStep.maneuverLocation,
                    bannerStep.maneuverLocation
                )
            } else {
                stepMeters
            }
            val bannerIsLastStep = selection?.let {
                it.stepIndex >= currentPlan.steps.lastIndex
            } ?: isLastStep
            val rawStepText = bannerStep?.instruction
                ?: activeStep?.instruction
                ?: "Head to ${activeDestinationTitle ?: "Destination"}"
            val bannerInstruction = StreetNameFormatter.formatManeuver(rawStepText) ?: rawStepText
            val currentManeuverType = resolveManeuverType(rawStepText, bannerIsLastStep)
            val stepDistanceText = formatStepDistanceText(bannerStepMeters)
            val nextDisplayIndex = selection?.let { it.stepIndex + 1 } ?: (currentStepIndex + 1)
            val nextStep = currentPlan.steps.getOrNull(nextDisplayIndex)
            val nextStepText = nextStep?.instruction
                ?.let { StreetNameFormatter.formatManeuver(it) ?: it }
            val bannerLaneGuidance = evaluateLaneGuidanceState()
            val bannerRoundabout = RoundaboutExitHelper.display(
                bannerStep,
                settingsManager.roundaboutDiagramsEnabled
            )

            templateBuilder.setNavigationInfo(
                buildRoutingInfo(
                    activeStep = bannerStep,
                    nextStep = nextStep,
                    activeInstruction = bannerInstruction,
                    isLastStep = bannerIsLastStep,
                    stepMeters = bannerStepMeters,
                    laneGuidance = bannerLaneGuidance
                )
            )

            val currentPoint = lastLocation?.let { GeoPoint(it.latitude, it.longitude) }
            val upcomingCallout = StreetCalloutText.upcomingTurn(
                turns = calloutTurns,
                route = activeRoutePlan?.waypoints ?: activeRouteWaypoints,
                current = currentPoint
            )
            (mapEngine as? MapLibreCarMapEngine)?.updateTurnGuidance(
                active = true,
                instruction = bannerInstruction,
                distanceText = stepDistanceText,
                maneuverType = currentManeuverType,
                secondaryText = nextStepText?.let { "Then: $it" },
                exitNumber = bannerStep?.sign?.exitNumber?.takeIf { it.isNotBlank() },
                roundaboutExitCount = bannerRoundabout?.exitCount ?: 0,
                lanes = if (bannerLaneGuidance.visible) bannerLaneGuidance.lanes else emptyList(),
                calloutLabel = upcomingCallout?.label,
                calloutLocation = upcomingCallout?.location
            )
        } else {
            mapEngine.updateTripBanner(active = false)
            (mapEngine as? MapLibreCarMapEngine)?.updateTurnGuidance(
                active = false,
                instruction = null,
                distanceText = null
            )
        }

        return templateBuilder.build()
    }
}