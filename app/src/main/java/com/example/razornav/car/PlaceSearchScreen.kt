package com.example.razornav.car

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.location.Location
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.annotations.RequiresCarApi
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.toColorInt
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.razornav.map.CarMapEngine
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.GooglePlaceSearchRouter
import com.example.razornav.routing.GoogleWebSearch
import com.example.razornav.routing.PhotonPlaceSearchProvider
import com.example.razornav.routing.PlaceCandidate
import com.example.razornav.routing.PlaceSearchProvider
import com.example.razornav.routing.deduplicatePlaces
import com.example.razornav.routing.sortByProximity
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

private enum class WazeCategoryKind {
    GAS,
    FOOD,
    GROCERY,
    COFFEE,
    PARKING,
    SHOPPING,
    PHARMACY,
    HOTELS
}

private data class SearchCategory(
    val label: String,
    val query: String,
    val kind: WazeCategoryKind
)

@RequiresCarApi(7)
class PlaceSearchScreen(
    carContext: CarContext,
    private val nearProvider: () -> GeoPoint,
    private val searchProvider: PlaceSearchProvider,
    private val useGoogleSearch: () -> Boolean = { true },
    private val onPlaceSelected: (PlaceCandidate) -> Unit,
    private val mapEngine: CarMapEngine? = null,
    private val routeOptionsProvider: (suspend (origin: GeoPoint, destination: PlaceCandidate) -> List<PreviewRouteOption>)? = null,
    private val onStartRoutePreview: ((destination: PlaceCandidate, routes: List<PreviewRouteOption>) -> Unit)? = null,
    private val homeProvider: (() -> PlaceCandidate?)? = null,
    private val workProvider: (() -> PlaceCandidate?)? = null,
    private val recentProvider: (() -> List<PlaceCandidate>)? = null
) : Screen(carContext) {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val googleWebSearch = GoogleWebSearch()
    private var searchJob: Job? = null
    private var previewJob: Job? = null

    private var currentQuery: String = ""
    private var lastCompletedQuery: String? = null
    private var activeCategoryLabel: String? = null
    private var lastSearchOrigin: GeoPoint? = null
    private var lastErrorMessage: String? = null
    private var isSearching: Boolean = false
    private var results: List<PlaceCandidate> = emptyList()

    private val gridCategories = listOf(
        SearchCategory("Gas", "gas station", WazeCategoryKind.GAS),
        SearchCategory("Food", "restaurant", WazeCategoryKind.FOOD),
        SearchCategory("Grocery", "grocery store", WazeCategoryKind.GROCERY),
        SearchCategory("Coffee", "coffee", WazeCategoryKind.COFFEE),
        SearchCategory("Parking", "parking", WazeCategoryKind.PARKING),
        SearchCategory("Shopping", "shopping", WazeCategoryKind.SHOPPING),
        SearchCategory("Pharmacies", "pharmacy", WazeCategoryKind.PHARMACY),
        SearchCategory("Hotels", "hotel", WazeCategoryKind.HOTELS)
    )

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                searchJob?.cancel()
                previewJob?.cancel()
                screenScope.cancel()
            }
        })
    }

    private fun startSearch(
        query: String,
        categoryLabel: String? = null,
        immediate: Boolean = false
    ) {
        val trimmed = query.trim()

        if (trimmed.isEmpty()) {
            searchJob?.cancel()
            currentQuery = ""
            lastCompletedQuery = null
            activeCategoryLabel = null
            lastSearchOrigin = null
            lastErrorMessage = null
            isSearching = false
            results = emptyList()
            invalidate()
            return
        }

        if (immediate &&
            categoryLabel == null &&
            trimmed.equals(lastCompletedQuery, ignoreCase = true) &&
            !isSearching &&
            lastErrorMessage == null &&
            results.isNotEmpty()
        ) {
            return
        }

        currentQuery = trimmed
        activeCategoryLabel = categoryLabel
        lastErrorMessage = null
        searchJob?.cancel()

        val isCategorySearch = categoryLabel != null
        isSearching = true
        invalidate()

        searchJob = screenScope.launch {
            if (!immediate) {
                delay(250L)
            }
            val near = runCatching { nearProvider() }.getOrDefault(GeoPoint(40.0379, -76.3055))
            lastSearchOrigin = near
            val searchResult = withContext(Dispatchers.IO) {
                if (searchProvider is PhotonPlaceSearchProvider) {
                    GooglePlaceSearchRouter.searchPlaces(
                        google = googleWebSearch,
                        useGoogle = useGoogleSearch() && !isCategorySearch,
                        autocomplete = !immediate,
                        query = trimmed,
                        near = near,
                        restrictToLocalBox = isCategorySearch,
                        photonSearch = { q, point, localBox ->
                            searchProvider.searchPlaces(q, point, localBox)
                        }
                    )
                } else {
                    searchProvider.searchPlaces(query = trimmed, near = near)
                }
            }
            searchResult
                .onSuccess { list ->
                    lastErrorMessage = null
                    lastCompletedQuery = trimmed
                    val deduped = list.deduplicatePlaces(near)
                    results = if (isCategorySearch) deduped.sortByProximity(near) else deduped
                }
                .onFailure { err ->
                    lastErrorMessage = err.message ?: "Search request failed"
                    results = emptyList()
                }
            isSearching = false
            invalidate()
        }
    }

    private fun buildFallbackRouteOptions(
        origin: GeoPoint,
        destination: PlaceCandidate
    ): List<PreviewRouteOption> {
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
        val title = destination.subtitle.ifBlank { destination.title.ifBlank { "Fastest route" } }
        return listOf(
            PreviewRouteOption(
                title = title,
                etaText = "$etaMinutes min",
                distanceText = distText,
                waypoints = listOf(origin, destination.location)
            )
        )
    }

    private fun openRoutePreview(candidate: PlaceCandidate) {
        searchJob?.cancel()
        previewJob?.cancel()
        isSearching = true
        invalidate()

        previewJob = screenScope.launch {
            val origin = lastSearchOrigin
                ?: runCatching { nearProvider() }.getOrDefault(GeoPoint(40.0379, -76.3055))
            lastSearchOrigin = origin

            val routes = withContext(Dispatchers.IO) {
                val custom = routeOptionsProvider?.invoke(origin, candidate).orEmpty()
                custom.ifEmpty { buildFallbackRouteOptions(origin, candidate) }
            }

            isSearching = false
            val customHook = onStartRoutePreview
            val engine = mapEngine
            if (customHook != null) {
                customHook(candidate, routes)
            } else if (engine != null) {
                screenManager.push(
                    RoutePreviewCarScreen(
                        carContext = carContext,
                        destinationTitle = candidate.title.ifBlank { "Destination" },
                        routes = routes,
                        mapEngine = engine,
                        onStartNavigation = { _ ->
                            onPlaceSelected(candidate)
                            screenManager.popToRoot()
                        }
                    )
                )
            } else {
                onPlaceSelected(candidate)
                screenManager.popToRoot()
            }
        }
    }

    private fun formatCandidateSubtitle(candidate: PlaceCandidate): String {
        val base = candidate.subtitle.ifBlank { "Tap to preview route" }
        val origin = lastSearchOrigin ?: return base
        val distText = candidate.formattedDistanceFrom(origin)
        return "$distText • $base"
    }

    private fun buildItemList(): ItemList {
        val builder = ItemList.Builder()

        if (currentQuery.isNotEmpty() || activeCategoryLabel != null) {
            builder.addItem(
                Row.Builder()
                    .setTitle(activeCategoryLabel ?: "Clear Search")
                    .addText(
                        activeCategoryLabel?.let { "Tap to return to Where to?" }
                            ?: "Back to shortcuts"
                    )
                    .setOnClickListener {
                        searchJob?.cancel()
                        currentQuery = ""
                        lastCompletedQuery = null
                        activeCategoryLabel = null
                        lastSearchOrigin = null
                        lastErrorMessage = null
                        isSearching = false
                        results = emptyList()
                        invalidate()
                    }
                    .build()
            )

            if (isSearching) {
                builder.addItem(
                    Row.Builder()
                        .setTitle("Searching...")
                        .addText(activeCategoryLabel ?: currentQuery)
                        .build()
                )
                return builder.build()
            }

            if (results.isEmpty()) {
                builder.addItem(
                    Row.Builder()
                        .setTitle("No places found")
                        .addText(lastErrorMessage ?: "Try another search or category")
                        .build()
                )
                return builder.build()
            }

            results.take(10).forEach { candidate ->
                builder.addItem(
                    Row.Builder()
                        .setTitle(candidate.title.ifBlank { "Place" })
                        .addText(formatCandidateSubtitle(candidate))
                        .setOnClickListener {
                            openRoutePreview(candidate)
                        }
                        .build()
                )
            }

            return builder.build()
        }

        // Waze-style top-level shortcuts: Categories, Home, Work, Recent
        builder.addItem(
            Row.Builder()
                .setTitle("Categories")
                .setImage(createCategoriesMenuCarIcon())
                .setOnClickListener {
                    screenManager.push(
                        CategoryGridScreen(
                            carContext = carContext,
                            categories = gridCategories,
                            onCategorySelected = { category ->
                                startSearch(
                                    query = category.query,
                                    categoryLabel = category.label,
                                    immediate = true
                                )
                            }
                        )
                    )
                }
                .build()
        )

        homeProvider?.invoke()?.let { home ->
            builder.addItem(
                Row.Builder()
                    .setTitle("Home")
                    .addText(home.subtitle.ifBlank { home.title })
                    .setImage(createShortcutBadgeCarIcon("#22C55E", WazeCategoryKind.HOTELS))
                    .setOnClickListener {
                        openRoutePreview(home)
                    }
                    .build()
            )
        }

        workProvider?.invoke()?.let { work ->
            builder.addItem(
                Row.Builder()
                    .setTitle("Work")
                    .addText(work.subtitle.ifBlank { work.title })
                    .setImage(createShortcutBadgeCarIcon("#F97316", WazeCategoryKind.SHOPPING))
                    .setOnClickListener {
                        openRoutePreview(work)
                    }
                    .build()
            )
        }

        val recentList = recentProvider?.invoke().orEmpty()
        builder.addItem(
            Row.Builder()
                .setTitle("Recent")
                .addText(
                    if (recentList.isNotEmpty()) recentList.first().title
                    else "Recent destinations"
                )
                .setImage(createRecentClockCarIcon())
                .setOnClickListener {
                    screenManager.push(
                        RecentDestinationsScreen(
                            carContext = carContext,
                            recentPlaces = recentList,
                            onPlaceSelected = { place -> openRoutePreview(place) }
                        )
                    )
                }
                .build()
        )

        return builder.build()
    }

    override fun onGetTemplate(): Template {
        val searchCallback = object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(searchText: String) {
                startSearch(query = searchText, categoryLabel = null, immediate = false)
            }

            override fun onSearchSubmitted(searchText: String) {
                startSearch(query = searchText, categoryLabel = null, immediate = true)
            }
        }

        return SearchTemplate.Builder(searchCallback)
            .setHeaderAction(Action.BACK)
            .setSearchHint("Where to?")
            .setShowKeyboardByDefault(false)
            .setItemList(buildItemList())
            .build()
    }
}

