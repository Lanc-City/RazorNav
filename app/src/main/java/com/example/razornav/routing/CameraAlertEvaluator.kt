package com.example.razornav.routing

/** One triggered camera alert with the distance measured ahead. */
data class SpeedCameraAlertEvent(
    val camera: SpeedCamera,
    val distanceMeters: Double,
    val coincidentRedLightCamera: SpeedCamera? = null,
    val combinedCallout: Boolean = false
) {
    val isCombined: Boolean
        get() = combinedCallout && coincidentRedLightCamera != null
}

/** Per-camera cooldown state. */
data class SpeedCameraAlertHistoryEntry(
    val alertedAtMs: Long,
    val cameraLocation: GeoPoint
)

/**
 * Pure speed and red-light camera alert filter. It checks settings, speed
 * based distances, heading cone, camera direction tag, route corridor and
 * per-camera cooldown.
 */
object CameraAlertEvaluator {
    const val HIGH_SPEED_THRESHOLD_MPS = 15.6
    const val HIGH_SPEED_MAX_DISTANCE_METERS = 400.0
    const val LOW_SPEED_MAX_DISTANCE_METERS = 200.0
    const val RED_LIGHT_MIN_SPEED_MPS = 4.5
    const val RED_LIGHT_MAX_DISTANCE_METERS = 180.0
    const val MAX_BEARING_ANGLE_DEGREES = 35.0
    const val MAX_DIRECTION_ANGLE_DEGREES = 45.0
    const val MAX_ROUTE_CORRIDOR_METERS = 25.0
    const val COOLDOWN_PASSED_DISTANCE_METERS = 300.0
    const val COOLDOWN_DURATION_MS = 5 * 60 * 1000L
    const val EXISTING_ALERT_DEDUP_METERS = 35.0
    private const val MPS_TO_MPH = 2.236936

    fun evaluate(
        speedCamerasEnabled: Boolean = true,
        redLightCamerasEnabled: Boolean = false,
        speedMps: Double?,
        vehicleLocation: GeoPoint,
        travelHeadingDeg: Double?,
        cameras: List<SpeedCamera>,
        routeWaypoints: List<GeoPoint> = emptyList(),
        isNavigating: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        alertHistory: Map<String, SpeedCameraAlertHistoryEntry> = emptyMap(),
        existingAlertLocations: List<GeoPoint> = emptyList(),
        alprCamerasEnabled: Boolean = true
    ): SpeedCameraAlertEvent? {
        if (!speedCamerasEnabled && !redLightCamerasEnabled && !alprCamerasEnabled) return null
        val heading = travelHeadingDeg ?: return null
        val normalizedHeading = normalizeDegrees(heading)
        val speed = speedMps ?: 0.0
        val speedMaxDistance = if (speed >= HIGH_SPEED_THRESHOLD_MPS) {
            HIGH_SPEED_MAX_DISTANCE_METERS
        } else {
            LOW_SPEED_MAX_DISTANCE_METERS
        }

        val speedCandidates = mutableListOf<Pair<SpeedCamera, Double>>()
        val redLightCandidates = mutableListOf<Pair<SpeedCamera, Double>>()
        val alprCandidates = mutableListOf<Pair<SpeedCamera, Double>>()
        val checkedByKind = mutableMapOf<CameraKind, MutableList<GeoPoint>>()
        for (camera in cameras) {
            val kindEnabled = when (camera.kind) {
                CameraKind.SPEED -> speedCamerasEnabled
                CameraKind.RED_LIGHT -> redLightCamerasEnabled
                CameraKind.ALPR -> alprCamerasEnabled
            }
            if (!kindEnabled) continue

            val maxDistance = when (camera.kind) {
                CameraKind.SPEED, CameraKind.ALPR -> speedMaxDistance
                CameraKind.RED_LIGHT -> {
                    if (speed <= RED_LIGHT_MIN_SPEED_MPS) continue
                    RED_LIGHT_MAX_DISTANCE_METERS
                }
            }
            val distance = SpeedCameraGeo.distanceMeters(vehicleLocation, camera.location)
            if (distance > maxDistance) continue

            if (existingAlertLocations.any {
                    SpeedCameraGeo.distanceMeters(it, camera.location) <= EXISTING_ALERT_DEDUP_METERS
                }
            ) continue
            val checkedLocations = checkedByKind.getOrPut(camera.kind) { mutableListOf() }
            if (checkedLocations.any {
                    SpeedCameraGeo.distanceMeters(it, camera.location) <= EXISTING_ALERT_DEDUP_METERS
                }
            ) continue
            checkedLocations.add(camera.location)

            if (!passesCommonChecks(
                    camera,
                    vehicleLocation,
                    normalizedHeading,
                    routeWaypoints,
                    isNavigating,
                    alertHistory,
                    nowMs
                )
            ) continue

            when (camera.kind) {
                CameraKind.SPEED -> speedCandidates.add(camera to distance)
                CameraKind.RED_LIGHT -> redLightCandidates.add(camera to distance)
                CameraKind.ALPR -> alprCandidates.add(camera to distance)
            }
        }

        val bestSpeed = speedCandidates.minByOrNull { it.second }
        val bestRedLight = redLightCandidates.minByOrNull { it.second }
        val bestAlpr = alprCandidates.minByOrNull { it.second }

        if (bestSpeed != null) {
            val speedCamera = bestSpeed.first
            val coincidentRedLight = bestRedLight
                ?.takeIf {
                    SpeedCameraGeo.distanceMeters(speedCamera.location, it.first.location) <=
                        EXISTING_ALERT_DEDUP_METERS
                }
                ?.first
                ?: findCoincidentRedLight(
                    speedCamera = speedCamera,
                    cameras = cameras,
                    redLightCamerasEnabled = redLightCamerasEnabled,
                    vehicleLocation = vehicleLocation,
                    normalizedHeading = normalizedHeading,
                    routeWaypoints = routeWaypoints,
                    isNavigating = isNavigating,
                    alertHistory = alertHistory,
                    nowMs = nowMs,
                    existingAlertLocations = existingAlertLocations
                )
            if (coincidentRedLight != null) {
                val overPostedLimit = speedCamera.maxSpeedMph?.let { limitMph ->
                    speed * MPS_TO_MPH > limitMph
                } ?: false
                return SpeedCameraAlertEvent(
                    camera = speedCamera,
                    distanceMeters = bestSpeed.second,
                    coincidentRedLightCamera = coincidentRedLight,
                    combinedCallout = !overPostedLimit
                )
            }
            return SpeedCameraAlertEvent(speedCamera, bestSpeed.second)
        }

        if (bestRedLight != null) {
            return SpeedCameraAlertEvent(bestRedLight.first, bestRedLight.second)
        }
        if (bestAlpr != null) {
            return SpeedCameraAlertEvent(bestAlpr.first, bestAlpr.second)
        }
        return null
    }

