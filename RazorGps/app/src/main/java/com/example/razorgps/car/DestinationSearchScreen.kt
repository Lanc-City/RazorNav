package com.example.razorgps.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.SearchTemplate.SearchCallback
import androidx.car.app.model.Template
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class DestinationSearchScreen(
    carContext: CarContext,
    private val searchClient: HybridSearchClient,
    private val currentLat: Double,
    private val currentLon: Double,
    private val onRouteSelected: (Double, Double, String, String) -> Unit,
) : Screen(carContext), SearchCallback {

    private var searchResults: List<HybridSearchClient.SearchResult> = emptyList()
    private val scope = CoroutineScope(Dispatchers.Main)

    override fun onGetTemplate(): Template {
        val builder = ItemList.Builder()

        searchResults.forEach { result ->
            val distanceStr = String.format("%.1f mi", result.distanceMiles)
            val addressWithDistance = if (result.address.isNotBlank()) {
                "$distanceStr • ${result.address}"
            } else {
                distanceStr
            }

            builder.addItem(
                Row.Builder()
                    .setTitle(result.name)
                    .addText(addressWithDistance)
                    .setOnClickListener {
                        onRouteSelected(result.lat, result.lon, result.name, result.address)
                    }
                    .build()
            )
        }

        return SearchTemplate.Builder(this)
            .setSearchHint("Search destination...")
            .setShowKeyboardByDefault(true)
            .setHeaderAction(Action.BACK)
            .setItemList(builder.build())
            .build()
    }

    override fun onSearchTextChanged(searchText: String) {
        scope.launch {
            searchResults = searchClient.searchPlaces(searchText, currentLat, currentLon)
            invalidate()
        }
    }

    override fun onSearchSubmitted(searchText: String) {
        onSearchTextChanged(searchText)
    }
}
