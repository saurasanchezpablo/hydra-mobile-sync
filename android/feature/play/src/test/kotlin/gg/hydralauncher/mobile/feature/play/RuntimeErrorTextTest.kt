package gg.hydralauncher.mobile.feature.play

import app.amphora.sdk.engine.RuntimeError
import org.junit.Assert.assertEquals
import org.junit.Test

class RuntimeErrorTextTest {
    @Test
    fun onlyNetworkErrorsBlameTheConnection() {
        assertEquals(R.string.play_runtime_failed, runtimeErrorText(RuntimeError.Network("HTTP 503")))
        assertEquals(R.string.play_runtime_no_space, runtimeErrorText(RuntimeError.Storage(needed = 2, available = 1)))
        listOf(RuntimeError.Integrity("a", "b"), RuntimeError.Corrupt("bad archive"), RuntimeError.Io("write failed")).forEach {
            assertEquals(R.string.play_runtime_not_installed, runtimeErrorText(it))
        }
    }
}
