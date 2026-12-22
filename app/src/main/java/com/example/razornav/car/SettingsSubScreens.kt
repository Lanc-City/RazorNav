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
import androidx.car.app.model.Toggle
import androidx.core.graphics.drawable.IconCompat
import com.example.razornav.data.SettingsManager
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.PlaceCandidate

data class CarSettingsCallbacks(
    val currentLocationProvider: () -> GeoPoint,
    val onMapStyleChanged: (SettingsManager.MapStyleMode, Boolean) -> Unit,
    val onThemeChanged: (Boolean) -> Unit,
    val onDarkLightsChanged: (Boolean) -> Unit,
    val onTrafficSignalsChanged: (Boolean) -> Unit,
    val onBuildings3DChanged: (Boolean) -> Unit,
    val onWazePuckChanged: (Boolean) -> Unit,
    val onJunctionCloseUpsChanged: (Boolean) -> Unit,
    val onSpeedCameraSettingsChanged: () -> Unit,
    val onSpeedAlertSettingsChanged: () -> Unit,
    val onRoutingSettingsChanged: () -> Unit = {},
    val onRoadAlertSettingsChanged: () -> Unit = {}
)

private fun CarContext.dpIcon(resId: Int): CarIcon =
    CarIcon.Builder(IconCompat.createWithResource(this, resId)).build()

private fun styleDescription(mode: SettingsManager.MapStyleMode): String = when (mode) {
    SettingsManager.MapStyleMode.DAY -> "Bright daytime style active"
    SettingsManager.MapStyleMode.DUSK -> "Warm dusk 3D style active"
    SettingsManager.MapStyleMode.NIGHT -> "Dark vector style active"
}

