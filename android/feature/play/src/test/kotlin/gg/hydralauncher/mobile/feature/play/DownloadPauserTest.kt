package gg.hydralauncher.mobile.feature.play

import gg.hydralauncher.mobile.core.data.repository.DownloadsRepository
import gg.hydralauncher.mobile.core.model.GameDownload
import gg.hydralauncher.mobile.core.model.GameDownload.Status
import java.lang.reflect.Proxy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadPauserTest {
    private val store = PlaySetupStore(FakePreferences().context)
    private val queue = MutableStateFlow(emptyList<GameDownload>())
    private var playing = false
    private var asked = 0
    private var waiting = false

    private val pauser = DownloadPauser(
        store = store,
        downloads = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(DownloadsRepository::class.java)) { _, method, args ->
            when (method.name) {
                "getDownloads" -> queue
                "setGameRunning" -> waiting = args[0] as Boolean
                else -> error("Unexpected ${method.name}")
            }
        } as DownloadsRepository,
        isPlaying = {
            asked++
            playing
        },
    )

    private fun download(status: Status) = listOf(GameDownload("1", "steam:1", "Game", null, "Option", status, "Download/Hydra/Game"))

    private fun setUp(engineGameId: String?) =
        store.update("steam:1") { PlaySetup("/games/a", "/games/a/Game.exe", GamePlayer.Hydra, engineGameId = engineGameId) }

    private fun TestScope.next() = advanceTimeBy(5_000)

    @Test
    fun `downloads wait while a game runs, whatever they were doing`() = runTest {
        setUp("one")
        queue.value = download(Status.Downloading)
        pauser.start(backgroundScope)
        next()
        assertFalse(waiting)
        playing = true
        next()
        assertTrue(waiting)
        queue.value = download(Status.WaitingForGame)
        next()
        assertTrue(waiting)
        playing = false
        next()
        assertFalse(waiting)
    }

    @Test
    fun `nobody asks the player without downloads, or before a game has run in it`() = runTest {
        setUp("one")
        queue.value = download(Status.Completed)
        pauser.start(backgroundScope)
        next()
        setUp(null)
        queue.value = download(Status.Downloading)
        next()
        assertEquals(0, asked)
    }
}
