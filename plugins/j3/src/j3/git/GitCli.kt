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

/** The most a git command may print. A command that prints more is stopped, and counts as failed. */
internal const val GIT_MAX_OUTPUT_BYTES = 8 * 1024 * 1024

private class Gate {
  val lock = java.util.concurrent.locks.ReentrantLock()
  var users = 0
}

private val gates = HashMap<String, Gate>()

/**
 * Runs [block] while no other [block] given for the same [dir] runs. Whoever reads a thread's folder with git goes
 * through here, so the panel, the counts and the diff never run git on one folder at the same time. The same caller
 * may ask again inside its turn. A caller that is interrupted while it waits does not run.
 */
internal fun <T> oneGitAtATime(dir: String, block: () -> T): T {
  // One folder has one turn, however its path is written.
  val folder = try { Path.of(dir).toRealPath().toString() } catch (_: Exception) { dir }
  val gate = synchronized(gates) { gates.getOrPut(folder) { Gate() }.also { it.users++ } }
  try {
    gate.lock.lockInterruptibly()
    try {
      return block()
    }
    finally {
      gate.lock.unlock()
    }
  }
  finally {
    synchronized(gates) { if (--gate.users == 0) gates.remove(folder) }
  }
}

/**
 * Runs a git command in [dir]. The caller must already know that [dir] is the top of a checkout: git happily answers
 * for whatever repository surrounds a folder, which is how a command meant for one repository ends up acting on another.
 *
 * A command that prints more than [maxOutputBytes] is stopped and counts as failed: no caller gets a part of an
 * answer. Each command waits for the folder's turn ([oneGitAtATime]): no two git commands of j3 run in one folder at once.
 *
 * `GIT_OPTIONAL_LOCKS=0`: commands that only read (`status`, `diff`) otherwise refresh the index and take its lock
 * while they do. An agent runs git in the same repository at the same time, and one of the two would fail with
 * "Unable to create index.lock".
 */
internal fun runGit(
  dir: String, vararg args: String, timeoutSeconds: Long = GIT_TIMEOUT_SECONDS, extraEnvironment: Map<String, String> = emptyMap(),
  maxOutputBytes: Int = GIT_MAX_OUTPUT_BYTES,
  /** Variables the command must not get from this process. */
  unset: Set<String> = emptySet(),
  /** What the command reads as its input; null for none. */
  stdin: ByteArray? = null,
  /** A file that gets what the command prints, of any size. The answer's [GitRun.stdout] is then empty. */
  stdoutTo: Path? = null,
): GitRun = oneGitAtATime(dir) {
  runProcess(
    dir, listOf("git") + args, timeoutSeconds, mapOf("GIT_TERMINAL_PROMPT" to "0", "GIT_OPTIONAL_LOCKS" to "0") + extraEnvironment, maxOutputBytes, unset,
    stdin = stdin, stdoutTo = stdoutTo,
  )
}

/**
 * Runs [command] and waits at most [timeoutSeconds]; a command that is still going then is killed and reported as
 * failed. When the calling thread is interrupted the command is killed and the interruption is passed on.
 */
internal fun runProcess(
  dir: String, command: List<String>, timeoutSeconds: Long, environment: Map<String, String> = emptyMap(), maxOutputBytes: Int = GIT_MAX_OUTPUT_BYTES,
  /** Variables the command must not get, whatever this process has and whatever [environment] says. */
  unset: Set<String> = emptySet(),
  /** How long the end of the output is waited for after the command ended. */
  readerWaitMs: Long = 10_000,
  /** What the command reads as its input; null for none. */
  stdin: ByteArray? = null,
  /** A file that gets what the command prints, of any size. The answer's [GitRun.stdout] is then empty. */
  stdoutTo: Path? = null,
): GitRun {
  run {
    val builder = ProcessBuilder(command).directory(Path.of(dir).toFile())
    if (stdoutTo != null) builder.redirectOutput(stdoutTo.toFile())
    builder.environment().putAll(environment)
    for (name in unset) builder.environment().remove(name)
    val process = try {
      builder.start()
    }
    catch (_: IOException) {
      throw GitUnavailable()
    }
    if (stdin == null) process.outputStream.close()
    else {
      // Written on the side: a command that prints before it has read everything must not block the writer and itself.
      val writer = Thread({
        try {
          process.outputStream.use { it.write(stdin) }
        }
        catch (_: IOException) {
        }
      }, "j3-git-input")
      writer.isDaemon = true
      writer.start()
    }
    // Read on the side: reading here would block until the process ends, and the time limit below would never apply.
    // No more than the cap is kept: a command that prints more is stopped where it is.
    val kept = java.io.ByteArrayOutputStream()
    val overflow = java.util.concurrent.atomic.AtomicBoolean()
    val reader = Thread({
      try {
        val chunk = ByteArray(64 * 1024)
        while (true) {
          val read = process.inputStream.read(chunk)
          if (read < 0) break
          if (kept.size() + read > maxOutputBytes) {
            overflow.set(true)
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
            break
          }
          kept.write(chunk, 0, read)
        }
      }
      catch (_: IOException) {
      }
    }, "j3-git-output")
    reader.isDaemon = true
    reader.start()
    // Errors are read on the side too. The start of them is kept; the rest is read and dropped, so the command never
    // waits for a reader and a command that complains without end costs no memory.
    val keptErrors = java.io.ByteArrayOutputStream()
    val errorReader = Thread({
      try {
        val chunk = ByteArray(8 * 1024)
        while (true) {
          val read = process.errorStream.read(chunk)
          if (read < 0) break
          val room = MAX_ERROR_BYTES - keptErrors.size()
          if (room > 0) keptErrors.write(chunk, 0, minOf(read, room))
        }
      }
      catch (_: IOException) {
      }
    }, "j3-git-errors")
    errorReader.isDaemon = true
    errorReader.start()
    val finished = try {
      process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
    }
    catch (e: InterruptedException) {
      // Whoever asked was told to stop: the command is not left running behind them.
      killAndWait(process)
      throw e
    }
    if (!finished) {
      killAndWait(process)
      reader.join(2_000)
      return GitRun(false, ByteArray(0), "${command.take(2).joinToString(" ")} did not finish within $timeoutSeconds seconds.")
    }
    reader.join(readerWaitMs)
    if (overflow.get()) {
      killAndWait(process)
      return GitRun(false, ByteArray(0), "${command.take(2).joinToString(" ")} printed more than ${maxOutputBytes / 1024} KB.")
    }
    // The command is over and the end of its output did not come: something it started holds the output open. What
    // was read may be a part of the answer, and a part is never given out as an answer.
    if (reader.isAlive) {
      killAndWait(process)
      try { process.inputStream.close() } catch (_: IOException) {}
      try { process.errorStream.close() } catch (_: IOException) {}
      return GitRun(false, ByteArray(0), "The output of ${command.take(2).joinToString(" ")} could not be read to its end.")
    }
    val stdout = kept.toByteArray()
    errorReader.join(10_000)
    val errors = if (errorReader.isAlive) "" else keptErrors.toString(Charsets.UTF_8).trim()
    return GitRun(process.exitValue() == 0, stdout, errors)
  }
}

