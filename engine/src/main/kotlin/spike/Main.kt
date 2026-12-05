package spike

import engine.LocalHttpServers
import engine.bootstrapSuwayomi
import engine.fixConvertedJarBytecode
import engine.listSourcePreferences
import engine.resolveEpisodeVideos
import engine.serializeFilters
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.AnimeSourceFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import suwayomi.tachidesk.manga.impl.util.PackageTools
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.div
import kotlin.io.path.writeBytes
import kotlin.system.exitProcess

private const val STEP_TIMEOUT_MS = 35_000L

private data class ProbeSummary(
    val target: String,
    val pkg: String?,
    val lib: String?,
    val loadOk: Boolean,
    val popularCount: Int?,
    val detailsOk: Boolean?,
    val episodesCount: Int?,
    val videosCount: Int?,
    val failure: String?,
)

/**
 * End-to-end extension probe: loads one or more Aniyomi anime extension APKs (file paths or
 * http(s) URLs) on the JVM through the engine's Android compatibility layer, then exercises
 * manifest parsing, dex2jar + bytecode repair, class loading, filters, preferences, popular
 * anime, anime details, episodes, and video resolution, printing where anything breaks.
 */
fun main(args: Array<String>) {
    try {
        spike(args)
    } finally {
        // Suwayomi's start-up leaves non-daemon threads (network, config) running.
        exitProcess(0)
    }
}

private fun spike(args: Array<String>) {
    if (args.isEmpty()) error("Usage: :anime-engine:probe --args=\"<apk path or URL> [...]\"")
    val work = Path.of("build", "anime-spike").toAbsolutePath().createDirectories()
    bootstrapSuwayomi(work / "data")

    val summaries = mutableListOf<ProbeSummary>()
    for ((index, target) in args.withIndex()) {
        if (args.size > 1) println("\n================ [${index + 1}/${args.size}] $target ================")
        summaries += probeOne(work, index, target)
    }

    if (summaries.size > 1) {
        println("\n================ SUMMARY ================")
        for (s in summaries) {
            val status =
                when {
                    !s.loadOk -> "LOAD-FAIL"
                    s.videosCount != null && s.videosCount > 0 -> "PASS(videos=${s.videosCount})"
                    s.episodesCount != null && s.episodesCount > 0 -> "PARTIAL(eps=${s.episodesCount}, videos=${s.videosCount ?: "fail"})"
                    s.popularCount != null && s.popularCount > 0 -> "PARTIAL(pop=${s.popularCount})"
                    else -> "FAIL"
                }
            val label = s.pkg ?: s.target.substringAfterLast('/')
            val note = s.failure?.let { " — $it" }.orEmpty()
            println("[$status] $label (lib=${s.lib ?: "?"})$note")
        }
    }
}