@RequiresCarApi(7)
private class CategoryGridScreen(
    carContext: CarContext,
    private val categories: List<SearchCategory>,
    private val onCategorySelected: (SearchCategory) -> Unit
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val gridBuilder = ItemList.Builder()
        categories.forEach { cat ->
            gridBuilder.addItem(
                GridItem.Builder()
                    .setTitle(cat.label)
                    .setImage(
                        createCategoryCarIcon(cat.kind),
                        GridItem.IMAGE_TYPE_ICON
                    )
                    .setOnClickListener {
                        onCategorySelected(cat)
                        screenManager.pop()
                    }
                    .build()
            )
        }

        return GridTemplate.Builder()
            .setHeaderAction(Action.BACK)
            .setTitle("Categories")
            .setSingleList(gridBuilder.build())
            .build()
    }
}

@RequiresCarApi(7)
private class RecentDestinationsScreen(
    carContext: CarContext,
    private val recentPlaces: List<PlaceCandidate>,
    private val onPlaceSelected: (PlaceCandidate) -> Unit
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val listBuilder = ItemList.Builder()
        if (recentPlaces.isEmpty()) {
            listBuilder.addItem(
                Row.Builder()
                    .setTitle("No recent destinations")
                    .addText("Places you route to will appear here")
                    .build()
            )
        } else {
            recentPlaces.take(12).forEach { place ->
                listBuilder.addItem(
                    Row.Builder()
                        .setTitle(place.title.ifBlank { "Place" })
                        .addText(place.subtitle.ifBlank { "Tap to preview route" })
                        .setOnClickListener {
                            onPlaceSelected(place)
                        }
                        .build()
                )
            }
        }

        return ListTemplate.Builder()
            .setHeaderAction(Action.BACK)
            .setTitle("Recent")
            .setSingleList(listBuilder.build())
            .build()
    }
}

