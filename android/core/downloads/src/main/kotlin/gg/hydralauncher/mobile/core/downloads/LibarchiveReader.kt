package gg.hydralauncher.mobile.core.downloads

import gg.hydralauncher.mobile.core.model.DownloadFailure
import java.io.File
import java.nio.ByteBuffer
import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry
import me.zhanghai.android.libarchive.ArchiveException

/** zip, 7z and rar through libarchive. It can tell that a rar or 7z has a password, but not use one. */
internal class LibarchiveReader(volumes: List<File>) : ArchiveReader {

    private val archive = Archive.readNew()

    init {
        try {
            problems {
                Archive.setCharset(archive, Charsets.UTF_8.name().toByteArray())
                Archive.readSupportFilterAll(archive)
                Archive.readSupportFormatZip(archive)
                Archive.readSupportFormat7zip(archive)
                Archive.readSupportFormatRar(archive)
                Archive.readSupportFormatRar5(archive)
                Archive.readOpenFileNames(archive, volumes.map { it.path.toByteArray() }.toTypedArray(), BLOCK_BYTES)
            }
        } catch (problem: DownloadProblem) {
            close()
            throw problem
        }
    }

    override fun next(): ArchiveReader.Entry? = problems {
        val entry = Archive.readNextHeader(archive)
        if (entry == 0L) return null
        val sameAs = ArchiveEntry.hardlink(entry)?.toString(Charsets.UTF_8) ?: ArchiveEntry.hardlinkUtf8(entry)
        ArchiveReader.Entry(
            // shortcut: names in an old code page lose their accents, until one can be chosen
            name = (ArchiveEntry.pathname(entry)?.toString(Charsets.UTF_8) ?: ArchiveEntry.pathnameUtf8(entry)).orEmpty(),
            type = when (ArchiveEntry.filetype(entry)) {
                ArchiveEntry.AE_IFDIR -> ArchiveReader.Type.Directory
                // some rar files don't say what an entry is
                ArchiveEntry.AE_IFREG, 0 -> ArchiveReader.Type.File
                else -> if (sameAs != null) ArchiveReader.Type.File else ArchiveReader.Type.Other
            },
            size = if (ArchiveEntry.sizeIsSet(entry)) ArchiveEntry.size(entry) else null,
            sameAs = sameAs,
            encrypted = ArchiveEntry.isEncrypted(entry),
        )
    }

    override fun read(buffer: ByteBuffer) = problems { Archive.readData(archive, buffer) }

    override val position: Long get() = Archive.filterBytes(archive, RAW_BYTES)

    override fun close() = Archive.readFree(archive)

    private inline fun <T> problems(block: () -> T): T = try {
        block()
    } catch (error: ArchiveException) {
        val failure = if (Archive.readHasEncryptedEntries(archive) > 0) DownloadFailure.PasswordProtected else DownloadFailure.BadArchive
        throw DownloadProblem(failure, cause = error)
    }

    private companion object {
        const val BLOCK_BYTES = 64L * 1024

        /** libarchive's filter number for the file as it is on disk. */
        const val RAW_BYTES = -1
    }
}
