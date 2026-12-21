package com.example.razornav.routing

import android.location.Location
import com.example.razornav.map.WeatherEffectView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URL

class WeatherProvider(
    private val minIntervalMs: Long = 600_000L,
    private val minDistanceMeters: Double = 3_000.0,
    var debugOverride: WeatherEffectView.Condition? = null
) {
    private var lastLookupPoint: GeoPoint? = null
    private var lastLookupTimeMs: Long = 0L
    private var lastCondition: WeatherEffectView.Condition? = null

    suspend fun fetchIfNeeded(point: GeoPoint): WeatherEffectView.Condition? {
        debugOverride?.let { return it }

        val now = System.currentTimeMillis()
        val prevPt = lastLookupPoint
        val movedMeters = if (prevPt != null) {
            val a = Location("").apply {
                latitude = prevPt.latitude
                longitude = prevPt.longitude
            }
            val b = Location("").apply {
                latitude = point.latitude
                longitude = point.longitude
            }
            a.distanceTo(b).toDouble()
        } else {
            Double.MAX_VALUE
        }

        if (lastCondition != null && now - lastLookupTimeMs < minIntervalMs && movedMeters < minDistanceMeters) {
            return lastCondition
        }

        val fetched = withContext(Dispatchers.IO) {
            fetchCurrentCondition(point.latitude, point.longitude)
        } ?: return lastCondition

        lastLookupTimeMs = now
        lastLookupPoint = point
        lastCondition = fetched
        return fetched
    }

    private fun fetchCurrentCondition(lat: Double, lon: Double): WeatherEffectView.Condition? {
        return try {
            val url = URL(
                "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=weather_code"
            )
            val jsonText = url.openStream().bufferedReader().use { it.readText() }
            val current = JSONObject(jsonText).optJSONObject("current") ?: return null
            val code = current.optInt("weather_code", -1)
            if (code < 0) null else mapWmoCodeToCondition(code)
        } catch (_: Exception) {
            null
        }
    }

    private fun mapWmoCodeToCondition(code: Int): WeatherEffectView.Condition {
        return when (code) {
            45, 48 -> WeatherEffectView.Condition.FOG
            51, 53, 55, 56, 57,
            61, 63, 65, 66, 67,
            80, 81, 82 -> WeatherEffectView.Condition.RAIN
            71, 73, 75, 77,
            85, 86 -> WeatherEffectView.Condition.SNOW
            95 -> WeatherEffectView.Condition.THUNDERSTORM
            96, 99 -> WeatherEffectView.Condition.HAIL
            else -> WeatherEffectView.Condition.CLEAR
        }
    }
}