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
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null
      // Opened without following a link, so a file swapped for one after the check is not read; never more than the limit.
      val bytes = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes((LIST_MAX + 1).toInt()) }
      if (bytes.size > LIST_MAX) return null
      Json.decodeFromString(ListSerializer(String.serializer()), bytes.toString(Charsets.UTF_8)).map(J3Projects::normalise).distinct()
    }
    catch (_: Exception) {
      null
    }
  }

  /** Throws [java.io.IOException], with the file as it was, when the list would be too large to be read again. */
  private fun write(paths: List<String>) {
    val text = Json.encodeToString(ListSerializer(String.serializer()), paths)
    if (text.toByteArray(Charsets.UTF_8).size > LIST_MAX) throw java.io.IOException("${file.fileName} would be over 1 MB")
    Files.createDirectories(file.parent)
    val temp = Files.createTempFile(file.parent, ".${file.fileName}", ".tmp", *j3.ownerOnly(file.parent, folder = false))
    try {
      Files.writeString(temp, text)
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
  val project = folderOf(threadProject)
  return removed.any { folderOf(it) == project }
}

/** [path] without `.` and `..` segments or a slash at its end; as written when it is no path. Reads nothing. */
private fun folderOf(path: String): String = samePlace(runCatching { Path.of(path).normalize().toString() }.getOrDefault(path))

/** The threads of [threads] that the user and the agents may see: none of a folder of [removed]. */
fun visibleThreads(threads: List<j3.threads.J3Thread>, removed: Set<String>): List<j3.threads.J3Thread> =
  if (removed.isEmpty()) threads else threads.filterNot { hiddenByRemoval(it.projectPath, removed) }
