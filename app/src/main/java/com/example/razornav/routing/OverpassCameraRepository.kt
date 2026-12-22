package com.example.razornav.routing

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Camera kinds stored in the shared cache: OSM speed/red-light and DeFlock plate readers. */
enum class CameraKind {
    SPEED,
    RED_LIGHT,
    ALPR
}

/** Every OpenStreetMap road feature returned by the single combined query. */
enum class RoadFeatureKind {
    SPEED_CAMERA,
    RED_LIGHT_CAMERA,
    ALPR_CAMERA,
    SCHOOL,
    RAILROAD_CROSSING,
    STOP_SIGN,
    TRAFFIC_SIGNAL
}

/** A fixed speed, red-light or DeFlock plate-reader camera from OpenStreetMap or the cache. */
data class SpeedCamera(
    val id: String,
    val location: GeoPoint,
    val maxSpeedMph: Int? = null,
    val directionDegrees: Double? = null,
    val kind: CameraKind = CameraKind.SPEED,
    val operatorName: String? = null
) {
    companion object {
        private val CARDINAL_DIRECTIONS = mapOf(
            "n" to 0.0,
            "north" to 0.0,
            "nne" to 22.5,
            "ne" to 45.0,
            "northeast" to 45.0,
            "north-east" to 45.0,
            "ene" to 67.5,
            "e" to 90.0,
            "east" to 90.0,
            "ese" to 112.5,
            "se" to 135.0,
            "southeast" to 135.0,
            "south-east" to 135.0,
            "sse" to 157.5,
            "s" to 180.0,
            "south" to 180.0,
            "ssw" to 202.5,
            "sw" to 225.0,
            "southwest" to 225.0,
            "south-west" to 225.0,
            "wsw" to 247.5,
            "w" to 270.0,
            "west" to 270.0,
            "wnw" to 292.5,
            "nw" to 315.0,
            "northwest" to 315.0,
            "north-west" to 315.0,
            "nnw" to 337.5
        )

        /** Parses OSM maxspeed values the same way as the road environment provider. */
        fun parseMaxSpeedMph(raw: String?): Int? = SpeedLimitResolver.parseSpeedMph(raw)

        /** Parses numeric degree or cardinal OSM direction tags. */
        fun parseDirectionDegrees(raw: String?): Double? {
            val text = raw?.trim()?.lowercase(Locale.US) ?: return null
            if (text.isEmpty()) return null
            val numeric = Regex("""^([+-]?\d+(?:\.\d+)?)\s*(?:°|deg)?$""")
                .matchEntire(text)
            if (numeric != null) {
                val value = numeric.groupValues[1].toDoubleOrNull() ?: return null
                return ((value % 360.0) + 360.0) % 360.0
            }
            CARDINAL_DIRECTIONS[text]?.let { return it }
            val compact = text.replace(" ", "").replace("_", "-")
            return CARDINAL_DIRECTIONS[compact]
        }
    }
}

/** One road feature with optional tags used by the map and alert helpers. */
data class RoadFeature(
    val id: String,
    val kind: RoadFeatureKind,
    val location: GeoPoint,
    val name: String? = null,
    val maxSpeedMph: Int? = null,
    val directionDegrees: Double? = null,
    val directionTag: String? = null,
    val wayDirectionDegrees: Double? = null,
    val operatorName: String? = null
) {
    fun toSpeedCamera(): SpeedCamera? = when (kind) {
        RoadFeatureKind.SPEED_CAMERA -> SpeedCamera(
            id = id,
            location = location,
            maxSpeedMph = maxSpeedMph,
            directionDegrees = directionDegrees,
            kind = CameraKind.SPEED
        )
        RoadFeatureKind.RED_LIGHT_CAMERA -> SpeedCamera(
            id = id,
            location = location,
            maxSpeedMph = maxSpeedMph,
            directionDegrees = directionDegrees,
            kind = CameraKind.RED_LIGHT
        )
        RoadFeatureKind.ALPR_CAMERA -> SpeedCamera(
            id = id,
            location = location,
            maxSpeedMph = null,
            directionDegrees = null,
            kind = CameraKind.ALPR,
            operatorName = operatorName
        )
        else -> null
    }

    companion object {
        fun fromCamera(camera: SpeedCamera): RoadFeature = RoadFeature(
            id = camera.id,
            kind = when (camera.kind) {
                CameraKind.SPEED -> RoadFeatureKind.SPEED_CAMERA
                CameraKind.RED_LIGHT -> RoadFeatureKind.RED_LIGHT_CAMERA
                CameraKind.ALPR -> RoadFeatureKind.ALPR_CAMERA
            },
            location = camera.location,
            maxSpeedMph = camera.maxSpeedMph,
            directionDegrees = camera.directionDegrees,
            operatorName = camera.operatorName
        )
    }
}

