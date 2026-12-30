package gg.hydralauncher.mobile.feature.play

import gg.hydralauncher.mobile.core.model.GameDownload
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private const val MAX_DEPTH = 5
private const val GAME_NATIVE_FILE = ".gamenative"

/** Programs that come with a game but never start it. */
private val HELPERS = Regex(
    "unins.*|vc_?redist.*|dx_?(web)?setup|dotnet.*|ndp\\d.*|.*crash(handler|report|pad|sender).*|oalinst|physx.*|ue\\w*prereq.*|quicksfv",
    RegexOption.IGNORE_CASE,
)

/** "setup" or "install" as a word of its own, or as the last one in a name like GameSetup. */
private val INSTALLERS = Regex(
    "setup.*|(.*[-_ .])?(setup|install(er)?)([-_ .].*)?|(?-i:.*[a-z0-9](Setup|Install(er)?))",
    RegexOption.IGNORE_CASE,
)

/**
 * The path behind a folder picked in the system's file picker, or null when the pick isn't a
 * folder on the phone or a memory card. [documentId] is "primary:Games/Celeste" or "1A2B-3C4D:Celeste".
 */
internal fun pickedFolder(authority: String?, documentId: String, primaryStorage: File): File? {
    if (authority != "com.android.externalstorage.documents") return null
    val volume = documentId.substringBefore(':')
    val path = documentId.substringAfter(':', "")
    if (path.isEmpty()) return null
    return when (volume) {
        "primary" -> File(primaryStorage, path)
        "home" -> File(primaryStorage, "Documents/$path")
        else -> File("/storage/$volume", path)
    }
}

/** Where the game's newest finished download is, under the phone's storage. [downloads] come oldest first. */
internal fun finishedFolder(downloads: List<GameDownload>, gameId: String): String? =
    downloads.lastOrNull { it.gameId == gameId && it.status == GameDownload.Status.Completed }?.folder

/** Whether a finished download in [folder] sets the game up: nothing did yet, or another download did and was deleted. */
internal fun needsFiles(setup: PlaySetup?, folder: File): Boolean =
    setup == null || (File(setup.folder).parentFile == folder.parentFile && !File(setup.exe).isFile)

/** The programs in [folder] that may start the game, best guess first and installers last. */
internal fun findPrograms(folder: File): List<File> = folder.walkTopDown()
    .maxDepth(MAX_DEPTH)
    .filter { it.isFile && it.extension.equals("exe", ignoreCase = true) && !HELPERS.matches(it.nameWithoutExtension) }
    .sortedWith(
        compareBy<File> { isInstaller(it) }
            .thenBy { it.relativeTo(folder).invariantSeparatorsPath.count { char -> char == '/' } }
            .thenByDescending { it.length() }
            .thenBy { it.path },
    )
    .toList()

/**
 * Keeps the program chosen before, if it's still there: its play time in the built-in player is tied to it.
 * Not an installer, which may have just put the game in this folder.
 */
internal fun pickProgram(found: List<File>, current: String?): File? =
    found.firstOrNull { it.path == current && !isInstaller(it) } ?: found.firstOrNull()

internal fun isInstaller(exe: File): Boolean = INSTALLERS.matches(exe.nameWithoutExtension)

/**
 * The number GameNative gives [folder]. GameNative keeps it in a file inside the folder; a folder
 * it hasn't seen gets one now, so Hydra can open the game once it's added there.
 */
internal fun gameNativeId(folder: File): Int {
    val file = File(folder, GAME_NATIVE_FILE)
    val id = abs(folder.absolutePath.hashCode()).takeIf { it > 0 } ?: 1
    try {
        readGameNativeId(file)?.let { return it }
        if (!file.exists()) file.writeText("""{"appId":$id}""")
    } catch (_: IOException) {
        // GameNative derives the same number from the path when it uses the folder where it is.
    }
    return id
}

private fun readGameNativeId(file: File): Int? {
    if (!file.isFile) return null
    val text = file.readText().trim()
    val id = text.toIntOrNull() ?: try {
        Json.parseToJsonElement(text).jsonObject["appId"]?.jsonPrimitive?.intOrNull
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
    return id?.takeIf { it > 0 }
}
