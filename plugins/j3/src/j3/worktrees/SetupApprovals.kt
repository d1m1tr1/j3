package j3.worktrees

import com.intellij.diagnostic.rethrowControlFlowException
import j3.J3Paths
import j3.projects.J3Projects
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * Which setup scripts the user has agreed to run. A repository's `j3.json` is written by whoever wrote the repository,
 * and its setup commands would otherwise run on the user's machine without anyone having looked at them.
 *
 * An approval is for one repository and one exact list of commands. If the list changes in any way, it is asked about
 * again.
 */
class SetupApprovals(private val file: Path = J3Paths.home().resolve("approved-setup.json")) {
  private val serializer = MapSerializer(String.serializer(), ListSerializer(String.serializer()))

  fun isApproved(repository: String, commands: List<String>): Boolean =
    remembered(commands) && synchronized(lock()) { fingerprint(commands) in read(real())[J3Projects.normalise(repository)].orEmpty() }

  /**
   * Remembers a yes to [commands] for [repository]. Returns null when it is kept, and otherwise the reason why it is
   * not: the commands are then asked about again. Every instance on one file shares one lock.
   */
  fun approve(repository: String, commands: List<String>): String? {
    if (!remembered(commands)) return null
    val key = J3Projects.normalise(repository)
    return try {
      synchronized(lock()) {
        val target = real()
        val all = read(target).toMutableMap()
        all[key] = (all[key].orEmpty() + fingerprint(commands)).distinct()
        val temp = Files.createTempFile(target.parent, target.fileName.toString() + ".", ".tmp")
        try {
          Files.writeString(temp, Json.encodeToString(serializer, all))
          Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
        finally {
          Files.deleteIfExists(temp)
        }
      }
      null
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      "The approval could not be saved (${e.message ?: e.javaClass.simpleName}), so these setup scripts are asked about again next time."
    }
  }

  /**
   * The lock of the file as it really is: two paths to one file share it, in every instance of this process. The key
   * is the real path of the file, which follows a link and the case of the name. A file that is not there has its
   * real folder and its name.
   */
  private fun lock(): Any = LOCKS.computeIfAbsent(real()) { Any() }

  /** The file as it really is, the one that is read and written. */
  private fun real(): Path = try {
    Files.createDirectories(file.parent)
    if (Files.exists(file)) file.toRealPath() else file.parent.toRealPath().resolve(file.fileName)
  }
  catch (_: java.io.IOException) {
    file.toAbsolutePath().normalize()
  }

  private fun read(file: Path): Map<String, List<String>> {
    if (!file.exists()) return emptyMap()
    return try {
      Json.decodeFromString(serializer, file.readText())
    }
    catch (_: Exception) {
      // Unreadable means nothing is approved: asking again is the safe direction.
      emptyMap()
    }
  }

  /**
   * Whether a yes to [commands] is kept. Not for a list with a command that holds the character the fingerprint
   * joins commands with: such a list reads as another list, and it is asked about every time.
   */
  private fun remembered(commands: List<String>): Boolean = commands.none { '\u0000' in it }

  private fun fingerprint(commands: List<String>): String =
    MessageDigest.getInstance("SHA-256").digest(commands.joinToString("\u0000").toByteArray()).joinToString("") { "%02x".format(it) }

  private companion object {
    val LOCKS = java.util.concurrent.ConcurrentHashMap<Path, Any>()
  }
}