/** Immutable result of one combined Overpass fetch or cache read. */
data class RoadFeatureSnapshot(
    val features: List<RoadFeature> = emptyList()
) {
    fun speedCameras(): List<SpeedCamera> = features.mapNotNull { it.toSpeedCamera() }

    fun schoolZones(): List<RoadFeature> =
        features.filter { it.kind == RoadFeatureKind.SCHOOL }

    fun railroadCrossings(): List<RoadFeature> =
        features.filter { it.kind == RoadFeatureKind.RAILROAD_CROSSING }

    fun intersectionControls(): List<RoadFeature> =
        features.filter {
            it.kind == RoadFeatureKind.STOP_SIGN ||
                it.kind == RoadFeatureKind.TRAFFIC_SIGNAL
        }
}

/** Shared distance and bearing checks for OSM camera filtering. */
object SpeedCameraGeo {
    private const val EARTH_RADIUS_METERS = 6_371_000.0

    fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val dLat = Math.toRadians(b.latitude - a.latitude)
        val dLon = Math.toRadians(b.longitude - a.longitude)
        val sinLat = kotlin.math.sin(dLat / 2.0)
        val sinLon = kotlin.math.sin(dLon / 2.0)
        val h = sinLat * sinLat + kotlin.math.cos(lat1) * kotlin.math.cos(lat2) * sinLon * sinLon
        return 2.0 * EARTH_RADIUS_METERS * kotlin.math.asin(kotlin.math.sqrt(h.coerceIn(0.0, 1.0)))
    }

    fun bearingDegrees(from: GeoPoint, to: GeoPoint): Double {
        val lat1 = Math.toRadians(from.latitude)
        val lat2 = Math.toRadians(to.latitude)
        val dLon = Math.toRadians(to.longitude - from.longitude)
        val y = kotlin.math.sin(dLon) * kotlin.math.cos(lat2)
        val x = kotlin.math.cos(lat1) * kotlin.math.sin(lat2) -
                kotlin.math.sin(lat1) * kotlin.math.cos(lat2) * kotlin.math.cos(dLon)
        return (Math.toDegrees(kotlin.math.atan2(y, x)) + 360.0) % 360.0
    }

    fun angularDifferenceDegrees(a: Double, b: Double): Double {
        val diff = kotlin.math.abs((a - b) % 360.0)
        return if (diff > 180.0) 360.0 - diff else diff
    }

    /** Shortest distance from a point to a polyline in meters. */
    fun distanceToPolylineMeters(point: GeoPoint, waypoints: List<GeoPoint>): Double {
        if (waypoints.isEmpty()) return Double.POSITIVE_INFINITY
        if (waypoints.size == 1) return distanceMeters(point, waypoints.first())

        val metersPerDegreeLat = 111_320.0
        val metersPerDegreeLon = 111_320.0 * kotlin.math.cos(Math.toRadians(point.latitude))
        var best = Double.POSITIVE_INFINITY
        for (i in 0 until waypoints.lastIndex) {
            val a = waypoints[i]
            val b = waypoints[i + 1]
            val ax = (a.longitude - point.longitude) * metersPerDegreeLon
            val ay = (a.latitude - point.latitude) * metersPerDegreeLat
            val bx = (b.longitude - point.longitude) * metersPerDegreeLon
            val by = (b.latitude - point.latitude) * metersPerDegreeLat
            val dx = bx - ax
            val dy = by - ay
            val lengthSquared = dx * dx + dy * dy
            val t = if (lengthSquared <= 1e-9) {
                0.0
            } else {
                (-(ax * dx + ay * dy) / lengthSquared).coerceIn(0.0, 1.0)
            }
            val px = ax + t * dx
            val py = ay + t * dy
            val dist = kotlin.math.sqrt(px * px + py * py)
            if (dist < best) best = dist
        }
        return best
    }
}

