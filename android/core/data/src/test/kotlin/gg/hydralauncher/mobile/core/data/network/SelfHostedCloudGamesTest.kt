package gg.hydralauncher.mobile.core.data.network

import gg.hydralauncher.mobile.core.model.CloudBackupsSummary
import gg.hydralauncher.mobile.core.model.SelfHostedServerStatus
import gg.hydralauncher.mobile.core.network.HydraJson
import gg.hydralauncher.mobile.core.network.model.GameArtifactDto
import gg.hydralauncher.mobile.core.network.model.LibrarySnapshotDto
import gg.hydralauncher.mobile.core.network.selfhosted.SelfHostedServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SelfHostedCloudGamesTest {

    private fun fixture(name: String) = requireNotNull(javaClass.classLoader?.getResource("$name.json")).readText()

    @Test
    fun listsTheServersSnapshotsAndBackups() {
        val games = selfHostedCloudGames(
            HydraJson.decodeFromString<List<LibrarySnapshotDto>>(fixture("self_hosted_snapshots")),
            HydraJson.decodeFromString<List<GameArtifactDto>>(fixture("self_hosted_artifacts")),
        )
        // newest snapshot first, retained versions left out, then games with only backups
        assertEquals(listOf("launchbox:2129", "steam:620", "steam:400"), games.map { it.gameId })
        val port = games[0]
        assertEquals("sm64", port.recompilationSlug)
        assertEquals("2129", port.title)
        assertNull(port.backups)
        val portal = games[1]
        assertEquals("Portal 2", portal.title)
        assertEquals(4, portal.snapshot?.fileCount)
        assertEquals("https://example.com/620.jpg", portal.iconUrl)
        assertEquals(CloudBackupsSummary(2, 150), portal.backups)
        assertEquals("400", games[2].title)
        assertEquals(CloudBackupsSummary(1, 70), games[2].backups)
    }

    @Test
    fun reportsWhatTheServerCanDo() {
        val url = "https://saves.example.com/".toHttpUrl()
        fun probe(vararg features: String, error: String? = null) = SelfHostedServer.Probe(features.toSet(), "5.0.3", error, 0)
        assertEquals(SelfHostedServerStatus(), selfHostedStatus(SelfHostedServer.State(null)))
        assertEquals(SelfHostedServerStatus.State.Checking, selfHostedStatus(SelfHostedServer.State(url)).state)
        assertEquals(
            SelfHostedServerStatus("https://saves.example.com", SelfHostedServerStatus.State.Online, "5.0.3"),
            selfHostedStatus(SelfHostedServer.State(url, probe("cloud-saves-v2", "launcher-5"))),
        )
        assertEquals(SelfHostedServerStatus.State.Outdated, selfHostedStatus(SelfHostedServer.State(url, probe("cloud-saves-v2"))).state)
        assertEquals(
            SelfHostedServerStatus.State.Unreachable,
            selfHostedStatus(SelfHostedServer.State(url, probe("cloud-saves-v2", "launcher-5", error = "ECONNREFUSED"))).state,
        )
    }
}
