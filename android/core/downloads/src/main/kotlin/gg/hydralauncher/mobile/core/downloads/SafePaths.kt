package gg.hydralauncher.mobile.core.downloads

import java.io.File
import java.io.IOException
import java.text.Normalizer
import java.util.Locale

/**
 * Turns the names inside a torrent or an archive into paths for the game's folder. Whoever made the
 * file chose those names, so nothing in them can lead out of the folder: `..`, a leading slash and
 * drive letters lose their meaning. Characters shared storage refuses are replaced, and names that
 * would then be the same file (the storage ignores case) get a number.
 */
internal class SafePaths {
    private val files = HashSet<String>()
    private val directories = HashSet<String>()
    private val lastNumber = HashMap<String, Int>()

    /** Null when nothing of [raw] is usable. */
    fun file(raw: String): String? = add(raw, isFile = true)

    fun directory(raw: String): String? = add(raw, isFile = false)

    private fun add(raw: String, isFile: Boolean): String? {
        val parts = raw.split('/', '\\').mapNotNull(::safeName)
        if (parts.isEmpty()) return null
        var path = ""
        parts.forEachIndexed { index, part ->
            val isLastOfFile = isFile && index == parts.lastIndex
            val wanted = if (path.isEmpty()) part else "$path/$part"
            path = wanted
            while (key(path) in files || (isLastOfFile && key(path) in directories)) {
                path = numbered(wanted, lastNumber.merge(key(wanted), 2) { last, _ -> last + 1 }!!)
            }
            (if (isLastOfFile) files else directories) += key(path)
        }
        return path
    }

    private fun key(path: String) = Normalizer.normalize(path, Normalizer.Form.NFC).lowercase(Locale.ROOT)
}

/** One file or folder name shared storage accepts, or null for names such as `..` that leave nothing. */
internal fun safeName(raw: String): String? {
    val clean = raw.map { if (it in FORBIDDEN || it.isISOControl()) '_' else it }.joinToString("").trimEnd('.', ' ')
    if (clean.toByteArray().size <= MAX_NAME_BYTES) return clean.ifEmpty { null }
    val extension = clean.substringAfterLast('.', "").takeIf { it.length in 1..MAX_EXTENSION }?.let { ".$it" }.orEmpty()
    var stem = clean.removeSuffix(extension)
    while ((stem + extension).toByteArray().size > MAX_NAME_BYTES) stem = stem.dropLast(1)
    return stem.trimEnd('.', ' ') + extension
}

/** `a/b.bin` as `a/b (2).bin`. */
internal fun numbered(path: String, number: Int): String {
    val dot = path.lastIndexOf('.').takeIf { it > path.lastIndexOf('/') + 1 } ?: path.length
    return "${path.substring(0, dot)} ($number)${path.substring(dot)}"
}

/** [path] in this folder. Checks again on disk that it doesn't lead out of it, e.g. through a link. */
@Throws(IOException::class)
internal fun File.inside(path: String): File {
    val file = File(this, path)
    if (!file.canonicalPath.startsWith(canonicalPath + File.separator)) throw IOException("Outside the game's folder")
    return file
}

private const val FORBIDDEN = "\"*/:<>?\\|"

/** Names can take 255 bytes; this leaves room for a number. */
private const val MAX_NAME_BYTES = 240
private const val MAX_EXTENSION = 10
