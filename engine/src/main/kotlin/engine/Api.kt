package engine

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.Executors

@Serializable
data class SourceDto(
    val id: String,
    val name: String,
    val lang: String,
    val baseUrl: String,
    val supportsLatest: Boolean,
    val pkg: String,
)

@Serializable
data class ExtensionDto(
    val pkg: String,
    val name: String,
    val version: String,
    val lib: String?,
    val nsfw: Boolean,
    val sources: List<SourceDto>,
)

@Serializable
data class AnimeDto(
    val url: String,
    val title: String,
    val thumbnailUrl: String? = null,
    val description: String? = null,
    val genre: String? = null,
    val status: Int = 0,
    val author: String? = null,
    val artist: String? = null,
)

@Serializable
data class PageDto(val animes: List<AnimeDto>, val hasNextPage: Boolean)

@Serializable
data class EpisodeDto(
    val url: String,
    val name: String,
    val episodeNumber: Float,
    val dateUpload: Long,
    val scanlator: String? = null,
)

@Serializable
data class TrackDto(val url: String, val lang: String)

@Serializable
data class VideoDto(
    val url: String,
    val quality: String,
    val headers: Map<String, String>,
    val subtitles: List<TrackDto>,
)

@Serializable
data class InstallBody(val apkUrl: String, val pkg: String)

@Serializable
data class ItemBody(val url: String, val title: String = "", val name: String = "")

@Serializable
data class ErrorDto(val error: String)

private val json =
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

private const val OK = "{\"ok\":true}"
private val HEALTH = "{\"ok\":true,\"version\":\"$ENGINE_VERSION\"}"
private const val MAX_BODY_BYTES = 64 * 1024

private fun SAnime.dto() = AnimeDto(url, title, thumbnail_url, description, genre, status, author, artist)

private fun AnimesPage.dto() = PageDto(animes.map { it.dto() }, hasNextPage)

private class HttpError(val status: Int, message: String) : Exception(message)

/**
 * The engine's API: JSON over HTTP on the loopback interface only, every request carrying
 * the bearer token the app generated. The app is the only client; it maps these shapes onto
 * its own AnimeSource contract.
 */
