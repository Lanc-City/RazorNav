package com.example.razornav.routing

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadCamerasTest {

    @Test
    fun deflockParser_readsAlprCamerasAndOperator() {
        val json = """
            {
              "elements": [
                {"type":"node","id":101,"lat":40.0379,"lon":-76.3055,
                 "tags":{"surveillance:type":"ALPR","operator":"Flock Safety"}},
                {"type":"node","id":102,"lat":40.0380,"lon":-76.3060,
                 "tags":{"surveillance:type":"ALPR","manufacturer":"Flock"}},
                {"type":"node","id":103,"lat":40.0390,"lon":-76.3070,
                 "tags":{"highway":"speed_camera","maxspeed":"30 mph"}},
                {"type":"node","id":104,"lat":95.0,"lon":-76.3,
                 "tags":{"surveillance:type":"ALPR"}}
              ]
            }
        """.trimIndent()
        val cameras = DeFlockCameras.parse(json)
        assertEquals(2, cameras.size)
        val first = cameras.first { it.id == "deflock_101" }
        assertEquals(CameraKind.ALPR, first.kind)
        assertEquals("Flock Safety", first.operatorName)
        assertEquals(40.0379, first.location.latitude, 1e-9)
        assertEquals(-76.3055, first.location.longitude, 1e-9)
        assertEquals(null, first.directionDegrees)
        assertEquals("Flock", cameras.first { it.id == "deflock_102" }.operatorName)
        assertTrue(DeFlockCameras.parse("").isEmpty())
        assertTrue(DeFlockCameras.parse("not json").isEmpty())
    }

    @Test
    fun deflockQuery_usesOnlyAnonymousOverpassAlprTag() {
        val point = GeoPoint(40.0379, -76.3055)
        val around = DeFlockCameras.buildAroundQuery(point)
        assertTrue(around.contains("surveillance:type"))
        assertTrue(around.contains("ALPR"))
        assertTrue(around.contains("around:5000"))
        assertFalse(around.contains("token", ignoreCase = true))
        assertFalse(around.contains("device", ignoreCase = true))

        val route = DeFlockCameras.buildRouteQuery(
            listOf(GeoPoint(40.0, -76.4), GeoPoint(40.1, -76.2))
        )
        assertNotNull(route)
        assertTrue(route!!.contains("surveillance:type"))
    }

    @Test
    fun diskCache_reloadsMergedOsmAndDeFlockOffline() {
        val file = File.createTempFile("razornav_cameras_", ".json")
        try {
            val osm = SpeedCamera(
                id = "osm_node_1",
                location = GeoPoint(40.0, -76.3),
                maxSpeedMph = 30,
                directionDegrees = 90.0,
                kind = CameraKind.SPEED
            )
            val deflock = SpeedCamera(
                id = "deflock_7",
                location = GeoPoint(40.001, -76.301),
                kind = CameraKind.ALPR,
                operatorName = "Flock Safety"
            )
            val cache = CameraDiskCache(file)
            val merged = cache.merge(listOf(osm), listOf(deflock))
            assertEquals(2, merged.size)
            assertTrue(file.exists())

            // New instance reads the file as an offline cache reload.
            val reloaded = CameraDiskCache(file).load()
            assertEquals(2, reloaded.size)
            val speed = reloaded.first { it.kind == CameraKind.SPEED }
            assertEquals("osm_node_1", speed.id)
            assertEquals(30, speed.maxSpeedMph)
            assertEquals(90.0, speed.directionDegrees!!, 1e-9)
            val alpr = reloaded.first { it.kind == CameraKind.ALPR }
            assertEquals(CameraKind.ALPR, alpr.kind)
            assertEquals("Flock Safety", alpr.operatorName)

            // A later OSM update keeps cached ALPR cameras.
            val updatedOsm = osm.copy(maxSpeedMph = 25)
            val cache2 = CameraDiskCache(file)
            val merged2 = cache2.merge(listOf(updatedOsm), emptyList())
            assertEquals(2, merged2.size)
            assertEquals(25, merged2.first { it.id == "osm_node_1" }.maxSpeedMph)
            assertEquals(1, merged2.count { it.kind == CameraKind.ALPR })
        } finally {
            file.delete()
        }
    }

    @Test
    fun alprAlert_producesBannerAndVoiceCallout() {
        val vehicle = GeoPoint(40.0, -76.3)
        val reader = SpeedCamera(
            id = "deflock_9",
            location = GeoPoint(40.0008, -76.3), // ~89 m north
            kind = CameraKind.ALPR,
            operatorName = "Flock Safety"
        )
        val event = CameraAlertEvaluator.evaluate(
            speedCamerasEnabled = false,
            redLightCamerasEnabled = false,
            alprCamerasEnabled = true,
            speedMps = 8.0,
            vehicleLocation = vehicle,
            travelHeadingDeg = 0.0,
            cameras = listOf(reader)
        )
        assertNotNull(event)
        assertEquals(CameraKind.ALPR, event!!.camera.kind)
        assertEquals("License plate reader ahead", CameraAlertEvaluator.buildVoiceCallout(event.camera))
        val banner = CameraAlertEvaluator.buildBannerMessage(event)
        assertTrue(banner.contains("plate reader"))
        assertTrue(banner.contains("ahead"))

        assertTrue(
            "ALPR warnings are off when the ALPR switch is off",
            CameraAlertEvaluator.evaluate(
                speedCamerasEnabled = false,
                redLightCamerasEnabled = false,
                alprCamerasEnabled = false,
                speedMps = 8.0,
                vehicleLocation = vehicle,
                travelHeadingDeg = 0.0,
                cameras = listOf(reader)
            ) == null
        )
    }
}
