package j3.threads

import j3.J3Paths
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate

/**
 * Threads with no project. Such a thread still needs a folder for the agent to work in, so j3 gives it an empty one of
 * its own under `~/.j3/scratch`. Nothing about git applies there: no worktree, no changes list, no attached root.
 */
object Scratch {
  /** Makes a new folder named for [now] and the start of [id]; a name already taken gets a number. */
  fun newFolder(now: LocalDate = LocalDate.now(), id: String): Path {
    val name = "$now-${id.take(8)}"
    var folder = J3Paths.scratch().resolve(name)
    var attempt = 1
    while (Files.exists(folder)) folder = J3Paths.scratch().resolve("$name-${++attempt}")
    return Files.createDirectories(folder)
  }

  fun isScratch(projectPath: String): Boolean {
    val path = Path.of(projectPath)
    if (!path.isAbsolute) return false
    val root = J3Paths.scratch().toAbsolutePath().normalize()
    val normal = path.normalize()
    return normal != root && normal.startsWith(root)
  }
}
