package com.example.razornav.map

import com.example.razornav.routing.RouteStep
import java.util.Locale

/**
 * Chooses which step is the primary line on top turn banners. A straight
 * continuation with a street-name change is skipped when the next step is a
 * real turn, so the banner shows the turn that matters.
 */
object TurnBannerStepSelector {
    data class Selection(
        val stepIndex: Int,
        val step: RouteStep,
        val promoted: Boolean
    )

    fun select(steps: List<RouteStep>, currentIndex: Int): Selection? {
        val current = steps.getOrNull(currentIndex) ?: return null
        if (isStraightContinuation(current)) {
            val nextIndex = currentIndex + 1
            val next = steps.getOrNull(nextIndex)
            if (isRealTurn(next)) {
                return Selection(nextIndex, next!!, promoted = true)
            }
        }
        return Selection(currentIndex, current, promoted = false)
    }

    fun isStraightContinuation(step: RouteStep?): Boolean {
        if (step == null) return false
        if (!step.sign.isEmpty) return false
        val type = step.maneuverType.trim().lowercase(Locale.US)
        val modifier = step.maneuverModifier.trim().lowercase(Locale.US)
        val lowerInstruction = step.instruction.trim().lowercase(Locale.US)
        if (type == "fork" || type == "ramp" || type == "on ramp" || type == "off ramp" ||
            type == "merge" || type == "exit" ||
            type.contains("roundabout") || type.contains("rotary")
        ) {
            return false
        }
        if (lowerInstruction.contains("fork") || lowerInstruction.contains("ramp") ||
            lowerInstruction.contains("exit") || lowerInstruction.contains("keep ")
        ) {
            return false
        }
        return when {
            type == "continue" || type == "straight" || type == "new name" -> true
            type == "turn" && modifier == "straight" -> true
            type.isBlank() && (lowerInstruction.contains("straight") ||
                lowerInstruction.startsWith("continue")) -> true
            else -> false
        }
    }

    fun isRealTurn(step: RouteStep?): Boolean {
        if (step == null) return false
        val type = step.maneuverType.trim().lowercase(Locale.US)
        val modifier = step.maneuverModifier.trim().lowercase(Locale.US)
        val lowerInstruction = step.instruction.trim().lowercase(Locale.US)
        if (type == "depart" || type == "arrive" || type == "continue" ||
            type == "straight" || type == "new name"
        ) {
            return false
        }
        if (lowerInstruction.startsWith("you have arrived") ||
            lowerInstruction.contains("arrived at your destination")
        ) {
            return false
        }
        if (modifier == "straight") return false
        if (lowerInstruction.startsWith("continue ") || lowerInstruction.contains("turn straight")) {
            return false
        }
        if (type.isBlank()) {
            return lowerInstruction.contains("left") ||
                lowerInstruction.contains("right") ||
                lowerInstruction.contains("u-turn") ||
                lowerInstruction.contains("uturn") ||
                lowerInstruction.contains("roundabout") ||
                lowerInstruction.contains("rotary") ||
                lowerInstruction.contains("merge") ||
                lowerInstruction.contains("ramp") ||
                lowerInstruction.contains("exit") ||
                lowerInstruction.contains("keep ")
        }
        return true
    }
}
