package gg.hydralauncher.mobile.core.saves

import gg.hydralauncher.mobile.core.data.repository.SelfHostedRepository
import gg.hydralauncher.mobile.core.model.SaveSyncGame
import gg.hydralauncher.mobile.core.model.SaveSyncReport
import gg.hydralauncher.mobile.core.model.SaveSyncResult
import gg.hydralauncher.mobile.core.model.SaveSyncStep
import gg.hydralauncher.mobile.core.model.SelfHostedServerStatus
import gg.hydralauncher.mobile.core.network.auth.AuthTokenSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineSaveSyncRepositoryTest {

    private val game = SaveSyncGame(
        id = "steam:1091500",
        title = "A \"quoted\" game",
        exe = "/storage/emulated/0/Games/Game/bin/game.exe",
        folder = "/storage/emulated/0/Games/Game",
        prefix = "/data/user/0/app/files/amphora/prefixes/one",
    )

    private var server: String? = "https://saves.example.org/"
    private var token: String? = "the-token"
    private var supported = true
    private var usedBefore = false
    private var answer: () -> String = { reply(state = "synced") }
    private val requests = mutableListOf<JsonObject>()

    private suspend fun sync(step: SaveSyncStep = SaveSyncStep.BothWays): SaveSyncResult = report(step).result

    private suspend fun report(step: SaveSyncStep): SaveSyncReport {
        val selfHosted = object : SelfHostedRepository {
            override val status = MutableStateFlow(SelfHostedServerStatus(server))
            override suspend fun setUrl(url: String) = error("not used")
            override suspend fun check() = error("not used")
        }
        val tokens = object : AuthTokenSource {
            override fun accessToken() = token
            override fun refreshAfterRejection(rejected: String) = error("not used")
        }
        return EngineSaveSyncRepository(selfHosted, tokens, supported, { usedBefore }) { request ->
            requests += Json.parseToJsonElement(request).jsonObject
            answer()
        }.sync(game, step)
    }

    private fun reply(state: String? = null, error: String? = null, phone: String? = null, server: String? = null): String {
        fun text(value: String?) = value?.let { "\"$it\"" }
        return """{"action":${text(state?.let { "none" })},"state":${text(state)},"error":${text(error)},
            "phoneChangedAt":${text(phone)},"serverChangedAt":${text(server)}}"""
    }

    @Test
    fun `the engine is told the game, the server and the account`() = runTest {
        sync(SaveSyncStep.BeforeGame)

        assertEquals(
            mapOf(
                "step" to "beforeGame",
                "server" to "https://saves.example.org/",
                "accessToken" to "the-token",
                "shop" to "steam",
                "objectId" to "1091500",
                "title" to "A \"quoted\" game",
                "executable" to game.exe,
                "folder" to game.folder,
                "prefix" to game.prefix,
            ),
            requests.single().mapValues { it.value.jsonPrimitive.content },
        )
    }

    @Test
    fun `every step has its name in the engine`() = runTest {
        SaveSyncStep.entries.forEach { sync(it) }

        assertEquals(
            listOf("beforeGame", "sync", "keepPhone", "keepServer"),
            requests.map { it.getValue("step").jsonPrimitive.content },
        )
    }

    @Test
    fun `every answer means something`() = runTest {
        val states = mapOf(
            "synced" to SaveSyncResult.InSync,
            "untracked" to SaveSyncResult.InSync,
            "local-ahead" to SaveSyncResult.PhoneAhead,
            "remote-ahead" to SaveSyncResult.Incomplete,
            "partial" to SaveSyncResult.Incomplete,
            "conflict" to SaveSyncResult.Conflict,
        )
        states.forEach { (state, result) ->
            answer = { reply(state = state) }
            assertEquals(state, result, sync())
        }
        val errors = mapOf(
            "offline" to SaveSyncResult.Offline,
            "unsupported" to SaveSyncResult.Unavailable,
            "no_prefix" to SaveSyncResult.NeverStarted,
            "outside_game_folders" to SaveSyncResult.Failed,
            "http_500" to SaveSyncResult.Failed,
        )
        errors.forEach { (error, result) ->
            answer = { reply(error = error) }
            assertEquals(error, result, sync())
        }
    }

    @Test
    fun `a conflict says when each side changed`() = runTest {
        answer = { reply(state = "conflict", phone = "1970-01-01T00:00:01.500Z", server = "1970-01-01T00:00:02.500+00:00") }
        assertEquals(
            SaveSyncReport(SaveSyncResult.Conflict, phoneChangedAt = 1500, serverChangedAt = 2500),
            report(SaveSyncStep.BothWays),
        )
        answer = { reply(state = "conflict", phone = "1970-01-01T00:00:01.500Z", server = "some day") }
        assertEquals(SaveSyncReport(SaveSyncResult.Conflict, phoneChangedAt = 1500), report(SaveSyncStep.BothWays))
    }

    @Test
    fun `an answer that makes no sense or an engine that breaks is a failed sync`() = runTest {
        val broken = listOf<() -> String>(
            { throw RuntimeException("it broke") },
            { throw UnsatisfiedLinkError("no hydra_saves") },
            { throw NoClassDefFoundError("SaveEngine") },
            { reply(state = "something new") },
            { reply() },
            { "not json" },
        )
        broken.forEach {
            answer = it
            assertEquals(SaveSyncResult.Failed, sync())
        }
    }

    @Test
    fun `without a server, an account or the engine nothing is asked`() = runTest {
        server = null
        assertEquals(SaveSyncResult.Unavailable, sync())
        server = "https://saves.example.org/"
        token = null
        assertEquals(SaveSyncResult.Unavailable, sync())
        token = "the-token"
        supported = false
        assertEquals(SaveSyncResult.Unavailable, sync())
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `an engine used before is asked without a server or an account, to undo what was cut short`() = runTest {
        usedBefore = true
        answer = { reply(error = "unsupported") }
        server = null
        assertEquals(SaveSyncResult.Unavailable, sync(SaveSyncStep.BeforeGame))
        server = "https://saves.example.org/"
        token = null
        assertEquals(SaveSyncResult.Unavailable, sync(SaveSyncStep.BeforeGame))
        assertEquals(listOf("", ""), requests.map { it.getValue("accessToken").jsonPrimitive.content })
        assertEquals("", requests.first().getValue("server").jsonPrimitive.content)
    }
}
