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
    private val onThemeChanged: (Boolean) -> Unit = {},
    private val onDarkLightsChanged: (Boolean) -> Unit = {},
    private val onSpeedAlertSettingsChanged: () -> Unit = {}
) : Screen(carContext) {

    private fun carIconFromAndroidDrawable(resId: Int): CarIcon =
        CarIcon.Builder(IconCompat.createWithResource(carContext, resId)).build()

    override fun onGetTemplate(): Template {
        val isDark = settingsManager.isDarkMode
        val isDarkLightsEnabled = settingsManager.isDarkModeLightsEnabled
        val isVoiceEnabled = settingsManager.isVoiceGuidanceEnabled
        val isSpeedAlertEnabled = settingsManager.isSpeedAlertEnabled
        val isSchoolAlertEnabled = settingsManager.isSchoolZoneAlertEnabled
        val isRailroadAlertEnabled = settingsManager.isRailroadAlertEnabled
        val isTrafficAlertEnabled = settingsManager.isTrafficAlertEnabled
        val thresholdMph = settingsManager.speedAlertThresholdMph
        val homeTitle = settingsManager.homeLocation?.title ?: "Not set"
        val workTitle = settingsManager.workLocation?.title ?: "Not set"

        val darkModeRow = Row.Builder()
            .setTitle("Dark Map Mode")
            .addText(if (isDark) "Dark vector style active" else "Bright daytime style active")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.isDarkMode = enabled
                    onThemeChanged(enabled)
                    invalidate()
                }
                    .setChecked(isDark)
                    .build()
            )
            .build()

        val darkLightsRow = Row.Builder()
            .setTitle("Street Lights (Dark Mode)")
            .addText(
                if (isDarkLightsEnabled) {
                    "Warm road light glow active in dark mode"
                } else {
                    "Dark mode road lights hidden"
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
            .addText(if (isSchoolAlertEnabled) "Alerting within ~200m of schools" else "School zone alerts off")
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
            .addText(if (isRailroadAlertEnabled) "Alerting near rail crossings" else "Railroad crossing alerts off")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.isRailroadAlertEnabled = enabled
                    invalidate()
                }
                    .setChecked(isRailroadAlertEnabled)
                    .build()
            )
            .build()

        val trafficRow = Row.Builder()
            .setTitle("Traffic Slowdown Alerts")
            .addText(if (isTrafficAlertEnabled) "Alerting on heavy speed drops" else "Traffic slowdown alerts off")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.isTrafficAlertEnabled = enabled
                    invalidate()
                }
                    .setChecked(isTrafficAlertEnabled)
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
            .addItem(darkModeRow)
            .addItem(darkLightsRow)
            .addItem(voiceRow)
            .addItem(speedAlertToggleRow)
            .addItem(speedThresholdRow)
            .addItem(schoolZoneRow)
            .addItem(railroadRow)
            .addItem(trafficRow)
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