package com.example.razornav.routing

import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import org.json.JSONObject

/** One OSM road edge with posted speed tags and geometry for matching. */
data class SpeedLimitEdge(
    val id: Long,
    val roadName: String?,
    val roadRef: String?,
    val highway: String?,
    val forwardLimitMph: Int?,
    val backwardLimitMph: Int?,
    val baseLimitMph: Int?,
    val geometry: List<GeoPoint>,
    val center: GeoPoint?
) {
    val roadKey: String
        get() = listOfNotNull(
            roadName?.takeIf { it.isNotBlank() },
            roadRef?.takeIf { it.isNotBlank() },
            highway?.takeIf { it.isNotBlank() }
        ).joinToString("|").lowercase(Locale.US)
}

data class SpeedLimitResolution(
    val speedLimitMph: Int?,
    val roadKey: String?,
    val routeEdgeIndex: Int?
)

/**
 * Pure parsing, geometry matching, and stabilization for posted speed limits.
 * It uses no API keys and does not fetch data. Pennsylvania/US bare numeric
 * maxspeed values are miles per hour. Explicit km/h values and Valhalla metric
 * edge speed limits are converted to the nearest 5 mph.
 */
class SpeedLimitResolver {

    private var confirmedLimitMph: Int? = null
    private var confirmedRoadKey: String? = null
    private var confirmedPoint: GeoPoint? = null
    private var candidateActive: Boolean = false
    private var candidateLimitMph: Int? = null
    private var candidateRoadKey: String? = null
    private var candidateStreak: Int = 0
    private var candidateStartMs: Long = 0L
    private var candidateStartPoint: GeoPoint? = null
    private var lastPoint: GeoPoint? = null
    private var distanceSinceConfirmedMeters: Double = 0.0
    private var lastHeadingDeg: Double? = null

    fun reset() {
        confirmedLimitMph = null
        confirmedRoadKey = null
        confirmedPoint = null
        clearCandidate()
        lastPoint = null
        distanceSinceConfirmedMeters = 0.0
        lastHeadingDeg = null
    }

    fun update(
        point: GeoPoint,
        headingDeg: Double?,
        edges: List<SpeedLimitEdge>,
        routeWaypoints: List<GeoPoint>,
        isNavigating: Boolean,
        nowMs: Long
    ): SpeedLimitResolution {
        val travelHeading = headingDeg ?: lastHeadingDeg
        if (headingDeg != null) lastHeadingDeg = headingDeg

        lastPoint?.let { previous ->
            distanceSinceConfirmedMeters += distanceMeters(previous, point)
        }
        lastPoint = point

        val routeProjection = if (isNavigating && routeWaypoints.size >= 2) {
            projectOntoPath(point, routeWaypoints)
        } else {
            null
        }
        val routeValid = routeProjection == null ||
            routeProjection.distanceMeters <= MAX_PERPENDICULAR_METERS
        val routeEdgeIndex = routeProjection?.edgeIndex
        val referencePoint = if (routeProjection != null && routeValid) {
            routeProjection.projectedPoint
        } else {
            point
        }
        val referenceHeading = travelHeading ?: routeProjection?.bearingDeg

        val best = if (routeValid) {
            edges.asSequence()
                .mapNotNull { edge -> matchEdge(referencePoint, referenceHeading, edge) }
                .minByOrNull { it.score }
        } else {
            null
        }

        val matchedLimit = best?.let { postedLimitFor(it.edge, it.edgeForward) }
        val matchedRoadKey = best?.edge?.roadKey?.takeIf { it.isNotBlank() }

        if (matchedLimit != null && matchedRoadKey != null) {
            if (confirmedLimitMph == matchedLimit) {
                confirmedRoadKey = matchedRoadKey
                confirmedPoint = point
                distanceSinceConfirmedMeters = 0.0
                clearCandidate()
                return SpeedLimitResolution(confirmedLimitMph, confirmedRoadKey, routeEdgeIndex)
            }
            if (!candidateActive ||
                candidateLimitMph != matchedLimit ||
                candidateRoadKey != matchedRoadKey
            ) {
                startCandidate(matchedLimit, matchedRoadKey, point, nowMs)
            } else {
                candidateStreak++
            }
            if (candidateReady(point, nowMs)) {
                confirmedLimitMph = matchedLimit
                confirmedRoadKey = matchedRoadKey
                confirmedPoint = point
                distanceSinceConfirmedMeters = 0.0
                clearCandidate()
            }
            return SpeedLimitResolution(confirmedLimitMph, confirmedRoadKey, routeEdgeIndex)
        }

        val roadChanged = matchedRoadKey != null &&
            confirmedRoadKey != null &&
            matchedRoadKey != confirmedRoadKey
        if (!candidateActive ||
            candidateLimitMph != null ||
            candidateRoadKey != matchedRoadKey
        ) {
            startCandidate(null, matchedRoadKey, point, nowMs)
        } else {
            candidateStreak++
        }
        val overUntaggedDistance = distanceSinceConfirmedMeters >= STALE_DISTANCE_METERS
        if (candidateReady(point, nowMs) && (roadChanged || overUntaggedDistance)) {
            confirmedLimitMph = null
            confirmedRoadKey = null
            confirmedPoint = null
            distanceSinceConfirmedMeters = 0.0
            clearCandidate()
        }
        return SpeedLimitResolution(confirmedLimitMph, confirmedRoadKey, routeEdgeIndex)
    }

