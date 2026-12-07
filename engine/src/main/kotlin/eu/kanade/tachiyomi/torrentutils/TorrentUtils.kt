// API ported from aniyomiorg/aniyomi source-api (Apache-2.0), commit 97414446b8a9. See NOTICE.
// Aniyomi asks its bundled TorrServer about magnets; the engine has none, so a magnet is
// described from its own URI and a .torrent file is parsed directly, as upstream does.
package eu.kanade.tachiyomi.torrentutils

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.torrentutils.model.TorrentFile
import eu.kanade.tachiyomi.torrentutils.model.TorrentInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import uy.kohesive.injekt.injectLazy
import java.net.URLDecoder
import java.security.MessageDigest

object TorrentUtils {
    private val network: NetworkHelper by injectLazy()

    suspend fun getTorrentInfo(
        url: String,
        title: String,
    ): TorrentInfo {
        if (url.startsWith("magnet")) return magnetInfo(url, title)
        val bytes =
            withContext(Dispatchers.IO) {
                network.client.newCall(GET(url)).execute().use { response ->
                    if (!response.isSuccessful) throw RuntimeException("Torrent download failed: HTTP ${response.code}")
                    response.body.bytes()
                }
            }
        return parseTorrentFile(bytes, title)
    }

    // Extensions built against forks where getTorrentInfo was not suspend call this JVM signature.
    @Deprecated("Binary compatibility only", level = DeprecationLevel.HIDDEN)
    @JvmName("getTorrentInfo")
    fun blockingShimForGetTorrentInfo(
        url: String,
        title: String,
    ): TorrentInfo = runBlocking { getTorrentInfo(url, title) }

    /** A magnet carries no file list, so it is described as one file at index 0. */
    internal fun magnetInfo(
        url: String,
        title: String,
    ): TorrentInfo {
        val params =
            url
                .substringAfter('?', "")
                .split('&')
                .filter { '=' in it }
                .map { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        val hash =
            params.firstOrNull { it.first == "xt" && it.second.startsWith("urn:btih:") }?.second?.removePrefix("urn:btih:")?.lowercase()
                ?: throw IllegalArgumentException("Magnet link has no BitTorrent info hash")
        val trackers = params.filter { it.first == "tr" }.map { it.second }
        val name = params.firstOrNull { it.first == "dn" }?.second ?: title
        return TorrentInfo(title, listOf(TorrentFile(name, 0, -1, hash, trackers)), hash, -1, trackers)
    }

    /** Same result as Aniyomi's TorrentHelpers: single-file index 0, multi-file ids from 1. */
    internal fun parseTorrentFile(
        bytes: ByteArray,
        title: String,
    ): TorrentInfo {
        val reader = Bencode(bytes)
        val root = reader.value() as? Map<*, *> ?: throw RuntimeException("Invalid torrent file")
        val info = root["info"] as? Map<*, *> ?: throw RuntimeException("Invalid torrent file")
        val range = reader.infoRange ?: throw RuntimeException("Invalid torrent file")
        // The info hash is the SHA-1 of the info dictionary exactly as encoded in the file.
        val hash =
            MessageDigest
                .getInstance("SHA-1")
                .digest(bytes.copyOfRange(range.first, range.last + 1))
                .joinToString("") { "%02x".format(it) }

        val trackers = mutableListOf<String>()
        (root["announce"] as? ByteArray)?.let { trackers += it.utf8() }
        (root["announce-list"] as? List<*>)?.forEach { tier ->
            (tier as? List<*>)?.forEach { (it as? ByteArray)?.let { url -> trackers += url.utf8() } }
        }

        val name = (info["name"] as? ByteArray)?.utf8() ?: title
        val length = info["length"] as? Long
        val files = info["files"] as? List<*>
        val torrentFiles =
            when {
                length != null && files == null -> listOf(TorrentFile(name, 0, length, hash, trackers))
                files != null && length == null ->
                    files.mapIndexed { i, file ->
                        file as? Map<*, *> ?: throw RuntimeException("Invalid torrent file")
                        val path = (file["path"] as? List<*>)?.joinToString("/") { (it as ByteArray).utf8() }
                        TorrentFile(
                            path ?: throw RuntimeException("Invalid torrent file"),
                            i + 1,
                            file["length"] as? Long ?: throw RuntimeException("Invalid torrent file"),
                            hash,
                            trackers,
                        )
                    }
                else -> throw RuntimeException("Invalid torrent file")
            }
        return TorrentInfo(title, torrentFiles, hash, torrentFiles.sumOf { it.size }, trackers)
    }

    private fun ByteArray.utf8() = String(this, Charsets.UTF_8)

    /** Bencode reader: integers as Long, strings as ByteArray; remembers the top-level "info" bytes. */
    private class Bencode(
        private val b: ByteArray,
    ) {
        private var pos = 0
        var infoRange: IntRange? = null

        fun value(depth: Int = 0): Any =
            when (b.getOrNull(pos)?.toInt()?.toChar()) {
                'i' -> {
                    val end = find('e')
                    String(b, pos + 1, end - pos - 1).toLong().also { pos = end + 1 }
                }
                'l' -> {
                    pos++
                    buildList { while (peek() != 'e') add(value(depth + 1)) }.also { pos++ }
                }
                'd' -> {
                    pos++
                    val map = LinkedHashMap<String, Any>()
                    while (peek() != 'e') {
                        val key = bytes().utf8()
                        val start = pos
                        map[key] = value(depth + 1)
                        if (depth == 0 && key == "info") infoRange = start until pos
                    }
                    pos++
                    map
                }
                in '0'..'9' -> bytes()
                else -> throw RuntimeException("Invalid torrent file")
            }

        private fun peek() = b.getOrNull(pos)?.toInt()?.toChar() ?: throw RuntimeException("Invalid torrent file")

        private fun find(c: Char): Int {
            var i = pos
            while (i < b.size && b[i].toInt().toChar() != c) i++
            if (i == b.size) throw RuntimeException("Invalid torrent file")
            return i
        }

        private fun bytes(): ByteArray {
            val colon = find(':')
            val len = String(b, pos, colon - pos).toInt()
            if (len < 0 || colon + 1 + len > b.size) throw RuntimeException("Invalid torrent file")
            pos = colon + 1 + len
            return b.copyOfRange(colon + 1, pos)
        }
    }
}
