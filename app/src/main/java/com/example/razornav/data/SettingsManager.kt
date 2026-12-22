package com.example.razornav.data

import android.content.Context
import androidx.core.content.edit
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.PlaceCandidate
import com.example.razornav.routing.WazeAlertCategory
import java.util.Calendar
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

class SettingsManager(context: Context) {

    enum class MapStyleMode(val prefValue: String, val label: String) {
        DAY("day", "Day"),
        DUSK("dusk", "Dusk"),
        NIGHT("night", "Night");

        fun next(): MapStyleMode = entries[(ordinal + 1) % entries.size]

        companion object {
            fun fromPref(raw: String?): MapStyleMode =
                entries.firstOrNull { it.prefValue.equals(raw, ignoreCase = true) } ?: DAY
        }
    }

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    private val welcomeStore = WelcomeStateStore(
        read = { key, default -> prefs.getBoolean(key, default) },
        write = { key, value -> prefs.edit { putBoolean(key, value) } }
    )

    /** First-run welcome screen completion. */
    var isWelcomeCompleted: Boolean
        get() = welcomeStore.completed
        set(value) { welcomeStore.completed = value }

    /** "Use without Google": skip Google-backed calls, keep OpenFreeMap/Overpass/DeFlock. */
    var isOpenDataOnlyEnabled: Boolean
        get() = welcomeStore.openDataOnly
        set(value) {
            welcomeStore.openDataOnly = value
        }

    fun completeWelcome(openDataOnly: Boolean, liveWazeReports: Boolean) {
        welcomeStore.complete(openDataOnly, liveWazeReports)
    }

    fun registerChangeListener(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterChangeListener(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    var mapStyleMode: MapStyleMode
        get() {
            val saved = prefs.getString(KEY_MAP_STYLE_MODE, null)
            if (saved != null) return MapStyleMode.fromPref(saved)
            return if (prefs.getBoolean(KEY_DARK_MODE, false)) MapStyleMode.NIGHT else MapStyleMode.DAY
        }
        set(value) {
            prefs.edit {
                putString(KEY_MAP_STYLE_MODE, value.prefValue)
                putBoolean(KEY_DARK_MODE, value == MapStyleMode.NIGHT)
            }
        }

    var isAutoMapStyleEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_MAP_STYLE, false)
        set(value) = prefs.edit { putBoolean(KEY_AUTO_MAP_STYLE, value) }

    var isDarkMode: Boolean
        get() = resolveEffectiveMapStyleMode() == MapStyleMode.NIGHT
        set(value) {
            mapStyleMode = if (value) MapStyleMode.NIGHT else MapStyleMode.DAY
        }

    fun resolveEffectiveMapStyleMode(nowMillis: Long = System.currentTimeMillis()): MapStyleMode {
        if (!isAutoMapStyleEnabled) return mapStyleMode
        val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val minutesOfDay = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        return when {
            minutesOfDay in (6 * 60)..(6 * 60 + 59) -> MapStyleMode.DUSK
            minutesOfDay in (7 * 60)..(17 * 60 + 29) -> MapStyleMode.DAY
            minutesOfDay in (17 * 60 + 30)..(19 * 60 + 29) -> MapStyleMode.DUSK
            else -> MapStyleMode.NIGHT
        }
    }

    fun cycleMapStyleMode(): MapStyleMode {
        val next = mapStyleMode.next()
        mapStyleMode = next
        return next
    }

    var isDarkModeLightsEnabled: Boolean
        get() = prefs.getBoolean(KEY_DARK_MODE_LIGHTS, true)
        set(value) = prefs.edit { putBoolean(KEY_DARK_MODE_LIGHTS, value) }

    var isTrafficSignalsEnabled: Boolean
        get() = prefs.getBoolean(KEY_TRAFFIC_SIGNALS_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_TRAFFIC_SIGNALS_ENABLED, value) }