@RequiresCarApi(7)
class CarMapSettingsScreen(
    carContext: CarContext,
    private val settingsManager: SettingsManager,
    private val callbacks: CarSettingsCallbacks
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val isAutoStyle = settingsManager.isAutoMapStyleEnabled
        val manualMode = settingsManager.mapStyleMode
        val effectiveMode = settingsManager.resolveEffectiveMapStyleMode()
        val isDarkLightsEnabled = settingsManager.isDarkModeLightsEnabled
        val isTrafficSignalsEnabled = settingsManager.isTrafficSignalsEnabled
        val isBuildings3DEnabled = settingsManager.isBuildings3DEnabled
        val isWazePuckEnabled = settingsManager.isWazePuckOnAndroidAutoEnabled
        val intersectionIconsEnabled = settingsManager.intersectionIconsEnabled
        val roundaboutDiagramsEnabled = settingsManager.roundaboutDiagramsEnabled

        val autoMapStyleRow = Row.Builder()
            .setTitle("Automatic Map Style")
            .addText(
                if (isAutoStyle) {
                    "Auto switching by time of day (${effectiveMode.label} active)"
                } else {
                    "Manual style selection (${manualMode.label})"
                }
            )
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.isAutoMapStyleEnabled = enabled
                    val resolved = settingsManager.resolveEffectiveMapStyleMode()
                    callbacks.onMapStyleChanged(resolved, enabled)
                    callbacks.onThemeChanged(resolved == SettingsManager.MapStyleMode.NIGHT)
                    invalidate()
                }
                    .setChecked(isAutoStyle)
                    .build()
            )
            .build()

        val mapStyleRow = Row.Builder()
            .setTitle("Map Style")
            .addText(
                if (isAutoStyle) {
                    "Active: ${effectiveMode.label} (Auto on — tap for manual Day / Dusk / Night)"
                } else {
                    "Current: ${manualMode.label} — ${styleDescription(manualMode)} (Tap to switch)"
                }
            )
            .setOnClickListener {
                if (isAutoStyle) {
                    settingsManager.isAutoMapStyleEnabled = false
                    settingsManager.mapStyleMode = effectiveMode
                    callbacks.onMapStyleChanged(effectiveMode, false)
                    callbacks.onThemeChanged(effectiveMode == SettingsManager.MapStyleMode.NIGHT)
                } else {
                    val nextMode = settingsManager.cycleMapStyleMode()
                    callbacks.onMapStyleChanged(nextMode, false)
                    callbacks.onThemeChanged(nextMode == SettingsManager.MapStyleMode.NIGHT)
                }
                invalidate()
            }
            .build()

        val darkLightsRow = Row.Builder()
            .setTitle("Street Lights (Dusk & Night)")
            .addText(
                if (isDarkLightsEnabled) {
                    "Warm road light glow active in dusk and dark styles"
                } else {
                    "Dusk and night road lights hidden"
                }
            )
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.isDarkModeLightsEnabled = enabled
                    callbacks.onDarkLightsChanged(enabled)
                    invalidate()
                }
                    .setChecked(isDarkLightsEnabled)
                    .build()
            )
            .build()

        val trafficSignalsRow = Row.Builder()
            .setTitle("Traffic Signals on Map")
            .addText(if (isTrafficSignalsEnabled) "Showing signal markers along route" else "Signal markers hidden")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.isTrafficSignalsEnabled = enabled
                    callbacks.onTrafficSignalsChanged(enabled)
                    invalidate()
                }
                    .setChecked(isTrafficSignalsEnabled)
                    .build()
            )
            .build()

        val buildings3DRow = Row.Builder()
            .setTitle("3D Buildings")
            .addText(
                if (isBuildings3DEnabled) {
                    "3D buildings shown in 3D map mode"
                } else {
                    "3D buildings hidden"
                }
            )
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.isBuildings3DEnabled = enabled
                    callbacks.onBuildings3DChanged(enabled)
                    invalidate()
                }
                    .setChecked(isBuildings3DEnabled)
                    .build()
            )
            .build()

        val wazePuckRow = Row.Builder()
            .setTitle("Waze Puck on Android Auto")
            .addText(
                if (isWazePuckEnabled) {
                    "Teal Waze arrow puck on the car screen"
                } else {
                    "Default blue arrow puck on the car screen"
                }
            )
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.isWazePuckOnAndroidAutoEnabled = enabled
                    callbacks.onWazePuckChanged(enabled)
                    invalidate()
                }
                    .setChecked(isWazePuckEnabled)
                    .build()
            )
            .build()

        val intersectionIconsRow = Row.Builder()
            .setTitle("Stop signs & traffic lights")
            .addText("Show stop sign and traffic signal pins on the map.")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.intersectionIconsEnabled = enabled
                    invalidate()
                }
                    .setChecked(intersectionIconsEnabled)
                    .build()
            )
            .build()

        val roundaboutRow = Row.Builder()
            .setTitle("Roundabout exit numbers")
            .addText("Show exit numbers and roundabout icons on turns.")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.roundaboutDiagramsEnabled = enabled
                    invalidate()
                }
                    .setChecked(roundaboutDiagramsEnabled)
                    .build()
            )
            .build()

        val itemList = ItemList.Builder()
            .addItem(autoMapStyleRow)
            .addItem(mapStyleRow)
            .addItem(darkLightsRow)
            .addItem(trafficSignalsRow)
            .addItem(buildings3DRow)
            .addItem(wazePuckRow)
            .addItem(intersectionIconsRow)
            .addItem(roundaboutRow)
            .build()

        return ListTemplate.Builder()
            .setSingleList(itemList)
            .setHeader(
                Header.Builder()
                    .setTitle("Map & Display")
                    .setStartHeaderAction(Action.BACK)
                    .build()
            )
            .build()
    }
}

