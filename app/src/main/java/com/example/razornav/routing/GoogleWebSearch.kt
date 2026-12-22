package com.example.razornav.routing

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Keyless Google Maps web search and autocomplete, ported from kite-maps (Vela's
 * extractor). It uses no API key, no Google Sign-In and no account.
 *
 * It also stores no cookies and no session: every request is independent. The
 * EU consent preference is sent as a fixed header on each request only; no
 * cookie jar, WebView cookie store or account data is read or saved.
 */
class GoogleWebSearch internal constructor(
    private val httpGet: (String, Map<String, String>) -> String
) {
    constructor() : this(::defaultHttpGet)

    suspend fun search(
        query: String,
        near: GeoPoint,
        spanMeters: Double? = null,
        pages: Int = 3
    ): Result<List<PlaceCandidate>> = withContext(Dispatchers.IO) {
        try {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) return@withContext Result.success(emptyList())
            val first = fetchSearchPage(trimmed, near, spanMeters, 0)
            if (pages <= 1 || first.size < 18) return@withContext Result.success(first)
            val seen = first.map { it.id }.toMutableSet()
            val all = first.toMutableList()
            for (page in 1 until pages) {
                val more = try {
                    fetchSearchPage(trimmed, near, spanMeters, 20 * page)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
                all += more.filter { seen.add(it.id) }
            }
            Result.success(all)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun suggest(
        query: String,
        near: GeoPoint,
        spanMeters: Double = 20_000.0
    ): Result<SuggestResult> = withContext(Dispatchers.IO) {
        try {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) return@withContext Result.success(SuggestResult())
            val span = spanMeters.coerceIn(2_000.0, 500_000.0)
            val pb = SuggestPb.build(trimmed, near, span)
            val ech = echoCounter.incrementAndGet()
            val url = suggestEndpoint(near) + "&pb=" + encodeGoogle(pb) +
                "&q=" + encodeGoogle(trimmed) + "&tch=1&ech=" + (ech and 0x7fffffff)
            val body = httpGet(url, googleHeaders())
            if (body.isBlank()) throw IOException("Empty Google suggestion response")
            Result.success(parseSuggestBody(body, near))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun fetchSearchPage(
        query: String,
        near: GeoPoint,
        spanMeters: Double?,
        offset: Int
    ): List<PlaceCandidate> {
        val pb = SearchPb.build(query, near, spanMeters, offset)
        val url = searchEndpoint(near) + "&q=" + encodeGoogle(query) +
            "&pb=" + encodeGoogle(pb)
        val body = httpGet(url, googleHeaders())
        if (body.isBlank()) throw IOException("Empty Google search response")
        return parseSearchBody(body, near)
    }

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/156.0.0.0 Safari/537.36"
        const val SEC_CH_UA =
            "\"Not:A-Brand\";v=\"8\", \"Chromium\";v=\"156\", \"Google Chrome\";v=\"156\""
        const val ACCEPT_LANGUAGE = "en-GB,en;q=0.9"
        private const val CONSENT_PREFERENCE = "SOCS=CAESHAgBEhIaAB; CONSENT=YES+"
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 6_000

        private val echoCounter = AtomicInteger(0)

        fun searchEndpoint(at: GeoPoint): String =
            "https://www.google.com/search?tbm=map&authuser=0&hl=en-GB&gl=${gl(at)}"

        fun suggestEndpoint(at: GeoPoint): String =
            "https://www.google.com/s?tbm=map&gs_ri=maps&suggest=p&authuser=0&hl=en-GB&gl=${gl(at)}"

        /**
         * Country code for ranking ("us", "gb", "fr"). Uses the phone's country when it
         * is known, and US otherwise.
         */
        fun gl(at: GeoPoint, country: String? = Locale.getDefault().country): String {
            val code = country?.trim()?.lowercase(Locale.US).orEmpty()
            return if (code.length == 2 && code.all { it in 'a'..'z' }) code else "us"
        }

        /** Pure parser for tests and callers: search response body to candidates. */
        fun parseSearchResponse(body: String, near: GeoPoint): List<PlaceCandidate> =
            parseSearchBody(body, near)

        /** Pure parser for tests and callers: autocomplete response body to result. */
        fun parseSuggestResponse(body: String, near: GeoPoint): SuggestResult =
            parseSuggestBody(body, near)

        private fun googleHeaders(): Map<String, String> = mapOf(
            "User-Agent" to USER_AGENT,
            "Accept" to "*/*",
            "Accept-Language" to ACCEPT_LANGUAGE,
            "Sec-CH-UA" to SEC_CH_UA,
            "Sec-CH-UA-Mobile" to "?0",
            "Sec-CH-UA-Platform" to "\"Windows\"",
            "Sec-Fetch-Dest" to "empty",
            "Sec-Fetch-Mode" to "cors",
            "Sec-Fetch-Site" to "same-origin",
            "Referer" to "https://www.google.com/",
            // Fixed consent preference, not a stored session or account cookie.
            "Cookie" to CONSENT_PREFERENCE
        )

        private fun defaultHttpGet(url: String, headers: Map<String, String>): String {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                for ((key, value) in headers) setRequestProperty(key, value)
            }
            try {
                val code = connection.responseCode
                if (code !in 200..299) {
                    throw IOException("Google web search HTTP $code")
                }
                return connection.inputStream.bufferedReader().use { it.readText() }
            } finally {
                connection.disconnect()
            }
        }

        private fun parseSearchBody(body: String, near: GeoPoint): List<PlaceCandidate> {
            val root = parseGoogleJson(body)
            if (root !is List<*>) throw IOException("Unexpected Google search response shape")
            val entries = searchEntries(root)
            val seen = HashSet<String>()
            return entries.mapNotNull { toSearchCandidate(it, near) }
                .filter { seen.add(it.id) }
        }

        private fun parseSuggestBody(body: String, near: GeoPoint): SuggestResult {
            val payload = unwrapSuggestPayload(body)
                ?: throw IOException("Unexpected Google suggestion response shape")
            val root = parseGoogleJson(payload)
                ?: throw IOException("Unexpected Google suggestion response shape")
            val rows = arr(at(root, 0, 1))
                ?: throw IOException("Unexpected Google suggestion response shape")
            val places = mutableListOf<PlaceCandidate>()
            val queries = mutableListOf<String>()
            for (row in rows) {
                val block = (row as? List<*>)?.firstOrNull { element ->
                    val first = (element as? List<*>)?.firstOrNull()
                    (first as? List<*>)?.firstOrNull() is String
                } as? List<*> ?: continue
                val title = gstr(at(block, 0, 0))?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val primary = gstr(at(block, 1, 0))?.trim()?.takeIf { it.isNotEmpty() } ?: title
                val secondary = gstr(at(block, 2, 0))?.trim()?.takeIf { it.isNotEmpty() }
                val lat = gdbl(at(block, 11, 2)) ?: gdbl(at(block, 13, 0, 3, 2))
                val lng = gdbl(at(block, 11, 3)) ?: gdbl(at(block, 13, 0, 3, 3))
                if (lat == null || lng == null) {
                    queries.add(title)
                    continue
                }
                val fid = gstr(at(block, 13, 0, 0))?.takeIf { FEATURE_ID_RE.matches(it) }
                val id = fid ?: String.format(Locale.US, "suggest:%.5f,%.5f", lat, lng)
                val subtitle = if (secondary == primary) "" else secondary.orEmpty()
                places.add(
                    PlaceCandidate(
                        id = id,
                        title = primary,
                        subtitle = subtitle,
                        location = GeoPoint(lat, lng)
                    )
                )
            }
            val query = gstr(at(root, 0, 0)).orEmpty()
            return SuggestResult(closeMatchesFirst(places, query), queries)
        }

        private fun searchEntries(root: Any?): List<Any?> {
            val results = arr(atPath(root, SEARCH_RESULTS_PATH))?.takeIf { it.isNotEmpty() }
            if (results != null) return results
            atThisPlaceEntries(root)?.let { return it }
            singleEntry(root)?.let { return it }
            return emptyList()
        }

        private fun singleEntry(root: Any?): List<Any?>? {
            val node = atPath(root, SEARCH_SINGLE_PATH) ?: return null
            val entry = listOf(null, node)
            return if (gstr(field(entry, "name")) == null) null else listOf(entry)
        }

        private fun atThisPlaceEntries(root: Any?): List<Any?>? {
            val list = arr(atPath(root, SEARCH_AT_THIS_PLACE_PATH)) ?: return null
            val entries = list.mapNotNull { item ->
                val node = at(item, 0) ?: return@mapNotNull null
                val entry = listOf(null, node)
                if (gstr(field(entry, "name")) == null) null else entry
            }
            return entries.ifEmpty { null }
        }

        private fun toSearchCandidate(entry: Any?, near: GeoPoint): PlaceCandidate? {
            val name = gstr(field(entry, "name"))?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val lat = gdbl(field(entry, "lat")) ?: return null
            val lng = gdbl(field(entry, "lng")) ?: return null
            val fid = gstr(field(entry, "featureId"))?.takeIf { it.isNotEmpty() }
            val placeId = gstr(field(entry, "placeId"))?.takeIf { it.isNotEmpty() }
            val id = "g:" + (fid ?: placeId ?: "$name|${(lat * 1e4).toInt()}|${(lng * 1e4).toInt()}")
            val category = gstr(field(entry, "category"))?.trim()?.takeIf { it.isNotEmpty() }
            val components = arr(field(entry, "addressComponents"))
                ?.mapNotNull { gstr(it) }
                ?.filter { !it.equals(name, ignoreCase = true) }
            val joined = components?.joinToString(", ")?.takeIf { it.isNotEmpty() }
            val rawAddress = gstr(field(entry, "address"))?.takeIf { it.isNotBlank() } ?: joined
            val address = rawAddress?.let { stripNamePrefix(it, name) }
            val subtitle = listOfNotNull(address, category)
                .joinToString(", ")
                .ifBlank { String.format(Locale.US, "%.4f, %.4f", lat, lng) }
            return PlaceCandidate(
                id = id,
                title = name,
                subtitle = subtitle,
                location = GeoPoint(lat, lng)
            )
        }

        private fun field(entry: Any?, key: String): Any? {
            val path = SEARCH_PATHS[key] ?: return null
            return atPath(entry, path)
        }

        private val SEARCH_RESULTS_PATH = listOf(64)
        private val SEARCH_SINGLE_PATH = listOf(0, 1, 0, 14)
        private val SEARCH_AT_THIS_PLACE_PATH = listOf(0, 1, 0, 14, 68)
        private val SEARCH_PATHS: Map<String, List<Int>> = mapOf(
            "name" to listOf(1, 11),
            "lat" to listOf(1, 9, 2),
            "lng" to listOf(1, 9, 3),
            "address" to listOf(1, 39),
            "addressComponents" to listOf(1, 2),
            "category" to listOf(1, 13, 0),
            "featureId" to listOf(1, 10),
            "placeId" to listOf(1, 78)
        )

        /** "Safeway, 1451 W Covell Blvd" reads the name twice; drop the prefix. */
        fun stripNamePrefix(address: String, name: String): String {
            if (name.isEmpty() || !address.lowercase(Locale.US).startsWith(name.lowercase(Locale.US))) {
                return address
            }
            val rest = address.substring(name.length)
            rest.firstOrNull()?.let { if (it.isLetterOrDigit()) return address }
            val trimmed = rest.trimStart(' ')
            trimmed.firstOrNull()?.let { if (!it.isDigit() && it !in ",·–-") return address }
            val out = trimmed.trimStart(',', '·', '–', '-', ' ')
            return out.ifEmpty { address }
        }

        private val FEATURE_ID_RE = Regex("^0x[0-9a-f]+:0x[0-9a-f]+$")

        private fun closeMatchesFirst(
            places: List<PlaceCandidate>,
            query: String
        ): List<PlaceCandidate> {
            val q = words(query)
            if (q.isEmpty()) return places
            fun tier(place: PlaceCandidate): Int {
                val n = words(place.title)
                val hits = q.withIndex().count { (index, word) ->
                    word in n || (index == q.size - 1 && n.any { it.startsWith(word) })
                }
                if (hits == q.size && hits == n.size) return 0
                val share = hits.toDouble() / q.size
                return if (share >= 0.6) 1 else if (share > 0) 2 else 3
            }
            return places.withIndex()
                .sortedWith(compareBy({ tier(it.value) }, { it.index }))
                .map { it.value }
        }

        private fun words(value: String): List<String> =
            value.lowercase(Locale.US)
                .replace("'", "")
                .replace("’", "")
                .split(Regex("[^\\p{L}\\p{N}]+"))
                .filter { it.isNotEmpty() && it !in setOf("the", "and", "of") }

        private fun unwrapSuggestPayload(body: String): String? {
            val start = body.indexOf('{')
            if (start < 0) return null
            var depth = 0
            var inString = false
            var escape = false
            var end = -1
            var i = start
            while (i < body.length) {
                val c = body[i]
                if (inString) {
                    if (escape) {
                        escape = false
                    } else if (c == '\\') {
                        escape = true
                    } else if (c == '"') {
                        inString = false
                    }
                } else if (c == '"') {
                    inString = true
                } else if (c == '{') {
                    depth++
                } else if (c == '}') {
                    depth--
                    if (depth == 0) {
                        end = i
                        break
                    }
                }
                i++
            }
            if (end < 0) return null
            val outer = parsePlainJson(body.substring(start, end + 1)) as? Map<*, *> ?: return null
            return outer["d"] as? String
        }

        private fun parseGoogleJson(body: String): Any? =
            parsePlainJson(stripXssi(body))

        private fun stripXssi(body: String): String {
            for (guard in listOf(")]}'\n", ")]}',\n", ")]}'", ")]}", "while(1);", "for(;;);")) {
                if (body.startsWith(guard)) return body.substring(guard.length).trim('\n', '\r')
            }
            return body
        }

        private fun parsePlainJson(text: String): Any? {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return null
            return try {
                val value = JSONTokener(trimmed).nextValue()
                if (value == null || value == JSONObject.NULL) null else toPlain(value)
            } catch (_: Exception) {
                null
            }
        }

        private fun toPlain(value: Any?): Any? = when (value) {
            null, JSONObject.NULL -> null
            is JSONObject -> {
                val map = LinkedHashMap<String, Any?>()
                val keys = value.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    map[key] = toPlain(value.opt(key))
                }
                map
            }
            is JSONArray -> (0 until value.length()).map { toPlain(value.opt(it)) }
            else -> value
        }

        private fun at(value: Any?, vararg path: Int): Any? {
            var current = value
            for (index in path) {
                val list = current as? List<*> ?: return null
                if (index < 0 || index >= list.size) return null
                current = list[index]
            }
            return current
        }

        private fun atPath(value: Any?, path: List<Int>): Any? =
            at(value, *path.toIntArray())

        private fun arr(value: Any?): List<Any?>? = value as? List<*>

        private fun gstr(value: Any?): String? = when (value) {
            is String -> value
            is Number -> value.toString()
            else -> null
        }

        private fun gdbl(value: Any?): Double? = when (value) {
            is Number -> value.toDouble()
            is String -> value.toDoubleOrNull()
            else -> null
        }

        private fun encodeGoogle(value: String): String {
            val out = StringBuilder()
            for (byte in value.toByteArray(Charsets.UTF_8)) {
                val code = byte.toInt() and 0xff
                val ch = code.toChar()
                if (code < 0x80 && (ch.isLetterOrDigit() || ch in "-._~!$'()*,;:@/")) {
                    out.append(ch)
                } else {
                    out.append(String.format(Locale.US, "%%%02X", code))
                }
            }
            return out.toString()
        }
    }
}

