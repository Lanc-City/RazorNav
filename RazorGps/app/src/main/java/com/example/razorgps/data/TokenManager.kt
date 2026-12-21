package com.example.razorgps.data

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class TokenManager(context: Context) {
    private val masterKey = MasterKey.Builder(context)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()

    private val sharedPreferences = EncryptedSharedPreferences.create(
        context,
        "secure_gps_prefs",
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    var mapboxToken: String
        get() = sharedPreferences.getString("MAPBOX_KEY", "") ?: ""
        set(value) {
            sharedPreferences.edit().putString("MAPBOX_KEY", value).apply()
        }

    var tomtomToken: String
        get() = sharedPreferences.getString("TOMTOM_KEY", "") ?: ""
        set(value) {
            sharedPreferences.edit().putString("TOMTOM_KEY", value).apply()
        }
}