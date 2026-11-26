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
}

/** git is not installed, or could not be started. */
internal class GitUnavailable : Exception("git was not found.")

/**
 * Runs a read-only git command in [dir]. The caller must already know that [dir] is the top of a checkout: git happily
 * answers for whatever repository surrounds a folder, which is how a command meant for one repository ends up acting
 * on another.
 */
internal fun runGit(dir: String, vararg args: String): GitRun {
  val errorFile = Files.createTempFile("j3-git", ".err")
  try {
    val builder = ProcessBuilder(listOf("git") + args).directory(Path.of(dir).toFile()).redirectError(errorFile.toFile())
    // Never stop to ask for a password or passphrase: there is nobody at this prompt.
    builder.environment()["GIT_TERMINAL_PROMPT"] = "0"
    val process = try {
      builder.start()
    }
    catch (_: IOException) {
      throw GitUnavailable()
    }
    process.outputStream.close()
    val stdout = process.inputStream.readAllBytes()
    if (!process.waitFor(60, TimeUnit.SECONDS)) {
      process.destroyForcibly()
      return GitRun(false, ByteArray(0), "git ${args.firstOrNull()} did not finish in time.")
    }
    val errors = try { Files.readString(errorFile).trim() } catch (_: IOException) { "" }
    return GitRun(process.exitValue() == 0, stdout, errors)
  }
  finally {
    Files.deleteIfExists(errorFile)
  }
}