@RequiresCarApi(7)
class CarNavigationSettingsScreen(
    carContext: CarContext,
    private val settingsManager: SettingsManager,
    private val callbacks: CarSettingsCallbacks
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val isJunctionCloseUpsEnabled = settingsManager.isJunctionCloseUpsEnabled
        val isLaneGuidanceEnabled = settingsManager.laneGuidanceEnabled
        val speedCamerasEnabled = settingsManager.speedCamerasEnabled
        val redLightCamerasEnabled = settingsManager.redLightCamerasEnabled
        val alprCamerasEnabled = settingsManager.alprCamerasEnabled
        val speedCameraVoiceEnabled = settingsManager.speedCameraVoiceEnabled
        val isVoiceEnabled = settingsManager.isVoiceGuidanceEnabled
        val isSpeedAlertEnabled = settingsManager.isSpeedAlertEnabled
        val isSchoolAlertEnabled = settingsManager.isSchoolZoneAlertEnabled
        val isRailroadAlertEnabled = settingsManager.isRailroadAlertEnabled
        val isParkedCarPinEnabled = settingsManager.parkedCarPinEnabled
        val thresholdMph = settingsManager.speedAlertThresholdMph
        val avoidTollsEnabled = settingsManager.avoidTollsEnabled
        val avoidHighwaysEnabled = settingsManager.avoidHighwaysEnabled
        val turnNotificationEnabled = settingsManager.turnNotificationEnabled

        val avoidTollsRow = Row.Builder()
            .setTitle("Avoid tolls")
            .addText("Prefer toll-free roads when routing.")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.avoidTollsEnabled = enabled
                    callbacks.onRoutingSettingsChanged()
                    invalidate()
                }
                    .setChecked(avoidTollsEnabled)
                    .build()
            )
            .build()

        val avoidHighwaysRow = Row.Builder()
            .setTitle("Avoid highways")
            .addText("Prefer local and secondary roads over interstates.")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.avoidHighwaysEnabled = enabled
                    callbacks.onRoutingSettingsChanged()
                    invalidate()
                }
                    .setChecked(avoidHighwaysEnabled)
                    .build()
            )
            .build()

        val turnNotificationRow = Row.Builder()
            .setTitle("Next-turn notification")
            .addText("Show the next turn in a notification while you drive. Turned off, Android still shows one small silent line while RazorNav is guiding you.")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.turnNotificationEnabled = enabled
                    callbacks.onRoutingSettingsChanged()
                    invalidate()
                }
                    .setChecked(turnNotificationEnabled)
                    .build()
            )
            .build()

        val junctionCloseUpsRow = Row.Builder()
            .setTitle("Exit & ramp close-ups")
            .addText("Zoom in smoothly at highway exits, forks, and ramps.")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.isJunctionCloseUpsEnabled = enabled
                    callbacks.onJunctionCloseUpsChanged(enabled)
                    invalidate()
                }
                    .setChecked(isJunctionCloseUpsEnabled)
                    .build()
            )
            .build()

        val laneGuidanceRow = Row.Builder()
            .setTitle("Lane guidance")
            .addText("Highlight which lanes to use before turns, forks, and exits.")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.laneGuidanceEnabled = enabled
                    invalidate()
                }
                    .setChecked(isLaneGuidanceEnabled)
                    .build()
            )
            .build()

        val speedCamerasRow = Row.Builder()
            .setTitle("Speed cameras")
            .addText("Show fixed speed cameras on the map and warn ahead.")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.speedCamerasEnabled = enabled
                    callbacks.onSpeedCameraSettingsChanged()
                    invalidate()
                }
                    .setChecked(speedCamerasEnabled)
                    .build()
            )
            .build()

        val redLightCamerasRow = Row.Builder()
            .setTitle("Red-light cameras")
            .addText("Show red-light cameras on the map and warn ahead.")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.redLightCamerasEnabled = enabled
                    callbacks.onSpeedCameraSettingsChanged()
                    invalidate()
                }
                    .setChecked(redLightCamerasEnabled)
                    .build()
            )
            .build()

        val alprCamerasRow = Row.Builder()
            .setTitle("License plate readers (DeFlock)")
            .addText("Show DeFlock ALPR cameras on the map and warn ahead.")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.alprCamerasEnabled = enabled
                    callbacks.onSpeedCameraSettingsChanged()
                    invalidate()
                }
                    .setChecked(alprCamerasEnabled)
                    .build()
            )
            .build()

        val anyCameraAlertsEnabled = speedCamerasEnabled || redLightCamerasEnabled || alprCamerasEnabled
        val speedCameraVoiceRow = Row.Builder()
            .setTitle("Speed camera voice alerts")
            .addText("Speak a warning when approaching a camera.")
            .setEnabled(anyCameraAlertsEnabled)
            .setToggle(
                Toggle.Builder { enabled ->
                    if (settingsManager.speedCamerasEnabled || settingsManager.redLightCamerasEnabled || settingsManager.alprCamerasEnabled) {
                        settingsManager.speedCameraVoiceEnabled = enabled
                        callbacks.onSpeedCameraSettingsChanged()
                        invalidate()
                    }
                }
                    .setChecked(speedCameraVoiceEnabled && anyCameraAlertsEnabled)
                    .setEnabled(anyCameraAlertsEnabled)
                    .build()
            )
            .build()

        val voiceRow = Row.Builder()
            .setTitle("Voice Guidance")
            .addText(if (isVoiceEnabled) "Spoken turn alerts enabled" else "Muted")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.isVoiceGuidanceEnabled = enabled
                    invalidate()
                }
                    .setChecked(isVoiceEnabled)
                    .build()
            )
            .build()

        val speedAlertToggleRow = Row.Builder()
            .setTitle("Over-Speed Sound")
            .addText(
                if (isSpeedAlertEnabled) {
                    "Chime when exceeding limit by +$thresholdMph mph"
                } else {
                    "Sound alert off"
                }
            )
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.isSpeedAlertEnabled = enabled
                    callbacks.onSpeedAlertSettingsChanged()
                    invalidate()
                }
                    .setChecked(isSpeedAlertEnabled)
                    .build()
            )
            .build()

        val speedThresholdRow = Row.Builder()
            .setTitle("Speed Limit Buffer")
            .addText("Current: +$thresholdMph mph (Tap to cycle: 5 / 10 / 15 / 20)")
            .setImage(carContext.dpIcon(android.R.drawable.ic_dialog_alert))
            .setOnClickListener {
                settingsManager.cycleSpeedAlertThresholdMph()
                callbacks.onSpeedAlertSettingsChanged()
                invalidate()
            }
            .build()

        val schoolZoneRow = Row.Builder()
            .setTitle("School Zone Alerts")
            .addText(if (isSchoolAlertEnabled) "Alerting ahead of school zones" else "School zone alerts off")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.isSchoolZoneAlertEnabled = enabled
                    invalidate()
                }
                    .setChecked(isSchoolAlertEnabled)
                    .build()
            )
            .build()

        val railroadRow = Row.Builder()
            .setTitle("Railroad Crossing Alerts")
            .addText(if (isRailroadAlertEnabled) "Alerting ahead of rail crossings" else "Railroad crossing alerts off")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.isRailroadAlertEnabled = enabled
                    invalidate()
                }
                    .setChecked(isRailroadAlertEnabled)
                    .build()
            )
            .build()

        val parkedCarPinRow = Row.Builder()
            .setTitle("Parked car pin")
            .addText("Show the parking spot you save on the map.")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.parkedCarPinEnabled = enabled
                    invalidate()
                }
                    .setChecked(isParkedCarPinEnabled)
                    .build()
            )
            .build()

        val itemList = ItemList.Builder()
            .addItem(avoidTollsRow)
            .addItem(avoidHighwaysRow)
            .addItem(turnNotificationRow)
            .addItem(junctionCloseUpsRow)
            .addItem(laneGuidanceRow)
            .addItem(parkedCarPinRow)
            .addItem(speedCamerasRow)
            .addItem(redLightCamerasRow)
            .addItem(alprCamerasRow)
            .addItem(speedCameraVoiceRow)
            .addItem(voiceRow)
            .addItem(speedAlertToggleRow)
            .addItem(speedThresholdRow)
            .addItem(schoolZoneRow)
            .addItem(railroadRow)
            .build()

        return ListTemplate.Builder()
            .setSingleList(itemList)
            .setHeader(
                Header.Builder()
                    .setTitle("Navigation, Cameras & Alerts")
                    .setStartHeaderAction(Action.BACK)
                    .build()
            )
            .build()
    }
}

