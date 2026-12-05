package engine

import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimeRelation
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SAnimeEpisodeUpdate
import eu.kanade.tachiyomi.animesource.model.SAnimeSeasonUpdate
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.ResolvableAnimeSource
import eu.kanade.tachiyomi.animesource.online.UriType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Headers
import rx.Observable
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ApiTest {
    private val token = "0123456789abcdef0123456789abcdef"
    private val client = HttpClient.newHttpClient()
    private val json = Json { ignoreUnknownKeys = true }

    private class FakeSelect : AnimeFilter.Select<String>("Season", arrayOf("All", "Spring", "Fall"), 0)

    private class FakeSource : AnimeCatalogueSource, ResolvableAnimeSource {
        override val id: Long = 4242L
        override val name: String = "DemoAnime"
        override val lang: String = "en"
        override val supportsLatest: Boolean = true
        override val supportsRelatedAnime: Boolean = true

        var lastSearchQuery: String = ""
        var lastSeasonIndex: Int = -1
        var throwStackOverflowOnPopular: Boolean = false
        var popularCalls: Int = 0

        override fun getFilterList(): AnimeFilterList = AnimeFilterList(FakeSelect())

        @Deprecated("Deprecated in interface")
        override fun fetchPopularAnime(page: Int): Observable<AnimesPage> = throw UnsupportedOperationException()

        @Deprecated("Deprecated in interface")
        override fun fetchSearchAnime(page: Int, query: String, filters: AnimeFilterList): Observable<AnimesPage> =
            throw UnsupportedOperationException()

        @Deprecated("Deprecated in interface")
        override fun fetchLatestUpdates(page: Int): Observable<AnimesPage> = throw UnsupportedOperationException()

        override suspend fun getPopularAnime(page: Int): AnimesPage {
            if (throwStackOverflowOnPopular) throw StackOverflowError("regex backtracking")
            popularCalls++
            return AnimesPage(
                listOf(
                    SAnime.create().apply {
                        url = "/anime/1"
                        title = "Demo Show"
                    },
                ),
                hasNextPage = false,
            )
        }

        override suspend fun getLatestUpdates(page: Int) = getPopularAnime(page)

        override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage {
            lastSearchQuery = query
            lastSeasonIndex = (filters.firstOrNull() as? FakeSelect)?.state ?: -1
            return getPopularAnime(page)
        }

        // Tests lib 17 fallback: leave deprecated getAnimeDetails/getEpisodeList throwing UnsupportedOperationException.
        override suspend fun getAnimeEpisodeUpdate(
            anime: SAnime,
            episodes: List<SEpisode>,
            fetchDetails: Boolean,
            fetchEpisodes: Boolean,
        ): SAnimeEpisodeUpdate {
            // Deliberately leave `title` and `url` unset to test lateinit guards.
            val details =
                SAnime.create().apply {
                    description = "Great show"
                    background_url = "https://img.example/bg.jpg"
                }
            val ep =
                SEpisode.create().apply {
                    url = "/ep/1"
                    name = "Episode 1"
                    episode_number = 1f
                    fillermark = true
                    summary = "Pilot"
                }
            return SAnimeEpisodeUpdate(details, listOf(ep))
        }

        override suspend fun getAnimeSeasonUpdate(
            anime: SAnime,
            seasons: List<SAnime>,
            fetchDetails: Boolean,
            fetchSeasons: Boolean,
        ): SAnimeSeasonUpdate =
            SAnimeSeasonUpdate(
                anime,
                listOf(
                    SAnime.create().apply {
                        url = "/season/1"
                        title = "Season 1"
                        season_number = 1.0
                    },
                ),
            )

        override suspend fun getRelatedAnimeList(anime: SAnime): List<AnimeRelation> =
            listOf(
                AnimeRelation(
                    "Sequel",
                    listOf(
                        SAnime.create().apply {
                            url = "/anime/2"
                            title = "Demo Show 2"
                        },
                    ),
                ),
            )

        override suspend fun getHosterList(episode: SEpisode): List<Hoster> =
            listOf(
                Hoster(
                    hosterName = "Primary",
                    videoList =
                        listOf(
                            Video(
                                videoUrl = "https://cdn.example/ep1.m3u8",
                                videoTitle = "1080p",
                                resolution = 1080,
                                bitrate = 4500,
                                headers = Headers.headersOf("Referer", "https://demo.example/"),
                                preferred = true,
                                subtitleTracks = listOf(Track("https://cdn.example/en.vtt", "English")),
                                audioTracks = listOf(Track("https://cdn.example/jpn.m3u8", "Japanese")),
                                timestamps = listOf(TimeStamp(10.0, 100.0, "OP", ChapterType.Opening)),
                                initialized = true,
                            ),
                        ),
                ),
            )

        override fun getUriType(uri: String): UriType = if (uri.contains("/anime/")) UriType.Anime else UriType.Unknown

        override suspend fun getAnime(uri: String): SAnime =
            SAnime.create().apply {
                url = "/anime/99"
                title = "Resolved Title"
            }

        override suspend fun getEpisode(uri: String): SEpisode? = null
    }

    private class FakeStore(val source: FakeSource) : ExtensionStore {
        override val localServers = LocalHttpServers()
        private val ext = InstalledExtension("eu.kanade.demo", "Demo", "1.0.0", "17.0", "eu.kanade.demo.Demo", false)
        private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        override fun list() = listOf(ext to listOf<AnimeCatalogueSource>(source))
        override fun source(id: Long) = if (id == source.id) source else null
        override fun packageOf(sourceId: Long) = if (sourceId == source.id) ext.pkg else null
        override fun install(apkUrl: String, expectedPkg: String) = ext
        override fun remove(pkg: String) = Unit
        override fun reload(pkg: String) = listOf<AnimeCatalogueSource>(source)
        override fun icon(pkg: String) = if (pkg == ext.pkg) ExtensionIcon(png, "image/png") else null
        override fun hasIcon(pkg: String) = pkg == ext.pkg
        override fun loadErrors(): Map<String, String> = emptyMap()
    }

    private fun withServer(block: (baseUrl: String, source: FakeSource) -> Unit) {
        val source = FakeSource()
        val store = FakeStore(source)
        val server = Api(store, token).start(0)
        try {
            block("http://127.0.0.1:${server.address.port}", source)
        } finally {
            server.stop(0)
            store.localServers.stopAll()
        }
    }

    private fun request(
        baseUrl: String,
        method: String,
        path: String,
        body: String? = null,
        authHeader: String? = "Bearer $token",
    ): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI("$baseUrl$path"))
        if (authHeader != null) builder.header("Authorization", authHeader)
        when (method) {
            "GET" -> builder.GET()
            "DELETE" -> builder.DELETE()
            "POST" -> builder.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body ?: "{}"))
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    @Test
    fun `enforces strict Bearer authorization and returns rich health`() = withServer { baseUrl, _ ->
        assertEquals(401, request(baseUrl, "GET", "/health", authHeader = null).statusCode())
        assertEquals(401, request(baseUrl, "GET", "/health", authHeader = token).statusCode()) // missing "Bearer " prefix
        assertEquals(401, request(baseUrl, "GET", "/health", authHeader = "Bearer wrong").statusCode())

        val ok = request(baseUrl, "GET", "/health")
        assertEquals(200, ok.statusCode())
        val obj = json.parseToJsonElement(ok.body()).jsonObject
        assertEquals(true, obj["ok"]?.jsonPrimitive?.content?.toBoolean())
        assertEquals("1", obj["extensions"]?.jsonPrimitive?.content)
        assertEquals("1", obj["sources"]?.jsonPrimitive?.content)
        assertTrue(obj["capabilities"]!!.jsonArray.any { it.jsonPrimitive.content == "filters" })
        assertTrue(obj["capabilities"]!!.jsonArray.any { it.jsonPrimitive.content == "audioTracks" })
    }

    @Test
    fun `serves filters, filtered search, details fallback, videos with audioTracks, seasons, related, resolve-url, and icons`() =
        withServer { baseUrl, source ->
            val filtersResp = request(baseUrl, "GET", "/sources/4242/filters")
            assertEquals(200, filtersResp.statusCode())
            assertTrue(filtersResp.body().contains("\"type\":\"select\""))

            val searchResp =
                request(
                    baseUrl,
                    "POST",
                    "/sources/4242/search?page=2",
                    body = """{"query":"frieren","filters":[{"position":0,"selectState":2}]}""",
                )
            assertEquals(200, searchResp.statusCode())
            assertEquals("frieren", source.lastSearchQuery)
            assertEquals(2, source.lastSeasonIndex)

            val detailsResp =
                request(
                    baseUrl,
                    "POST",
                    "/sources/4242/details",
                    body = """{"url":"/anime/1","title":"Fallback Title","thumbnailUrl":"https://img.example/thumb.jpg"}""",
                )
            assertEquals(200, detailsResp.statusCode())
            val details = json.parseToJsonElement(detailsResp.body()).jsonObject
            assertEquals("/anime/1", details["url"]?.jsonPrimitive?.content)
            assertEquals("Fallback Title", details["title"]?.jsonPrimitive?.content)
            assertEquals("https://img.example/thumb.jpg", details["thumbnailUrl"]?.jsonPrimitive?.content)
            assertEquals("https://img.example/bg.jpg", details["backgroundUrl"]?.jsonPrimitive?.content)

            val episodesResp = request(baseUrl, "POST", "/sources/4242/episodes", body = """{"url":"/anime/1"}""")
            assertEquals(200, episodesResp.statusCode())
            assertTrue(episodesResp.body().contains("\"filler\":true"))

            val videosResp = request(baseUrl, "POST", "/sources/4242/videos", body = """{"url":"/ep/1","name":"Ep 1"}""")
            assertEquals(200, videosResp.statusCode())
            val video = json.parseToJsonElement(videosResp.body()).jsonArray[0].jsonObject
            assertEquals("https://cdn.example/ep1.m3u8", video["url"]?.jsonPrimitive?.content)
            assertEquals("true", video["preferred"]?.jsonPrimitive?.content)
            assertEquals("1080", video["resolution"]?.jsonPrimitive?.content)
            assertEquals("Primary", video["hoster"]?.jsonPrimitive?.content)
            assertEquals(1, video["audioTracks"]!!.jsonArray.size)
            assertEquals(1, video["timestamps"]!!.jsonArray.size)

            assertEquals(200, request(baseUrl, "POST", "/sources/4242/seasons", body = """{"url":"/anime/1"}""").statusCode())
            assertEquals(200, request(baseUrl, "POST", "/sources/4242/related", body = """{"url":"/anime/1"}""").statusCode())

            val resolveResp =
                request(baseUrl, "POST", "/sources/4242/resolve-url", body = """{"url":"https://demo.example/anime/99"}""")
            assertEquals(200, resolveResp.statusCode())
            assertTrue(resolveResp.body().contains("Resolved Title"))

            val iconResp = request(baseUrl, "GET", "/extensions/eu.kanade.demo/icon")
            assertEquals(200, iconResp.statusCode())
            assertEquals("image/png", iconResp.headers().firstValue("Content-Type").orElse(""))
        }

    @Test
    fun `returns 413 on oversized request body and 400 on invalid json or malformed percent encoding`() =
        withServer { baseUrl, _ ->
            val hugeBody = "{\"url\":\"" + "a".repeat(140_000) + "\"}"
            assertEquals(413, request(baseUrl, "POST", "/sources/4242/details", body = hugeBody).statusCode())
            assertEquals(400, request(baseUrl, "POST", "/sources/4242/details", body = "{not-json").statusCode())
            assertEquals(404, request(baseUrl, "GET", "/sources/999999/popular").statusCode())

            // Send raw HTTP request with malformed %ZZ escape bypassing Java's URI client validator.
            val port = URI(baseUrl).port
            java.net.Socket("127.0.0.1", port).use { socket ->
                val rawReq =
                    "GET /sources/4242/search?q=%ZZ HTTP/1.1\r\n" +
                        "Host: 127.0.0.1:$port\r\n" +
                        "Authorization: Bearer $token\r\n" +
                        "Connection: close\r\n\r\n"
                socket.getOutputStream().write(rawReq.toByteArray(Charsets.US_ASCII))
                socket.getOutputStream().flush()
                val statusLine = socket.getInputStream().bufferedReader().readLine().orEmpty()
                assertTrue(statusLine.contains(" 400 "), "Expected 400 response, got: $statusLine")
            }
        }

    @Test
    fun `reuses popular pages until fresh is asked for and answers first-mode videos`() =
        withServer { baseUrl, source ->
            assertEquals(200, request(baseUrl, "GET", "/sources/4242/popular?page=1").statusCode())
            assertEquals(200, request(baseUrl, "GET", "/sources/4242/popular?page=1").statusCode())
            assertEquals(1, source.popularCalls)
            assertEquals(200, request(baseUrl, "GET", "/sources/4242/popular?page=2").statusCode())
            assertEquals(2, source.popularCalls)
            assertEquals(200, request(baseUrl, "GET", "/sources/4242/popular?page=1&fresh=1").statusCode())
            assertEquals(3, source.popularCalls)

            val first = request(baseUrl, "POST", "/sources/4242/videos?first=1", body = """{"url":"/ep/1","name":"Ep 1"}""")
            assertEquals(200, first.statusCode())
            assertEquals(1, json.parseToJsonElement(first.body()).jsonArray.size)
        }

    @Test
    fun `response cache expires entries and drops one source at a time`() {
        var now = 0L
        val cache = ResponseCache(ttlMs = 1_000, maxEntries = 3, now = { now })
        cache.put("1|popular|1", "a")
        cache.put("2|popular|1", "b")
        assertEquals("a", cache.get("1|popular|1"))
        cache.dropSource(1)
        assertEquals(null, cache.get("1|popular|1"))
        assertEquals("b", cache.get("2|popular|1"))
        now = 1_000
        assertEquals(null, cache.get("2|popular|1"))
        repeat(4) { cache.put("3|latest|$it", "x") }
        assertEquals("x", cache.get("3|latest|3"))
        assertEquals(null, ResponseCache(ttlMs = 0).apply { put("1|a", "x") }.get("1|a"))
    }

    @Test
    fun `returns 502 json instead of dropping socket when an extension triggers StackOverflowError`() =
        withServer { baseUrl, source ->
            source.throwStackOverflowOnPopular = true
            val resp = request(baseUrl, "GET", "/sources/4242/popular")
            assertEquals(502, resp.statusCode())
            assertTrue(resp.body().contains("StackOverflowError"))
        }
}
