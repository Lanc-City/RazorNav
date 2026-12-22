package com.example.razornav.alerts

enum class AlertType {
    SPEED_LIMIT,
    SCHOOL_ZONE,
    RAILROAD_CROSSING,
    TRAFFIC_FLOW,
    LIGHT_TRAFFIC,
    HAZARD,
    ROAD_ALERT
}

interface AlertEngine {
    fun evaluateSpeed(currentSpeedMph: Double, speedLimitMph: Double?)
    fun triggerAlert(type: AlertType, message: String, playChime: Boolean = true)
    fun resetCooldowns() {}
    fun release()
}