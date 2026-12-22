package com.example.razornav.phone

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.location.Location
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
import com.example.razornav.routing.OsrmRouteProvider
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
    private lateinit var speedReadout: PhoneIdleSpeedReadout
    private lateinit var speedReadoutHost: FrameLayout
    private lateinit var streetBanner: PhoneStreetBanner
    private lateinit var previewChromeHost: FrameLayout
    private lateinit var previewTitleText: TextView
    private lateinit var previewPillText: TextView

    private var mapAttached: Boolean = false
    private var lastMapWidth: Int = 0
    private var lastMapHeight: Int = 0
    private var isMap3D: Boolean = true
    private var lastHudState: PhoneHudState? = null

    private val reverseGeocoder = PhoneReverseGeocoder()
    private val previewScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val previewRouteProvider = OsrmRouteProvider()

    private var placeSheetToken: Int = 0
    private var reverseJob: Job? = null
    private var activePinCandidate: PlaceCandidate? = null

    private var previewJob: Job? = null
    private var previewDestination: PlaceCandidate? = null
    private var previewRawPlans: List<RoutePlan> = emptyList()
    private var previewOptions: List<PhoneRouteOption> = emptyList()
    private var previewSelectedIndex: Int = 0
    private var previewTravelMode: String = "Drive"
    private var previewAvoidHighways: Boolean = false
    private var previewAvoidTolls: Boolean = false
    private var previewLoading: Boolean = false
    private var previewError: String? = null
    private val previewModes = listOf("Drive", "Bike", "Walk")

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        controller.start()
    }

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
        engine = MapLibreCarMapEngine(
            context = applicationContext,
            styleUrl = MapLibreCarMapEngine.DARK_OSM_STYLE_URL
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
                override fun onMapModeToggled() {
                    isMap3D = !isMap3D
                    engine.setCameraViewMode(
                        if (isMap3D) {
                            MapLibreCarMapEngine.CameraViewMode.MODE_3D
                        } else {
                            MapLibreCarMapEngine.CameraViewMode.MODE_2D
                        }
                    )
                    idleChrome.setMapMode(isMap3D)
                }
            }
        )
        root.addView(
            idleChrome.view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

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
            onRecenter = { engine.recenter() }
        )
        root.addView(
            hud.view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        previewChromeHost = PhonePassThroughFrameLayout(this).apply {
            visibility = View.GONE
        }
        val previewCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = PhoneUi.roundedBackground(
                this@PhoneNavigationActivity,
                PhoneUi.COLOR_CARD,
                22,
                PhoneUi.COLOR_BLUE_BRIGHT
            )
            setPadding(dp(14), dp(10), dp(10), dp(10))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            ).apply {
                leftMargin = dp(10)
                rightMargin = dp(10)
                topMargin = dp(8)
            }
        }
        previewTitleText = TextView(this).apply {
            text = "Route preview"
            setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        previewCard.addView(previewTitleText)
        previewPillText = TextView(this).apply {
            text = "Loading..."
            setTextColor("#FFFFFF".toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = PhoneUi.roundedBackground(
                this@PhoneNavigationActivity,
                PhoneUi.COLOR_BLUE,
                18,
                PhoneUi.COLOR_BLUE_LIGHT
            )
        }
        previewCard.addView(previewPillText)
        previewChromeHost.addView(previewCard)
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
        requestLocationPermissionsIfNeeded()
    }

    private fun applyInsets(view: View) {
        ViewCompat.setOnApplyWindowInsetsListener(view) { target, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            target.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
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

    private fun showBottomSheet(sheet: View) {
        sheetLayer.removeAllViews()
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
        val sheet = PhonePlaceSheet(this, settingsManager).build(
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
            val needsAddress = poi.subtitle.isBlank() ||
                poi.details.keys.none { key ->
                    key == "Street" || key == "House number" || key == "City" || key == "State"
                }
            if (needsAddress) {
                enrichWithReverseGeocode(candidate, category, poi.details, pinPoint, token)
            }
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
            enrichDroppedPin(candidate, tapPoint, token)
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

    private fun openPreviewOverMap(candidate: PlaceCandidate) {
        dismissSheet()
        previewJob?.cancel()
        previewDestination = candidate
        previewOptions = emptyList()
        previewRawPlans = emptyList()
        previewSelectedIndex = 0
        previewTravelMode = "Drive"
        previewAvoidHighways = false
        previewAvoidTolls = false
        previewError = null
        previewLoading = true
        idleChrome.view.visibility = View.GONE
        speedReadoutHost.visibility = View.VISIBLE
        hud.view.visibility = View.GONE
        previewChromeHost.visibility = View.VISIBLE
        previewTitleText.text = candidate.title.ifBlank { "Route preview" }
        previewPillText.text = "Loading..."
        renderPreviewSheet()
        requestPreview(candidate)
    }

    private fun closePreviewOverMap() {
        previewJob?.cancel()
        previewJob = null
        previewDestination = null
        previewOptions = emptyList()
        previewRawPlans = emptyList()
        previewLoading = false
        previewError = null
        previewChromeHost.visibility = View.GONE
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

    private fun buildPreviewExclude(): String? {
        val parts = mutableListOf<String>()
        if (previewAvoidHighways) parts.add("motorway")
        if (previewAvoidTolls) parts.add("toll")
        return parts.takeIf { it.isNotEmpty() }?.joinToString(",")
    }

    private fun requestPreview(candidate: PlaceCandidate) {
        previewLoading = true
        previewError = null
        previewJob?.cancel()
        renderPreviewSheet()
        val origin = controller.currentGeoPoint()
        val exclude = buildPreviewExclude()
        previewJob = previewScope.launch {
            val result = withContext(Dispatchers.IO) {
                var plans = previewRouteProvider.calculateRoutePlans(
                    origin = origin,
                    destination = candidate.location,
                    alternatives = true,
                    exclude = exclude
                )
                if (plans.isFailure && exclude != null) {
                    plans = previewRouteProvider.calculateRoutePlans(
                        origin = origin,
                        destination = candidate.location,
                        alternatives = true,
                        exclude = null
                    )
                }
                if (plans.isFailure) {
                    val distMeters = FloatArray(1)
                    Location.distanceBetween(
                        origin.latitude,
                        origin.longitude,
                        candidate.location.latitude,
                        candidate.location.longitude,
                        distMeters
                    )
                    val meters = max(50.0, distMeters[0].toDouble())
                    val fallback = RoutePlan(
                        waypoints = listOf(origin, candidate.location),
                        distanceMeters = meters,
                        durationSeconds = meters / 13.4,
                        steps = emptyList()
                    )
                    Result.success(listOf(fallback))
                } else {
                    plans
                }
            }
            if (previewDestination !== candidate) return@launch
            result.onSuccess { plans ->
                previewRawPlans = plans
                previewError = null
                rebuildPreviewOptions()
                applyPreviewRouteToMap()
            }.onFailure { err ->
                previewRawPlans = emptyList()
                previewOptions = emptyList()
                previewError = err.message ?: "Could not load route"
            }
            previewLoading = false
            updatePreviewChromePill()
            renderPreviewSheet()
        }
    }

    private fun rebuildPreviewOptions() {
        previewOptions = previewRawPlans.mapIndexed { index, plan -> planToOption(plan, index) }
        if (previewSelectedIndex >= previewOptions.size) previewSelectedIndex = 0
    }

    private fun planToOption(plan: RoutePlan, index: Int): PhoneRouteOption {
        val seconds = when (previewTravelMode) {
            "Bike" -> if (plan.distanceMeters > 0.0) plan.distanceMeters / 4.17 else 0.0
            "Walk" -> if (plan.distanceMeters > 0.0) plan.distanceMeters / 1.39 else 0.0
            else -> plan.durationSeconds
        }
        val minutes = max(1, (seconds / 60.0).roundToInt())
        val durationText = formatDurationText(minutes)
        val etaText = formatEtaClock(seconds)
        val distanceText = formatDistanceText(plan.distanceMeters)
        val title = when {
            index > 0 -> "Alternate route ${index + 1}"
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
            steps = plan.steps
        )
    }

    private fun applyPreviewRouteToMap() {
        val option = previewOptions.getOrNull(previewSelectedIndex) ?: return
        if (option.waypoints.size >= 2) {
            engine.showPhoneRoutePreview(option.waypoints)
        }
        updatePreviewChromePill()
    }

    private fun updatePreviewChromePill() {
        val option = previewOptions.getOrNull(previewSelectedIndex)
        previewPillText.text = when {
            previewLoading && option == null -> "Loading..."
            option != null -> listOf(
                option.durationText.ifBlank { option.etaText },
                option.distanceText
            ).filter { it.isNotBlank() }.joinToString(" • ")
            else -> "No route"
        }
    }

    private fun renderPreviewSheet() {
        val destination = previewDestination ?: return
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        val sheet = PhoneUi.bottomSheetCard(this).apply { isClickable = true }
        sheet.addView(PhoneUi.handleView(this))
        sheet.addView(
            previewHeader(
                title = destination.title.ifBlank { "Route preview" },
                subtitle = destination.subtitle,
                onClose = { closePreviewOverMap() }
            )
        )

        val screenHeight = resources.displayMetrics.heightPixels
        val scrollHeight = (screenHeight * 0.34f).toInt().coerceAtLeast(dp(170))
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                scrollHeight
            )
            isFillViewport = false
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(2))
        }
        scroll.addView(body)

        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        previewModes.forEach { mode ->
            val chip = PhoneUi.chipButton(this, mode, selected = previewTravelMode == mode).apply {
                setOnClickListener {
                    if (previewTravelMode != mode) {
                        previewTravelMode = mode
                        rebuildPreviewOptions()
                        applyPreviewRouteToMap()
                        renderPreviewSheet()
                    }
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(8) }
            }
            modeRow.addView(chip)
        }
        body.addView(modeRow)

        val avoidRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val highwaysChip = PhoneUi.chipButton(
            this,
            "Avoid highways",
            selected = previewAvoidHighways
        ).apply {
            setOnClickListener {
                previewAvoidHighways = !previewAvoidHighways
                requestPreview(destination)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(8) }
        }
        val tollsChip = PhoneUi.chipButton(
            this,
            "Avoid tolls",
            selected = previewAvoidTolls
        ).apply {
            setOnClickListener {
                previewAvoidTolls = !previewAvoidTolls
                requestPreview(destination)
            }
        }
        avoidRow.addView(highwaysChip)
        avoidRow.addView(tollsChip)
        body.addView(avoidRow)

        if (previewLoading && previewOptions.isEmpty()) {
            body.addView(
                PhoneUi.listRow(this, "Finding route...", "Checking the best way there")
            )
        } else if (previewOptions.isEmpty()) {
            body.addView(
                PhoneUi.listRow(
                    this,
                    "No route found",
                    previewError ?: "Try again"
                )
            )
        } else {
            val pillsScroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            }
            val pillsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            previewOptions.forEachIndexed { index, option ->
                val label = listOf(
                    option.durationText.ifBlank { option.title },
                    option.distanceText
                ).filter { it.isNotBlank() }.joinToString(" • ")
                val pill = PhoneUi.chipButton(
                    this,
                    label,
                    selected = index == previewSelectedIndex
                ).apply {
                    contentDescription = option.title
                    setOnClickListener {
                        if (previewSelectedIndex != index) {
                            previewSelectedIndex = index
                            applyPreviewRouteToMap()
                            renderPreviewSheet()
                        }
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(8) }
                }
                pillsRow.addView(pill)
            }
            pillsScroll.addView(pillsRow)
            body.addView(pillsScroll)

            val selectedRoute = previewOptions.getOrNull(previewSelectedIndex)
                ?: previewOptions.first()
            val routeTitle = if (selectedRoute.steps.isNotEmpty()) {
                "${selectedRoute.title} • ETA ${selectedRoute.etaText} • ${selectedRoute.steps.size} steps"
            } else {
                "${selectedRoute.title} • ETA ${selectedRoute.etaText}"
            }
            body.addView(PhoneUi.sectionLabel(this, routeTitle))

            if (selectedRoute.steps.isNotEmpty()) {
                selectedRoute.steps.forEachIndexed { index, step ->
                    body.addView(stepRow(index + 1, step.instruction, step.distanceMeters))
                }
            } else {
                body.addView(
                    PhoneUi.listRow(
                        this,
                        "Direct route",
                        "Follow the map to the destination"
                    )
                )
            }
        }
        sheet.addView(scroll)

        val goRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val goButton = PhoneUi.pillButton(this, "Go", accent = true).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setOnClickListener { startPreviewRoute() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(50)
            )
        }
        val hasRoutes = previewOptions.isNotEmpty() && !previewLoading
        goButton.isEnabled = hasRoutes
        goButton.alpha = if (hasRoutes) 1f else 0.45f
        goRow.addView(goButton)
        sheet.addView(goRow)

        showBottomSheet(sheet)
    }

    private fun startPreviewRoute() {
        val destination = previewDestination ?: return
        val option = previewOptions.getOrNull(previewSelectedIndex) ?: return
        if (option.waypoints.size < 2) return
        previewJob?.cancel()
        previewJob = null
        previewDestination = null
        previewOptions = emptyList()
        previewRawPlans = emptyList()
        previewLoading = false
        previewChromeHost.visibility = View.GONE
        engine.clearPhoneRoutePreview(resetCamera = false)
        dismissSheet()
        controller.routeToPlace(destination, precomputedWaypoints = option.waypoints)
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
                        val point = controller.currentGeoPoint()
                        settingsManager.parkedLocation = PlaceCandidate(
                            id = "parked",
                            title = "Parked car",
                            subtitle = PhoneUi.formatCoords(point.latitude, point.longitude),
                            location = point
                        )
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
                        settingsManager.parkedLocation = null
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

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (sheetLayer.childCount > 0) {
                        dismissSheet()
                        return true
                    }
                    if (lastHudState?.navigating == true) {
                        engine.handleSurfaceClick(e.x, e.y)
                        return true
                    }
                    if (previewDestination != null) {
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
        if (data.getBooleanExtra(PhoneSearchActivity.EXTRA_RETURN_PREVIEW, false)) {
            openPreviewOverMap(candidate)
            return
        }
        val lats = data.getDoubleArrayExtra(PhoneSearchActivity.EXTRA_WP_LATS)
        val lons = data.getDoubleArrayExtra(PhoneSearchActivity.EXTRA_WP_LONS)
        val waypoints = if (lats != null && lons != null && lats.size >= 2 && lats.size == lons.size) {
            lats.indices.map { GeoPoint(lats[it], lons[it]) }
        } else {
            null
        }
        dismissSheet()
        controller.routeToPlace(candidate, precomputedWaypoints = waypoints)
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

    override fun onResume() {
        super.onResume()
        controller.start()
        idleChrome.setMapMode(isMap3D)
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
        controller.destroy()
        engine.destroy()
        super.onDestroy()
    }
}
