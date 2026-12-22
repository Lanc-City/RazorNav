package com.example.razornav.map

import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.WazeTrafficJam
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WazeTrafficOverlayTest {

    private fun jam(level: Int): WazeTrafficJam = WazeTrafficJam(
        id = "jam_$level",
        level = level,
        points = listOf(GeoPoint(40.0, -76.3), GeoPoint(40.001, -76.3))
    )

    @Test
    fun trafficFeatures_carryExpectedHexColorForEveryLevel() {
        val features = WazeTrafficOverlay.buildTrafficFeatures(
            listOf(jam(1), jam(2), jam(3), jam(4), jam(5))
        )
        assertEquals(5, features.size)
        val colors = features.map { it.getStringProperty(WazeTrafficOverlay.PROP_COLOR) }
        assertEquals(
            listOf("#F59E0B", "#F59E0B", "#F97316", "#DC2626", "#DC2626"),
            colors
        )
        assertTrue(colors.none { it.equals("#000000", ignoreCase = true) })
    }

    @Test
    fun trafficFeatures_skipNonPositiveLevelsAndShortLines() {
        val short = WazeTrafficJam(
            id = "short",
            level = 4,
            points = listOf(GeoPoint(40.0, -76.3))
        )
        val features = WazeTrafficOverlay.buildTrafficFeatures(
            listOf(jam(0), jam(-1), jam(1), short)
        )
        assertEquals(1, features.size)
        assertEquals("#F59E0B", features[0].getStringProperty(WazeTrafficOverlay.PROP_COLOR))
        assertNull(WazeTrafficOverlay.colorHexForLevel(0))
    }

    @Test
    fun colorHexForLevel_matchesRouteTrafficPalette() {
        assertEquals(RouteTrafficColors.AMBER_HEX, WazeTrafficOverlay.colorHexForLevel(1))
        assertEquals(RouteTrafficColors.AMBER_HEX, WazeTrafficOverlay.colorHexForLevel(2))
        assertEquals(RouteTrafficColors.ORANGE_HEX, WazeTrafficOverlay.colorHexForLevel(3))
        assertEquals(RouteTrafficColors.RED_HEX, WazeTrafficOverlay.colorHexForLevel(4))
        assertEquals(RouteTrafficColors.RED_HEX, WazeTrafficOverlay.colorHexForLevel(5))
    }
}
