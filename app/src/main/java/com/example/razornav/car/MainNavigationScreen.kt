package com.example.razornav.car

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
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
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Distance
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.razornav.alerts.AlertEngine
import com.example.razornav.alerts.AlertType
import com.example.razornav.alerts.SpeedAlertEngine
import com.example.razornav.data.SettingsManager
import com.example.razornav.map.CarMapEngine
import com.example.razornav.map.MapLibreCarMapEngine
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.HazardKind
import com.example.razornav.routing.NearbyHazard
import com.example.razornav.routing.OsrmRouteProvider
import com.example.razornav.routing.PhotonPlaceSearchProvider
import com.example.razornav.routing.PlaceCandidate
import com.example.razornav.routing.PlaceSearchProvider
import com.example.razornav.routing.RoadEnvironmentProvider
import com.example.razornav.routing.RoutePlan
import com.example.razornav.routing.RouteProvider
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@RequiresCarApi(7)
class MainNavigationScreen(carContext: CarContext) : Screen(carContext) {

    private val settingsManager = SettingsManager(carContext)
    private val mapEngine: CarMapEngine = MapLibreCarMapEngine(carContext.applicationContext)
    private val fusedLocationClient = LocationServices.getFusedLocationProviderClient(carContext)
    private val placeSearchProvider: PlaceSearchProvider = PhotonPlaceSearchProvider()
    private val routeProvider: RouteProvider = OsrmRouteProvider()
    private val roadEnvironmentProvider = RoadEnvironmentProvider()
    private val alertEngine: AlertEngine = SpeedAlertEngine(carContext, settingsManager)
    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val audioManager = carContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private var tts: TextToSpeech? = null
    private var ttsReady: Boolean = false

    private var lastLocation: Location? = null
    private var currentSpeedLimitMph: Double? = null
    private var lastKnownSpeedLimitMph: Double? = null
    private var lastKnownSpeedLimitTimeMs: Long = 0L
    private var nearbyHazards: List<NearbyHazard> = emptyList()
    private var activeRouteSignals: List<GeoPoint> = emptyList()
    private val alertedHazardTimestamps = mutableMapOf<String, Long>()
    private var lastTrafficAlertTimeMs: Long = 0L

    private var lastEnvironmentLookupPoint: GeoPoint? = null
    private var lastEnvironmentLookupTimeMs: Long = 0L

    private var activeDestination: PlaceCandidate? = null
    private var activeRouteWaypoints: List<GeoPoint> = emptyList()
    private var activeRoutePlan: RoutePlan? = null
    private var activeDestinationTitle: String? = null
    private var currentStepIndex: Int = 0
    private val spokenStepIndices = mutableSetOf<Int>()
    private var lastRerouteTimeMs: Long = 0L
    private var isRerouting: Boolean = false
    private var routeRequestGeneration: Long = 0L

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

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            lastLocation = loc
            val bearing = if (loc.hasBearing()) loc.bearing else null
            mapEngine.updateLocation(loc.latitude, loc.longitude, bearing)

            maybeRefreshRoadEnvironment(GeoPoint(loc.latitude, loc.longitude))

