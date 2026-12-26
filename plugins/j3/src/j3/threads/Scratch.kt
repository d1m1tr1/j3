package j3.threads

import j3.J3Paths
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.time.LocalDate

/**
 * Threads with no project. Such a thread still needs a folder for the agent to work in, so j3 gives it an empty one of
 * its own under `~/.j3/scratch`. Nothing about git applies there: no worktree, no changes list, no attached root.
 * j3's own workspace folders ([J3Paths.workspace] and the folders in `workspaces/`, the folders the windows are opened
 * on) are no project either: a thread there is a thread without a project, and such a folder is never listed as one.
 */
object Scratch {
  /** Makes a new folder named for [now] and the start of [id]; a name already taken gets a number. */
  fun newFolder(now: LocalDate = LocalDate.now(), id: String): Path {
    val root = Files.createDirectories(J3Paths.scratch())
    val name = "$now-${id.take(8)}"
    var attempt = 1
    while (true) {
      val folder = root.resolve(if (attempt == 1) name else "$name-$attempt")
      try {
        // Created, not "checked and then created": two threads started in the same instant never share a folder.
        return Files.createDirectory(folder)
      }
      catch (_: FileAlreadyExistsException) {
        attempt++
      }
    }
  }

  /**
   * Whether [projectPath] is no project: a folder inside the scratch folder, or j3's own workspace folder or a folder
   * in it. Decided by where the path really is, not by how it is spelled: a link placed under the scratch folder that
   * points at a real project is that project, and the scratch folder reached through another name for the j3 home is
   * still scratch.
   */
  fun isScratch(projectPath: String): Boolean {
    val path = runCatching { Path.of(projectPath) }.getOrNull() ?: return false
    // Where ".." leads depends on the links before it; such a spelling is not taken for a scratch folder.
    if (!path.isAbsolute || path.any { it.toString() == ".." }) return false
    return try {
      val root = real(J3Paths.scratch().toAbsolutePath().normalize())
      val target = real(path.normalize())
      (target != root && target.startsWith(root)) || ownFolders().any { target.startsWith(real(it)) }
    }
    catch (_: IOException) {
      false
    }
  }

  /** Whether [path] is j3's own workspace folder or a folder in it: no project, and never shown as a folder of the user's. */
  fun isOwnFolder(path: String): Boolean {
    val written = runCatching { Path.of(path) }.getOrNull() ?: return false
    if (!written.isAbsolute || written.any { it.toString() == ".." }) return false
    return try {
      val target = real(written.normalize())
      ownFolders().any { target.startsWith(real(it)) }
    }
    catch (_: IOException) {
      false
    }
  }

  /**
   * Deletes a scratch folder with what is in it. Only a folder directly inside the scratch folder, and never through
   * a link: links found inside are removed as links, whatever they point to is left alone. False if nothing was deleted.
   */
  fun delete(folder: String): Boolean {
    val path = runCatching { Path.of(folder) }.getOrNull() ?: return false
    if (!path.isAbsolute || !j3.disk.isRealFolder(path)) return false
    try {
      val root = J3Paths.scratch().toRealPath()
      if (path.toRealPath().parent != root) return false
      if (j3.agents.ON_WINDOWS) {
        j3.disk.deleteWhole(path)
        return true
      }
      // walkFileTree does not follow links unless asked to.
      Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
          Files.delete(file)
          return FileVisitResult.CONTINUE
        }

        override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
          Files.delete(dir)
          return FileVisitResult.CONTINUE
        }
      })
      return true
    }
    catch (_: IOException) {
      return false
    }
  }

  /** The folders the windows of the workspaces are opened on: Default's, and the folder that holds every other's. */
  private fun ownFolders(): List<Path> = J3Paths.home().toAbsolutePath().normalize().let { listOf(J3Paths.workspace().toAbsolutePath().normalize(), it.resolve("workspaces")) }

  /** [path] with links resolved for as much of it as exists; the rest appended as written. */
  private fun real(path: Path): Path {
    var existing: Path? = path
    while (existing != null && !Files.exists(existing)) existing = existing.parent
    if (existing == null) return path
    val resolved = existing.toRealPath()
    return if (existing == path) resolved else resolved.resolve(existing.relativize(path)).normalize()
  }
}
