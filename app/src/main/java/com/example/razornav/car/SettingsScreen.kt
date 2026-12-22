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
    private val onSpeedAlertSettingsChanged: () -> Unit = {}
) : Screen(carContext) {

    private fun carIconFromAndroidDrawable(resId: Int): CarIcon =
        CarIcon.Builder(IconCompat.createWithResource(carContext, resId)).build()

    private fun styleDescription(mode: SettingsManager.MapStyleMode): String = when (mode) {
        SettingsManager.MapStyleMode.DAY -> "Bright daytime style active"
        SettingsManager.MapStyleMode.DUSK -> "Warm dusk 3D style active"
        SettingsManager.MapStyleMode.NIGHT -> "Dark vector style active"
    }

    override fun onGetTemplate(): Template {
        val isAutoStyle = settingsManager.isAutoMapStyleEnabled
        val manualMode = settingsManager.mapStyleMode
        val effectiveMode = settingsManager.resolveEffectiveMapStyleMode()
        val isDarkLightsEnabled = settingsManager.isDarkModeLightsEnabled
        val isTrafficSignalsEnabled = settingsManager.isTrafficSignalsEnabled
        val isBuildings3DEnabled = settingsManager.isBuildings3DEnabled
        val isWazePuckEnabled = settingsManager.isWazePuckOnAndroidAutoEnabled
        val isVoiceEnabled = settingsManager.isVoiceGuidanceEnabled
        val isSpeedAlertEnabled = settingsManager.isSpeedAlertEnabled
        val isSchoolAlertEnabled = settingsManager.isSchoolZoneAlertEnabled
        val isRailroadAlertEnabled = settingsManager.isRailroadAlertEnabled
        val isTrafficFlowEnabled = settingsManager.isTrafficFlowAlertEnabled
        val isLightTrafficEnabled = settingsManager.isLightTrafficAlertEnabled
        val isHazardAlertEnabled = settingsManager.isHazardAlertEnabled
        val thresholdMph = settingsManager.speedAlertThresholdMph
        val homeTitle = settingsManager.homeLocation?.title ?: "Not set"
        val workTitle = settingsManager.workLocation?.title ?: "Not set"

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
                    onMapStyleChanged(resolved, enabled)
                    onThemeChanged(resolved == SettingsManager.MapStyleMode.NIGHT)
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
                    onMapStyleChanged(effectiveMode, false)
                    onThemeChanged(effectiveMode == SettingsManager.MapStyleMode.NIGHT)
                } else {
                    val nextMode = settingsManager.cycleMapStyleMode()
                    onMapStyleChanged(nextMode, false)
                    onThemeChanged(nextMode == SettingsManager.MapStyleMode.NIGHT)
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
                    onDarkLightsChanged(enabled)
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
                    onTrafficSignalsChanged(enabled)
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
                    onBuildings3DChanged(enabled)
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
                    onWazePuckChanged(enabled)
                    invalidate()
                }
                    .setChecked(isWazePuckEnabled)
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
                    onSpeedAlertSettingsChanged()
                    invalidate()
                }
                    .setChecked(isSpeedAlertEnabled)
                    .build()
            )
            .build()

        val speedThresholdRow = Row.Builder()
            .setTitle("Speed Limit Buffer")
            .addText("Current: +$thresholdMph mph (Tap to cycle: 5 / 10 / 15 / 20)")
            .setImage(carIconFromAndroidDrawable(android.R.drawable.ic_dialog_alert))
            .setOnClickListener {
                settingsManager.cycleSpeedAlertThresholdMph()
                onSpeedAlertSettingsChanged()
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

        val trafficFlowRow = Row.Builder()
            .setTitle("Traffic Flow Alerts")
            .addText(if (isTrafficFlowEnabled) "Alerting on heavy traffic slowdowns" else "Traffic flow alerts off")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.isTrafficFlowAlertEnabled = enabled
                    invalidate()
                }
                    .setChecked(isTrafficFlowEnabled)
                    .build()
            )
            .build()

        val lightTrafficRow = Row.Builder()
            .setTitle("Light Traffic Alerts")
            .addText(if (isLightTrafficEnabled) "Alerting on mild/light slowdowns" else "Light traffic alerts off")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.isLightTrafficAlertEnabled = enabled
                    invalidate()
                }
                    .setChecked(isLightTrafficEnabled)
                    .build()
            )
            .build()

        val hazardReportsRow = Row.Builder()
            .setTitle("Hazard Report Alerts")
            .addText(if (isHazardAlertEnabled) "Alerting on reported road hazards" else "Hazard report alerts off")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.isHazardAlertEnabled = enabled
                    invalidate()
                }
                    .setChecked(isHazardAlertEnabled)
                    .build()
            )
            .build()

        val setHomeRow = Row.Builder()
            .setTitle("Set Home (Current GPS)")
            .addText("Current: $homeTitle")
            .setImage(carIconFromAndroidDrawable(android.R.drawable.ic_menu_mylocation))
            .setOnClickListener {
                settingsManager.homeLocation = PlaceCandidate(
                    id = "home",
                    title = "Home",
                    subtitle = "Saved GPS location",
                    location = currentLocationProvider()
                )
                invalidate()
            }
            .build()

        val setWorkRow = Row.Builder()
            .setTitle("Set Work (Current GPS)")
            .addText("Current: $workTitle")
            .setImage(carIconFromAndroidDrawable(android.R.drawable.ic_menu_compass))
            .setOnClickListener {
                settingsManager.workLocation = PlaceCandidate(
                    id = "work",
                    title = "Work",
                    subtitle = "Saved GPS location",
                    location = currentLocationProvider()
                )
                invalidate()
            }
            .build()

        val itemList = ItemList.Builder()
            .addItem(autoMapStyleRow)
            .addItem(mapStyleRow)
            .addItem(darkLightsRow)
            .addItem(trafficSignalsRow)
            .addItem(buildings3DRow)
            .addItem(wazePuckRow)
            .addItem(voiceRow)
            .addItem(speedAlertToggleRow)
            .addItem(speedThresholdRow)
            .addItem(schoolZoneRow)
            .addItem(railroadRow)
            .addItem(trafficFlowRow)
            .addItem(lightTrafficRow)
            .addItem(hazardReportsRow)
            .addItem(setHomeRow)
            .addItem(setWorkRow)
            .build()

        val header = Header.Builder()
            .setTitle("Settings")
            .setStartHeaderAction(Action.BACK)
            .build()

        return ListTemplate.Builder()
            .setSingleList(itemList)
            .setHeader(header)
            .build()
    }
}