/** Removes duplicate OSM cameras and cameras that match an existing alert. */
object SpeedCameraDedup {
    const val DEDUP_RADIUS_METERS = 35.0

    fun dedupe(
        cameras: List<SpeedCamera>,
        existingAlertLocations: List<GeoPoint> = emptyList()
    ): List<SpeedCamera> {
        val accepted = mutableListOf<SpeedCamera>()
        val seenIds = mutableSetOf<String>()
        for (camera in cameras) {
            if (!seenIds.add(camera.id)) continue
            if (existingAlertLocations.any {
                    SpeedCameraGeo.distanceMeters(it, camera.location) <= DEDUP_RADIUS_METERS
                }
            ) continue
            if (accepted.any {
                    it.kind == camera.kind &&
                        SpeedCameraGeo.distanceMeters(it.location, camera.location) <=
                        DEDUP_RADIUS_METERS
                }
            ) continue
            accepted.add(camera)
        }
        return accepted
    }
}

/**
 * Keyless OpenStreetMap road feature repository with one combined query and
 * a local persistent cache. It returns cameras, schools, railroad crossings,
 * stop signs and traffic signals. It uses a padded route box while navigating
 * and a 5 km area while free driving. Free-drive updates re-fetch only after
 * 2 km of movement or 24 h.
 */
