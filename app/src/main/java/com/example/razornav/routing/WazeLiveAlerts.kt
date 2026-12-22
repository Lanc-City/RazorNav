package com.example.razornav.routing

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.razornav.data.SettingsManager
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

private const val WAZE_LOG_TAG = "WazeLiveAlerts"

/** A latitude/longitude box used for anonymous Waze bounding-box requests. */
data class WazeBounds(
    val top: Double,
    val bottom: Double,
    val left: Double,
    val right: Double
) {
    val isValid: Boolean
        get() = top > bottom && right > left &&
            top in -90.0..90.0 && bottom in -90.0..90.0 &&
            left in -180.0..180.0 && right in -180.0..180.0

    val center: GeoPoint
        get() = GeoPoint((top + bottom) / 2.0, (left + right) / 2.0)

    companion object {
        fun around(point: GeoPoint, radiusMeters: Double): WazeBounds {
            val latDelta = radiusMeters / 111_320.0
            val cosLat = cos(Math.toRadians(point.latitude)).coerceAtLeast(0.1)
            val lonDelta = radiusMeters / (111_320.0 * cosLat)
            return WazeBounds(
                top = (point.latitude + latDelta).coerceAtMost(90.0),
                bottom = (point.latitude - latDelta).coerceAtLeast(-90.0),
                left = (point.longitude - lonDelta).coerceAtLeast(-180.0),
                right = (point.longitude + lonDelta).coerceAtMost(180.0)
            )
        }

        fun fromPoints(points: List<GeoPoint>, padDegrees: Double): WazeBounds? {
            if (points.isEmpty()) return null
            var minLat = Double.MAX_VALUE
            var maxLat = Double.MIN_VALUE
            var minLon = Double.MAX_VALUE
            var maxLon = Double.MIN_VALUE
            for (point in points) {
                if (point.latitude < minLat) minLat = point.latitude
                if (point.latitude > maxLat) maxLat = point.latitude
                if (point.longitude < minLon) minLon = point.longitude
                if (point.longitude > maxLon) maxLon = point.longitude
            }
            val bounds = WazeBounds(
                top = (maxLat + padDegrees).coerceAtMost(90.0),
                bottom = (minLat - padDegrees).coerceAtLeast(-90.0),
                left = (minLon - padDegrees).coerceAtLeast(-180.0),
                right = (maxLon + padDegrees).coerceAtMost(180.0)
            )
            return bounds.takeIf { it.isValid }
        }
    }
}

/** Picks the Waze live-map regional shard from a point or map center. */
object WazeShardRouter {
    const val NORTH_AMERICA = "na"
    const val ISRAEL = "il"
    const val REST_OF_WORLD = "row"

    fun forPoint(point: GeoPoint): String {
        if (point.latitude in 29.0..34.0 && point.longitude in 34.0..36.5) {
            return ISRAEL
        }
        if (point.latitude in 7.0..83.5 && point.longitude in -170.0..-50.0) {
            return NORTH_AMERICA
        }
        return REST_OF_WORLD
    }

    fun forBounds(bounds: WazeBounds): String = forPoint(bounds.center)
}

enum class WazeAlertCategory {
    POLICE,
    CRASH,
    HAZARD,
    WEATHER,
    ROADWORKS,
    CLOSURE,
    SPEED_CAMERA,
    RED_LIGHT_CAMERA
}

/** One parsed Waze live road report. */
data class WazeLiveAlert(
    val id: String,
    val category: WazeAlertCategory,
    val type: String,
    val subtype: String? = null,
    val location: GeoPoint,
    val reliability: Int? = null,
    val confidence: Int? = null,
    val title: String? = null,
    val bearingDegrees: Double? = null
)

/** One parsed Waze traffic jam line, with level clamped to 0..5. */
data class WazeTrafficJam(
    val id: String,
    val level: Int,
    val points: List<GeoPoint>,
    val street: String? = null
)

/** One Waze feed response with alerts and traffic jams. */
data class WazeFeedResult(
    val alerts: List<WazeLiveAlert>,
    val jams: List<WazeTrafficJam>
)

/** Builds the georss types parameter from the active feature toggles. */
object WazeRequestTypes {
    fun build(alertsEnabled: Boolean, trafficEnabled: Boolean): String? {
        val parts = mutableListOf<String>()
        if (alertsEnabled) parts.add("alerts")
        if (trafficEnabled) parts.add("traffic")
        return parts.takeIf { it.isNotEmpty() }?.joinToString(",")
    }
}

/** Tolerant parser for the Waze live-map georss JSON payload. */
object WazeAlertParser {
    fun parse(jsonText: String): List<WazeLiveAlert> {
        if (jsonText.isBlank()) return emptyList()
        return runCatching { parseInternal(jsonText) }.getOrDefault(emptyList())
    }