    fun recordAlert(
        history: Map<String, SpeedCameraAlertHistoryEntry>,
        camera: SpeedCamera,
        nowMs: Long = System.currentTimeMillis()
    ): Map<String, SpeedCameraAlertHistoryEntry> =
        history + (camera.id to SpeedCameraAlertHistoryEntry(nowMs, camera.location))

    fun recordAlert(
        history: Map<String, SpeedCameraAlertHistoryEntry>,
        event: SpeedCameraAlertEvent,
        nowMs: Long = System.currentTimeMillis()
    ): Map<String, SpeedCameraAlertHistoryEntry> {
        var updated = recordAlert(history, event.camera, nowMs)
        event.coincidentRedLightCamera?.let { redLight ->
            updated = recordAlert(updated, redLight, nowMs)
        }
        return updated
    }

    fun pruneHistory(
        history: Map<String, SpeedCameraAlertHistoryEntry>,
        vehicleLocation: GeoPoint,
        travelHeadingDeg: Double?,
        nowMs: Long = System.currentTimeMillis()
    ): Map<String, SpeedCameraAlertHistoryEntry> {
        if (history.isEmpty()) return history
        val heading = travelHeadingDeg?.let { normalizeDegrees(it) }
        return history.filterValues { entry ->
            heading == null || isCoolingDown(entry, vehicleLocation, heading, nowMs)
        }
    }

    fun buildVoiceCallout(camera: SpeedCamera): String = when (camera.kind) {
        CameraKind.RED_LIGHT -> "Red-light camera ahead"
        CameraKind.ALPR -> "License plate reader ahead"
        CameraKind.SPEED -> camera.maxSpeedMph?.let { mph ->
            "Speed camera ahead, $mph miles per hour"
        } ?: "Speed camera ahead"
    }

    /** Short distance banner text used by phone and Android Auto warnings. */
    fun buildBannerMessage(event: SpeedCameraAlertEvent): String {
        val name = if (event.combinedCallout && event.coincidentRedLightCamera != null) {
            "Speed and red-light cameras"
        } else {
            when (event.camera.kind) {
                CameraKind.SPEED -> "Speed camera"
                CameraKind.RED_LIGHT -> "Red-light camera"
                CameraKind.ALPR -> event.camera.operatorName?.let { "$it plate reader" } ?: "License plate reader"
            }
        }
        val feet = event.distanceMeters * 3.28084
        val distance = if (feet < 1000.0) {
            "${feet.toInt().coerceAtLeast(10)} ft"
        } else {
            String.format(java.util.Locale.US, "%.1f mi", event.distanceMeters / 1609.344)
        }
        return "$name ahead, $distance"
    }