private fun createCategoriesMenuCarIcon(): CarIcon {
    val size = 84
    val bitmap = createBitmap(size, size)
    val canvas = Canvas(bitmap)
    val pad = 12f
    val gap = 10f
    val cell = (size - pad * 2f - gap) / 2f
    val colors = listOf("#60A5FA", "#FACC15", "#4ADE80", "#F87171")

    colors.forEachIndexed { idx, hex ->
        val col = idx % 2
        val row = idx / 2
        val left = pad + col * (cell + gap)
        val top = pad + row * (cell + gap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = hex.toColorInt()
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(left, top, left + cell, top + cell), 10f, 10f, paint)
    }
    return CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()
}

private fun createRecentClockCarIcon(): CarIcon {
    val size = 84
    val bitmap = createBitmap(size, size)
    val canvas = Canvas(bitmap)
    val cx = size / 2f
    val cy = size / 2f

    val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = "#FB923C".toColorInt()
        style = Paint.Style.STROKE
        strokeWidth = 8f
    }
    canvas.drawCircle(cx, cy, 28f, ringPaint)

    val handPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 6f
        strokeCap = Paint.Cap.ROUND
    }
    canvas.drawLine(cx, cy, cx, cy - 14f, handPaint)
    canvas.drawLine(cx, cy, cx + 11f, cy + 4f, handPaint)
    return CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()
}

