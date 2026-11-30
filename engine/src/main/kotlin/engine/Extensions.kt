package engine

import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.AnimeSourceFactory
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import suwayomi.tachidesk.manga.impl.util.PackageTools
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

/** What is stored beside each installed extension's jar, so it loads again on start. */
@Serializable
data class InstalledExtension(
    val pkg: String,
    val name: String,
    val version: String,
    val lib: String?,
    val className: String,
    val nsfw: Boolean,
)

class ExtensionError(message: String) : Exception(message)

/** Aniyomi's own accepted extension-lib versions (AnimeExtensionLoader.SUPPORTED_LIB_VERSIONS). */
private val SUPPORTED_LIBS = setOf(14.0, 16.0, 17.0)
private const val MAX_APK_BYTES = 50L * 1024 * 1024
private val PACKAGE_NAME = Regex("""^[A-Za-z][A-Za-z0-9_]*([.][A-Za-z0-9_]+)+$""")
private val json = Json { ignoreUnknownKeys = true }

/**
 * The installed Aniyomi extensions: each APK converted to a jar once, at install, and its
 * sources loaded into memory. An install names the package it expects, and an APK that turns
 * out to be anything else (another package, a manga extension, an unsupported lib) is refused.
 */
class Extensions(private val dir: Path) {
    private val installed = ConcurrentHashMap<String, Pair<InstalledExtension, List<AnimeCatalogueSource>>>()
    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(20)).build()

    init {
        dir.createDirectories()
    }

    fun list(): List<Pair<InstalledExtension, List<AnimeCatalogueSource>>> = installed.values.sortedBy { it.first.name }

    fun source(id: Long): AnimeCatalogueSource? = installed.values.asSequence().flatMap { it.second }.firstOrNull { it.id == id }

    /** Loads every extension installed before; one that fails is reported and skipped. */
    fun loadAll() {
        for (record in dir.listDirectoryEntries("*.json")) {
            runCatching { load(json.decodeFromString<InstalledExtension>(record.readText())) }
                .onFailure { System.err.println("Could not load ${record.fileName}: $it") }
        }
    }

    fun install(apkUrl: String, expectedPkg: String): InstalledExtension {
        if (!PACKAGE_NAME.matches(expectedPkg)) throw ExtensionError("Invalid package name")
        val uri = runCatching { URI(apkUrl) }.getOrNull()
        if (uri?.scheme != "https" || uri.host.isNullOrEmpty()) throw ExtensionError("The APK must come from an https URL")

        val apk = Files.createTempFile("aniyomi-", ".apk")
        try {
            download(uri, apk)
            val info = PackageTools.getPackageInfo(apk)
            val meta = info.applicationInfo.metaData
            if (info.packageName != expectedPkg) {
                throw ExtensionError("The APK is ${info.packageName}, not $expectedPkg")
            }
            if (info.reqFeatures.orEmpty().none { it.name == "tachiyomi.animeextension" }) {
                throw ExtensionError("$expectedPkg is not an Aniyomi anime extension")
            }
            val lib = meta.getString("aniyomix.extensionLib")
            if (lib?.toDoubleOrNull() !in SUPPORTED_LIBS) {
                throw ExtensionError("$expectedPkg needs extension lib $lib; supported: ${SUPPORTED_LIBS.joinToString()}")
            }
            val declared = meta.getString("tachiyomi.animeextension.class")?.trim()
                ?: throw ExtensionError("$expectedPkg names no extension class")
            val record =
                InstalledExtension(
                    pkg = info.packageName,
                    name = meta.getString("aniyomix.name") ?: info.applicationInfo.nonLocalizedLabel?.toString() ?: info.packageName,
                    version = info.versionName,
                    lib = lib,
                    className = if (declared.startsWith(".")) info.packageName + declared else declared,
                    nsfw = meta.getString("aniyomix.contentWarning")?.toIntOrNull()?.let { it > 0 } == true ||
                        meta.getString("tachiyomi.animeextension.nsfw") == "1",
                )
            remove(record.pkg)
            PackageTools.dex2jar(apk, jarOf(record.pkg))
            load(record)
            (dir / "${record.pkg}.json").writeText(json.encodeToString(InstalledExtension.serializer(), record))
            return record
        } finally {
            apk.deleteIfExists()
        }
    }

    fun remove(pkg: String) {
        if (!PACKAGE_NAME.matches(pkg)) throw ExtensionError("Invalid package name")
        installed.remove(pkg)
        val jar = jarOf(pkg)
        // The class loader holds the jar open; Windows can't delete it otherwise.
        PackageTools.jarLoaderMap.remove(jar.absolutePathString())?.close()
        jar.deleteIfExists()
        (dir / "$pkg.json").deleteIfExists()
    }

    private fun jarOf(pkg: String) = dir / "$pkg.jar"

    private fun load(record: InstalledExtension) {
        val jar = jarOf(record.pkg)
        if (!jar.exists()) throw ExtensionError("${record.pkg} has no converted jar")
        val instance = runBlocking { PackageTools.loadExtensionSources(jar, record.className) }
        val sources =
            when (instance) {
                is AnimeSource -> listOf(instance)
                is AnimeSourceFactory -> instance.createSources()
                else -> throw ExtensionError("${record.className} is not an anime source")
            }.filterIsInstance<AnimeCatalogueSource>()
        installed[record.pkg] = record to sources
    }

    private fun download(uri: URI, target: Path) {
        val response = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(2)).GET().build(), HttpResponse.BodyHandlers.ofInputStream())
        if (response.statusCode() != 200) throw ExtensionError("The APK download answered ${response.statusCode()}")
        response.body().use { input ->
            val bytes = input.readNBytes((MAX_APK_BYTES + 1).toInt())
            if (bytes.size > MAX_APK_BYTES) throw ExtensionError("The APK is larger than 50 MB")
            target.writeBytes(bytes)
        }
    }
}
