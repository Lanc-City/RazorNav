package com.example.razornav.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.annotations.RequiresCarApi
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.PhotonPlaceSearchProvider
import com.example.razornav.routing.PlaceCandidate
import com.example.razornav.routing.PlaceSearchProvider
import com.example.razornav.routing.deduplicatePlaces
import com.example.razornav.routing.sortByProximity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class SearchCategory(
    val label: String,
    val query: String
)

@RequiresCarApi(7)
class PlaceSearchScreen(
    carContext: CarContext,
    private val nearProvider: () -> GeoPoint,
    private val searchProvider: PlaceSearchProvider,
    private val onPlaceSelected: (PlaceCandidate) -> Unit
) : Screen(carContext) {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var searchJob: Job? = null

    private var currentQuery: String = ""
    private var lastCompletedQuery: String? = null
    private var activeCategoryLabel: String? = null
    private var lastSearchOrigin: GeoPoint? = null
    private var lastErrorMessage: String? = null
    private var isSearching: Boolean = false
    private var showMoreCategories: Boolean = false
    private var results: List<PlaceCandidate> = emptyList()

    private val primaryCategories = listOf(
        SearchCategory("Gas", "gas station"),
        SearchCategory("Grocery", "grocery store"),
        SearchCategory("Convenience", "convenience store"),
        SearchCategory("Coffee", "coffee"),
        SearchCategory("Hotels", "hotel")
    )

    private val moreCategories = listOf(
        SearchCategory("Food & Drinks", "restaurant"),
        SearchCategory("Things to Do", "attraction"),
        SearchCategory("Shopping", "shopping"),
        SearchCategory("Services", "service")
    )

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                searchJob?.cancel()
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
                    searchProvider.searchPlaces(
                        query = trimmed,
                        near = near,
                        restrictToLocalBox = isCategorySearch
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

    private fun formatCandidateSubtitle(candidate: PlaceCandidate): String {
        val base = candidate.subtitle.ifBlank { "Tap to route" }
        val origin = lastSearchOrigin ?: return base
        val distText = candidate.formattedDistanceFrom(origin)
        return "$distText • $base"
    }

    private fun buildItemList(): ItemList {
        val builder = ItemList.Builder()

        if (currentQuery.isNotEmpty() || activeCategoryLabel != null) {
            builder.addItem(
                Row.Builder()
                    .setTitle("All Categories")
                    .addText(
                        activeCategoryLabel?.let { "Showing $it — tap to return" }
                            ?: "Back to categories"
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
                            searchJob?.cancel()
                            onPlaceSelected(candidate)
                            screenManager.pop()
                        }
                        .build()
                )
            }

            return builder.build()
        }

        primaryCategories.forEach { cat ->
            builder.addItem(
                Row.Builder()
                    .setTitle(cat.label)
                    .addText("Find nearby ${cat.label.lowercase()}")
                    .setOnClickListener {
                        startSearch(query = cat.query, categoryLabel = cat.label, immediate = true)
                    }
                    .build()
            )
        }

        if (!showMoreCategories) {
            builder.addItem(
                Row.Builder()
                    .setTitle("More")
                    .addText("Food & Drinks, Things to Do, Shopping, Services")
                    .setOnClickListener {
                        showMoreCategories = true
                        invalidate()
                    }
                    .build()
            )
        } else {
            moreCategories.forEach { cat ->
                builder.addItem(
                    Row.Builder()
                        .setTitle(cat.label)
                        .addText("Find nearby ${cat.label.lowercase()}")
                        .setOnClickListener {
                            startSearch(query = cat.query, categoryLabel = cat.label, immediate = true)
                        }
                        .build()
                )
            }
            builder.addItem(
                Row.Builder()
                    .setTitle("Less")
                    .addText("Show main categories")
                    .setOnClickListener {
                        showMoreCategories = false
                        invalidate()
                    }
                    .build()
            )
        }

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
            .setSearchHint("Search places or pick below")
            .setShowKeyboardByDefault(false)
            .setItemList(buildItemList())
            .build()
    }
}