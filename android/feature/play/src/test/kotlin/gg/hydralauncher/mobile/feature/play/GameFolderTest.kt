package gg.hydralauncher.mobile.feature.play

import gg.hydralauncher.mobile.core.model.GameDownload
import gg.hydralauncher.mobile.core.model.GameDownload.Status
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertTrue(listOf("GameSetup.exe", "game-setup-1.2.exe", "game_installer_v2.exe", "Install Game.exe", "CelesteInstall.exe").all { isInstaller(File(it)) })
        val versions = listOf("GameSetup-1.2.exe", "GameSetup_v1.2.exe", "GameSetup1.2.exe", "GameSetupV2.exe", "GameSetup (1).exe", "CelesteSetup-x64.exe")
        assertEquals(emptyList<String>(), versions.filterNot { isInstaller(File(it)) })
        val joined = listOf("GameInstaller-1.2.exe", "gamesetup.exe", "GAMESETUP.EXE", "game-setup1.2.exe")
        assertEquals(emptyList<String>(), joined.filterNot { isInstaller(File(it)) })
        val games = listOf("Celeste.exe", "installation 01.exe", "upset.exe", "Installation.exe", "CelesteInstallation.exe", "The Setups.exe")
        assertEquals(emptyList<String>(), games.filter { isInstaller(File(it)) })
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
    fun theGamesNewestFinishedDownloadHasItsFiles() {
        fun download(gameId: String, folder: String, status: Status) =
            GameDownload(folder, gameId, "Celeste", coverUrl = null, optionTitle = "Celeste v1", status, "Download/Hydra/$folder")

        val downloads = listOf(
            download("steam:504230", "Celeste (3)", Status.Downloading),
            download("steam:504230", "Celeste", Status.Completed),
            download("steam:504230", "Celeste (2)", Status.Completed),
            download("steam:1", "Other", Status.Completed),
        )
        assertEquals("Download/Hydra/Celeste (2)", finishedFolder(downloads, "steam:504230"))
        assertNull(finishedFolder(downloads.take(1), "steam:504230"))
        assertNull(finishedFolder(downloads, "steam:2"))
    }

    @Test
    fun aDownloadNeverReplacesFilesThatAreInUse() {
        val downloaded = File(temp.root, "Celeste")
        fun setup(folder: File, exe: String) = PlaySetup(folder.path, File(folder, exe).path, GamePlayer.Hydra)

        assertTrue(needsFiles(null, downloaded))
        file("Celeste/Celeste.exe")
        assertFalse(needsFiles(setup(downloaded, "Celeste.exe"), downloaded))
        // Downloaded again after deleting it, with another program.
        assertTrue(needsFiles(setup(downloaded, "Old.exe"), downloaded))
        // The newer download, once the older one is deleted.
        assertFalse(needsFiles(setup(downloaded, "Celeste.exe"), File(temp.root, "Celeste (2)")))
        assertTrue(needsFiles(setup(downloaded, "Old.exe"), File(temp.root, "Celeste (2)")))
        // Chosen by hand, maybe on a memory card that isn't in right now.
        assertFalse(needsFiles(setup(File("/storage/1A2B-3C4D/Celeste"), "Celeste.exe"), downloaded))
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
