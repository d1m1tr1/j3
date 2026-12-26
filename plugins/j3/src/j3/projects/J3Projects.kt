package j3.projects

import j3.J3Paths
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * The folders the user has started threads in. j3 keeps this list itself; the platform does not remember attached roots.
 * A folder that is no project ([j3.threads.Scratch.isScratch]: j3's own workspace folder, a scratch folder) is never
 * listed and never added, even when the file names it.
 */
class J3Projects(private val file: Path = J3Paths.home().resolve("projects.json"), private val windows: Boolean = j3.agents.ON_WINDOWS) {
  /** One lock for every list of the process: two windows that add at once do not write over each other. */
  private val lock = LOCK

  fun list(): List<String> = synchronized(lock) { read() }.filterNot { j3.threads.Scratch.isScratch(it) }

  /** Makes [path] a project. True when it was not one before. */
  fun add(path: String): Boolean = synchronized(lock) {
    val normal = normalise(path, windows)
    if (j3.threads.Scratch.isScratch(normal)) return@synchronized false
    val current = read()
    if (normal !in current) write(current + normal)
    normal !in current
  }

  fun remove(path: String) = synchronized(lock) {
    val normal = normalise(path, windows)
    val current = read()
    if (normal in current) write(current - normal)
  }

  /**
   * Takes [path] out and says the index it had in the file; null when it was not there. Throws [Unreadable] when the
   * file is there and cannot be read (it is not taken for a list without [path]), and an [java.io.IOException] when it
   * cannot be written. For the removal of a project ([ProjectRemoval]).
   */
  fun removeAt(path: String): Int? = synchronized(lock) {
    val normal = normalise(path, windows)
    val current = readStrict()
    val at = current.indexOfFirst { normalise(it, windows) == normal }
    if (at < 0) return@synchronized null
    write(current.filterIndexed { index, _ -> index != at })
    at
  }

  /** Puts [path] in at the index [at], or at the end when the list is shorter now. False when it is there already. Throws as [removeAt]. */
  fun insertAt(path: String, at: Int): Boolean = synchronized(lock) {
    val normal = normalise(path, windows)
    val current = readStrict()
    if (current.any { normalise(it, windows) == normal }) return@synchronized false
    write(current.toMutableList().apply { add(at.coerceIn(0, size), normal) })
    true
  }

  /** Whether [path] is in the file, as written; throws [Unreadable] as [removeAt]. */
  fun has(path: String): Boolean = synchronized(lock) { normalise(path, windows).let { normal -> readStrict().any { normalise(it, windows) == normal } } }

  /** `projects.json` is there and cannot be read. */
  class Unreadable : java.io.IOException("projects.json could not be read")

  /** The file's list; empty only when the file is not there. Any other failure of the read is [Unreadable]. */
  private fun readStrict(): List<String> {
    val text = try {
      file.readText()
    }
    catch (_: java.nio.file.NoSuchFileException) {
      return emptyList()
    }
    catch (_: Exception) {
      throw Unreadable()
    }
    return try {
      formed(Json.decodeFromString(ListSerializer(String.serializer()), text))
    }
    catch (_: Exception) {
      throw Unreadable()
    }
  }

  /** [paths] of the file in the form of [j3.pathForm]: an older j3 wrote them on Windows as the system does. */
  private fun formed(paths: List<String>): List<String> = if (windows) paths.map { if (j3.isWholePath(it, windows = true)) normalise(it, windows = true) else j3.pathForm(it, windows = true) }.distinct() else paths

  private fun read(): List<String> {
    if (!file.exists()) return emptyList()
    return try {
      formed(Json.decodeFromString(ListSerializer(String.serializer()), file.readText()))
    }
    catch (_: Exception) {
      // Unreadable: treat as empty, but leave the file alone until there is something to write.
      emptyList()
    }
  }

  private fun write(paths: List<String>) {
    Files.createDirectories(file.parent)
    // A temporary file of its own: another process that writes at the same moment does not take it away.
    val temp = Files.createTempFile(file.parent, file.fileName.toString(), ".tmp")
    try {
      Files.writeString(temp, Json.encodeToString(ListSerializer(String.serializer()), paths))
      Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
    finally {
      Files.deleteIfExists(temp)
    }
  }

  companion object {
    /**
     * The lock of `projects.json` and of `removed-projects.json` ([RemovedProjects]). The workspace store takes it inside its
     * own lock ([j3.workspaces.WorkspaceStore.locked]): nothing that holds this one calls the workspace store.
     */
    internal val LOCK = Any()

    /** Absolute, without `..` segments or a trailing slash, in the form of [j3.pathForm], so the same folder is never listed twice. */
    fun normalise(path: String, windows: Boolean = j3.agents.ON_WINDOWS): String =
      if (windows && j3.isWholePath(path, windows = true)) j3.plainPath(path, windows = true)
      else j3.pathForm(Path.of(path).toAbsolutePath().normalize().toString(), windows)
  }
}
