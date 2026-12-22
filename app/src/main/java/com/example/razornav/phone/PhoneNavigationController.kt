package com.example.razornav.phone

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.Location
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Looper
import android.util.Log
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.car.app.navigation.model.Maneuver
import androidx.core.content.ContextCompat
import com.example.razornav.TurnNotificationController
import com.example.razornav.alerts.AlertEngine
import com.example.razornav.alerts.AlertType
import com.example.razornav.data.SettingsManager
import com.example.razornav.map.MapLibreCarMapEngine
import com.example.razornav.map.ParkedCarPin
import com.example.razornav.map.ParkedCarTracker
import com.example.razornav.map.StreetCalloutText
import com.example.razornav.map.TurnCallout
import com.example.razornav.map.StreetNameFormatter
import com.example.razornav.map.TrafficSeverity
import com.example.razornav.map.TrafficSlowdownMark
import com.example.razornav.map.TurnBannerStepSelector
import com.example.razornav.map.WeatherEffectView
import com.example.razornav.routing.CameraDiskCache
import com.example.razornav.routing.CameraKind
import com.example.razornav.routing.DeFlockCameras
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.HazardKind
import com.example.razornav.routing.JunctionCloseUpState
import com.example.razornav.routing.JunctionCloseUpTrigger
import com.example.razornav.routing.JunctionManeuverInfo
import com.example.razornav.routing.LaneGuidanceEvaluator
import com.example.razornav.routing.LaneGuidanceState
import com.example.razornav.routing.LaneGuideline
import com.example.razornav.routing.NearbyHazard
import com.example.razornav.routing.ValhallaRouteProvider
import com.example.razornav.routing.PlaceCandidate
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
import com.example.razornav.routing.SpeedCameraAlertEvent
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
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PhoneRouteOption(
    val title: String,
    val etaText: String,
    val distanceText: String,
    val waypoints: List<GeoPoint>,
    val durationText: String = "",
    val steps: List<RouteStep> = emptyList(),
    val durationSeconds: Double = 0.0
)

/** Data for the phone turn-by-turn HUD. All distances and speeds are imperial. */
data class PhoneHudState(
    val navigating: Boolean = false,
    val maneuverDistanceText: String = "",
    val maneuverInstruction: String = "",
    val thenText: String = "",
    val maneuverType: Int = Maneuver.TYPE_STRAIGHT,
    val exitNumber: String = "",
    val exitText: String = "",
    val roundaboutExitCount: Int = 0,
    val lanes: List<RouteLane> = emptyList(),
    val laneGuidelines: List<LaneGuideline> = emptyList(),
    val etaClock: String = "",
    val timeRemainingText: String = "",
    val distanceRemainingText: String = "",
    val speedMph: Int = 0,
    val speedLimitMph: Int? = null,
    val speedAlertThresholdMph: Int = SettingsManager.DEFAULT_SPEED_THRESHOLD_MPH,
    val speedAlertEnabled: Boolean = true
)

/**
 * Phone navigation logic. It mirrors the Android Auto navigation screen:
 * GPS tracking, route guidance, voice guidance, alerts, weather and map style.
 * The map itself is drawn by the same MapLibreCarMapEngine.
 */