    private fun parseInternal(jsonText: String): List<WazeLiveAlert> {
        val trimmed = jsonText.trimStart()
        if (!trimmed.startsWith("{")) return emptyList()
        val root = JSONObject(jsonText)
        val alerts = root.optJSONArray("alerts") ?: return emptyList()
        val parsed = ArrayList<WazeLiveAlert>(alerts.length())
        for (i in 0 until alerts.length()) {
            val obj = alerts.optJSONObject(i) ?: continue
            val location = parseLocation(obj) ?: continue
            val type = obj.optString("type").trim()
            val subtype = obj.optString("subtype").trim().takeIf { it.isNotEmpty() }
            val category = categoryFor(type, subtype) ?: continue
            val explicitId = obj.optString("uuid").trim().ifEmpty { obj.optString("id").trim() }
            val id = explicitId.ifEmpty {
                "waze_${type.lowercase(Locale.US)}_${location.latitude}_${location.longitude}"
            }
            val title = obj.optString("street").trim().takeIf { it.isNotEmpty() }
                ?: obj.optString("city").trim().takeIf { it.isNotEmpty() }
            val bearing = optDoubleOrNull(obj, "bearing")
                ?: optDoubleOrNull(obj, "direction")
                ?: optDoubleOrNull(obj, "magvar")
                ?: obj.optJSONObject("location")?.let {
                    optDoubleOrNull(it, "bearing") ?: optDoubleOrNull(it, "magvar")
                }
            parsed.add(
                WazeLiveAlert(
                    id = id,
                    category = category,
                    type = type,
                    subtype = subtype,
                    location = location,
                    reliability = optIntOrNull(obj, "reliability"),
                    confidence = optIntOrNull(obj, "confidence"),
                    title = title,
                    bearingDegrees = bearing
                )
            )
        }
        return parsed.distinctBy { it.id }
    }

    fun parseJams(jsonText: String): List<WazeTrafficJam> {
        if (jsonText.isBlank()) return emptyList()
        return runCatching { parseJamsInternal(jsonText) }.getOrDefault(emptyList())
    }

    private fun parseJamsInternal(jsonText: String): List<WazeTrafficJam> {
        val root = JSONObject(jsonText)
        val jams = root.optJSONArray("jams") ?: return emptyList()
        val parsed = ArrayList<WazeTrafficJam>(jams.length())
        for (i in 0 until jams.length()) {
            val obj = jams.optJSONObject(i) ?: continue
            val line = obj.optJSONArray("line") ?: continue
            val points = ArrayList<GeoPoint>(line.length())
            for (j in 0 until line.length()) {
                val point = line.optJSONObject(j) ?: continue
                val x = optDoubleOrNull(point, "x")
                val y = optDoubleOrNull(point, "y")
                if (x != null && y != null) {
                    validGeoPoint(lat = y, lon = x)?.let { points.add(it) }
                }
            }
            if (points.size < 2) continue
            val level = (optDoubleOrNull(obj, "level")?.toInt() ?: 0).coerceIn(0, 5)
            val explicitId = obj.optString("uuid").trim().ifEmpty { obj.optString("id").trim() }
            val first = points.first()
            val id = explicitId.ifEmpty {
                "waze_jam_${i}_${first.latitude}_${first.longitude}"
            }
            val street = obj.optString("street").trim().takeIf { it.isNotEmpty() }
            parsed.add(
                WazeTrafficJam(
                    id = id,
                    level = level,
                    points = points,
                    street = street
                )
            )
        }
        return parsed.distinctBy { it.id }
    }

    fun categoryFor(type: String?, subtype: String?): WazeAlertCategory? {
        val t = type.orEmpty().trim().uppercase(Locale.US)
        val s = subtype.orEmpty().trim().uppercase(Locale.US)
        val joined = "$t $s"
        return when {
            joined.contains("REDLIGHT") || joined.contains("RED_LIGHT") -> WazeAlertCategory.RED_LIGHT_CAMERA
            joined.contains("SPEEDCAMERA") || joined.contains("SPEED_CAMERA") -> WazeAlertCategory.SPEED_CAMERA
            t.contains("POLICE") -> WazeAlertCategory.POLICE
            t.contains("ACCIDENT") || t.contains("CRASH") -> WazeAlertCategory.CRASH
            t.contains("CONSTRUCTION") || t.contains("ROADWORK") -> WazeAlertCategory.ROADWORKS
            t.contains("ROAD_CLOSED") || t.contains("CLOSURE") -> WazeAlertCategory.CLOSURE
            t.contains("WEATHER") || s.contains("WEATHER") -> WazeAlertCategory.WEATHER
            t.contains("HAZARD") || s.contains("HAZARD") -> WazeAlertCategory.HAZARD
            else -> null
        }
    }

    fun toSpeedCamera(alert: WazeLiveAlert): SpeedCamera? {
        val kind = when (alert.category) {
            WazeAlertCategory.SPEED_CAMERA -> CameraKind.SPEED
            WazeAlertCategory.RED_LIGHT_CAMERA -> CameraKind.RED_LIGHT
            else -> return null
        }
        val cameraId = if (alert.id.startsWith("waze_")) alert.id else "waze_${alert.id}"
        return SpeedCamera(
            id = cameraId,
            location = alert.location,
            directionDegrees = alert.bearingDegrees,
            kind = kind
        )
    }

    private fun parseLocation(obj: JSONObject): GeoPoint? {
        obj.optJSONObject("location")?.let { loc ->
            val x = optDoubleOrNull(loc, "x")
            val y = optDoubleOrNull(loc, "y")
            if (x != null && y != null) return validGeoPoint(y, x)
            val lat = optDoubleOrNull(loc, "lat") ?: optDoubleOrNull(loc, "latitude")
            val lon = optDoubleOrNull(loc, "lon")
                ?: optDoubleOrNull(loc, "lng")
                ?: optDoubleOrNull(loc, "longitude")
            if (lat != null && lon != null) return validGeoPoint(lat, lon)
        }
        val lat = optDoubleOrNull(obj, "lat")
            ?: optDoubleOrNull(obj, "latitude")
            ?: optDoubleOrNull(obj, "y")
        val lon = optDoubleOrNull(obj, "lon")
            ?: optDoubleOrNull(obj, "lng")
            ?: optDoubleOrNull(obj, "longitude")
            ?: optDoubleOrNull(obj, "x")
        if (lat != null && lon != null) return validGeoPoint(lat, lon)
        return null
    }

