package com.example.razornav.phone

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.location.Location
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.razornav.data.SettingsManager
import com.example.razornav.map.MapLibreCarMapEngine
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.ValhallaRouteProvider
import com.example.razornav.routing.PlaceCandidate
import com.example.razornav.routing.RoutePlan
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

/**
 * Phone map and navigation screen. It uses the same map engine and the same
 * shared settings as the Android Auto screen. The map view is added directly
 * to this activity, so the phone draws on its own display. This file stays
 * separate from the Android Auto screens.
 */
class PhoneNavigationActivity : ComponentActivity() {

    private lateinit var settingsManager: SettingsManager
    private lateinit var engine: MapLibreCarMapEngine
    private lateinit var controller: PhoneNavigationController
    private lateinit var mapContainer: FrameLayout
    private lateinit var sheetLayer: PhonePassThroughFrameLayout
    private lateinit var idleChrome: PhoneIdleChrome
    private lateinit var hud: PhoneNavigationHud
    private lateinit var cameraCard: CameraCard
    private lateinit var speedReadout: PhoneIdleSpeedReadout
    private lateinit var speedReadoutHost: FrameLayout
    private lateinit var streetBanner: PhoneStreetBanner
    private lateinit var previewChromeHost: FrameLayout

    private var mapAttached: Boolean = false
    private var lastMapWidth: Int = 0
    private var lastMapHeight: Int = 0
    private var isMap3D: Boolean = true
    private var lastHudState: PhoneHudState? = null

    private val reverseGeocoder = PhoneReverseGeocoder()
    private val nearbyPlaceLookup = NearbyPlaceLookup()
    private val previewScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val previewRouteProvider = ValhallaRouteProvider()

    private var placeSheetToken: Int = 0
    private var reverseJob: Job? = null
    private var nearbyJob: Job? = null
    private var activePinCandidate: PlaceCandidate? = null

    private var previewJob: Job? = null
    private var previewDestination: PlaceCandidate? = null
    private var previewRawPlans: List<RoutePlan> = emptyList()
    private var previewOptions: List<PhoneRouteOption> = emptyList()
    private var previewSelectedIndex: Int = 0
    private var previewStops: List<PlaceCandidate> = emptyList()
    private var previewTopInsetPx: Int = 0
    private var previewBottomInsetPx: Int = 0
    private var previewTravelMode: String = "Drive"
    private var previewAvoidHighways: Boolean = false
    private var previewAvoidTolls: Boolean = false
    private var previewLoading: Boolean = false
    private var previewError: String? = null
    private var previewReverseEndpoints: Boolean = false
    private var pendingIntentDestination: PlaceCandidate? = null
    private val previewModes = listOf("Drive", "Bike", "Walk")
    private val maxPreviewStops = 3

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        controller.start()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    private val settingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { }

