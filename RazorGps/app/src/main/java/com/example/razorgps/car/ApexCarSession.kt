package com.example.razorgps.car

import android.content.Intent
import androidx.car.app.Screen
import androidx.car.app.Session
import com.example.razorgps.R
import com.example.razorgps.data.TokenManager
import com.mapbox.maps.extension.androidauto.MapboxCarMap
import com.mapbox.navigation.base.ExperimentalPreviewMapboxNavigationAPI
import com.mapbox.navigation.base.options.NavigationOptions
import com.mapbox.navigation.core.lifecycle.MapboxNavigationApp
import com.mapbox.navigation.ui.androidauto.MapboxCarContext
import com.mapbox.navigation.voice.api.MapboxAudioGuidance

@OptIn(ExperimentalPreviewMapboxNavigationAPI::class)
class ApexCarSession : Session() {

    private val mapboxCarMap = MapboxCarMap()
    @Suppress("unused")
    private val mapboxCarContext = MapboxCarContext(lifecycle, mapboxCarMap)

    override fun onCreateScreen(intent: Intent): Screen {
        val appContext = carContext.applicationContext
        val tokenManager = TokenManager(appContext)
        val token = tokenManager.mapboxToken.ifBlank {
            appContext.getString(R.string.mapbox_access_token)
        }

        com.mapbox.common.MapboxOptions.accessToken = token

        if (!MapboxNavigationApp.isSetup()) {
            MapboxNavigationApp.setup(
                NavigationOptions.Builder(appContext)
                    .build()
            )
        }
        MapboxNavigationApp.attach(this)

        val audioGuidance = MapboxAudioGuidance.getRegisteredInstance() ?: MapboxAudioGuidance.create()
        MapboxNavigationApp.registerObserver(audioGuidance)

        return MainNavigationScreen(carContext, mapboxCarMap)
    }
}
