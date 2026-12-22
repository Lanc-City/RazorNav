package com.example.razornav.map

import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.RouteStep
import kotlin.math.log2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DrivingCameraConfigTest {

    @Test
    fun activeView_matchesKiteFreeTurnRoundaboutAndSpeedCurves() {
        val normal = DrivingCameraConfig.view(10.0, null, null, driving = true)
        assertEquals(600.0, normal.acrossMeters, 1e-6)
        assertEquals(50.0, normal.pitchDegrees, 1e-6)

        // Close share 0.26 and 3D pitch.
        val applied = DrivingCameraConfig.applying(
            normal,
            DrivingMapZoom.NORMAL,
            DrivingMapLook.TILTED
        )
        assertEquals(156.0, applied.acrossMeters, 1e-6)
        assertEquals(50.0, applied.pitchDegrees, 1e-6)

        // In the last 300 m before a turn the map closes in and flattens to 35 deg.
        val closeTurn = DrivingCameraConfig.view(10.0, 60.0, DrivingManeuverType.TURN, driving = true)
        assertEquals(330.0, closeTurn.acrossMeters, 1e-6)
        assertEquals(35.0, closeTurn.pitchDegrees, 1e-6)
        val midTurn = DrivingCameraConfig.view(10.0, 180.0, DrivingManeuverType.TURN, driving = true)
        assertEquals(465.0, midTurn.acrossMeters, 1e-6)
        assertEquals(42.5, midTurn.pitchDegrees, 1e-6)

        // A long way to the next turn pulls back and tilts a little more.
        val far = DrivingCameraConfig.view(10.0, 1400.0, DrivingManeuverType.TURN, driving = true)
        assertEquals(750.0, far.acrossMeters, 1e-6)
        assertEquals(55.0, far.pitchDegrees, 1e-6)

        // Roundabout close by caps across at 380 m.
        val roundabout = DrivingCameraConfig.view(20.0, 100.0, DrivingManeuverType.ROUNDABOUT, driving = true)
        assertEquals(380.0, roundabout.acrossMeters, 1e-6)

        // Faster speed keeps the view further out.
        val slow = DrivingCameraConfig.view(0.0, null, null, driving = true)
        val fast = DrivingCameraConfig.view(30.0, null, null, driving = true)
        assertEquals(450.0, slow.acrossMeters, 1e-6)
        assertEquals(1200.0, fast.acrossMeters, 1e-6)
    }

    @Test
    fun zoomForAndActiveFreeDriveTargets_matchKiteFormula() {
        val lat = 40.0379
        val expected = log2(
            40_075_016.686 * kotlin.math.cos(lat * kotlin.math.PI / 180.0) * 400.0 /
                (512.0 * 156.0)
        )
        assertEquals(expected, DrivingCameraConfig.zoomFor(156.0, lat, 400f), 1e-9)

        val active = DrivingCameraConfig.activeTargets(
            speedMps = 10.0,
            toNextMeters = null,
            next = DrivingManeuverType.STRAIGHT,
            latitude = lat
        )
        assertEquals(expected + 0.35, active.zoom, 1e-9)
        assertEquals(50.0, active.tilt, 1e-6)

        // Free drive: max(240 m, trip across * 1.3), with pitch 50 on 3D.
        val stopped = DrivingCameraConfig.freeDriveTargets(0.0, lat)
        assertEquals(DrivingCameraConfig.zoomFor(240.0, lat) + 0.35, stopped.zoom, 1e-9)
        assertEquals(50.0, stopped.tilt, 1e-6)

        val fast = DrivingCameraConfig.freeDriveTargets(31.2928, lat)
        val expectedAcross = (300.0 + 31.2928 * 30.0).coerceAtMost(1400.0) * 0.26 * 1.3
        assertEquals(
            DrivingCameraConfig.zoomFor(expectedAcross, lat) + 0.35,
            fast.zoom,
            1e-9
        )
        assertTrue("faster free drive stays further out", fast.zoom < stopped.zoom)

        // 2D look keeps the same zoom shape but pitches to 0.
        val flat = DrivingCameraConfig.activeTargets(
            speedMps = 10.0,
            toNextMeters = null,
            next = DrivingManeuverType.STRAIGHT,
            latitude = lat,
            look = DrivingMapLook.FLAT
        )
        assertEquals(0.0, flat.tilt, 1e-6)
        assertEquals(active.zoom, flat.zoom, 1e-9)

        // Wider zoom preset scales the view out.
        val wider = DrivingCameraConfig.activeTargets(
            speedMps = 10.0,
            toNextMeters = null,
            next = DrivingManeuverType.STRAIGHT,
            latitude = lat,
            zoom = DrivingMapZoom.WIDER
        )
        assertEquals(
            DrivingCameraConfig.zoomFor(156.0 * 1.4, lat) + 0.35,
            wider.zoom,
            1e-9
        )
    }

    @Test
    fun padding_matchesPhone70PercentAndCar45PercentWithInsets() {
        // 1080 x 2400 px at density 3 = 360 x 800 dp.
        val phone = DrivingCameraConfig.followingPadding(
            surfaceWidthPx = 1080,
            surfaceHeightPx = 2400,
            safeLeftPx = 0,
            safeTopPx = 0,
            safeRightPx = 0,
            safeBottomPx = 0,
            isPhone = true,
            density = 3f,
            following = true
        )
        assertEquals(0, phone.left)
        assertEquals((800.0 * 0.7 * 3.0).toInt(), phone.top)
        assertEquals((170.0 * 3.0).toInt(), phone.bottom)
        assertEquals(0, phone.right)

        // Short phone screen (400 dp tall): leave 270 dp for the map.
        val shortPhone = DrivingCameraConfig.followingPadding(
            surfaceWidthPx = 1080,
            surfaceHeightPx = 1200,
            safeLeftPx = 0,
            safeTopPx = 0,
            safeRightPx = 0,
            safeBottomPx = 0,
            isPhone = true,
            density = 3f
        )
        assertEquals(((400.0 - 170.0 - 100.0) * 3.0).toInt(), shortPhone.top)

        // Android Auto: 45% of the clear height plus 24 dp bottom inset.
        val car = DrivingCameraConfig.followingPadding(
            surfaceWidthPx = 1920,
            surfaceHeightPx = 1080,
            safeLeftPx = 100,
            safeTopPx = 40,
            safeRightPx = 100,
            safeBottomPx = 20,
            isPhone = false,
            density = 2f,
            following = true
        )
        val clearH = 1080 - 40 - 20
        assertEquals(100, car.left)
        assertEquals((40 + clearH * 0.45).toInt(), car.top)
        assertEquals(100, car.right)
        assertEquals((20 + 24 * 2).toInt(), car.bottom)

        // Not following (preview or manual pan): only safe insets.
        val overview = DrivingCameraConfig.followingPadding(
            surfaceWidthPx = 1920,
            surfaceHeightPx = 1080,
            safeLeftPx = 100,
            safeTopPx = 40,
            safeRightPx = 100,
            safeBottomPx = 20,
            isPhone = false,
            density = 2f,
            following = false
        )
        assertEquals(ViewportPadding(100, 40, 100, 20), overview)
    }

    @Test
    fun previewCamera_fitsBoundsAndCapsZoomAt17Point5() {
        val wide = DrivingCameraConfig.previewCamera(
            south = 40.0,
            west = -76.4,
            north = 40.2,
            east = -76.2,
            viewportWidthPx = 1080,
            viewportHeightPx = 2000
        )
        assertNotNull(wide)
        wide!!
        assertTrue(wide.zoom in DrivingCameraConfig.MIN_ZOOM..17.5)
        assertTrue(wide.latitude in 40.0..40.2)
        assertTrue(wide.longitude in -76.4..-76.2)

        val tiny = DrivingCameraConfig.previewCamera(
            south = 40.0,
            west = -76.3,
            north = 40.00001,
            east = -76.29999,
            viewportWidthPx = 1080,
            viewportHeightPx = 2000
        )!!
        assertEquals(DrivingCameraConfig.MAX_PREVIEW_ZOOM, tiny.zoom, 1e-9)

        assertTrue(
            "views with zero size return null",
            DrivingCameraConfig.previewCamera(40.0, -76.3, 40.1, -76.2, 0, 100) == null
        )
    }

    @Test
    fun mapDimensionToggle_flattens2DAndKeeps3DPitch() {
        val view = DrivingCameraConfig.view(10.0, null, null, driving = true)
        assertEquals(50.0, view.pitchDegrees, 1e-6)
        assertEquals(50.0, DrivingCameraConfig.pitchFor(view, DrivingMapDimension.THREE_D), 1e-6)
        assertEquals(0.0, DrivingCameraConfig.pitchFor(view, DrivingMapDimension.TWO_D), 1e-6)

        assertEquals("3D", DrivingMapDimension.THREE_D.label)
        assertEquals("2D", DrivingMapDimension.TWO_D.label)
        assertEquals(DrivingMapDimension.TWO_D, DrivingMapDimension.THREE_D.next)
        assertEquals(DrivingMapDimension.THREE_D, DrivingMapDimension.TWO_D.next)
        assertEquals(DrivingMapDimension.THREE_D, DrivingMapDimension.of(true))
        assertEquals(DrivingMapDimension.TWO_D, DrivingMapDimension.of(false))
        assertEquals(DrivingMapDimension.TWO_D, DrivingMapDimension.of("two_d"))

        val threeD = DrivingCameraConfig.applying(view, DrivingMapZoom.NORMAL, DrivingMapDimension.THREE_D)
        val twoD = DrivingCameraConfig.applying(view, DrivingMapZoom.NORMAL, DrivingMapDimension.TWO_D)
        assertEquals(50.0, threeD.pitchDegrees, 1e-6)
        assertEquals(0.0, twoD.pitchDegrees, 1e-6)
        assertEquals(threeD.acrossMeters, twoD.acrossMeters, 1e-6)

        val active3d = DrivingCameraConfig.activeTargets(
            speedMps = 10.0,
            toNextMeters = 100.0,
            next = DrivingManeuverType.TURN,
            latitude = 40.0,
            look = DrivingMapDimension.THREE_D.look
        )
        val active2d = DrivingCameraConfig.activeTargets(
            speedMps = 10.0,
            toNextMeters = 100.0,
            next = DrivingManeuverType.TURN,
            latitude = 40.0,
            look = DrivingMapDimension.TWO_D.look
        )
        assertTrue(active3d.tilt > 0.0)
        assertEquals(0.0, active2d.tilt, 1e-6)
        assertEquals(active3d.zoom, active2d.zoom, 1e-6)

        val free3d = DrivingCameraConfig.freeDriveTargets(
            speedMps = 15.0,
            latitude = 40.0,
            look = DrivingMapDimension.THREE_D.look
        )
        val free2d = DrivingCameraConfig.freeDriveTargets(
            speedMps = 15.0,
            latitude = 40.0,
            look = DrivingMapDimension.TWO_D.look
        )
        assertTrue(free3d.tilt > 0.0)
        assertEquals(0.0, free2d.tilt, 1e-6)

        // Parked at 0 MPH: 3D keeps the ~50° driving tilt, 2D is flat.
        val parked3d = DrivingCameraConfig.freeDriveTargets(
            speedMps = 0.0,
            latitude = 40.0,
            look = DrivingMapDimension.THREE_D.look
        )
        val parked2d = DrivingCameraConfig.freeDriveTargets(
            speedMps = 0.0,
            latitude = 40.0,
            look = DrivingMapDimension.TWO_D.look
        )
        assertTrue("parked 3D tilt=${parked3d.tilt}", parked3d.tilt in 48.0..55.0)
        assertEquals(0.0, parked2d.tilt, 1e-6)
        val parkedActive3d = DrivingCameraConfig.activeTargets(
            speedMps = 0.0,
            toNextMeters = 500.0,
            next = DrivingManeuverType.STRAIGHT,
            latitude = 40.0,
            look = DrivingMapDimension.THREE_D.look
        )
        val parkedActive2d = DrivingCameraConfig.activeTargets(
            speedMps = 0.0,
            toNextMeters = 500.0,
            next = DrivingManeuverType.STRAIGHT,
            latitude = 40.0,
            look = DrivingMapDimension.TWO_D.look
        )
        assertTrue(parkedActive3d.tilt in 48.0..55.0)
        assertEquals(0.0, parkedActive2d.tilt, 1e-6)
    }

    @Test
    fun streetCallout_extractsNextStreetOnlyNotCurrentRoad() {
        assertEquals(
            "South Richland Avenue",
            StreetCalloutText.roadFromInstruction("Turn right onto South Richland Avenue.")
        )
        assertEquals(
            "Market Street",
            StreetCalloutText.roadFromInstruction("Keep left toward Market Street")
        )
        assertNull(
            "current road from the depart step must not become a callout",
            StreetCalloutText.roadFromInstruction("Head west onto West College Avenue")
        )
        assertNull(StreetCalloutText.roadFromInstruction("Continue straight on West College Avenue"))
        assertNull(StreetCalloutText.roadFromInstruction("Arrive at destination"))
        assertNull(StreetCalloutText.roadFromInstruction("   "))
    }

    @Test
    fun streetCallout_anchorsAtUpcomingTurnCornerAndHidesAfterTurn() {
        val start = GeoPoint(39.9580, -76.7500)
        val corner = GeoPoint(39.9580, -76.7440)
        val end = GeoPoint(39.9640, -76.7440)
        val route = listOf(start, corner, end)
        val steps = listOf(
            RouteStep(
                instruction = "Head east onto West College Avenue",
                distanceMeters = 510.0,
                maneuverLocation = start,
                maneuverType = "depart"
            ),
            RouteStep(
                instruction = "Turn right onto South Richland Avenue",
                distanceMeters = 670.0,
                maneuverLocation = GeoPoint(39.95805, -76.74395),
                maneuverType = "turn",
                maneuverModifier = "right"
            ),
            RouteStep(
                instruction = "You have arrived at your destination",
                distanceMeters = 0.0,
                maneuverLocation = end,
                maneuverType = "arrive"
            )
        )

        val turns = StreetCalloutText.buildTurnCallouts(route, steps)
        assertEquals(1, turns.size)
        assertEquals("South Richland Avenue", turns[0].label)
        assertEquals(corner.latitude, turns[0].location.latitude, 1e-6)
        assertEquals(corner.longitude, turns[0].location.longitude, 1e-6)

        val beforeTurn = GeoPoint(39.9580, -76.7465)
        val upcoming = StreetCalloutText.upcomingTurn(turns, route, beforeTurn)
        assertNotNull(upcoming)
        assertEquals("South Richland Avenue", upcoming!!.label)
        assertEquals(corner.longitude, upcoming.location.longitude, 1e-6)

        val afterTurn = GeoPoint(39.9595, -76.7440)
        assertNull(StreetCalloutText.upcomingTurn(turns, route, afterTurn))

        val noTurnSteps = listOf(steps[0], steps[2])
        assertTrue(StreetCalloutText.buildTurnCallouts(route, noTurnSteps).isEmpty())
        assertNull(StreetCalloutText.upcomingTurn(emptyList(), route, beforeTurn))
    }
}