class PhoneNavigationController(
    private val appContext: Context,
    private val engine: MapLibreCarMapEngine
) {
    val settingsManager = SettingsManager(appContext)
    private val fusedLocationClient = LocationServices.getFusedLocationProviderClient(appContext)
    private val routeProvider: RouteProvider = ValhallaRouteProvider()
    private val roadEnvironmentProvider = RoadEnvironmentProvider()
    private val speedCameraProvider = OverpassCameraRepository(appContext)
    private val roadCameraDiskCache = CameraDiskCache(appContext)
    private val trafficSignalRepository = TrafficSignalRepository(appContext)
    private val streetNameResolver = PhoneStreetNameResolver()
    private val weatherProvider = WeatherProvider()
    private val alertEngine: AlertEngine = PhoneAlertEngine(appContext, settingsManager)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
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
    private val parkedCarTracker = ParkedCarTracker(appContext, settingsManager)
    private var nearbySpeedCameras: List<SpeedCamera> = SpeedCameraDedup.dedupe(roadCameraDiskCache.load())
    private var speedCameraAlertHistory: Map<String, SpeedCameraAlertHistoryEntry> = emptyMap()
    private var speedCameraFetchJob: Job? = null
    private var camerasActive: Boolean = true
    private var lastSpeedCameraLookupPoint: GeoPoint? = null
    private var lastSpeedCameraLookupTimeMs: Long = 0L
    private var nearbyTrafficSignals: List<TrafficSignal> = emptyList()
    private var calloutTurns: List<TurnCallout> = emptyList()
    private var trafficSignalFetchJob: Job? = null
    private var lastTrafficSignalLookupPoint: GeoPoint? = null
    private var lastTrafficSignalLookupTimeMs: Long = 0L
    private var activeRouteSignals: List<GeoPoint> = emptyList()
    private var activeSlowdownMark: TrafficSlowdownMark? = null
    private var wazeAlerts: List<WazeLiveAlert> = emptyList()
    private var wazeJams: List<WazeTrafficJam> = emptyList()
    private var wazeSpeedCameras: List<SpeedCamera> = emptyList()
    private var wazeAlertHistory: Map<String, Long> = emptyMap()
    private val wazeAlertPoller = WazeLiveAlertPoller(
        context = appContext,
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
    private var lastStreetLookupPoint: GeoPoint? = null
    private var lastStreetLookupTimeMs: Long = 0L
    private var streetLookupInFlight: Boolean = false

    private var activeDestination: PlaceCandidate? = null
    private var activeRouteWaypoints: List<GeoPoint> = emptyList()
    private var activeRoutePlan: RoutePlan? = null
    private var activeDestinationTitle: String? = null
    private var currentStepIndex: Int = 0
    private var junctionCloseUpState: JunctionCloseUpState = JunctionCloseUpState()
    private var laneGuidanceState: LaneGuidanceState = LaneGuidanceState()
    private val spokenStepIndices = mutableSetOf<Int>()
    private var lastRerouteTimeMs: Long = 0L
    private var offRouteStreak: Int = 0
    private var activeRouteJob: Job? = null
    private var isRerouting: Boolean = false
    private var routeRequestGeneration: Long = 0L
    private var locationUpdatesStarted: Boolean = false
    private var lastNotifiedNavigating: Boolean? = null
    private var lastRouteAvoidTolls: Boolean = settingsManager.avoidTollsEnabled
    private var lastRouteAvoidHighways: Boolean = settingsManager.avoidHighwaysEnabled
    private var pendingRouteDestination: PlaceCandidate? = null

    var onNavigationStateChanged: ((Boolean) -> Unit)? = null
    var onHudStateChanged: ((PhoneHudState) -> Unit)? = null
    var onSpeedCameraAlert: ((SpeedCameraAlertEvent?) -> Unit)? = null
    var onParkedCarStateChanged: ((ParkedCarPin?) -> Unit)? = null

    private val settingsChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        applySettings()
        maybeRerouteForRoutingPrefsChange()
        updateHud()
    }

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            lastLocation = loc

            pendingRouteDestination?.let { destination ->
                pendingRouteDestination = null
                routeToPlace(destination)
            }

            val speedMph: Double? = if (loc.hasSpeed()) {
                (loc.speed * 2.236936).coerceAtLeast(0.0)
            } else {
                null
            }
            val bearing = if (loc.hasBearing()) loc.bearing else null
            engine.updateLocation(loc.latitude, loc.longitude, bearing)

            val point = GeoPoint(loc.latitude, loc.longitude)
            maybeRefreshStreetName(point)
            maybeRefreshRoadEnvironment(point)
            maybeRefreshWeather(point)
            updateSpeedLimitForLocation(loc, point)
            val effectiveLimit = resolveEffectiveSpeedLimitMph()
            engine.updateSpeedTelemetry(
                speedMph = speedMph,
                speedLimitMph = effectiveLimit
            )

            if (speedMph != null) {
                alertEngine.evaluateSpeed(
                    currentSpeedMph = speedMph,
                    speedLimitMph = effectiveLimit
                )
            }

            evaluateNearbyHazards(loc, speedMph)
            parkedCarTracker.observeLocation(loc)
            syncParkedCarPin()
            maybeRefreshSpeedCameras(point)
            maybeRefreshTrafficSignals(point)
            evaluateSpeedCameras(loc, speedMph)
            wazeAlertPoller.updatePosition(point)
            wazeAlertPoller.updateRoute(activeRouteWaypoints)
            evaluateWazeAlerts(loc)
            if (activeRoutePlan != null) {
                checkOffRouteAndReroute(loc)
                evaluateTurnGuidance(loc)
            }
            updateJunctionCloseUpState(loc)
            updateHud()
        }
    }

    init {
        camerasActive = settingsManager.speedCamerasEnabled ||
            settingsManager.redLightCamerasEnabled ||
            settingsManager.alprCamerasEnabled
        nearbyTrafficSignals = trafficSignalRepository.cached()
        initTts()
    }

    fun start() {
        settingsManager.registerChangeListener(settingsChangeListener)
        applySettings()
        maybeRerouteForRoutingPrefsChange()
        startLocationUpdates()
        updateHud()
        wazeAlertPoller.start()
        wazeAlertPoller.updateRoute(activeRouteWaypoints)
        refreshWazeViewport()
    }

    fun stop() {
        wazeAlertPoller.stop()
        settingsManager.unregisterChangeListener(settingsChangeListener)
        fusedLocationClient.removeLocationUpdates(locationCallback)
        locationUpdatesStarted = false
    }

    fun destroy() {
        stop()
        wazeAlertPoller.destroy()
        engine.setOnMapViewportChangedListener(null)
        activeRouteJob?.cancel()
        scope.cancel()
        alertEngine.release()
        abandonNavAudioFocus()
        TurnNotificationController.stop(appContext)
        tts?.stop()
        tts?.shutdown()
        tts = null
    }

    fun onMapAttached() {
        applySettings()
        syncSavedMarkers()
        lastLocation?.let { loc ->
            val speedMph: Double? = if (loc.hasSpeed()) {
                (loc.speed * 2.236936).coerceAtLeast(0.0)
            } else {
                null
            }
            engine.updateSpeedTelemetry(speedMph, resolveEffectiveSpeedLimitMph())
            val bearing = if (loc.hasBearing()) loc.bearing else null
            engine.updateLocation(loc.latitude, loc.longitude, bearing)
        }
        if (activeRouteWaypoints.isNotEmpty()) {
            engine.setRoute(activeRouteWaypoints)
        }
        engine.setIntersectionIconsEnabled(settingsManager.intersectionIconsEnabled)
        engine.setTrafficSignalsEnabled(settingsManager.isTrafficSignalsEnabled)
        engine.setIntersectionControls(nearbyRoadFeatures.intersectionControls())
        engine.setTrafficSignals(nearbyTrafficSignals.map { it.location })
        Log.d(
            "TrafficSignals",
            "onMapAttached cached=${nearbyTrafficSignals.size} enabled=${settingsManager.isTrafficSignalsEnabled}"
        )
        lastLocation?.let { loc ->
            maybeRefreshTrafficSignals(GeoPoint(loc.latitude, loc.longitude))
        }
        syncSpeedCameras()
        syncParkedCarPin(forceNotify = true)
        engine.setOnMapViewportChangedListener { center, bounds ->
            wazeAlertPoller.updateViewport(center, bounds)
        }
        refreshWazeViewport()
        syncWazeMapAlerts()
        updateHud()
    }

    fun currentGeoPoint(): GeoPoint {
        val loc = lastLocation
        return if (loc != null) {
            GeoPoint(loc.latitude, loc.longitude)
        } else {
            GeoPoint(40.0379, -76.3055)
        }
    }

    fun saveParkedCarHere(): ParkedCarPin? {
        val point = currentGeoPoint()
        val pin = parkedCarTracker.save(
            latitude = point.latitude,
            longitude = point.longitude,
            subtitle = PhoneUi.formatCoords(point.latitude, point.longitude)
        )
        syncParkedCarPin(forceNotify = true)
        return pin
    }

    fun clearParkedCar() {
        parkedCarTracker.clear()
        syncParkedCarPin(forceNotify = true)
    }

    private fun applySettings() {
        engine.setMapStyleMode(settingsManager.mapStyleMode)
        engine.setAutoMapStyleEnabled(settingsManager.isAutoMapStyleEnabled)
        engine.setDarkModeLightsEnabled(settingsManager.isDarkModeLightsEnabled)
        engine.setBuildings3DEnabled(settingsManager.isBuildings3DEnabled)
        engine.setSpeedAlertThresholdMph(settingsManager.speedAlertThresholdMph)
        engine.setSpeedAlertEnabled(settingsManager.isSpeedAlertEnabled)
        engine.setIntersectionIconsEnabled(settingsManager.intersectionIconsEnabled)
        engine.setTrafficSignalsEnabled(settingsManager.isTrafficSignalsEnabled)
        engine.setRouteTrafficColorsEnabled(settingsManager.isRouteTrafficColorsEnabled)
        engine.setIntersectionControls(nearbyRoadFeatures.intersectionControls())
        updateJunctionCloseUpState(lastLocation)
        alertEngine.resetCooldowns()
        syncMapHazards()
        onSpeedCameraSettingsChanged()
        onWazeAlertSettingsChanged()
        syncSavedMarkers()
        syncParkedCarPin(forceNotify = true)
        if (!settingsManager.isVoiceGuidanceEnabled) {
            tts?.stop()
            abandonNavAudioFocus()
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

    suspend fun buildPreviewOptionsFor(
        origin: GeoPoint,
        destination: PlaceCandidate
    ): List<PhoneRouteOption> {
        val bearingDeg = lastLocation?.takeIf { it.hasBearing() }?.bearing
        val plan = routeProvider.calculateRoute(
            origin = origin,
            destination = destination.location,
            bearingDegrees = bearingDeg,
            isReroute = false,
            avoidTolls = settingsManager.avoidTollsEnabled,
            avoidHighways = settingsManager.avoidHighwaysEnabled
        ).getOrNull()
        if (plan == null || !isFullRoutePlan(plan)) return emptyList()
        val minutes = max(1, (plan.durationSeconds / 60.0).roundToInt())
        val miles = plan.distanceMeters / 1609.344
        val distText = if (miles < 0.2) {
            val feet = (plan.distanceMeters * 3.28084).roundToInt().coerceAtLeast(50)
            "$feet ft"
        } else {
            String.format(Locale.US, "%.1f mi", miles)
        }
        return listOf(
            PhoneRouteOption(
                title = destination.subtitle.ifBlank { "Fastest route" },
                etaText = "$minutes min",
                distanceText = distText,
                waypoints = plan.waypoints,
                durationText = "$minutes min",
                steps = plan.steps,
                durationSeconds = plan.durationSeconds
            )
        )
    }

    fun routeToPlaceWhenLocationReady(candidate: PlaceCandidate) {
        if (lastLocation != null) {
            routeToPlace(candidate)
        } else {
            pendingRouteDestination = candidate
        }
    }

    fun routeToPlace(
        candidate: PlaceCandidate,
        isReroute: Boolean = false,
        precomputedPlan: RoutePlan? = null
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
        engine.updateCurrentStreet(null)
        if (!isReroute) {
            speedLimitResolver.reset()
            currentSpeedLimitMph = null
        }
        val requestId = ++routeRequestGeneration
        val origin = currentGeoPoint()
        val bearingDeg = lastLocation?.takeIf { it.hasBearing() }?.bearing
        lastRouteAvoidTolls = settingsManager.avoidTollsEnabled
        lastRouteAvoidHighways = settingsManager.avoidHighwaysEnabled

        val readyPlan = if (!isReroute) precomputedPlan?.takeIf { isFullRoutePlan(it) } else null
        if (readyPlan != null) {
            isRerouting = false
            applyResolvedPlan(candidate, readyPlan, isReroute = false, requestId = requestId)
            return
        }

        activeRouteJob = scope.launch {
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
                if (!isFullRoutePlan(plan)) {
                    if (isReroute && activeRoutePlan != null) {
                        updateJunctionCloseUpState(lastLocation)
                        updateHud()
                    } else {
                        activeRoutePlan = null
                        activeRouteWaypoints = emptyList()
                        activeDestinationTitle = null
                        activeDestination = null
                        notifyNavigationState(false)
                        updateJunctionCloseUpState(lastLocation)
                        updateHud()
                    }
                    return@onSuccess
                }
                applyResolvedPlan(candidate, plan, isReroute, requestId)
            }.onFailure {
                if (isReroute && activeRoutePlan != null) {
                    updateJunctionCloseUpState(lastLocation)
                    updateHud()
                } else {
                    activeRoutePlan = null
                    activeRouteWaypoints = emptyList()
                    activeDestinationTitle = null
                    activeDestination = null
                    notifyNavigationState(false)
                    updateJunctionCloseUpState(lastLocation)
                    updateHud()
                }
            }
        }
    }

    private fun isFullRoutePlan(plan: RoutePlan): Boolean =
        plan.waypoints.size >= 2 &&
            plan.distanceMeters > 0.0 &&
            plan.durationSeconds > 0.0 &&
            plan.steps.isNotEmpty()

    private fun applyResolvedPlan(
        candidate: PlaceCandidate,
        plan: RoutePlan,
        isReroute: Boolean,
        requestId: Long
    ) {
        activeRoutePlan = plan
        activeDestinationTitle = candidate.title
        activeRouteWaypoints = plan.waypoints
        calloutTurns = StreetCalloutText.buildTurnCallouts(plan.waypoints, plan.steps)
        if (!isReroute) {
            activeRouteSignals = emptyList()
            engine.setIntersectionControls(emptyList())
        }
        currentStepIndex = 0
        laneGuidanceState = LaneGuidanceState()
        spokenStepIndices.clear()
        engine.setRoute(plan.waypoints)
        wazeAlertPoller.updateRoute(plan.waypoints)
        refreshSpeedCamerasForRoute(plan.waypoints, requestId)
        refreshTrafficSignalsForRoute(plan.waypoints, requestId)
        syncManeuverApproachTelemetry(lastLocation, plan)
        setJunctionCloseUpState(JunctionCloseUpState())
        updateJunctionCloseUpState(lastLocation)
        notifyNavigationState(true)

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

        updateHud()
    }

    fun clearRoute() {
        pendingRouteDestination = null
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
        activeRouteSignals = emptyList()
        calloutTurns = emptyList()
        nearbyHazards = emptyList()
        engine.updateMapHazards(emptyList())
        engine.setIntersectionControls(emptyList())
        currentStepIndex = 0
        laneGuidanceState = LaneGuidanceState()
        spokenStepIndices.clear()
        setJunctionCloseUpState(JunctionCloseUpState())
        engine.updateManeuverApproach(null, isTurn = false)
        engine.clearTrafficAndHazardMarks()
        tts?.stop()
        abandonNavAudioFocus()
        engine.updateTripBanner(active = false)
        engine.updateTurnGuidance(
            active = false,
            instruction = null,
            distanceText = null
        )
        engine.clearRoute()
        wazeAlertPoller.updateRoute(emptyList())
        wazeAlertHistory = emptyMap()
        speedLimitResolver.reset()
        currentSpeedLimitMph = null
        roadEnvironmentSpeedLimitMph = null
        lastEnvironmentLookupPoint = null
        lastStreetLookupPoint = null
        lastSpeedCameraLookupPoint = null
        lastSpeedCameraLookupTimeMs = 0L
        speedCameraFetchJob?.cancel()
        speedCameraFetchJob = null
        trafficSignalFetchJob?.cancel()
        trafficSignalFetchJob = null
        lastTrafficSignalLookupPoint = null
        lastTrafficSignalLookupTimeMs = 0L
        speedCameraAlertHistory = emptyMap()
        schoolRailAlertHistory = emptyMap()
        nearbySpeedCameras = emptyList()
        nearbyRoadFeatures = RoadFeatureSnapshot()
        syncSpeedCameras()
        onSpeedCameraAlert?.invoke(null)
        lastLocation?.let { loc ->
            val point = GeoPoint(loc.latitude, loc.longitude)
            maybeRefreshRoadEnvironment(point)
            refreshSpeedCamerasNear(point, routeRequestGeneration)
            maybeRefreshTrafficSignals(point)
        }
        notifyNavigationState(false)
        updateHud()
    }

    fun toggleVoiceGuidance() {
        val next = !settingsManager.isVoiceGuidanceEnabled
        settingsManager.isVoiceGuidanceEnabled = next
        if (!next) {
            tts?.stop()
            abandonNavAudioFocus()
        }
    }

    private fun notifyNavigationState(active: Boolean) {
        if (lastNotifiedNavigating == active) return
        lastNotifiedNavigating = active
        onNavigationStateChanged?.invoke(active)
    }

    private fun updateHud() {
        val speedMphRounded = lastLocation?.takeIf { it.hasSpeed() }
            ?.let { (it.speed * 2.236936).coerceAtLeast(0.0).roundToInt() } ?: 0
        val speedLimitMph = resolveEffectiveSpeedLimitMph()?.roundToInt()
        val speedAlertThreshold = settingsManager.speedAlertThresholdMph
        val currentPlan = activeRoutePlan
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
            val etaClock = formatEtaClock(remainingSeconds)

            engine.updateTripBanner(
                active = true,
                etaText = etaClock,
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
            val roundabout = RoundaboutExitHelper.display(
                bannerStep,
                settingsManager.roundaboutDiagramsEnabled
            )
            val currentManeuverType = roundabout?.maneuverType
                ?: resolveManeuverType(rawStepText, bannerIsLastStep)
            val stepDistanceText = formatStepDistanceText(bannerStepMeters)
            val nextDisplayIndex = selection?.let { it.stepIndex + 1 } ?: (currentStepIndex + 1)
            val nextStepText = currentPlan.steps.getOrNull(nextDisplayIndex)?.instruction
                ?.let { StreetNameFormatter.formatManeuver(it) ?: it }
            val thenText = nextStepText?.let { "Then: $it" }.orEmpty()
            val activeSign = bannerStep?.sign
            val exitNumber = activeSign?.exitNumber.orEmpty()
            val exitText = StreetNameFormatter.formatManeuver(activeSign?.primaryText)
                ?: activeSign?.primaryText.orEmpty()
            val activeLanes = bannerStep?.lanes.orEmpty()
            val speedMps = if (loc?.hasSpeed() == true) loc.speed.toDouble() else 0.0
            val laneState = LaneGuidanceEvaluator.evaluate(
                laneGuidanceEnabled = settingsManager.laneGuidanceEnabled,
                isNavigating = true,
                stepIndex = selection?.stepIndex ?: currentStepIndex,
                distanceMeters = bannerStepMeters,
                speedMps = speedMps,
                lanes = activeLanes,
                previous = laneGuidanceState
            )
            laneGuidanceState = laneState

            val currentPoint = loc?.let { GeoPoint(it.latitude, it.longitude) }
            val upcomingCallout = StreetCalloutText.upcomingTurn(
                turns = calloutTurns,
                route = currentPlan.waypoints,
                current = currentPoint
            )
            engine.updateTurnGuidance(
                active = true,
                instruction = bannerInstruction,
                distanceText = stepDistanceText,
                maneuverType = currentManeuverType,
                secondaryText = thenText.takeIf { it.isNotBlank() },
                exitNumber = exitNumber.takeIf { it.isNotBlank() },
                roundaboutExitCount = roundabout?.exitCount ?: 0,
                lanes = if (laneState.visible) laneState.lanes else emptyList(),
                calloutLabel = upcomingCallout?.label,
                calloutLocation = upcomingCallout?.location
            )
            TurnNotificationController.updateGuidance(
                context = appContext,
                enabled = settingsManager.turnNotificationEnabled,
                title = bannerInstruction,
                distanceText = formatDistanceRemainingText(totalRemainingMeters)
            )

            onHudStateChanged?.invoke(
                PhoneHudState(
                    navigating = true,
                    maneuverDistanceText = formatManeuverDistanceText(bannerStepMeters),
                    maneuverInstruction = bannerInstruction,
                    thenText = thenText,
                    maneuverType = currentManeuverType,
                    exitNumber = exitNumber,
                    exitText = exitText,
                    roundaboutExitCount = roundabout?.exitCount ?: 0,
                    lanes = if (laneState.visible) activeLanes else emptyList(),
                    laneGuidelines = laneState.lanes,
                    etaClock = etaClock,
                    timeRemainingText = "${(remainingSeconds / 60.0).roundToInt().coerceAtLeast(1)} min",
                    distanceRemainingText = formatDistanceRemainingText(totalRemainingMeters),
                    speedMph = speedMphRounded,
                    speedLimitMph = speedLimitMph,
                    speedAlertThresholdMph = speedAlertThreshold,
                    speedAlertEnabled = settingsManager.isSpeedAlertEnabled
                )
            )
        } else {
            laneGuidanceState = LaneGuidanceState()
            engine.updateTripBanner(active = false)
            engine.updateTurnGuidance(
                active = false,
                instruction = null,
                distanceText = null
            )
            TurnNotificationController.stop(appContext)
            onHudStateChanged?.invoke(
                PhoneHudState(
                    navigating = false,
                    speedMph = speedMphRounded,
                    speedLimitMph = speedLimitMph,
                    speedAlertThresholdMph = speedAlertThreshold,
                    speedAlertEnabled = settingsManager.isSpeedAlertEnabled
                )
            )
        }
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

    private fun formatManeuverDistanceText(meters: Double): String {
        if (meters <= 25.0) return "Now"
        val feet = meters * 3.28084
        return if (feet < 1000.0) {
            val rounded = (feet / 10.0).roundToInt().coerceAtLeast(1) * 10
            "in $rounded ft"
        } else {
            String.format(Locale.US, "in %.1f mi", meters / 1609.344)
        }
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

    private fun initTts() {
        tts = TextToSpeech(appContext) { status ->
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
        wazeAlertPoller.updateViewport(
            engine.currentMapCenter(),
            engine.currentVisibleMapBounds()
        )
    }

    private fun onWazeAlertSettingsChanged() {
        wazeAlertPoller.onSettingsChanged()
        if (!settingsManager.hasAnyWazeFeedEnabled()) {
            wazeAlerts = emptyList()
            wazeJams = emptyList()
            wazeSpeedCameras = emptyList()
            wazeAlertHistory = emptyMap()
            engine.clearWazeAlerts()
            engine.clearWazeTraffic()
        } else {
            recomputeWazeSpeedCameras()
            syncWazeMapAlerts()
            syncWazeTraffic()
        }
        syncSpeedCameras()
    }

    private fun onWazeDataUpdated(alerts: List<WazeLiveAlert>, jams: List<WazeTrafficJam>) {
        if (!settingsManager.hasAnyWazeFeedEnabled()) {
            wazeAlerts = emptyList()
            wazeJams = emptyList()
            wazeSpeedCameras = emptyList()
            wazeAlertHistory = emptyMap()
            engine.clearWazeAlerts()
            engine.clearWazeTraffic()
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
        if (!settingsManager.isWazeLiveActive) {
            engine.clearWazeAlerts()
            return
        }
        val enabled = settingsManager.enabledWazeCategories()
        val mapAlerts = WazeAlertFilter.byCategories(wazeAlerts, enabled)
            .filter {
                it.category != WazeAlertCategory.SPEED_CAMERA &&
                    it.category != WazeAlertCategory.RED_LIGHT_CAMERA
            }
        engine.updateWazeAlerts(mapAlerts)
    }

    private fun syncWazeTraffic() {
        if (!settingsManager.isWazeLiveActive || !settingsManager.isWazeTrafficEnabled) {
            engine.clearWazeTraffic()
            return
        }
        engine.updateWazeTraffic(wazeJams)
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
        scope.launch(Dispatchers.IO) {
            val condition = weatherProvider.fetchIfNeeded(point) ?: return@launch
            withContext(Dispatchers.Main.immediate) {
                if (condition != currentWeatherCondition) {
                    currentWeatherCondition = condition
                    engine.setWeatherCondition(condition)
                }
            }
        }
    }

    private fun maybeRefreshStreetName(point: GeoPoint) {
        if (streetLookupInFlight || isRerouting) return
        val now = System.currentTimeMillis()
        val lastPt = lastStreetLookupPoint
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
        if (now - lastStreetLookupTimeMs < 4_000L && movedMeters < 20.0) return
        lastStreetLookupTimeMs = now
        lastStreetLookupPoint = point
        streetLookupInFlight = true

        scope.launch(Dispatchers.IO) {
            val street = streetNameResolver.resolve(point)
            withContext(Dispatchers.Main.immediate) {
                streetLookupInFlight = false
                if (!street.isNullOrBlank()) {
                    engine.updateCurrentStreet(street)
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

        scope.launch(Dispatchers.IO) {
            val snapshot = roadEnvironmentProvider.fetchEnvironment(
                point = point,
                speedRadiusMeters = 60,
                hazardRadiusMeters = if (activeRoutePlan != null) 260 else 90
            )
            withContext(Dispatchers.Main.immediate) {
                latestSpeedEdges = snapshot.speedEdges
                roadEnvironmentSpeedLimitMph = snapshot.speedLimitMph
                if (!snapshot.currentStreetName.isNullOrBlank()) {
                    engine.updateCurrentStreet(snapshot.currentStreetName)
                }
                lastLocation?.let { loc ->
                    updateSpeedLimitForLocation(
                        loc,
                        GeoPoint(loc.latitude, loc.longitude)
                    )
                }
                val speedMph: Double? = lastLocation?.let { loc ->
                    if (loc.hasSpeed()) (loc.speed * 2.236936).coerceAtLeast(0.0) else null
                }
                engine.updateSpeedTelemetry(
                    speedMph = speedMph,
                    speedLimitMph = resolveEffectiveSpeedLimitMph()
                )
                updateHud()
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
        engine.updateMapHazards(visibleMapHazards())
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
            engine.updateSpeedCameras(emptyList())
            onSpeedCameraAlert?.invoke(null)
            return
        }
        val wasDisabled = !camerasActive
        camerasActive = true
        syncSpeedCameras()
        onSpeedCameraAlert?.invoke(null)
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
        if (!anyCameraAlertsEnabled()) {
            engine.updateSpeedCameras(emptyList())
            return
        }
        engine.updateSpeedCameras(activeSpeedCameras())
    }

    private fun refreshSpeedCamerasForRoute(
        waypoints: List<GeoPoint>,
        requestId: Long
    ) {
        if (!anyRoadFeaturesEnabled() || waypoints.size < 2) return
        speedCameraFetchJob?.cancel()
        speedCameraFetchJob = scope.launch {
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
        speedCameraFetchJob = scope.launch {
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
        engine.updateMapHazards(visibleMapHazards())
        engine.setIntersectionIconsEnabled(settingsManager.intersectionIconsEnabled)
        engine.setTrafficSignalsEnabled(settingsManager.isTrafficSignalsEnabled)
        engine.setIntersectionControls(snapshot.intersectionControls())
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
        trafficSignalFetchJob = scope.launch {
            val signals = withContext(Dispatchers.IO) {
                trafficSignalRepository.refreshNear(point)
            }
            if (requestId != routeRequestGeneration || activeRoutePlan != null) return@launch
            nearbyTrafficSignals = signals
            engine.setTrafficSignalsEnabled(settingsManager.isTrafficSignalsEnabled)
            engine.setTrafficSignals(signals.map { it.location })
            Log.d("TrafficSignals", "near shown=${signals.size}")
        }
    }

    private fun refreshTrafficSignalsForRoute(waypoints: List<GeoPoint>, requestId: Long) {
        if (!settingsManager.isTrafficSignalsEnabled || waypoints.size < 2) return
        trafficSignalFetchJob?.cancel()
        trafficSignalFetchJob = scope.launch {
            val signals = withContext(Dispatchers.IO) {
                trafficSignalRepository.refreshAlongRoute(waypoints)
            }
            if (requestId != routeRequestGeneration) return@launch
            nearbyTrafficSignals = signals
            engine.setTrafficSignalsEnabled(settingsManager.isTrafficSignalsEnabled)
            engine.setTrafficSignals(signals.map { it.location })
            Log.d("TrafficSignals", "route shown=${signals.size}")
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
        val now = System.currentTimeMillis()
        val point = GeoPoint(currentLoc.latitude, currentLoc.longitude)
        val heading = if (currentLoc.hasBearing()) currentLoc.bearing.toDouble() else null
        speedCameraAlertHistory = CameraAlertEvaluator.pruneHistory(
            speedCameraAlertHistory,
            point,
            heading,
            now
        )
        if (!anyCameraAlertsEnabled()) {
            onSpeedCameraAlert?.invoke(null)
            return
        }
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
        onSpeedCameraAlert?.invoke(event)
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
        if (severity == null) {
            if (activeSlowdownMark != null) {
                activeSlowdownMark = null
                engine.updateTrafficSlowdowns(emptyList())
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
        engine.updateTrafficSlowdowns(listOf(mark))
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
        engine.setSavedPlaces(
            home = settingsManager.homeLocation,
            work = settingsManager.workLocation
        )
    }

    private fun syncParkedCarPin(forceNotify: Boolean = false) {
        val pin = parkedCarTracker.currentPin()
        engine.setParkedCar(pin)
        if (forceNotify || pin != lastParkedPin) {
            lastParkedPin = pin
            onParkedCarStateChanged?.invoke(pin)
        }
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
        engine.updateJunctionCloseUpState(state)
    }

    private fun distanceBetweenGeoPoints(a: GeoPoint, b: GeoPoint): Double {
        val results = FloatArray(1)
        Location.distanceBetween(a.latitude, a.longitude, b.latitude, b.longitude, results)
        return results[0].toDouble()
    }

    private fun syncManeuverApproachTelemetry(loc: Location?, plan: RoutePlan) {
        val activeStep = plan.steps.getOrNull(currentStepIndex)
        if (activeStep == null) {
            engine.updateManeuverApproach(null, isTurn = false)
            return
        }
        val isLastStep = plan.steps.isNotEmpty() && currentStepIndex >= plan.steps.lastIndex
        val distMeters = currentStepDistanceMeters(loc, activeStep, plan.distanceMeters)
        engine.updateManeuverApproach(
            distanceMeters = distMeters,
            isTurn = isTurningManeuver(activeStep, isLastStep)
        )
    }

    private fun evaluateTurnGuidance(loc: Location) {
        val plan = activeRoutePlan ?: return
        val steps = plan.steps
        if (steps.isEmpty()) {
            engine.updateManeuverApproach(null, isTurn = false)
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
                    clearRoute()
                    return
                }
                currentStepIndex = (idx + 1).coerceAtMost(steps.lastIndex)
                laneGuidanceState = LaneGuidanceState()
                syncManeuverApproachTelemetry(loc, plan)
                updateHud()
                break
            }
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

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    private fun startLocationUpdates() {
        if (locationUpdatesStarted) return
        if (!hasLocationPermission()) return

        try {
            @SuppressLint("MissingPermission")
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L)
                .setMinUpdateIntervalMillis(500L)
                .build()
            fusedLocationClient.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
            locationUpdatesStarted = true

            fusedLocationClient.lastLocation.addOnSuccessListener { loc ->
                if (loc != null && lastLocation == null) {
                    lastLocation = loc
                    val speedMph: Double? = if (loc.hasSpeed()) {
                        (loc.speed * 2.236936).coerceAtLeast(0.0)
                    } else {
                        null
                    }
                    engine.updateSpeedTelemetry(
                        speedMph = speedMph,
                        speedLimitMph = resolveEffectiveSpeedLimitMph()
                    )
                    val bearing = if (loc.hasBearing()) loc.bearing else null
                    engine.updateLocation(loc.latitude, loc.longitude, bearing)
                }
            }
        } catch (_: Exception) {
        }
    }

}