    private val searchLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            handleSearchResult(result.data)
        }
    }

    private val stopPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            handleStopPickerResult(result.data)
        }
    }

    private val mapLayoutListener = View.OnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
        val width = right - left
        val height = bottom - top
        if (width <= 0 || height <= 0) return@OnLayoutChangeListener
        if (!mapAttached || width != lastMapWidth || height != lastMapHeight) {
            attachMap(width, height)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        settingsManager = SettingsManager(applicationContext)
        isMap3D = settingsManager.isPhoneMap3DEnabled
        engine = MapLibreCarMapEngine(
            context = applicationContext,
            styleUrl = MapLibreCarMapEngine.DARK_OSM_STYLE_URL
        )
        engine.setCameraViewMode(
            if (isMap3D) {
                MapLibreCarMapEngine.CameraViewMode.MODE_3D
            } else {
                MapLibreCarMapEngine.CameraViewMode.MODE_2D
            }
        )
        engine.setPhoneThemeEnabled(true)
        engine.setPhoneMapOverlaysVisible(false)
        engine.setPhoneCloseUpEnabled(true)
        controller = PhoneNavigationController(applicationContext, engine)
        engine.setMapTouchListener(mapTouchListener)
        controller.onNavigationStateChanged = { active ->
            applyNavigationMode(active)
        }
        controller.onHudStateChanged = { state ->
            lastHudState = state
            speedReadout.render(state)
            if (state.navigating) {
                hud.render(state)
                applyNavigationMode(true)
            } else {
                applyNavigationMode(false)
            }
        }
        controller.onSpeedCameraAlert = { event ->
            if (event == null) {
                cameraCard.hide()
            } else {
                cameraCard.show(event.camera, event.distanceMeters, event.combinedCallout)
            }
        }

        val dp = { value: Int -> PhoneUi.dp(this, value) }
        val root = FrameLayout(this).apply {
            setBackgroundColor(PhoneUi.COLOR_BG.toColorInt())
        }

        mapContainer = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        root.addView(
            mapContainer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        idleChrome = PhoneIdleChrome(
            this,
            object : PhoneIdleChrome.Callbacks {
                override fun onSearchClicked() = openSearch(showSaved = false)
                override fun onSettingsClicked() = openSettings()
                override fun onLocateClicked() = engine.recenter()
                override fun onParkedClicked() = showParkedSheet()
                override fun onWalkBackClicked() = startWalkBack()
                override fun onMapModeToggled() = toggleMapMode()
            }
        )
        root.addView(
            idleChrome.view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        controller.onParkedCarStateChanged = { pin ->
            idleChrome.setParkedCarAvailable(pin != null)
        }

        streetBanner = PhoneStreetBanner(this)
        root.addView(
            streetBanner.view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        engine.setPhonePuckBitmapProvider { PhonePuckRenderer.createPuckBitmap() }
        engine.setPhoneRouteArrowBitmapProvider { PhoneRouteArrowRenderer.createArrowBitmap() }
        engine.setPhoneStreetListener { street -> streetBanner.updateStreet(street) }
        engine.setPhonePuckAnchorListener { x, y -> streetBanner.placeAt(x, y) }

        speedReadout = PhoneIdleSpeedReadout(this)
        speedReadoutHost = PhonePassThroughFrameLayout(this)
        speedReadoutHost.addView(
            speedReadout.view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.START
            ).apply {
                leftMargin = dp(12)
                bottomMargin = dp(18)
            }
        )
        root.addView(
            speedReadoutHost,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        hud = PhoneNavigationHud(
            this,
            onCancel = { controller.clearRoute() },
            onCompass = { engine.snapNorthUp() },
            onRecenter = { engine.recenter() },
            onMapModeToggled = { toggleMapMode() }
        )
        hud.setMapMode(isMap3D)
        root.addView(
            hud.view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        cameraCard = CameraCard(this)
        val cameraCardHost = PhonePassThroughFrameLayout(this)
        cameraCardHost.addView(
            cameraCard.view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                leftMargin = dp(16)
                rightMargin = dp(16)
                bottomMargin = dp(148)
            }
        )
        root.addView(
            cameraCardHost,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        previewChromeHost = PhonePassThroughFrameLayout(this).apply {
            visibility = View.GONE
        }
        root.addView(
            previewChromeHost,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        sheetLayer = PhonePassThroughFrameLayout(this)
        root.addView(
            sheetLayer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(root)
        mapContainer.addOnLayoutChangeListener(mapLayoutListener)

        applyInsets(idleChrome.view)
        applyInsets(speedReadoutHost)
        applyInsets(hud.view)
        applyInsets(previewChromeHost)
        applyInsets(sheetLayer)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    previewDestination != null -> closePreviewOverMap()
                    sheetLayer.childCount > 0 -> dismissSheet()
                    else -> finish()
                }
            }
        })

        idleChrome.setMapMode(isMap3D)
        parseDestinationIntent(intent)
        requestLocationPermissionsIfNeeded()
        requestNotificationPermissionIfNeeded()
        launchPendingDestination()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        parseDestinationIntent(intent)
        launchPendingDestination()
    }

    private fun parseDestinationIntent(intent: Intent?) {
        if (intent == null) return
        val lat = intent.getDoubleExtra(EXTRA_DEST_LAT, Double.NaN)
        val lon = intent.getDoubleExtra(EXTRA_DEST_LON, Double.NaN)
        if (lat.isNaN() || lon.isNaN()) return
        val title = intent.getStringExtra(EXTRA_DEST_TITLE)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "Destination"
        pendingIntentDestination = PlaceCandidate(
            id = "intent:$lat,$lon",
            title = title,
            subtitle = "",
            location = GeoPoint(lat, lon)
        )
    }

    private fun launchPendingDestination() {
        val destination = pendingIntentDestination ?: return
        pendingIntentDestination = null
        controller.routeToPlaceWhenLocationReady(destination)
    }

    private fun applyInsets(view: View) {
        ViewCompat.setOnApplyWindowInsetsListener(view) { target, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            target.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    private fun toggleMapMode() {
        isMap3D = !isMap3D
        settingsManager.isPhoneMap3DEnabled = isMap3D
        engine.setCameraViewMode(
            if (isMap3D) {
                MapLibreCarMapEngine.CameraViewMode.MODE_3D
            } else {
                MapLibreCarMapEngine.CameraViewMode.MODE_2D
            }
        )
        idleChrome.setMapMode(isMap3D)
        hud.setMapMode(isMap3D)
    }

    private fun applyNavigationMode(active: Boolean) {
        if (active) {
            idleChrome.view.visibility = View.GONE
            speedReadoutHost.visibility = View.GONE
            previewChromeHost.visibility = View.GONE
            hud.view.visibility = View.VISIBLE
            streetBanner.setBottomReservePx(PhoneUi.dp(this, 104))
            dismissSheet()
            val state = lastHudState
            if (state == null || !state.navigating) {
                hud.render(
                    PhoneHudState(
                        navigating = true,
                        maneuverInstruction = "Starting route...",
                        speedMph = state?.speedMph ?: 0,
                        speedLimitMph = state?.speedLimitMph
                    )
                )
            } else {
                hud.render(state)
            }
        } else {
            if (previewDestination != null) {
                idleChrome.view.visibility = View.GONE
                previewChromeHost.visibility = View.VISIBLE
            } else {
                idleChrome.view.visibility = View.VISIBLE
                previewChromeHost.visibility = View.GONE
            }
            speedReadoutHost.visibility = View.VISIBLE
            hud.view.visibility = View.GONE
            streetBanner.setBottomReservePx(PhoneUi.dp(this, 10))
        }
    }

    private fun showBottomSheet(sheet: View, trackPreviewInset: Boolean = false) {
        sheetLayer.removeAllViews()
        if (trackPreviewInset) {
            sheet.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                val layerHeight = sheetLayer.height
                if (layerHeight > 0 && view.height > 0) {
                    val measuredInset = (layerHeight - view.top).coerceAtLeast(0)
                    if (measuredInset > 0 && measuredInset != previewBottomInsetPx) {
                        previewBottomInsetPx = measuredInset
                        if (previewDestination != null) refitPreviewCameraForInsets()
                    }
                }
            }
        }
        sheetLayer.addView(
            sheet,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )
    }

    private fun dismissSheet() {
        sheetLayer.removeAllViews()
        placeSheetToken++
        reverseJob?.cancel()
        nearbyJob?.cancel()
        activePinCandidate = null
        engine.clearPhoneDroppedPin()
    }

    private fun showPlaceSheet(
        candidate: PlaceCandidate,
        category: String? = null,
        metadata: Map<String, String> = emptyMap(),
        token: Int = placeSheetToken
    ) {
        activePinCandidate = candidate
        val sheet = PlaceDetailsSheet(this, settingsManager).build(
            candidate = candidate,
            onDirections = {
                dismissSheet()
                openPreviewOverMap(candidate)
            },
            onClose = { dismissSheet() },
            onGo = {
                dismissSheet()
                controller.routeToPlace(candidate)
            },
            category = category,
            metadata = metadata
        )
        showBottomSheet(sheet)
        if (token < 0) return
    }

    private fun handleMapTap(x: Float, y: Float) {
        val tapPoint = engine.screenToGeoPoint(x, y) ?: return
        val touchRadiusPx = PhoneUi.dp(this, 22).toFloat()
        val poi = engine.queryPhonePoi(tapPoint, touchRadiusPx)
        val token = ++placeSheetToken
        reverseJob?.cancel()
        nearbyJob?.cancel()
        val fallbackCandidate: PlaceCandidate
        val fallbackCategory: String?
        val fallbackMetadata: Map<String, String>
        val fallbackPinPoint: GeoPoint
        if (poi != null) {
            val pinPoint = poi.location ?: tapPoint
            val title = poi.name.ifBlank { poi.category.ifBlank { "Place" } }
            val candidate = PlaceCandidate(
                id = "poi_${poi.layerId}_${poi.name}_${pinPoint.latitude},${pinPoint.longitude}",
                title = title,
                subtitle = poi.subtitle,
                location = pinPoint
            )
            engine.showPhoneDroppedPin(pinPoint)
            val category = poi.category.ifBlank { null }
            showPlaceSheet(candidate, category = category, metadata = poi.details, token = token)
            fallbackCandidate = candidate
            fallbackCategory = category
            fallbackMetadata = poi.details
            fallbackPinPoint = pinPoint
        } else {
            val coords = PhoneUi.formatCoords(tapPoint.latitude, tapPoint.longitude)
            val candidate = PlaceCandidate(
                id = "pin_${tapPoint.latitude}_${tapPoint.longitude}",
                title = "Dropped pin",
                subtitle = coords,
                location = tapPoint
            )
            engine.showPhoneDroppedPin(tapPoint)
            showPlaceSheet(candidate, token = token)
            fallbackCandidate = candidate
            fallbackCategory = null
            fallbackMetadata = emptyMap()
            fallbackPinPoint = tapPoint
        }
        // Overpass runs once per explicit tap or long press, never while driving.
        nearbyJob = previewScope.launch {
            val nearby = nearbyPlaceLookup.lookup(tapPoint)
            if (token != placeSheetToken) return@launch
            if (nearby != null) {
                engine.showPhoneDroppedPin(tapPoint)
                showPlaceSheet(
                    candidate = nearby.candidate.copy(location = tapPoint),
                    category = nearby.category,
                    metadata = nearby.metadata,
                    token = token
                )
                return@launch
            }
            if (poi != null) {
                val needsAddress = fallbackCandidate.subtitle.isBlank() ||
                    fallbackMetadata.keys.none { key ->
                        key == "Street" || key == "House number" ||
                            key == "City" || key == "State"
                    }
                if (needsAddress) {
                    enrichWithReverseGeocode(
                        fallbackCandidate,
                        fallbackCategory,
                        fallbackMetadata,
                        fallbackPinPoint,
                        token
                    )
                }
            } else {
                enrichDroppedPin(fallbackCandidate, tapPoint, token)
            }
        }
    }

    private fun enrichWithReverseGeocode(
        candidate: PlaceCandidate,
        category: String?,
        metadata: Map<String, String>,
        point: GeoPoint,
        token: Int
    ) {
        reverseJob = previewScope.launch {
            val reverse = reverseGeocoder.reverse(point) ?: return@launch
            if (token != placeSheetToken) return@launch
            val merged = candidate.copy(
                subtitle = candidate.subtitle.ifBlank { reverse.subtitle }
            )
            val mergedDetails = LinkedHashMap<String, String>()
            mergedDetails.putAll(metadata)
            if (reverse.subtitle.isNotBlank() &&
                reverse.subtitle != merged.subtitle &&
                !mergedDetails.values.contains(reverse.subtitle)
            ) {
                mergedDetails["Address"] = reverse.subtitle
            }
            showPlaceSheet(merged, category = category, metadata = mergedDetails, token = token)
        }
    }

    private fun enrichDroppedPin(
        candidate: PlaceCandidate,
        point: GeoPoint,
        token: Int
    ) {
        reverseJob = previewScope.launch {
            val reverse = reverseGeocoder.reverse(point) ?: return@launch
            if (token != placeSheetToken) return@launch
            if (reverse.subtitle.isBlank()) return@launch
            val merged = candidate.copy(subtitle = reverse.subtitle)
            val metadata = LinkedHashMap<String, String>()
            metadata["Address"] = reverse.subtitle
            showPlaceSheet(merged, metadata = metadata, token = token)
        }
    }

    private fun showSearchSelectedPlaceOnMap(candidate: PlaceCandidate) {
        previewJob?.cancel()
        dismissSheet()
        val token = ++placeSheetToken
        engine.showPhoneDroppedPin(candidate.location)
        engine.centerPhoneMapOn(candidate.location)
        showPlaceSheet(candidate, token = token)
        nearbyJob = previewScope.launch {
            val nearby = nearbyPlaceLookup.lookup(candidate.location)
            if (token != placeSheetToken) return@launch
            if (nearby != null && namesMatch(candidate.title, nearby.candidate.title)) {
                val merged = nearby.candidate.copy(
                    title = candidate.title.ifBlank { nearby.candidate.title },
                    subtitle = nearby.candidate.subtitle.ifBlank { candidate.subtitle },
                    location = candidate.location
                )
                showPlaceSheet(
                    candidate = merged,
                    category = nearby.category,
                    metadata = nearby.metadata,
                    token = token
                )
            } else if (candidate.subtitle.isBlank()) {
                enrichDroppedPin(candidate, candidate.location, token)
            }
        }
    }

    private fun namesMatch(first: String, second: String): Boolean {
        val a = first.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")
        val b = second.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")
        return a.isNotBlank() && b.isNotBlank() && (a == b || a.contains(b) || b.contains(a))
    }

    private fun startWalkBack() {
        val parked = settingsManager.parkedLocation ?: return
        openPreviewOverMap(parked, travelMode = "Walk")
    }

    private fun openPreviewOverMap(candidate: PlaceCandidate, travelMode: String = "Drive") {
        dismissSheet()
        previewJob?.cancel()
        previewDestination = candidate
        previewOptions = emptyList()
        previewRawPlans = emptyList()
        previewSelectedIndex = 0
        previewStops = emptyList()
        previewTopInsetPx = 0
        previewBottomInsetPx = 0
        previewTravelMode = travelMode
        previewAvoidHighways = settingsManager.avoidHighwaysEnabled
        previewAvoidTolls = settingsManager.avoidTollsEnabled
        previewReverseEndpoints = false
        previewError = null
        previewLoading = true
        idleChrome.view.visibility = View.GONE
        speedReadoutHost.visibility = View.VISIBLE
        hud.view.visibility = View.GONE
        previewChromeHost.visibility = View.VISIBLE
        renderPreviewSheet()
        requestPreview(candidate)
    }

    private fun closePreviewOverMap() {
        previewJob?.cancel()
        previewJob = null
        previewDestination = null
        previewOptions = emptyList()
        previewRawPlans = emptyList()
        previewSelectedIndex = 0
        previewStops = emptyList()
        previewTopInsetPx = 0
        previewBottomInsetPx = 0
        previewLoading = false
        previewError = null
        previewReverseEndpoints = false
        previewChromeHost.visibility = View.GONE
        previewChromeHost.removeAllViews()
        engine.clearPhoneRoutePreview(resetCamera = true)
        dismissSheet()
        if (lastHudState?.navigating == true) {
            hud.view.visibility = View.VISIBLE
            idleChrome.view.visibility = View.GONE
            speedReadoutHost.visibility = View.GONE
            streetBanner.setBottomReservePx(PhoneUi.dp(this, 104))
        } else {
            idleChrome.view.visibility = View.VISIBLE
            hud.view.visibility = View.GONE
            speedReadoutHost.visibility = View.VISIBLE
            streetBanner.setBottomReservePx(PhoneUi.dp(this, 10))
        }
    }

    private fun requestPreview(candidate: PlaceCandidate) {
        previewLoading = true
        previewError = null
        previewJob?.cancel()
        renderPreviewSheet()
        val currentPoint = controller.currentGeoPoint()
        val origin = if (previewReverseEndpoints) candidate.location else currentPoint
        val destinationPoint = if (previewReverseEndpoints) currentPoint else candidate.location
        val stopPoints = if (previewReverseEndpoints) {
            previewStops.map { it.location }.reversed()
        } else {
            previewStops.map { it.location }
        }
        val avoidHighways = settingsManager.avoidHighwaysEnabled
        val avoidTolls = settingsManager.avoidTollsEnabled
        previewJob = previewScope.launch {
            val result = withContext(Dispatchers.IO) {
                previewRouteProvider.calculateRoutePlans(
                    origin = origin,
                    destination = destinationPoint,
                    alternatives = true,
                    avoidTolls = avoidTolls,
                    avoidHighways = avoidHighways,
                    travelMode = previewTravelMode,
                    stops = stopPoints
                )
            }
            if (previewDestination !== candidate) return@launch
            result.onSuccess { plans ->
                val fullPlans = plans.filter { plan ->
                    plan.waypoints.size >= 2 &&
                        plan.steps.isNotEmpty() &&
                        plan.distanceMeters > 0.0 &&
                        plan.durationSeconds > 0.0
                }
                if (fullPlans.isEmpty()) {
                    previewRawPlans = emptyList()
                    previewOptions = emptyList()
                    previewError = "No route found"
                    engine.clearPhoneRoutePreview(resetCamera = false)
                } else {
                    previewRawPlans = fullPlans
                    previewError = null
                    previewSelectedIndex = 0
                    rebuildPreviewOptions()
                    applyPreviewRouteToMap()
                }
            }.onFailure { err ->
                previewRawPlans = emptyList()
                previewOptions = emptyList()
                previewError = err.message ?: "Could not load route"
                engine.clearPhoneRoutePreview(resetCamera = false)
            }
            previewLoading = false
            renderPreviewSheet()
        }
    }

    private fun rebuildPreviewOptions() {
        previewOptions = previewRawPlans.mapIndexed { index, plan -> planToOption(plan, index) }
        if (previewSelectedIndex >= previewOptions.size) previewSelectedIndex = 0
    }

    private fun planToOption(plan: RoutePlan, index: Int): PhoneRouteOption {
        val seconds = plan.durationSeconds
        val minutes = max(1, (seconds / 60.0).roundToInt())
        val durationText = formatDurationText(minutes)
        val etaText = formatEtaClock(seconds)
        val distanceText = formatDistanceText(plan.distanceMeters)
        val title = when {
            index > 0 -> "Alternate route ${index + 1}"
            previewStops.isNotEmpty() -> "Route with stops"
            previewTravelMode == "Bike" -> "Bike route"
            previewTravelMode == "Walk" -> "Walking route"
            else -> "Fastest route"
        }
        return PhoneRouteOption(
            title = title,
            etaText = etaText,
            distanceText = distanceText,
            waypoints = plan.waypoints,
            durationText = durationText,
            steps = plan.steps,
            durationSeconds = seconds
        )
    }

    private fun applyPreviewRouteToMap(fitCamera: Boolean = true) {
        val routes = previewOptions.map { option -> option.waypoints }
        if (routes.getOrNull(previewSelectedIndex)?.size ?: 0 < 2) return
        engine.showPhoneRoutePreviewRoutes(
            routes = routes,
            selectedIndex = previewSelectedIndex,
            fitCamera = fitCamera,
            topInsetPx = previewTopInsetPx,
            bottomInsetPx = previewBottomInsetPx
        )
    }

    private fun refitPreviewCameraForInsets() {
        if (previewDestination == null) return
        if (previewOptions.isEmpty() || previewRawPlans.isEmpty()) return
        applyPreviewRouteToMap(fitCamera = true)
    }

    private fun renderPreviewChrome(destination: PlaceCandidate) {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        previewChromeHost.removeAllViews()
        val destTitle = destination.title.ifBlank { "Destination" }
        val destSubtitle = destination.subtitle.ifBlank {
            PhoneUi.formatCoords(
                destination.location.latitude,
                destination.location.longitude
            )
        }
        val originTitle = if (previewReverseEndpoints) destTitle else "Your location"
        val originSubtitle = if (previewReverseEndpoints) destSubtitle else "Current location"
        val destinationTitle = if (previewReverseEndpoints) "Your location" else destTitle
        val destinationSubtitle = if (previewReverseEndpoints) "Current location" else destSubtitle
        val orderedStops = if (previewReverseEndpoints) previewStops.reversed() else previewStops
        val stopItems = orderedStops.map { stop ->
            RoutePreviewSheet.StopItem(
                title = stop.title.ifBlank { "Stop" },
                subtitle = stop.subtitle.ifBlank {
                    PhoneUi.formatCoords(stop.location.latitude, stop.location.longitude)
                }
            )
        }
        val topCard = RoutePreviewSheet(this).buildTopCard(
            originTitle = originTitle,
            originSubtitle = originSubtitle,
            destinationTitle = destinationTitle,
            destinationSubtitle = destinationSubtitle,
            onBack = { closePreviewOverMap() },
            onSwap = {
                previewReverseEndpoints = !previewReverseEndpoints
                renderPreviewChrome(destination)
                requestPreview(destination)
            },
            onOverflow = { anchor -> showPreviewOverflow(anchor) },
            stops = stopItems
        )
        topCard.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            val measuredInset = view.bottom
            if (measuredInset > 0 && measuredInset != previewTopInsetPx) {
                previewTopInsetPx = measuredInset
                if (previewDestination != null) refitPreviewCameraForInsets()
            }
        }
        previewChromeHost.addView(
            topCard,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            ).apply {
                leftMargin = dp(10)
                rightMargin = dp(10)
                topMargin = dp(8)
            }
        )
    }

    private fun showPreviewOverflow(anchor: View) {
        val destination = previewDestination ?: return
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Avoid highways").apply {
            isCheckable = true
            isChecked = settingsManager.avoidHighwaysEnabled
        }
        popup.menu.add(0, 2, 1, "Avoid tolls").apply {
            isCheckable = true
            isChecked = settingsManager.avoidTollsEnabled
        }
        popup.menu.add(0, 3, 2, "Clear preview")
        if (previewStops.isNotEmpty()) {
            popup.menu.add(0, 4, 3, "Clear stops")
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    previewAvoidHighways = !settingsManager.avoidHighwaysEnabled
                    settingsManager.avoidHighwaysEnabled = previewAvoidHighways
                    requestPreview(destination)
                    true
                }
                2 -> {
                    previewAvoidTolls = !settingsManager.avoidTollsEnabled
                    settingsManager.avoidTollsEnabled = previewAvoidTolls
                    requestPreview(destination)
                    true
                }
                3 -> {
                    closePreviewOverMap()
                    true
                }
                4 -> {
                    previewStops = emptyList()
                    previewOptions = emptyList()
                    previewRawPlans = emptyList()
                    previewSelectedIndex = 0
                    requestPreview(destination)
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun renderPreviewSheet() {
        val destination = previewDestination ?: return
        renderPreviewChrome(destination)
        val sheet = RoutePreviewSheet(this).buildBottomSheet(
            modes = previewModes.map { mode ->
                RoutePreviewSheet.ModeItem(
                    label = if (mode == "Bike") "Cycle" else mode,
                    value = mode
                )
            },
            selectedMode = previewTravelMode,
            options = previewOptions,
            selectedIndex = previewSelectedIndex,
            loading = previewLoading,
            error = previewError,
            onModeSelected = { mode ->
                if (previewTravelMode != mode) {
                    previewTravelMode = mode
                    previewOptions = emptyList()
                    previewRawPlans = emptyList()
                    previewSelectedIndex = 0
                    requestPreview(destination)
                }
            },
            onSelectRoute = { index ->
                if (previewSelectedIndex != index && index in previewOptions.indices) {
                    previewSelectedIndex = index
                    applyPreviewRouteToMap(fitCamera = true)
                    renderPreviewSheet()
                }
            },
            onClose = { closePreviewOverMap() },
            onStart = { startPreviewRoute() },
            onAddStops = { openStopPicker() }
        )
        showBottomSheet(sheet, trackPreviewInset = true)
    }

    private fun openStopPicker() {
        if (previewDestination == null) return
        if (previewStops.size >= maxPreviewStops) {
            Toast.makeText(
                this,
                "Maximum $maxPreviewStops stops",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        val origin = controller.currentGeoPoint()
        stopPickerLauncher.launch(
            Intent(this, PhoneSearchActivity::class.java)
                .putExtra(PhoneSearchActivity.EXTRA_ORIGIN_LAT, origin.latitude)
                .putExtra(PhoneSearchActivity.EXTRA_ORIGIN_LON, origin.longitude)
                .putExtra(PhoneSearchActivity.EXTRA_STOP_PICKER, true)
        )
    }

    private fun handleStopPickerResult(data: Intent?) {
        val destination = previewDestination ?: return
        if (data == null || !data.getBooleanExtra(PhoneSearchActivity.EXTRA_STOP_PICKER, false)) {
            return
        }
        val title = data.getStringExtra(PhoneSearchActivity.EXTRA_TITLE) ?: return
        val subtitle = data.getStringExtra(PhoneSearchActivity.EXTRA_SUBTITLE).orEmpty()
        val lat = data.getDoubleExtra(PhoneSearchActivity.EXTRA_LAT, Double.NaN)
        val lon = data.getDoubleExtra(PhoneSearchActivity.EXTRA_LON, Double.NaN)
        if (lat.isNaN() || lon.isNaN()) return
        if (previewStops.size >= maxPreviewStops) return
        val stop = PlaceCandidate(
            id = title,
            title = title,
            subtitle = subtitle,
            location = GeoPoint(lat, lon)
        )
        previewStops = previewStops + stop
        previewOptions = emptyList()
        previewRawPlans = emptyList()
        previewSelectedIndex = 0
        requestPreview(destination)
    }

    private fun startPreviewRoute() {
        val destination = previewDestination ?: return
        val plan = previewRawPlans.getOrNull(previewSelectedIndex) ?: return
        if (plan.waypoints.size < 2 ||
            plan.steps.isEmpty() ||
            plan.distanceMeters <= 0.0 ||
            plan.durationSeconds <= 0.0
        ) return
        previewJob?.cancel()
        previewJob = null
        previewDestination = null
        previewOptions = emptyList()
        previewRawPlans = emptyList()
        previewStops = emptyList()
        previewTopInsetPx = 0
        previewBottomInsetPx = 0
        previewLoading = false
        previewReverseEndpoints = false
        previewChromeHost.visibility = View.GONE
        previewChromeHost.removeAllViews()
        engine.clearPhoneRoutePreview(resetCamera = false)
        dismissSheet()
        // Always pass the selected plan, including stops and reversed endpoint order.
        controller.routeToPlace(
            candidate = destination,
            precomputedPlan = plan
        )
    }

    private fun previewHeader(
        title: String,
        subtitle: String,
        onClose: () -> Unit
    ): LinearLayout {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, 0)
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(
            TextView(this).apply {
                text = title
                setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
            }
        )
        if (subtitle.isNotBlank()) {
            texts.addView(
                TextView(this).apply {
                    text = subtitle
                    setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    includeFontPadding = false
                    setPadding(0, dp(2), 0, 0)
                }
            )
        }
        header.addView(texts)
        header.addView(
            PhoneUi.circleButton(this, "✕", sizeDp = 34, textSizeSp = 12f).apply {
                contentDescription = "Close route preview"
                setOnClickListener { onClose() }
            }
        )
        return header
    }

    private fun stepRow(index: Int, instruction: String, distanceMeters: Double): LinearLayout {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            background = PhoneUi.roundedBackground(
                this@PhoneNavigationActivity,
                PhoneUi.COLOR_CARD_RAISED,
                12,
                PhoneUi.COLOR_STROKE
            )
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
            addView(
                TextView(this@PhoneNavigationActivity).apply {
                    text = index.toString()
                    setTextColor(PhoneUi.COLOR_BLUE_LIGHT.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                    width = dp(22)
                    includeFontPadding = false
                }
            )
            val texts = LinearLayout(this@PhoneNavigationActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            texts.addView(
                TextView(this@PhoneNavigationActivity).apply {
                    text = instruction
                    setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    includeFontPadding = false
                }
            )
            texts.addView(
                TextView(this@PhoneNavigationActivity).apply {
                    text = formatStepDistance(distanceMeters)
                    setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    includeFontPadding = false
                    setPadding(0, dp(2), 0, 0)
                }
            )
            addView(texts)
        }
    }

    private fun formatDurationText(minutes: Int): String {
        if (minutes < 60) return "$minutes min"
        val hours = minutes / 60
        val rest = minutes % 60
        return if (rest == 0) "$hours h" else "$hours h $rest min"
    }

    private fun formatEtaClock(seconds: Double): String {
        val formatter = SimpleDateFormat("h:mm a", Locale.US)
        val millis = System.currentTimeMillis() + (seconds * 1000.0).toLong()
        return formatter.format(Date(millis))
    }

    private fun formatDistanceText(meters: Double): String {
        val miles = meters / 1609.344
        return if (miles < 0.2) {
            val feet = (meters * 3.28084).roundToInt().coerceAtLeast(50)
            "$feet ft"
        } else {
            String.format(Locale.US, "%.1f mi", miles)
        }
    }

    private fun formatStepDistance(meters: Double): String {
        val miles = meters / 1609.344
        return if (miles < 0.1) {
            val feet = (meters * 3.28084).roundToInt().coerceAtLeast(10)
            "$feet ft"
        } else {
            String.format(Locale.US, "%.1f mi", miles)
        }
    }

    private fun showParkedSheet() {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        val parked = settingsManager.parkedLocation
        val sheet = PhoneUi.bottomSheetCard(this).apply { isClickable = true }
        sheet.addView(PhoneUi.handleView(this))

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            TextView(this).apply {
                text = "Parked car"
                setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
        )
        header.addView(
            PhoneUi.circleButton(this, "✕", sizeDp = 36, textSizeSp = 13f).apply {
                contentDescription = "Close"
                setOnClickListener { dismissSheet() }
            }
        )
        sheet.addView(header)

        val subtitle = TextView(this).apply {
            text = if (parked == null) {
                "Save this spot to find your car later."
            } else {
                parked.subtitle.ifBlank {
                    PhoneUi.formatCoords(
                        parked.location.latitude,
                        parked.location.longitude
                    )
                }
            }
            setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(0, dp(4), 0, 0)
        }
        sheet.addView(subtitle)

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        if (parked == null) {
            actionRow.addView(
                PhoneUi.pillButton(this, "Save here", accent = true).apply {
                    setOnClickListener {
                        controller.saveParkedCarHere()
                        Toast.makeText(
                            this@PhoneNavigationActivity,
                            "Parked car saved",
                            Toast.LENGTH_SHORT
                        ).show()
                        dismissSheet()
                    }
                    layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f)
                }
            )
        } else {
            actionRow.addView(
                PhoneUi.pillButton(this, "Directions", accent = true).apply {
                    setOnClickListener {
                        dismissSheet()
                        openPreviewOverMap(parked)
                    }
                    layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f)
                }
            )
            actionRow.addView(
                PhoneUi.pillButton(this, "Clear").apply {
                    setOnClickListener {
                        controller.clearParkedCar()
                        dismissSheet()
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        dp(46)
                    ).apply { leftMargin = dp(8) }
                }
            )
        }
        sheet.addView(actionRow)
        showBottomSheet(sheet)
    }

    private fun attachMap(width: Int, height: Int) {
        lastMapWidth = width
        lastMapHeight = height
        mapAttached = true
        engine.attachMapView(mapContainer, this, width, height)
        engine.updateVisibleArea(Rect(0, 0, width, height))
        controller.onMapAttached()
    }

    private val mapTouchListener = View.OnTouchListener { _, event ->
        scaleDetector.onTouchEvent(event)
        if (!scaleDetector.isInProgress) {
            gestureDetector.onTouchEvent(event)
        }
        true
    }

    private val scaleDetector by lazy {
        ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val delta = if (detector.scaleFactor > 0f) {
                        ln(detector.scaleFactor.toDouble()) / ln(2.0)
                    } else {
                        0.0
                    }
                    if (delta != 0.0) engine.zoomBy(delta)
                    return true
                }
            }
        )
    }

    private val gestureDetector by lazy {
        GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onScroll(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    distanceX: Float,
                    distanceY: Float
                ): Boolean {
                    if (activePinCandidate != null) {
                        dismissSheet()
                    }
                    engine.panBy(-distanceX, -distanceY)
                    return true
                }

                override fun onFling(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    velocityX: Float,
                    velocityY: Float
                ): Boolean {
                    if (activePinCandidate != null) {
                        dismissSheet()
                    }
                    engine.panBy(-velocityX * 0.15f, -velocityY * 0.15f)
                    return true
                }

                override fun onLongPress(e: MotionEvent) {
                    if (sheetLayer.childCount > 0) {
                        dismissSheet()
                        return
                    }
                    if (lastHudState?.navigating == true) return
                    if (previewDestination != null) return
                    handleMapTap(e.x, e.y)
                }

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (previewDestination != null) {
                        val alternateIndex = engine.findPhonePreviewRouteIndexAt(e.x, e.y)
                        if (alternateIndex != null &&
                            alternateIndex != previewSelectedIndex &&
                            alternateIndex in previewOptions.indices
                        ) {
                            previewSelectedIndex = alternateIndex
                            applyPreviewRouteToMap(fitCamera = false)
                            renderPreviewSheet()
                        }
                        return true
                    }
                    if (sheetLayer.childCount > 0) {
                        dismissSheet()
                        return true
                    }
                    if (lastHudState?.navigating == true) {
                        engine.handleSurfaceClick(e.x, e.y)
                        return true
                    }
                    handleMapTap(e.x, e.y)
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    engine.zoomIn()
                    return true
                }
            }
        )
    }

    private fun openSearch(showSaved: Boolean) {
        val origin = controller.currentGeoPoint()
        searchLauncher.launch(
            Intent(this, PhoneSearchActivity::class.java)
                .putExtra(PhoneSearchActivity.EXTRA_ORIGIN_LAT, origin.latitude)
                .putExtra(PhoneSearchActivity.EXTRA_ORIGIN_LON, origin.longitude)
                .putExtra(PhoneSearchActivity.EXTRA_SAVED_ONLY, showSaved)
        )
    }

    private fun openSettings() {
        val origin = controller.currentGeoPoint()
        settingsLauncher.launch(
            Intent(this, PhoneSettingsActivity::class.java)
                .putExtra(PhoneSettingsActivity.EXTRA_LAT, origin.latitude)
                .putExtra(PhoneSettingsActivity.EXTRA_LON, origin.longitude)
        )
    }

    private fun handleSearchResult(data: Intent?) {
        if (data == null) return
        val title = data.getStringExtra(PhoneSearchActivity.EXTRA_TITLE) ?: return
        val subtitle = data.getStringExtra(PhoneSearchActivity.EXTRA_SUBTITLE).orEmpty()
        val lat = data.getDoubleExtra(PhoneSearchActivity.EXTRA_LAT, Double.NaN)
        val lon = data.getDoubleExtra(PhoneSearchActivity.EXTRA_LON, Double.NaN)
        if (lat.isNaN() || lon.isNaN()) return
        val candidate = PlaceCandidate(
            id = title,
            title = title,
            subtitle = subtitle,
            location = GeoPoint(lat, lon)
        )
        if (data.getBooleanExtra(PhoneSearchActivity.EXTRA_SHOW_PLACE, false)) {
            showSearchSelectedPlaceOnMap(candidate)
            return
        }
        if (data.getBooleanExtra(PhoneSearchActivity.EXTRA_RETURN_PREVIEW, false)) {
            openPreviewOverMap(candidate)
            return
        }
        dismissSheet()
        controller.routeToPlace(candidate)
    }

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    private fun requestLocationPermissionsIfNeeded() {
        if (hasLocationPermission()) return
        locationPermissionLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < 33) return
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        ) return
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onResume() {
        super.onResume()
        controller.start()
        isMap3D = settingsManager.isPhoneMap3DEnabled
        engine.setCameraViewMode(
            if (isMap3D) {
                MapLibreCarMapEngine.CameraViewMode.MODE_3D
            } else {
                MapLibreCarMapEngine.CameraViewMode.MODE_2D
            }
        )
        idleChrome.setMapMode(isMap3D)
        hud.setMapMode(isMap3D)
        idleChrome.setParkedCarAvailable(
            settingsManager.parkedCarPinEnabled && settingsManager.parkedLocation != null
        )
    }

    override fun onPause() {
        super.onPause()
        controller.stop()
    }

    override fun onDestroy() {
        mapContainer.removeOnLayoutChangeListener(mapLayoutListener)
        previewJob?.cancel()
        reverseJob?.cancel()
        previewScope.cancel()
        engine.setPhoneStreetListener(null)
        engine.setPhonePuckAnchorListener(null)
        engine.setPhonePuckBitmapProvider(null)
        engine.setPhoneRouteArrowBitmapProvider(null)
        cameraCard.release()
        controller.destroy()
        engine.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_DEST_LAT = "nav_dest_lat"
        const val EXTRA_DEST_LON = "nav_dest_lon"
        const val EXTRA_DEST_TITLE = "nav_dest_title"
    }
}
