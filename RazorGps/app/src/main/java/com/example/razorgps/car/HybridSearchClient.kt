package com.example.razorgps.car

import android.util.Log
import com.mapbox.api.geocoding.v5.MapboxGeocoding
import com.mapbox.geojson.Point
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

class HybridSearchClient(
    private val tomTomApiKey: String
) {
    private val httpClient = OkHttpClient()

    data class SearchResult(
        val name: String,
        val address: String,
        val lat: Double,
        val lon: Double,
        val distanceMiles: Double = 0.0,
        val source: String = "TomTom"
    )

    suspend fun searchPlaces(query: String, currentLat: Double, currentLon: Double): List<SearchResult> =
        withContext(Dispatchers.IO) {
            if (query.isBlank()) return@withContext emptyList()

            val combinedResults = mutableListOf<SearchResult>()

            // 1. Fetch TomTom POIs
            val tomTomResults = searchTomTom(query, currentLat, currentLon)
            combinedResults.addAll(tomTomResults)

            // 2. Fetch Mapbox Geocoding as fallback or supplement
            if (tomTomResults.size < 5) {
                val mapboxResults = searchMapbox(query, currentLat, currentLon)
                combinedResults.addAll(mapboxResults)
            }

            // Deduplicate by address / coordinates and sort strictly by distance
            combinedResults
                .distinctBy { "${it.name.lowercase()}_${it.address.lowercase()}" }
                .sortedBy { it.distanceMiles }
                .take(10)
        }

    private fun searchTomTom(query: String, currentLat: Double, currentLon: Double): List<SearchResult> {
        if (tomTomApiKey.isBlank()) return emptyList()

        val results = mutableListOf<SearchResult>()
        try {
            val encodedQuery = java.net.URLEncoder.encode(query, "UTF-8")
            val url = "https://api.tomtom.com/search/2/search/$encodedQuery.json?key=$tomTomApiKey&lat=$currentLat&lon=$currentLon&radius=50000&limit=10"
            val request = Request.Builder().url(url).build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return emptyList()
                val body = response.body?.string() ?: return emptyList()

                val root = JSONObject(body)
                val summary = root.optJSONArray("results") ?: return emptyList()

                for (i in 0 until summary.length()) {
                    val item = summary.getJSONObject(i)
                    val addressObj = item.optJSONObject("address")
                    val freeformAddress = addressObj?.optString("freeformAddress") ?: ""
                    val poiName = item.optJSONObject("poi")?.optString("name") ?: freeformAddress
                    val position = item.getJSONObject("position")
                    val resLat = position.getDouble("lat")
                    val resLon = position.getDouble("lon")

                    val distMiles = calculateDistanceMiles(currentLat, currentLon, resLat, resLon)

                    results.add(
                        SearchResult(
                            name = poiName,
                            address = freeformAddress,
                            lat = resLat,
                            lon = resLon,
                            distanceMiles = distMiles,
                            source = "TomTom"
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.e("HybridSearch", "TomTom search failed", e)
        }
        return results
    }

    private fun searchMapbox(query: String, currentLat: Double, currentLon: Double): List<SearchResult> {
        val results = mutableListOf<SearchResult>()
        try {
            val response = MapboxGeocoding.builder()
                .accessToken(com.mapbox.common.MapboxOptions.accessToken ?: "")
                .query(query)
                .country("US")
                .proximity(Point.fromLngLat(currentLon, currentLat))
                .autocomplete(true)
                .limit(10)
                .build()
                .executeCall()

            val features = response.body()?.features() ?: emptyList()

            for (feature in features) {
                val point = feature.center() as? Point ?: continue
                val distMiles = calculateDistanceMiles(currentLat, currentLon, point.latitude(), point.longitude())
                results.add(
                    SearchResult(
                        name = feature.text() ?: "Unknown",
                        address = feature.placeName() ?: "",
                        lat = point.latitude(),
                        lon = point.longitude(),
                        distanceMiles = distMiles,
                        source = "Mapbox"
                    )
                )
            }
        } catch (e: Exception) {
            Log.e("HybridSearch", "Mapbox search failed", e)
        }
        return results
    }

    private fun calculateDistanceMiles(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 3958.8
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
                Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
                Math.sin(dLon / 2) * Math.sin(dLon / 2)
        val c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
        return r * c
    }
}