private const val MAX_ERROR_BYTES = 64 * 1024

/**
 * Kills [process] and everything it started, and waits until they are gone, for a few seconds at most. Whoever
 * goes on after this may remove the files the command was writing. An interruption of the caller is kept for it.
 */
internal fun killAndWait(process: Process) {
  val handles = process.descendants().toList() + process.toHandle()
  for (handle in handles) handle.destroyForcibly()
  var interrupted = Thread.interrupted()
  val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(KILL_WAIT_SECONDS)
  for (handle in handles) {
    while (handle.isAlive && System.nanoTime() < until) {
      try {
        handle.onExit().get(maxOf(1, until - System.nanoTime()), TimeUnit.NANOSECONDS)
      }
      catch (_: InterruptedException) {
        interrupted = true
      }
      catch (_: java.util.concurrent.TimeoutException) {
      }
      catch (_: java.util.concurrent.ExecutionException) {
      }
    }
  }
  if (interrupted) Thread.currentThread().interrupt()
}

private const val KILL_WAIT_SECONDS = 5L

/**
 * The first [limit] entries of a NUL-separated git list (the `-z` forms). The output is read entry by entry and git is
 * stopped once the limit is reached, so a checkout of any size costs no more than the limit. Null when git failed.
 * As for [runGit], [dir] must be the top of a checkout.
 */
internal fun gitFields(dir: String, limit: Int, vararg args: String): List<String>? = oneGitAtATime(dir) {
  runFields(dir, listOf("git") + args, limit, GIT_TIMEOUT_SECONDS, mapOf("GIT_TERMINAL_PROMPT" to "0", "GIT_OPTIONAL_LOCKS" to "0"))
}

/** Runs [command] and returns the first [limit] NUL-separated fields it prints; null when it failed or took longer than [timeoutSeconds]. */
internal fun runFields(dir: String, command: List<String>, limit: Int, timeoutSeconds: Long, environment: Map<String, String> = emptyMap()): List<String>? {
  val builder = ProcessBuilder(command).directory(Path.of(dir).toFile()).redirectError(ProcessBuilder.Redirect.DISCARD)
  builder.environment().putAll(environment)
  val process = try {
    builder.start()
  }
  catch (_: IOException) {
    throw GitUnavailable()
  }
  fun stop() {
    process.descendants().forEach { it.destroyForcibly() }
    process.destroyForcibly()
  }
  try {
    process.outputStream.close()
    val fields = ArrayList<String>()
    // Read on the side, as in [runProcess]: reading here could not be given a time limit.
    val reader = Thread({
      try {
        process.inputStream.buffered().use { input ->
          val field = java.io.ByteArrayOutputStream()
          while (fields.size < limit) {
            val byte = input.read()
            if (byte < 0) break
            if (byte == 0) {
              fields += field.toString(Charsets.UTF_8)
              field.reset()
            }
            else field.write(byte)
          }
        }
      }
      catch (_: IOException) {
      }
    }, "j3-git-output")
    reader.isDaemon = true
    reader.start()
    reader.join(timeoutSeconds * 1000)
    // Still reading: the list is not looked at, the reader may be writing to it.
    if (reader.isAlive) return null
    // Enough was read. Whatever git still had to say is not waited for.
    if (fields.size >= limit) return fields
    if (!process.waitFor(5, TimeUnit.SECONDS) || process.exitValue() != 0) return null
    return fields
  }
  finally {
    stop()
  }
}
