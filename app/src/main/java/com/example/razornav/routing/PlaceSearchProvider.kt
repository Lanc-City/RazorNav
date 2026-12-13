package com.example.razornav.routing

import android.location.Location
import java.util.Locale
import kotlin.math.roundToInt

data class PlaceCandidate(
    val id: String,
    val title: String,
    val subtitle: String,
    val location: GeoPoint
) {
    fun distanceMetersTo(near: GeoPoint): Float {
        val origin = Location("").apply {
            latitude = near.latitude
            longitude = near.longitude
        }
        val target = Location("").apply {
            latitude = location.latitude
            longitude = location.longitude
        }
        return origin.distanceTo(target)
    }

    fun formattedDistanceFrom(near: GeoPoint): String {
        val meters = distanceMetersTo(near)
        val miles = meters / 1609.344f
        return if (miles < 0.1f) {
            val feet = (meters * 3.28084f).roundToInt()
            "$feet ft"
        } else {
            String.format(Locale.US, "%.1f mi", miles)
        }
    }
}

fun Iterable<PlaceCandidate>.sortByProximity(near: GeoPoint): List<PlaceCandidate> =
    sortedBy { candidate -> candidate.distanceMetersTo(near) }

fun Iterable<PlaceCandidate>.deduplicatePlaces(near: GeoPoint): List<PlaceCandidate> =
    distinctBy { candidate ->
        val latBucket = (candidate.location.latitude * 1000).toInt()
        val lonBucket = (candidate.location.longitude * 1000).toInt()
        "${candidate.title.trim().lowercase()}|${candidate.subtitle.trim().lowercase()}|$latBucket,$lonBucket"
    }

interface PlaceSearchProvider {
    suspend fun searchPlaces(query: String, near: GeoPoint): Result<List<PlaceCandidate>>
}