    private fun validGeoPoint(lat: Double, lon: Double): GeoPoint? =
        if (lat in -90.0..90.0 && lon in -180.0..180.0) GeoPoint(lat, lon) else null

    private fun optDoubleOrNull(obj: JSONObject, key: String): Double? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val value = obj.optDouble(key, Double.NaN)
        return value.takeIf { it.isFinite() }
    }

    private fun optIntOrNull(obj: JSONObject, key: String): Int? =
        optDoubleOrNull(obj, key)?.toInt()
}

/**
 * Filters Waze alerts by category, distance, travel bearing and route or
 * forward corridor. Cross-street and opposite-direction reports are skipped.
 */
object WazeAlertFilter {
    const val ROUTE_CORRIDOR_METERS = 45.0
    const val MAX_ROUTE_ALERT_DISTANCE_METERS = 1_200.0
    const val MAX_FREE_DRIVE_DISTANCE_METERS = 700.0
    const val MAX_BEARING_ANGLE_DEGREES = 40.0
    const val ROUTE_MAX_BEARING_ANGLE_DEGREES = 55.0
    const val MAX_ALERT_DIRECTION_DIFFERENCE_DEGREES = 90.0
    const val FREE_CORRIDOR_MIN_HALF_WIDTH_METERS = 35.0
    const val FREE_CORRIDOR_WIDTH_RATIO = 0.30
    const val WARNING_COOLDOWN_MS = 90_000L

    fun byCategories(
        alerts: List<WazeLiveAlert>,
        enabledCategories: Set<WazeAlertCategory>
    ): List<WazeLiveAlert> {
        if (enabledCategories.isEmpty()) return emptyList()
        return alerts.filter { it.category in enabledCategories }
    }

    fun drivingWarnings(
        alerts: List<WazeLiveAlert>,
        vehicleLocation: GeoPoint,
        travelHeadingDeg: Double?,
        routeWaypoints: List<GeoPoint> = emptyList(),
        isNavigating: Boolean = false,
        enabledCategories: Set<WazeAlertCategory> = WazeAlertCategory.entries.toSet()
    ): List<WazeLiveAlert> {
        if (enabledCategories.isEmpty() || alerts.isEmpty()) return emptyList()
        val heading = travelHeadingDeg?.let { normalizeDegrees(it) }
        val usingRoute = isNavigating && routeWaypoints.size >= 2
        if (heading == null && !usingRoute) return emptyList()

        return alerts
            .asSequence()
            .filter { it.category in enabledCategories }
            .filter { alert ->
                val distance = SpeedCameraGeo.distanceMeters(vehicleLocation, alert.location)
                val maxDistance = if (usingRoute) {
                    MAX_ROUTE_ALERT_DISTANCE_METERS
                } else {
                    MAX_FREE_DRIVE_DISTANCE_METERS
                }
                if (distance > maxDistance || distance <= 0.0) return@filter false

                val alertBearing = alert.bearingDegrees
                if (heading != null && alertBearing != null &&
                    SpeedCameraGeo.angularDifferenceDegrees(
                        normalizeDegrees(alertBearing),
                        heading
                    ) > MAX_ALERT_DIRECTION_DIFFERENCE_DEGREES
                ) return@filter false

                if (usingRoute) {
                    if (SpeedCameraGeo.distanceToPolylineMeters(
                            alert.location,
                            routeWaypoints
                        ) > ROUTE_CORRIDOR_METERS
                    ) return@filter false
                    if (heading != null) {
                        val bearingToAlert =
                            SpeedCameraGeo.bearingDegrees(vehicleLocation, alert.location)
                        if (SpeedCameraGeo.angularDifferenceDegrees(bearingToAlert, heading) >
                            ROUTE_MAX_BEARING_ANGLE_DEGREES
                        ) return@filter false
                    }
                    true
                } else {
                    if (heading == null) return@filter false
                    val bearingToAlert =
                        SpeedCameraGeo.bearingDegrees(vehicleLocation, alert.location)
                    if (SpeedCameraGeo.angularDifferenceDegrees(bearingToAlert, heading) >
                        MAX_BEARING_ANGLE_DEGREES
                    ) return@filter false
                    val lateral = lateralOffsetMeters(vehicleLocation, heading, alert.location)
                    lateral <= max(
                        FREE_CORRIDOR_MIN_HALF_WIDTH_METERS,
                        distance * FREE_CORRIDOR_WIDTH_RATIO
                    )
                }
            }
            .sortedBy { SpeedCameraGeo.distanceMeters(vehicleLocation, it.location) }
            .toList()
    }