private fun createShortcutBadgeCarIcon(bgHex: String, kind: WazeCategoryKind): CarIcon {
    val size = 96
    val bitmap = createBitmap(size, size)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = bgHex.toColorInt()
        style = Paint.Style.FILL
    }
    canvas.drawRoundRect(RectF(8f, 8f, size - 8f, size - 8f), 22f, 22f, paint)
    drawGlyph(canvas, kind, size)
    return CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()
}

private fun createCategoryCarIcon(kind: WazeCategoryKind): CarIcon {
    val size = 112
    val bitmap = createBitmap(size, size)
    val canvas = Canvas(bitmap)
    val fillHex = when (kind) {
        WazeCategoryKind.GAS -> "#22C55E"
        WazeCategoryKind.FOOD -> "#38BDF8"
        WazeCategoryKind.GROCERY -> "#10B981"
        WazeCategoryKind.COFFEE -> "#A16207"
        WazeCategoryKind.PARKING -> "#2563EB"
        WazeCategoryKind.SHOPPING -> "#F97316"
        WazeCategoryKind.PHARMACY -> "#EF4444"
        WazeCategoryKind.HOTELS -> "#8B5CF6"
    }
    val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = fillHex.toColorInt()
        style = Paint.Style.FILL
    }
    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }
    val rect = RectF(10f, 10f, size - 10f, size - 10f)
    canvas.drawRoundRect(rect, 24f, 24f, cardPaint)
    canvas.drawRoundRect(rect, 24f, 24f, borderPaint)
    drawGlyph(canvas, kind, size)
    return CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()
}

