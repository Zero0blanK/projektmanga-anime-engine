package engine

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BootstrapTest {
    @Test
    fun `initializes Android main Looper so Handler(Looper getMainLooper()) dispatches tasks`() {
        ensureMainLooper()
        val mainLooper = Looper.getMainLooper()
        assertNotNull(mainLooper)

        val ran = CountDownLatch(1)
        val posted = Handler(mainLooper).post { ran.countDown() }
        assertTrue(posted)
        assertTrue(ran.await(3, TimeUnit.SECONDS), "Expected runnable posted to main Looper to execute")
    }

    @Test
    fun `registers BouncyCastle provider for PKCS7Padding ciphers`() {
        ensureCryptoProvider()
        val cipher = Cipher.getInstance("AES/CBC/PKCS7Padding")
        assertNotNull(cipher)
    }
}
