package com.example.razornav.map

import android.content.Context
import android.graphics.Rect
import android.widget.FrameLayout
import com.example.razornav.data.SettingsManager
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.PlaceCandidate
import com.example.razornav.routing.RoadFeature

interface CarMapEngine {
    fun attachMapView(
        container: FrameLayout,
        displayContext: Context,
        width: Int,
        height: Int
    )
    fun detachMapView()
    fun updateVisibleArea(visibleArea: Rect) {}
    fun updateLocation(latitude: Double, longitude: Double, bearing: Float?)
    fun updateSpeedTelemetry(speedMph: Double?, speedLimitMph: Double?)
    fun setSpeedAlertThresholdMph(thresholdMph: Int)
    fun setSpeedAlertEnabled(enabled: Boolean) {}
    fun updateTripBanner(
        active: Boolean,
        etaText: String? = null,
        summaryText: String? = null,
        destinationText: String? = null
    ) {}
    fun setRoute(waypoints: List<GeoPoint>)
    fun clearRoute()
    fun setTrafficSignals(signals: List<GeoPoint>) {}
    fun setIntersectionControls(controls: List<RoadFeature>) {}
    fun setIntersectionIconsEnabled(enabled: Boolean) {}
    fun setTrafficSignalsEnabled(enabled: Boolean) {}
    fun setRouteTrafficColorsEnabled(enabled: Boolean) {}
    fun setParkedCar(pin: ParkedCarPin?) {}
    fun setSavedPlaces(home: PlaceCandidate?, work: PlaceCandidate?)
    fun fitBounds(points: List<GeoPoint>)
    fun updateTurnBanner(instruction: String?, distanceText: String?)
    fun panBy(dx: Float, dy: Float) {}
    fun zoomBy(zoomDelta: Double) {}
    fun zoomIn()
    fun zoomOut()
    fun recenter()
    fun setMapStyleMode(mode: SettingsManager.MapStyleMode) {
        setDarkMode(mode == SettingsManager.MapStyleMode.NIGHT)
    }
    fun setAutoMapStyleEnabled(enabled: Boolean) {}
    fun setDarkMode(enabled: Boolean)
    fun setDarkModeLightsEnabled(enabled: Boolean)
    fun setBuildings3DEnabled(enabled: Boolean) {}
    fun setWazePuckOnCarEnabled(enabled: Boolean) {}
    fun destroy()
}