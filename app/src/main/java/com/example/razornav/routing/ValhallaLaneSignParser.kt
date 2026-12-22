package com.example.razornav.routing

import org.json.JSONArray
import org.json.JSONObject

data class RouteLane(
    val indications: List<String> = emptyList(),
    val valid: Boolean = false,
    val active: Boolean = false
)

data class RouteSign(
    val exitNumberElements: List<String> = emptyList(),
    val exitBranchElements: List<String> = emptyList(),
    val exitTowardElements: List<String> = emptyList(),
    val exitNameElements: List<String> = emptyList()
) {
    val exitNumber: String
        get() = exitNumberElements.joinToString(" ").trim()

    val primaryText: String
        get() {
            val branch = exitBranchElements.joinToString(" ").trim()
            val toward = exitTowardElements.joinToString(" ").trim().ifEmpty {
                exitNameElements.joinToString(" ").trim()
            }
            return when {
                branch.isNotBlank() && toward.isNotBlank() -> "$branch toward $toward"
                branch.isNotBlank() -> branch
                else -> toward
            }
        }

    val isEmpty: Boolean
        get() = exitNumberElements.isEmpty() &&
            exitBranchElements.isEmpty() &&
            exitTowardElements.isEmpty() &&
            exitNameElements.isEmpty()
}

/** Parses Valhalla lane guidance and sign data from an OSRM maneuver. */
object ValhallaLaneSignParser {
    fun parseLanes(maneuver: JSONObject): List<RouteLane> {
        val lanesArray = maneuver.optJSONArray("lanes") ?: return emptyList()
        val lanes = ArrayList<RouteLane>(lanesArray.length())
        for (i in 0 until lanesArray.length()) {
            val laneObj = lanesArray.optJSONObject(i) ?: continue
            val indications = mutableListOf<String>()
            val indicationsArray = laneObj.optJSONArray("indications")
            if (indicationsArray != null) {
                for (j in 0 until indicationsArray.length()) {
                    val value = indicationsArray.opt(j) as? String ?: continue
                    val clean = value.trim()
                    if (clean.isNotBlank()) indications.add(clean)
                }
            }
            lanes.add(
                RouteLane(
                    indications = indications,
                    valid = laneObj.optBoolean("valid", false),
                    active = laneObj.optBoolean("active", false)
                )
            )
        }
        return lanes
    }

    fun parseSign(maneuver: JSONObject): RouteSign {
        val signObj = maneuver.optJSONObject("sign") ?: return RouteSign()
        return RouteSign(
            exitNumberElements = parseSignElements(signObj.optJSONArray("exit_number_elements")),
            exitBranchElements = parseSignElements(signObj.optJSONArray("exit_branch_elements")),
            exitTowardElements = parseSignElements(signObj.optJSONArray("exit_toward_elements")),
            exitNameElements = parseSignElements(signObj.optJSONArray("exit_name_elements"))
        )
    }

    private fun parseSignElements(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        val elements = mutableListOf<String>()
        for (i in 0 until array.length()) {
            val text = when (val value = array.opt(i)) {
                is JSONObject -> value.optString("text").trim()
                is String -> value.trim()
                else -> ""
            }
            if (text.isNotBlank()) elements.add(text)
        }
        return elements
    }
}
