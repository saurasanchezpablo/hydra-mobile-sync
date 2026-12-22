package gg.hydralauncher.mobile.feature.play

import androidx.lifecycle.Lifecycle.State
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AwaitResumedTest {
    private val screen = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this)
    }

    @Test
    fun waitsUntilTheScreenIsInFront() = runBlocking {
        screen.lifecycle.currentState = State.STARTED
        val waiting = launch { withTimeout(5_000) { screen.lifecycle.awaitResumed() } }
        yield()
        assertTrue(waiting.isActive)
        screen.lifecycle.currentState = State.RESUMED
        waiting.join()
        assertTrue(!waiting.isCancelled)
    }

    @Test
    fun givesUpOnAScreenThatIsGone() {
        screen.lifecycle.currentState = State.CREATED
        screen.lifecycle.currentState = State.DESTROYED
        val error = runCatching { runBlocking { withTimeout(1_000) { screen.lifecycle.awaitResumed() } } }.exceptionOrNull()
        // Exactly this class: a timeout is an IllegalStateException too.
        assertEquals(IllegalStateException::class.java, error?.javaClass)
    }
}
