package com.example.razornav.phone

import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.PlaceCandidate
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * One-shot Overpass POI lookup for explicit phone map taps and long presses.
 * It is never polled during guidance. Results are cached in memory by rounded
 * tap coordinates for the last 30 locations.
 */
class NearbyPlaceLookup(
    private val reverseGeocoder: PhoneReverseGeocoder = PhoneReverseGeocoder(),
    private val endpoint: String = "https://overpass-api.de/api/interpreter"
) {
    data class Result(
        val candidate: PlaceCandidate,
        val category: String?,
        val metadata: Map<String, String>
    )

    private data class Feature(
        val type: String,
        val id: String,
        val tags: JSONObject,
        val distanceMeters: Double
    )

    private val cache = object : LinkedHashMap<String, Result?>(32, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, Result?>?
        ): Boolean = size > 30
    }
    private val cacheLock = Any()

    suspend fun lookup(point: GeoPoint): Result? {
        val key = String.format(Locale.US, "%.5f,%.5f", point.latitude, point.longitude)
        synchronized(cacheLock) {
            if (cache.containsKey(key)) return cache[key]
        }
        val result = withContext(Dispatchers.IO) { performLookup(point) }
        synchronized(cacheLock) {
            cache[key] = result
        }
        return result
    }

    private suspend fun performLookup(point: GeoPoint): Result? {
        val feature = fetchClosestFeature(point) ?: return null
        val tags = feature.tags
        val name = tags.optString("name").trim()
        if (name.isBlank()) return null
        val category = categoryFor(tags)
        var address = buildAddress(tags)
        if (!addressIsComplete(tags)) {
            val photonAddress = runCatching { reverseGeocoder.reverse(point) }
                .getOrNull()
                ?.subtitle
                ?.trim()
                .orEmpty()
            if (photonAddress.isNotBlank() && !looksLikeCoordinates(photonAddress, point)) {
                address = photonAddress
            }
        }
        val phone = firstTag(tags, "phone", "contact:phone")
            ?.split(';')
            ?.firstOrNull()
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        val website = normalizeWebsite(
            firstTag(tags, "website", "contact:website")
                ?.split(';')
                ?.firstOrNull()
                ?.trim()
                ?.takeIf { it.isNotBlank() }
        )
        val hours = firstTag(tags, "opening_hours")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        val metadata = LinkedHashMap<String, String>()
        metadata["Source"] = "From OpenStreetMap"
        phone?.let { metadata["Phone"] = it }
        website?.let { metadata["Website"] = it }
        hours?.let { metadata["Open hours"] = it }
        val candidate = PlaceCandidate(
            id = "osm_${feature.type}_${feature.id}",
            title = name,
            subtitle = address,
            location = point
        )
        return Result(
            candidate = candidate,
            category = category,
            metadata = metadata
        )
    }

    private fun fetchClosestFeature(point: GeoPoint): Feature? {
        val lat = String.format(Locale.US, "%.6f", point.latitude)
        val lon = String.format(Locale.US, "%.6f", point.longitude)
        val query = """
            [out:json][timeout:6];
            (
              nwr(around:45,$lat,$lon)["name"]["amenity"];
              nwr(around:45,$lat,$lon)["name"]["shop"];
              nwr(around:45,$lat,$lon)["name"]["office"];
              nwr(around:45,$lat,$lon)["name"]["craft"];
              nwr(around:45,$lat,$lon)["name"]["tourism"];
              nwr(around:45,$lat,$lon)["name"]["leisure"];
              nwr(around:45,$lat,$lon)["name"]["healthcare"];
            );
            out center tags 10;
        """.trimIndent()
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "RazorNav/0.1")
            connectTimeout = 4000
            readTimeout = 6000
        }
        return try {
            val body = "data=" + URLEncoder.encode(query, "UTF-8")
            connection.outputStream.use { out ->
                out.write(body.toByteArray(Charsets.UTF_8))
            }
            val code = connection.responseCode
            if (code !in 200..299) return null
            val response = connection.inputStream.bufferedReader().use { it.readText() }
            val elements = JSONObject(response).optJSONArray("elements") ?: return null
            var best: Feature? = null
            var bestScore = Double.MAX_VALUE
            for (i in 0 until elements.length()) {
                val element = elements.optJSONObject(i) ?: continue
                val tags = element.optJSONObject("tags") ?: continue
                if (tags.optString("name").isBlank()) continue
                if (categoryFor(tags) == null) continue
                val latValue = when {
                    element.has("lat") && !element.isNull("lat") -> element.optDouble("lat", Double.NaN)
                    else -> element.optJSONObject("center")?.optDouble("lat", Double.NaN) ?: Double.NaN
                }
                val lonValue = when {
                    element.has("lon") && !element.isNull("lon") -> element.optDouble("lon", Double.NaN)
                    else -> element.optJSONObject("center")?.optDouble("lon", Double.NaN) ?: Double.NaN
                }
                if (latValue.isNaN() || lonValue.isNaN()) continue
                val distance = distanceMeters(
                    point.latitude,
                    point.longitude,
                    latValue,
                    lonValue
                )
                val elementType = element.optString("type")
                val isPolygon = elementType == "way" || elementType == "relation"
                val score = if (isPolygon) distance * 0.85 else distance
                if (score < bestScore) {
                    bestScore = score
                    best = Feature(
                        type = elementType,
                        id = element.optString("id"),
                        tags = tags,
                        distanceMeters = distance
                    )
                }
            }
            best
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }

    private fun categoryFor(tags: JSONObject): String? {
        for (key in CATEGORY_KEYS) {
            val value = tags.optString(key).trim()
            if (value.isNotBlank()) return formatCategory(value)
        }
        return null
    }

    private fun formatCategory(raw: String): String =
        raw.replace('_', ' ')
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
            .joinToString(" ") { word ->
                word.replaceFirstChar { ch ->
                    if (ch.isLowerCase()) ch.titlecase(Locale.US) else ch.toString()
                }
            }

    private fun firstTag(tags: JSONObject, vararg keys: String): String? {
        for (key in keys) {
            val value = tags.optString(key).trim()
            if (value.isNotBlank()) return value
        }
        return null
    }

    private fun buildAddress(tags: JSONObject): String {
        val houseNumber = firstTag(tags, "addr:housenumber")
        val street = firstTag(tags, "addr:street")
        val city = firstTag(tags, "addr:city")
        val state = firstTag(tags, "addr:state")
        val postcode = firstTag(tags, "addr:postcode")
        val streetLine = listOfNotNull(houseNumber, street)
            .joinToString(" ")
            .trim()
        val stateZip = listOfNotNull(state, postcode)
            .joinToString(" ")
            .trim()
        val locality = listOfNotNull(
            city,
            stateZip.takeIf { it.isNotBlank() }
        ).joinToString(", ")
        return listOfNotNull(
            streetLine.takeIf { it.isNotBlank() },
            locality.takeIf { it.isNotBlank() }
        ).joinToString(", ")
    }

    private fun addressIsComplete(tags: JSONObject): Boolean {
        val street = firstTag(tags, "addr:street")
        val city = firstTag(tags, "addr:city")
        val postcode = firstTag(tags, "addr:postcode")
        return !street.isNullOrBlank() && (!city.isNullOrBlank() || !postcode.isNullOrBlank())
    }

    private fun normalizeWebsite(raw: String?): String? {
        val clean = raw?.trim().orEmpty()
        if (clean.isBlank()) return null
        return if (clean.startsWith("http://", ignoreCase = true) ||
            clean.startsWith("https://", ignoreCase = true)
        ) {
            clean
        } else {
            "https://$clean"
        }
    }

    private fun looksLikeCoordinates(text: String, point: GeoPoint): Boolean {
        val coords = PhoneUi.formatCoords(point.latitude, point.longitude)
        if (text.equals(coords, ignoreCase = true)) return true
        return Regex("""^\s*-?\d+(?:\.\d+)?\s*,\s*-?\d+(?:\.\d+)?\s*$""").matches(text)
    }

    private fun distanceMeters(
        lat1: Double,
        lon1: Double,
        lat2: Double,
        lon2: Double
    ): Double {
        val earthRadius = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
            Math.sin(dLon / 2) * Math.sin(dLon / 2)
        val c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
        return earthRadius * c
    }

    companion object {
        private val CATEGORY_KEYS = listOf(
            "amenity",
            "shop",
            "office",
            "craft",
            "tourism",
            "leisure",
            "healthcare"
        )
    }
}
