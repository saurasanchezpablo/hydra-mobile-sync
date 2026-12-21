package gg.hydralauncher.mobile.feature.play

import app.amphora.sdk.library.Game
import app.amphora.sdk.library.PeArch
import org.junit.Assert.assertEquals
import org.junit.Test

class UnreportedPlayTest {
    private fun played(id: String, seconds: Long) =
        Game(id, "Game", "/games/$id.exe", "", 1, PeArch.X64, addedAt = 1, lastPlayedAt = 50, playSeconds = seconds)

    private fun setup(engineGameId: String?, reported: Long = 0, exe: String = "/games/a/Game.exe") =
        PlaySetup("/games/a", exe, GamePlayer.Hydra, engineGameId = engineGameId, reportedSeconds = reported)

    @Test
    fun onlyTimeTheApiHasNotTakenIsSent() {
        val setups = mapOf(
            "steam:1" to setup("one", reported = 100),
            "steam:2" to setup("two", reported = 300),
            "steam:3" to setup(null),
            "steam:4" to setup("gone"),
        )
        assertEquals(
            listOf(UnreportedPlay("steam:1", "one", seconds = 150, totalSeconds = 250, playedAt = 50)),
            unreportedPlay(setups, listOf(played("one", 250), played("two", 300), played("other", 900))),
        )
    }

    @Test
    fun runningTheInstallerIsNotPlaying() {
        val setups = mapOf("steam:1" to setup("one", exe = "/games/a/setup.exe"))
        assertEquals(emptyList<UnreportedPlay>(), unreportedPlay(setups, listOf(played("one", 250))))
    }
}
