package engine

import eu.kanade.tachiyomi.torrentutils.TorrentUtils
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals

class TorrentUtilsTest {
    private fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun `parses a multi-file torrent like Aniyomi`() {
        val info = "d5:filesld6:lengthi5e4:pathl1:a1:beed6:lengthi7e4:pathl1:ceee4:name1:x6:pieces0:e"
        val torrent = "d8:announce3:t/113:announce-listll3:t/2ee4:info${info}e"
        val parsed = TorrentUtils.parseTorrentFile(torrent.toByteArray(), "Ep 1")
        assertEquals(sha1(info), parsed.hash)
        assertEquals(listOf("t/1", "t/2"), parsed.trackers)
        assertEquals(listOf("a/b" to 1, "c" to 2), parsed.files.map { it.path to it.indexFile })
        assertEquals(12, parsed.size)
        assertEquals("magnet:?xt=urn:btih:${sha1(info)}&tr=t%2F1&tr=t%2F2&index=2", parsed.files[1].toMagnetURI())
    }

    @Test
    fun `parses a single-file torrent at index 0`() {
        val parsed = TorrentUtils.parseTorrentFile("d4:infod6:lengthi9e4:name5:a.mkvee".toByteArray(), "t")
        assertEquals(listOf(Triple("a.mkv", 0, 9L)), parsed.files.map { Triple(it.path, it.indexFile, it.size) })
    }

    @Test
    fun `describes a magnet from its URI`() {
        val parsed = TorrentUtils.magnetInfo("magnet:?xt=urn:btih:ABCDEF&dn=Show&tr=udp%3A%2F%2Fx", "t")
        assertEquals("abcdef", parsed.hash)
        assertEquals(listOf("udp://x"), parsed.trackers)
    }
}
