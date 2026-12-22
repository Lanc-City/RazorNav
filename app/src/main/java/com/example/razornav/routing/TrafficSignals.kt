package com.example.razornav.routing

import android.content.Context
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** One public OpenStreetMap `highway=traffic_signals` node. */
data class TrafficSignal(
    val id: Long,
    val location: GeoPoint
)

/**
 * Keyless traffic-light nodes from OpenStreetMap, separate from the speed,
 * red-light and ALPR camera lists. Signals only draw on the map; they never
 * fire camera warning banners. Mirrors kite-maps's `parseSignalNodes`.
 */
object TrafficSignals {
    val endpoints = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
        "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
        "https://overpass.private.coffee/api/interpreter",
        "https://overpass.openstreetmap.fr/api/interpreter"
    )

    const val FREE_DRIVE_RADIUS_METERS = 5_000
    const val ROUTE_CORRIDOR_METERS = 60.0
    private const val USER_AGENT = "RazorNavAndroid/1.0"

    fun buildAroundQuery(point: GeoPoint, radiusMeters: Int = FREE_DRIVE_RADIUS_METERS): String =
        "[out:json][timeout:25];(node[\"highway\"=\"traffic_signals\"](around:$radiusMeters,${point.latitude},${point.longitude}););out body;"

    fun buildRouteQuery(waypoints: List<GeoPoint>): String? {
        if (waypoints.size < 2) return null
        var minLat = waypoints.first().latitude
        var maxLat = waypoints.first().latitude
        var minLon = waypoints.first().longitude
        var maxLon = waypoints.first().longitude
        for (p in waypoints) {
            if (p.latitude < minLat) minLat = p.latitude
            if (p.latitude > maxLat) maxLat = p.latitude
            if (p.longitude < minLon) minLon = p.longitude
            if (p.longitude > maxLon) maxLon = p.longitude
        }
        val pad = 0.0065
        val south = minLat - pad
        val west = minLon - pad
        val north = maxLat + pad
        val east = maxLon + pad
        return "[out:json][timeout:25];(node[\"highway\"=\"traffic_signals\"]($south,$west,$north,$east););out body;"
    }

    fun parse(jsonText: String): List<TrafficSignal> {
        val trimmed = jsonText.trimStart()
        if (!trimmed.startsWith("{")) return emptyList()
        return runCatching {
            val root = JSONObject(jsonText)
            val elements = root.optJSONArray("elements") ?: return emptyList()
            val out = ArrayList<TrafficSignal>()
            for (i in 0 until elements.length()) {
                val element = elements.optJSONObject(i) ?: continue
                val tags = element.optJSONObject("tags") ?: continue
                val highway = tags.optString("highway").trim()
                if (!highway.equals("traffic_signals", ignoreCase = true)) continue
                val lat = element.optDouble("lat", Double.NaN)
                val lon = element.optDouble("lon", Double.NaN)
                if (lat.isNaN() || lon.isNaN() || lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
                val id = element.optLong("id", Long.MIN_VALUE)
                if (id == Long.MIN_VALUE) continue
                out.add(TrafficSignal(id, GeoPoint(lat, lon)))
            }
            out.distinctBy { it.id }
        }.getOrDefault(emptyList())
    }

    /** Removes duplicate mapped lights at one junction, keeping the first. */
    fun dedupe(signals: List<TrafficSignal>, radiusMeters: Double = 15.0): List<TrafficSignal> {
        val out = ArrayList<TrafficSignal>(signals.size)
        for (signal in signals) {
            if (out.none { existing ->
                    SpeedCameraGeo.distanceMeters(existing.location, signal.location) < radiusMeters
                }
            ) {
                out.add(signal)
            }
        }
        return out
    }

    fun filterNear(
        signals: List<TrafficSignal>,
        point: GeoPoint,
        radiusMeters: Double
    ): List<TrafficSignal> =
        dedupe(signals.filter { SpeedCameraGeo.distanceMeters(it.location, point) <= radiusMeters })

    fun filterAlongRoute(
        signals: List<TrafficSignal>,
        waypoints: List<GeoPoint>,
        corridorMeters: Double = ROUTE_CORRIDOR_METERS
    ): List<TrafficSignal> {
        if (waypoints.size < 2) return emptyList()
        return dedupe(
            signals.filter {
                SpeedCameraGeo.distanceToPolylineMeters(it.location, waypoints) <= corridorMeters
            }
        )
    }

    suspend fun fetchNear(point: GeoPoint): List<TrafficSignal>? =
        withContext(Dispatchers.IO) {
            fetchQuery(buildAroundQuery(point))?.let { parse(it) }
        }

    suspend fun fetchAlongRoute(waypoints: List<GeoPoint>): List<TrafficSignal>? =
        withContext(Dispatchers.IO) {
            val query = buildRouteQuery(waypoints) ?: return@withContext emptyList()
            fetchQuery(query)?.let { parse(it) }
        }

    /**
     * One keyless Overpass GET, failing over across the public mirrors.
     * GET with the query in `?data=` matches the other Overpass client in the
     * app and avoids mirrors that reject form POST bodies or return an HTML
     * error page with HTTP 200.
     */
    private fun fetchQuery(query: String): String? {
        val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
        for (endpoint in endpoints) {
            val connection = try {
                (URL("$endpoint?data=$encoded").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5_000
                    readTimeout = 12_000
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("User-Agent", USER_AGENT)
                }
            } catch (_: Exception) {
                continue
            }
            try {
                val code = connection.responseCode
                if (code in 200..299) {
                    val text = connection.inputStream.bufferedReader().use { it.readText() }
                    val trimmed = text.trimStart()
                    if (trimmed.startsWith("{") && trimmed.contains("\"elements\"")) return text
                    Log.d(
                        "TrafficSignals",
                        "mirror=$endpoint returned non-JSON body (${text.length} chars)"
                    )
                } else {
                    Log.d("TrafficSignals", "mirror=$endpoint HTTP $code")
                }
            } catch (_: Exception) {
                Log.d("TrafficSignals", "mirror=$endpoint failed")
            } finally {
                connection.disconnect()
            }
        }
        return null
    }
}

