package com.example.razornav.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.annotations.RequiresCarApi
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import com.example.razornav.data.SettingsManager
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.PlaceCandidate

@RequiresCarApi(7)
class SavedPlacesScreen(
    carContext: CarContext,
    private val settingsManager: SettingsManager = SettingsManager(carContext),
    private val currentLocationProvider: () -> GeoPoint,
    private val onPlaceSelected: (PlaceCandidate) -> Unit
) : Screen(carContext) {

    private fun carIconFromAndroidDrawable(resId: Int): CarIcon =
        CarIcon.Builder(IconCompat.createWithResource(carContext, resId)).build()

    override fun onGetTemplate(): Template {
        val listBuilder = ItemList.Builder()

        val home = settingsManager.homeLocation
        listBuilder.addItem(
            Row.Builder()
                .setTitle("Home")
                .addText(
                    home?.let { "${it.title} (${it.subtitle.ifBlank { "Saved" }})" }
                        ?: "Not set — tap to save current location"
                )
                .setImage(carIconFromAndroidDrawable(android.R.drawable.ic_menu_mylocation))
                .setOnClickListener {
                    if (home != null) {
                        onPlaceSelected(home)
                        finish()
                    } else {
                        val here = currentLocationProvider()
                        settingsManager.homeLocation = PlaceCandidate(
                            id = "home",
                            title = "Home",
                            subtitle = "Saved location",
                            location = here
                        )
                        invalidate()
                    }
                }
                .build()
        )

        val work = settingsManager.workLocation
        listBuilder.addItem(
            Row.Builder()
                .setTitle("Work")
                .addText(
                    work?.let { "${it.title} (${it.subtitle.ifBlank { "Saved" }})" }
                        ?: "Not set — tap to save current location"
                )
                .setImage(carIconFromAndroidDrawable(android.R.drawable.ic_menu_compass))
                .setOnClickListener {
                    if (work != null) {
                        onPlaceSelected(work)
                        finish()
                    } else {
                        val here = currentLocationProvider()
                        settingsManager.workLocation = PlaceCandidate(
                            id = "work",
                            title = "Work",
                            subtitle = "Saved location",
                            location = here
                        )
                        invalidate()
                    }
                }
                .build()
        )

        settingsManager.getFavorites().forEach { fav ->
            listBuilder.addItem(
                Row.Builder()
                    .setTitle("★ ${fav.title}")
                    .addText(fav.subtitle.ifBlank { "Favorite destination" })
                    .addAction(
                        Action.Builder()
                            .setTitle("Unstar")
                            .setOnClickListener {
                                settingsManager.toggleFavorite(fav)
                                invalidate()
                            }
                            .build()
                    )
                    .setOnClickListener {
                        onPlaceSelected(fav)
                        finish()
                    }
                    .build()
            )
        }

        settingsManager.getRecentPlaces().forEach { recent ->
            val isFav = settingsManager.isFavorite(recent)
            val starPrefix = if (isFav) "★ " else ""
            listBuilder.addItem(
                Row.Builder()
                    .setTitle("$starPrefix${recent.title}")
                    .addText(recent.subtitle.ifBlank { "Recent destination" })
                    .addAction(
                        Action.Builder()
                            .setTitle(if (isFav) "Unstar" else "Save")
                            .setOnClickListener {
                                settingsManager.toggleFavorite(recent)
                                invalidate()
                            }
                            .build()
                    )
                    .setOnClickListener {
                        onPlaceSelected(recent)
                        finish()
                    }
                    .build()
            )
        }

        val header = Header.Builder()
            .setTitle("Saved & Recent")
            .setStartHeaderAction(Action.BACK)
            .build()

        return ListTemplate.Builder()
            .setSingleList(listBuilder.build())
            .setHeader(header)
            .build()
    }
}