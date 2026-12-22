package gg.hydralauncher.mobile.feature.play

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GameFolderTest {
    @get:Rule val temp = TemporaryFolder()

    private val storage = File("/storage/emulated/0")

    private fun file(path: String, size: Int = 1) = File(temp.root, path).apply {
        parentFile!!.mkdirs()
        writeBytes(ByteArray(size))
    }

    private fun names() = findPrograms(temp.root).map { it.relativeTo(temp.root).path }

    @Test
    fun pickedFoldersBecomePaths() {
        val files = "com.android.externalstorage.documents"
        assertEquals(File("/storage/emulated/0/Download/Celeste"), pickedFolder(files, "primary:Download/Celeste", storage))
        assertEquals(File("/storage/1A2B-3C4D/Games/Celeste"), pickedFolder(files, "1A2B-3C4D:Games/Celeste", storage))
        assertEquals(File("/storage/emulated/0/Documents/Celeste"), pickedFolder(files, "home:Celeste", storage))
        // The whole phone isn't a game, and cloud folders have no path.
        assertNull(pickedFolder(files, "primary:", storage))
        assertNull(pickedFolder("com.google.android.apps.docs.storage", "acc=1;doc=2", storage))
    }

    @Test
    fun theGameComesBeforeItsHelpersAndInstallers() {
        file("setup.exe", size = 900)
        file("Launcher.exe", size = 10)
        file("Celeste.EXE", size = 500)
        file("Game/Binaries/Win64/Game-Win64-Shipping.exe", size = 800)
        listOf("unins000.exe", "UnityCrashHandler64.exe", "_Redist/VC_redist.x64.exe", "_Redist/dxsetup.exe", "UE4PrereqSetup_x64.exe").forEach(::file)
        file("readme.txt")
        assertEquals(listOf("Celeste.EXE", "Launcher.exe", "Game/Binaries/Win64/Game-Win64-Shipping.exe", "setup.exe"), names())
    }

    @Test
    fun installersAreToldApartFromGames() {
        assertTrue(listOf("setup.exe", "Setup_1.2.exe", "install.exe", "game-installer.exe").all { isInstaller(File(it)) })
        assertTrue(listOf("Celeste.exe", "installation 01.exe", "upset.exe").none { isInstaller(File(it)) })
    }

    @Test
    fun choosingTheFolderAgainKeepsTheProgram() {
        val found = listOf(File("/games/a/Celeste.exe"), File("/games/a/Launcher.exe"))
        assertEquals(found[1], pickProgram(found, current = "/games/a/Launcher.exe"))
        assertEquals(found[0], pickProgram(found, current = "/games/a/Gone.exe"))
        assertEquals(found[0], pickProgram(found, current = null))
        assertNull(pickProgram(emptyList(), current = "/games/a/Launcher.exe"))
        // After installing, the game takes over from its installer.
        val installed = listOf(File("/games/a/Celeste.exe"), File("/games/a/setup.exe"))
        assertEquals(installed[0], pickProgram(installed, current = "/games/a/setup.exe"))
    }

    @Test
    fun gameNativeGetsANumberItKeeps() {
        val id = gameNativeId(temp.root)
        assertTrue(id > 0)
        assertEquals("""{"appId":$id}""", File(temp.root, ".gamenative").readText())
        assertEquals(id, gameNativeId(temp.root))
    }

    @Test
    fun aNumberGameNativeAlreadyGaveWins() {
        val file = File(temp.root, ".gamenative")
        file.writeText("""{"appId":4021,"steamgriddbFetched":true}""")
        assertEquals(4021, gameNativeId(temp.root))
        file.writeText("77")
        assertEquals(77, gameNativeId(temp.root))
        // Not ours to repair.
        file.writeText("not json")
        assertTrue(gameNativeId(temp.root) > 0)
        assertEquals("not json", file.readText())
    }

    @Test
    fun aFileThatCannotBeReadStillGivesANumber() {
        File(temp.root, ".gamenative").apply {
            writeText("77")
            setReadable(false)
        }
        assertTrue(gameNativeId(temp.root) > 0)
    }
}
