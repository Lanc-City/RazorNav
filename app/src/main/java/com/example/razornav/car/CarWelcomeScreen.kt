package com.example.razornav.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.Toggle
import androidx.car.app.model.ListTemplate
import com.example.razornav.data.SettingsManager

/**
 * First-run welcome on Android Auto. It shows the same calm, zero-account
 * choices as the phone screen and uses no sign-in or Play Services network call.
 */
class CarWelcomeScreen(
    carContext: CarContext,
    private val settingsManager: SettingsManager = SettingsManager(carContext)
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val openOnly = settingsManager.isOpenDataOnlyEnabled
        val liveWaze = settingsManager.isLiveWazeReportsEnabled

        val infoRow = Row.Builder()
            .setTitle("Welcome to RazorNav")
            .addText("Maps, cameras and directions with no account and no tracking.")
            .addText("On this phone: saved places, settings and camera cache. Leaves this phone: OpenFreeMap tiles, Overpass roads and cameras, DeFlock plate readers, and anonymous Waze reports only if turned on.")
            .build()

        val openRow = Row.Builder()
            .setTitle("Use without Google")
            .addText("Skip Google-backed services. Use OpenFreeMap, Overpass and DeFlock only.")
            .setToggle(
                Toggle.Builder { enabled ->
                    settingsManager.isOpenDataOnlyEnabled = enabled
                    invalidate()
                }
                    .setChecked(openOnly)
                    .build()
            )
            .build()

        val wazeRow = Row.Builder()
            .setTitle("Live Waze reports")
            .addText(
                if (openOnly) "Off while Use without Google is on."
                else "Anonymous Waze alerts and cameras. Off sends no Waze requests."
            )
            .setEnabled(!openOnly)
            .setToggle(
                Toggle.Builder { enabled ->
                    if (!settingsManager.isOpenDataOnlyEnabled) {
                        settingsManager.isLiveWazeReportsEnabled = enabled
                        invalidate()
                    }
                }
                    .setChecked(liveWaze && !openOnly)
                    .setEnabled(!openOnly)
                    .build()
            )
            .build()

        val startRow = Row.Builder()
            .setTitle("Get started")
            .addText("You can change both switches any time in Settings.")
            .setOnClickListener {
                settingsManager.isWelcomeCompleted = true
                screenManager.push(MainNavigationScreen(carContext))
            }
            .build()

        val list = ItemList.Builder()
            .addItem(infoRow)
            .addItem(openRow)
            .addItem(wazeRow)
            .addItem(startRow)
            .build()

        return ListTemplate.Builder()
            .setSingleList(list)
            .setHeader(
                Header.Builder()
                    .setTitle("Welcome")
                    .build()
            )
            .build()
    }
}