    fun warningMessage(alert: WazeLiveAlert): String = when (alert.category) {
        WazeAlertCategory.POLICE -> "Police reported ahead"
        WazeAlertCategory.CRASH -> "Crash reported ahead"
        WazeAlertCategory.HAZARD -> "Hazard reported ahead"
        WazeAlertCategory.WEATHER -> "Weather hazard ahead"
        WazeAlertCategory.ROADWORKS -> "Roadwork ahead"
        WazeAlertCategory.CLOSURE -> "Road closure ahead"
        WazeAlertCategory.SPEED_CAMERA -> "Speed camera reported ahead"
        WazeAlertCategory.RED_LIGHT_CAMERA -> "Red-light camera reported ahead"
    }

    private fun lateralOffsetMeters(
        vehicle: GeoPoint,
        headingDeg: Double,
        target: GeoPoint
    ): Double {
        val distance = SpeedCameraGeo.distanceMeters(vehicle, target)
        val bearing = SpeedCameraGeo.bearingDegrees(vehicle, target)
        val deltaRad = Math.toRadians(
            SpeedCameraGeo.angularDifferenceDegrees(bearing, headingDeg)
        )
        return abs(kotlin.math.sin(deltaRad) * distance)
    }

    private fun normalizeDegrees(value: Double): Double = ((value % 360.0) + 360.0) % 360.0
}

/**
 * Removes Waze camera reports that already match an OSM or DeFlock camera.
 * Tolerances match kite-maps: a speed camera (or a red-light camera beside a
 * speed camera) is a duplicate within 60 m, red-light with red-light within
 * 12 m, a latitude check of 0.001 degrees, and a bearing/magvar tolerance of
 * 100 degrees when both sides carry a direction.
 */
object WazeCameraDeduplicator {
    const val DEDUP_RADIUS_METERS = 60.0
    const val RED_LIGHT_DEDUP_RADIUS_METERS = 12.0
    const val LATITUDE_TOLERANCE_DEGREES = 0.001
    const val BEARING_TOLERANCE_DEGREES = 100.0

    fun isDuplicate(candidate: SpeedCamera, existing: SpeedCamera): Boolean {
        if (abs(candidate.location.latitude - existing.location.latitude) >=
            LATITUDE_TOLERANCE_DEGREES
        ) return false
        val distance = SpeedCameraGeo.distanceMeters(candidate.location, existing.location)
        if (candidate.kind != existing.kind) {
            // Kite: a red-light camera standing by a speed camera is its double;
            // ALPR (DeFlock) stays a separate kind and never drops a Waze camera.
            val speedAndRedLight =
                (candidate.kind == CameraKind.SPEED && existing.kind == CameraKind.RED_LIGHT) ||
                    (candidate.kind == CameraKind.RED_LIGHT && existing.kind == CameraKind.SPEED)
            return speedAndRedLight && distance < DEDUP_RADIUS_METERS
        }
        val radius = if (candidate.kind == CameraKind.RED_LIGHT) {
            RED_LIGHT_DEDUP_RADIUS_METERS
        } else {
            DEDUP_RADIUS_METERS
        }
        if (distance > radius) return false
        val candidateDirection = candidate.directionDegrees
        val existingDirection = existing.directionDegrees
        if (candidateDirection != null && existingDirection != null) {
            return SpeedCameraGeo.angularDifferenceDegrees(
                normalizeDegrees(candidateDirection),
                normalizeDegrees(existingDirection)
            ) <= BEARING_TOLERANCE_DEGREES
        }
        return true
    }

    fun dedupeAgainstExisting(
        wazeCameras: List<SpeedCamera>,
        existingCameras: List<SpeedCamera>
    ): List<SpeedCamera> {
        val accepted = mutableListOf<SpeedCamera>()
        val seenIds = mutableSetOf<String>()
        for (camera in wazeCameras) {
            if (!seenIds.add(camera.id)) continue
            if (existingCameras.any { isDuplicate(camera, it) }) continue
            if (accepted.any { isDuplicate(camera, it) }) continue
            accepted.add(camera)
        }
        return accepted
    }

    private fun normalizeDegrees(value: Double): Double = ((value % 360.0) + 360.0) % 360.0
}

/** Builds free-drive boxes and chunked route tiles for Waze polling. */
object WazeQueryPlanner {
    const val FREE_DRIVE_RADIUS_METERS = 4_000.0
    const val DEFAULT_ROUTE_TILE_METERS = 12_000.0
    const val DEFAULT_TILE_PAD_DEGREES = 0.015
    const val MAX_ROUTE_TILES = 6

    fun freeDriveBounds(center: GeoPoint): WazeBounds =
        WazeBounds.around(center, FREE_DRIVE_RADIUS_METERS)

    /** Expands a small viewport box to at least the free-drive radius around its center. */
    fun expandFreeDriveBounds(bounds: WazeBounds): WazeBounds {
        val minimum = freeDriveBounds(bounds.center)
        return WazeBounds(
            top = maxOf(bounds.top, minimum.top),
            bottom = minOf(bounds.bottom, minimum.bottom),
            left = minOf(bounds.left, minimum.left),
            right = maxOf(bounds.right, minimum.right)
        )
    }

