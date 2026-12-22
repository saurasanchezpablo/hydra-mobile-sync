package gg.hydralauncher.mobile.core.downloads

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SafePathsTest {

    private fun file(raw: String) = SafePaths().file(raw)

    @Test
    fun nothingLeadsOutOfTheFolder() {
        assertEquals("evil.sh", file("../../evil.sh"))
        assertEquals("a/evil.sh", file("a/../../evil.sh"))
        assertEquals("data/data/app/evil", file("/data/data/app/evil"))
        assertEquals("C_/Windows/evil.dll", file("C:\\Windows\\evil.dll"))
        assertEquals("evil", file("..\\..\\evil"))
        // trimmed names must not turn into .. afterwards
        assertEquals("x", file(".. /.. ./x"))
        assertEquals("a/b", file("a//./b"))
        assertNull(file(".."))
        assertNull(file("/"))
        assertNull(file(""))
    }

    @Test
    fun everyPathResolvesInsideTheFolder() {
        val folder = File("/storage/emulated/0/Download/Hydra/Game")
        val pieces = listOf("..", ".", "", " ", "...", ".. ", "a", "/", "\\", "C:", "\u0000", "~")
        for (a in pieces) for (b in pieces) for (c in pieces) {
            val path = file("$a/$b\\$c") ?: continue
            val resolved = File(folder, path).toPath().normalize()
            assertTrue("$a/$b\\$c -> $path", resolved.startsWith(folder.toPath()) && resolved != folder.toPath())
        }
    }

    @Test
    fun replacesWhatSharedStorageRefuses() {
        assertEquals("a_b_c_d_e_f_.txt", file("a:b*c?d<e>f|.txt"))
        assertEquals("tab_here", file("tab\there"))
        assertEquals("dots", file("dots. ."))
        assertEquals("Игра/日本語.iso", file("Игра/日本語.iso"))
        val long = file("é".repeat(200) + ".7z")!!
        assertTrue(long.endsWith(".7z") && long.toByteArray().size <= 240)
    }

    @Test
    fun differentFilesNeverShareAPath() {
        val paths = SafePaths()
        assertEquals("Data/a.bin", paths.file("Data/a.bin"))
        assertEquals("data/A (2).bin", paths.file("data/A.bin"))
        assertEquals("Data/a (3).bin", paths.file("Data/a.bin"))
        assertEquals("a_b", paths.file("a:b"))
        assertEquals("a_b (2)", paths.file("a?b"))
        // a file where another one needs a folder, and the reverse
        assertEquals("a_b (3)/c", paths.file("a:b/c"))
        assertEquals("Data (2)", paths.file("Data"))
    }

    @Test
    fun aLinkInTheFolderIsNotFollowedOut() {
        val folder = Files.createTempDirectory("game").toFile()
        val outside = Files.createTempDirectory("outside").toFile()
        Files.createSymbolicLink(File(folder, "link").toPath(), outside.toPath())
        assertThrows(IOException::class.java) { folder.inside("link/evil") }
        assertEquals(File(folder, "a/b"), folder.inside("a/b"))
        // deleting the game takes the link, not what it points to
        File(outside, "keep").writeText("x")
        deleteTree(folder)
        assertTrue(!folder.exists() && File(outside, "keep").exists())
    }
}
