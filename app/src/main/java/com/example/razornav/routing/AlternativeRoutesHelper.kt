package com.example.razornav.routing

import com.example.razornav.map.StreetNameFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import org.json.JSONArray
import org.json.JSONObject

/**
 * Shared Valhalla alternate-route request and response support.
 * The primary trip is kept at index 0, followed by valid deduplicated alternates.
 */
object AlternativeRoutesHelper {
    const val ALTERNATES_COUNT = 2
    const val GEOMETRY_OVERLAP_THRESHOLD = 0.95
    private const val GEOMETRY_TOLERANCE_METERS = 25.0
    private const val GEOMETRY_SAMPLES = 48

    data class RouteSummary(
        val index: Int,
        val viaRoad: String,
        val distanceMeters: Double,
        val etaSeconds: Double,
        val stepCount: Int,
        val geometryPointCount: Int
    )

    fun applyRouteRequestOptions(request: JSONObject, travelMode: String = "Drive") {
        request.put("alternates", ALTERNATES_COUNT)
        val costing = costingForMode(travelMode)
        request.put("costing", costing)
        if (costing == "auto") {
            if (request.optJSONObject("costing_options") == null) {
                request.put(
                    "costing_options",
                    JSONObject().apply { put("auto", JSONObject()) }
                )
            }
        } else {
            request.put(
                "costing_options",
                JSONObject().apply { put(costing, JSONObject()) }
            )
        }
    }

    fun costingForMode(travelMode: String): String = when (travelMode.trim().lowercase(Locale.US)) {
        "bike", "cycle", "cycling", "bicycle" -> "bicycle"
        "walk", "walking", "pedestrian" -> "pedestrian"
        else -> "auto"
    }

    fun parseRoutePlans(root: JSONObject): List<RoutePlan> {
        val parsed = mutableListOf<RoutePlan>()
        root.optJSONObject("trip")?.let { trip ->
            parseTrip(trip)?.let { plan ->
                if (isUsablePlan(plan)) parsed.add(plan)
            }
        }
        val alternates = root.optJSONArray("alternates")
        if (alternates != null) {
            for (i in 0 until alternates.length()) {
                val altTrip = alternates.optJSONObject(i)?.optJSONObject("trip") ?: continue
                val plan = parseTrip(altTrip) ?: continue
                if (isUsablePlan(plan)) parsed.add(plan)
            }
        }
        val deduplicated = deduplicate(parsed)
        require(deduplicated.isNotEmpty()) { "No routes returned" }
        return deduplicated
    }

    fun summarize(plans: List<RoutePlan>): List<RouteSummary> =
        plans.mapIndexed { index, plan ->
            RouteSummary(
                index = index,
                viaRoad = viaRoad(plan.steps),
                distanceMeters = plan.distanceMeters,
                etaSeconds = plan.durationSeconds,
                stepCount = plan.steps.size,
                geometryPointCount = plan.waypoints.size
            )
        }

    /** Formats the same primary road used by the route preview sheet. */
    fun viaRoad(steps: List<RouteStep>, fallbackTitle: String = "local roads"): String {
        val preferred = steps.firstOrNull { step ->
            val type = step.maneuverType.lowercase(Locale.US)
            step.instruction.isNotBlank() && type != "depart" && type != "arrive"
        } ?: steps.firstOrNull { step ->
            val type = step.maneuverType.lowercase(Locale.US)
            step.instruction.isNotBlank() && type != "depart"
        } ?: steps.getOrNull(1) ?: steps.firstOrNull()
        val raw = preferred?.instruction.orEmpty().trim()
        if (raw.isNotBlank()) {
            val target = Regex("(?i)\\b(?:onto|toward|on|via)\\s+(.+)$")
                .find(raw)
                ?.groupValues
                ?.get(1)
                ?.trim()
            val candidate = target ?: raw
            val formatted = StreetNameFormatter.formatManeuver(candidate) ?: candidate
            if (formatted.isNotBlank()) return formatted
        }
        return fallbackTitle.ifBlank { "local roads" }
    }

    private fun isUsablePlan(plan: RoutePlan): Boolean =
        plan.waypoints.size >= 2 &&
            plan.distanceMeters > 0.0 &&
            plan.durationSeconds > 0.0

    private fun deduplicate(plans: List<RoutePlan>): List<RoutePlan> {
        val kept = mutableListOf<RoutePlan>()
        for (plan in plans) {
            val duplicate = kept.any { earlier -> routesMatch(earlier, plan) }
            if (!duplicate) kept.add(plan)
        }
        return kept
    }

