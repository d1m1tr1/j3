package j3.git

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** What one git command answered. [stdout] is kept as bytes because file contents and NUL-separated lists come through it. */
internal class GitRun(val ok: Boolean, val stdout: ByteArray, val errors: String) {
  val output: String get() = stdout.decodeToString().trim()

  /** A NUL-separated answer (the `-z` forms), which is the only way paths with odd characters come through unchanged. */
  fun fields(): List<String> = stdout.decodeToString().split('\u0000').filter { it.isNotEmpty() }

  /** The last line of what went wrong, for showing to the user. */
  fun reason(): String = (errors.lines() + output.lines()).lastOrNull { it.isNotBlank() }?.removePrefix("fatal: ")?.removePrefix("error: ") ?: "git failed."
}

/** git is not installed, or could not be started. */
internal class GitUnavailable : Exception("git was not found.")

private const val GIT_TIMEOUT_SECONDS = 60L

/**
 * Runs a git command in [dir]. The caller must already know that [dir] is the top of a checkout: git happily answers
 * for whatever repository surrounds a folder, which is how a command meant for one repository ends up acting on another.
 *
 * `GIT_OPTIONAL_LOCKS=0`: commands that only read (`status`, `diff`) otherwise refresh the index and take its lock
 * while they do. An agent runs git in the same repository at the same time, and one of the two would fail with
 * "Unable to create index.lock".
 */
internal fun runGit(dir: String, vararg args: String): GitRun =
  runProcess(dir, listOf("git") + args, GIT_TIMEOUT_SECONDS, mapOf("GIT_TERMINAL_PROMPT" to "0", "GIT_OPTIONAL_LOCKS" to "0"))

/** Runs [command] and waits at most [timeoutSeconds]; a command that is still going then is killed and reported as failed. */
internal fun runProcess(dir: String, command: List<String>, timeoutSeconds: Long, environment: Map<String, String> = emptyMap()): GitRun {
  val errorFile = Files.createTempFile("j3-git", ".err")
  try {
    val builder = ProcessBuilder(command).directory(Path.of(dir).toFile()).redirectError(errorFile.toFile())
    builder.environment().putAll(environment)
    val process = try {
      builder.start()
    }
    catch (_: IOException) {
      throw GitUnavailable()
    }
    process.outputStream.close()
    // Read on the side: reading here would block until the process ends, and the time limit below would never apply.
    var stdout = ByteArray(0)
    val reader = Thread({ stdout = try { process.inputStream.readAllBytes() } catch (_: IOException) { ByteArray(0) } }, "j3-git-output")
    reader.isDaemon = true
    reader.start()
    if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
      process.descendants().forEach { it.destroyForcibly() }
      process.destroyForcibly()
      reader.join(2_000)
      return GitRun(false, ByteArray(0), "${command.take(2).joinToString(" ")} did not finish within $timeoutSeconds seconds.")
    }
    reader.join(10_000)
    val errors = try { Files.readString(errorFile).trim() } catch (_: IOException) { "" }
    return GitRun(process.exitValue() == 0, stdout, errors)
  }
  finally {
    Files.deleteIfExists(errorFile)
  }
}
