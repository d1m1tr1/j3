package j3.worktrees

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

  @Synchronized
  fun isApproved(repository: String, commands: List<String>): Boolean =
    remembered(commands) && fingerprint(commands) in read()[J3Projects.normalise(repository)].orEmpty()

  @Synchronized
  fun approve(repository: String, commands: List<String>) {
    if (!remembered(commands)) return
    val key = J3Projects.normalise(repository)
    val all = read().toMutableMap()
    all[key] = (all[key].orEmpty() + fingerprint(commands)).distinct()
    Files.createDirectories(file.parent)
    val temp = file.resolveSibling(file.fileName.toString() + ".tmp")
    Files.writeString(temp, Json.encodeToString(serializer, all))
    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
  }

  private fun read(): Map<String, List<String>> {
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
}
