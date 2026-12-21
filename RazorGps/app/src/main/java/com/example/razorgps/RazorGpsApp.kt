package com.example.razorgps

import android.app.Application
import com.example.razorgps.data.TokenManager
import com.mapbox.common.MapboxOptions

class RazorGpsApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val tokenManager = TokenManager(this)
        val token = tokenManager.mapboxToken
        val fallbackToken = getString(R.string.mapbox_access_token)
        MapboxOptions.accessToken = token.ifBlank { fallbackToken }
    }
}