data class SuggestResult(
    val places: List<PlaceCandidate> = emptyList(),
    val queries: List<String> = emptyList()
)

/**
 * Tries Google web search/autocomplete first when allowed, then falls back to
 * Photon/OpenStreetMap on any error, timeout, empty answer or changed shape.
 */
object GooglePlaceSearchRouter {
    suspend fun searchPlaces(
        google: GoogleWebSearch,
        useGoogle: Boolean,
        autocomplete: Boolean,
        query: String,
        near: GeoPoint,
        restrictToLocalBox: Boolean,
        photonSearch: suspend (String, GeoPoint, Boolean) -> Result<List<PlaceCandidate>>
    ): Result<List<PlaceCandidate>> {
        if (useGoogle && !restrictToLocalBox) {
            val googleResult = if (autocomplete) {
                google.suggest(query, near, spanMeters = 50_000.0).map { it.places }
            } else {
                google.search(query, near, spanMeters = 50_000.0).map { it }
            }
            val places = googleResult.getOrNull()
            if (googleResult.isSuccess && !places.isNullOrEmpty()) {
                return Result.success(places)
            }
        }
        return photonSearch(query, near, restrictToLocalBox)
    }
}

/** Builds the `pb` parameter for Google's `/search?tbm=map` (port of Vela's SearchPb). */
internal object SearchPb {
    const val MIN_SPAN_METERS = 1_000.0
    const val TEMPLATE = "!1s{QUERY}!4m8!1m3!1d25229.167291701906!2d{LNG}!3d{LAT}!3m2!1i1024!2i768!4f13.1!7i20!10b1!" +
        "12m52!1m5!18b1!30b1!31m1!1b1!34e1!2m4!5m1!6e2!20e3!39b1!6m25!32i1!49b1!63m0!66b1!85b1!114b" +
        "1!149b1!206b1!209b1!212b1!216b1!222b1!223b1!232b1!234b1!235b1!244b1!246b1!250b1!253b1!260b" +
        "1!266b1!273b1!281b1!291m0!10b1!12b1!13b1!14b1!16b1!17m1!3e1!20m3!5e2!6b1!14b1!46m1!1b0!96b" +
        "1!99b1!19m4!2m3!1i360!2i120!4i8!20m57!2m2!1i203!2i100!3m2!2i4!5b1!6m6!1m2!1i86!2i86!1m2!1i" +
        "408!2i240!7m33!1m3!1e1!2b0!3e3!1m3!1e2!2b1!3e2!1m3!1e2!2b0!3e3!1m3!1e8!2b0!3e3!1m3!1e10!2b" +
        "0!3e3!1m3!1e10!2b1!3e2!1m3!1e10!2b0!3e4!1m3!1e9!2b1!3e2!2b1!9b0!15m8!1m7!1m2!1m1!1e2!2m2!1" +
        "i195!2i195!3i20!15i9937!24m107!1m25!13m9!2b1!3b1!4b1!6i1!8b1!9b1!14b1!20b1!25b1!18m14!3b1!" +
        "4b1!5b1!6b1!13b1!14b1!17b1!21b1!22b1!32b1!33m1!1b1!34b1!36e2!10m1!8e3!11m1!3e1!17b1!20m2!1" +
        "e3!1e6!24b1!25b1!26b1!27b1!29b1!30m1!2b1!36b1!37b1!39m3!2m2!2i1!3i1!43b1!52b1!54m1!1b1!55b" +
        "1!56m1!1b1!61m2!1m1!1e1!65m5!3m4!1m3!1m2!1i224!2i298!72m22!1m8!2b1!5b1!7b1!12m4!1b1!2b1!4m" +
        "1!1e1!4b1!8m10!1m6!4m1!1e1!4m1!1e3!4m1!1e4!3sother_user_google_review_posts__and__hotel_an" +
        "d_vr_partner_review_posts!6m1!1e1!9b1!89b1!90m2!1m1!1e2!98m3!1b1!2b1!3b1!103b1!113b1!114m3" +
        "!1b1!2m1!1b1!117b1!122m1!1b1!126b1!127b1!128m1!1b0!26m4!2m3!1i80!2i92!4i8!30m28!1m6!1m2!1i" +
        "0!2i0!2m2!1i530!2i768!1m6!1m2!1i974!2i0!2m2!1i1024!2i768!1m6!1m2!1i0!2i0!2m2!1i1024!2i20!1" +
        "m6!1m2!1i0!2i748!2m2!1i1024!2i768!34m19!2b1!3b1!4b1!6b1!8m6!1b1!3b1!4b1!5b1!6b1!7b1!9b1!12" +
        "b1!14b1!20b1!23b1!25b1!26b1!31b1!37m1!1e81!42b1!49m10!3b1!6m2!1b1!2b1!7m2!1e3!2b1!8b1!9b1!" +
        "10e2!50m3!2e2!3m1!3b1!61b1!67m5!7b1!10b1!14b1!15m1!1b0!69i782!77b1"

