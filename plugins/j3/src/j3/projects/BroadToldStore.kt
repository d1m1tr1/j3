package j3.projects

import j3.J3Paths
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * The projects that j3 has told once that they are too large ([broadFolder]), in a small file of j3's own. Reads and
 * writes a file: not for the UI thread.
 */
class BroadToldStore(private val file: Path = J3Paths.home().resolve("broad-told.json")) {
  /** The paths told so far; empty when there is no file, null when it is there and cannot be read. */
  private fun read(): List<String>? {
    // Neither there nor surely gone: the disk cannot tell, so j3 does not know.
    if (Files.notExists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return emptyList()
    return try {
      Json.decodeFromString(ListSerializer(String.serializer()), Files.readString(file))
    }
    catch (_: Exception) {
      null
    }
  }

  /**
   * The projects among [projects] that are a [broadFolder] of [home] and were not told yet. Null when the file is there
   * and cannot be read: j3 does not know, so it asks about none.
   */
  fun untold(projects: List<String>, home: String = System.getProperty("user.home")): List<String>? = synchronized(LOCK) {
    val told = read()?.map(::normalPath)?.toSet() ?: return null
    projects.filter { broadFolder(it, home) != null && normalPath(it) !in told }
  }

  /** Notes [path] as told. Nothing is written over a file that cannot be read. */
  fun markTold(path: String): Unit = synchronized(LOCK) {
    val told = read() ?: return
    val normal = normalPath(path)
    if (normal in told) return
    Files.createDirectories(file.parent)
    val temp = Files.createTempFile(file.parent, file.fileName.toString(), ".tmp")
    try {
      Files.writeString(temp, Json.encodeToString(ListSerializer(String.serializer()), told + normal))
      Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
    finally {
      Files.deleteIfExists(temp)
    }
  }

  private companion object {
    val LOCK = Any()
  }
}
