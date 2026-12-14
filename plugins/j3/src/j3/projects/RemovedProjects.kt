package j3.projects

import com.intellij.openapi.diagnostic.logger
import j3.J3Paths
import j3.workspaces.samePlace
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption

private val LOG = logger<RemovedProjects>()

/** A list larger than this is not read: j3 never writes one. */
private const val LIST_MAX = 1L shl 20

/**
 * The folders the user took out of j3 (`removed-projects.json` in the j3 home), absolute and normal
 * ([J3Projects.normalise]). Their threads are shown nowhere ([hiddenByRemoval]). The file is written whole through a
 * temporary file and an atomic move, readable by the user alone, under the lock of [J3Projects]: one lock for the
 * files of a removal and of an add. A file that cannot be read (not JSON, over 1 MB, a link) is read as empty: it
 * hides nothing, and only the next add writes over it.
 */
class RemovedProjects(private val file: Path = J3Paths.home().resolve("removed-projects.json")) {
  private val lock = J3Projects.LOCK

  fun list(): List<String> = synchronized(lock) { read() ?: emptyList() }

  /** True when it was not in the list. Throws [java.io.IOException] when the file cannot be written. */
  fun add(path: String): Boolean = synchronized(lock) {
    val normal = J3Projects.normalise(path)
    val current = read()
    if (current == null) LOG.warn("j3: ${file.fileName} could not be read; it is written anew")
    val known = current.orEmpty()
    if (known.any { samePlace(it) == samePlace(normal) }) return@synchronized false
    write(known + normal)
    true
  }

  /** True when it was in the list. Throws [java.io.IOException] when the file cannot be written. */
  fun drop(path: String): Boolean = synchronized(lock) {
    val normal = samePlace(J3Projects.normalise(path))
    val current = read() ?: return@synchronized false
    val left = current.filterNot { samePlace(it) == normal }
    if (left.size == current.size) return@synchronized false
    write(left)
    true
  }

  /** The list; empty when there is no file; null when there is one that cannot be read. */
  private fun read(): List<String>? {
    if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return emptyList()
    return try {
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > LIST_MAX) return null
      Json.decodeFromString(ListSerializer(String.serializer()), Files.readString(file)).map(J3Projects::normalise).distinct()
    }
    catch (_: Exception) {
      null
    }
  }

  private fun write(paths: List<String>) {
    Files.createDirectories(file.parent)
    val temp = Files.createTempFile(file.parent, ".${file.fileName}", ".tmp", *j3.ownerOnly(file.parent, folder = false))
    try {
      Files.writeString(temp, Json.encodeToString(ListSerializer(String.serializer()), paths))
      Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
    finally {
      Files.deleteIfExists(temp)
    }
  }
}

/** Whether a thread of [threadProject] belongs to a folder of [removed] (the same folder, not one inside it). A thread with no project never does. */
fun hiddenByRemoval(threadProject: String?, removed: Set<String>): Boolean {
  if (threadProject == null || removed.isEmpty()) return false
  val project = samePlace(threadProject)
  return removed.any { samePlace(it) == project }
}

/** The threads of [threads] that the user and the agents may see: none of a folder of [removed]. */
fun visibleThreads(threads: List<j3.threads.J3Thread>, removed: Set<String>): List<j3.threads.J3Thread> =
  if (removed.isEmpty()) threads else threads.filterNot { hiddenByRemoval(it.projectPath, removed) }
