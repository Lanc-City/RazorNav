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
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.car.app.navigation.model.Maneuver
import androidx.core.content.ContextCompat
import com.example.razornav.alerts.AlertEngine
import com.example.razornav.alerts.AlertType
import com.example.razornav.data.SettingsManager
import com.example.razornav.map.MapLibreCarMapEngine
import com.example.razornav.map.TrafficSeverity
import com.example.razornav.map.TrafficSlowdownMark
import com.example.razornav.map.WeatherEffectView
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.HazardKind
import com.example.razornav.routing.NearbyHazard
import com.example.razornav.routing.OsrmRouteProvider
import com.example.razornav.routing.PlaceCandidate
import com.example.razornav.routing.RoadEnvironmentProvider
import com.example.razornav.routing.RoutePlan
import com.example.razornav.routing.RouteProvider
import com.example.razornav.routing.RouteStep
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
    val steps: List<RouteStep> = emptyList()
)

/** Data for the phone turn-by-turn HUD. All distances and speeds are imperial. */
data class PhoneHudState(
    val navigating: Boolean = false,
    val maneuverDistanceText: String = "",
    val maneuverInstruction: String = "",
    val thenText: String = "",
    val maneuverType: Int = Maneuver.TYPE_STRAIGHT,
    val etaClock: String = "",
    val timeRemainingText: String = "",
    val distanceRemainingText: String = "",
    val speedMph: Int = 0,
    val speedLimitMph: Int? = null,
    val speedAlertThresholdMph: Int = SettingsManager.DEFAULT_SPEED_THRESHOLD_MPH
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
    private val routeProvider: RouteProvider = OsrmRouteProvider()
    private val roadEnvironmentProvider = RoadEnvironmentProvider()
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
    private var lastKnownSpeedLimitMph: Double? = null
    private var lastKnownSpeedLimitTimeMs: Long = 0L
    private var nearbyHazards: List<NearbyHazard> = emptyList()
    private var activeRouteSignals: List<GeoPoint> = emptyList()
    private var activeSlowdownMark: TrafficSlowdownMark? = null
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
    private val spokenStepIndices = mutableSetOf<Int>()
    private var lastRerouteTimeMs: Long = 0L
    private var offRouteStreak: Int = 0
    private var activeRouteJob: Job? = null
    private var isRerouting: Boolean = false
    private var routeRequestGeneration: Long = 0L
    private var locationUpdatesStarted: Boolean = false
    private var lastNotifiedNavigating: Boolean? = null

    var onNavigationStateChanged: ((Boolean) -> Unit)? = null
    var onHudStateChanged: ((PhoneHudState) -> Unit)? = null

    private val settingsChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        applySettings()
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
            val effectiveLimit = resolveEffectiveSpeedLimitMph()
            engine.updateSpeedTelemetry(
                speedMph = speedMph,
                speedLimitMph = effectiveLimit
            )

            val bearing = if (loc.hasBearing()) loc.bearing else null
            engine.updateLocation(loc.latitude, loc.longitude, bearing)

            val point = GeoPoint(loc.latitude, loc.longitude)
            maybeRefreshStreetName(point)
            maybeRefreshRoadEnvironment(point)
            maybeRefreshWeather(point)

            if (speedMph != null) {
                alertEngine.evaluateSpeed(
                    currentSpeedMph = speedMph,
                    speedLimitMph = effectiveLimit
                )
                evaluateTrafficConditions(loc, speedMph, effectiveLimit)
            }

            evaluateNearbyHazards(loc, speedMph)
            if (activeRoutePlan != null) {
                checkOffRouteAndReroute(loc)
                evaluateTurnGuidance(loc)
            }
            updateHud()
        }
    }

    init {
        initTts()
    }

    fun start() {
        settingsManager.registerChangeListener(settingsChangeListener)
        applySettings()
        startLocationUpdates()
        updateHud()
    }

    fun stop() {
        settingsManager.unregisterChangeListener(settingsChangeListener)
        fusedLocationClient.removeLocationUpdates(locationCallback)
        locationUpdatesStarted = false
    }

    fun destroy() {
        stop()
        activeRouteJob?.cancel()
        scope.cancel()
        alertEngine.release()
        abandonNavAudioFocus()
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
        if (settingsManager.isTrafficSignalsEnabled && activeRouteSignals.isNotEmpty()) {
            engine.setTrafficSignals(activeRouteSignals)
        } else {
            engine.setTrafficSignals(emptyList())
        }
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

    private fun applySettings() {
        engine.setMapStyleMode(settingsManager.mapStyleMode)
        engine.setAutoMapStyleEnabled(settingsManager.isAutoMapStyleEnabled)
        engine.setDarkModeLightsEnabled(settingsManager.isDarkModeLightsEnabled)
        engine.setBuildings3DEnabled(settingsManager.isBuildings3DEnabled)
        engine.setSpeedAlertThresholdMph(settingsManager.speedAlertThresholdMph)
        engine.setTrafficSignals(
            if (settingsManager.isTrafficSignalsEnabled) activeRouteSignals else emptyList()
        )
        alertEngine.resetCooldowns()
        syncMapHazards()
        syncSavedMarkers()
        if (!settingsManager.isVoiceGuidanceEnabled) {
            tts?.stop()
            abandonNavAudioFocus()
        }
    }

    private fun resolveEffectiveSpeedLimitMph(): Double? {
        val direct = currentSpeedLimitMph
        if (direct != null && direct > 0.0) return direct
        val cached = lastKnownSpeedLimitMph
        if (cached != null && cached > 0.0 &&
            System.currentTimeMillis() - lastKnownSpeedLimitTimeMs < 120_000L
        ) {
            return cached
        }
        return null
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
            isReroute = false
        ).getOrNull()
        if (plan != null && plan.waypoints.size >= 2) {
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
                    waypoints = plan.waypoints
                )
            )
        }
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
            val feet = (meters * 3.28084).roundToInt()
            "$feet ft"
        } else {
            String.format(Locale.US, "%.1f mi", miles)
        }
        return listOf(
            PhoneRouteOption(
                title = destination.subtitle.ifBlank { "Direct route" },
                etaText = "$etaMinutes min",
                distanceText = distText,
                waypoints = listOf(origin, destination.location)
            )
        )
    }

    fun routeToPlace(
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
        engine.updateCurrentStreet(null)
        val requestId = ++routeRequestGeneration
        val origin = currentGeoPoint()
        val bearingDeg = lastLocation?.takeIf { it.hasBearing() }?.bearing

        if (!isReroute && precomputedWaypoints != null && precomputedWaypoints.size >= 2) {
            activeRouteWaypoints = precomputedWaypoints
            engine.setRoute(precomputedWaypoints)
        }
        notifyNavigationState(true)

        activeRouteJob = scope.launch {
            val result = withContext(Dispatchers.IO) {
                routeProvider.calculateRoute(
                    origin = origin,
                    destination = candidate.location,
                    bearingDegrees = bearingDeg,
                    isReroute = isReroute
                )
            }
            if (requestId != routeRequestGeneration) return@launch
            isRerouting = false
            result.onSuccess { plan ->
                activeRoutePlan = plan
                activeDestinationTitle = candidate.title
                activeRouteWaypoints = plan.waypoints
                if (!isReroute) {
                    activeRouteSignals = emptyList()
                    engine.setTrafficSignals(emptyList())
                }
                currentStepIndex = 0
                spokenStepIndices.clear()
                engine.setRoute(plan.waypoints)
                syncManeuverApproachTelemetry(lastLocation, plan)
                notifyNavigationState(true)

                if (settingsManager.isTrafficSignalsEnabled) {
                    launch(Dispatchers.IO) {
                        val signals = roadEnvironmentProvider.fetchSignalsAlongRoute(plan.waypoints)
                        withContext(Dispatchers.Main.immediate) {
                            if (requestId != routeRequestGeneration || activeRoutePlan == null) return@withContext
                            activeRouteSignals = signals
                            engine.setTrafficSignals(
                                if (settingsManager.isTrafficSignalsEnabled) signals else emptyList()
                            )
                        }
                    }
                }

                if (!isReroute) {
                    plan.steps.firstOrNull()?.let { firstStep ->
                        spokenStepIndices.add(0)
                        speakInstruction(firstStep.instruction)
                    }
                }

                updateHud()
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
                    engine.setRoute(fallbackWps)
                    notifyNavigationState(true)
                } else if (activeRoutePlan == null) {
                    notifyNavigationState(false)
                }
                updateHud()
            }
        }
    }

    fun clearRoute() {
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
        currentStepIndex = 0
        spokenStepIndices.clear()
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
        lastEnvironmentLookupPoint = null
        lastStreetLookupPoint = null
        lastLocation?.let { loc ->
            maybeRefreshRoadEnvironment(GeoPoint(loc.latitude, loc.longitude))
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

            val rawStepText = activeStep?.instruction
                ?: "Head to ${activeDestinationTitle ?: "Destination"}"
            val currentManeuverType = resolveManeuverType(rawStepText, isLastStep)
            val stepDistanceText = formatStepDistanceText(stepMeters)
            val nextStepText = currentPlan.steps.getOrNull(currentStepIndex + 1)?.instruction
            val thenText = nextStepText?.let { "Then: $it" }.orEmpty()

            engine.updateTurnGuidance(
                active = true,
                instruction = rawStepText,
                distanceText = stepDistanceText,
                maneuverType = currentManeuverType,
                secondaryText = thenText.takeIf { it.isNotBlank() }
            )

            onHudStateChanged?.invoke(
                PhoneHudState(
                    navigating = true,
                    maneuverDistanceText = formatManeuverDistanceText(stepMeters),
                    maneuverInstruction = rawStepText,
                    thenText = thenText,
                    maneuverType = currentManeuverType,
                    etaClock = etaClock,
                    timeRemainingText = "${(remainingSeconds / 60.0).roundToInt().coerceAtLeast(1)} min",
                    distanceRemainingText = formatDistanceRemainingText(totalRemainingMeters),
                    speedMph = speedMphRounded,
                    speedLimitMph = speedLimitMph,
                    speedAlertThresholdMph = speedAlertThreshold
                )
            )
        } else {
            engine.updateTripBanner(active = false)
            engine.updateTurnGuidance(
                active = false,
                instruction = null,
                distanceText = null
            )
            onHudStateChanged?.invoke(
                PhoneHudState(
                    navigating = false,
                    speedMph = speedMphRounded,
                    speedLimitMph = speedLimitMph,
                    speedAlertThresholdMph = speedAlertThreshold
                )
            )
        }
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

        val minIntervalMs = if (activeRoutePlan != null) 12_000L else 8_000L
        if (now - lastEnvironmentLookupTimeMs < minIntervalMs && movedMeters < 75.0) return
        lastEnvironmentLookupTimeMs = now
        lastEnvironmentLookupPoint = point

        val isNavigating = activeRoutePlan != null
        val signalsEnabled = settingsManager.isTrafficSignalsEnabled
        val hazardsEnabled = settingsManager.isHazardAlertEnabled

        scope.launch(Dispatchers.IO) {
            val snapshot = roadEnvironmentProvider.fetchEnvironment(
                point = point,
                speedRadiusMeters = 55,
                hazardRadiusMeters = if (isNavigating) 260 else 90
            )
            withContext(Dispatchers.Main.immediate) {
                if (!snapshot.currentStreetName.isNullOrBlank()) {
                    engine.updateCurrentStreet(snapshot.currentStreetName)
                }
                snapshot.speedLimitMph?.let { fetchedLimit ->
                    currentSpeedLimitMph = fetchedLimit
                    lastKnownSpeedLimitMph = fetchedLimit
                    lastKnownSpeedLimitTimeMs = System.currentTimeMillis()
                    val speedMph: Double? = lastLocation?.let { loc ->
                        if (loc.hasSpeed()) (loc.speed * 2.236936).coerceAtLeast(0.0) else null
                    }
                    engine.updateSpeedTelemetry(
                        speedMph = speedMph,
                        speedLimitMph = resolveEffectiveSpeedLimitMph()
                    )
                }
                nearbyHazards = snapshot.hazards
                val visibleHazards = if (hazardsEnabled) nearbyHazards else emptyList()
                engine.updateMapHazards(visibleHazards)
                if (!isNavigating) {
                    engine.setTrafficSignals(
                        if (signalsEnabled) snapshot.trafficSignals else emptyList()
                    )
                }
                val loc = lastLocation
                if (loc != null) {
                    val speedMph = if (loc.hasSpeed()) (loc.speed * 2.236936).coerceAtLeast(0.0) else null
                    evaluateNearbyHazards(loc, speedMph)
                }
            }
        }
    }

    private fun evaluateNearbyHazards(currentLoc: Location, currentSpeedMph: Double?) {
        val now = System.currentTimeMillis()
        val speedMps = ((currentSpeedMph ?: 25.0) * 0.44704).coerceAtLeast(5.0)
        val schoolLeadMeters = (speedMps * 10.0).coerceIn(160.0, 340.0)
        val railLeadMeters = (speedMps * 11.0).coerceIn(180.0, 380.0)
        val hazardLeadMeters = (speedMps * 9.0).coerceIn(150.0, 320.0)

        for (hazard in nearbyHazards) {
            val target = Location("").apply {
                latitude = hazard.location.latitude
                longitude = hazard.location.longitude
            }
            val dist = currentLoc.distanceTo(target).toDouble()
            val distFeet = (dist * 3.28084).roundToInt()
            val hazardKey = "${hazard.type.name}_${hazard.id}"

            when (hazard.type) {
                HazardKind.SCHOOL_ZONE -> {
                    if (!settingsManager.isSchoolZoneAlertEnabled || dist > schoolLeadMeters) continue
                    val lastAlerted = alertedHazardTimestamps[hazardKey] ?: 0L
                    if (now - lastAlerted < 90_000L) continue
                    alertedHazardTimestamps[hazardKey] = now

                    val label = hazard.name?.let { "School zone: $it (${distFeet}ft)" }
                        ?: "School zone ahead (${distFeet}ft)"
                    alertEngine.triggerAlert(AlertType.SCHOOL_ZONE, label, playChime = true)
                    speakInstruction("School zone ahead")
                }

                HazardKind.RAILROAD_CROSSING -> {
                    if (!settingsManager.isRailroadAlertEnabled || dist > railLeadMeters) continue
                    val lastAlerted = alertedHazardTimestamps[hazardKey] ?: 0L
                    if (now - lastAlerted < 90_000L) continue
                    alertedHazardTimestamps[hazardKey] = now

                    val label = hazard.name?.let { "Railroad crossing: $it (${distFeet}ft)" }
                        ?: "Railroad crossing ahead (${distFeet}ft)"
                    alertEngine.triggerAlert(AlertType.RAILROAD_CROSSING, label, playChime = true)
                    speakInstruction("Railroad crossing ahead")
                }

                else -> {
                    if (!settingsManager.isHazardAlertEnabled || dist > hazardLeadMeters) continue
                    val lastAlerted = alertedHazardTimestamps[hazardKey] ?: 0L
                    if (now - lastAlerted < 90_000L) continue
                    alertedHazardTimestamps[hazardKey] = now

                    val label = hazard.name?.let { "Hazard report: $it (${distFeet}ft)" }
                        ?: "Hazard reported ahead (${distFeet}ft)"
                    alertEngine.triggerAlert(AlertType.HAZARD, label, playChime = true)
                    speakInstruction("Hazard reported ahead")
                }
            }
        }
    }

    private fun evaluateTrafficConditions(
        loc: Location,
        currentSpeedMph: Double,
        effectiveLimit: Double?
    ) {
        val limit = effectiveLimit ?: return
        if (limit < 25.0) return

        val ratio = currentSpeedMph / limit
        val isSlow = currentSpeedMph >= 4.0 && ratio <= 0.65
        if (isSlow) {
            consecutiveSlowFixes++
        } else {
            consecutiveSlowFixes = 0
            syncTrafficSlowdownMark(loc, null)
            return
        }

        val now = System.currentTimeMillis()
        if (ratio <= 0.45 && settingsManager.isTrafficFlowAlertEnabled && consecutiveSlowFixes >= 3) {
            syncTrafficSlowdownMark(loc, TrafficSeverity.HEAVY, "Heavy traffic")
            if (now - lastTrafficFlowAlertTimeMs >= 60_000L) {
                lastTrafficFlowAlertTimeMs = now
                consecutiveSlowFixes = 0
                val msg = "Heavy traffic flow (${currentSpeedMph.roundToInt()} mph in ${limit.roundToInt()} mph zone)"
                alertEngine.triggerAlert(AlertType.TRAFFIC_FLOW, msg, playChime = false)
                speakInstruction("Heavy traffic ahead")
            }
        } else if (settingsManager.isLightTrafficAlertEnabled && consecutiveSlowFixes >= 4) {
            syncTrafficSlowdownMark(loc, TrafficSeverity.LIGHT, "Light traffic")
            if (now - lastLightTrafficAlertTimeMs >= 75_000L) {
                lastLightTrafficAlertTimeMs = now
                consecutiveSlowFixes = 0
                val msg = "Light traffic slowdown (${currentSpeedMph.roundToInt()} mph in ${limit.roundToInt()} mph zone)"
                alertEngine.triggerAlert(AlertType.LIGHT_TRAFFIC, msg, playChime = false)
            }
        }
    }

    private fun syncMapHazards() {
        val visibleHazards = if (settingsManager.isHazardAlertEnabled) nearbyHazards else emptyList()
        engine.updateMapHazards(visibleHazards)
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
                speakInstruction(step.instruction)
                if (isFinalStep && distanceToManeuver <= 25f) {
                    clearRoute()
                    return
                }
                currentStepIndex = (idx + 1).coerceAtMost(steps.lastIndex)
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
