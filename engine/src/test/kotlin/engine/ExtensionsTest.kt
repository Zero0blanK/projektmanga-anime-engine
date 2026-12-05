package engine

import java.io.ByteArrayInputStream
import java.nio.file.Files
import kotlin.io.path.deleteIfExists
import kotlin.io.path.readBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExtensionsTest {
    @Test
    fun `validates Android package names strictly`() {
        validatePackageName("eu.kanade.tachiyomi.animeextension.en.example")
        assertFailsWith<ExtensionError> { validatePackageName("../evil") }
        assertFailsWith<ExtensionError> { validatePackageName("singleword") }
        assertFailsWith<ExtensionError> { validatePackageName("eu.kanade.bad-dash") }
    }

    @Test
    fun `blocks insecure or local APK URIs`() {
        assertEquals("https://github.com/org/repo/releases/download/v1/ext.apk", validateApkUri("https://github.com/org/repo/releases/download/v1/ext.apk").toString())
        assertFailsWith<ExtensionError> { validateApkUri("http://example.com/ext.apk") }
        assertFailsWith<ExtensionError> { validateApkUri("https://localhost/ext.apk") }
        assertFailsWith<ExtensionError> { validateApkUri("https://127.0.0.1/ext.apk") }
        assertFailsWith<ExtensionError> { validateApkUri("https://192.168.1.5/ext.apk") }
        assertFailsWith<ExtensionError> { validateApkUri("https://user:pass@example.com/ext.apk") }
    }

    @Test
    fun `refuses host names that resolve to local or private addresses`() {
        val uri = java.net.URI("https://cdn.example/ext.apk")
        fun resolvingTo(vararg ips: String): (String) -> Array<java.net.InetAddress> =
            { _ -> ips.map { java.net.InetAddress.getByName(it) }.toTypedArray() }

        requirePublicHost(uri, resolvingTo("140.82.112.3"))
        assertFailsWith<ExtensionError> { requirePublicHost(uri, resolvingTo("140.82.112.3", "127.0.0.1")) }
        assertFailsWith<ExtensionError> { requirePublicHost(uri, resolvingTo("10.0.0.8")) }
        assertFailsWith<ExtensionError> { requirePublicHost(uri, resolvingTo("169.254.169.254")) }
        assertFailsWith<ExtensionError> { requirePublicHost(uri, resolvingTo("fd00::1")) }
        assertFailsWith<ExtensionError> { requirePublicHost(uri) { throw java.net.UnknownHostException(it) } }
    }

    @Test
    fun `streamWithLimit enforces byte cap and rejects empty payloads`() {
        val tmp = Files.createTempFile("ext-stream-", ".bin")
        try {
            streamWithLimit(ByteArrayInputStream("hello".toByteArray()), tmp, maxBytes = 10)
            assertEquals("hello", tmp.readBytes().decodeToString())

            assertFailsWith<ExtensionError> {
                streamWithLimit(ByteArrayInputStream(ByteArray(0)), tmp, maxBytes = 10)
            }
            assertFailsWith<ExtensionError> {
                streamWithLimit(ByteArrayInputStream(ByteArray(11)), tmp, maxBytes = 10)
            }
        } finally {
            tmp.deleteIfExists()
        }
    }

    @Test
    fun `detects PNG, WebP, and JPEG icon signatures`() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val webp = "RIFF1234WEBP".toByteArray()
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val xml = "<vector/>".toByteArray()

        assertEquals("image/png", detectImageContentType(png))
        assertEquals("image/webp", detectImageContentType(webp))
        assertEquals("image/jpeg", detectImageContentType(jpeg))
        assertTrue(isRasterImage(png))
        assertFalse(isRasterImage(xml))
    }
}
