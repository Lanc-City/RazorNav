package com.example.razornav.routing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WazeLiveAlertsTest {

    @Test
    fun shardSelection_usesNorthAmericaIsraelAndRestOfWorld() {
        assertEquals(
            WazeShardRouter.NORTH_AMERICA,
            WazeShardRouter.forPoint(GeoPoint(40.0379, -76.3055))
        )
        assertEquals(
            WazeShardRouter.ISRAEL,
            WazeShardRouter.forPoint(GeoPoint(32.0853, 34.7818))
        )
        assertEquals(
            WazeShardRouter.REST_OF_WORLD,
            WazeShardRouter.forPoint(GeoPoint(51.5074, -0.1278))
        )
        assertEquals(
            WazeShardRouter.REST_OF_WORLD,
            WazeShardRouter.forPoint(GeoPoint(35.6762, 139.6503))
        )
        val bounds = WazeBounds(top = 32.2, bottom = 32.0, left = 34.7, right = 34.9)
        assertEquals(WazeShardRouter.ISRAEL, WazeShardRouter.forBounds(bounds))
        val usBounds = WazeBounds(top = 40.2, bottom = 40.0, left = -76.4, right = -76.2)
        assertEquals(WazeShardRouter.NORTH_AMERICA, WazeShardRouter.forBounds(usBounds))
    }

    @Test
    fun parser_readsAlertTypesCoordinatesAndMetrics() {
        val json = """
            {
              "alerts": [
                {"uuid":"a1","type":"POLICE","subtype":"POLICE_HIDING",
                 "location":{"x":-76.3001,"y":40.0001},"reliability":5,"confidence":3,"street":"Main St"},
                {"uuid":"a2","type":"ACCIDENT","subtype":"ACCIDENT_MAJOR",
                 "location":{"x":-76.3010,"y":40.0010},"reliability":4,"confidence":2},
                {"uuid":"a3","type":"HAZARD","subtype":"HAZARD_ON_ROAD",
                 "lat":40.0020,"lon":-76.3020,"reliability":2,"confidence":1},
                {"uuid":"a4","type":"WEATHERHAZARD","subtype":"WEATHERHAZARD",
                 "location":{"x":-76.3030,"y":40.0030}},
                {"uuid":"a5","type":"CONSTRUCTION","subtype":"CONSTRUCTION_MAJOR",
                 "location":{"x":-76.3040,"y":40.0040}},
                {"uuid":"a6","type":"ROAD_CLOSED","subtype":"ROAD_CLOSED_EVENT",
                 "location":{"x":-76.3050,"y":40.0050}},
                {"uuid":"a7","type":"SPEEDCAMERA","subtype":"SPEEDCAMERA_50",
                 "location":{"x":-76.3060,"y":40.0060}},
                {"uuid":"a8","type":"REDLIGHTCAMERA","subtype":"REDLIGHTCAMERA_50",
                 "location":{"x":-76.3070,"y":40.0070}},
                {"uuid":"a9","type":"JAM","subtype":"JAM_HEAVY",
                 "location":{"x":-76.3080,"y":40.0080}},
                {"uuid":"bad","type":"POLICE","location":{"x":200.0,"y":40.0}},
                {"uuid":"a1","type":"POLICE","location":{"x":-76.3,"y":40.0}}
              ]
            }
        """.trimIndent()

        val alerts = WazeAlertParser.parse(json)
        assertEquals(8, alerts.size)

        val police = alerts.first { it.id == "a1" }
        assertEquals(WazeAlertCategory.POLICE, police.category)
        assertEquals("POLICE", police.type)
        assertEquals("POLICE_HIDING", police.subtype)
        assertEquals(5, police.reliability)
        assertEquals(3, police.confidence)
        assertEquals("Main St", police.title)
        assertEquals(40.0001, police.location.latitude, 0.000001)
        assertEquals(-76.3001, police.location.longitude, 0.000001)

        assertEquals(
            setOf(
                WazeAlertCategory.POLICE,
                WazeAlertCategory.CRASH,
                WazeAlertCategory.HAZARD,
                WazeAlertCategory.WEATHER,
                WazeAlertCategory.ROADWORKS,
                WazeAlertCategory.CLOSURE,
                WazeAlertCategory.SPEED_CAMERA,
                WazeAlertCategory.RED_LIGHT_CAMERA
            ),
            alerts.map { it.category }.toSet()
        )
        assertEquals(4, alerts.first { it.id == "a2" }.reliability)
        assertEquals(2, alerts.first { it.id == "a2" }.confidence)
        assertEquals(40.0020, alerts.first { it.id == "a3" }.location.latitude, 0.000001)
    }

    @Test
    fun parser_failsSilentlyOnBadJsonOrChangedShape() {
        assertTrue(WazeAlertParser.parse("").isEmpty())
        assertTrue(WazeAlertParser.parse("not json").isEmpty())
        assertTrue(WazeAlertParser.parse("[]").isEmpty())
        assertTrue(WazeAlertParser.parse("""{"alerts":"oops"}""").isEmpty())
        assertTrue(WazeAlertParser.parse("""{"alerts":[{"type":"POLICE"}]}""").isEmpty())
        assertTrue(WazeAlertParser.parse("""{"alerts":[null,3,"x"]}""").isEmpty())
        assertTrue(WazeAlertParser.parse("""{"jams":[{"uuid":"j"}]}""").isEmpty())
    }

    @Test
    fun cameraDedup_usesDistanceAndBearingAgainstOsmCameras() {
        val origin = GeoPoint(40.0, -76.3)
        val osmCamera = SpeedCamera(
            id = "osm_1",
            location = origin,
            directionDegrees = 90.0,
            kind = CameraKind.SPEED
        )
        val sameCamera = SpeedCamera(
            id = "waze_same",
            location = GeoPoint(40.00005, -76.3),
            directionDegrees = 95.0,
            kind = CameraKind.SPEED
        )
        val oppositeDirection = SpeedCamera(
            id = "waze_opposite",
            location = GeoPoint(40.00005, -76.3),
            directionDegrees = 270.0,
            kind = CameraKind.SPEED
        )
        val farCamera = SpeedCamera(
            id = "waze_far",
            location = GeoPoint(40.0010, -76.3),
            directionDegrees = 90.0,
            kind = CameraKind.SPEED
        )
        val redLightAtSamePoint = SpeedCamera(
            id = "waze_red",
            location = origin,
            directionDegrees = 90.0,
            kind = CameraKind.RED_LIGHT
        )
        val duplicateWaze = SpeedCamera(
            id = "waze_same_copy",
            location = GeoPoint(40.00005, -76.3),
            directionDegrees = 90.0,
            kind = CameraKind.SPEED
        )

        val result = WazeCameraDeduplicator.dedupeAgainstExisting(
            listOf(sameCamera, oppositeDirection, farCamera, redLightAtSamePoint, duplicateWaze),
            listOf(osmCamera)
        )

        val ids = result.map { it.id }.toSet()
        assertFalse("same point and bearing must be dropped", "waze_same" in ids)
        assertTrue("opposite bearing camera must stay", "waze_opposite" in ids)
        assertTrue("far camera must stay", "waze_far" in ids)
        assertFalse("red-light beside a speed camera is its double (kite 60 m rule)", "waze_red" in ids)
        assertEquals(0, result.count { it.id == "waze_same" || it.id == "waze_same_copy" })
        val wazeOnly = WazeCameraDeduplicator.dedupeAgainstExisting(
            listOf(sameCamera, duplicateWaze),
            emptyList()
        )
        assertEquals(1, wazeOnly.size)
    }

    @Test
    fun cameraDedup_matchesKiteTolerancesForRedLightAlprAndBearing() {
        val origin = GeoPoint(40.0, -76.3)
        val osmRed = SpeedCamera("osm_red", origin, directionDegrees = 0.0, kind = CameraKind.RED_LIGHT)
        val wazeRedNear = SpeedCamera("waze_red_near", GeoPoint(40.00004, -76.3), kind = CameraKind.RED_LIGHT)
        val wazeRedFar = SpeedCamera("waze_red_far", GeoPoint(40.00015, -76.3), kind = CameraKind.RED_LIGHT)
        assertTrue(
            "red-light within 12 m is a duplicate",
            WazeCameraDeduplicator.isDuplicate(wazeRedNear, osmRed)
        )
        assertFalse(
            "red-light 16 m away stays (12 m tolerance)",
            WazeCameraDeduplicator.isDuplicate(wazeRedFar, osmRed)
        )

        // Bearing/magvar tolerance is 100 degrees in kite-maps.
        val speed = SpeedCamera("speed", origin, directionDegrees = 10.0, kind = CameraKind.SPEED)
        val magvar100 = SpeedCamera("waze_100", GeoPoint(40.00005, -76.3), directionDegrees = 110.0, kind = CameraKind.SPEED)
        val magvar120 = SpeedCamera("waze_120", GeoPoint(40.00005, -76.3), directionDegrees = 130.0, kind = CameraKind.SPEED)
        assertTrue(WazeCameraDeduplicator.isDuplicate(magvar100, speed))
        assertFalse(WazeCameraDeduplicator.isDuplicate(magvar120, speed))

        val alpr = SpeedCamera("deflock_1", GeoPoint(40.00005, -76.3), kind = CameraKind.ALPR)
        val alprSame = SpeedCamera("deflock_2", GeoPoint(40.00008, -76.3), kind = CameraKind.ALPR)
        val wazeSpeed = SpeedCamera("waze_speed", GeoPoint(40.00005, -76.3), kind = CameraKind.SPEED)
        assertFalse("ALPR must not swallow Waze speed", WazeCameraDeduplicator.isDuplicate(wazeSpeed, alpr))
        assertTrue("same ALPR within 60 m is a duplicate", WazeCameraDeduplicator.isDuplicate(alprSame, alpr))
    }

    @Test
    fun driverFilter_keepsAheadAlertsAndDropsBehindSidewaysAndCrossStreet() {
        val vehicle = GeoPoint(40.0, -76.3)
        val ahead = alert("ahead", 40.0009, -76.3) // ~100 m north
        val behind = alert("behind", 39.9991, -76.3) // ~100 m south
        val sideways = alert("sideways", 40.0, -76.2989) // ~93 m east
        val forwardCorridor = alert("corridor", 40.0009, -76.2998) // ~17 m east, 100 m ahead
        val oppositeDirection = alert("opposite", 40.0009, -76.3, bearing = 180.0)

        val freeDrive = WazeAlertFilter.drivingWarnings(
            alerts = listOf(ahead, behind, sideways, forwardCorridor, oppositeDirection),
            vehicleLocation = vehicle,
            travelHeadingDeg = 0.0,
            isNavigating = false,
            enabledCategories = WazeAlertCategory.entries.toSet()
        )

        val freeIds = freeDrive.map { it.id }.toSet()
        assertTrue("ahead alert must stay", "ahead" in freeIds)
        assertTrue("forward corridor alert must stay", "corridor" in freeIds)
        assertFalse("behind alert must be silent", "behind" in freeIds)
        assertFalse("sideways alert must be silent", "sideways" in freeIds)
        assertFalse("opposite direction alert must be silent", "opposite" in freeIds)
    }

    @Test
    fun driverFilter_usesRouteCorridorAndCategoryToggles() {
        val vehicle = GeoPoint(40.0, -76.3)
        val route = listOf(
            GeoPoint(40.0, -76.3),
            GeoPoint(40.0, -76.29)
        ) // eastbound
        val onRoute = alert("on_route", 40.0, -76.2985, category = WazeAlertCategory.POLICE)
        val offRoute = alert("off_route", 40.0008, -76.2985, category = WazeAlertCategory.POLICE)
        val behind = alert("route_behind", 40.0, -76.3010, category = WazeAlertCategory.POLICE)
        val disabled = alert("disabled", 40.0, -76.2980, category = WazeAlertCategory.HAZARD)

        val routeWarnings = WazeAlertFilter.drivingWarnings(
            alerts = listOf(onRoute, offRoute, behind, disabled),
            vehicleLocation = vehicle,
            travelHeadingDeg = 90.0,
            routeWaypoints = route,
            isNavigating = true,
            enabledCategories = setOf(WazeAlertCategory.POLICE)
        )

        assertEquals(listOf("on_route"), routeWarnings.map { it.id })
    }

    @Test
    fun queryPlanner_buildsChunkedRouteTilesAndFreeDriveBounds() {
        val route = listOf(
            GeoPoint(40.0, -76.30),
            GeoPoint(40.05, -76.30),
            GeoPoint(40.10, -76.30),
            GeoPoint(40.15, -76.30)
        )
        val tiles = WazeQueryPlanner.routeTiles(route, chunkMeters = 6_000.0, maxTiles = 6)
        assertTrue("long route must be split into several tiles", tiles.size >= 2)
        assertTrue("route tiles must be capped", tiles.size <= 6)
        assertTrue(tiles.any { bounds ->
            bounds.top >= 40.0 && bounds.bottom <= 40.01 &&
                bounds.left <= -76.30 && bounds.right >= -76.30
        })

        val capped = WazeQueryPlanner.routeTiles(route, chunkMeters = 1_000.0, maxTiles = 2)
        assertEquals(2, capped.size)
        assertTrue(WazeQueryPlanner.routeTiles(listOf(route.first())).isEmpty())

        val center = GeoPoint(40.0379, -76.3055)
        val freeBounds = WazeQueryPlanner.freeDriveBounds(center)
        assertTrue(freeBounds.isValid)
        assertTrue(center.latitude in freeBounds.bottom..freeBounds.top)
        assertTrue(center.longitude in freeBounds.left..freeBounds.right)
    }

    @Test
    fun repositoryUrl_containsOnlyAnonymousBoundingBoxAndShard() {
        val bounds = WazeBounds(top = 40.1, bottom = 40.0, left = -76.4, right = -76.2)
        val url = WazeLiveAlertRepository().buildUrl(
            bounds,
            WazeShardRouter.NORTH_AMERICA,
            "alerts,traffic"
        )
        assertTrue(url.startsWith(WazeLiveAlertRepository.DEFAULT_ENDPOINT))
        val query = url.substringAfter("?").split("&")
        val keys = query.map { it.substringBefore("=") }.toSet()
        assertEquals(setOf("top", "bottom", "left", "right", "env", "types"), keys)
        assertTrue(url.contains("env=na"))
        assertTrue(url.contains("types=alerts,traffic"))
        assertFalse(url.contains("token", ignoreCase = true))
        assertFalse(url.contains("device", ignoreCase = true))
        assertNotNull(WazeLiveAlertRepository.USER_AGENT)
    }

    @Test
    fun queryPlanner_expandsSmallViewportToAtLeastFreeDriveBounds() {
        val center = GeoPoint(40.039, -76.745)
        val tiny = WazeBounds.around(center, 400.0)
        val expanded = WazeQueryPlanner.expandFreeDriveBounds(tiny)
        val minimum = WazeQueryPlanner.freeDriveBounds(tiny.center)
        assertTrue(expanded.top >= minimum.top)
        assertTrue(expanded.bottom <= minimum.bottom)
        assertTrue(expanded.left <= minimum.left)
        assertTrue(expanded.right >= minimum.right)
        assertTrue(expanded.top > tiny.top)
        assertTrue(expanded.bottom < tiny.bottom)

        val large = WazeBounds(top = 41.0, bottom = 39.0, left = -78.0, right = -75.0)
        assertEquals(large, WazeQueryPlanner.expandFreeDriveBounds(large))
    }

    @Test
    fun repositorySetup_matchesKiteLiveMapPage() {
        assertEquals(
            "https://www.waze.com/live-map/api/georss",
            WazeLiveAlertRepository.DEFAULT_ENDPOINT
        )
        assertEquals("https://www.waze.com/live-map/", WazeLiveAlertRepository.PAGE_URL)
        assertEquals(WazeLiveAlertRepository.PAGE_URL, WazeLiveAlertRepository.REFERER)
        assertTrue(WazeLiveAlertRepository.USER_AGENT.contains("Chrome/141"))
    }

    @Test
    fun parser_readsKiteMagvarAsBearing() {
        val json = """
            {"alerts":[{"uuid":"m1","type":"POLICE","subtype":"POLICE_HIDING",
              "location":{"x":-76.3,"y":40.0},"magvar":135,"nThumbsUp":3,"pubMillis":1700000000000}]}
        """.trimIndent()
        val alert = WazeAlertParser.parse(json).single()
        assertEquals(135.0, alert.bearingDegrees ?: 0.0, 0.0001)
    }

    @Test
    fun requestTypes_followActiveToggles() {
        assertEquals("alerts", WazeRequestTypes.build(alertsEnabled = true, trafficEnabled = false))
        assertEquals("traffic", WazeRequestTypes.build(alertsEnabled = false, trafficEnabled = true))
        assertEquals(
            "alerts,traffic",
            WazeRequestTypes.build(alertsEnabled = true, trafficEnabled = true)
        )
        assertEquals(null, WazeRequestTypes.build(alertsEnabled = false, trafficEnabled = false))
    }

    @Test
    fun parser_readsJamsTolerantlyAndClampsLevel() {
        val json = """
            {
              "alerts": [],
              "jams": [
                {"uuid":"j1","level":3,"speed":12,"street":"I-83",
                 "line":[{"x":-76.745,"y":40.039},{"x":-76.740,"y":40.045}]},
                {"uuid":"j2","level":9,
                 "line":[{"x":-76.730,"y":40.050},{"x":-76.720,"y":40.060},{"x":-76.710,"y":40.070}]},
                {"uuid":"j3","level":-4,
                 "line":[{"x":-76.700,"y":40.080},{"x":-76.690,"y":40.090}]},
                {"uuid":"short","level":2,
                 "line":[{"x":-76.745,"y":40.039},{"x":200.0,"y":40.045}]},
                {"uuid":"badline","level":2,"line":[]},
                {"uuid":"j1","level":4,
                 "line":[{"x":-76.744,"y":40.038},{"x":-76.741,"y":40.044}]}
              ]
            }
        """.trimIndent()

        val jams = WazeAlertParser.parseJams(json)
        assertEquals(3, jams.size)
        val first = jams.first { it.id == "j1" }
        assertEquals(3, first.level)
        assertEquals("I-83", first.street)
        assertEquals(2, first.points.size)
        assertEquals(40.039, first.points[0].latitude, 0.000001)
        assertEquals(-76.745, first.points[0].longitude, 0.000001)
        assertEquals(5, jams.first { it.id == "j2" }.level)
        assertEquals(3, jams.first { it.id == "j2" }.points.size)
        assertEquals(0, jams.first { it.id == "j3" }.level)
        assertTrue(WazeAlertParser.parseJams("").isEmpty())
        assertTrue(WazeAlertParser.parseJams("not json").isEmpty())
        assertTrue(WazeAlertParser.parseJams("""{"jams":"oops"}""").isEmpty())
    }

    private fun alert(
        id: String,
        lat: Double,
        lon: Double,
        category: WazeAlertCategory = WazeAlertCategory.HAZARD,
        bearing: Double? = null
    ): WazeLiveAlert = WazeLiveAlert(
        id = id,
        category = category,
        type = category.name,
        location = GeoPoint(lat, lon),
        bearingDegrees = bearing
    )
}
