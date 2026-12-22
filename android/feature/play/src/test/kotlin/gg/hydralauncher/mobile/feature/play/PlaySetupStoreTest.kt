package gg.hydralauncher.mobile.feature.play

import android.content.ContextWrapper
import android.content.SharedPreferences
import java.lang.reflect.Proxy
import java.util.Collections
import kotlin.concurrent.thread
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaySetupStoreTest {
    /** Every text saved, oldest first. */
    private val saved = Collections.synchronizedList(mutableListOf<String>())

    private val context = object : ContextWrapper(null) {
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = fake { method, _ ->
            if (method == "edit") editor() else null
        }
    }

    private fun editor(): SharedPreferences.Editor {
        var text = ""
        lateinit var editor: SharedPreferences.Editor
        editor = fake { method, args ->
            when (method) {
                "putString" -> editor.also { text = args[1] as String }
                "apply" -> saved.add(text).let { null }
                else -> error("Unexpected $method")
            }
        }
        return editor
    }

    private inline fun <reified T> fake(crossinline answer: (method: String, args: Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args -> answer(method.name, args ?: emptyArray()) } as T

    @Test
    fun changesFromSeveralThreadsAreSavedInOrder() {
        val store = PlaySetupStore(context)
        store.update("steam:1") { PlaySetup("/games/a", "/games/a/Game.exe", GamePlayer.Hydra) }
        List(4) {
            thread { repeat(500) { store.update("steam:1") { it?.copy(reportedSeconds = it.reportedSeconds + 1) } } }
        }.forEach(Thread::join)
        val seconds = saved.map { Json.decodeFromString<Map<String, PlaySetup>>(it).getValue("steam:1").reportedSeconds }
        assertEquals((0L..2000L).toList(), seconds)
    }
}
