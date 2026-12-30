package gg.hydralauncher.mobile.feature.play

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.lang.reflect.Proxy
import java.util.Collections

/** Empty preferences for a [PlaySetupStore], which only writes one text to them. */
internal class FakePreferences {
    /** Every text saved, oldest first. */
    val saved: MutableList<String> = Collections.synchronizedList(mutableListOf())

    val context: Context = object : ContextWrapper(null) {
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
}
