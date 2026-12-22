package com.example.razornav.phone

import com.example.razornav.routing.GeoPoint
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Phone street name lookup for the current street banner. It asks the Photon
 * reverse geocoder for the road at the current GPS point. This is a fallback
 * when the Overpass road lookup gives no street name. It does not need an
 * account or API key.
 */
class PhoneStreetNameResolver {

    suspend fun resolve(point: GeoPoint): String? = withContext(Dispatchers.IO) {
        runCatching {
            val latStr = String.format(Locale.US, "%.6f", point.latitude)
            val lonStr = String.format(Locale.US, "%.6f", point.longitude)
            val urlString = "https://photon.komoot.io/reverse?lat=$latStr&lon=$lonStr&limit=1"
            val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("User-Agent", "RazorNav/0.1")
                connectTimeout = 3500
                readTimeout = 4500
            }
            val code = connection.responseCode
            if (code !in 200..299) return@runCatching null
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val features = JSONObject(body).optJSONArray("features") ?: return@runCatching null
            val feature = features.optJSONObject(0) ?: return@runCatching null
            val props = feature.optJSONObject("properties") ?: return@runCatching null

            val street = props.optString("street").trim().takeIf { it.isNotEmpty() }
            if (street != null) return@runCatching street

            val osmKey = props.optString("osm_key").trim().lowercase()
            val name = props.optString("name").trim().takeIf { it.isNotEmpty() }
            if (osmKey == "highway" && name != null) name else null
        }.getOrNull()
    }
}
