package com.example.razorgps.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.annotations.RequiresCarApi
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.Toggle
import androidx.car.app.model.ListTemplate
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.razorgps.data.SettingsManager
import com.mapbox.navigation.voice.api.MapboxAudioGuidance
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@RequiresCarApi(7)
class SettingsScreen(carContext: CarContext) : Screen(carContext) {
    private val settingsManager = SettingsManager(carContext)

    init {
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                val guidance = try { MapboxAudioGuidance.getRegisteredInstance() } catch (_: Exception) { null }
                guidance?.stateFlow()
                    ?.map { it.isMuted }
                    ?.distinctUntilChanged()
                    ?.collect { invalidate() }
            }
        }
    }

    override fun onGetTemplate(): Template {
        val itemListBuilder = ItemList.Builder()
        val currentAudioGuidance = try { MapboxAudioGuidance.getRegisteredInstance() } catch (_: Exception) { null }
        val isMuted = currentAudioGuidance?.stateFlow()?.value?.isMuted ?: (settingsManager.voiceGuidanceMode == "NONE")

        // 1. Voice Guidance Toggle
        itemListBuilder.addItem(
            Row.Builder()
                .setTitle("Voice Guidance")
                .addText(if (isMuted) "Audio instructions muted" else "Audio instructions active")
                .setToggle(
                    Toggle.Builder { enabled ->
                        val guidance = try { MapboxAudioGuidance.getRegisteredInstance() } catch (_: Exception) { null }
                        if (guidance != null) {
                            if (enabled) guidance.unmute() else guidance.mute()
                        }
                        settingsManager.voiceGuidanceMode = if (enabled) "ALL" else "NONE"
                        invalidate()
                    }.setChecked(!isMuted).build()
                )
                .build()
        )

        // 2. Dark Mode Toggle
        itemListBuilder.addItem(
            Row.Builder()
                .setTitle("Dark Mode")
                .addText("Switch between day and night map styles")
                .setToggle(
                    Toggle.Builder { isChecked ->
                        settingsManager.isDarkMode = isChecked
                        invalidate()
                    }.setChecked(settingsManager.isDarkMode).build()
                )
                .build()
        )

        // 3. 3D Map View Toggle
        itemListBuilder.addItem(
            Row.Builder()
                .setTitle("3D Building & Pitch View")
                .addText("Enable 3D camera perspective and pitch")
                .setToggle(
                    Toggle.Builder { isChecked ->
                        settingsManager.is3DMapEnabled = isChecked
                        invalidate()
                    }.setChecked(settingsManager.is3DMapEnabled).build()
                )
                .build()
        )

        // 4. Street Names Banner Toggle
        itemListBuilder.addItem(
            Row.Builder()
                .setTitle("Show Street Names")
                .addText("Display current road label at bottom of map")
                .setToggle(
                    Toggle.Builder { isChecked ->
                        settingsManager.showStreetNames = isChecked
                        invalidate()
                    }.setChecked(settingsManager.showStreetNames).build()
                )
                .build()
        )

        // 5. Avoid Motorways Toggle
        itemListBuilder.addItem(
            Row.Builder()
                .setTitle("Avoid Motorways")
                .addText("Route around highways")
                .setToggle(
                    Toggle.Builder { isChecked ->
                        settingsManager.avoidMotorways = isChecked
                        invalidate()
                    }.setChecked(settingsManager.avoidMotorways).build()
                )
                .build()
        )

        // 6. Avoid Toll Roads Toggle
        itemListBuilder.addItem(
            Row.Builder()
                .setTitle("Avoid Toll Roads")
                .addText("Route around toll booths")
                .setToggle(
                    Toggle.Builder { isChecked ->
                        settingsManager.avoidTolls = isChecked
                        invalidate()
                    }.setChecked(settingsManager.avoidTolls).build()
                )
                .build()
        )

        // 7. Speed & Camera Alerts Toggle
        itemListBuilder.addItem(
            Row.Builder()
                .setTitle("Speed & Camera Alerts")
                .addText("Enable stock speed limit and camera warnings")
                .setToggle(
                    Toggle.Builder { isChecked ->
                        settingsManager.areSpeedCamerasEnabled = isChecked
                        settingsManager.speedCamerasEnabled = isChecked
                        invalidate()
                    }.setChecked(settingsManager.areSpeedCamerasEnabled).build()
                )
                .build()
        )

        return ListTemplate.Builder()
            .setTitle("Razor Nav Settings")
            .setHeaderAction(Action.BACK)
            .setSingleList(itemListBuilder.build())
            .build()
    }
}

