package gg.hydralauncher.mobile.core.downloads

import gg.hydralauncher.mobile.core.model.DownloadFailure
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import javax.inject.Inject
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Reads an archive from start to end. */
internal interface ArchiveReader : Closeable {
    /** Moves to the next entry; null after the last one. */
    fun next(): Entry?

    /** Fills [buffer] with the current entry's data; leaves it empty at the end. */
    fun read(buffer: ByteBuffer)

    /** Bytes of the archive itself read so far. */
    val position: Long

    class Entry(
        val name: String,
        val type: Type,
        val size: Long? = null,
        /** The entry has no data of its own: it's the same file as this earlier one. */
        val sameAs: String? = null,
        val encrypted: Boolean = false,
    )

    enum class Type { File, Directory, Other }

    fun interface Opener {
        /** Opens an archive made of [volumes], in order. */
        fun open(volumes: List<File>): ArchiveReader
    }
}

internal class Unpacker @Inject constructor(private val opener: ArchiveReader.Opener) {

    /**
     * Unpacks into [folder], which starts out empty. Links and other special files are left out:
     * shared storage has none, and they could point anywhere. An archive with nothing in it is a
     * damaged one.
     */
    suspend fun unpack(volumes: List<File>, folder: File, onProgress: (bytesRead: Long) -> Unit) {
        val paths = SafePaths()
        val written = HashMap<String, File>()
        val buffer = ByteBuffer.allocateDirect(BUFFER_BYTES)
        var isEmpty = true
        opener.open(volumes).use { reader ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = reader.next() ?: break
                isEmpty = false
                if (entry.encrypted) throw DownloadProblem(DownloadFailure.PasswordProtected)
                when (entry.type) {
                    ArchiveReader.Type.Directory -> paths.directory(entry.name)?.let { folder.inside(it).mkdirs() }
                    ArchiveReader.Type.Other -> Unit
                    ArchiveReader.Type.File -> {
                        val target = folder.inside(paths.file(entry.name) ?: continue)
                        target.parentFile?.mkdirs()
                        if (entry.sameAs == null) {
                            write(reader, entry, target, buffer, onProgress)
                        } else {
                            val original = written[entry.sameAs] ?: throw DownloadProblem(DownloadFailure.BadArchive)
                            folder.requireSpace(original.length())
                            original.copyTo(target)
                        }
                        written[entry.name] = target
                    }
                }
            }
        }
        if (isEmpty) throw DownloadProblem(DownloadFailure.BadArchive)
    }

    private suspend fun write(reader: ArchiveReader, entry: ArchiveReader.Entry, target: File, buffer: ByteBuffer, onProgress: (Long) -> Unit) {
        val folder = target.parentFile ?: throw IOException("No folder")
        folder.requireSpace(entry.size ?: 0)
        var size = 0L
        FileOutputStream(target).channel.use { output ->
            while (true) {
                currentCoroutineContext().ensureActive()
                buffer.clear()
                reader.read(buffer)
                buffer.flip()
                if (!buffer.hasRemaining()) break
                // an archive can hold more than it says
                if (size / SPACE_CHECK_BYTES != (size + buffer.remaining()) / SPACE_CHECK_BYTES) folder.requireSpace(0)
                size += buffer.remaining()
                while (buffer.hasRemaining()) output.write(buffer)
                onProgress(reader.position)
            }
        }
        if (entry.size != null && entry.size != size) throw DownloadProblem(DownloadFailure.BadArchive)
    }

    private companion object {
        const val BUFFER_BYTES = 1024 * 1024
        const val SPACE_CHECK_BYTES = 64L * 1024 * 1024
    }
}
