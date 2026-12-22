package com.example.razornav.routing

import androidx.car.app.navigation.model.Maneuver
import java.util.Locale
import org.json.JSONObject

/** Parsed roundabout display state for the phone banner and Android Auto. */
data class RoundaboutDisplay(
    val exitCount: Int,
    val maneuverType: Int,
    val iconText: String
)

/**
 * Parses Valhalla roundabout enter/exit fields and builds the shared
 * roundabout maneuver type and exit number display.
 */
object RoundaboutExitHelper {
    private val LEFT_HAND_TRAFFIC_COUNTRIES = setOf(
        "GB", "IE", "AU", "NZ", "JP", "IN", "ZA", "SG", "MY", "TH", "ID", "KE", "MT", "CY"
    )

    fun parseExitCount(maneuver: JSONObject): Int {
        val valhallaCount = maneuver.optInt("roundabout_exit_count", -1)
        if (valhallaCount >= 1) return valhallaCount
        val osrmExit = maneuver.optInt("exit", -1)
        if (osrmExit >= 1) return osrmExit
        val exitValue = maneuver.opt("roundabout_exit")
        return when (exitValue) {
            is Number -> exitValue.toInt().takeIf { it >= 1 } ?: 0
            is String -> exitValue.trim().toIntOrNull()?.takeIf { it >= 1 } ?: 0
            else -> 0
        }
    }

    fun isRoundabout(step: RouteStep?): Boolean {
        if (step == null) return false
        val type = step.maneuverType.trim().lowercase(Locale.US)
        if (type.contains("roundabout") || type.contains("rotary")) return true
        val lower = step.instruction.lowercase(Locale.US)
        return lower.contains("roundabout") || lower.contains("rotary")
    }

    fun exitCount(step: RouteStep?, enabled: Boolean): Int {
        if (!enabled || step == null || !isRoundabout(step)) return 0
        return step.roundaboutExitCount.takeIf { it >= 1 } ?: 0
    }

    fun roundaboutManeuverType(
        exitCount: Int,
        locale: Locale = Locale.getDefault()
    ): Int {
        if (exitCount < 1) return Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
        return if (isLeftHandTraffic(locale)) {
            Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW
        } else {
            Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
        }
    }

    fun isLeftHandTraffic(locale: Locale): Boolean =
        locale.country.uppercase(Locale.US) in LEFT_HAND_TRAFFIC_COUNTRIES

    fun display(step: RouteStep?, enabled: Boolean): RoundaboutDisplay? {
        val count = exitCount(step, enabled)
        if (count < 1) return null
        return RoundaboutDisplay(
            exitCount = count,
            maneuverType = roundaboutManeuverType(count),
            iconText = "↻$count"
        )
    }
}
