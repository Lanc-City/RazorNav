package com.example.razornav.routing

import java.util.Calendar

/** One school zone or railroad crossing alert candidate. */
data class SchoolZoneRailAlertEvent(
    val feature: RoadFeature,
    val distanceMeters: Double,
    val message: String
)

/**
 * Pure school-zone and railroad-crossing evaluator. It uses the shared
 * Overpass road feature cache and applies the existing per-feature cooldown.
 */
object SchoolZoneRailEvaluator {
    const val SCHOOL_MAX_DISTANCE_METERS = 250.0
    const val RAILROAD_MAX_DISTANCE_METERS = 200.0
    const val MAX_BEARING_ANGLE_DEGREES = 35.0
    const val MAX_ROUTE_CORRIDOR_METERS = 25.0
    const val COOLDOWN_MS = 90_000L

    fun isSchoolZoneTime(nowMs: Long = System.currentTimeMillis()): Boolean {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val day = cal.get(Calendar.DAY_OF_WEEK)
        if (day == Calendar.SATURDAY || day == Calendar.SUNDAY) return false
        val minutes = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val morning = minutes in (7 * 60)..(9 * 60)
        val afternoon = minutes in (14 * 60 + 30)..(16 * 60 + 30)
        return morning || afternoon
    }

    fun evaluate(
        schoolZoneAlertsEnabled: Boolean,
        railroadAlertsEnabled: Boolean,
        vehicleLocation: GeoPoint,
        travelHeadingDeg: Double?,
        speedMps: Double?,
        features: List<RoadFeature>,
        routeWaypoints: List<GeoPoint> = emptyList(),
        isNavigating: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        alertHistory: Map<String, Long> = emptyMap(),
        schoolTimeNow: Boolean = isSchoolZoneTime(nowMs)
    ): SchoolZoneRailAlertEvent? {
        if (!schoolZoneAlertsEnabled && !railroadAlertsEnabled) return null
        val heading = travelHeadingDeg
        val candidates = mutableListOf<SchoolZoneRailAlertEvent>()

        for (feature in features) {
            when (feature.kind) {
                RoadFeatureKind.SCHOOL -> {
                    if (!schoolZoneAlertsEnabled || !schoolTimeNow) continue
                    val safeHeading = heading ?: continue
                    val distance = SpeedCameraGeo.distanceMeters(vehicleLocation, feature.location)
                    if (distance > SCHOOL_MAX_DISTANCE_METERS) continue
                    if (!isAhead(vehicleLocation, safeHeading, feature.location)) continue
                    if (isNavigating && routeWaypoints.size >= 2 &&
                        SpeedCameraGeo.distanceToPolylineMeters(feature.location, routeWaypoints) >
                        MAX_ROUTE_CORRIDOR_METERS
                    ) continue
                    if (isCoolingDown(alertHistory, feature.id, nowMs)) continue
                    val name = feature.name?.takeIf { it.isNotBlank() }
                    val message = name?.let { "School zone: $it" } ?: "School zone ahead"
                    candidates.add(
                        SchoolZoneRailAlertEvent(feature, distance, message)
                    )
                }

                RoadFeatureKind.RAILROAD_CROSSING -> {
                    if (!railroadAlertsEnabled) continue
                    val distance = SpeedCameraGeo.distanceMeters(vehicleLocation, feature.location)
                    if (distance > RAILROAD_MAX_DISTANCE_METERS) continue
                    val inCorridor = routeWaypoints.size >= 2 && SpeedCameraGeo
                        .distanceToPolylineMeters(feature.location, routeWaypoints) <=
                        MAX_ROUTE_CORRIDOR_METERS
                    val inCone = heading?.let {
                        isAhead(vehicleLocation, it, feature.location)
                    } ?: false
                    if (!inCorridor && !inCone) continue
                    if (isCoolingDown(alertHistory, feature.id, nowMs)) continue
                    val name = feature.name?.takeIf { it.isNotBlank() }
                    val message = name?.let { "Railroad crossing: $it" }
                        ?: "Railroad crossing ahead"
                    candidates.add(
                        SchoolZoneRailAlertEvent(feature, distance, message)
                    )
                }

                else -> Unit
            }
        }
        return candidates.minByOrNull { it.distanceMeters }
    }

    fun recordAlert(
        history: Map<String, Long>,
        event: SchoolZoneRailAlertEvent,
        nowMs: Long = System.currentTimeMillis()
    ): Map<String, Long> = history + (event.feature.id to nowMs)

    fun pruneHistory(
        history: Map<String, Long>,
        nowMs: Long = System.currentTimeMillis()
    ): Map<String, Long> =
        history.filterValues { alertedAt -> nowMs - alertedAt < COOLDOWN_MS }

    private fun isAhead(vehicle: GeoPoint, headingDeg: Double, target: GeoPoint): Boolean {
        val bearing = SpeedCameraGeo.bearingDegrees(vehicle, target)
        return SpeedCameraGeo.angularDifferenceDegrees(bearing, headingDeg) <=
            MAX_BEARING_ANGLE_DEGREES
    }

    private fun isCoolingDown(
        history: Map<String, Long>,
        featureId: String,
        nowMs: Long
    ): Boolean {
        val last = history[featureId] ?: return false
        return nowMs - last < COOLDOWN_MS
    }
}
