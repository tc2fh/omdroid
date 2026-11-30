package com.phoshdroid.app.settings

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * Writes guest-readable snapshots atomically without letting guest-planted symlinks or
 * directories crash the host process.
 */
internal object SnapshotWriter {
    private const val MAX_PRUNE_DEPTH = 4
    private const val MAX_PRUNE_ENTRIES = 64

    fun write(
        directory: File,
        name: String,
        body: String,
    ): Boolean {
        val temporary = File(directory, "$name.new")
        val tempPath = temporary.toPath()
        val targetPath = File(directory, name).toPath()
        var createdTemp = false
        return try {
            if (Files.isDirectory(tempPath, LinkOption.NOFOLLOW_LINKS)) {
                val budget = intArrayOf(MAX_PRUNE_ENTRIES)
                if (!pruneDirectory(tempPath, depth = 0, remainingBudget = budget)) return false
            }
            Files.deleteIfExists(tempPath)
            Files.newOutputStream(tempPath, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
                .use { stream ->
                    createdTemp = true
                    stream.write(body.toByteArray(Charsets.UTF_8))
                }
            try {
                Files.move(
                    tempPath,
                    targetPath,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tempPath, targetPath, StandardCopyOption.REPLACE_EXISTING)
            }
            true
        } catch (_: IOException) {
            if (createdTemp) deleteQuietly(tempPath)
            false
        } catch (_: SecurityException) {
            if (createdTemp) deleteQuietly(tempPath)
            false
        }
    }

    /**
     * Removes a guest-planted directory tree up to [MAX_PRUNE_DEPTH] levels deep and
     * [MAX_PRUNE_ENTRIES] total entries without following symbolic links. Returns false if either
     * bound is exceeded or an entry cannot be removed.
     */
    private fun pruneDirectory(
        path: Path,
        depth: Int,
        remainingBudget: IntArray,
    ): Boolean {
        if (remainingBudget[0] <= 0) return false
        remainingBudget[0] -= 1
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            if (depth >= MAX_PRUNE_DEPTH) {
                Files.deleteIfExists(path)
                return true
            }
            Files.newDirectoryStream(path).use { entries ->
                for (child in entries) {
                    if (!pruneDirectory(child, depth + 1, remainingBudget)) return false
                }
            }
        }
        Files.deleteIfExists(path)
        return true
    }

    private fun deleteQuietly(path: Path) {
        try {
            Files.deleteIfExists(path)
        } catch (_: Exception) {
        }
    }
}
