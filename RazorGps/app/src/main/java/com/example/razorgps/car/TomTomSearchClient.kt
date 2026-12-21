package com.example.razorgps.car

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

class TomTomSearchClient(private val apiKey: String) {
    private val client = OkHttpClient()

    data class SearchResult(
        val name: String,
        val address: String,
        val lat: Double,
        val lon: Double,
        val distanceMiles: Double = 0.0
    )

    suspend fun searchPlaces(query: String, currentLat: Double, currentLon: Double): List<SearchResult> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()

        val encodedQuery = java.net.URLEncoder.encode(query, "UTF-8")
        // TomTom Fuzzy Search with strict GPS location biasing (50km radius)
        val url = "https://api.tomtom.com/search/2/search/$encodedQuery.json?key=$apiKey&lat=$currentLat&lon=$currentLon&radius=50000&limit=10"
        val request = Request.Builder().url(url).build()

        val results = mutableListOf<SearchResult>()
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext results
                val body = response.body?.string() ?: return@withContext results

                val root = JSONObject(body)
                val summary = root.optJSONArray("results") ?: return@withContext results

                for (i in 0 until summary.length()) {
                    val item = summary.getJSONObject(i)
                    val addressObj = item.optJSONObject("address")
                    val freeformAddress = addressObj?.optString("freeformAddress") ?: ""
                    val poiName = item.optJSONObject("poi")?.optString("name") ?: freeformAddress
                    val position = item.getJSONObject("position")
                    val resLat = position.getDouble("lat")
                    val resLon = position.getDouble("lon")

                    val distMiles = calculateDistanceMiles(currentLat, currentLon, resLat, resLon)

                    results.add(SearchResult(poiName, freeformAddress, resLat, resLon, distMiles))
                }
            }
        } catch (e: Exception) {
            Log.e("TomTomSearch", "Error searching places", e)
        }

        // Sort results so the closest store is always #1
        results.sortedBy { it.distanceMiles }
    }

    private fun calculateDistanceMiles(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 3958.8 // Earth radius in miles
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
                Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
                Math.sin(dLon / 2) * Math.sin(dLon / 2)
        val c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
        return r * c
    }
}
