package com.example.razornav.car

import android.content.Intent
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.annotations.RequiresCarApi
import com.example.razornav.data.SettingsManager

@RequiresCarApi(7)
class RazorNavSession : Session() {
    override fun onCreateScreen(intent: Intent): Screen {
        val settingsManager = SettingsManager(carContext)
        return if (!settingsManager.isWelcomeCompleted) {
            CarWelcomeScreen(carContext, settingsManager)
        } else {
            MainNavigationScreen(carContext)
        }
    }
}