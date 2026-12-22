package com.example.razornav.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.annotations.RequiresCarApi
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import com.example.razornav.data.SettingsManager
import com.example.razornav.routing.GeoPoint

@RequiresCarApi(7)
class SettingsScreen(
    carContext: CarContext,
    private val settingsManager: SettingsManager = SettingsManager(carContext),
    private val currentLocationProvider: () -> GeoPoint = { GeoPoint(40.0379, -76.3055) },
    private val onMapStyleChanged: (SettingsManager.MapStyleMode, Boolean) -> Unit = { _, _ -> },
    private val onThemeChanged: (Boolean) -> Unit = {},
    private val onDarkLightsChanged: (Boolean) -> Unit = {},
    private val onTrafficSignalsChanged: (Boolean) -> Unit = {},
    private val onBuildings3DChanged: (Boolean) -> Unit = {},
    private val onWazePuckChanged: (Boolean) -> Unit = {},
    private val onJunctionCloseUpsChanged: (Boolean) -> Unit = {},
    private val onSpeedCameraSettingsChanged: () -> Unit = {},
    private val onSpeedAlertSettingsChanged: () -> Unit = {},
    private val onRoutingSettingsChanged: () -> Unit = {},
    private val onRoadAlertSettingsChanged: () -> Unit = {}
) : Screen(carContext) {

    private val callbacks = CarSettingsCallbacks(
        currentLocationProvider = currentLocationProvider,
        onMapStyleChanged = onMapStyleChanged,
        onThemeChanged = onThemeChanged,
        onDarkLightsChanged = onDarkLightsChanged,
        onTrafficSignalsChanged = onTrafficSignalsChanged,
        onBuildings3DChanged = onBuildings3DChanged,
        onWazePuckChanged = onWazePuckChanged,
        onJunctionCloseUpsChanged = onJunctionCloseUpsChanged,
        onSpeedCameraSettingsChanged = onSpeedCameraSettingsChanged,
        onSpeedAlertSettingsChanged = onSpeedAlertSettingsChanged,
        onRoutingSettingsChanged = onRoutingSettingsChanged,
        onRoadAlertSettingsChanged = onRoadAlertSettingsChanged
    )

    override fun onGetTemplate(): Template {
        val mapRow = Row.Builder()
            .setTitle("Map & Display")
            .addText("Map style, street lights, 3D buildings, signals, puck")
            .setOnClickListener {
                screenManager.push(
                    CarMapSettingsScreen(carContext, settingsManager, callbacks)
                )
            }
            .build()

        val navigationRow = Row.Builder()
            .setTitle("Navigation, Cameras & Alerts")
            .addText("Close-ups, lanes, cameras, road alerts, voice, speed")
            .setOnClickListener {
                screenManager.push(
                    CarNavigationSettingsScreen(carContext, settingsManager, callbacks)
                )
            }
            .build()

        val roadAlertsRow = Row.Builder()
            .setTitle("Road alerts")
            .addText("Live Waze reports, police, hazards, cameras, traffic")
            .setOnClickListener {
                screenManager.push(
                    CarRoadAlertsSettingsScreen(carContext, settingsManager, callbacks)
                )
            }
            .build()

        val placesRow = Row.Builder()
            .setTitle("Parked Car & Places")
            .addText("Parked car pin, home and work")
            .setOnClickListener {
                screenManager.push(
                    CarPlacesSettingsScreen(carContext, settingsManager, callbacks)
                )
            }
            .build()

        val header = Header.Builder()
            .setTitle("Settings")
            .setStartHeaderAction(Action.BACK)
            .build()

        return ListTemplate.Builder()
            .setSingleList(
                ItemList.Builder()
                    .addItem(mapRow)
                    .addItem(navigationRow)
                    .addItem(roadAlertsRow)
                    .addItem(placesRow)
                    .build()
            )
            .setHeader(header)
            .build()
    }
}