@RequiresCarApi(7)
class CarRoadAlertsSettingsScreen(
    carContext: CarContext,
    private val settingsManager: SettingsManager,
    private val callbacks: CarSettingsCallbacks
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val openDataOnly = settingsManager.isOpenDataOnlyEnabled
        val wazeAllowed = !openDataOnly
        val liveEnabled = settingsManager.isLiveWazeReportsEnabled && wazeAllowed

        fun toggleRow(
            title: String,
            subtitle: String,
            checked: Boolean,
            enabled: Boolean = liveEnabled,
            onChanged: (Boolean) -> Unit
        ): Row = Row.Builder()
            .setTitle(title)
            .addText(subtitle)
            .setEnabled(enabled)
            .setToggle(
                Toggle.Builder { value ->
                    onChanged(value)
                    callbacks.onRoadAlertSettingsChanged()
                    invalidate()
                }
                    .setChecked(checked)
                    .setEnabled(enabled)
                    .build()
            )
            .build()

        val itemList = ItemList.Builder()
            .addItem(
                toggleRow(
                    title = "Use without Google",
                    subtitle = "Skip Google-backed services. Use OpenFreeMap, Overpass and DeFlock only.",
                    checked = openDataOnly,
                    enabled = true
                ) { enabled ->
                    settingsManager.isOpenDataOnlyEnabled = enabled
                }
            )
            .addItem(
                toggleRow(
                    title = "License plate readers (DeFlock)",
                    subtitle = "Show DeFlock ALPR cameras on the map and warn ahead.",
                    checked = settingsManager.alprCamerasEnabled,
                    enabled = true
                ) { enabled ->
                    settingsManager.alprCamerasEnabled = enabled
                    callbacks.onSpeedCameraSettingsChanged()
                }
            )
            .addItem(
                toggleRow(
                    title = "Live Waze reports",
                    subtitle = if (!wazeAllowed) {
                        "Off while Use without Google is on. No Waze requests are sent."
                    } else if (liveEnabled) {
                        "Anonymous Waze road alerts and cameras. Off stops all Waze network requests."
                    } else {
                        "Off. No Waze network requests are sent."
                    },
                    checked = liveEnabled,
                    enabled = wazeAllowed
                ) { enabled ->
                    settingsManager.isLiveWazeReportsEnabled = enabled
                }
            )
            .addItem(
                toggleRow("Live traffic (Waze)", "Show live Waze traffic lines on the map.", settingsManager.isWazeTrafficEnabled) {
                    settingsManager.isWazeTrafficEnabled = it
                }
            )
            .addItem(
                toggleRow(
                    "Route traffic colors",
                    "Color matching route segments with live Waze traffic levels.",
                    settingsManager.isRouteTrafficColorsEnabled
                ) {
                    settingsManager.isRouteTrafficColorsEnabled = it
                }
            )
            .addItem(
                toggleRow("Police", "Show police reports and warn ahead.", settingsManager.isWazePoliceAlertsEnabled) {
                    settingsManager.isWazePoliceAlertsEnabled = it
                }
            )
            .addItem(
                toggleRow("Crashes", "Show crash reports and warn ahead.", settingsManager.isWazeCrashAlertsEnabled) {
                    settingsManager.isWazeCrashAlertsEnabled = it
                }
            )
            .addItem(
                toggleRow("Hazards", "Show road hazards and warn ahead.", settingsManager.isWazeHazardAlertsEnabled) {
                    settingsManager.isWazeHazardAlertsEnabled = it
                }
            )
            .addItem(
                toggleRow("Weather", "Show weather hazards and warn ahead.", settingsManager.isWazeWeatherAlertsEnabled) {
                    settingsManager.isWazeWeatherAlertsEnabled = it
                }
            )
            .addItem(
                toggleRow("Roadworks", "Show roadwork reports and warn ahead.", settingsManager.isWazeRoadworksAlertsEnabled) {
                    settingsManager.isWazeRoadworksAlertsEnabled = it
                }
            )
            .addItem(
                toggleRow("Closures", "Show road closures and warn ahead.", settingsManager.isWazeClosureAlertsEnabled) {
                    settingsManager.isWazeClosureAlertsEnabled = it
                }
            )
            .addItem(
                toggleRow("Speed cameras (Waze)", "Show Waze speed cameras and warn ahead.", settingsManager.isWazeSpeedCamerasEnabled) {
                    settingsManager.isWazeSpeedCamerasEnabled = it
                }
            )
            .addItem(
                toggleRow("Red-light cameras (Waze)", "Show Waze red-light cameras and warn ahead.", settingsManager.isWazeRedLightCamerasEnabled) {
                    settingsManager.isWazeRedLightCamerasEnabled = it
                }
            )
            .build()

        return ListTemplate.Builder()
            .setSingleList(itemList)
            .setHeader(
                Header.Builder()
                    .setTitle("Road alerts")
                    .setStartHeaderAction(Action.BACK)
                    .build()
            )
            .build()
    }
}

