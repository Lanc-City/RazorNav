package com.example.razorgps.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.annotations.RequiresCarApi
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MapController
import androidx.car.app.navigation.model.MapWithContentTemplate
import java.util.Locale

@RequiresCarApi(7)
class RoutePreviewScreen(
    carContext: CarContext,
    private val destName: String,
    private val address: String,
    private val distanceMeters: Double,
    private val durationSeconds: Int,
    private val onStartNavigation: () -> Unit
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val distanceMiles = String.format(Locale.US, "%.1f miles", distanceMeters * 0.000621371)
        val durationMinutes = durationSeconds / 60
        val timeText = if (durationMinutes < 1) "< 1 min" else "$durationMinutes mins"

        val startAction = Action.Builder()
            .setTitle("Start Navigation")
            .setBackgroundColor(androidx.car.app.model.CarColor.PRIMARY)
            .setOnClickListener {
                onStartNavigation()
            }
            .build()

        val itemList = ItemList.Builder()
            .addItem(
                Row.Builder()
                    .setTitle(destName)
                    .addText("$address\n$distanceMiles • $timeText")
                    .build()
            )
            .addItem(
                Row.Builder()
                    .setTitle("Start Route")
                    .addText("Tap to begin turn-by-turn guidance")
                    .setOnClickListener {
                        onStartNavigation()
                    }
                    .build()
            )
            .build()

        val header = Header.Builder()
            .setTitle("Route Preview")
            .setStartHeaderAction(Action.BACK)
            .addEndHeaderAction(startAction)
            .build()

        return MapWithContentTemplate.Builder()
            .setContentTemplate(
                ListTemplate.Builder()
                    .setSingleList(itemList)
                    .setHeader(header)
                    .build()
            )
            .setMapController(MapController.Builder().build())
            .build()
    }
}