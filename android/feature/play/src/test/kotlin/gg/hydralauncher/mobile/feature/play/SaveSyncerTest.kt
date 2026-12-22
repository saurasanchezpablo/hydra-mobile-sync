package gg.hydralauncher.mobile.feature.play

import gg.hydralauncher.mobile.core.data.repository.NetworkMonitor
import gg.hydralauncher.mobile.core.data.repository.SaveSyncRepository
import gg.hydralauncher.mobile.core.data.repository.SelfHostedRepository
import gg.hydralauncher.mobile.core.model.SaveSyncGame
import gg.hydralauncher.mobile.core.model.SaveSyncReport
import gg.hydralauncher.mobile.core.model.SaveSyncResult
import gg.hydralauncher.mobile.core.model.SaveSyncResult.Conflict
import gg.hydralauncher.mobile.core.model.SaveSyncResult.InSync
import gg.hydralauncher.mobile.core.model.SaveSyncResult.Offline
import gg.hydralauncher.mobile.core.model.SaveSyncStep
import gg.hydralauncher.mobile.core.model.SaveSyncStep.BeforeGame
import gg.hydralauncher.mobile.core.model.SaveSyncStep.BothWays
import gg.hydralauncher.mobile.core.model.SelfHostedServerStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SaveSyncerTest {
    private val store = PlaySetupStore(FakePreferences().context)
    private val server = MutableStateFlow(SelfHostedServerStatus("https://saves.example.org"))
    private val online = MutableStateFlow(true)
    private var playing = false
    private var result = InSync

    /** Holds every sync until it's completed. */
    private var hold: CompletableDeferred<Unit>? = null
    private val synced = mutableListOf<Pair<String, SaveSyncStep>>()

    private val syncer = SaveSyncer(
        store = store,
        repository = object : SaveSyncRepository {
            override val supported = true
            override suspend fun sync(game: SaveSyncGame, step: SaveSyncStep): SaveSyncReport {
                synced += game.id to step
                hold?.await()
                return SaveSyncReport(result)
            }
        },
        selfHosted = object : SelfHostedRepository {
            override val status = server
            override suspend fun setUrl(url: String) = error("not used")
            override suspend fun check() = error("not used")
        },
        network = object : NetworkMonitor {
            override val isOnline = online
            override fun isUnmetered() = true
            override val unmetered = MutableStateFlow(true)
        },
        isPlaying = { playing },
        describe = { id, setup -> SaveSyncGame(id, "Game", setup.exe, setup.folder, "/prefixes/${setup.prefix}") },
        now = { 1000 },
    )

    private fun setUp(gameId: String, saves: SaveState, change: PlaySetup.() -> PlaySetup = { this }) =
        store.update(gameId) { PlaySetup("/games/a", "/games/a/Game.exe", GamePlayer.Hydra, engineGameId = "one", saves = saves).change() }

    private fun saves(gameId: String = "steam:1") = store.setups.value.getValue(gameId).saves

    private fun TestScope.start() {
        syncer.start(backgroundScope)
        runCurrent()
    }

    /** What the player does for a game: the syncer is asked first, and then the game runs. */
    private suspend fun play(): Boolean {
        playing = true
        return syncer.beforeGame("steam:1").also { playing = it }
    }

    @Test
    fun `a game is synced before it starts and once it has ended`() = runTest {
        setUp("steam:1", SaveState(InSync, syncedAt = 5))
        start()
        assertTrue(play())
        advanceTimeBy(60_000)
        assertEquals(listOf("steam:1" to BeforeGame), synced)
        assertEquals(SaveState(null, syncedAt = 1000), saves())

        playing = false
        advanceTimeBy(5_000)
        assertEquals(listOf("steam:1" to BeforeGame, "steam:1" to BothWays), synced)
        assertEquals(SaveState(InSync, syncedAt = 1000), saves())
    }

    @Test
    fun `without a connection the game starts, and is synced when there is one`() = runTest {
        setUp("steam:1", SaveState(InSync, syncedAt = 5))
        online.value = false
        result = Offline
        start()
        assertTrue(play())
        playing = false
        advanceTimeBy(60_000)
        assertEquals(SaveState(Offline, syncedAt = 5), saves())
        assertEquals(listOf("steam:1" to BeforeGame, "steam:1" to BothWays), synced)

        result = InSync
        online.value = true
        runCurrent()
        assertEquals(SaveState(InSync, syncedAt = 1000), saves())
        assertEquals(3, synced.size)
    }

    @Test
    fun `every game played since the last sync is synced, however short the time between them`() = runTest {
        setUp("steam:1", SaveState(Offline))
        online.value = false
        result = Offline
        start()
        repeat(3) {
            synced.clear()
            assertTrue(play())
            runCurrent()
            playing = false
            advanceTimeBy(5_000)
            assertEquals(listOf("steam:1" to BeforeGame, "steam:1" to BothWays), synced)
        }
    }

    @Test
    fun `any other problem lets the game start too`() = runTest {
        setUp("steam:1", SaveState())
        (SaveSyncResult.entries - Conflict).forEach {
            result = it
            assertTrue(it.name, syncer.beforeGame("steam:1"))
            assertNull(saves().result)
        }
    }

    @Test
    fun `a conflict keeps the game from starting until it's over`() = runTest {
        setUp("steam:1", SaveState(InSync, syncedAt = 5))
        result = Conflict
        assertFalse(play())
        assertEquals(SaveState(Conflict, syncedAt = 5), saves())

        result = InSync
        assertEquals(InSync, syncer.sync("steam:1", SaveSyncStep.KeepServer))
        assertTrue(play())
        assertEquals(listOf(BeforeGame, SaveSyncStep.KeepServer, BeforeGame), synced.map { it.second })
    }

    @Test
    fun `nothing is synced while a game runs`() = runTest {
        setUp("steam:1", SaveState(Conflict))
        setUp("steam:2", SaveState())
        playing = true
        start()
        assertNull(syncer.sync("steam:1", SaveSyncStep.KeepPhone))
        advanceTimeBy(60_000)
        assertTrue(synced.isEmpty())
        assertEquals(SaveState(Conflict), saves())
    }

    @Test
    fun `a game waits for a sync under way`() = runTest {
        setUp("steam:1", SaveState())
        hold = CompletableDeferred()
        start()
        assertEquals("steam:1", syncer.syncing.value)
        val started = async { play() }
        runCurrent()
        assertTrue(started.isActive)
        assertEquals(listOf("steam:1" to BothWays), synced)

        hold!!.complete(Unit)
        assertTrue(started.await())
        assertNull(syncer.syncing.value)
        assertEquals(BeforeGame, synced.last().second)
    }

    @Test
    fun `leaving the page doesn't lose how a sync ended`() = runTest {
        setUp("steam:1", SaveState(Conflict))
        hold = CompletableDeferred()
        val page = launch { syncer.sync("steam:1", SaveSyncStep.KeepPhone) }
        runCurrent()
        page.cancel()
        hold!!.complete(Unit)
        page.join()
        assertEquals(SaveState(InSync, syncedAt = 1000), saves())
    }

    @Test
    fun `a new server gets the games played before it`() = runTest {
        setUp("steam:1", SaveState())
        setUp("steam:2", SaveState(InSync, syncedAt = 5))
        server.value = SelfHostedServerStatus()
        start()
        assertTrue(synced.isEmpty())
        server.value = SelfHostedServerStatus("https://saves.example.org")
        runCurrent()
        assertEquals(listOf("steam:1" to BothWays), synced)
    }

    @Test
    fun `installers, games of GameNative and games never started aren't synced`() = runTest {
        setUp("steam:1", SaveState()) { copy(exe = "/games/a/setup.exe") }
        setUp("steam:2", SaveState()) { copy(player = GamePlayer.GameNative) }
        setUp("steam:3", SaveState()) { copy(engineGameId = null) }
        start()
        assertTrue(syncer.beforeGame("steam:1"))
        assertTrue(synced.isEmpty())
    }
}