    var isBuildings3DEnabled: Boolean
        get() = prefs.getBoolean(KEY_BUILDINGS_3D_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_BUILDINGS_3D_ENABLED, value) }

    /** Phone map 2D/3D button. 3D tilts the driving view; 2D sets pitch to 0°. */
    var isPhoneMap3DEnabled: Boolean
        get() = prefs.getBoolean(KEY_PHONE_MAP_3D_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_PHONE_MAP_3D_ENABLED, value) }

    var isWazePuckOnAndroidAutoEnabled: Boolean
        get() = prefs.getBoolean(KEY_WAZE_PUCK_ON_ANDROID_AUTO, false)
        set(value) = prefs.edit { putBoolean(KEY_WAZE_PUCK_ON_ANDROID_AUTO, value) }

    var isJunctionCloseUpsEnabled: Boolean
        get() = prefs.getBoolean(KEY_JUNCTION_CLOSE_UPS_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_JUNCTION_CLOSE_UPS_ENABLED, value) }

    var laneGuidanceEnabled: Boolean
        get() = prefs.getBoolean(KEY_LANE_GUIDANCE_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_LANE_GUIDANCE_ENABLED, value) }

    var isVoiceGuidanceEnabled: Boolean
        get() = prefs.getBoolean(KEY_VOICE_GUIDANCE, true)
        set(value) = prefs.edit { putBoolean(KEY_VOICE_GUIDANCE, value) }

    var avoidTollsEnabled: Boolean
        get() = prefs.getBoolean(KEY_AVOID_TOLLS_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_AVOID_TOLLS_ENABLED, value) }

    var avoidHighwaysEnabled: Boolean
        get() = prefs.getBoolean(KEY_AVOID_HIGHWAYS_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_AVOID_HIGHWAYS_ENABLED, value) }

    var turnNotificationEnabled: Boolean
        get() = prefs.getBoolean(KEY_TURN_NOTIFICATION_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_TURN_NOTIFICATION_ENABLED, value) }

    var speedCamerasEnabled: Boolean
        get() = prefs.getBoolean(KEY_SPEED_CAMERAS_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_SPEED_CAMERAS_ENABLED, value) }

    var speedCameraVoiceEnabled: Boolean
        get() = prefs.getBoolean(KEY_SPEED_CAMERA_VOICE_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_SPEED_CAMERA_VOICE_ENABLED, value) }

    var redLightCamerasEnabled: Boolean
        get() = prefs.getBoolean(KEY_RED_LIGHT_CAMERAS_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_RED_LIGHT_CAMERAS_ENABLED, value) }

    /** DeFlock license-plate readers (ALPR) from OpenStreetMap/Overpass. */
    var alprCamerasEnabled: Boolean
        get() = prefs.getBoolean(KEY_ALPR_CAMERAS_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_ALPR_CAMERAS_ENABLED, value) }

    /** Master privacy switch. Off stops all Waze network requests. */
    var isLiveWazeReportsEnabled: Boolean
        get() = welcomeStore.liveWazeReports
        set(value) { welcomeStore.liveWazeReports = value }

    /** True only when Waze is allowed: switch on and not in open-data-only mode. */
    val isWazeLiveActive: Boolean
        get() = isLiveWazeReportsEnabled && !isOpenDataOnlyEnabled

    var isWazeTrafficEnabled: Boolean
        get() = prefs.getBoolean(KEY_WAZE_TRAFFIC_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_WAZE_TRAFFIC_ENABLED, value) }

    /** Colors matching route segments from live Waze traffic jams. */
    var isRouteTrafficColorsEnabled: Boolean
        get() = prefs.getBoolean(KEY_ROUTE_TRAFFIC_COLORS_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_ROUTE_TRAFFIC_COLORS_ENABLED, value) }

    var isWazePoliceAlertsEnabled: Boolean
        get() = prefs.getBoolean(KEY_WAZE_POLICE_ALERTS_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_WAZE_POLICE_ALERTS_ENABLED, value) }

    var isWazeCrashAlertsEnabled: Boolean
        get() = prefs.getBoolean(KEY_WAZE_CRASH_ALERTS_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_WAZE_CRASH_ALERTS_ENABLED, value) }

    var isWazeHazardAlertsEnabled: Boolean
        get() = prefs.getBoolean(KEY_WAZE_HAZARD_ALERTS_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_WAZE_HAZARD_ALERTS_ENABLED, value) }

    var isWazeWeatherAlertsEnabled: Boolean
        get() = prefs.getBoolean(KEY_WAZE_WEATHER_ALERTS_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_WAZE_WEATHER_ALERTS_ENABLED, value) }

    var isWazeRoadworksAlertsEnabled: Boolean
        get() = prefs.getBoolean(KEY_WAZE_ROADWORKS_ALERTS_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_WAZE_ROADWORKS_ALERTS_ENABLED, value) }

    var isWazeClosureAlertsEnabled: Boolean
        get() = prefs.getBoolean(KEY_WAZE_CLOSURE_ALERTS_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_WAZE_CLOSURE_ALERTS_ENABLED, value) }

    var isWazeSpeedCamerasEnabled: Boolean
        get() = prefs.getBoolean(KEY_WAZE_SPEED_CAMERAS_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_WAZE_SPEED_CAMERAS_ENABLED, value) }

    var isWazeRedLightCamerasEnabled: Boolean
        get() = prefs.getBoolean(KEY_WAZE_RED_LIGHT_CAMERAS_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_WAZE_RED_LIGHT_CAMERAS_ENABLED, value) }

    fun hasAnyWazeCategoryEnabled(): Boolean = enabledWazeCategories().isNotEmpty()

    fun hasAnyWazeFeedEnabled(): Boolean =
        isWazeLiveActive &&
            (enabledWazeCategories().isNotEmpty() || isWazeTrafficEnabled)

    fun enabledWazeCategories(): Set<WazeAlertCategory> {
        if (!isLiveWazeReportsEnabled || isOpenDataOnlyEnabled) return emptySet()
        val enabled = mutableSetOf<WazeAlertCategory>()
        if (isWazePoliceAlertsEnabled) enabled.add(WazeAlertCategory.POLICE)
        if (isWazeCrashAlertsEnabled) enabled.add(WazeAlertCategory.CRASH)
        if (isWazeHazardAlertsEnabled) enabled.add(WazeAlertCategory.HAZARD)
        if (isWazeWeatherAlertsEnabled) enabled.add(WazeAlertCategory.WEATHER)
        if (isWazeRoadworksAlertsEnabled) enabled.add(WazeAlertCategory.ROADWORKS)
        if (isWazeClosureAlertsEnabled) enabled.add(WazeAlertCategory.CLOSURE)
        if (isWazeSpeedCamerasEnabled) enabled.add(WazeAlertCategory.SPEED_CAMERA)
        if (isWazeRedLightCamerasEnabled) enabled.add(WazeAlertCategory.RED_LIGHT_CAMERA)
        return enabled
    }

    var isSpeedAlertEnabled: Boolean
        get() = prefs.getBoolean(KEY_SPEED_ALERT_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_SPEED_ALERT_ENABLED, value) }

    var isSchoolZoneAlertEnabled: Boolean
        get() = prefs.getBoolean(KEY_SCHOOL_ZONE_ALERT_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_SCHOOL_ZONE_ALERT_ENABLED, value) }

    var isRailroadAlertEnabled: Boolean
        get() = prefs.getBoolean(KEY_RAILROAD_ALERT_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_RAILROAD_ALERT_ENABLED, value) }

    var intersectionIconsEnabled: Boolean
        get() = prefs.getBoolean(KEY_INTERSECTION_ICONS_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_INTERSECTION_ICONS_ENABLED, value) }

    var roundaboutDiagramsEnabled: Boolean
        get() = prefs.getBoolean(KEY_ROUNDABOUT_DIAGRAMS_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_ROUNDABOUT_DIAGRAMS_ENABLED, value) }

    var parkedCarPinEnabled: Boolean
        get() = prefs.getBoolean(KEY_PARKED_CAR_PIN_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_PARKED_CAR_PIN_ENABLED, value) }

    var speedAlertThresholdMph: Int
        get() {
            val saved = prefs.getInt(KEY_SPEED_ALERT_THRESHOLD_MPH, DEFAULT_SPEED_THRESHOLD_MPH)
            return if (saved in SPEED_THRESHOLDS_MPH) saved else DEFAULT_SPEED_THRESHOLD_MPH
        }
        set(value) {
            val valid = if (value in SPEED_THRESHOLDS_MPH) value else DEFAULT_SPEED_THRESHOLD_MPH
            prefs.edit { putInt(KEY_SPEED_ALERT_THRESHOLD_MPH, valid) }
        }

    fun cycleSpeedAlertThresholdMph(): Int {
        val idx = SPEED_THRESHOLDS_MPH.indexOf(speedAlertThresholdMph)
        val next = SPEED_THRESHOLDS_MPH[(idx + 1) % SPEED_THRESHOLDS_MPH.size]
        speedAlertThresholdMph = next
        return next
    }

    var homeLocation: PlaceCandidate?
        get() = decodePlace(prefs.getString(KEY_HOME_PLACE, null))
        set(value) = prefs.edit {
            if (value == null) remove(KEY_HOME_PLACE) else putString(KEY_HOME_PLACE, encodePlace(value))
        }

    var workLocation: PlaceCandidate?
        get() = decodePlace(prefs.getString(KEY_WORK_PLACE, null))
        set(value) = prefs.edit {
            if (value == null) remove(KEY_WORK_PLACE) else putString(KEY_WORK_PLACE, encodePlace(value))
        }

    var parkedLocation: PlaceCandidate?
        get() = decodePlace(prefs.getString(KEY_PARKED_PLACE, null))
        set(value) = prefs.edit {
            if (value == null) remove(KEY_PARKED_PLACE) else putString(KEY_PARKED_PLACE, encodePlace(value))
        }

    fun getFavorites(): List<PlaceCandidate> = decodePlaceList(prefs.getString(KEY_FAVORITES, null))

    fun isFavorite(candidate: PlaceCandidate): Boolean =
        getFavorites().any { samePlace(it, candidate) }

    fun toggleFavorite(candidate: PlaceCandidate): Boolean {
        val current = getFavorites().toMutableList()
        val existingIdx = current.indexOfFirst { samePlace(it, candidate) }
        val nowFavorite = if (existingIdx >= 0) {
            current.removeAt(existingIdx)
            false
        } else {
            current.add(0, candidate)
            true
        }
        prefs.edit { putString(KEY_FAVORITES, encodePlaceList(current)) }
        return nowFavorite
    }

    fun getRecentPlaces(): List<PlaceCandidate> = decodePlaceList(prefs.getString(KEY_RECENTS, null))

    fun recordRecentPlace(candidate: PlaceCandidate, maxItems: Int = 10) {
        val updated = getRecentPlaces()
            .filterNot { samePlace(it, candidate) }
            .toMutableList()
        updated.add(0, candidate)
        val trimmed = updated.take(maxItems)
        prefs.edit { putString(KEY_RECENTS, encodePlaceList(trimmed)) }
    }

    private fun samePlace(a: PlaceCandidate, b: PlaceCandidate): Boolean {
        val sameCoords = abs(a.location.latitude - b.location.latitude) < 1e-5 &&
                abs(a.location.longitude - b.location.longitude) < 1e-5
        return sameCoords || a.id == b.id
    }

    private fun encodePlace(place: PlaceCandidate): String =
        JSONObject().apply {
            put("id", place.id)
            put("title", place.title)
            put("subtitle", place.subtitle)
            put("lat", place.location.latitude)
            put("lon", place.location.longitude)
        }.toString()

    private fun decodePlace(raw: String?): PlaceCandidate? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val obj = JSONObject(raw)
            val title = obj.optString("title").takeIf { it.isNotBlank() } ?: return null
            val id = obj.optString("id").takeIf { it.isNotBlank() } ?: title
            val subtitle = obj.optString("subtitle")
            val lat = obj.getDouble("lat")
            val lon = obj.getDouble("lon")
            PlaceCandidate(
                id = id,
                title = title,
                subtitle = subtitle,
                location = GeoPoint(latitude = lat, longitude = lon)
            )
        }.getOrNull()
    }

    private fun encodePlaceList(list: List<PlaceCandidate>): String {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject(encodePlace(it))) }
        return arr.toString()
    }

    private fun decodePlaceList(raw: String?): List<PlaceCandidate> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    decodePlace(obj.toString())?.let { add(it) }
                }
            }
        }.getOrDefault(emptyList())
    }

    companion object {
        val SPEED_THRESHOLDS_MPH = listOf(5, 10, 15, 20)
        const val DEFAULT_SPEED_THRESHOLD_MPH = 5

        private const val PREFS_NAME = "razornav_prefs"
        private const val KEY_MAP_STYLE_MODE = "map_style_mode"
        private const val KEY_AUTO_MAP_STYLE = "auto_map_style_enabled"
        private const val KEY_DARK_MODE = "dark_mode"
        private const val KEY_DARK_MODE_LIGHTS = "dark_mode_lights"
        private const val KEY_TRAFFIC_SIGNALS_ENABLED = "traffic_signals_enabled"
        private const val KEY_BUILDINGS_3D_ENABLED = "buildings_3d_enabled"
        private const val KEY_PHONE_MAP_3D_ENABLED = "phone_map_3d_enabled"
        private const val KEY_WAZE_PUCK_ON_ANDROID_AUTO = "waze_puck_on_android_auto"
        private const val KEY_JUNCTION_CLOSE_UPS_ENABLED = "junction_close_ups_enabled"
        private const val KEY_LANE_GUIDANCE_ENABLED = "lane_guidance_enabled"
        private const val KEY_VOICE_GUIDANCE = "voice_guidance_enabled"
        private const val KEY_AVOID_TOLLS_ENABLED = "avoid_tolls_enabled"
        private const val KEY_AVOID_HIGHWAYS_ENABLED = "avoid_highways_enabled"
        private const val KEY_TURN_NOTIFICATION_ENABLED = "turn_notification_enabled"
        private const val KEY_SPEED_CAMERAS_ENABLED = "speed_cameras_enabled"
        private const val KEY_SPEED_CAMERA_VOICE_ENABLED = "speed_camera_voice_enabled"
        private const val KEY_RED_LIGHT_CAMERAS_ENABLED = "red_light_cameras_enabled"
        private const val KEY_ALPR_CAMERAS_ENABLED = "alpr_cameras_enabled"
        private const val KEY_WAZE_POLICE_ALERTS_ENABLED = "waze_police_alerts_enabled"
        private const val KEY_WAZE_CRASH_ALERTS_ENABLED = "waze_crash_alerts_enabled"
        private const val KEY_WAZE_HAZARD_ALERTS_ENABLED = "waze_hazard_alerts_enabled"
        private const val KEY_WAZE_WEATHER_ALERTS_ENABLED = "waze_weather_alerts_enabled"
        private const val KEY_WAZE_ROADWORKS_ALERTS_ENABLED = "waze_roadworks_alerts_enabled"
        private const val KEY_WAZE_CLOSURE_ALERTS_ENABLED = "waze_closure_alerts_enabled"
        private const val KEY_WAZE_SPEED_CAMERAS_ENABLED = "waze_speed_cameras_enabled"
        private const val KEY_WAZE_RED_LIGHT_CAMERAS_ENABLED = "waze_red_light_cameras_enabled"
        private const val KEY_WAZE_TRAFFIC_ENABLED = "waze_traffic_enabled"
        private const val KEY_ROUTE_TRAFFIC_COLORS_ENABLED = "route_traffic_colors_enabled"
        private const val KEY_SPEED_ALERT_ENABLED = "speed_alert_enabled"
        private const val KEY_SCHOOL_ZONE_ALERT_ENABLED = "school_zone_alert_enabled"
        private const val KEY_RAILROAD_ALERT_ENABLED = "railroad_alert_enabled"
        private const val KEY_INTERSECTION_ICONS_ENABLED = "intersection_icons_enabled"
        private const val KEY_ROUNDABOUT_DIAGRAMS_ENABLED = "roundabout_diagrams_enabled"
        private const val KEY_PARKED_CAR_PIN_ENABLED = "parked_car_pin_enabled"
        private const val KEY_SPEED_ALERT_THRESHOLD_MPH = "speed_alert_threshold_mph"
        private const val KEY_HOME_PLACE = "home_place"
        private const val KEY_WORK_PLACE = "work_place"
        private const val KEY_PARKED_PLACE = "parked_place"
        private const val KEY_FAVORITES = "favorite_places"
        private const val KEY_RECENTS = "recent_places"
    }
}