    fun build(query: String, center: GeoPoint, spanMeters: Double? = null, offset: Int = 0): String {
        var pb = TEMPLATE.replace("{QUERY}", query.replace("!", " ").trim())
            .replace("{LNG}", plain(center.longitude))
            .replace("{LAT}", plain(center.latitude))
        if (spanMeters != null) {
            Regex("!1d[0-9.]+").find(pb)?.let { match ->
                pb = pb.replaceRange(match.range, "!1d${spanMeters.coerceIn(MIN_SPAN_METERS, 500_000.0)}")
            }
        }
        if (offset > 0) {
            val index = pb.indexOf("!7i20")
            if (index >= 0) {
                pb = pb.substring(0, index) + "!7i20!8i$offset" + pb.substring(index + 5)
            }
        }
        return pb
    }
}

/** Builds the search-as-you-type `pb` (port of Vela's suggest payload). */
internal object SuggestPb {
    const val TEMPLATE = "!2i5!4m12!1m3!1d{SPAN}!2d{LNG}!3d{LAT}!2m3!1f0!2f0!3f0!3m2!1i1024!2i768!4f13.1" +
        "!7i20!10b1!12m6!1m2!18b1!30b1!2m2!1i203!2i100!19m4!1m3!1i1!2i1!3i1!20m1!1e1"

    fun build(query: String, near: GeoPoint, spanMeters: Double): String {
        val pb = TEMPLATE
            .replace("{SPAN}", spanMeters.toString())
            .replace("{LNG}", plain(near.longitude))
            .replace("{LAT}", plain(near.latitude))
        return pb
    }
}

private fun plain(value: Double): String {
    val text = String.format(Locale.US, "%.6f", value)
    return text.trimEnd('0').trimEnd('.').ifEmpty { "0" }
}
