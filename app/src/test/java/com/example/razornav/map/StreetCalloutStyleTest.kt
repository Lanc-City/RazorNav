package com.example.razornav.map

import com.example.razornav.routing.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreetCalloutStyleTest {

    @Test
    fun calloutBox_usesBlackRoundedRectWhiteTextAndBlueHalo() {
        assertEquals("#0B0B0D", StreetCalloutStyle.FILL_COLOR_HEX)
        assertEquals("#FFFFFF", StreetCalloutStyle.TEXT_COLOR_HEX)
        assertEquals("#3B82F6", StreetCalloutStyle.HALO_COLOR_HEX)
        assertTrue(StreetCalloutStyle.HALO_WIDTH in 1.8f..2.2f)
        assertEquals(0.2f, StreetCalloutStyle.HALO_BLUR, 1e-6f)
        assertTrue(StreetCalloutStyle.CORNER_RADIUS in 8f..10f)
    }

    @Test
    fun calloutBox_usesSymmetricCenteredPaddingAndAnchors() {
        val padding = StreetCalloutStyle.iconTextFitPadding()
        assertEquals(4, padding.size)
        assertEquals(padding[0], padding[2], 1e-6f)
        assertEquals(padding[1], padding[3], 1e-6f)
        assertEquals(6f, padding[0], 1e-6f)
        assertEquals(12f, padding[1], 1e-6f)
        assertEquals("center", StreetCalloutStyle.TEXT_ANCHOR)
        assertEquals("center", StreetCalloutStyle.TEXT_JUSTIFY)
        assertEquals("center", StreetCalloutStyle.ICON_ANCHOR)
        val iconOffset = StreetCalloutStyle.iconOffset()
        val textOffset = StreetCalloutStyle.textOffset()
        assertEquals(2, iconOffset.size)
        assertEquals(2, textOffset.size)
        assertEquals(0f, iconOffset[0], 1e-6f)
        assertEquals(0f, iconOffset[1], 1e-6f)
        assertEquals(0f, textOffset[0], 1e-6f)
        assertEquals(0f, textOffset[1], 1e-6f)
        val route = listOf(
            GeoPoint(40.0, -76.0),
            GeoPoint(40.001, -76.0)
        )
        val shifted = StreetCalloutText.offsetBeyondTurn(route, route[0], 22.0)
        assertTrue(shifted.latitude > route[0].latitude + 0.0001)
    }

    @Test
    fun abbreviateStreetName_shortensDirectionsAndSuffixes() {
        assertEquals(
            "S Richland Ave",
            StreetCalloutText.abbreviateStreetName("South Richland Avenue")
        )
        assertEquals(
            "W College Ave",
            StreetCalloutText.abbreviateStreetName("West College Avenue")
        )
        assertEquals(
            "NE Market St",
            StreetCalloutText.abbreviateStreetName("Northeast Market Street")
        )
        assertEquals(
            "S Richland Ave.",
            StreetCalloutText.abbreviateStreetName("South Richland Avenue.")
        )
        assertEquals(
            "N Main St",
            StreetCalloutText.abbreviateStreetName("North Main Street")
        )
        assertNull(StreetCalloutText.abbreviateStreetName(null))
        assertNull(StreetCalloutText.abbreviateStreetName("   "))
    }

    @Test
    fun upcomingTurn_hidesWhenNoTurnIsAhead() {
        val route = listOf(
            GeoPoint(40.0, -76.0),
            GeoPoint(40.0, -75.999),
            GeoPoint(40.001, -75.999)
        )
        assertNull(StreetCalloutText.upcomingTurn(emptyList(), route, route.first()))
    }
}
