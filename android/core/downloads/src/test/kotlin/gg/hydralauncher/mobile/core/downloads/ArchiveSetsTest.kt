package gg.hydralauncher.mobile.core.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class ArchiveSetsTest {

    @Test
    fun groupsVolumesInOrder() {
        assertEquals(
            listOf(
                listOf("a.part1.rar", "a.part2.rar", "a.part10.rar"),
                listOf("b.7z.001", "b.7z.002"),
                listOf("C.rar", "c.r00", "c.r01", "c.s00"),
                listOf("d.zip"),
            ),
            archiveSets(
                listOf("c.s00", "a.part10.rar", "b.7z.002", "c.r01", "a.part2.rar", "readme.txt", "C.rar", "d.zip", "a.part1.rar", "c.r00", "b.7z.001"),
            ),
        )
    }

    @Test
    fun archivesNextToAProgramAreItsOwn() {
        assertEquals(emptyList<List<String>>(), archiveSets(listOf("Setup.EXE", "data.zip", "data.part1.rar")))
    }

    @Test
    fun leavesOtherFilesAlone() {
        // .r00 without its .rar is somebody else's file
        assertEquals(emptyList<List<String>>(), archiveSets(listOf("rom.r00", "disc.iso", "zip", "save.7z.bak")))
    }
}
