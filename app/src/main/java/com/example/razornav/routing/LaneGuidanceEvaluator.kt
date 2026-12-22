package com.example.razornav.routing

import java.util.Locale

/** Normalized lane arrow shared by the phone and Android Auto displays. */
enum class LaneArrow {
    NONE,
    THROUGH,
    SHARP_LEFT,
    LEFT,
    SLIGHT_LEFT,
    SLIGHT_RIGHT,
    RIGHT,
    SHARP_RIGHT,
    REVERSE,
    MERGE_LEFT,
    MERGE_RIGHT
}

/** How a lane is used for the upcoming maneuver. */
enum class LaneUse {
    ACTIVE,
    VALID,
    OFF
}

/** One normalized lane with its arrows and use state. */
data class LaneGuideline(
    val arrows: List<LaneArrow>,
    val use: LaneUse
)

/** Current lane strip state, including hysteresis for the active maneuver. */
data class LaneGuidanceState(
    val visible: Boolean = false,
    val stepIndex: Int = -1,
    val lanes: List<LaneGuideline> = emptyList()
)

/**
 * Pure lane-guideline display helper. It normalizes OSM/Valhalla lane
 * indications, applies distance gating and hysteresis, and builds one short
 * spoken lane hint for a maneuver.
 */
object LaneGuidanceEvaluator {
    const val HIGH_SPEED_THRESHOLD_MPS = 15.6
    const val HIGH_SPEED_MAX_DISTANCE_METERS = 800.0
    const val LOW_SPEED_MAX_DISTANCE_METERS = 300.0
    const val HYSTERESIS_METERS = 70.0

    fun normalizeIndication(raw: String): LaneArrow {
        val key = raw.trim().lowercase(Locale.US)
            .replace("-", "_")
            .replace(" ", "_")
        return when (key) {
            "none", "" -> LaneArrow.NONE
            "through", "straight", "thru" -> LaneArrow.THROUGH
            "sharp_left" -> LaneArrow.SHARP_LEFT
            "left" -> LaneArrow.LEFT
            "slight_left" -> LaneArrow.SLIGHT_LEFT
            "slight_right" -> LaneArrow.SLIGHT_RIGHT
            "right" -> LaneArrow.RIGHT
            "sharp_right" -> LaneArrow.SHARP_RIGHT
            "reverse", "uturn", "u_turn" -> LaneArrow.REVERSE
            "merge_to_left", "merge_left" -> LaneArrow.MERGE_LEFT
            "merge_to_right", "merge_right" -> LaneArrow.MERGE_RIGHT
            else -> when {
                key.contains("sharp") && key.contains("left") -> LaneArrow.SHARP_LEFT
                key.contains("sharp") && key.contains("right") -> LaneArrow.SHARP_RIGHT
                key.contains("slight") && key.contains("left") -> LaneArrow.SLIGHT_LEFT
                key.contains("slight") && key.contains("right") -> LaneArrow.SLIGHT_RIGHT
                key.contains("merge") && key.contains("left") -> LaneArrow.MERGE_LEFT
                key.contains("merge") && key.contains("right") -> LaneArrow.MERGE_RIGHT
                key.contains("uturn") || key.contains("u_turn") -> LaneArrow.REVERSE
                key.contains("left") -> LaneArrow.LEFT
                key.contains("right") -> LaneArrow.RIGHT
                key.contains("straight") || key.contains("through") -> LaneArrow.THROUGH
                else -> LaneArrow.NONE
            }
        }
    }

    fun laneUse(lane: RouteLane): LaneUse = when {
        lane.active -> LaneUse.ACTIVE
        lane.valid -> LaneUse.VALID
        else -> LaneUse.OFF
    }

    fun normalizeLane(lane: RouteLane): LaneGuideline {
        val arrows = lane.indications
            .map { normalizeIndication(it) }
            .distinct()
        return LaneGuideline(arrows = arrows, use = laneUse(lane))
    }

    fun normalizeLanes(lanes: List<RouteLane>): List<LaneGuideline> =
        lanes.map { normalizeLane(it) }

    fun evaluate(
        laneGuidanceEnabled: Boolean,
        isNavigating: Boolean,
        stepIndex: Int,
        distanceMeters: Double,
        speedMps: Double?,
        lanes: List<RouteLane>,
        previous: LaneGuidanceState = LaneGuidanceState()
    ): LaneGuidanceState {
        if (!laneGuidanceEnabled || !isNavigating) return LaneGuidanceState()
        if (lanes.size < 2 || lanes.none { it.valid || it.active }) {
            return LaneGuidanceState()
        }
        val threshold = if ((speedMps ?: 0.0) >= HIGH_SPEED_THRESHOLD_MPS) {
            HIGH_SPEED_MAX_DISTANCE_METERS
        } else {
            LOW_SPEED_MAX_DISTANCE_METERS
        }
        val previousSameManeuver = previous.visible && previous.stepIndex == stepIndex
        val hysteresisActive = previousSameManeuver &&
            distanceMeters <= threshold + HYSTERESIS_METERS
        if (distanceMeters > threshold && !hysteresisActive) {
            return LaneGuidanceState()
        }
        return LaneGuidanceState(
            visible = true,
            stepIndex = stepIndex,
            lanes = normalizeLanes(lanes)
        )
    }

    fun buildSpokenLaneHint(lanes: List<RouteLane>): String? {
        if (lanes.size < 3) return null
        val activeIndices = lanes.indices.filter { lanes[it].active }
        if (activeIndices.isEmpty() || activeIndices.size == lanes.size) return null
        val start = activeIndices.first()
        val end = activeIndices.last()
        if (end - start + 1 != activeIndices.size) return null

        val count = activeIndices.size
        val laneCount = lanes.size
        return when {
            count == 1 && start == 0 -> "keep left"
            count == 1 && end == laneCount - 1 -> "keep right"
            count == 1 -> "use the middle lane"
            start == 0 -> "use the ${countWord(count)} left lanes"
            end == laneCount - 1 -> "use the ${countWord(count)} right lanes"
            else -> "use the middle lanes"
        }
    }

    fun buildSpokenInstruction(
        instruction: String,
        lanes: List<RouteLane>,
        laneGuidanceEnabled: Boolean,
        voiceGuidanceEnabled: Boolean = true
    ): String {
        if (!laneGuidanceEnabled || !voiceGuidanceEnabled) return instruction
        val hint = buildSpokenLaneHint(lanes) ?: return instruction
        return "$instruction, $hint"
    }

    private fun countWord(count: Int): String = when (count) {
        2 -> "two"
        3 -> "three"
        4 -> "four"
        else -> count.toString()
    }
}