    private fun startCandidate(
        limitMph: Int?,
        roadKey: String?,
        point: GeoPoint,
        nowMs: Long
    ) {
        candidateActive = true
        candidateLimitMph = limitMph
        candidateRoadKey = roadKey
        candidateStreak = 1
        candidateStartMs = nowMs
        candidateStartPoint = point
    }

    private fun clearCandidate() {
        candidateActive = false
        candidateLimitMph = null
        candidateRoadKey = null
        candidateStreak = 0
        candidateStartMs = 0L
        candidateStartPoint = null
    }

    private fun candidateReady(point: GeoPoint, nowMs: Long): Boolean {
        if (candidateStreak < MIN_CONSECUTIVE_READINGS) return false
        val elapsed = nowMs - candidateStartMs
        val moved = candidateStartPoint?.let { distanceMeters(it, point) } ?: 0.0
        return elapsed >= MIN_CONFIRM_MS || moved >= MIN_CONFIRM_METERS
    }

    private fun postedLimitFor(edge: SpeedLimitEdge, edgeForward: Boolean): Int? {
        val directional = if (edgeForward) edge.forwardLimitMph else edge.backwardLimitMph
        return directional ?: edge.baseLimitMph
    }

    private fun matchEdge(
        referencePoint: GeoPoint,
        headingDeg: Double?,
        edge: SpeedLimitEdge
    ): EdgeMatch? {
        val projection = projectOntoEdge(referencePoint, edge) ?: return null
        if (projection.distanceMeters > MAX_PERPENDICULAR_METERS) return null
        var headingDelta = 0.0
        var edgeForward = true
        val segmentBearing = projection.bearingDeg
        if (segmentBearing != null && headingDeg != null) {
            val forwardDelta = angleDeltaDeg(headingDeg, segmentBearing)
            val backwardDelta = angleDeltaDeg(headingDeg, segmentBearing + 180.0)
            if (forwardDelta <= backwardDelta) {
                headingDelta = forwardDelta
                edgeForward = true
            } else {
                headingDelta = backwardDelta
                edgeForward = false
            }
            if (headingDelta > MAX_HEADING_DELTA_DEG) return null
        }
        return EdgeMatch(
            edge = edge,
            perpendicularMeters = projection.distanceMeters,
            headingDeltaDeg = headingDelta,
            edgeForward = edgeForward
        )
    }

    private fun projectOntoEdge(point: GeoPoint, edge: SpeedLimitEdge): Projection? {
        if (edge.geometry.size >= 2) {
            return projectOntoPath(point, edge.geometry)?.let { path ->
                Projection(
                    distanceMeters = path.distanceMeters,
                    bearingDeg = path.bearingDeg,
                    projectedPoint = path.projectedPoint,
                    edgeIndex = path.edgeIndex
                )
            }
        }
        val single = edge.geometry.firstOrNull() ?: edge.center ?: return null
        return Projection(
            distanceMeters = distanceMeters(point, single),
            bearingDeg = null,
            projectedPoint = single,
            edgeIndex = 0
        )
    }

    private fun projectOntoPath(point: GeoPoint, path: List<GeoPoint>): Projection? {
        if (path.isEmpty()) return null
        if (path.size == 1) {
            return Projection(
                distanceMeters = distanceMeters(point, path[0]),
                bearingDeg = null,
                projectedPoint = path[0],
                edgeIndex = 0
            )
        }
        var best: Projection? = null
        for (i in 0 until path.lastIndex) {
            val projection = projectPointToSegment(point, path[i], path[i + 1], i)
            if (best == null || projection.distanceMeters < best.distanceMeters) {
                best = projection
            }
        }
        return best
    }

    private fun projectPointToSegment(
        point: GeoPoint,
        a: GeoPoint,
        b: GeoPoint,
        edgeIndex: Int
    ): Projection {
        val latRad = Math.toRadians(point.latitude)
        val metersPerLat = 111_320.0
        val metersPerLon = 111_320.0 * cos(latRad)
        val ax = (a.longitude - point.longitude) * metersPerLon
        val ay = (a.latitude - point.latitude) * metersPerLat
        val bx = (b.longitude - point.longitude) * metersPerLon
        val by = (b.latitude - point.latitude) * metersPerLat
        val dx = bx - ax
        val dy = by - ay
        val lengthSq = dx * dx + dy * dy
        val t = if (lengthSq <= 0.0001) {
            0.0
        } else {
            ((-ax) * dx + (-ay) * dy) / lengthSq
        }.coerceIn(0.0, 1.0)
        val cx = ax + dx * t
        val cy = ay + dy * t
        val perpendicular = hypot(cx, cy)
        val projectedPoint = GeoPoint(
            latitude = a.latitude + (b.latitude - a.latitude) * t,
            longitude = a.longitude + (b.longitude - a.longitude) * t
        )
        val segmentBearing = if (distanceMeters(a, b) >= 0.5) {
            bearingDegrees(a, b)
        } else {
            null
        }
        return Projection(
            distanceMeters = perpendicular,
            bearingDeg = segmentBearing,
            projectedPoint = projectedPoint,
            edgeIndex = edgeIndex
        )
    }

