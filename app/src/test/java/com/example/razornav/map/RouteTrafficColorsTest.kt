package com.example.razornav.map

import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.WazeTrafficJam
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteTrafficColorsTest {

    @Test
    fun levelColors_matchWazeTrafficPalette() {
        assertEquals("#F59E0B", RouteTrafficColors.levelColorHex(1))
        assertEquals("#F59E0B", RouteTrafficColors.levelColorHex(2))
        assertEquals("#F97316", RouteTrafficColors.levelColorHex(3))
        assertEquals("#DC2626", RouteTrafficColors.levelColorHex(4))
        assertEquals("#DC2626", RouteTrafficColors.levelColorHex(5))
        assertNull(RouteTrafficColors.levelColorHex(0))
        assertNull(RouteTrafficColors.levelColorHex(-1))
    }

    @Test
    fun segmentRoute_colorsMatchingJamSegmentsAndKeepsClearSegments() {
        val route = listOf(
            GeoPoint(0.0, 0.0000),
            GeoPoint(0.0, 0.0010),
            GeoPoint(0.0, 0.0020),
            GeoPoint(0.0, 0.0030)
        )
        val amberJam = WazeTrafficJam(
            id = "jam_amber",
            level = 2,
            points = listOf(GeoPoint(0.0, 0.0003), GeoPoint(0.0, 0.0007))
        )
        val redJam = WazeTrafficJam(
            id = "jam_red",
            level = 4,
            points = listOf(GeoPoint(0.0, 0.0013), GeoPoint(0.0, 0.0017))
        )
        // A lighter overlap on the amber segment must not lower its level.
        val lightJam = WazeTrafficJam(
            id = "jam_light",
            level = 1,
            points = listOf(GeoPoint(0.0, 0.0004), GeoPoint(0.0, 0.0006))
        )

        val segments = RouteTrafficColors.segmentRoute(route, listOf(amberJam, redJam, lightJam))
        assertEquals(3, segments.size)

        assertEquals(2, segments[0].level)
        assertEquals("#F59E0B", segments[0].colorHex)
        assertEquals(2, segments[0].points.size)

        assertEquals(4, segments[1].level)
        assertEquals("#DC2626", segments[1].colorHex)
        assertEquals(2, segments[1].points.size)

        assertEquals(0, segments[2].level)
        assertNull(segments[2].colorHex)
        assertEquals(2, segments[2].points.size)
    }

    @Test
    fun segmentRoute_splitsAdjacentSegmentsWithDifferentLevels() {
        val route = listOf(
            GeoPoint(0.0, 0.0000),
            GeoPoint(0.0, 0.0010),
            GeoPoint(0.0, 0.0020)
        )
        val orangeJam = WazeTrafficJam(
            id = "jam_orange",
            level = 3,
            points = listOf(GeoPoint(0.0, 0.0003), GeoPoint(0.0, 0.0007))
        )
        val segments = RouteTrafficColors.segmentRoute(route, listOf(orangeJam))
        assertEquals(2, segments.size)
        assertEquals(3, segments[0].level)
        assertEquals("#F97316", segments[0].colorHex)
        assertEquals(0, segments[1].level)
    }

    @Test
    fun segmentRoute_keepsWholeRouteClearWithNoJamsOrShortRoute() {
        val route = listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, 0.001))
        val clear = RouteTrafficColors.segmentRoute(route, emptyList())
        assertEquals(1, clear.size)
        assertEquals(0, clear[0].level)
        assertTrue(RouteTrafficColors.segmentRoute(emptyList(), emptyList()).isEmpty())
        assertTrue(RouteTrafficColors.segmentRoute(listOf(GeoPoint(0.0, 0.0)), emptyList()).isEmpty())
    }
}
