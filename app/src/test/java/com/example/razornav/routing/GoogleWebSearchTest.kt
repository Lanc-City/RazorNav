package com.example.razornav.routing

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleWebSearchTest {

    private val near = GeoPoint(40.0379, -76.3055)
    private val photonPlace = PlaceCandidate(
        id = "osm_1",
        title = "Photon Place",
        subtitle = "OpenStreetMap",
        location = near
    )

    private fun jsonArray(size: Int, fill: (JSONArray) -> Unit = {}): JSONArray {
        val array = JSONArray()
        repeat(size) { array.put(JSONObject.NULL) }
        fill(array)
        return array
    }

    private fun sampleSearchBody(): String {
        val node = jsonArray(40) {
            it.put(9, jsonArray(4) { latLng ->
                latLng.put(2, 40.0379)
                latLng.put(3, -76.3055)
            })
            it.put(10, "0x1:0x2")
            it.put(11, "Test Cafe")
            it.put(13, JSONArray().put("Cafe"))
            it.put(39, "Test Cafe, 123 Main St")
        }
        val entry = JSONArray().put(JSONObject.NULL).put(node)
        val root = jsonArray(65) { array ->
            array.put(64, JSONArray().put(entry))
        }
        return ")]}'\n" + root.toString()
    }

    private fun sampleSuggestBody(): String {
        val placeBlock = jsonArray(14) {
            it.put(0, JSONArray().put("Coffee Shop"))
            it.put(1, JSONArray().put("Coffee Shop"))
            it.put(2, JSONArray().put("123 Main St"))
            it.put(11, jsonArray(4) { coords ->
                coords.put(2, 40.0379)
                coords.put(3, -76.3055)
            })
            it.put(13, JSONArray().put(JSONArray().put("0xabc:0xdef")))
        }
        val queryBlock = jsonArray(14) {
            it.put(0, JSONArray().put("coffee near me"))
            it.put(1, JSONArray().put("coffee near me"))
        }
        val rows = JSONArray().put(JSONArray().put(placeBlock))
            .put(JSONArray().put(queryBlock))
        val payload = JSONArray().put(JSONArray().put("coffee").put(rows))
        return JSONObject().put("d", payload.toString()).toString()
    }

    @Test
    fun searchParser_readsGoogleShapeAndStripsXssiGuard() {
        val places = GoogleWebSearch.parseSearchResponse(sampleSearchBody(), near)
        assertEquals(1, places.size)
        val place = places.first()
        assertEquals("g:0x1:0x2", place.id)
        assertEquals("Test Cafe", place.title)
        assertEquals("123 Main St, Cafe", place.subtitle)
        assertEquals(40.0379, place.location.latitude, 1e-9)
        assertEquals(-76.3055, place.location.longitude, 1e-9)

        assertTrue(
            "HTML or changed JSON shape must fail",
            runCatching { GoogleWebSearch.parseSearchResponse("<html>consent</html>", near) }.isFailure
        )
        assertTrue(
            "Search PB keeps query and escapes bangs",
            SearchPb.build("a!b", near).contains("!1sa b")
        )
        assertTrue(SearchPb.build("x", near).contains("!3d40.0379"))
    }

    @Test
    fun suggestParser_readsPlacesAndQuerySuggestions() {
        val result = GoogleWebSearch.parseSuggestResponse(sampleSuggestBody(), near)
        assertEquals(1, result.places.size)
        val place = result.places.first()
        assertEquals("0xabc:0xdef", place.id)
        assertEquals("Coffee Shop", place.title)
        assertEquals("123 Main St", place.subtitle)
        assertEquals(40.0379, place.location.latitude, 1e-9)
        assertTrue(result.queries.contains("coffee near me"))

        assertTrue(
            "Changed shape must fail",
            runCatching { GoogleWebSearch.parseSuggestResponse("not-json", near) }.isFailure
        )
    }

    @Test
    fun router_whenGoogleOff_skipsGoogleAndUsesPhotonOnly() = runBlocking {
        var googleCalls = 0
        var photonCalls = 0
        val google = GoogleWebSearch { _, _ ->
            googleCalls++
            throw AssertionError("Google must not be called")
        }
        val result = GooglePlaceSearchRouter.searchPlaces(
            google = google,
            useGoogle = false,
            autocomplete = false,
            query = "coffee",
            near = near,
            restrictToLocalBox = false,
            photonSearch = { _, _, _ ->
                photonCalls++
                Result.success(listOf(photonPlace))
            }
        )
        assertTrue(result.isSuccess)
        assertEquals(listOf(photonPlace), result.getOrThrow())
        assertEquals(0, googleCalls)
        assertEquals(1, photonCalls)
    }

    @Test
    fun router_onHttpErrorOrChangedShape_fallsBackSilentlyToPhoton() = runBlocking {
        var photonCalls = 0
        val photonSearch: suspend (String, GeoPoint, Boolean) -> Result<List<PlaceCandidate>> =
            { _, _, _ ->
                photonCalls++
                Result.success(listOf(photonPlace))
            }

        val httpErrorGoogle = GoogleWebSearch { _, _ -> throw IOException("timeout") }
        val httpError = GooglePlaceSearchRouter.searchPlaces(
            google = httpErrorGoogle,
            useGoogle = true,
            autocomplete = false,
            query = "coffee",
            near = near,
            restrictToLocalBox = false,
            photonSearch = photonSearch
        )
        assertEquals(listOf(photonPlace), httpError.getOrThrow())
        assertEquals(1, photonCalls)

        val changedShapeGoogle = GoogleWebSearch { _, _ -> "<html>consent page</html>" }
        val changedShape = GooglePlaceSearchRouter.searchPlaces(
            google = changedShapeGoogle,
            useGoogle = true,
            autocomplete = true,
            query = "coffee",
            near = near,
            restrictToLocalBox = false,
            photonSearch = photonSearch
        )
        assertEquals(listOf(photonPlace), changedShape.getOrThrow())
        assertEquals(2, photonCalls)
    }

    @Test
    fun router_whenGoogleOn_usesGoogleSearchAndAutocompleteFirst() = runBlocking {
        var googleCalls = 0
        var photonCalls = 0
        var sawSearchEndpoint = false
        var sawSuggestEndpoint = false
        val google = GoogleWebSearch { url, headers ->
            googleCalls++
            assertFalse("No API key is sent", url.contains("key="))
            assertEquals(GoogleWebSearch.USER_AGENT, headers["User-Agent"])
            if (url.contains("/search?tbm=map")) {
                sawSearchEndpoint = true
                sampleSearchBody()
            } else {
                sawSuggestEndpoint = true
                assertTrue(url.contains("/s?tbm=map"))
                sampleSuggestBody()
            }
        }
        val photonSearch: suspend (String, GeoPoint, Boolean) -> Result<List<PlaceCandidate>> =
            { _, _, _ ->
                photonCalls++
                Result.success(listOf(photonPlace))
            }

        val searched = GooglePlaceSearchRouter.searchPlaces(
            google = google,
            useGoogle = true,
            autocomplete = false,
            query = "Test Cafe",
            near = near,
            restrictToLocalBox = false,
            photonSearch = photonSearch
        )
        assertEquals("Test Cafe", searched.getOrThrow().first().title)
        assertTrue(sawSearchEndpoint)

        val suggested = GooglePlaceSearchRouter.searchPlaces(
            google = google,
            useGoogle = true,
            autocomplete = true,
            query = "coffee",
            near = near,
            restrictToLocalBox = false,
            photonSearch = photonSearch
        )
        assertEquals("Coffee Shop", suggested.getOrThrow().first().title)
        assertTrue(sawSuggestEndpoint)
        assertEquals(2, googleCalls)
        assertEquals(0, photonCalls)
    }
}