    fun routeTiles(
        waypoints: List<GeoPoint>,
        chunkMeters: Double = DEFAULT_ROUTE_TILE_METERS,
        padDegrees: Double = DEFAULT_TILE_PAD_DEGREES,
        maxTiles: Int = MAX_ROUTE_TILES
    ): List<WazeBounds> {
        if (waypoints.size < 2 || maxTiles <= 0) return emptyList()
        val tiles = mutableListOf<WazeBounds>()
        var currentPoints = mutableListOf(waypoints.first())
        var accumulatedMeters = 0.0
        for (i in 0 until waypoints.lastIndex) {
            val a = waypoints[i]
            val b = waypoints[i + 1]
            accumulatedMeters += SpeedCameraGeo.distanceMeters(a, b)
            currentPoints.add(b)
            if (accumulatedMeters >= chunkMeters) {
                WazeBounds.fromPoints(currentPoints, padDegrees)?.let { tiles.add(it) }
                currentPoints = mutableListOf(b)
                accumulatedMeters = 0.0
                if (tiles.size >= maxTiles) return tiles
            }
        }
        if (currentPoints.size >= 2) {
            WazeBounds.fromPoints(currentPoints, padDegrees)?.let { tiles.add(it) }
        }
        return tiles.take(maxTiles)
    }
}

/**
 * Keyless Waze live feed client matching kite-maps's account-free georss setup.
 * It sends the live-map page's browser headers and keeps only short-lived
 * in-memory cookies. On HTTP 401/403 it opens https://www.waze.com/live-map/,
 * then retries; if Waze still refuses, an off-screen WebView runs the page's
 * same-origin fetch with its reCAPTCHA token. No user account is created and
 * cookies, WebView storage and cache are cleared after every request and when
 * the master switch turns off.
 */
