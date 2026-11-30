package spike

import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.AnimeSourceFactory
import engine.bootstrapSuwayomi
import engine.videosOf
import kotlinx.coroutines.runBlocking
import kotlin.system.exitProcess
import suwayomi.tachidesk.manga.impl.util.PackageTools
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.writeBytes

/**
 * Go/no-go spike: can one Aniyomi anime extension APK run on the JVM through Suwayomi's
 * Android compatibility layer? Loads the APK given as the only argument (a file path or an
 * http(s) URL), then lists popular anime, the first title's episodes and the first
 * episode's videos, printing where it breaks if it does.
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
    step("dex2jar") { PackageTools.dex2jar(apk, jar) } ?: return
    val instance = step("load $className") { runBlocking { PackageTools.loadExtensionSources(jar, className) } } ?: return
    val sources: List<AnimeSource> =
        when (instance) {
            is AnimeSource -> listOf(instance)
            is AnimeSourceFactory -> instance.createSources()
            else -> error("Loaded ${instance::class.qualifiedName}, which is not an AnimeSource")
        }

    for (source in sources.filterIsInstance<AnimeCatalogueSource>()) {
        println("\n== ${source.name} (${source.lang}) id=${source.id}")
        val popular = step("popular page 1") { runBlocking { source.getPopularAnime(1) } } ?: continue
        popular.animes.take(5).forEach { println("  - ${it.title}  ${it.url}") }
        val first = popular.animes.firstOrNull() ?: continue
        val episodes = step("episodes of ${first.title}") { runBlocking { source.getEpisodeList(first) } } ?: continue
        println("  ${episodes.size} episodes; first: ${episodes.firstOrNull()?.name}")
        val episode = episodes.lastOrNull() ?: continue // Sources list newest first.
        val videos = step("videos of ${episode.name}") { runBlocking { videosOf(source, episode) } } ?: continue
        if (videos.isEmpty()) println("  no videos")
        videos.take(8).forEach {
            val kind = if (it.videoUrl.contains(".m3u8")) "hls" else "mp4/other"
            val host = runCatching { URI(it.videoUrl).host }.getOrNull()
            println("  ▶ ${it.videoTitle} [$kind] host=$host headers=${it.headers?.names()} subs=${it.subtitleTracks.size}")
        }
    }
}

/** Runs one step, printing what failed and the root cause instead of a bare stack trace. */
private fun <T> step(name: String, block: () -> T): T? =
    try {
        block().also { println("ok   $name") }
    } catch (error: Throwable) {
        var root: Throwable = error
        while (root.cause != null && root.cause !== root) root = root.cause!!
        println("FAIL $name: ${error::class.qualifiedName}: ${error.message}")
        if (root !== error) println("     root cause: ${root::class.qualifiedName}: ${root.message}")
        null
    }
