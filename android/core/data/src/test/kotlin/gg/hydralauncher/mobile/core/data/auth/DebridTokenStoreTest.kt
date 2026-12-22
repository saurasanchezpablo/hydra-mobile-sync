package gg.hydralauncher.mobile.core.data.auth

import java.io.IOException
import java.security.ProviderException
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class DebridTokenStoreTest {

    /** Reverses the bytes: enough to prove the token isn't stored as it is. */
    private class ReversingCipher(private val failure: Exception? = null) : SessionCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain.reversedArray()
        override fun decrypt(sealed: ByteArray): ByteArray {
            failure?.let { throw it }
            return sealed.reversedArray()
        }
    }

    @Test
    fun aTokenIsOnlyEverStoredSealed() {
        val blob = sealToken("my-token", ReversingCipher())
        assertFalse("my-token" in blob || "my-token" in Base64.getDecoder().decode(blob).toString(Charsets.UTF_8))
        assertEquals("my-token", openToken(blob, ReversingCipher()))
    }

    @Test
    fun oneThatCanNeverBeOpenedIsGone() {
        val blob = sealToken("my-token", ReversingCipher())
        assertNull(openToken("not base64 %%%", ReversingCipher()))
        assertNull(openToken(blob, ReversingCipher(SessionUnreadableException("lost key"))))
    }

    @Test
    fun oneTheKeystoreCantOpenRightNowIsNot() {
        val blob = sealToken("my-token", ReversingCipher())
        assertThrows(IOException::class.java) { openToken(blob, ReversingCipher(ProviderException("keystore busy"))) }
    }
}
