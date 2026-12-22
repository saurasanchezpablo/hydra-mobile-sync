package gg.hydralauncher.mobile.core.downloads

import gg.hydralauncher.mobile.core.downloads.ArchiveReader.Entry
import gg.hydralauncher.mobile.core.downloads.ArchiveReader.Type
import gg.hydralauncher.mobile.core.model.DownloadFailure
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** An archive made of [entries] and their contents. */
internal class FakeArchive(private val entries: List<Pair<Entry, String>>) : ArchiveReader {
    private var index = -1
    private var unread = true
    override fun next(): Entry? {
        index++
        unread = true
        return entries.getOrNull(index)?.first
    }

    override fun read(buffer: ByteBuffer) {
        if (unread) buffer.put(entries[index].second.toByteArray())
        unread = false
    }

    override val position: Long get() = index.toLong()
    override fun close() = Unit
}

internal fun entry(name: String, content: String = name) = Entry(name, Type.File, content.length.toLong()) to content

class UnpackerTest {

    private val parent = Files.createTempDirectory("unpack").toFile()
    private val folder = File(parent, "game").apply { mkdirs() }

    private fun unpack(vararg entries: Pair<Entry, String>) = runBlocking {
        Unpacker { FakeArchive(entries.toList()) }.unpack(emptyList(), folder) {}
    }

    private fun written() = parent.walkTopDown().filter { it.isFile }.map { it.relativeTo(parent).path }.toSet()

    @Test
    fun aHostileArchiveStaysInTheFolder() {
        unpack(
            entry("../evil1"),
            entry("/etc/evil2"),
            entry("a/../../../evil3"),
            entry("..\\evil4"),
            Entry("link", Type.Other) to "",
            entry("link/evil5"),
        )
        assertEquals(setOf("game/evil1", "game/etc/evil2", "game/a/evil3", "game/evil4", "game/link/evil5"), written())
        assertTrue(Files.isDirectory(File(folder, "link").toPath()) && !Files.isSymbolicLink(File(folder, "link").toPath()))
    }

    @Test
    fun repeatedFilesAreCopied() {
        unpack(entry("a", "data"), Entry("b", Type.File, sameAs = "a") to "")
        assertEquals("data", File(folder, "b").readText())
    }

    @Test
    fun aRepeatedFileCantBringInOneFromOutside() {
        File(parent, "secret").writeText("x")
        val problem = assertThrows(DownloadProblem::class.java) { unpack(Entry("b", Type.File, sameAs = "../secret") to "") }
        assertEquals(DownloadFailure.BadArchive, problem.failure)
    }

    @Test
    fun saysWhenThereIsAPassword() {
        val problem = assertThrows(DownloadProblem::class.java) { unpack(Entry("a", Type.File, encrypted = true) to "") }
        assertEquals(DownloadFailure.PasswordProtected, problem.failure)
    }

    @Test
    fun aFileCutShortIsAnError() {
        val problem = assertThrows(DownloadProblem::class.java) { unpack(Entry("a", Type.File, size = 100) to "short") }
        assertEquals(DownloadFailure.BadArchive, problem.failure)
    }

    @Test
    fun anEmptyArchiveIsAnError() {
        val problem = assertThrows(DownloadProblem::class.java) { unpack() }
        assertEquals(DownloadFailure.BadArchive, problem.failure)
    }

    @Test
    fun saysHowMuchSpaceIsMissing() {
        val problem = assertThrows(DownloadProblem::class.java) { unpack(Entry("a", Type.File, size = Long.MAX_VALUE / 2) to "") }
        assertEquals(DownloadFailure.NoSpace, problem.failure)
        assertTrue(problem.missingBytes > 0)
        assertEquals(0, missingSpace(needed = 100, free = SPARE_BYTES + 100))
        assertEquals(1, missingSpace(needed = 101, free = SPARE_BYTES + 100))
    }
}
