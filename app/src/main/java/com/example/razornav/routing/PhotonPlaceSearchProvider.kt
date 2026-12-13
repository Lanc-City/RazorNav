package com.example.razornav.routing

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

class PhotonPlaceSearchProvider : PlaceSearchProvider {

    override suspend fun searchPlaces(query: String, near: GeoPoint): Result<List<PlaceCandidate>> =
        searchPlaces(query = query, near = near, restrictToLocalBox = false)

    suspend fun searchPlaces(
        query: String,
        near: GeoPoint,
        restrictToLocalBox: Boolean
    ): Result<List<PlaceCandidate>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val trimmed = query.trim()
                if (trimmed.isEmpty()) return@runCatching emptyList()

                val encodedQuery = URLEncoder.encode(trimmed, "UTF-8")
                val latStr = String.format(Locale.US, "%.6f", near.latitude)
                val lonStr = String.format(Locale.US, "%.6f", near.longitude)

                val bboxParam = if (restrictToLocalBox) {
                    val deltaLat = 0.45
                    val deltaLon = 0.55
                    val minLon = String.format(Locale.US, "%.6f", near.longitude - deltaLon)
                    val minLat = String.format(Locale.US, "%.6f", near.latitude - deltaLat)
                    val maxLon = String.format(Locale.US, "%.6f", near.longitude + deltaLon)
                    val maxLat = String.format(Locale.US, "%.6f", near.latitude + deltaLat)
                    val encodedBbox = URLEncoder.encode("$minLon,$minLat,$maxLon,$maxLat", "UTF-8")
                    "&bbox=$encodedBbox"
                } else {
                    ""
                }

                val urlString =
                    "https://photon.komoot.io/api/?q=$encodedQuery" +
                            "&lat=$latStr&lon=$lonStr$bboxParam&limit=20"

                val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "RazorNav-AndroidAuto/0.1")
                    connectTimeout = 5000
                    readTimeout = 6000
                }

                val code = connection.responseCode
                if (code !in 200..299) {
                    val err = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    throw IllegalStateException("Search HTTP $code: ${err.take(120)}")
                }

                val responseBody = connection.inputStream.bufferedReader().use { it.readText() }
                val root = JSONObject(responseBody)
                val features = root.optJSONArray("features") ?: return@runCatching emptyList()

                val rawList = buildList {
                    for (i in 0 until features.length()) {
                        val feature = features.optJSONObject(i) ?: continue
                        val geometry = feature.optJSONObject("geometry") ?: continue
                        val coords = geometry.optJSONArray("coordinates") ?: continue
                        if (coords.length() < 2) continue

                        val lon = coords.getDouble(0)
                        val lat = coords.getDouble(1)

                        val props = feature.optJSONObject("properties") ?: JSONObject()
                        val name = props.optString("name").takeIf { it.isNotBlank() }
                        val street = props.optString("street").takeIf { it.isNotBlank() }
                        val houseNumber = props.optString("housenumber").takeIf { it.isNotBlank() }
                        val city = props.optString("city").takeIf { it.isNotBlank() }
                            ?: props.optString("town").takeIf { it.isNotBlank() }
                            ?: props.optString("village").takeIf { it.isNotBlank() }
                        val state = props.optString("state").takeIf { it.isNotBlank() }

                        val streetLine = listOfNotNull(houseNumber, street).joinToString(" ").ifBlank { null }
                        val title = name ?: streetLine ?: "Dropped Pin"
                        val subtitle = listOfNotNull(
                            if (name != null) streetLine else null,
                            city,
                            state
                        ).joinToString(", ").ifBlank {
                            String.format(Locale.US, "%.4f, %.4f", lat, lon)
                        }

                        val osmId = props.opt("osm_id")?.toString() ?: "$lat,$lon"

                        add(
                            PlaceCandidate(
                                id = osmId,
                                title = title,
                                subtitle = subtitle,
                                location = GeoPoint(latitude = lat, longitude = lon)
                            )
                        )
                    }
                }

                rawList.deduplicatePlaces(near)
            }
        }
}