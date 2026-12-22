package gg.hydralauncher.mobile.core.data.local

import gg.hydralauncher.mobile.core.network.HydraJson
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.KSerializer

/** One value kept as JSON in [file]. Blocks on disk, so call it off the main thread. */
class JsonFile<T>(private val file: File, private val serializer: KSerializer<T>) {

    /** The saved value, or null if there's none or it no longer decodes. */
    fun read(): T? = try {
        HydraJson.decodeFromString(serializer, file.readText())
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    @Throws(IOException::class)
    fun write(value: T) = file.replaceWith(HydraJson.encodeToString(serializer, value).toByteArray())
}

/** Written aside and moved into place, so a crash never leaves half a file. */
@Throws(IOException::class)
fun File.replaceWith(bytes: ByteArray) {
    parentFile?.mkdirs()
    val temp = File(parentFile, "$name.tmp")
    temp.writeBytes(bytes)
    Files.move(temp.toPath(), toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}