@RequiresCarApi(7)
class CarPlacesSettingsScreen(
    carContext: CarContext,
    private val settingsManager: SettingsManager,
    private val callbacks: CarSettingsCallbacks
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val homeTitle = settingsManager.homeLocation?.title ?: "Not set"
        val workTitle = settingsManager.workLocation?.title ?: "Not set"

        val setHomeRow = Row.Builder()
            .setTitle("Set Home (Current GPS)")
            .addText("Current: $homeTitle")
            .setImage(carContext.dpIcon(android.R.drawable.ic_menu_mylocation))
            .setOnClickListener {
                settingsManager.homeLocation = PlaceCandidate(
                    id = "home",
                    title = "Home",
                    subtitle = "Saved GPS location",
                    location = callbacks.currentLocationProvider()
                )
                invalidate()
            }
            .build()

        val setWorkRow = Row.Builder()
            .setTitle("Set Work (Current GPS)")
            .addText("Current: $workTitle")
            .setImage(carContext.dpIcon(android.R.drawable.ic_menu_compass))
            .setOnClickListener {
                settingsManager.workLocation = PlaceCandidate(
                    id = "work",
                    title = "Work",
                    subtitle = "Saved GPS location",
                    location = callbacks.currentLocationProvider()
                )
                invalidate()
            }
            .build()

        val itemList = ItemList.Builder()
            .addItem(setHomeRow)
            .addItem(setWorkRow)
            .build()

        return ListTemplate.Builder()
            .setSingleList(itemList)
            .setHeader(
                Header.Builder()
                    .setTitle("Parked Car & Places")
                    .setStartHeaderAction(Action.BACK)
                    .build()
            )
            .build()
    }
}
