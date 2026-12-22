package com.example.razornav.phone

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.graphics.toColorInt
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.razornav.data.SettingsManager
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.OsrmRouteProvider
import com.example.razornav.routing.PhotonPlaceSearchProvider
import com.example.razornav.routing.PlaceCandidate
import com.example.razornav.routing.RoutePlan
import com.example.razornav.routing.deduplicatePlaces
import com.example.razornav.routing.sortByProximity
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class PhoneSearchCategory(
    val label: String,
    val query: String,
    val subtitle: String
)

private data class PhoneSearchTile(
    val label: String,
    val icon: String,
    val query: String? = null,
    val action: String? = null
)

private data class SavedEntry(
    val place: PlaceCandidate,
    val kind: String
)

/**
 * Phone search screen with native phone flows: Home and Work shortcuts,
 * nearby category rows, a results bottom sheet with filter chips, a place
 * bottom sheet and a route preview sheet. It shares settings with Android
 * Auto and stays separate from the car screens.
 */
class PhoneSearchActivity : ComponentActivity() {

    companion object {
        const val EXTRA_ORIGIN_LAT = "origin_lat"
        const val EXTRA_ORIGIN_LON = "origin_lon"
        const val EXTRA_TITLE = "dest_title"
        const val EXTRA_SUBTITLE = "dest_subtitle"
        const val EXTRA_LAT = "dest_lat"
        const val EXTRA_LON = "dest_lon"
        const val EXTRA_WP_LATS = "wp_lats"
        const val EXTRA_WP_LONS = "wp_lons"
        const val EXTRA_DEST_TITLE = "preview_dest_title"
        const val EXTRA_DEST_SUBTITLE = "preview_dest_subtitle"
        const val EXTRA_DEST_LAT = "preview_dest_lat"
        const val EXTRA_DEST_LON = "preview_dest_lon"
        const val EXTRA_OPEN_PREVIEW = "open_preview"
        const val EXTRA_SAVED_ONLY = "saved_only"
        const val EXTRA_RETURN_PREVIEW = "return_preview"
    }

    private val settingsManager by lazy { SettingsManager(applicationContext) }
    private val searchProvider = PhotonPlaceSearchProvider()
    private val routeProvider = OsrmRouteProvider()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var origin = GeoPoint(40.0379, -76.3055)
    private var savedOnly: Boolean = false
    private var searchJob: Job? = null
    private var previewJob: Job? = null
    private var currentQuery: String = ""
    private var activeCategoryLabel: String? = null
    private var results: List<PlaceCandidate> = emptyList()
    private var lastErrorMessage: String? = null
    private var isSearching: Boolean = false
    private var suppressTextWatcher: Boolean = false

    private var selectedPlace: PlaceCandidate? = null
    private var previewDestination: PlaceCandidate? = null
    private var previewRoutes: List<PhoneRouteOption> = emptyList()
    private var rawPreviewPlans: List<RoutePlan> = emptyList()
    private var selectedRouteIndex: Int = 0
    private var isLoadingPreview: Boolean = false
    private var previewError: String? = null
    private var travelMode: String = "Drive"
    private var avoidHighways: Boolean = false
    private var avoidTolls: Boolean = false

    private lateinit var searchInput: EditText
    private lateinit var topRow: LinearLayout
    private lateinit var savedHeader: LinearLayout
    private lateinit var idleScroll: ScrollView
    private lateinit var idleContainer: LinearLayout
    private lateinit var sheetContainer: FrameLayout
    private var actionMenuPlace: SavedEntry? = null
    private var showPlaceDetailsOnOpen: Boolean = false

    private val categories = listOf(
        PhoneSearchCategory("Food", "restaurant", "Food nearby"),
        PhoneSearchCategory("Parking", "parking", "Parking"),
        PhoneSearchCategory("Gas", "gas station", "Gas stations"),
        PhoneSearchCategory("Groceries", "grocery store", "Grocery stores"),
        PhoneSearchCategory("Coffee", "coffee", "Coffee shops"),
        PhoneSearchCategory("Hotels", "hotel", "Places to stay")
    )

    private val quickTiles = listOf(
        PhoneSearchTile("Saved", "⭐", action = "saved"),
        PhoneSearchTile("Gas", "⛽", query = "gas station"),
        PhoneSearchTile("Food", "🍴", query = "restaurant"),
        PhoneSearchTile("Parking", "🅿", query = "parking"),
        PhoneSearchTile("Groceries", "🛒", query = "grocery store"),
        PhoneSearchTile("More", "⋯", action = "more")
    )

    private val travelModes = listOf("Drive", "Bike", "Walk")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        origin = GeoPoint(
            intent.getDoubleExtra(EXTRA_ORIGIN_LAT, 40.0379),
            intent.getDoubleExtra(EXTRA_ORIGIN_LON, -76.3055)
        )
        savedOnly = intent.getBooleanExtra(EXTRA_SAVED_ONLY, false)