    fun buildVoiceCallout(event: SpeedCameraAlertEvent): String =
        if (event.combinedCallout) {
            "Speed camera and red-light camera ahead"
        } else {
            buildVoiceCallout(event.camera)
        }

    /** Returns the voice callout only when camera voice alerts are on. */
    fun buildVoiceCallout(
        event: SpeedCameraAlertEvent,
        speedCameraVoiceEnabled: Boolean
    ): String? {
        if (!speedCameraVoiceEnabled) return null
        return buildVoiceCallout(event)
    }

    private fun passesCommonChecks(
        camera: SpeedCamera,
        vehicleLocation: GeoPoint,
        headingDeg: Double,
        routeWaypoints: List<GeoPoint>,
        isNavigating: Boolean,
        alertHistory: Map<String, SpeedCameraAlertHistoryEntry>,
        nowMs: Long
    ): Boolean {
        val bearingToCamera = SpeedCameraGeo.bearingDegrees(vehicleLocation, camera.location)
        if (SpeedCameraGeo.angularDifferenceDegrees(bearingToCamera, headingDeg) >
            MAX_BEARING_ANGLE_DEGREES
        ) return false

        val cameraDirection = camera.directionDegrees
        if (cameraDirection != null &&
            SpeedCameraGeo.angularDifferenceDegrees(
                normalizeDegrees(cameraDirection),
                headingDeg
            ) > MAX_DIRECTION_ANGLE_DEGREES
        ) return false

        if (isNavigating) {
            if (routeWaypoints.size < 2) return false
            if (SpeedCameraGeo.distanceToPolylineMeters(camera.location, routeWaypoints) >
                MAX_ROUTE_CORRIDOR_METERS
            ) return false
        }

        val history = alertHistory[camera.id]
        if (history != null &&
            isCoolingDown(history, vehicleLocation, headingDeg, nowMs)
        ) return false
        return true
    }

    private fun findCoincidentRedLight(
        speedCamera: SpeedCamera,
        cameras: List<SpeedCamera>,
        redLightCamerasEnabled: Boolean,
        vehicleLocation: GeoPoint,
        normalizedHeading: Double,
        routeWaypoints: List<GeoPoint>,
        isNavigating: Boolean,
        alertHistory: Map<String, SpeedCameraAlertHistoryEntry>,
        nowMs: Long,
        existingAlertLocations: List<GeoPoint>
    ): SpeedCamera? {
        if (!redLightCamerasEnabled) return null
        return cameras
            .asSequence()
            .filter { it.kind == CameraKind.RED_LIGHT }
            .filter {
                SpeedCameraGeo.distanceMeters(speedCamera.location, it.location) <=
                    EXISTING_ALERT_DEDUP_METERS
            }
            .filter {
                existingAlertLocations.none { existing ->
                    SpeedCameraGeo.distanceMeters(existing, it.location) <=
                        EXISTING_ALERT_DEDUP_METERS
                }
            }
            .filter {
                passesCommonChecks(
                    it,
                    vehicleLocation,
                    normalizedHeading,
                    routeWaypoints,
                    isNavigating,
                    alertHistory,
                    nowMs
                )
            }
            .minByOrNull { SpeedCameraGeo.distanceMeters(vehicleLocation, it.location) }
    }

    private fun isCoolingDown(
        entry: SpeedCameraAlertHistoryEntry,
        vehicleLocation: GeoPoint,
        headingDeg: Double,
        nowMs: Long
    ): Boolean {
        if (nowMs - entry.alertedAtMs >= COOLDOWN_DURATION_MS) return false
        val distance = SpeedCameraGeo.distanceMeters(vehicleLocation, entry.cameraLocation)
        if (distance <= COOLDOWN_PASSED_DISTANCE_METERS) return true
        val bearingFromCameraToVehicle =
            SpeedCameraGeo.bearingDegrees(entry.cameraLocation, vehicleLocation)
        return SpeedCameraGeo.angularDifferenceDegrees(
            bearingFromCameraToVehicle,
            headingDeg
        ) <= 90.0
    }

    private fun normalizeDegrees(value: Double): Double = ((value % 360.0) + 360.0) % 360.0
}
