package gg.hydralauncher.mobile.core.downloads

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** Deletes [folder] and what's in it. A link in it goes, not what it points to. What can't be deleted stays. */
internal fun deleteTree(folder: File) {
    if (!folder.exists()) return
    Files.walkFileTree(folder.toPath(), object : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attributes: BasicFileAttributes) = delete(file)
        override fun visitFileFailed(file: Path, error: IOException) = FileVisitResult.CONTINUE
        override fun postVisitDirectory(directory: Path, error: IOException?) = delete(directory)

        private fun delete(path: Path): FileVisitResult {
            path.toFile().delete()
            return FileVisitResult.CONTINUE
        }
    })
}

/** Moves everything in [from] to [to], over what's there already, and removes [from]. */
@Throws(IOException::class)
internal fun moveInto(from: File, to: File) {
    from.listFiles().orEmpty().forEach { source ->
        val target = File(to, source.name)
        if (source.isDirectory && target.isDirectory) {
            moveInto(source, target)
        } else {
            deleteTree(target)
            if (!source.renameTo(target)) throw IOException("Can't move ${source.name}")
        }
    }
    from.delete()
}
