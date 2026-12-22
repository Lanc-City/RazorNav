package com.example.razornav.routing

import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Valhalla /route client. It sends auto costing options directly from the
 * shared avoid-tolls and avoid-highways switches.
 */
class ValhallaRouteProvider(
    private val baseUrl: String = "https://valhalla1.openstreetmap.de"
) : RouteProvider {

    override suspend fun calculateRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        bearingDegrees: Float?,
        isReroute: Boolean,
        avoidTolls: Boolean,
        avoidHighways: Boolean
    ): Result<RoutePlan> = withContext(Dispatchers.IO) {
        runCatching {
            val root = requestRoute(
                origin = origin,
                destination = destination,
                isReroute = isReroute,
                avoidTolls = avoidTolls,
                avoidHighways = avoidHighways
            )
            AlternativeRoutesHelper.parseRoutePlans(root).first()
        }
    }

    suspend fun calculateRoutePlans(
        origin: GeoPoint,
        destination: GeoPoint,
        alternatives: Boolean = false,
        avoidTolls: Boolean = false,
        avoidHighways: Boolean = false,
        travelMode: String = "Drive",
        stops: List<GeoPoint> = emptyList()
    ): Result<List<RoutePlan>> = withContext(Dispatchers.IO) {
        runCatching {
            val root = requestRoute(
                origin = origin,
                destination = destination,
                isReroute = false,
                avoidTolls = avoidTolls,
                avoidHighways = avoidHighways,
                travelMode = travelMode,
                stops = stops
            )
            AlternativeRoutesHelper.parseRoutePlans(root)
        }
    }

    internal fun buildRouteRequestJson(
        origin: GeoPoint,
        destination: GeoPoint,
        avoidTolls: Boolean,
        avoidHighways: Boolean,
        travelMode: String = "Drive",
        stops: List<GeoPoint> = emptyList()
    ): JSONObject = JSONObject().apply {
        put(
            "locations",
            JSONArray().apply {
                put(JSONObject().apply {
                    put("lat", origin.latitude)
                    put("lon", origin.longitude)
                })
                stops.forEach { stop ->
                    put(JSONObject().apply {
                        put("lat", stop.latitude)
                        put("lon", stop.longitude)
                    })
                }
                put(JSONObject().apply {
                    put("lat", destination.latitude)
                    put("lon", destination.longitude)
                })
            }
        )
        put("costing", "auto")
        put(
            "costing_options",
            JSONObject().apply {
                put(
                    "auto",
                    JSONObject().apply {
                        put("use_tolls", if (avoidTolls) 0.0 else DEFAULT_USE_TOLLS)
                        put("use_highways", if (avoidHighways) 0.0 else DEFAULT_USE_HIGHWAYS)
                    }
                )
            }
        )
        put(
            "directions_options",
            JSONObject().apply {
                put("units", "kilometers")
                put("language", "en-US")
            }
        )
        AlternativeRoutesHelper.applyRouteRequestOptions(this, travelMode)
    }

    private fun requestRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        isReroute: Boolean,
        avoidTolls: Boolean,
        avoidHighways: Boolean,
        travelMode: String = "Drive",
        stops: List<GeoPoint> = emptyList()
    ): JSONObject {
        val payload = buildRouteRequestJson(
            origin = origin,
            destination = destination,
            avoidTolls = avoidTolls,
            avoidHighways = avoidHighways,
            travelMode = travelMode,
            stops = stops
        ).toString()
        val connectTimeoutMs = if (isReroute) 3500 else 6000
        val readTimeoutValueMs = if (isReroute) 5000 else 7500
        val connection = (URL("$baseUrl/route").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "RazorNav-AndroidAuto/0.2")
            setRequestProperty("Accept-Encoding", "gzip")
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutValueMs
        }
        try {
            connection.outputStream.use { out ->
                out.write(payload.toByteArray(Charsets.UTF_8))
            }
            val responseCode = connection.responseCode
            require(responseCode in 200..299) { "Valhalla HTTP $responseCode" }
            val stream = if (connection.contentEncoding.equals("gzip", ignoreCase = true)) {
                java.util.zip.GZIPInputStream(connection.inputStream)
            } else {
                connection.inputStream
            }
            val responseBody = stream.bufferedReader().use { it.readText() }
            return JSONObject(responseBody)
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        const val DEFAULT_USE_TOLLS = 0.5
        const val DEFAULT_USE_HIGHWAYS = 1.0
    }
}