class WazeLiveAlertRepository(
    private val appContext: Context? = null,
    private val endpoint: String = DEFAULT_ENDPOINT
) {
    private data class TransportResponse(
        val status: Int,
        val body: String,
        val byteCount: Int
    )

    private val cookieLock = Any()
    private val memoryCookies = LinkedHashMap<String, String>()
    private var openedPage = false

    suspend fun fetchFeed(
        bounds: WazeBounds,
        shard: String,
        types: String
    ): WazeFeedResult? {
        if (!bounds.isValid || types.isBlank()) return null
        val url = buildUrl(bounds, shard, types)
        var response = withContext(Dispatchers.IO) { fetchViaHttp(url) } ?: return null
        if ((response.status == 401 || response.status == 403) && !openedPage) {
            logTransport("http", response, WazeFeedResult(emptyList(), emptyList()), url)
            openedPage = true
            withContext(Dispatchers.IO) { fetchViaHttp(PAGE_URL) }
            response = withContext(Dispatchers.IO) { fetchViaHttp(url) } ?: return null
        }
        if (response.status == 401 || response.status == 403) {
            logTransport("http", response, WazeFeedResult(emptyList(), emptyList()), url)
            return fetchViaWebViewAndLog(url)
        }
        if (response.status !in 200..299) {
            logTransport("http", response, WazeFeedResult(emptyList(), emptyList()), url)
            return null
        }
        val result = parseResponse(response.body)
        logTransport("http", response, result, url)
        return result
    }

    private fun parseResponse(body: String): WazeFeedResult =
        WazeFeedResult(
            alerts = WazeAlertParser.parse(body),
            jams = WazeAlertParser.parseJams(body)
        )

    private fun fetchViaHttp(url: String): TransportResponse? {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(url).openConnection() as HttpURLConnection)
                .apply {
                    requestMethod = "GET"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    useCaches = false
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Accept", ACCEPT)
                    setRequestProperty("Referer", REFERER)
                    val cookieHeader = synchronized(cookieLock) {
                        memoryCookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
                    }
                    if (cookieHeader.isNotEmpty()) setRequestProperty("Cookie", cookieHeader)
                }
            val code = connection.responseCode
            storeResponseCookies(connection)
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            val body = if (code in 200..299) bytes.toString(Charsets.UTF_8) else ""
            return TransportResponse(code, body, bytes.size)
        } catch (error: Exception) {
            Log.w(
                WAZE_LOG_TAG,
                "transport=http status=0 bytes=0 alerts=0 cameras=0 jams=0 url=$url " +
                    "error=${error.javaClass.simpleName}: ${error.message}"
            )
            return null
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private fun storeResponseCookies(connection: HttpURLConnection) {
        val headers = connection.headerFields
        for ((name, values) in headers) {
            if (name == null || !name.equals("Set-Cookie", ignoreCase = true)) continue
            for (raw in values) {
                val pair = raw.substringBefore(';').trim()
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val key = pair.substring(0, eq).trim()
                val value = pair.substring(eq + 1).trim()
                synchronized(cookieLock) {
                    if (value.isEmpty()) memoryCookies.remove(key) else memoryCookies[key] = value
                }
            }
        }
    }

    private suspend fun fetchViaWebViewAndLog(url: String): WazeFeedResult? {
        val fallback = withTimeoutOrNull(WEBVIEW_TIMEOUT_MS) { fetchViaWebView(url) }
        if (fallback == null) {
            Log.d(
                WAZE_LOG_TAG,
                "transport=webview-fallback status=0 bytes=0 alerts=0 cameras=0 jams=0 url=$url"
            )
            return null
        }
        if (fallback.status !in 200..299) {
            logTransport("webview-fallback", fallback, WazeFeedResult(emptyList(), emptyList()), url)
            return null
        }
        val result = parseResponse(fallback.body)
        logTransport("webview-fallback", fallback, result, url)
        return result
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun fetchViaWebView(url: String): TransportResponse? =
        withContext(Dispatchers.Main.immediate) {
            val context = appContext?.applicationContext ?: return@withContext null
            val deferred = CompletableDeferred<TransportResponse>()
            var webView: WebView? = null
            var fetchStarted = false
            val cookieManager = CookieManager.getInstance()
            try {
                cookieManager.setAcceptCookie(true)
                cookieManager.removeAllCookies(null)
                val view = WebView(context)
                webView = view
                view.visibility = View.GONE
                view.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    databaseEnabled = false
                    javaScriptCanOpenWindowsAutomatically = false
                    setGeolocationEnabled(false)
                    allowFileAccess = false
                    allowContentAccess = false
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    userAgentString = USER_AGENT
                }
                cookieManager.setAcceptThirdPartyCookies(view, true)
                view.addJavascriptInterface(object {
                    @JavascriptInterface
                    fun onResult(payload: String) {
                        if (!deferred.isCompleted) {
                            deferred.complete(parseWebViewResult(payload))
                        }
                    }
                }, BRIDGE_NAME)
                view.webViewClient = object : WebViewClient() {
                    override fun onPageStarted(v: WebView?, loadedUrl: String?, favicon: android.graphics.Bitmap?) {
                        val host = runCatching { Uri.parse(loadedUrl).host }
                            .getOrNull().orEmpty()
                        if (host.endsWith("waze.com")) {
                            v?.evaluateJavascript(buildPageWatcherScript(), null)
                        }
                    }

                    override fun onPageFinished(v: WebView?, loadedUrl: String?) {
                        if (fetchStarted || deferred.isCompleted) return
                        val host = runCatching { Uri.parse(loadedUrl).host }
                            .getOrNull().orEmpty()
                        if (host != "www.waze.com" && !host.endsWith(".waze.com")) return
                        fetchStarted = true
                        v?.evaluateJavascript(buildPageWatcherScript(), null)
                        v?.evaluateJavascript(buildFetchScript(url), null)
                    }

                    override fun onReceivedError(
                        v: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?
                    ) {
                        if (request?.isForMainFrame == true && !deferred.isCompleted) {
                            deferred.complete(TransportResponse(0, "", 0))
                        }
                    }
                }
                view.loadUrl(PAGE_URL)
                deferred.await()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            } finally {
                runCatching { webView?.removeJavascriptInterface(BRIDGE_NAME) }
                runCatching { webView?.stopLoading() }
                runCatching { webView?.destroy() }
                runCatching { cookieManager.removeAllCookies(null) }
                runCatching { cookieManager.setAcceptCookie(false) }
                runCatching { WebStorage.getInstance().deleteAllData() }
            }
        }

    /** Watches the live-map page's own headers and reCAPTCHA key, like kite-maps WazeWeb. */
    private fun buildPageWatcherScript(): String = """
        (function() {
          if (window.__razor) return;
          var k = window.__razor = { seen: 0, status: 0, headers: null, key: null, action: null };
          var isFeed = function (u) { return String(u || '').indexOf('/api/georss') >= 0; };
          var note = function (h) {
            try {
              var o = {};
              if (h) {
                if (h.forEach) { h.forEach(function (v, n) { o[n] = v; }); }
                else { for (var n in h) { o[n] = h[n]; } }
              }
              k.headers = o;
            } catch (e) {}
          };
          var of = window.fetch;
          if (of) {
            window.fetch = function(input, init) {
              var u = typeof input === 'string' ? input : (input && input.url);
              var p = of.apply(this, arguments);
              if (isFeed(u) && !(init && init.__razor)) {
                try {
                  k.seen++;
                  note((init && init.headers) || (input && input.headers));
                } catch (e) {}
                p.then(function (r) { k.status = r.status; }, function () {});
              }
              return p;
            };
          }
          var wrap = setInterval(function() {
            var e = window.grecaptcha && window.grecaptcha.enterprise;
            if (!e || !e.execute || e.__razor) return;
            var ex = e.execute;
            e.execute = function(key, opts) {
              k.key = key;
              k.action = (opts && opts.action) || k.action;
              return ex.apply(this, arguments);
            };
            e.__razor = true;
            clearInterval(wrap);
          }, 30);
          setTimeout(function () { clearInterval(wrap); }, 15000);
        })();
    """.trimIndent()

    private fun buildFetchScript(url: String): String {
        val quotedUrl = JSONObject.quote(url)
        return """
            (async function() {
              try {
                var k = window.__razor || {};
                var config = function() {
                  var e = window.grecaptcha && window.grecaptcha.enterprise;
                  var key = k.key;
                  if (!key) {
                    var s = document.querySelector('script[src*="recaptcha"][src*="render="]');
                    var m = s && s.src.match(/render=([^&]+)/);
                    if (m && m[1] !== 'explicit') key = m[1];
                  }
                  return e && key ? { e: e, key: key } : null;
                };
                if (!config()) {
                  var waited = 0;
                  while (!config() && waited < 4000) {
                    await new Promise(function (done) { setTimeout(done, 250); });
                    waited += 250;
                    k = window.__razor || k;
                  }
                }
                var h = { 'Accept': 'application/json, text/plain, */*' };
                var seen = k.headers || {};
                for (var n in seen) h[n] = seen[n];
                var cfg = config();
                if (cfg) {
                  var token = await new Promise(function (done) {
                    cfg.e.ready(function () {
                      cfg.e.execute(cfg.key, { action: k.action || 'livemap' }).then(done, function () { done(null); });
                    });
                    setTimeout(function () { done(null); }, 8000);
                  });
                  if (token) {
                    for (var hn in h) {
                      if (hn.toLowerCase() === 'x-recaptcha-token') delete h[hn];
                    }
                    h['X-Recaptcha-Token'] = token;
                  }
                }
                var r = await fetch($quotedUrl, {
                  method: 'GET', credentials: 'include', headers: h, __razor: true
                });
                var text = await r.text();
                $BRIDGE_NAME.onResult(JSON.stringify({ status: r.status, body: text }));
              } catch (e) {
                $BRIDGE_NAME.onResult(JSON.stringify({ status: 0, body: '' }));
              }
            })();
        """.trimIndent()
    }

    private fun parseWebViewResult(payload: String): TransportResponse =
        runCatching {
            val obj = JSONObject(payload)
            val status = obj.optInt("status", 0)
            val body = obj.optString("body", "")
            TransportResponse(status, body, body.toByteArray(Charsets.UTF_8).size)
        }.getOrDefault(TransportResponse(0, "", 0))

    private fun logTransport(
        transport: String,
        response: TransportResponse,
        result: WazeFeedResult,
        url: String
    ) {
        val cameras = result.alerts.count {
            it.category == WazeAlertCategory.SPEED_CAMERA ||
                it.category == WazeAlertCategory.RED_LIGHT_CAMERA
        }
        Log.d(
            WAZE_LOG_TAG,
            "transport=$transport status=${response.status} bytes=${response.byteCount} " +
                "alerts=${result.alerts.size} cameras=$cameras jams=${result.jams.size} url=$url"
        )
    }

    /** Stops page/session use and removes all ephemeral cookies and WebView storage. */
    fun clearSession() {
        synchronized(cookieLock) {
            memoryCookies.clear()
            openedPage = false
        }
        val clear = Runnable {
            runCatching { CookieManager.getInstance().removeAllCookies(null) }
            runCatching { CookieManager.getInstance().setAcceptCookie(false) }
            runCatching { WebStorage.getInstance().deleteAllData() }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) clear.run()
        else Handler(Looper.getMainLooper()).post(clear)
    }

    fun buildUrl(bounds: WazeBounds, shard: String, types: String): String {
        val top = String.format(Locale.US, "%.5f", bounds.top)
        val bottom = String.format(Locale.US, "%.5f", bounds.bottom)
        val left = String.format(Locale.US, "%.5f", bounds.left)
        val right = String.format(Locale.US, "%.5f", bounds.right)
        return "$endpoint?top=$top&bottom=$bottom&left=$left&right=$right&env=$shard&types=$types"
    }

    companion object {
        const val DEFAULT_ENDPOINT = "https://www.waze.com/live-map/api/georss"
        const val PAGE_URL = "https://www.waze.com/live-map/"
        const val BRIDGE_NAME = "RazorNavWaze"
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 16; Pixel 10 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Mobile Safari/537.36"
        const val ACCEPT = "application/json, text/plain, */*"
        const val REFERER = PAGE_URL
        const val WEBVIEW_TIMEOUT_MS = 15_000L
        private const val CONNECT_TIMEOUT_MS = 4_000
        private const val READ_TIMEOUT_MS = 6_000
    }
}

