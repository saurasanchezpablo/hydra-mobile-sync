package gg.hydralauncher.mobile.feature.play

import java.io.File
import kotlin.concurrent.thread
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaySetupStoreTest {
    @Test
    fun changesFromSeveralThreadsAreSavedInOrder() {
        val preferences = FakePreferences()
        val store = PlaySetupStore(preferences.context)
        store.update("steam:1") { PlaySetup("/games/a", "/games/a/Game.exe", GamePlayer.Hydra) }
        List(4) {
            thread { repeat(500) { store.update("steam:1") { it?.copy(reportedSeconds = it.reportedSeconds + 1) } } }
        }.forEach(Thread::join)
        val seconds = preferences.saved.map { Json.decodeFromString<Map<String, PlaySetup>>(it).getValue("steam:1").reportedSeconds }
        assertEquals((0L..2000L).toList(), seconds)
    }

    @Test
    fun otherFilesOfTheGameGoOnInTheSameWindowsFolders() {
        val folder = File("/games/b")
        val program = File("/games/b/Game.exe")
        val first = setupWith(null, folder, program, GamePlayer.Hydra)
        assertEquals(PlaySetup("/games/b", "/games/b/Game.exe", GamePlayer.Hydra), first)

        val played = PlaySetup("/games/a", "/games/a/Game.exe", GamePlayer.Hydra, 7, "one", 60, saves = SaveState(syncedAt = 5))
        val second = setupWith(played, folder, program, GamePlayer.GameNative)
        assertEquals(PlaySetup("/games/b", "/games/b/Game.exe", GamePlayer.Hydra, prefixId = "one", saves = SaveState(syncedAt = 5)), second)
        val tuned = played.copy(performance = Performance(PlayResolution.P540, frameRate = 30))
        assertEquals(tuned.performance, setupWith(tuned, folder, program, GamePlayer.Hydra).performance)
        // and the ones after that, whichever program has run in between
        assertEquals("one", setupWith(second.copy(engineGameId = "two"), folder, program, GamePlayer.Hydra).prefix)
    }
}