    private fun routesMatch(first: RoutePlan, second: RoutePlan): Boolean {
        val sameMeta = abs(first.distanceMeters - second.distanceMeters) <= 1.0 &&
            abs(first.durationSeconds - second.durationSeconds) <= 1.0 &&
            viaRoad(first.steps).equals(viaRoad(second.steps), ignoreCase = true)
        if (sameMeta) return true
        val forward = geometryOverlap(first.waypoints, second.waypoints)
        val backward = geometryOverlap(second.waypoints, first.waypoints)
        return minOf(forward, backward) >= GEOMETRY_OVERLAP_THRESHOLD
    }

    private fun geometryOverlap(first: List<GeoPoint>, second: List<GeoPoint>): Double {
        val samples = samplePolyline(first)
        if (samples.isEmpty() || second.size < 2) return 0.0
        var closeSamples = 0
        for (sample in samples) {
            if (distanceToPolylineMeters(sample, second) <= GEOMETRY_TOLERANCE_METERS) {
                closeSamples++
            }
        }
        return closeSamples.toDouble() / samples.size.toDouble()
    }

    private fun samplePolyline(waypoints: List<GeoPoint>): List<GeoPoint> {
        if (waypoints.isEmpty()) return emptyList()
        if (waypoints.size <= GEOMETRY_SAMPLES) return waypoints
        return (0 until GEOMETRY_SAMPLES).map { i ->
            val index = (i.toLong() * (waypoints.lastIndex).toLong() / (GEOMETRY_SAMPLES - 1).toLong()).toInt()
            waypoints[index]
        }
    }

    private fun distanceToPolylineMeters(point: GeoPoint, line: List<GeoPoint>): Double {
        var best = Double.MAX_VALUE
        for (i in 0 until line.lastIndex) {
            val distance = distanceToSegmentMeters(point, line[i], line[i + 1])
            if (distance < best) best = distance
        }
        return best
    }

    private fun distanceToSegmentMeters(point: GeoPoint, start: GeoPoint, end: GeoPoint): Double {
        val midLatRad = Math.toRadians((start.latitude + end.latitude) * 0.5)
        val metersPerLon = 111_320.0 * cos(midLatRad)
        val metersPerLat = 110_540.0
        val ax = 0.0
        val ay = 0.0
        val bx = (end.longitude - start.longitude) * metersPerLon
        val by = (end.latitude - start.latitude) * metersPerLat
        val px = (point.longitude - start.longitude) * metersPerLon
        val py = (point.latitude - start.latitude) * metersPerLat
        val dx = bx - ax
        val dy = by - ay
        val lengthSquared = dx * dx + dy * dy
        val t = if (lengthSquared <= 1e-9) {
            0.0
        } else {
            ((px * dx + py * dy) / lengthSquared).coerceIn(0.0, 1.0)
        }
        return hypot(px - dx * t, py - dy * t)
    }

    private fun parseTrip(trip: JSONObject): RoutePlan? {
        val legs = trip.optJSONArray("legs")
        val waypoints = ArrayList<GeoPoint>()
        val steps = mutableListOf<RouteStep>()
        val legSummaries = mutableListOf<JSONObject>()
        if (legs != null) {
            for (legIdx in 0 until legs.length()) {
                val leg = legs.optJSONObject(legIdx) ?: continue
                leg.optJSONObject("summary")?.let { legSummaries.add(it) }
                // Valhalla puts the encoded shape on each leg; older servers also
                // repeat it on trip.shape, so read the leg shape first.
                val legWaypoints = decodePolyline6(leg.optString("shape"))
                if (legWaypoints.isEmpty()) continue
                val offset = waypoints.size
                waypoints.addAll(legWaypoints)
                steps.addAll(parseManeuvers(leg, waypoints, offset))
            }
        }
        if (waypoints.size < 2) {
            val tripWaypoints = decodePolyline6(trip.optString("shape"))
            if (tripWaypoints.size < 2) return null
            waypoints.clear()
            waypoints.addAll(tripWaypoints)
            steps.clear()
            if (legs != null) {
                for (legIdx in 0 until legs.length()) {
                    val leg = legs.optJSONObject(legIdx) ?: continue
                    steps.addAll(parseManeuvers(leg, waypoints, 0))
                }
            }
        }
        val summary = trip.optJSONObject("summary")
        var distanceMeters = summary?.optDouble("length", 0.0)?.times(1000.0) ?: 0.0
        var durationSeconds = summary?.optDouble("time", 0.0) ?: 0.0
        if (distanceMeters <= 0.0 || durationSeconds <= 0.0) {
            for (legSummary in legSummaries) {
                if (distanceMeters <= 0.0) {
                    distanceMeters += legSummary.optDouble("length", 0.0) * 1000.0
                }
                if (durationSeconds <= 0.0) {
                    durationSeconds += legSummary.optDouble("time", 0.0)
                }
            }
        }
        return RoutePlan(
            waypoints = waypoints,
            distanceMeters = distanceMeters,
            durationSeconds = durationSeconds,
            steps = steps
        )
    }

