package com.example.razornav.car

import android.content.Intent
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.annotations.RequiresCarApi

@RequiresCarApi(7)
class RazorNavSession : Session() {
    override fun onCreateScreen(intent: Intent): Screen {
        return MainNavigationScreen(carContext)
    }
}