        val dp = { value: Int -> PhoneUi.dp(this, value) }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(PhoneUi.COLOR_BG.toColorInt())
        }
        val basePad = dp(14)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(
                basePad + bars.left,
                dp(10) + bars.top,
                basePad + bars.right,
                bars.bottom
            )
            insets
        }

        topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(4) }
        }
        val searchBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = PhoneUi.roundedBackground(
                this@PhoneSearchActivity,
                PhoneUi.COLOR_CARD_RAISED,
                28,
                PhoneUi.COLOR_STROKE
            )
            setPadding(dp(4), 0, dp(4), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(54)
            )
        }
        val backButton = TextView(this).apply {
            text = "‹"
            setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            gravity = Gravity.CENTER
            includeFontPadding = false
            isClickable = true
            contentDescription = "Back"
            setOnClickListener { finish() }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(54))
        }
        searchBox.addView(backButton)
        searchInput = EditText(this).apply {
            hint = "Where to?"
            setHintTextColor(PhoneUi.COLOR_MUTED.toColorInt())
            setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            background = null
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (suppressTextWatcher) return
                    selectedPlace = null
                    previewDestination = null
                    previewRoutes = emptyList()
                    rawPreviewPlans = emptyList()
                    previewError = null
                    activeCategoryLabel = null
                    startSearch(s?.toString().orEmpty(), categoryLabel = null, immediate = false)
                }
            })
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    startSearch(text.toString(), categoryLabel = null, immediate = true)
                    true
                } else {
                    false
                }
            }
        }
        searchInput.layoutParams = (searchInput.layoutParams as LinearLayout.LayoutParams).apply {
            leftMargin = dp(4)
        }
        searchBox.addView(searchInput)
        val micButton = TextView(this).apply {
            text = "🎤"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            gravity = Gravity.CENTER
            includeFontPadding = false
            isClickable = true
            contentDescription = "Voice search"
            setOnClickListener { focusSearchInput() }
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(54))
        }
        searchBox.addView(micButton)
        topRow.addView(searchBox)
        root.addView(topRow)

        savedHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(54)
            ).apply { bottomMargin = dp(4) }
        }
        val savedBack = TextView(this).apply {
            text = "←"
            setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            gravity = Gravity.CENTER
            includeFontPadding = false
            isClickable = true
            contentDescription = "Back to search"
            setOnClickListener { goBackFromSaved() }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(54))
        }
        savedHeader.addView(savedBack)
        savedHeader.addView(
            TextView(this).apply {
                text = "Saved places"
                setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                gravity = Gravity.CENTER
                includeFontPadding = false
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            }
        )
        savedHeader.addView(
            View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(54))
            }
        )
        root.addView(savedHeader)

        val contentArea = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        idleScroll = ScrollView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        idleContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(24))
        }
        idleScroll.addView(idleContainer)
        contentArea.addView(idleScroll)
        sheetContainer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        contentArea.addView(sheetContainer)
        root.addView(contentArea)

        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    previewDestination != null -> closePreview()
                    actionMenuPlace != null -> {
                        actionMenuPlace = null
                        render()
                    }
                    selectedPlace != null -> {
                        selectedPlace = null
                        showPlaceDetailsOnOpen = false
                        render()
                    }

                    currentQuery.isNotEmpty() || activeCategoryLabel != null -> clearQueryToIdle()
                    savedOnly -> {
                        savedOnly = false
                        render()
                    }
                    else -> finish()
                }
            }
        })

        val previewTitle = intent.getStringExtra(EXTRA_DEST_TITLE)
        val previewLat = intent.getDoubleExtra(EXTRA_DEST_LAT, Double.NaN)
        val previewLon = intent.getDoubleExtra(EXTRA_DEST_LON, Double.NaN)
        if (intent.getBooleanExtra(EXTRA_OPEN_PREVIEW, false) &&
            !previewTitle.isNullOrBlank() && !previewLat.isNaN() && !previewLon.isNaN()
        ) {
            val candidate = PlaceCandidate(
                id = previewTitle,
                title = previewTitle,
                subtitle = intent.getStringExtra(EXTRA_DEST_SUBTITLE).orEmpty(),
                location = GeoPoint(previewLat, previewLon)
            )
            selectedPlace = candidate
            openRoutePreview(candidate)
        } else {
            render()
        }
    }

    override fun onDestroy() {
        searchJob?.cancel()
        previewJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(searchInput.windowToken, 0)
        searchInput.clearFocus()
    }

    private fun selectCategory(category: PhoneSearchCategory) {
        hideKeyboard()
        selectedPlace = null
        previewDestination = null
        previewRoutes = emptyList()
        rawPreviewPlans = emptyList()
        previewError = null
        activeCategoryLabel = category.label
        suppressTextWatcher = true
        searchInput.setText(category.query)
        searchInput.setSelection(searchInput.text.length)
        suppressTextWatcher = false
        startSearch(category.query, categoryLabel = category.label, immediate = true)
    }

    private fun startSearch(
        query: String,
        categoryLabel: String?,
        immediate: Boolean
    ) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            searchJob?.cancel()
            currentQuery = ""
            activeCategoryLabel = null
            results = emptyList()
            lastErrorMessage = null
            isSearching = false
            render()
            return
        }

        savedOnly = false
        currentQuery = trimmed
        activeCategoryLabel = categoryLabel
        lastErrorMessage = null
        searchJob?.cancel()
        isSearching = true
        render()

        val isCategorySearch = categoryLabel != null
        searchJob = scope.launch {
            if (!immediate) delay(250L)
            val near = origin
            val searchResult = withContext(Dispatchers.IO) {
                searchProvider.searchPlaces(
                    query = trimmed,
                    near = near,
                    restrictToLocalBox = isCategorySearch
                )
            }
            searchResult
                .onSuccess { list ->
                    lastErrorMessage = null
                    val deduped = list.deduplicatePlaces(near)
                    results = if (isCategorySearch) deduped.sortByProximity(near) else deduped
                }
                .onFailure { err ->
                    lastErrorMessage = err.message ?: "Search request failed"
                    results = emptyList()
                }
            isSearching = false
            render()
        }
    }

    private fun clearQueryToIdle() {
        searchJob?.cancel()
        suppressTextWatcher = true
        searchInput.setText("")
        suppressTextWatcher = false
        currentQuery = ""
        activeCategoryLabel = null
        results = emptyList()
        lastErrorMessage = null
        isSearching = false
        render()
    }

    private fun render() {
        topRow.visibility = if (savedOnly) View.GONE else View.VISIBLE
        savedHeader.visibility = if (savedOnly) View.VISIBLE else View.GONE
        buildIdleContent()
        sheetContainer.removeAllViews()
        val hasSheet = when {
            previewDestination != null -> {
                renderPreviewSheet()
                true
            }

            actionMenuPlace != null && selectedPlace == null -> {
                renderActionMenuSheet()
                true
            }

            selectedPlace != null -> {
                renderPlaceSheet()
                true
            }

            currentQuery.isNotEmpty() || activeCategoryLabel != null -> {
                renderResultsSheet()
                true
            }

            else -> false
        }
        idleScroll.visibility = if (hasSheet) View.GONE else View.VISIBLE
    }

    private fun buildIdleContent() {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        idleContainer.removeAllViews()
        idleContainer.setPadding(0, dp(4), 0, dp(28))

        if (savedOnly) {
            buildSavedPlacesContent()
            return
        } else {
            val tilesScroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(8)
                    bottomMargin = dp(10)
                }
            }
            val tilesRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), 0, dp(2), 0)
            }
            quickTiles.forEach { tile ->
                tilesRow.addView(
                    quickTile(tile).apply {
                        layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                            rightMargin = dp(8)
                        }
                    }
                )
            }
            tilesScroll.addView(tilesRow)
            idleContainer.addView(tilesScroll)
        }

        val home = settingsManager.homeLocation
        val work = settingsManager.workLocation
        idleContainer.addView(
            homeWorkRow(
                title = "Home",
                icon = "🏠",
                place = home,
                emptyText = "Set home location",
                highlightEmpty = false,
                onClick = { openShortcut("home", "Home", home) }
            )
        )
        idleContainer.addView(divider())
        idleContainer.addView(
            homeWorkRow(
                title = "Work",
                icon = "💼",
                place = work,
                emptyText = "Set once and go",
                highlightEmpty = true,
                onClick = { openShortcut("work", "Work", work) }
            )
        )
        idleContainer.addView(divider())

        val favorites = settingsManager.getFavorites()
        if (favorites.isNotEmpty()) {
            idleContainer.addView(sectionHeader("Favorites"))
            favorites.forEach { fav ->
                idleContainer.addView(
                    placeListRow(
                        icon = "★",
                        iconColor = PhoneUi.COLOR_BLUE_LIGHT.toColorInt(),
                        title = fav.title,
                        subtitle = fav.subtitle.ifBlank { "Saved favorite" },
                        onClick = {
                            selectedPlace = fav
                            render()
                        }
                    )
                )
                idleContainer.addView(divider())
            }
        }

        val recents = settingsManager.getRecentPlaces().take(12)
        if (recents.isNotEmpty()) {
            idleContainer.addView(sectionHeader("Recent"))
            recents.forEachIndexed { index, recent ->
                idleContainer.addView(
                    placeListRow(
                        icon = "◷",
                        iconColor = PhoneUi.COLOR_TEXT.toColorInt(),
                        title = recent.title,
                        subtitle = recent.subtitle.ifBlank { "Recent destination" },
                        onClick = {
                            selectedPlace = recent
                            render()
                        }
                    )
                )
                if (index < recents.lastIndex) idleContainer.addView(divider())
            }
        } else if (savedOnly && favorites.isEmpty()) {
            idleContainer.addView(
                TextView(this).apply {
                    text = "No saved places yet. Search for a place and tap the star to save it."
                    setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    setPadding(dp(4), dp(16), dp(4), 0)
                }
            )
        }
    }

    private fun openShortcut(
        id: String,
        title: String,
        place: PlaceCandidate?
    ) {
        val target = place ?: PlaceCandidate(
            id = id,
            title = title,
            subtitle = "Saved location",
            location = origin
        ).also { saved ->
            if (id == "home") settingsManager.homeLocation = saved else settingsManager.workLocation = saved
        }
        selectedPlace = target
        render()
    }

    private fun buildSavedPlacesContent() {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        val addRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            contentDescription = "Add a place"
            setPadding(dp(4), dp(14), dp(4), dp(14))
            setOnClickListener { addSavedPlace() }
            addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = "+"
                    setTextColor(PhoneUi.COLOR_BLUE_LIGHT.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
                    setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
                }
            )
            addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = "Add a place"
                    setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                    setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                    includeFontPadding = false
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f
                    ).apply { leftMargin = dp(8) }
                }
            )
            addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = "›"
                    setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    layoutParams = LinearLayout.LayoutParams(dp(30), dp(42))
                }
            )
        }
        idleContainer.addView(addRow)
        idleContainer.addView(divider())

        val entries = mutableListOf<SavedEntry>()
        settingsManager.homeLocation?.let { entries.add(SavedEntry(it, "home")) }
        settingsManager.workLocation?.let { entries.add(SavedEntry(it, "work")) }
        settingsManager.getFavorites().forEach { fav ->
            entries.add(SavedEntry(fav, "favorite"))
        }

        if (entries.isEmpty()) {
            idleContainer.addView(
                TextView(this).apply {
                    text = "No saved places yet. Tap Add a place to save somewhere."
                    setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    setPadding(dp(4), dp(16), dp(4), 0)
                }
            )
            return
        }

        entries.forEachIndexed { index, entry ->
            idleContainer.addView(savedPlaceRow(entry))
            if (index < entries.lastIndex) idleContainer.addView(divider())
        }
    }

    private fun savedPlaceRow(entry: SavedEntry): LinearLayout {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        val place = entry.place
        val icon = when (entry.kind) {
            "home" -> "🏠"
            "work" -> "💼"
            else -> "★"
        }
        val title = when (entry.kind) {
            "home" -> "Home"
            "work" -> "Work"
            else -> place.title.ifBlank { "Saved place" }
        }
        val subtitle = place.subtitle.ifBlank {
            PhoneUi.formatCoords(place.location.latitude, place.location.longitude)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(dp(4), dp(10), dp(0), dp(10))
            setOnClickListener {
                selectedPlace = place
                showPlaceDetailsOnOpen = false
                render()
            }
            addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = icon
                    setTextColor(PhoneUi.COLOR_BLUE_LIGHT.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
                }
            )
            val texts = LinearLayout(this@PhoneSearchActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply { leftMargin = dp(6) }
            }
            texts.addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = title
                    setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f)
                    setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    includeFontPadding = false
                }
            )
            texts.addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = subtitle
                    setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    includeFontPadding = false
                    setPadding(0, dp(3), 0, 0)
                }
            )
            addView(texts)
            addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = "⋮"
                    setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    isClickable = true
                    contentDescription = "Saved place menu"
                    setOnClickListener {
                        actionMenuPlace = entry
                        render()
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(44), dp(48))
                }
            )
        }
    }

    private fun addSavedPlace() {
        actionMenuPlace = null
        savedOnly = false
        currentQuery = ""
        activeCategoryLabel = null
        results = emptyList()
        render()
        focusSearchInput()
    }

    private fun goBackFromSaved() {
        when {
            actionMenuPlace != null -> {
                actionMenuPlace = null
                render()
            }
            selectedPlace != null -> {
                selectedPlace = null
                showPlaceDetailsOnOpen = false
                render()
            }
            else -> {
                savedOnly = false
                render()
            }
        }
    }

    private fun renderActionMenuSheet() {
        val entry = actionMenuPlace ?: return
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        val scrim = View(this).apply {
            setBackgroundColor("#99000000".toColorInt())
            isClickable = true
            setOnClickListener {
                actionMenuPlace = null
                render()
            }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        sheetContainer.addView(scrim)

        val sheet = PhoneUi.bottomSheetCard(this).apply { isClickable = true }
        sheet.addView(PhoneUi.handleView(this))
        val title = when (entry.kind) {
            "home" -> "Home"
            "work" -> "Work"
            else -> entry.place.title.ifBlank { "Saved place" }
        }
        sheet.addView(
            TextView(this).apply {
                text = title
                setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                includeFontPadding = false
                setPadding(0, dp(4), 0, dp(8))
            }
        )
        sheet.addView(divider())

        val editLabel = when (entry.kind) {
            "home" -> "Edit home"
            "work" -> "Edit work"
            else -> "Edit place"
        }
        val actions = listOf(
            Triple("share", "📍", "Share location"),
            Triple("edit", "✏️", editLabel),
            Triple("info", "ℹ️", "Info"),
            Triple("parking", "🅿️", "Find parking"),
            Triple("routes", "🗺️", "Routes"),
            Triple("remove", "🗑️", "Remove")
        )
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        actions.chunked(3).forEachIndexed { rowIndex, rowActions ->
            if (rowIndex > 0) grid.addView(divider())
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            rowActions.forEach { (key, icon, label) ->
                row.addView(
                    actionCell(icon, label) { handleSavedAction(key, entry) },
                    LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f
                    )
                )
            }
            grid.addView(row)
        }
        sheet.addView(grid)
        addSheet(sheet)
    }

    private fun actionCell(icon: String, label: String, onClick: () -> Unit): LinearLayout {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            setPadding(dp(4), dp(14), dp(4), dp(14))
            setOnClickListener { onClick() }
            addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = icon
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                }
            )
            addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = label
                    setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    includeFontPadding = false
                    setPadding(0, dp(6), 0, 0)
                }
            )
        }
    }

    private fun handleSavedAction(action: String, entry: SavedEntry) {
        val place = entry.place
        when (action) {
            "share" -> shareSavedPlace(place)
            "edit" -> {
                actionMenuPlace = null
                showPlaceDetailsOnOpen = false
                selectedPlace = place
                render()
            }
            "info" -> {
                actionMenuPlace = null
                showPlaceDetailsOnOpen = true
                selectedPlace = place
                render()
            }
            "parking" -> {
                actionMenuPlace = null
                savedOnly = false
                val query = "parking near ${place.title.ifBlank { "saved place" }}"
                suppressTextWatcher = true
                searchInput.setText(query)
                searchInput.setSelection(searchInput.text.length)
                suppressTextWatcher = false
                startSearch(query, categoryLabel = null, immediate = true)
            }
            "routes" -> {
                actionMenuPlace = null
                openRoutePreview(place)
            }
            "remove" -> {
                when (entry.kind) {
                    "home" -> settingsManager.homeLocation = null
                    "work" -> settingsManager.workLocation = null
                    else -> if (settingsManager.isFavorite(place)) {
                        settingsManager.toggleFavorite(place)
                    }
                }
                actionMenuPlace = null
                Toast.makeText(
                    this,
                    "Removed ${place.title.ifBlank { "place" }}",
                    Toast.LENGTH_SHORT
                ).show()
                render()
            }
        }
    }

    private fun shareSavedPlace(place: PlaceCandidate) {
        val title = place.title.ifBlank { "Saved place" }
        val coords = PhoneUi.formatCoords(place.location.latitude, place.location.longitude)
        val lat = place.location.latitude
        val lon = place.location.longitude
        val body = buildString {
            append(title)
            if (place.subtitle.isNotBlank() && place.subtitle != coords) {
                append("\n").append(place.subtitle)
            }
            append("\nCoordinates: ").append(coords)
            append("\ngeo:$lat,$lon?q=$lat,$lon($title)")
        }
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, body)
        }
        runCatching {
            startActivity(Intent.createChooser(shareIntent, "Share location"))
        }.onFailure {
            Toast.makeText(this, "Could not share location", Toast.LENGTH_SHORT).show()
        }
    }

    private fun quickTile(tile: PhoneSearchTile): LinearLayout {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = PhoneUi.roundedBackground(
                this@PhoneSearchActivity,
                PhoneUi.COLOR_CARD_RAISED,
                16,
                PhoneUi.COLOR_STROKE
            )
            setPadding(dp(6), dp(10), dp(6), dp(10))
            isClickable = true
            contentDescription = tile.label
            layoutParams = LinearLayout.LayoutParams(dp(84), dp(82))
            setOnClickListener {
                when (tile.action) {
                    "saved" -> {
                        hideKeyboard()
                        savedOnly = true
                        currentQuery = ""
                        activeCategoryLabel = null
                        results = emptyList()
                        render()
                    }
                    "more" -> focusSearchInput()
                    else -> {
                        val category = categories.firstOrNull { it.label == tile.label }
                        if (category != null) {
                            selectCategory(category)
                        } else if (!tile.query.isNullOrBlank()) {
                            selectCategory(
                                PhoneSearchCategory(tile.label, tile.query, tile.label)
                            )
                        }
                    }
                }
            }
            addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = tile.icon
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                }
            )
            addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = tile.label
                    setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    includeFontPadding = false
                    setPadding(0, dp(5), 0, 0)
                }
            )
        }
    }

    private fun homeWorkRow(
        title: String,
        icon: String,
        place: PlaceCandidate?,
        emptyText: String,
        highlightEmpty: Boolean,
        onClick: () -> Unit
    ): LinearLayout {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        val subtitleText = when {
            place == null -> emptyText
            place.subtitle.isNotBlank() -> place.subtitle
            else -> "Saved location"
        }
        val subtitleColor = if (place == null && highlightEmpty) {
            PhoneUi.COLOR_BLUE_LIGHT.toColorInt()
        } else {
            PhoneUi.COLOR_MUTED.toColorInt()
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(dp(4), dp(14), dp(4), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { onClick() }
            addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = icon
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
                }
            )
            val texts = LinearLayout(this@PhoneSearchActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply { leftMargin = dp(6) }
            }
            texts.addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = title
                    setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                    setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                    includeFontPadding = false
                }
            )
            texts.addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = subtitleText
                    setTextColor(subtitleColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    includeFontPadding = false
                    setPadding(0, dp(3), 0, 0)
                }
            )
            addView(texts)
        }
    }

    private fun placeListRow(
        icon: String,
        iconColor: Int,
        title: String,
        subtitle: String,
        onClick: () -> Unit
    ): LinearLayout {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(dp(4), dp(11), dp(4), dp(11))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { onClick() }
            addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = icon
                    setTextColor(iconColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
                }
            )
            val texts = LinearLayout(this@PhoneSearchActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply { leftMargin = dp(8) }
            }
            texts.addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = title
                    setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                    setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    includeFontPadding = false
                }
            )
            texts.addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = subtitle
                    setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    includeFontPadding = false
                    setPadding(0, dp(3), 0, 0)
                }
            )
            addView(texts)
        }
    }

    private fun sectionHeader(text: String): TextView {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        return TextView(this).apply {
            this.text = text
            setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            includeFontPadding = false
            setPadding(dp(4), dp(16), 0, dp(6))
        }
    }

    private fun divider(): View {
        return View(this).apply {
            setBackgroundColor(PhoneUi.COLOR_STROKE.toColorInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                1
            )
        }
    }

    private fun focusSearchInput() {
        searchInput.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun addSheet(sheet: View, fillHeight: Boolean = false) {
        sheetContainer.addView(
            sheet,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                if (fillHeight) FrameLayout.LayoutParams.MATCH_PARENT else FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )
    }

    private fun sheetHeader(
        title: String,
        subtitle: String,
        onClose: () -> Unit
    ): LinearLayout {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(
            TextView(this).apply {
                text = title
                setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                includeFontPadding = false
            }
        )
        if (subtitle.isNotBlank()) {
            texts.addView(
                TextView(this).apply {
                    text = subtitle
                    setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    includeFontPadding = false
                    setPadding(0, dp(2), 0, 0)
                }
            )
        }
        header.addView(texts)
        header.addView(
            PhoneUi.circleButton(this, "✕", sizeDp = 36, textSizeSp = 13f).apply {
                contentDescription = "Close"
                setOnClickListener { onClose() }
            }
        )
        return header
    }

    private fun renderPlaceSheet() {
        val candidate = selectedPlace ?: return
        val sheet = PhonePlaceSheet(this, settingsManager).build(
            candidate = candidate,
            onDirections = { openRoutePreview(candidate) },
            onClose = {
                selectedPlace = null
                showPlaceDetailsOnOpen = false
                render()
            },
            onGo = { openRoutePreview(candidate) },
            startWithDetails = showPlaceDetailsOnOpen
        )
        addSheet(sheet)
    }

    private fun renderResultsSheet() {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        val sheet = PhoneUi.bottomSheetCard(this).apply { isClickable = true }
        sheet.addView(PhoneUi.handleView(this))
        val title = when {
            activeCategoryLabel != null -> activeCategoryLabel.orEmpty()
            currentQuery.isNotBlank() -> "Results for \"$currentQuery\""
            else -> "Results"
        }
        sheet.addView(
            sheetHeader(
                title = title,
                subtitle = "",
                onClose = { clearQueryToIdle() }
            )
        )

        val chipsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        val chipsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val allChip = PhoneUi.chipButton(this, "All", selected = activeCategoryLabel == null).apply {
            setOnClickListener {
                activeCategoryLabel = null
                if (currentQuery.isNotBlank()) {
                    startSearch(currentQuery, categoryLabel = null, immediate = true)
                } else {
                    render()
                }
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(8) }
        }
        chipsRow.addView(allChip)
        categories.forEach { category ->
            chipsRow.addView(
                PhoneUi.chipButton(
                    this,
                    category.label,
                    selected = activeCategoryLabel == category.label
                ).apply {
                    setOnClickListener { selectCategory(category) }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(8) }
                }
            )
        }
        chipsScroll.addView(chipsRow)
        sheet.addView(chipsScroll)

        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        when {
            isSearching -> list.addView(
                PhoneUi.listRow(this, "Searching...", activeCategoryLabel ?: currentQuery)
            )

            results.isEmpty() -> list.addView(
                PhoneUi.listRow(
                    this,
                    "No places found",
                    lastErrorMessage ?: "Try another search or category"
                )
            )

            else -> results.take(12).forEach { candidate ->
                list.addView(resultRow(candidate))
            }
        }
        sheet.addView(list)
        addSheet(sheet)
    }

    private fun resultRow(candidate: PlaceCandidate): LinearLayout {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        val subtitle = candidate.subtitle.ifBlank { "Tap for directions" }
        val distanceText = candidate.formattedDistanceFrom(origin)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = PhoneUi.roundedBackground(
                this@PhoneSearchActivity,
                PhoneUi.COLOR_CARD_RAISED,
                14,
                PhoneUi.COLOR_STROKE
            )
            setPadding(dp(12), dp(11), dp(10), dp(11))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
            isClickable = true
            setOnClickListener {
                hideKeyboard()
                selectedPlace = candidate
                render()
            }
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(
            TextView(this).apply {
                text = candidate.title.ifBlank { "Place" }
                setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                includeFontPadding = false
            }
        )
        texts.addView(
            TextView(this).apply {
                text = "$distanceText • $subtitle"
                setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                includeFontPadding = false
                setPadding(0, dp(2), 0, 0)
            }
        )
        row.addView(texts)
        val directionsButton = PhoneUi.pillButton(this, "Directions", accent = true).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener {
                hideKeyboard()
                openRoutePreview(candidate)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(8) }
        }
        row.addView(directionsButton)
        return row
    }

    /**
     * Hands the destination back to the map screen. The map screen shows the
     * compact route preview sheet over the live map, so the route line,
     * duration pill and destination stay visible.
     */
    private fun openRoutePreview(candidate: PlaceCandidate) {
        hideKeyboard()
        searchJob?.cancel()
        previewJob?.cancel()
        val data = Intent().apply {
            putExtra(EXTRA_RETURN_PREVIEW, true)
            putExtra(EXTRA_TITLE, candidate.title)
            putExtra(EXTRA_SUBTITLE, candidate.subtitle)
            putExtra(EXTRA_LAT, candidate.location.latitude)
            putExtra(EXTRA_LON, candidate.location.longitude)
        }
        setResult(RESULT_OK, data)
        finish()
    }

    private fun closePreview() {
        previewJob?.cancel()
        previewDestination = null
        previewRoutes = emptyList()
        rawPreviewPlans = emptyList()
        isLoadingPreview = false
        previewError = null
        render()
    }

    private fun buildExcludeParam(): String? {
        val parts = mutableListOf<String>()
        if (avoidHighways) parts.add("motorway")
        if (avoidTolls) parts.add("toll")
        return parts.takeIf { it.isNotEmpty() }?.joinToString(",")
    }

    private fun requestPreview(candidate: PlaceCandidate) {
        isLoadingPreview = true
        previewError = null
        render()
        val originSnapshot = origin
        val exclude = buildExcludeParam()
        previewJob = scope.launch {
            val plansResult = withContext(Dispatchers.IO) {
                var result = routeProvider.calculateRoutePlans(
                    origin = originSnapshot,
                    destination = candidate.location,
                    alternatives = true,
                    exclude = exclude
                )
                if (result.isFailure && exclude != null) {
                    result = routeProvider.calculateRoutePlans(
                        origin = originSnapshot,
                        destination = candidate.location,
                        alternatives = true,
                        exclude = null
                    )
                }
                if (result.isFailure) {
                    val distMeters = FloatArray(1)
                    android.location.Location.distanceBetween(
                        originSnapshot.latitude,
                        originSnapshot.longitude,
                        candidate.location.latitude,
                        candidate.location.longitude,
                        distMeters
                    )
                    val meters = max(50.0, distMeters[0].toDouble())
                    val fallback = RoutePlan(
                        waypoints = listOf(originSnapshot, candidate.location),
                        distanceMeters = meters,
                        durationSeconds = meters / 13.4,
                        steps = emptyList()
                    )
                    Result.success(listOf(fallback))
                } else {
                    result
                }
            }
            if (previewDestination !== candidate) return@launch
            plansResult.onSuccess { plans ->
                rawPreviewPlans = plans
                previewError = null
                rebuildPreviewRoutesFromRaw()
            }.onFailure { err ->
                rawPreviewPlans = emptyList()
                previewRoutes = emptyList()
                previewError = err.message ?: "Could not load route"
            }
            isLoadingPreview = false
            render()
        }
    }

    private fun rebuildPreviewRoutesFromRaw() {
        val plans = rawPreviewPlans
        previewRoutes = if (plans.isEmpty()) {
            emptyList()
        } else {
            plans.mapIndexed { index, plan -> planToOption(plan, index) }
        }
        if (selectedRouteIndex >= previewRoutes.size) selectedRouteIndex = 0
    }

    private fun planToOption(plan: RoutePlan, index: Int): PhoneRouteOption {
        val seconds = when (travelMode) {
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
            travelMode == "Bike" -> "Bike route"
            travelMode == "Walk" -> "Walking route"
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

    private fun renderPreviewSheet() {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        val destination = previewDestination ?: return
        val sheet = PhoneUi.bottomSheetCard(this).apply { isClickable = true }
        sheet.addView(PhoneUi.handleView(this))

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            isFillViewport = false
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(body)

        body.addView(
            sheetHeader(
                title = destination.title.ifBlank { "Route preview" },
                subtitle = destination.subtitle,
                onClose = { closePreview() }
            )
        )

        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        travelModes.forEach { mode ->
            val chip = PhoneUi.chipButton(this, mode, selected = travelMode == mode).apply {
                setOnClickListener {
                    if (travelMode != mode) {
                        travelMode = mode
                        rebuildPreviewRoutesFromRaw()
                        render()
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
            selected = avoidHighways
        ).apply {
            setOnClickListener {
                avoidHighways = !avoidHighways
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
            selected = avoidTolls
        ).apply {
            setOnClickListener {
                avoidTolls = !avoidTolls
                requestPreview(destination)
            }
        }
        avoidRow.addView(highwaysChip)
        avoidRow.addView(tollsChip)
        body.addView(avoidRow)

        if (isLoadingPreview) {
            body.addView(
                PhoneUi.listRow(this, "Finding route...", "Checking the best way there")
            )
        } else if (previewRoutes.isEmpty()) {
            body.addView(
                PhoneUi.listRow(
                    this,
                    "No route found",
                    previewError ?: "Try again"
                )
            )
        } else {
            val selectedRoute = previewRoutes.getOrNull(selectedRouteIndex)
                ?: previewRoutes.first()
            body.addView(previewSummaryCard(selectedRoute))

            if (previewRoutes.size > 1) {
                body.addView(PhoneUi.sectionLabel(this, "Routes"))
                previewRoutes.forEachIndexed { index, route ->
                    body.addView(routeOptionRow(route, index))
                }
            }

            if (selectedRoute.steps.isNotEmpty()) {
                body.addView(PhoneUi.sectionLabel(this, "Steps"))
                selectedRoute.steps.forEachIndexed { index, step ->
                    body.addView(stepRow(index + 1, step.instruction, step.distanceMeters))
                }
            }
        }
        sheet.addView(scroll)

        val goRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        val goButton = PhoneUi.pillButton(this, "Go", accent = true).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setOnClickListener {
                previewRoutes.getOrNull(selectedRouteIndex)?.let { startWithRoute(it) }
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(52)
            )
        }
        val hasRoutes = previewRoutes.isNotEmpty() && !isLoadingPreview
        goButton.isEnabled = hasRoutes
        goButton.alpha = if (hasRoutes) 1f else 0.45f
        goRow.addView(goButton)
        sheet.addView(goRow)

        addSheet(sheet, fillHeight = true)
    }

    private fun previewSummaryCard(route: PhoneRouteOption): LinearLayout {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = PhoneUi.roundedBackground(
                this@PhoneSearchActivity,
                PhoneUi.COLOR_CARD_RAISED,
                16,
                PhoneUi.COLOR_STROKE
            )
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
            addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = route.etaText
                    setTextColor("#FFFFFF".toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                    setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                    includeFontPadding = false
                }
            )
            val duration = route.durationText.ifBlank { route.etaText }
            addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = "$duration • ${route.distanceText}"
                    setTextColor(PhoneUi.COLOR_BLUE_LIGHT.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                    includeFontPadding = false
                    setPadding(0, dp(4), 0, 0)
                }
            )
            addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = route.title
                    setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    includeFontPadding = false
                    setPadding(0, dp(3), 0, 0)
                }
            )
        }
    }

    private fun routeOptionRow(route: PhoneRouteOption, index: Int): LinearLayout {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        val selected = index == selectedRouteIndex
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = PhoneUi.roundedBackground(
                this@PhoneSearchActivity,
                PhoneUi.COLOR_CARD,
                14,
                if (selected) PhoneUi.COLOR_BLUE_BRIGHT else PhoneUi.COLOR_STROKE
            )
            setPadding(dp(14), dp(11), dp(14), dp(11))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
            isClickable = true
            setOnClickListener {
                selectedRouteIndex = index
                render()
            }
            addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = route.title
                    setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                    includeFontPadding = false
                }
            )
            val duration = route.durationText.ifBlank { "" }
            val detail = listOf(duration, route.distanceText, "ETA ${route.etaText}")
                .filter { it.isNotBlank() }
                .joinToString(" • ")
            addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = detail
                    setTextColor(
                        if (selected) PhoneUi.COLOR_BLUE_LIGHT.toColorInt() else PhoneUi.COLOR_MUTED.toColorInt()
                    )
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    includeFontPadding = false
                    setPadding(0, dp(3), 0, 0)
                }
            )
        }
    }

    private fun stepRow(index: Int, instruction: String, distanceMeters: Double): LinearLayout {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            background = PhoneUi.roundedBackground(
                this@PhoneSearchActivity,
                PhoneUi.COLOR_CARD_RAISED,
                12,
                PhoneUi.COLOR_STROKE
            )
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
            addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = index.toString()
                    setTextColor(PhoneUi.COLOR_BLUE_LIGHT.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                    width = dp(24)
                    includeFontPadding = false
                }
            )
            val texts = LinearLayout(this@PhoneSearchActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            texts.addView(
                TextView(this@PhoneSearchActivity).apply {
                    text = instruction
                    setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    includeFontPadding = false
                }
            )
            texts.addView(
                TextView(this@PhoneSearchActivity).apply {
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

    private fun startWithRoute(route: PhoneRouteOption) {
        val destination = previewDestination ?: return
        val waypoints = route.waypoints
        if (waypoints.size < 2) return
        val end = waypoints.last()
        val data = Intent().apply {
            putExtra(EXTRA_TITLE, destination.title)
            putExtra(EXTRA_SUBTITLE, destination.subtitle)
            putExtra(EXTRA_LAT, end.latitude)
            putExtra(EXTRA_LON, end.longitude)
            putExtra(EXTRA_WP_LATS, waypoints.map { it.latitude }.toDoubleArray())
            putExtra(EXTRA_WP_LONS, waypoints.map { it.longitude }.toDoubleArray())
        }
        setResult(RESULT_OK, data)
        finish()
    }
}