/**
 * Background timer for Waze live alerts. GPS ticks and map renders only store
 * the latest viewport or route. All network calls run on a coroutine timer in
 * Dispatchers.IO, with panning and request-interval throttles.
 */
class WazeLiveAlertPoller(
    context: Context,
    private val settingsManager: SettingsManager,
    private val repository: WazeLiveAlertRepository =
        WazeLiveAlertRepository(context.applicationContext),
    private val onDataUpdated: (List<WazeLiveAlert>, List<WazeTrafficJam>) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var running: Boolean = false
    private var latestCenter: GeoPoint? = null
    private var latestBounds: WazeBounds? = null
    private var routeWaypoints: List<GeoPoint> = emptyList()
    private var isNavigating: Boolean = false
    private var lastFreeAnchor: GeoPoint? = null
    private var lastFetchAtMs: Long = 0L
    private var lastLoggedViewportCenter: GeoPoint? = null
    private val wakeSignal = Channel<Unit>(Channel.CONFLATED)

    fun start() {
        running = true
        ensureJob(wake = true)
    }

    fun stop() {
        running = false
        job?.cancel()
        job = null
    }

    fun destroy() {
        stop()
        repository.clearSession()
        scope.cancel()
    }

    fun onSettingsChanged() {
        if (!canFetch()) {
            job?.cancel()
            job = null
            lastFreeAnchor = null
            lastFetchAtMs = 0L
            repository.clearSession()
            onDataUpdated(emptyList(), emptyList())
            return
        }
        ensureJob(wake = true)
    }

    fun updateViewport(center: GeoPoint?, bounds: WazeBounds?) {
        if (center == latestCenter && bounds == latestBounds) return
        latestCenter = center
        latestBounds = bounds
        val logCenter = center ?: bounds?.center
        val lastLogged = lastLoggedViewportCenter
        if (logCenter != null &&
            (lastLogged == null ||
                SpeedCameraGeo.distanceMeters(lastLogged, logCenter) >
                VIEWPORT_LOG_MIN_MOVE_METERS)
        ) {
            Log.d(
                WAZE_LOG_TAG,
                "viewport center=${logCenter.latitude},${logCenter.longitude} " +
                    "top=${bounds?.top} bottom=${bounds?.bottom} " +
                    "left=${bounds?.left} right=${bounds?.right}"
            )
            lastLoggedViewportCenter = logCenter
        }
        ensureJob(wake = true)
    }

    fun updatePosition(center: GeoPoint?) {
        if (center == latestCenter) return
        latestCenter = center
        ensureJob(wake = false)
    }

    fun updateRoute(waypoints: List<GeoPoint>) {
        val nextRoute = if (waypoints.size >= 2) waypoints else emptyList()
        if (nextRoute == routeWaypoints) return
        val wasNavigating = isNavigating
        routeWaypoints = nextRoute
        isNavigating = nextRoute.size >= 2
        if (wasNavigating && !isNavigating) {
            lastFreeAnchor = null
        }
        ensureJob(wake = true)
    }

    private fun canFetch(): Boolean = settingsManager.hasAnyWazeFeedEnabled()

    private fun ensureJob(wake: Boolean = false) {
        if (!running || !canFetch()) return
        if (job?.isActive != true) {
            job = scope.launch { pollLoop() }
            wakeSignal.trySend(Unit)
            return
        }
        if (wake) wakeSignal.trySend(Unit)
    }

    private suspend fun pollLoop() {
        while (scope.isActive) {
            if (!canFetch()) break
            try {
                pollOnce()
            } catch (_: Exception) {
            }
            val now = System.currentTimeMillis()
            val elapsed = if (lastFetchAtMs == 0L) 0L else now - lastFetchAtMs
            val waitMs = if (lastFetchAtMs == 0L) {
                POLL_INTERVAL_MS
            } else {
                (POLL_INTERVAL_MS - elapsed).coerceAtLeast(MIN_REQUEST_INTERVAL_MS)
            }
            withTimeoutOrNull(waitMs) { wakeSignal.receive() }
        }
    }

    private suspend fun pollOnce() {
        val now = System.currentTimeMillis()
        if (now - lastFetchAtMs < MIN_REQUEST_INTERVAL_MS) return

        val navigating = isNavigating && routeWaypoints.size >= 2
        val queries: List<WazeBounds>
        var nextFreeAnchor: GeoPoint? = null
        if (navigating) {
            queries = WazeQueryPlanner.routeTiles(routeWaypoints)
            Log.d(WAZE_LOG_TAG, "poll mode=route tiles=${queries.size}")
        } else {
            val viewport = latestBounds?.takeIf { it.isValid }
            val bounds = if (viewport != null) {
                WazeQueryPlanner.expandFreeDriveBounds(viewport)
            } else {
                latestCenter?.let { WazeQueryPlanner.freeDriveBounds(it) } ?: return
            }
            val anchor = bounds.center
            val movedMeters = lastFreeAnchor?.let {
                SpeedCameraGeo.distanceMeters(it, anchor)
            } ?: Double.MAX_VALUE
            if (lastFreeAnchor != null &&
                movedMeters < FREE_DRIVE_PAN_THRESHOLD_METERS &&
                now - lastFetchAtMs < FREE_DRIVE_STILL_REFRESH_MS
            ) return
            queries = listOf(bounds)
            nextFreeAnchor = anchor
        }
        if (queries.isEmpty()) return

        val types = WazeRequestTypes.build(
            alertsEnabled = settingsManager.enabledWazeCategories().isNotEmpty(),
            trafficEnabled = settingsManager.isWazeTrafficEnabled
        ) ?: return
        val mergedAlerts = LinkedHashMap<String, WazeLiveAlert>()
        val mergedJams = LinkedHashMap<String, WazeTrafficJam>()
        var anySuccess = false
        for (bounds in queries) {
            if (!scope.isActive) break
            val shard = WazeShardRouter.forBounds(bounds)
            if (!navigating) {
                Log.d(
                    WAZE_LOG_TAG,
                    "poll mode=free shard=$shard types=$types top=${bounds.top} " +
                        "bottom=${bounds.bottom} left=${bounds.left} right=${bounds.right}"
                )
            }
            val fetched = repository.fetchFeed(bounds, shard, types)
            if (fetched != null) {
                anySuccess = true
                for (alert in fetched.alerts) mergedAlerts.putIfAbsent(alert.id, alert)
                for (jam in fetched.jams) mergedJams.putIfAbsent(jam.id, jam)
            }
        }
        lastFetchAtMs = System.currentTimeMillis()
        if (!anySuccess) return
        if (nextFreeAnchor != null) lastFreeAnchor = nextFreeAnchor
        Log.d(
            WAZE_LOG_TAG,
            "poll result types=$types alerts=${mergedAlerts.size} jams=${mergedJams.size}"
        )
        withContext(Dispatchers.Main.immediate) {
            onDataUpdated(mergedAlerts.values.toList(), mergedJams.values.toList())
        }
    }

    companion object {
        const val POLL_INTERVAL_MS = 15_000L
        const val MIN_REQUEST_INTERVAL_MS = 8_000L
        const val FREE_DRIVE_PAN_THRESHOLD_METERS = 400.0
        const val FREE_DRIVE_STILL_REFRESH_MS = 60_000L
        const val VIEWPORT_LOG_MIN_MOVE_METERS = 50.0
    }
}