            val speedMph: Double? = if (loc.hasSpeed()) {
                (loc.speed * 2.236936).coerceAtLeast(0.0)
            } else {
                null
            }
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
                evaluateTrafficSlowdown(speedMph, effectiveLimit)
            }

            evaluateNearbyHazards(loc)
            if (activeRoutePlan != null) {
                checkOffRouteAndReroute(loc)
                evaluateTurnGuidance(loc)
                invalidate()
            }
        }
    }

    private val surfaceCallback = object : SurfaceCallback {
        override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
            mapEngine.attachSurface(surfaceContainer)
            mapEngine.setSpeedAlertThresholdMph(settingsManager.speedAlertThresholdMph)
            mapEngine.setDarkModeLightsEnabled(settingsManager.isDarkModeLightsEnabled)
            mapEngine.setDarkMode(settingsManager.isDarkMode)
            syncSavedMarkers()
            lastLocation?.let { loc ->
                val bearing = if (loc.hasBearing()) loc.bearing else null
                mapEngine.updateLocation(loc.latitude, loc.longitude, bearing)
                val speedMph: Double? = if (loc.hasSpeed()) {
                    (loc.speed * 2.236936).coerceAtLeast(0.0)
                } else {
                    null
                }
                mapEngine.updateSpeedTelemetry(
                    speedMph = speedMph,
                    speedLimitMph = resolveEffectiveSpeedLimitMph()
                )
            }
            if (activeRouteWaypoints.isNotEmpty()) {
                mapEngine.setRoute(activeRouteWaypoints)
                if (settingsManager.isTrafficSignalsEnabled && activeRouteSignals.isNotEmpty()) {
                    mapEngine.setTrafficSignals(activeRouteSignals)
                } else {
                    mapEngine.setTrafficSignals(emptyList())
                }
                mapEngine.recenter()
            } else {
                mapEngine.updateTripBanner(active = false)
            }
        }

        override fun onVisibleAreaChanged(visibleArea: Rect) {
            mapEngine.updateVisibleArea(visibleArea)
        }

        override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
            mapEngine.detachSurface()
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
            invalidate()
        }
    }

    init {
        initTts()

        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                carContext.getCarService(AppManager::class.java).setSurfaceCallback(surfaceCallback)
            }

            override fun onResume(owner: LifecycleOwner) {
                startLocationUpdates()
                mapEngine.setSpeedAlertThresholdMph(settingsManager.speedAlertThresholdMph)
                mapEngine.setDarkModeLightsEnabled(settingsManager.isDarkModeLightsEnabled)
                mapEngine.setDarkMode(settingsManager.isDarkMode)
                if (!settingsManager.isTrafficSignalsEnabled) {
                    mapEngine.setTrafficSignals(emptyList())
                } else if (activeRouteSignals.isNotEmpty()) {
                    mapEngine.setTrafficSignals(activeRouteSignals)
                }
                syncSavedMarkers()
                invalidate()
            }

            override fun onPause(owner: LifecycleOwner) {
                fusedLocationClient.removeLocationUpdates(locationCallback)
            }

            override fun onDestroy(owner: LifecycleOwner) {
                screenScope.cancel()
                alertEngine.release()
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

    private fun maybeRefreshRoadEnvironment(point: GeoPoint) {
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

        if (now - lastEnvironmentLookupTimeMs < 8_000L && movedMeters < 60.0) return
        lastEnvironmentLookupTimeMs = now
        lastEnvironmentLookupPoint = point

        screenScope.launch {
            val snapshot = roadEnvironmentProvider.fetchEnvironment(
                point = point,
                speedRadiusMeters = 55,
                hazardRadiusMeters = 240
            )
            snapshot.speedLimitMph?.let { fetchedLimit ->
                currentSpeedLimitMph = fetchedLimit
                lastKnownSpeedLimitMph = fetchedLimit
                lastKnownSpeedLimitTimeMs = System.currentTimeMillis()
                val speedMph: Double? = lastLocation?.let { loc ->
                    if (loc.hasSpeed()) (loc.speed * 2.236936).coerceAtLeast(0.0) else null
                }
                mapEngine.updateSpeedTelemetry(
                    speedMph = speedMph,
                    speedLimitMph = resolveEffectiveSpeedLimitMph()
                )
            }
            nearbyHazards = snapshot.hazards
            if (activeRoutePlan == null) {
                mapEngine.setTrafficSignals(
                    if (settingsManager.isTrafficSignalsEnabled) snapshot.trafficSignals else emptyList()
                )
            }
            lastLocation?.let { evaluateNearbyHazards(it) }
        }
    }

    private fun evaluateNearbyHazards(currentLoc: Location) {
        val now = System.currentTimeMillis()
        for (hazard in nearbyHazards) {
            val target = Location("").apply {
                latitude = hazard.location.latitude
                longitude = hazard.location.longitude
            }
            val dist = currentLoc.distanceTo(target).toDouble()

            when (hazard.type) {
                HazardKind.SCHOOL_ZONE -> {
                    if (!settingsManager.isSchoolZoneAlertEnabled || dist > 180.0) continue
                    val lastAlerted = alertedHazardTimestamps[hazard.id] ?: 0L
                    if (now - lastAlerted < 90_000L) continue
                    alertedHazardTimestamps[hazard.id] = now

                    val label = hazard.name?.let { "School zone: $it (${dist.roundToInt()}m)" }
                        ?: "School zone ahead (${dist.roundToInt()}m)"
                    alertEngine.triggerAlert(AlertType.SCHOOL_ZONE, label, playChime = true)
                    speakInstruction("School zone ahead")
                }

                HazardKind.RAILROAD_CROSSING -> {
                    if (!settingsManager.isRailroadAlertEnabled || dist > 200.0) continue
                    val lastAlerted = alertedHazardTimestamps[hazard.id] ?: 0L
                    if (now - lastAlerted < 90_000L) continue
                    alertedHazardTimestamps[hazard.id] = now

                    val label = hazard.name?.let { "Railroad crossing: $it (${dist.roundToInt()}m)" }
                        ?: "Railroad crossing ahead (${dist.roundToInt()}m)"
                    alertEngine.triggerAlert(AlertType.RAILROAD_CROSSING, label, playChime = true)
                    speakInstruction("Railroad crossing ahead")
                }
            }
        }
    }

    private fun evaluateTrafficSlowdown(currentSpeedMph: Double, effectiveLimit: Double?) {
        if (!settingsManager.isTrafficAlertEnabled) return
        val limit = effectiveLimit ?: return
        if (limit < 30.0) return

        val now = System.currentTimeMillis()
        if (now - lastTrafficAlertTimeMs < 60_000L) return

        val movingSlowInHigherZone = currentSpeedMph in 3.0..(limit * 0.45)
        if (movingSlowInHigherZone) {
            lastTrafficAlertTimeMs = now
            val msg = "Traffic slowdown ahead (${currentSpeedMph.roundToInt()} mph in ${limit.roundToInt()} mph zone)"
            alertEngine.triggerAlert(AlertType.TRAFFIC, msg, playChime = false)
            speakInstruction("Traffic slowdown ahead")
        }
    }

    private fun syncSavedMarkers() {
        mapEngine.setSavedPlaces(
            home = settingsManager.homeLocation,
            work = settingsManager.workLocation
        )
    }

    private fun checkOffRouteAndReroute(loc: Location) {
        val dest = activeDestination ?: return
        if (activeRouteWaypoints.size < 2 || isRerouting) return
        val now = System.currentTimeMillis()
        if (now - lastRerouteTimeMs < 12_000L) return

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

        if (minDistMeters > 65f) {
            lastRerouteTimeMs = now
            speakInstruction("Rerouting")
            routeToPlace(dest, isReroute = true)
        }
    }

    private fun evaluateTurnGuidance(loc: Location) {
        val plan = activeRoutePlan ?: return
        val steps = plan.steps
        if (steps.isEmpty()) return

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
                    clearActiveRoute()
                    return
                }
                currentStepIndex = (idx + 1).coerceAtMost(steps.lastIndex)
                break
            }
        }
    }

    private fun currentGeoPoint(): GeoPoint {
        val loc = lastLocation
        return if (loc != null) {
            GeoPoint(loc.latitude, loc.longitude)
        } else {
            GeoPoint(40.0379, -76.3055)
        }
    }

    private fun routeToPlace(candidate: PlaceCandidate, isReroute: Boolean = false) {
        if (!isReroute &&
            !candidate.title.equals("Home", ignoreCase = true) &&
            !candidate.title.equals("Work", ignoreCase = true)
        ) {
            settingsManager.recordRecentPlace(candidate)
        }

        activeDestination = candidate
        isRerouting = true
        val requestId = ++routeRequestGeneration
        val origin = currentGeoPoint()
        screenScope.launch {
            val result = withContext(Dispatchers.IO) {
                routeProvider.calculateRoute(origin, candidate.location)
            }
            if (requestId != routeRequestGeneration) return@launch
            isRerouting = false
            result.onSuccess { plan ->
                activeRoutePlan = plan
                activeDestinationTitle = candidate.title
                activeRouteWaypoints = plan.waypoints
                activeRouteSignals = emptyList()
                currentStepIndex = 0
                spokenStepIndices.clear()
                mapEngine.setRoute(plan.waypoints)
                mapEngine.setTrafficSignals(emptyList())
                mapEngine.recenter()

                if (settingsManager.isTrafficSignalsEnabled) {
                    launch {
                        val signals = roadEnvironmentProvider.fetchSignalsAlongRoute(plan.waypoints)
                        if (requestId != routeRequestGeneration || activeRoutePlan == null) return@launch
                        activeRouteSignals = signals
                        mapEngine.setTrafficSignals(
                            if (settingsManager.isTrafficSignalsEnabled) signals else emptyList()
                        )
                    }
                }

                if (!isReroute) {
                    plan.steps.firstOrNull()?.let { firstStep ->
                        spokenStepIndices.add(0)
                        speakInstruction(firstStep.instruction)
                    }
                }

                invalidate()
            }
        }
    }

    private fun clearActiveRoute() {
        routeRequestGeneration++
        isRerouting = false
        activeDestination = null
        activeRoutePlan = null
        activeDestinationTitle = null
        activeRouteWaypoints = emptyList()
        activeRouteSignals = emptyList()
        currentStepIndex = 0
        spokenStepIndices.clear()
        tts?.stop()
        abandonNavAudioFocus()
        mapEngine.updateTripBanner(active = false)
        mapEngine.clearRoute()
        mapEngine.recenter()
        invalidate()
    }

    private fun buildCarDistance(meters: Double): Distance {
        val miles = meters / 1609.344
        return if (miles < 0.1) {
            val feet = (meters * 3.28084).roundToInt().coerceAtLeast(10)
            Distance.create(feet.toDouble(), Distance.UNIT_FEET)
        } else {
            Distance.create(miles, Distance.UNIT_MILES)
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

    private fun createTurnArrowBitmap(maneuverType: Int): Bitmap {
        val size = 96
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 11f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        val cx = size / 2f
        val cy = size / 2f
        val path = Path()

        when (maneuverType) {
            Maneuver.TYPE_TURN_NORMAL_LEFT,
            Maneuver.TYPE_TURN_SHARP_LEFT,
            Maneuver.TYPE_TURN_SLIGHT_LEFT -> {
                path.moveTo(cx + 16f, cy + 26f)
                path.lineTo(cx + 16f, cy - 6f)
                path.lineTo(cx - 22f, cy - 6f)
                canvas.drawPath(path, paint)
                canvas.drawLine(cx - 22f, cy - 6f, cx - 10f, cy - 18f, paint)
                canvas.drawLine(cx - 22f, cy - 6f, cx - 10f, cy + 6f, paint)
            }

            Maneuver.TYPE_U_TURN_LEFT -> {
                path.moveTo(cx + 18f, cy + 26f)
                path.lineTo(cx + 18f, cy - 8f)
                path.quadTo(cx + 18f, cy - 26f, cx, cy - 26f)
                path.quadTo(cx - 18f, cy - 26f, cx - 18f, cy - 8f)
                path.lineTo(cx - 18f, cy + 16f)
                canvas.drawPath(path, paint)
                canvas.drawLine(cx - 18f, cy + 16f, cx - 28f, cy + 4f, paint)
                canvas.drawLine(cx - 18f, cy + 16f, cx - 8f, cy + 4f, paint)
            }

            Maneuver.TYPE_TURN_NORMAL_RIGHT,
            Maneuver.TYPE_TURN_SHARP_RIGHT,
            Maneuver.TYPE_TURN_SLIGHT_RIGHT,
            Maneuver.TYPE_OFF_RAMP_NORMAL_RIGHT -> {
                path.moveTo(cx - 16f, cy + 26f)
                path.lineTo(cx - 16f, cy - 6f)
                path.lineTo(cx + 22f, cy - 6f)
                canvas.drawPath(path, paint)
                canvas.drawLine(cx + 22f, cy - 6f, cx + 10f, cy - 18f, paint)
                canvas.drawLine(cx + 22f, cy - 6f, cx + 10f, cy + 6f, paint)
            }

            Maneuver.TYPE_DESTINATION -> {
                canvas.drawCircle(cx, cy - 8f, 16f, paint)
                canvas.drawLine(cx, cy + 8f, cx, cy + 28f, paint)
            }

            else -> {
                path.moveTo(cx, cy + 26f)
                path.lineTo(cx, cy - 24f)
                canvas.drawPath(path, paint)
                canvas.drawLine(cx, cy - 24f, cx - 14f, cy - 10f, paint)
                canvas.drawLine(cx, cy - 24f, cx + 14f, cy - 10f, paint)
            }
        }
        return bitmap
    }

    private fun createCloseRouteBitmap(): Bitmap {
        val size = 64
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 7f
            strokeCap = Paint.Cap.ROUND
        }
        val pad = 18f
        canvas.drawLine(pad, pad, size - pad, size - pad, paint)
        canvas.drawLine(size - pad, pad, pad, size - pad, paint)
        return bitmap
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

    private fun buildManeuverIcon(maneuverType: Int): CarIcon =
        CarIcon.Builder(IconCompat.createWithBitmap(createTurnArrowBitmap(maneuverType))).build()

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
        } catch (_: Exception) {
        }
    }

    override fun onGetTemplate(): Template {
        val currentPlan = activeRoutePlan
        val actionStripBuilder = ActionStrip.Builder()

        if (currentPlan != null) {
            val stopRouteAction = Action.Builder()
                .setIcon(
                    CarIcon.Builder(IconCompat.createWithBitmap(createCloseRouteBitmap()))
                        .setTint(CarColor.RED)
                        .build()
                )
                .setOnClickListener {
                    clearActiveRoute()
                }
                .build()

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

            actionStripBuilder
                .addAction(stopRouteAction)
                .addAction(muteToggleAction)
        } else {
            val searchAction = Action.Builder()
                .setTitle("Search")
                .setOnClickListener {
                    screenManager.push(
                        PlaceSearchScreen(
                            carContext = carContext,
                            nearProvider = { currentGeoPoint() },
                            searchProvider = placeSearchProvider,
                            onPlaceSelected = { candidate ->
                                routeToPlace(candidate)
                            }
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
                                routeToPlace(candidate)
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
                            onThemeChanged = { isDark ->
                                mapEngine.setDarkMode(isDark)
                            },
                            onDarkLightsChanged = { enabled ->
                                mapEngine.setDarkModeLightsEnabled(enabled)
                            },
                            onSpeedAlertSettingsChanged = {
                                mapEngine.setSpeedAlertThresholdMph(settingsManager.speedAlertThresholdMph)
                                alertEngine.resetCooldowns()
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
                val targetLoc = Location("").apply {
                    latitude = activeStep.maneuverLocation.latitude
                    longitude = activeStep.maneuverLocation.longitude
                }
                loc.distanceTo(targetLoc).toDouble().coerceAtLeast(5.0)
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

            val stepDistance = buildCarDistance(stepMeters)
            val remainingSummary = formatRemainingSummary(totalRemainingMeters, remainingSeconds)

            mapEngine.updateTripBanner(
                active = true,
                etaText = formatEtaClock(remainingSeconds),
                summaryText = remainingSummary,
                destinationText = activeDestinationTitle
            )

            val rawStepText = activeStep?.instruction
                ?: "Head to ${activeDestinationTitle ?: "Destination"}"
            val currentManeuverType = resolveManeuverType(rawStepText, isLastStep)
            val maneuver = Maneuver.Builder(currentManeuverType)
                .setIcon(buildManeuverIcon(currentManeuverType))
                .build()

            val currentStep = Step.Builder(rawStepText)
                .setManeuver(maneuver)
                .build()

            val routingInfoBuilder = RoutingInfo.Builder()
                .setCurrentStep(currentStep, stepDistance)

            val nextStep = currentPlan.steps.getOrNull(currentStepIndex + 1)
            if (nextStep != null) {
                val nextManeuverType = resolveManeuverType(
                    nextStep.instruction,
                    currentStepIndex + 1 >= currentPlan.steps.lastIndex
                )
                val nextManeuver = Maneuver.Builder(nextManeuverType)
                    .setIcon(buildManeuverIcon(nextManeuverType))
                    .build()
                routingInfoBuilder.setNextStep(
                    Step.Builder(nextStep.instruction)
                        .setManeuver(nextManeuver)
                        .build()
                )
            }

            templateBuilder.setNavigationInfo(routingInfoBuilder.build())
        } else {
            mapEngine.updateTripBanner(active = false)
        }

        return templateBuilder.build()
    }
}