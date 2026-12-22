package com.example.razornav.map

import org.junit.Assert.assertEquals
import org.junit.Test

class TrustedHeadingTrackerTest {

    @Test
    fun stationaryAndCreepingFixesWithFlippedBearingsKeepLastTrustedHeading() {
        val tracker = TrustedHeadingTracker(90.0)
        tracker.seed(90.0)

        assertEquals(
            90.0,
            tracker.resolveHeading(0.0f, 270f, 90.0),
            1e-6
        )
        assertEquals(90.0, tracker.lastTrustedHeadingDeg, 1e-6)

        assertEquals(
            90.0,
            tracker.resolveHeading(0.8f, 270f, 90.0),
            1e-6
        )
        assertEquals(90.0, tracker.lastTrustedHeadingDeg, 1e-6)
        assertEquals(90.0, tracker.headingForSpeed(0.8f, 270.0), 1e-6)
    }

    @Test
    fun movingFixesAtOrAboveThresholdUpdateTrustedHeading() {
        val tracker = TrustedHeadingTracker(45.0)
        tracker.seed(45.0)

        assertEquals(
            135.0,
            tracker.resolveHeading(
                TrustedHeadingTracker.MIN_TRUSTED_HEADING_SPEED_MPS,
                135f,
                45.0
            ),
            1e-6
        )
        assertEquals(135.0, tracker.lastTrustedHeadingDeg, 1e-6)

        assertEquals(200.0, tracker.resolveHeading(5.0f, 200f, 135.0), 1e-6)
        assertEquals(200.0, tracker.lastTrustedHeadingDeg, 1e-6)

        // Stationary flipped bearing still uses the latest moving heading.
        assertEquals(200.0, tracker.resolveHeading(0.0f, 20f, 200.0), 1e-6)
    }

    @Test
    fun invalidBearingDoesNotUpdateTrustedHeading() {
        val tracker = TrustedHeadingTracker(120.0)
        tracker.seed(120.0)

        assertEquals(120.0, tracker.resolveHeading(5.0f, null, 120.0), 1e-6)
        assertEquals(120.0, tracker.resolveHeading(5.0f, Float.NaN, 120.0), 1e-6)
        assertEquals(120.0, tracker.resolveHeading(5.0f, -1f, 120.0), 1e-6)
        assertEquals(120.0, tracker.lastTrustedHeadingDeg, 1e-6)
    }
}
