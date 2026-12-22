package com.example.razornav.routing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeedLimitParsingTest {

    @Test
    fun parseSpeedMph_readsMphBareAndMetricMaxspeedTags() {
        assertEquals(25, SpeedLimitResolver.parseSpeedMph("25 mph"))
        assertEquals(40, SpeedLimitResolver.parseSpeedMph("40"))
        assertEquals(30, SpeedLimitResolver.parseSpeedMph("50 km/h"))
    }

    @Test
    fun parseSpeedMph_handlesUnitVariantsAndRejectsNonLimits() {
        assertEquals(35, SpeedLimitResolver.parseSpeedMph("35 mph"))
        assertEquals(30, SpeedLimitResolver.parseSpeedMph("50 kph"))
        assertEquals(30, SpeedLimitResolver.parseSpeedMph("50 kmh"))
        assertEquals(45, SpeedLimitResolver.parseSpeedMph("72 km/h"))
        assertEquals(25, SpeedLimitResolver.parseSpeedMph("25"))
        assertNull(SpeedLimitResolver.parseSpeedMph("25 mph @ (22:00-06:00)"))
        assertNull(SpeedLimitResolver.parseSpeedMph("none"))
        assertNull(SpeedLimitResolver.parseSpeedMph("signals"))
        assertNull(SpeedLimitResolver.parseSpeedMph(""))
        assertNull(SpeedLimitResolver.parseSpeedMph("fast"))
    }

    @Test
    fun speedCameraParser_matchesSharedResolver() {
        assertEquals(25, SpeedCamera.parseMaxSpeedMph("25 mph"))
        assertEquals(40, SpeedCamera.parseMaxSpeedMph("40"))
        assertEquals(30, SpeedCamera.parseMaxSpeedMph("50 km/h"))
        assertNull(SpeedCamera.parseMaxSpeedMph("n/a"))
    }

    @Test
    fun parseSpeedMph_assumeKmhConvertsBareNumbers() {
        assertEquals(30, SpeedLimitResolver.parseSpeedMph("50", assumeKmh = true))
    }
}
