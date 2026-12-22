package com.example.razornav.phone

import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.PlaceCandidate
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Phone-side reverse geocoder. It turns a tapped point into a readable
 * address when the map tile has no address details. It uses the same Photon
 * service as the phone search screen and does not need an account.
 */
class PhoneReverseGeocoder {

    suspend fun reverse(point: GeoPoint): PlaceCandidate? = withContext(Dispatchers.IO) {
        runCatching {
            val latStr = String.format(Locale.US, "%.6f", point.latitude)
            val lonStr = String.format(Locale.US, "%.6f", point.longitude)
            val urlString = "https://photon.komoot.io/reverse?lat=$latStr&lon=$lonStr&limit=1"
            val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("User-Agent", "RazorNav/0.1")
                connectTimeout = 4000
                readTimeout = 5000
            }
            val code = connection.responseCode
            if (code !in 200..299) return@runCatching null
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val features = JSONObject(body).optJSONArray("features") ?: return@runCatching null
            val feature = features.optJSONObject(0) ?: return@runCatching null
            val coords = feature.optJSONObject("geometry")?.optJSONArray("coordinates")
            val lon = coords?.optDouble(0, point.longitude) ?: point.longitude
            val lat = coords?.optDouble(1, point.latitude) ?: point.latitude
            val props = feature.optJSONObject("properties") ?: JSONObject()

            val name = props.optString("name").takeIf { it.isNotBlank() }
            val street = props.optString("street").takeIf { it.isNotBlank() }
            val houseNumber = props.optString("housenumber").takeIf { it.isNotBlank() }
            val city = props.optString("city").takeIf { it.isNotBlank() }
                ?: props.optString("town").takeIf { it.isNotBlank() }
                ?: props.optString("village").takeIf { it.isNotBlank() }
            val state = props.optString("state").takeIf { it.isNotBlank() }
            val postcode = props.optString("postcode").takeIf { it.isNotBlank() }
            val streetLine = listOfNotNull(houseNumber, street).joinToString(" ").ifBlank { null }

            val title = name ?: streetLine
            val subtitle = listOfNotNull(
                if (name != null) streetLine else null,
                city,
                state,
                postcode
            ).joinToString(", ").ifBlank {
                PhoneUi.formatCoords(lat, lon)
            }
            if (title == null && city == null && state == null) return@runCatching null

            val osmId = props.opt("osm_id")?.toString() ?: "$lat,$lon"
            PlaceCandidate(
                id = osmId,
                title = title ?: city ?: "Dropped pin",
                subtitle = subtitle,
                location = GeoPoint(latitude = lat, longitude = lon)
            )
        }.getOrNull()
    }
}
