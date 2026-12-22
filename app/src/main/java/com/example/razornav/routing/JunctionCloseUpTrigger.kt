package com.example.razornav.routing

import java.util.Locale

data class JunctionCloseUpState(
    val active: Boolean = false,
    val maneuverIndex: Int = -1
)

data class JunctionManeuverInfo(
    val index: Int,
    val type: String,
    val modifier: String = "",
    val distanceMeters: Double,
    val gapFromPreviousManeuverMeters: Double? = null
)

object JunctionCloseUpTrigger {
    const val ENTER_DISTANCE_METERS = 450.0
    const val EXIT_DISTANCE_METERS = 520.0
    const val CHAINED_DISTANCE_METERS = 250.0
    const val MIN_SPEED_MPS = 15.6

    fun evaluate(
        junctionCloseUpsEnabled: Boolean,
        isNavigating: Boolean,
        speedMps: Double?,
        upcoming: JunctionManeuverInfo?,
        previous: JunctionCloseUpState = JunctionCloseUpState()
    ): JunctionCloseUpState {
        if (!junctionCloseUpsEnabled || !isNavigating || upcoming == null) {
            return JunctionCloseUpState()
        }
        if (!isExitRampOrFork(upcoming.type, upcoming.modifier)) {
            return JunctionCloseUpState()
        }

        val distance = upcoming.distanceMeters
        val sameManeuverActive = previous.active && previous.maneuverIndex == upcoming.index
        if (sameManeuverActive) {
            return if (distance <= EXIT_DISTANCE_METERS) {
                JunctionCloseUpState(active = true, maneuverIndex = upcoming.index)
            } else {
                JunctionCloseUpState()
            }
        }

        val chainedExit = previous.active &&
            upcoming.index == previous.maneuverIndex + 1 &&
            (upcoming.gapFromPreviousManeuverMeters ?: Double.POSITIVE_INFINITY) <=
            CHAINED_DISTANCE_METERS
        if (chainedExit) {
            return if (distance <= EXIT_DISTANCE_METERS) {
                JunctionCloseUpState(active = true, maneuverIndex = upcoming.index)
            } else {
                JunctionCloseUpState()
            }
        }

        val speedOk = (speedMps ?: 0.0) >= MIN_SPEED_MPS
        return if (speedOk && distance <= ENTER_DISTANCE_METERS) {
            JunctionCloseUpState(active = true, maneuverIndex = upcoming.index)
        } else {
            JunctionCloseUpState()
        }
    }

    fun isExitRampOrFork(type: String, modifier: String = ""): Boolean {
        val normalizedType = normalize(type)
        val normalizedModifier = normalize(modifier)
        return when (normalizedType) {
            "off_ramp", "exit", "fork", "ramp" -> true
            "ramp_straight" -> normalizedModifier == "left" || normalizedModifier == "right"
            else -> false
        }
    }

    private fun normalize(value: String): String {
        return value.trim().lowercase(Locale.US)
            .replace("-", "_")
            .replace(" ", "_")
            .replace("__", "_")
    }
}
