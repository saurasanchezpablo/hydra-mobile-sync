package gg.hydralauncher.mobile.core.data.auth

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import gg.hydralauncher.mobile.core.model.DebridService
import java.io.IOException
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/** The debrid services' tokens. Blocking; call off the main thread. */
internal interface DebridTokenStore {
    /** Null when there's none. Throws an [IOException] when it can't be read right now. */
    fun read(service: DebridService): String?

    /** Throws when it can't be stored. */
    fun write(service: DebridService, token: String)
    fun clear(service: DebridService)
}

/** Each token as a [SessionCipher]-sealed blob next to the session, in the file that's left out of backups. */
@Singleton
internal class EncryptedDebridTokenStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val cipher: SessionCipher,
) : DebridTokenStore {

    private val prefs: SharedPreferences by lazy { context.getSharedPreferences("hydra_auth", Context.MODE_PRIVATE) }

    override fun read(service: DebridService): String? {
        val blob = prefs.getString(key(service), null) ?: return null
        // one that can never be opened again is as good as none
        return openToken(blob, cipher) ?: null.also { clear(service) }
    }

    override fun write(service: DebridService, token: String) {
        if (!prefs.edit().putString(key(service), sealToken(token, cipher)).commit()) throw IOException("The token couldn't be written")
    }

    override fun clear(service: DebridService) {
        prefs.edit().remove(key(service)).commit()
    }

    private fun key(service: DebridService) = "debrid_${service.name}"
}

internal fun sealToken(token: String, cipher: SessionCipher): String = Base64.getEncoder().encodeToString(cipher.encrypt(token.toByteArray()))

/** Null when it can never be opened. */
@Throws(IOException::class)
internal fun openToken(blob: String, cipher: SessionCipher): String? = try {
    cipher.decrypt(Base64.getDecoder().decode(blob)).toString(Charsets.UTF_8)
} catch (_: SessionUnreadableException) {
    null
} catch (_: IllegalArgumentException) {
    null
} catch (error: Exception) {
    throw IOException("The Keystore isn't answering", error)
}
