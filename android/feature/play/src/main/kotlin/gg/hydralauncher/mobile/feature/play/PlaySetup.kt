package gg.hydralauncher.mobile.feature.play

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import gg.hydralauncher.mobile.core.model.SaveSyncResult
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** What runs a game on this phone. */
@Serializable
internal enum class GamePlayer { Hydra, GameNative }

/** How one Hydra game runs on this phone. */
@Serializable
internal data class PlaySetup(
    /** Absolute path of the game's folder. */
    val folder: String,
    /** Absolute path of the program that starts the game. */
    val exe: String,
    val player: GamePlayer,
    /** The number GameNative knows the folder by, once GameNative was chosen. */
    val gameNativeId: Int? = null,
    /** The game's id in the built-in player, once it has run there. */
    val engineGameId: String? = null,
    /** How much of the built-in player's play time Hydra's API already has. */
    val reportedSeconds: Long = 0,
    /** The Windows folders it goes on in, when another program of the game ran before. */
    val prefixId: String? = null,
    val saves: SaveState = SaveState(),
    val performance: Performance = Performance(),
) {
    /** The Windows folders the game runs in, once it has run in the built-in player. A program's first ones have its id. */
    val prefix: String? get() = prefixId ?: engineGameId
}

/** How the game's saves stand with the server's. */
@Serializable
internal data class SaveState(
    /** How the last sync ended; null when the game ran since then, or was never synced. */
    val result: SaveSyncResult? = null,
    /** When both sides last had the same save. */
    val syncedAt: Long? = null,
    /** In a conflict, when each side's save last changed. */
    val phoneChangedAt: Long? = null,
    val serverChangedAt: Long? = null,
)

/** A game's setup with other files. It goes on in the Windows folders it had [before], where its saves are. */
internal fun setupWith(before: PlaySetup?, folder: File, program: File, fallback: GamePlayer) =
    PlaySetup(
        folder.path,
        program.path,
        before?.player ?: fallback,
        prefixId = before?.prefix,
        saves = before?.saves ?: SaveState(),
        performance = before?.performance ?: Performance(),
    )

/** Every game set up to run on this phone, by Hydra game id. */
@Singleton
internal class PlaySetupStore @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read())

    /** Changes come from several threads: the last one made must also be the last one saved. */
    private val lock = Any()

    val setups: StateFlow<Map<String, PlaySetup>> = state.asStateFlow()

    fun update(gameId: String, transform: (PlaySetup?) -> PlaySetup?) {
        synchronized(lock) {
            val changed = transform(state.value[gameId]) ?: return
            state.value += gameId to changed
            prefs.edit().putString(KEY_SETUPS, Json.encodeToString(state.value)).apply()
        }
    }

    private fun read(): Map<String, PlaySetup> = try {
        prefs.getString(KEY_SETUPS, null)?.let { LENIENT.decodeFromString<Map<String, PlaySetup>>(it) }.orEmpty()
    } catch (_: SerializationException) {
        emptyMap()
    }

    private companion object {
        /** Left out of backups: another phone has neither the files nor the players. */
        const val PREFS = "hydra_play"
        const val KEY_SETUPS = "setups"
        val LENIENT = Json { ignoreUnknownKeys = true }
    }
}
