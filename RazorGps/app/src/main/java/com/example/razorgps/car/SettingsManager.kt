package com.example.razorgps.data

import android.content.Context
import android.content.SharedPreferences

class SettingsManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("razor_gps_settings", Context.MODE_PRIVATE)

    var voiceGuidanceMode: String
        get() = prefs.getString("voice_mode", "ALL") ?: "ALL"
        set(value) = prefs.edit().putString("voice_mode", value).apply()

    var isDarkMode: Boolean
        get() = prefs.getBoolean("key_dark_mode", true)
        set(value) = prefs.edit().putBoolean("key_dark_mode", value).apply()

    var avoidMotorways: Boolean
        get() = prefs.getBoolean("avoid_motorways", false)
        set(value) = prefs.edit().putBoolean("avoid_motorways", value).apply()

    var avoidTolls: Boolean
        get() = prefs.getBoolean("avoid_tolls", false)
        set(value) = prefs.edit().putBoolean("avoid_tolls", value).apply()

    var speedCamerasEnabled: Boolean
        get() = prefs.getBoolean("speed_cameras", true)
        set(value) = prefs.edit().putBoolean("speed_cameras", value).apply()

    var speedAlertSounds: Boolean
        get() = prefs.getBoolean("speed_alert_sounds", true)
        set(value) = prefs.edit().putBoolean("speed_alert_sounds", value).apply()

    var is3DMapEnabled: Boolean
        get() = prefs.getBoolean("key_3d_map", true)
        set(value) = prefs.edit().putBoolean("key_3d_map", value).apply()

    var areSpeedCamerasEnabled: Boolean
        get() = prefs.getBoolean("key_speed_cameras_enabled", true)
        set(value) = prefs.edit().putBoolean("key_speed_cameras_enabled", value).apply()

    var showStreetNames: Boolean
        get() = prefs.getBoolean("key_show_street_names", true)
        set(value) = prefs.edit().putBoolean("key_show_street_names", value).apply()
}