    private data class EdgeMatch(
        val edge: SpeedLimitEdge,
        val perpendicularMeters: Double,
        val headingDeltaDeg: Double,
        val edgeForward: Boolean
    ) {
        val score: Double get() = perpendicularMeters + headingDeltaDeg * 0.05
    }

    private data class Projection(
        val distanceMeters: Double,
        val bearingDeg: Double?,
        val projectedPoint: GeoPoint,
        val edgeIndex: Int
    )

    companion object {
        private const val MAX_PERPENDICULAR_METERS = 25.0
        private const val MAX_HEADING_DELTA_DEG = 45.0
        private const val STALE_DISTANCE_METERS = 150.0
        private const val MIN_CONSECUTIVE_READINGS = 2
        private const val MIN_CONFIRM_MS = 1_500L
        private const val MIN_CONFIRM_METERS = 25.0
        private const val KMH_TO_MPH = 0.621371

        fun parseSpeedMph(raw: String?, assumeKmh: Boolean = false): Int? {
            val clean = raw?.trim()?.lowercase(Locale.US).orEmpty()
            if (clean.isBlank()) return null
            if (clean.contains("@") || clean.contains(";")) return null
            if (clean == "none" || clean == "signals" || clean == "variable" ||
                clean == "walk" || clean == "national"
            ) {
                return null
            }
            val numberMatch = Regex("""(\d+(?:\.\d+)?)""").find(clean) ?: return null
            val value = numberMatch.groupValues[1].toDoubleOrNull() ?: return null
            val hasKmh = clean.contains("km/h") || clean.contains("kmh") || clean.contains("kph")
            val hasMph = clean.contains("mph") || clean.contains("mp/h")
            val isBareNumber = Regex("""^\d+(?:\.\d+)?$""").matches(clean)
            if (!hasKmh && !hasMph && !isBareNumber && !assumeKmh) return null
            val metric = hasKmh || assumeKmh
            val mph = if (metric) value * KMH_TO_MPH else value
            val result = if (metric) nearestFiveMph(mph) else mph.roundToInt()
            return result.takeIf { it in 5..130 }
        }

        fun fromValhallaEdgeSpeedLimitKmh(valueKmh: Double?): Int? {
            if (valueKmh == null || valueKmh <= 0.0) return null
            return nearestFiveMph(valueKmh * KMH_TO_MPH).takeIf { it in 5..130 }
        }

        fun nearestFiveMph(mph: Double): Int =
            ((mph / 5.0).roundToInt() * 5).coerceAtLeast(5)

        fun edgeFromTags(
            id: Long,
            tags: JSONObject,
            geometry: List<GeoPoint>,
            center: GeoPoint?
        ): SpeedLimitEdge? {
            val highway = tags.optString("highway").trim().takeIf { it.isNotBlank() }
                ?: return null
            val name = tags.optString("name").trim().takeIf { it.isNotBlank() }
            val ref = tags.optString("ref").trim().takeIf { it.isNotBlank() }
            val base = parseSpeedMph(tags.optString("maxspeed"))
            val forward = parseSpeedMph(tags.optString("maxspeed:forward"))
            val backward = parseSpeedMph(tags.optString("maxspeed:backward"))
            if (base == null && forward == null && backward == null &&
                name == null && ref == null
            ) {
                return null
            }
            return SpeedLimitEdge(
                id = id,
                roadName = name,
                roadRef = ref,
                highway = highway,
                forwardLimitMph = forward,
                backwardLimitMph = backward,
                baseLimitMph = base,
                geometry = geometry,
                center = center
            )
        }

        fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
            val lat1 = Math.toRadians(a.latitude)
            val lat2 = Math.toRadians(b.latitude)
            val dLat = lat2 - lat1
            val dLon = Math.toRadians(b.longitude - a.longitude)
            val h = sin(dLat / 2) * sin(dLat / 2) +
                cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
            return 2 * 6_371_000.0 * atan2(kotlin.math.sqrt(h), kotlin.math.sqrt(1 - h))
        }

        fun bearingDegrees(a: GeoPoint, b: GeoPoint): Double {
            val lat1 = Math.toRadians(a.latitude)
            val lat2 = Math.toRadians(b.latitude)
            val dLon = Math.toRadians(b.longitude - a.longitude)
            val y = sin(dLon) * cos(lat2)
            val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
            return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
        }

        fun angleDeltaDeg(a: Double, b: Double): Double {
            val raw = abs(a - b) % 360.0
            return if (raw > 180.0) 360.0 - raw else raw
        }
    }
}
