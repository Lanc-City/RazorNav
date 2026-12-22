package com.example.razornav.map

import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.WazeAlertCategory
import com.example.razornav.routing.WazeLiveAlert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WazeAlertOverlayTest {

    private fun alert(
        id: String,
        category: WazeAlertCategory,
        confidence: Int? = null,
        reliability: Int? = null
    ): WazeLiveAlert = WazeLiveAlert(
        id = id,
        category = category,
        type = category.name,
        location = GeoPoint(40.0, -76.3),
        confidence = confidence,
        reliability = reliability
    )

    @Test
    fun highPriorityAlerts_stayVisibleAtCityWideZoom() {
        val alerts = listOf(
            alert("police", WazeAlertCategory.POLICE),
            alert("crash", WazeAlertCategory.CRASH),
            alert("closure", WazeAlertCategory.CLOSURE),
            alert("roadworks", WazeAlertCategory.ROADWORKS),
            alert("weather", WazeAlertCategory.WEATHER)
        )
        val visible = WazeAlertOverlay.visibleAlerts(alerts, zoom = 9.0)
        assertEquals(alerts.map { it.id }, visible.map { it.id })
    }

    @Test
    fun lowConfidenceHazards_areFilteredWhenZoomedOut() {
        val low = alert("hazard_low", WazeAlertCategory.HAZARD, confidence = 0, reliability = 5)
        val unknown = alert("hazard_unknown", WazeAlertCategory.HAZARD)
        val strongConfidence = alert(
            "hazard_confident",
            WazeAlertCategory.HAZARD,
            confidence = 1
        )
        val strongReliability = alert(
            "hazard_reliable",
            WazeAlertCategory.HAZARD,
            reliability = 6
        )
        val alerts = listOf(low, unknown, strongConfidence, strongReliability)

        val cityWide = WazeAlertOverlay.visibleAlerts(alerts, zoom = 11.0)
        assertEquals(
            listOf("hazard_confident", "hazard_reliable"),
            cityWide.map { it.id }
        )

        val close = WazeAlertOverlay.visibleAlerts(alerts, zoom = 13.5)
        assertEquals(alerts.size, close.size)
    }

    @Test
    fun hazardPins_doNotAllowOverlapWhilePoliceCrashClosureDo() {
        assertFalse(WazeAlertOverlay.allowsIconOverlap(WazeAlertCategory.HAZARD))
        assertTrue(WazeAlertOverlay.allowsIconOverlap(WazeAlertCategory.POLICE))
        assertTrue(WazeAlertOverlay.allowsIconOverlap(WazeAlertCategory.CRASH))
        assertTrue(WazeAlertOverlay.allowsIconOverlap(WazeAlertCategory.CLOSURE))
        assertTrue(WazeAlertOverlay.isHighPriority(WazeAlertCategory.POLICE))
        assertTrue(WazeAlertOverlay.isHighPriority(WazeAlertCategory.CRASH))
        assertTrue(WazeAlertOverlay.isHighPriority(WazeAlertCategory.CLOSURE))
    }

    @Test
    fun buildAlertFeatures_keepsHighPriorityAndFiltersWeakHazardsWhenZoomedOut() {
        val alerts = listOf(
            alert("police", WazeAlertCategory.POLICE, confidence = 0, reliability = 0),
            alert("crash", WazeAlertCategory.CRASH),
            alert("closure", WazeAlertCategory.CLOSURE),
            alert("hazard_low", WazeAlertCategory.HAZARD, confidence = 0, reliability = 2)
        )
        val features = WazeAlertOverlay.buildAlertFeatures(alerts, zoom = 10.0)
        assertEquals(listOf("police", "crash", "closure"), features.map { it.getStringProperty("id") })

        val all = WazeAlertOverlay.buildAlertFeatures(alerts)
        assertEquals(4, all.size)
        val hazard = all.first { it.getStringProperty("id") == "hazard_low" }
        assertEquals(0.0, hazard.getNumberProperty("confidence")?.toDouble() ?: -1.0, 0.0)
        assertEquals(2.0, hazard.getNumberProperty("reliability")?.toDouble() ?: -1.0, 0.0)
    }
}