class Api(private val extensions: Extensions, private val token: String) {
    fun start(port: Int): HttpServer {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0)
        server.executor = Executors.newFixedThreadPool(16)
        server.createContext("/") { exchange -> exchange.use { handle(it) } }
        server.start()
        return server
    }

    private fun authorised(exchange: HttpExchange): Boolean {
        val given = exchange.requestHeaders.getFirst("Authorization")?.removePrefix("Bearer ") ?: return false
        return MessageDigest.isEqual(given.toByteArray(), token.toByteArray())
    }

    private fun handle(exchange: HttpExchange) {
        val (status, body) =
            try {
                if (!authorised(exchange)) throw HttpError(401, "Unauthorised")
                200 to route(exchange.requestMethod, exchange.requestURI.rawPath.trim('/').split('/'), exchange)
            } catch (error: HttpError) {
                error.status to errorJson(error.message)
            } catch (error: ExtensionError) {
                400 to errorJson(error.message)
            } catch (error: Throwable) {
                // The extension's own failure: site down, layout changed, a missing Android class.
                502 to errorJson("${error::class.simpleName}: ${error.message}")
            }
        val bytes = body.toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.write(bytes)
    }

    private fun errorJson(message: String?) = json.encodeToString(ErrorDto.serializer(), ErrorDto(message.orEmpty()))

    private fun query(exchange: HttpExchange): Map<String, String> =
        exchange.requestURI.rawQuery
            .orEmpty()
            .split('&')
            .filter { '=' in it }
            .associate {
                val (key, value) = it.split('=', limit = 2)
                URLDecoder.decode(key, Charsets.UTF_8) to URLDecoder.decode(value, Charsets.UTF_8)
            }

    private fun <T> body(
        exchange: HttpExchange,
        serializer: KSerializer<T>,
    ): T =
        runCatching { json.decodeFromString(serializer, exchange.requestBody.readNBytes(MAX_BODY_BYTES).decodeToString()) }
            .getOrElse { throw HttpError(400, "Invalid request body") }

    private fun sourceOf(id: String): AnimeCatalogueSource =
        id.toLongOrNull()?.let { extensions.source(it) } ?: throw HttpError(404, "No installed source $id")

    private fun page(exchange: HttpExchange) = query(exchange)["page"]?.toIntOrNull()?.coerceIn(1, 10_000) ?: 1

    private fun extensionJson(pkg: String): ExtensionDto {
        val (ext, sources) = extensions.list().first { it.first.pkg == pkg }
        return ExtensionDto(ext.pkg, ext.name, ext.version, ext.lib, ext.nsfw, sources.map { it.dto(ext.pkg) })
    }

    private fun route(
        method: String,
        path: List<String>,
        exchange: HttpExchange,
    ): String =
        when {
            method == "GET" && path == listOf("health") -> HEALTH
            method == "GET" && path == listOf("extensions") ->
                json.encodeToString(
                    ListSerializer(ExtensionDto.serializer()),
                    extensions.list().map { extensionJson(it.first.pkg) },
                )
            method == "POST" && path == listOf("extensions") -> {
                val install = body(exchange, InstallBody.serializer())
                val installed = extensions.install(install.apkUrl, install.pkg)
                json.encodeToString(ExtensionDto.serializer(), extensionJson(installed.pkg))
            }
            method == "DELETE" && path.size == 2 && path[0] == "extensions" -> {
                extensions.remove(path[1])
                OK
            }
            path.size == 3 && path[0] == "sources" -> sourceRoute(method, sourceOf(path[1]), path[2], exchange)
            else -> throw HttpError(404, "Not found")
        }

    private fun AnimeCatalogueSource.dto(pkg: String) =
        SourceDto(id.toString(), name, lang, (this as? AnimeHttpSource)?.baseUrl.orEmpty(), supportsLatest, pkg)

    private fun sourceRoute(
        method: String,
        source: AnimeCatalogueSource,
        action: String,
        exchange: HttpExchange,
    ): String =
        runBlocking {
            when {
                method == "GET" && action == "popular" ->
                    json.encodeToString(PageDto.serializer(), source.getPopularAnime(page(exchange)).dto())
                method == "GET" && action == "latest" ->
                    json.encodeToString(PageDto.serializer(), source.getLatestUpdates(page(exchange)).dto())
                method == "GET" && action == "search" -> {
                    val result = source.getSearchAnime(page(exchange), query(exchange)["q"].orEmpty(), AnimeFilterList())
                    json.encodeToString(PageDto.serializer(), result.dto())
                }
                method == "POST" && action == "details" -> {
                    val item = body(exchange, ItemBody.serializer())
                    val anime =
                        SAnime.create().apply {
                            url = item.url
                            title = item.title
                        }
                    val details = source.getAnimeDetails(anime)
                    details.url = item.url
                    if (!details.isTitleInitialized()) details.title = item.title
                    json.encodeToString(AnimeDto.serializer(), details.dto())
                }
                method == "POST" && action == "episodes" -> {
                    val item = body(exchange, ItemBody.serializer())
                    val anime =
                        SAnime.create().apply {
                            url = item.url
                            title = item.title
                        }
                    val episodes =
                        source.getEpisodeList(anime).map {
                            EpisodeDto(it.url, it.name, it.episode_number, it.date_upload, it.scanlator)
                        }
                    json.encodeToString(ListSerializer(EpisodeDto.serializer()), episodes)
                }
                method == "POST" && action == "videos" -> {
                    val item = body(exchange, ItemBody.serializer())
                    val episode =
                        SEpisode.create().apply {
                            url = item.url
                            name = item.name
                        }
                    val videos =
                        videosOf(source, episode).filter { it.videoUrl.isNotBlank() }.map { video ->
                            VideoDto(
                                url = video.videoUrl,
                                quality = video.videoTitle,
                                headers = video.headers?.toMultimap()?.mapValues { it.value.joinToString(", ") }.orEmpty(),
                                subtitles = video.subtitleTracks.map { TrackDto(it.url, it.lang) },
                            )
                        }
                    json.encodeToString(ListSerializer(VideoDto.serializer()), videos)
                }
                else -> throw HttpError(404, "Not found")
            }
        }
}

/** SAnime.title is lateinit in the implementation; a details page may never set it. */
private fun SAnime.isTitleInitialized(): Boolean = runCatching { title.isNotEmpty() }.getOrDefault(false)
