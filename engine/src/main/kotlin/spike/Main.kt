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
import kotlinx.coroutines.runBlocking
import suwayomi.tachidesk.manga.impl.util.PackageTools
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.writeBytes
import kotlin.system.exitProcess

/**
 * Go/no-go spike: can one Aniyomi anime extension APK run on the JVM through Suwayomi's
 * Android compatibility layer? Loads the APK given as the only argument (a file path or an
 * http(s) URL), then lists filters, preferences, popular anime, the first title's episodes,
 * and the first episode's videos, printing where it breaks if it does.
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
    val target = args.singleOrNull() ?: error("Usage: :anime-engine:probe --args=\"<apk path or URL>\"")
    val work = Path.of("build", "anime-spike").toAbsolutePath().createDirectories()
    bootstrapSuwayomi(work / "data")

    val apk = work / "extension.apk"
    if (target.startsWith("http://") || target.startsWith("https://")) {
        step("download") { apk.writeBytes(URI(target).toURL().readBytes()) } ?: return
    } else {
        Files.copy(Path.of(target), apk, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }

    val info = step("read manifest") { PackageTools.getPackageInfo(apk) } ?: return
    val meta = info.applicationInfo.metaData
    val isAnime = info.reqFeatures.orEmpty().any { it.name == "tachiyomi.animeextension" }
    println("package ${info.packageName} ${info.versionName}, anime=$isAnime, lib=${meta.getString("aniyomix.extensionLib")}")
    val declared = meta.getString("tachiyomi.animeextension.class")?.trim() ?: error("No anime extension class in the manifest")
    val className = if (declared.startsWith(".")) info.packageName + declared else declared

    val jar = work / "extension.jar"
    step("dex2jar") {
        PackageTools.dex2jar(apk, jar)
        fixConvertedJarBytecode(jar)
    } ?: return
    val instance = step("load $className") { runBlocking { PackageTools.loadExtensionSources(jar, className) } } ?: return
    val sources: List<AnimeSource> =
        when (instance) {
            is AnimeSource -> listOf(instance)
            is AnimeSourceFactory -> instance.createSources()
            else -> error("Loaded ${instance::class.qualifiedName}, which is not an AnimeSource")
        }

    val localServers = LocalHttpServers()
    try {
        for (source in sources.filterIsInstance<AnimeCatalogueSource>()) {
            println("\n== ${source.name} (${source.lang}) id=${source.id}")
            val filters = serializeFilters(source)
            val prefs = runCatching { listSourcePreferences(source) }.getOrDefault(emptyList())
            println("  filters=${filters.size} preferences=${prefs.size} supportsLatest=${source.supportsLatest}")
            val popular = step("popular page 1") { runBlocking { source.getPopularAnime(1) } } ?: continue
            popular.animes.take(5).forEach { println("  - ${it.title}  ${it.url}") }
            val first = popular.animes.firstOrNull() ?: continue
            val episodes = step("episodes of ${first.title}") { runBlocking { source.getEpisodeList(first) } } ?: continue
            println("  ${episodes.size} episodes; first: ${episodes.firstOrNull()?.name}")
            val episode = episodes.lastOrNull() ?: continue // Sources list newest first.
            val videos =
                step("videos of ${episode.name}") {
                    runBlocking { resolveEpisodeVideos(source, episode, localServers) }
                } ?: continue
            if (videos.isEmpty()) println("  no videos")
            videos.take(8).forEach { resolved ->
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
    }
}

/** Runs one step, printing elapsed time and what failed with its root cause. */
private fun <T> step(
    name: String,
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
        var root: Throwable = error
        while (root.cause != null && root.cause !== root) root = root.cause!!
        println("FAIL $name (${ms}ms): ${error::class.qualifiedName}: ${error.message}")
        if (root !== error) println("     root cause: ${root::class.qualifiedName}: ${root.message}")
        null
    }
}