    private fun parseManeuvers(
        leg: JSONObject,
        waypoints: List<GeoPoint>,
        offset: Int
    ): List<RouteStep> {
        val maneuvers = leg.optJSONArray("maneuvers") ?: return emptyList()
        val parsed = mutableListOf<RouteStep>()
        for (mIdx in 0 until maneuvers.length()) {
            val maneuver = maneuvers.optJSONObject(mIdx) ?: continue
            val instruction = maneuver.optString("instruction").trim()
            if (instruction.isBlank()) continue
            val beginIndex = (offset + maneuver.optInt("begin_shape_index", 0))
                .coerceIn(0, waypoints.lastIndex)
            val location = waypoints.getOrNull(beginIndex) ?: continue
            val typeCode = maneuver.optInt("type", -1)
            val (maneuverType, maneuverModifier) = mapManeuverType(
                typeCode,
                maneuver.optString("modifier")
            )
            parsed.add(
                RouteStep(
                    instruction = instruction,
                    distanceMeters = maneuver.optDouble("length", 0.0) * 1000.0,
                    maneuverLocation = location,
                    lanes = ValhallaLaneSignParser.parseLanes(maneuver),
                    sign = ValhallaLaneSignParser.parseSign(maneuver),
                    maneuverType = maneuverType,
                    maneuverModifier = maneuverModifier,
                    roundaboutExitCount = RoundaboutExitHelper.parseExitCount(maneuver)
                )
            )
        }
        return parsed
    }

    private fun mapManeuverType(typeCode: Int, rawModifier: String): Pair<String, String> {
        val raw = rawModifier.trim().lowercase(Locale.US)
        val type = when (typeCode) {
            1, 2, 3 -> "depart"
            4, 5, 6 -> "arrive"
            7 -> "new name"
            8, 22 -> "continue"
            9, 10, 11, 12, 13, 14, 15, 16 -> "turn"
            17, 18, 19 -> "ramp"
            20, 21 -> "exit"
            23, 24 -> "fork"
            25 -> "merge"
            26, 27 -> "roundabout"
            28, 29 -> "ferry"
            else -> ""
        }
        val modifier = when (typeCode) {
            2 -> "right"
            3 -> "left"
            9 -> "slight right"
            10 -> "right"
            11 -> "sharp right"
            12 -> "uturn right"
            13 -> "uturn left"
            14 -> "sharp left"
            15 -> "left"
            16 -> "slight left"
            17, 22 -> "straight"
            18 -> "right"
            19 -> "left"
            20 -> "right"
            21 -> "left"
            23 -> "slight right"
            24 -> "slight left"
            else -> raw
        }
        return type to modifier
    }

    private fun decodePolyline6(encoded: String): List<GeoPoint> {
        if (encoded.isBlank()) return emptyList()
        val points = ArrayList<GeoPoint>()
        var index = 0
        var lat = 0
        var lng = 0
        while (index < encoded.length) {
            var shift = 0
            var result = 0
            var byte: Int
            do {
                byte = encoded[index++].code - 63
                result = result or ((byte and 0x1f) shl shift)
                shift += 5
            } while (byte >= 0x20 && index < encoded.length)
            val deltaLat = if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)
            lat += deltaLat

            shift = 0
            result = 0
            do {
                byte = encoded[index++].code - 63
                result = result or ((byte and 0x1f) shl shift)
                shift += 5
            } while (byte >= 0x20 && index < encoded.length)
            val deltaLng = if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)
            lng += deltaLng

            points.add(GeoPoint(latitude = lat / 1e6, longitude = lng / 1e6))
        }
        return points
    }
}
