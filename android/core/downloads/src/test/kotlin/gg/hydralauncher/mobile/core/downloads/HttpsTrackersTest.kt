package gg.hydralauncher.mobile.core.downloads

import java.io.IOException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class HttpsTrackersTest {

    /** Each character is one byte. */
    private fun answer(text: String) = Buffer().writeString(text, Charsets.ISO_8859_1).trackerAnswer()

    @Test
    fun readsPeers() {
        val v6 = "\u0020\u0001\u000d\u00b8" + "\u0000".repeat(11) + "\u0001" + "\u0000\u0050"
        val answer = answer("d8:intervali900e5:otherlli1eee5:peers13:\u007f\u0000\u0000\u0001\u001a\u00e1\u0001\u0002\u0003\u0004\u0000\u0000x6:peers618:${v6}e")
        // the second one has no port, and what follows it is cut short
        assertEquals(listOf("127.0.0.1" to 6881, "2001:db8:0:0:0:0:0:1" to 80), answer.peers)
        assertEquals(900.seconds, answer.interval)
    }

    @Test
    fun asksAgainAtASensiblePace() {
        assertEquals(60.seconds, answer("d8:intervali-5ee").interval)
        assertEquals(7200.seconds, answer("d8:intervali${Long.MAX_VALUE}ee").interval)
    }

    @Test
    fun asksATrackerThatKeepsFailingLessAndLessOften() {
        assertEquals(listOf(1, 2, 4, 8, 16, 30, 30).map { it.minutes }, (1..7).map(::trackerRetry))
        assertEquals(30.minutes, trackerRetry(Int.MAX_VALUE))
    }

    @Test
    fun anythingElseIsAnError() {
        for (text in listOf("", "<html>", "i5e", "d", "d5:peers", "d5:peers99999999999:x", "d-1:ae", "di1ei2ee", "i", "4:spam", "l".repeat(100_000), "d1:a".repeat(50_000), "d14:failure reason4:nope8:intervali1800ee")) {
            assertThrows(text.take(20), IOException::class.java) { answer(text) }
        }
    }
}