private fun probeOne(
    work: Path,
    index: Int,
    target: String,
): ProbeSummary {
    val apk = work / "extension-$index.apk"
    val jar = work / "extension-$index.jar"
    var pkg: String? = null
    var lib: String? = null
    var loadOk = false
    var popularCount: Int? = null
    var detailsOk: Boolean? = null
    var episodesCount: Int? = null
    var videosCount: Int? = null
    var firstFailure: String? = null

    fun recordFailure(stepName: String, err: Throwable) {
        if (firstFailure == null) {
            var root: Throwable = err
            while (root.cause != null && root.cause !== root) root = root.cause!!
            val msg = root.message?.lineSequence()?.firstOrNull()?.take(180).orEmpty()
            firstFailure = "$stepName: ${root::class.simpleName}: $msg"
        }
    }

    val localServers = LocalHttpServers()
    try {
        if (target.startsWith("http://") || target.startsWith("https://")) {
            step("download", onFail = { recordFailure("download", it) }) {
                apk.writeBytes(URI(target).toURL().readBytes())
            } ?: return ProbeSummary(target, pkg, lib, loadOk, popularCount, detailsOk, episodesCount, videosCount, firstFailure)
        } else {
            Files.copy(Path.of(target), apk, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }

        val info =
            step("read manifest", onFail = { recordFailure("manifest", it) }) {
                PackageTools.getPackageInfo(apk)
            } ?: return ProbeSummary(target, pkg, lib, loadOk, popularCount, detailsOk, episodesCount, videosCount, firstFailure)
        pkg = info.packageName
        val meta = info.applicationInfo.metaData
        lib = meta.getString("aniyomix.extensionLib")
        val isAnime = info.reqFeatures.orEmpty().any { it.name == "tachiyomi.animeextension" }
        println("package ${info.packageName} ${info.versionName}, anime=$isAnime, lib=$lib")
        val declared = meta.getString("tachiyomi.animeextension.class")?.trim() ?: error("No anime extension class in the manifest")
        val className = if (declared.startsWith(".")) info.packageName + declared else declared

        jar.deleteIfExists()
        step("dex2jar", onFail = { recordFailure("dex2jar", it) }) {
            PackageTools.dex2jar(apk, jar)
            fixConvertedJarBytecode(jar)
        } ?: return ProbeSummary(target, pkg, lib, loadOk, popularCount, detailsOk, episodesCount, videosCount, firstFailure)

        val instance =
            step("load $className", onFail = { recordFailure("load", it) }) {
                runBlocking { PackageTools.loadExtensionSources(jar, className) }
            } ?: return ProbeSummary(target, pkg, lib, loadOk, popularCount, detailsOk, episodesCount, videosCount, firstFailure)
        val sources: List<AnimeSource> =
            when (instance) {
                is AnimeSource -> listOf(instance)
                is AnimeSourceFactory -> instance.createSources()
                else -> error("Loaded ${instance::class.qualifiedName}, which is not an AnimeSource")
            }
        loadOk = true

        for (source in sources.filterIsInstance<AnimeCatalogueSource>().take(1)) {
            println("\n== ${source.name} (${source.lang}) id=${source.id}")
            val filters =
                step("filters", onFail = { recordFailure("filters", it) }) { serializeFilters(source) }.orEmpty()
            val prefs =
                step("preferences", onFail = { recordFailure("preferences", it) }) { listSourcePreferences(source) }.orEmpty()
            println("  filters=${filters.size} preferences=${prefs.size} supportsLatest=${source.supportsLatest}")
            val popular =
                step("popular page 1", onFail = { recordFailure("popular", it) }) {
                    runBlocking { withTimeout(STEP_TIMEOUT_MS) { withContext(Dispatchers.IO) { source.getPopularAnime(1) } } }
                } ?: continue
            popularCount = popular.animes.size
            popular.animes.take(3).forEach { println("  - ${it.title}  ${it.url}") }
            val first = popular.animes.firstOrNull() ?: continue
            val details =
                step("details of ${first.title}", onFail = { recordFailure("details", it) }) {
                    runBlocking { withTimeout(STEP_TIMEOUT_MS) { withContext(Dispatchers.IO) { source.getAnimeDetails(first) } } }
                }
            detailsOk = details != null
            val episodes =
                step("episodes of ${first.title}", onFail = { recordFailure("episodes", it) }) {
                    runBlocking { withTimeout(STEP_TIMEOUT_MS) { withContext(Dispatchers.IO) { source.getEpisodeList(first) } } }
                } ?: continue
            episodesCount = episodes.size
            println("  ${episodes.size} episodes; first: ${episodes.firstOrNull()?.name}")
            val episode = episodes.lastOrNull() ?: continue // Sources list newest first.
            val videos =
                step("videos of ${episode.name}", onFail = { recordFailure("videos", it) }) {
                    runBlocking {
                        withTimeout(STEP_TIMEOUT_MS) {
                            withContext(Dispatchers.IO) { resolveEpisodeVideos(source, episode, localServers) }
                        }
                    }
                } ?: continue
            videosCount = videos.size
            if (videos.isEmpty()) println("  no videos")
            videos.take(5).forEach { resolved ->
                val video = resolved.video
                val kind = if (video.videoUrl.contains(".m3u8")) "hls" else "mp4/other"
                val host = runCatching { URI(video.videoUrl).host }.getOrNull()
                val prefMark = if (video.preferred) " [preferred]" else ""
                println(
                    "  ▶ ${video.videoTitle}$prefMark [$kind] host=$host headers=${resolved.effectiveHeaders?.names()} " +
                        "subs=${video.subtitleTracks.size} audios=${video.audioTracks.size} stamps=${video.timestamps.size}",
                )
            }
        }
    } finally {
        localServers.stopAll()
        PackageTools.jarLoaderMap.remove(jar.absolutePathString())?.close()
        apk.deleteIfExists()
        jar.deleteIfExists()
    }
    return ProbeSummary(target, pkg, lib, loadOk, popularCount, detailsOk, episodesCount, videosCount, firstFailure)
}

/** Runs one step, printing elapsed time and what failed with its root cause. */
private fun <T> step(
    name: String,
    onFail: (Throwable) -> Unit = {},
    block: () -> T,
): T? {
    val start = System.nanoTime()
    return try {
        block().also {
            val ms = (System.nanoTime() - start) / 1_000_000
            println("ok   $name (${ms}ms)")
        }
    } catch (error: Throwable) {
        val ms = (System.nanoTime() - start) / 1_000_000
        onFail(error)
        var root: Throwable = error
        while (root.cause != null && root.cause !== root) root = root.cause!!
        println("FAIL $name (${ms}ms): ${error::class.qualifiedName}: ${error.message}")
        if (root !== error) println("     root cause: ${root::class.qualifiedName}: ${root.message}")
        root.stackTrace.take(12).forEach { frame -> println("       at $frame") }
        null
    }
}
