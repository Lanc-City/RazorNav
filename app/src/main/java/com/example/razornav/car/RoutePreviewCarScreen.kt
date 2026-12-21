package com.example.razornav.car

import android.text.SpannableString
import android.text.Spanned
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Distance
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.DurationSpan
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.RoutePreviewNavigationTemplate
import com.example.razornav.map.CarMapEngine
import com.example.razornav.routing.GeoPoint
import java.time.Duration
import java.util.Locale
import kotlin.math.roundToInt

data class PreviewRouteOption(
    val title: String,
    val etaText: String,
    val distanceText: String,
    val waypoints: List<GeoPoint>,
    val durationSeconds: Long? = null,
    val distanceMeters: Double? = null
)

@Suppress("DEPRECATION")
class RoutePreviewCarScreen(
    carContext: CarContext,
    private val destinationTitle: String,
    private val routes: List<PreviewRouteOption>,
    private val mapEngine: CarMapEngine,
    private val onStartNavigation: (selectedRoute: PreviewRouteOption) -> Unit
) : Screen(carContext) {

    private var selectedIndex: Int = 0

    init {
        if (routes.isNotEmpty()) {
            previewRoute(0)
        }
    }

    private fun previewRoute(index: Int) {
        val route = routes.getOrNull(index) ?: return
        selectedIndex = index
        mapEngine.setRoute(route.waypoints)
        mapEngine.fitBounds(route.waypoints)
    }

    private fun parseMinutesFromEtaText(etaText: String): Long {
        val match = Regex("""(\d+)""").find(etaText)
        return match?.value?.toLongOrNull()?.coerceAtLeast(1L) ?: 1L
    }

    private fun buildRouteRowText(route: PreviewRouteOption): CharSequence {
        val duration: Duration = if (route.durationSeconds != null && route.durationSeconds > 0L) {
            Duration.ofSeconds(route.durationSeconds.coerceAtLeast(60L))
        } else {
            Duration.ofMinutes(parseMinutesFromEtaText(route.etaText))
        }

        val (distance, usedFeet) = if (route.distanceMeters != null && route.distanceMeters > 0.0) {
            val miles = route.distanceMeters / 1609.344
            if (miles < 0.1) {
                val feet = (route.distanceMeters * 3.28084).roundToInt().coerceAtLeast(10).toDouble()
                Distance.create(feet, Distance.UNIT_FEET) to true
            } else {
                val roundedMiles = ((miles * 10.0).roundToInt() / 10.0).coerceAtLeast(0.1)
                Distance.create(roundedMiles, Distance.UNIT_MILES) to false
            }
        } else {
            val feetMatch = Regex("""(\d+(?:\.\d+)?)\s*ft""", RegexOption.IGNORE_CASE).find(route.distanceText)
            val metersMatch = Regex("""(\d+(?:\.\d+)?)\s*m\b""", RegexOption.IGNORE_CASE).find(route.distanceText)
            val milesMatch = Regex("""(\d+(?:\.\d+)?)\s*mi""", RegexOption.IGNORE_CASE).find(route.distanceText)
            when {
                feetMatch != null -> {
                    val ft = (feetMatch.groupValues[1].toDoubleOrNull() ?: 100.0).coerceAtLeast(10.0)
                    Distance.create(ft, Distance.UNIT_FEET) to true
                }
                metersMatch != null -> {
                    val m = metersMatch.groupValues[1].toDoubleOrNull() ?: 100.0
                    val ft = (m * 3.28084).roundToInt().coerceAtLeast(10).toDouble()
                    Distance.create(ft, Distance.UNIT_FEET) to true
                }
                milesMatch != null -> {
                    val mi = (milesMatch.groupValues[1].toDoubleOrNull() ?: 0.5).coerceAtLeast(0.1)
                    Distance.create(mi, Distance.UNIT_MILES) to false
                }
                else -> Distance.create(0.5, Distance.UNIT_MILES) to false
            }
        }

        val etaPart = route.etaText.trim().ifBlank { "${duration.toMinutes().coerceAtLeast(1L)} min" }
        val distPart = route.distanceText.trim().ifBlank {
            if (usedFeet) {
                "${distance.displayDistance.roundToInt()} ft"
            } else {
                String.format(Locale.US, "%.1f mi", distance.displayDistance)
            }
        }

        val combined = "$etaPart · $distPart"
        val spannable = SpannableString(combined)

        spannable.setSpan(
            DurationSpan.create(duration),
            0,
            etaPart.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )

        val distStart = combined.lastIndexOf(distPart)
        if (distStart >= 0) {
            spannable.setSpan(
                DistanceSpan.create(distance),
                distStart,
                distStart + distPart.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }

        return spannable
    }

    override fun onGetTemplate(): Template {
        val itemListBuilder = ItemList.Builder()
            .setSelectedIndex(selectedIndex)
            .setOnSelectedListener { index ->
                previewRoute(index)
                invalidate()
            }

        for (route in routes) {
            itemListBuilder.addItem(
                Row.Builder()
                    .setTitle(route.title)
                    .addText(buildRouteRowText(route))
                    .build()
            )
        }

        val navigateAction = Action.Builder()
            .setTitle("Go")
            .setOnClickListener {
                val chosen = routes.getOrNull(selectedIndex) ?: return@setOnClickListener
                onStartNavigation(chosen)
            }
            .build()

        return RoutePreviewNavigationTemplate.Builder()
            .setTitle(destinationTitle)
            .setHeaderAction(Action.BACK)
            .setItemList(itemListBuilder.build())
            .setNavigateAction(navigateAction)
            .build()
    }
}