/** Disk cache for traffic-light nodes, separate from the camera cache file. */
class TrafficSignalCache(private val file: File) {
    constructor(context: Context) : this(
        File(context.applicationContext.filesDir, FILE_NAME)
    )

    private val lock = Any()

    fun load(): List<TrafficSignal> = synchronized(lock) {
        if (!file.exists()) return emptyList()
        runCatching { decode(file.readText()) }.getOrDefault(emptyList())
    }

    fun merge(fresh: List<TrafficSignal>): List<TrafficSignal> = synchronized(lock) {
        val merged = LinkedHashMap<Long, TrafficSignal>()
        for (signal in load()) merged[signal.id] = signal
        for (signal in fresh) merged[signal.id] = signal
        val trimmed = if (merged.size > MAX_CACHED_SIGNALS) {
            merged.values.toList().takeLast(MAX_CACHED_SIGNALS)
        } else {
            merged.values.toList()
        }
        save(trimmed)
        trimmed
    }

    fun save(signals: List<TrafficSignal>) = synchronized(lock) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(encode(signals))
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    companion object {
        const val FILE_NAME = "razornav_traffic_signals.json"
        const val MAX_CACHED_SIGNALS = 8_000

        fun encode(signals: List<TrafficSignal>): String {
            val array = JSONArray()
            for (signal in signals) {
                array.put(
                    JSONObject().apply {
                        put("id", signal.id)
                        put("lat", signal.location.latitude)
                        put("lng", signal.location.longitude)
                    }
                )
            }
            return JSONObject().put("version", 1).put("signals", array).toString()
        }

        fun decode(raw: String): List<TrafficSignal> {
            if (raw.isBlank()) return emptyList()
            val root = JSONObject(raw)
            val array = root.optJSONArray("signals") ?: return emptyList()
            val out = ArrayList<TrafficSignal>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optLong("id", Long.MIN_VALUE)
                if (id == Long.MIN_VALUE) continue
                val lat = obj.optDouble("lat", Double.NaN)
                val lng = obj.optDouble("lng", Double.NaN)
                if (lat.isNaN() || lng.isNaN() || lat !in -90.0..90.0 || lng !in -180.0..180.0) continue
                out.add(TrafficSignal(id, GeoPoint(lat, lng)))
            }
            return out
        }
    }
}

/** Fetches, caches and filters traffic lights for the map layer. */
class TrafficSignalRepository(private val cache: TrafficSignalCache) {
    constructor(context: Context) : this(TrafficSignalCache(context))

    fun cached(): List<TrafficSignal> = cache.load()

    suspend fun refreshNear(point: GeoPoint): List<TrafficSignal> {
        val fetched = TrafficSignals.fetchNear(point)
        val source = if (fetched != null) cache.merge(fetched) else cache.load()
        val filtered = TrafficSignals.filterNear(
            source,
            point,
            TrafficSignals.FREE_DRIVE_RADIUS_METERS + 500.0
        )
        Log.d(
            "TrafficSignals",
            "near fetch=${fetched?.size ?: -1} cached=${source.size} shown=${filtered.size}"
        )
        return filtered
    }

    suspend fun refreshAlongRoute(waypoints: List<GeoPoint>): List<TrafficSignal> {
        val fetched = TrafficSignals.fetchAlongRoute(waypoints)
        val source = if (fetched != null) cache.merge(fetched) else cache.load()
        val filtered = TrafficSignals.filterAlongRoute(source, waypoints)
        Log.d(
            "TrafficSignals",
            "route fetch=${fetched?.size ?: -1} cached=${source.size} shown=${filtered.size}"
        )
        return filtered
    }
}