private fun drawGlyph(canvas: Canvas, kind: WazeCategoryKind, size: Int) {
    val cx = size / 2f
    val cy = size / 2f
    val whiteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    val whiteStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    when (kind) {
        WazeCategoryKind.GAS -> {
            canvas.drawRoundRect(RectF(cx - 18f, cy - 20f, cx + 10f, cy + 20f), 6f, 6f, whiteFill)
            canvas.drawLine(cx + 10f, cy - 8f, cx + 20f, cy + 2f, whiteStroke)
            canvas.drawLine(cx + 20f, cy + 2f, cx + 20f, cy + 16f, whiteStroke)
        }
        WazeCategoryKind.FOOD -> {
            canvas.drawLine(cx - 12f, cy - 20f, cx - 12f, cy + 20f, whiteStroke)
            canvas.drawLine(cx + 12f, cy - 20f, cx + 12f, cy + 20f, whiteStroke)
            canvas.drawLine(cx - 18f, cy - 20f, cx - 18f, cy - 6f, whiteStroke)
            canvas.drawLine(cx - 6f, cy - 20f, cx - 6f, cy - 6f, whiteStroke)
        }
        WazeCategoryKind.GROCERY -> {
            val path = Path().apply {
                moveTo(cx - 22f, cy - 14f)
                lineTo(cx - 12f, cy - 14f)
                lineTo(cx - 6f, cy + 8f)
                lineTo(cx + 18f, cy + 8f)
                lineTo(cx + 22f, cy - 6f)
                lineTo(cx - 9f, cy - 6f)
            }
            canvas.drawPath(path, whiteStroke)
            canvas.drawCircle(cx - 3f, cy + 17f, 4f, whiteFill)
            canvas.drawCircle(cx + 14f, cy + 17f, 4f, whiteFill)
        }
        WazeCategoryKind.COFFEE -> {
            canvas.drawRoundRect(RectF(cx - 20f, cy - 10f, cx + 12f, cy + 16f), 6f, 6f, whiteFill)
            canvas.drawLine(cx + 12f, cy - 4f, cx + 21f, cy - 4f, whiteStroke)
            canvas.drawLine(cx + 21f, cy - 4f, cx + 21f, cy + 7f, whiteStroke)
            canvas.drawLine(cx + 12f, cy + 7f, cx + 21f, cy + 7f, whiteStroke)
        }
        WazeCategoryKind.PARKING -> {
            val pPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 42f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText("P", cx, cy + 15f, pPaint)
        }
        WazeCategoryKind.SHOPPING -> {
            canvas.drawRoundRect(RectF(cx - 18f, cy - 10f, cx + 18f, cy + 20f), 6f, 6f, whiteFill)
            val handle = Path().apply {
                moveTo(cx - 9f, cy - 10f)
                quadTo(cx, cy - 24f, cx + 9f, cy - 10f)
            }
            canvas.drawPath(handle, whiteStroke)
        }
        WazeCategoryKind.PHARMACY -> {
            canvas.drawRoundRect(RectF(cx - 7f, cy - 20f, cx + 7f, cy + 20f), 4f, 4f, whiteFill)
            canvas.drawRoundRect(RectF(cx - 20f, cy - 7f, cx + 20f, cy + 7f), 4f, 4f, whiteFill)
        }
        WazeCategoryKind.HOTELS -> {
            val roof = Path().apply {
                moveTo(cx, cy - 20f)
                lineTo(cx + 20f, cy - 2f)
                lineTo(cx - 20f, cy - 2f)
                close()
            }
            canvas.drawPath(roof, whiteFill)
            canvas.drawRect(RectF(cx - 13f, cy - 2f, cx + 13f, cy + 18f), whiteFill)
        }
    }
}