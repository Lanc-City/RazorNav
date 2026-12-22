package com.example.razornav.routing

import com.example.razornav.map.TrafficSignalOverlay
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrafficSignalsTest {

    @Test
    fun parse_readsOnlyTrafficSignalNodesAndSkipsBrokenEntries() {
        val json = """
            {"elements":[
              {"type":"node","id":11,"lat":40.001,"lon":-76.301,"tags":{"highway":"traffic_signals"}},
              {"type":"node","id":12,"lat":40.002,"lon":-76.302,"tags":{"highway":"traffic_signals","name":"Main St"}},
              {"type":"node","id":13,"lat":40.003,"lon":-76.303,"tags":{"highway":"speed_camera"}},
              {"type":"node","id":14,"lat":40.004,"lon":-76.304,"tags":{"amenity":"school"}},
              {"type":"node","id":15,"lat":999.0,"lon":-76.305,"tags":{"highway":"traffic_signals"}},
              {"type":"node","id":16,"lat":40.006,"tags":{"highway":"traffic_signals"}},
              {"type":"node","id":11,"lat":40.001,"lon":-76.301,"tags":{"highway":"traffic_signals"}}
            ]}
        """.trimIndent()
        val signals = TrafficSignals.parse(json)
        assertEquals(2, signals.size)
        assertEquals(listOf(11L, 12L), signals.map { it.id })
        assertEquals(40.001, signals[0].location.latitude, 1e-9)
        assertEquals(-76.301, signals[0].location.longitude, 1e-9)
        assertTrue(TrafficSignals.parse("not json").isEmpty())
        assertTrue(TrafficSignals.parse("{\"elements\":[]}").isEmpty())
    }

    @Test
    fun dedupeAndFiltersKeepJunctionSignalsNearTheRoute() {
        val signals = listOf(
            TrafficSignal(1, GeoPoint(40.0000, -76.3000)),
            TrafficSignal(2, GeoPoint(40.00005, -76.3000)), // ~5.5 m away, same junction
            TrafficSignal(3, GeoPoint(40.0050, -76.3000)), // ~556 m away
            TrafficSignal(4, GeoPoint(40.0010, -76.3200))  // off the route
        )
        val deduped = TrafficSignals.dedupe(signals)
        assertEquals(listOf(1L, 3L, 4L), deduped.map { it.id })

        val route = listOf(GeoPoint(40.0, -76.3), GeoPoint(40.01, -76.3))
        val onRoute = TrafficSignals.filterAlongRoute(signals, route, corridorMeters = 40.0)
        assertEquals(listOf(1L, 3L), onRoute.map { it.id })

        val near = TrafficSignals.filterNear(signals, GeoPoint(40.0, -76.3), radiusMeters = 100.0)
        assertEquals(listOf(1L), near.map { it.id })
    }

    @Test
    fun cache_roundTripsAndMergesTrafficSignalsOnDisk() {
        val file = File.createTempFile("razornav_signals", ".json")
        try {
            val first = listOf(
                TrafficSignal(101, GeoPoint(40.1, -76.1)),
                TrafficSignal(102, GeoPoint(40.2, -76.2))
            )
            val cache = TrafficSignalCache(file)
            val merged = cache.merge(first)
            assertEquals(2, merged.size)
            assertTrue(file.exists())

            val reloaded = TrafficSignalCache(file).load()
            assertEquals(2, reloaded.size)
            assertEquals(101L, reloaded[0].id)
            assertEquals(40.1, reloaded[0].location.latitude, 1e-9)

            val updated = cache.merge(listOf(TrafficSignal(103, GeoPoint(40.3, -76.3))))
            assertEquals(3, updated.size)
            assertEquals(3, TrafficSignalCache(file).load().size)
        } finally {
            file.delete()
        }
    }

    @Test
    fun queriesRequestTrafficSignalsWithoutAccounts() {
        val around = TrafficSignals.buildAroundQuery(GeoPoint(40.0, -76.3), 2500)
        assertTrue(around.contains("node[\"highway\"=\"traffic_signals\"](around:2500,40.0,-76.3)"))
        val westCollegeSouthRichland = TrafficSignals.buildAroundQuery(
            GeoPoint(39.958, -76.744),
            1000
        )
        assertTrue(
            westCollegeSouthRichland.contains("(around:1000,39.958,-76.744)")
        )
        val route = TrafficSignals.buildRouteQuery(
            listOf(GeoPoint(40.0, -76.3), GeoPoint(40.01, -76.29))
        )
        assertTrue(route != null && route.contains("node[\"highway\"=\"traffic_signals\"]"))
        assertTrue(TrafficSignals.buildRouteQuery(listOf(GeoPoint(40.0, -76.3))) == null)
    }

    @Test
    fun parseAndOverlay_useLongitudeLatitudeOrderAroundWestCollegeAndSouthRichland() {
        val json = """
            {"elements":[
              {"type":"node","id":53506037,"lat":39.9584466,"lon":-76.7459567,"tags":{"highway":"traffic_signals","traffic_signals":"signal"}},
              {"type":"node","id":53506036,"lat":39.9590753,"lon":-76.7439287,"tags":{"highway":"traffic_signals","traffic_signals":"signal"}}
            ]}
        """.trimIndent()
        val signals = TrafficSignals.parse(json)
        assertEquals(2, signals.size)
        assertEquals(39.9584466, signals[0].location.latitude, 1e-9)
        assertEquals(-76.7459567, signals[0].location.longitude, 1e-9)

        // GeoJSON points must be written as [longitude, latitude].
        val lngLat = TrafficSignalOverlay.lngLat(signals[0].location)
        assertArrayEquals(doubleArrayOf(-76.7459567, 39.9584466), lngLat, 1e-9)

        val route = listOf(
            GeoPoint(39.9580, -76.7500),
            GeoPoint(39.9580, -76.7440),
            GeoPoint(39.9640, -76.7440)
        )
        val alongRoute = TrafficSignals.filterAlongRoute(signals, route, corridorMeters = 60.0)
        assertEquals(listOf(53506037L, 53506036L), alongRoute.map { it.id })
    }
}