class OverpassCameraRepository(
    context: Context,
    private val endpoints: List<String> = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter"
    )
) {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )
    private val lock = Any()
    private val endpointCooldownUntilMs = ConcurrentHashMap<String, Long>()

    private var cachedById: MutableMap<String, RoadFeature> = loadCachedFeatures()
    private var cachedRouteKey: String? = prefs.getString(KEY_ROUTE_KEY, null)
    private var cachedRouteFeatures: List<RoadFeature> =
        decodeFeatureArray(prefs.getString(KEY_ROUTE_FEATURES, null))
    private var cachedFreeAnchor: GeoPoint? = decodePoint(prefs.getString(KEY_FREE_ANCHOR, null))
    private var cachedFreeFetchedAtMs: Long = prefs.getLong(KEY_FREE_FETCHED_AT_MS, 0L)

    init {
        val savedVersion = prefs.getInt(KEY_CACHE_SCHEMA_VERSION, 1)
        if (savedVersion < CACHE_SCHEMA_VERSION) {
            cachedRouteKey = null
            cachedRouteFeatures = emptyList()
            cachedFreeAnchor = null
            cachedFreeFetchedAtMs = 0L
            prefs.edit {
                remove(KEY_ROUTE_KEY)
                remove(KEY_ROUTE_FEATURES)
                remove(KEY_FREE_ANCHOR)
                remove(KEY_FREE_FETCHED_AT_MS)
                putInt(KEY_CACHE_SCHEMA_VERSION, CACHE_SCHEMA_VERSION)
            }
        }
    }

    suspend fun fetchForRoute(waypoints: List<GeoPoint>): List<SpeedCamera> =
        fetchFeaturesForRoute(waypoints).speedCameras()

    suspend fun fetchNear(point: GeoPoint): List<SpeedCamera> =
        fetchFeaturesNear(point).speedCameras()

    suspend fun fetchFeaturesForRoute(waypoints: List<GeoPoint>): RoadFeatureSnapshot =
        withContext(Dispatchers.IO) {
            if (waypoints.size < 2) return@withContext RoadFeatureSnapshot()
            val key = routeKey(waypoints)

            synchronized(lock) {
                if (key == cachedRouteKey) {
                    return@withContext RoadFeatureSnapshot(cachedRouteFeatures)
                }
            }

            var minLat = waypoints.first().latitude
            var maxLat = waypoints.first().latitude
            var minLon = waypoints.first().longitude
            var maxLon = waypoints.first().longitude
            for (point in waypoints) {
                if (point.latitude < minLat) minLat = point.latitude
                if (point.latitude > maxLat) maxLat = point.latitude
                if (point.longitude < minLon) minLon = point.longitude
                if (point.longitude > maxLon) maxLon = point.longitude
            }
            val pad = ROUTE_BBOX_PAD_DEGREES
            val south = minLat - pad
            val west = minLon - pad
            val north = maxLat + pad
            val east = maxLon + pad
            val query = buildRoadFeatureQuery("($south,$west,$north,$east)")

            val response = executeOverpassQuery(query)
            if (response == null) {
                synchronized(lock) {
                    return@withContext RoadFeatureSnapshot(
                        filterFeaturesNearRoute(cachedById.values.toList(), waypoints)
                    )
                }
            }

            val fetched = parseOverpassResponse(response)
            if (fetched == null) {
                synchronized(lock) {
                    return@withContext RoadFeatureSnapshot(
                        filterFeaturesNearRoute(cachedById.values.toList(), waypoints)
                    )
                }
            }
            synchronized(lock) {
                mergeIntoCache(fetched)
                cachedRouteKey = key
                cachedRouteFeatures = fetched
                prefs.edit {
                    putString(KEY_ROUTE_KEY, key)
                    putString(KEY_ROUTE_FEATURES, encodeFeatureList(fetched))
                }
            }
            RoadFeatureSnapshot(fetched)
        }

    suspend fun fetchFeaturesNear(point: GeoPoint): RoadFeatureSnapshot =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            synchronized(lock) {
                val anchor = cachedFreeAnchor
                if (anchor != null &&
                    now - cachedFreeFetchedAtMs < FREE_DRIVE_CACHE_TTL_MS &&
                    SpeedCameraGeo.distanceMeters(anchor, point) <= FREE_DRIVE_MOVE_THRESHOLD_METERS
                ) {
                    return@withContext RoadFeatureSnapshot(
                        filterFeaturesNearPoint(cachedById.values.toList(), point)
                    )
                }
            }

            val query = buildRoadFeatureQuery(
                "(around:$FREE_DRIVE_RADIUS_METERS,${point.latitude},${point.longitude})"
            )
            val response = executeOverpassQuery(query)
            if (response == null) {
                synchronized(lock) {
                    return@withContext RoadFeatureSnapshot(
                        filterFeaturesNearPoint(cachedById.values.toList(), point)
                    )
                }
            }

            val fetched = parseOverpassResponse(response)
            if (fetched == null) {
                synchronized(lock) {
                    return@withContext RoadFeatureSnapshot(
                        filterFeaturesNearPoint(cachedById.values.toList(), point)
                    )
                }
            }
            synchronized(lock) {
                mergeIntoCache(fetched)
                cachedFreeAnchor = point
                cachedFreeFetchedAtMs = now
                prefs.edit {
                    putString(KEY_FREE_ANCHOR, encodePoint(point))
                    putLong(KEY_FREE_FETCHED_AT_MS, now)
                }
            }
            RoadFeatureSnapshot(fetched)
        }

    fun cachedCameras(): List<SpeedCamera> = synchronized(lock) {
        cachedById.values.toList().mapNotNull { it.toSpeedCamera() }
    }

    fun cachedFeatures(): List<RoadFeature> = synchronized(lock) {
        cachedById.values.toList()
    }

    /** One Overpass request for all road features used by the app. */
    private fun buildRoadFeatureQuery(areaFilter: String): String = """
        [out:json][timeout:10];
        (
          node$areaFilter["highway"="speed_camera"];
          node$areaFilter["highway"="traffic_signals"]["enforcement"="traffic_signals"];
          relation$areaFilter["enforcement"="traffic_signals"];
          nwr$areaFilter["amenity"="school"];
          nwr$areaFilter["hazard"="school_zone"];
          nwr$areaFilter["railway"="level_crossing"];
          node$areaFilter["highway"="stop"];
          node$areaFilter["highway"="traffic_signals"];
        );
        out body center;
        >;
        out skel qt;
    """.trimIndent()

    private fun mergeIntoCache(fetched: List<RoadFeature>) {
        val merged = LinkedHashMap<String, RoadFeature>()
        for (feature in cachedById.values) merged[feature.id] = feature
        for (feature in fetched) merged[feature.id] = feature
        val deduped = dedupeCamerasInFeatures(merged.values.toList())
        val trimmed = if (deduped.size > MAX_CACHED_FEATURES) {
            deduped.takeLast(MAX_CACHED_FEATURES)
        } else {
            deduped
        }
        cachedById = trimmed.associateBy { it.id }.toMutableMap()
        prefs.edit { putString(KEY_CACHED_FEATURES, encodeFeatureList(trimmed)) }
    }

    private fun dedupeCamerasInFeatures(features: List<RoadFeature>): List<RoadFeature> {
        val cameraFeatures = features.filter {
            it.kind == RoadFeatureKind.SPEED_CAMERA ||
                it.kind == RoadFeatureKind.RED_LIGHT_CAMERA ||
                it.kind == RoadFeatureKind.ALPR_CAMERA
        }
        val nonCameras = features.filter {
            it.kind != RoadFeatureKind.SPEED_CAMERA &&
                it.kind != RoadFeatureKind.RED_LIGHT_CAMERA &&
                it.kind != RoadFeatureKind.ALPR_CAMERA
        }
        val acceptedCameras = SpeedCameraDedup.dedupe(cameraFeatures.mapNotNull { it.toSpeedCamera() })
        return acceptedCameras.map { RoadFeature.fromCamera(it) } + nonCameras
    }

    private fun filterFeaturesNearRoute(
        features: List<RoadFeature>,
        waypoints: List<GeoPoint>
    ): List<RoadFeature> =
        features.filter { feature ->
            SpeedCameraGeo.distanceToPolylineMeters(feature.location, waypoints) <=
                ROUTE_CACHE_CORRIDOR_METERS
        }

    private fun filterFeaturesNearPoint(
        features: List<RoadFeature>,
        point: GeoPoint
    ): List<RoadFeature> =
        features.filter { feature ->
            SpeedCameraGeo.distanceMeters(feature.location, point) <=
                FREE_DRIVE_RADIUS_METERS + 1_000.0
        }

    private fun executeOverpassQuery(query: String): String? {
        val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
        val now = System.currentTimeMillis()
        for (baseUrl in endpoints) {
            val cooldownUntil = endpointCooldownUntilMs[baseUrl] ?: 0L
            if (now < cooldownUntil) continue
            val connection = (URL("$baseUrl?data=$encoded").openConnection() as HttpURLConnection)
                .apply {
                    requestMethod = "GET"
                    connectTimeout = 4_000
                    readTimeout = 6_000
                    setRequestProperty("User-Agent", "RazorNavAndroid/1.0")
                }
            try {
                val code = connection.responseCode
                if (code in 200..299) {
                    return connection.inputStream.bufferedReader().use { it.readText() }
                }
                if (code == 429 || code in 500..599) {
                    endpointCooldownUntilMs[baseUrl] = now + 25_000L
                }
            } catch (_: Exception) {
                endpointCooldownUntilMs[baseUrl] = now + 10_000L
            } finally {
                connection.disconnect()
            }
        }
        return null
    }

    private fun parseOverpassResponse(jsonText: String): List<RoadFeature>? {
        val trimmed = jsonText.trimStart()
        if (!trimmed.startsWith("{")) return null
        return runCatching { parseOverpassJson(jsonText) }.getOrNull()
    }

    private fun parseOverpassJson(jsonText: String): List<RoadFeature> {
        val root = JSONObject(jsonText)
        val elements = root.optJSONArray("elements") ?: return emptyList()
        val elementsList = mutableListOf<JSONObject>()
        val nodePoints = mutableMapOf<Long, GeoPoint>()
        for (i in 0 until elements.length()) {
            val element = elements.optJSONObject(i) ?: continue
            elementsList.add(element)
            if (element.optString("type") == "node") {
                val point = extractPoint(element)
                if (point != null) nodePoints[element.optLong("id", Long.MIN_VALUE)] = point
            }
        }

        val features = mutableListOf<RoadFeature>()
        for ((index, element) in elementsList.withIndex()) {
            val type = element.optString("type", "node").ifBlank { "node" }
            val tags = element.optJSONObject("tags") ?: continue
            val osmId = element.optLong("id", index.toLong())
            val name = tags.optString("name").trim().takeIf { it.isNotBlank() }
            val maxSpeedMph = SpeedCamera.parseMaxSpeedMph(
                tags.optString("maxspeed").takeIf { it.isNotBlank() }
            )
            val directionRaw = tags.optString("direction").trim().takeIf { it.isNotBlank() }
            val directionDegrees = SpeedCamera.parseDirectionDegrees(directionRaw)

            val highway = tags.optString("highway")
            val enforcement = tags.optString("enforcement")
            val amenity = tags.optString("amenity")
            val hazard = tags.optString("hazard")
            val railway = tags.optString("railway")

            val point = extractPoint(element)
            if (type == "node" && point != null) {
                if (highway == "speed_camera") {
                    features.add(
                        RoadFeature(
                            id = "osm_node_$osmId",
                            kind = RoadFeatureKind.SPEED_CAMERA,
                            location = point,
                            maxSpeedMph = maxSpeedMph,
                            directionDegrees = directionDegrees,
                            directionTag = directionRaw
                        )
                    )
                }
                if (highway == "traffic_signals" && enforcement == "traffic_signals") {
                    features.add(
                        RoadFeature(
                            id = "osm_red_node_$osmId",
                            kind = RoadFeatureKind.RED_LIGHT_CAMERA,
                            location = point,
                            maxSpeedMph = maxSpeedMph,
                            directionDegrees = directionDegrees,
                            directionTag = directionRaw
                        )
                    )
                }
                if (highway == "traffic_signals") {
                    features.add(
                        RoadFeature(
                            id = "osm_signal_$osmId",
                            kind = RoadFeatureKind.TRAFFIC_SIGNAL,
                            location = point,
                            name = name,
                            directionDegrees = directionDegrees,
                            directionTag = directionRaw
                        )
                    )
                }
                if (highway == "stop") {
                    features.add(
                        RoadFeature(
                            id = "osm_stop_$osmId",
                            kind = RoadFeatureKind.STOP_SIGN,
                            location = point,
                            name = name,
                            directionDegrees = directionDegrees,
                            directionTag = directionRaw
                        )
                    )
                }
                if (railway == "level_crossing") {
                    features.add(
                        RoadFeature(
                            id = "osm_rail_$osmId",
                            kind = RoadFeatureKind.RAILROAD_CROSSING,
                            location = point,
                            name = name
                        )
                    )
                }
                if (amenity == "school" || hazard == "school_zone") {
                    features.add(
                        RoadFeature(
                            id = "osm_school_$osmId",
                            kind = RoadFeatureKind.SCHOOL,
                            location = point,
                            name = name
                        )
                    )
                }
                continue
            }

            if (type == "relation" && enforcement == "traffic_signals") {
                val resolvedNodes = resolveRedLightRelationNodes(element, nodePoints)
                for ((nodeId, pointForCamera) in resolvedNodes) {
                    val cameraId = if (resolvedNodes.size == 1) {
                        "osm_relation_$osmId"
                    } else {
                        "osm_relation_${osmId}_$nodeId"
                    }
                    features.add(
                        RoadFeature(
                            id = cameraId,
                            kind = RoadFeatureKind.RED_LIGHT_CAMERA,
                            location = pointForCamera,
                            maxSpeedMph = maxSpeedMph,
                            directionDegrees = directionDegrees,
                            directionTag = directionRaw
                        )
                    )
                }
                continue
            }

            val centerPoint = extractPoint(element) ?: continue
            if (amenity == "school" || hazard == "school_zone") {
                features.add(
                    RoadFeature(
                        id = "osm_school_${type}_$osmId",
                        kind = RoadFeatureKind.SCHOOL,
                        location = centerPoint,
                        name = name
                    )
                )
            }
            if (railway == "level_crossing") {
                features.add(
                    RoadFeature(
                        id = "osm_rail_${type}_$osmId",
                        kind = RoadFeatureKind.RAILROAD_CROSSING,
                        location = centerPoint,
                        name = name
                    )
                )
            }
        }
        return dedupeCamerasInFeatures(features)
    }

    private fun resolveRedLightRelationNodes(
        relation: JSONObject,
        nodePoints: Map<Long, GeoPoint>
    ): List<Pair<Long, GeoPoint>> {
        val members = relation.optJSONArray("members") ?: return emptyList()
        val nodeMembers = mutableListOf<JSONObject>()
        for (i in 0 until members.length()) {
            val member = members.optJSONObject(i) ?: continue
            if (member.optString("type") == "node") nodeMembers.add(member)
        }

        fun memberPoint(member: JSONObject): Pair<Long, GeoPoint>? {
            val ref = member.optLong("ref", Long.MIN_VALUE)
            val point = nodePoints[ref] ?: return null
            return ref to point
        }

        val deviceNodes = nodeMembers
            .filter { it.optString("role") == "device" }
            .mapNotNull(::memberPoint)
            .distinctBy { it.first }
        if (deviceNodes.isNotEmpty()) return deviceNodes

        val fromNode = nodeMembers
            .firstOrNull { it.optString("role") == "from" }
            ?.let(::memberPoint)
        if (fromNode != null) return listOf(fromNode)

        val viaNode = nodeMembers
            .firstOrNull { it.optString("role") == "via" }
            ?.let(::memberPoint)
        return if (viaNode != null) listOf(viaNode) else emptyList()
    }

    private fun extractPoint(element: JSONObject): GeoPoint? {
        if (element.has("lat") && element.has("lon")) {
            val lat = element.optDouble("lat", Double.NaN)
            val lon = element.optDouble("lon", Double.NaN)
            if (!lat.isNaN() && !lon.isNaN() && lat in -90.0..90.0 && lon in -180.0..180.0) {
                return GeoPoint(lat, lon)
            }
        }
        val center = element.optJSONObject("center") ?: return null
        val lat = center.optDouble("lat", Double.NaN)
        val lon = center.optDouble("lon", Double.NaN)
        if (lat.isNaN() || lon.isNaN() || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
            return null
        }
        return GeoPoint(lat, lon)
    }

    private fun routeKey(waypoints: List<GeoPoint>): String {
        val builder = StringBuilder()
        for (point in waypoints) {
            builder.append(
                String.format(
                    Locale.US,
                    "%.5f,%.5f;",
                    point.latitude,
                    point.longitude
                )
            )
        }
        return "${waypoints.size}:${builder.toString().hashCode().toUInt().toString(16)}"
    }

    private fun loadCachedFeatures(): MutableMap<String, RoadFeature> =
        decodeFeatureArray(prefs.getString(KEY_CACHED_FEATURES, null))
            .associateBy { it.id }
            .toMutableMap()

    private fun encodeFeatureList(features: List<RoadFeature>): String {
        val array = JSONArray()
        for (feature in features) {
            array.put(
                JSONObject().apply {
                    put("id", feature.id)
                    put("kind", feature.kind.name)
                    put("lat", feature.location.latitude)
                    put("lon", feature.location.longitude)
                    feature.name?.let { put("name", it) }
                    feature.maxSpeedMph?.let { put("maxspeed_mph", it) }
                    feature.directionDegrees?.let { put("direction_deg", it) }
                    feature.directionTag?.let { put("direction_tag", it) }
                    feature.wayDirectionDegrees?.let { put("way_direction_deg", it) }
                    feature.operatorName?.let { put("operator", it) }
                }
            )
        }
        return array.toString()
    }

    private fun decodeFeatureArray(raw: String?): List<RoadFeature> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val lat = obj.optDouble("lat", Double.NaN)
                    val lon = obj.optDouble("lon", Double.NaN)
                    if (lat.isNaN() || lon.isNaN()) continue
                    val kind = runCatching {
                        RoadFeatureKind.valueOf(
                            obj.optString("kind", RoadFeatureKind.SPEED_CAMERA.name)
                        )
                    }.getOrDefault(RoadFeatureKind.SPEED_CAMERA)
                    add(
                        RoadFeature(
                            id = id,
                            kind = kind,
                            location = GeoPoint(lat, lon),
                            name = obj.optString("name").takeIf { it.isNotBlank() },
                            maxSpeedMph = if (obj.has("maxspeed_mph")) {
                                obj.optInt("maxspeed_mph")
                            } else {
                                null
                            },
                            directionDegrees = if (obj.has("direction_deg")) {
                                obj.optDouble("direction_deg")
                            } else {
                                null
                            },
                            directionTag = obj.optString("direction_tag").takeIf { it.isNotBlank() },
                            wayDirectionDegrees = if (obj.has("way_direction_deg")) {
                                obj.optDouble("way_direction_deg")
                            } else {
                                null
                            },
                            operatorName = obj.optString("operator").takeIf { it.isNotBlank() }
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun encodePoint(point: GeoPoint): String = JSONObject().apply {
        put("lat", point.latitude)
        put("lon", point.longitude)
    }.toString()

    private fun decodePoint(raw: String?): GeoPoint? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val obj = JSONObject(raw)
            GeoPoint(obj.getDouble("lat"), obj.getDouble("lon"))
        }.getOrNull()
    }

    companion object {
        private const val PREFS_NAME = "razornav_speed_camera_cache"
        private const val KEY_CACHED_FEATURES = "cached_road_features"
        private const val KEY_ROUTE_KEY = "cached_route_key"
        private const val KEY_ROUTE_FEATURES = "cached_route_features"
        private const val KEY_FREE_ANCHOR = "free_drive_anchor"
        private const val KEY_FREE_FETCHED_AT_MS = "free_drive_fetched_at_ms"
        private const val KEY_CACHE_SCHEMA_VERSION = "cache_schema_version"
        private const val CACHE_SCHEMA_VERSION = 3

        const val FREE_DRIVE_RADIUS_METERS = 5_000
        const val FREE_DRIVE_MOVE_THRESHOLD_METERS = 2_000.0
        const val FREE_DRIVE_CACHE_TTL_MS = 24 * 60 * 60 * 1000L
        private const val ROUTE_BBOX_PAD_DEGREES = 0.0065
        private const val ROUTE_CACHE_CORRIDOR_METERS = 250.0
        private const val MAX_CACHED_FEATURES = 6_000
    }
}
