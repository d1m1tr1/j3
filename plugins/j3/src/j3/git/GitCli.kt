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

/** The names of the filters in a list of git configuration keys: `filter.<name>.<setting>`. */
internal fun filterNamesIn(keys: List<String>): Set<String> =
  keys.mapNotNull { key -> key.removePrefix("filter.").takeIf { it != key && '.' in it }?.substringBeforeLast('.')?.takeIf { it.isNotEmpty() } }.toSet()

/** The settings that switch every filter in [names] off: a file is then taken as it is, and no command converts it. */
internal fun filtersOff(names: Set<String>): List<Pair<String, String>> =
  names.sorted().flatMap { name -> listOf("smudge" to "", "process" to "", "clean" to "", "required" to "false").map { (setting, value) -> "filter.$name.$setting" to value } }

/** Variables a command that only shows something does not get: they bring settings or a program of their own. */
private val SHOW_UNSET = setOf("GIT_CONFIG_PARAMETERS", "GIT_CONFIG", "GIT_EXTERNAL_DIFF")

/**
 * The settings, as environment, for a git command in [dir] that only shows something: no file-system monitor, no
 * hooks, no fetch of what the repository lacks, and every filter that is configured switched off. A repository or the user's configuration can name a
 * program for each of these, and looking at a folder must not run it. Null when git could not list the filters:
 * the command is then not run.
 *
 * The filters are listed and then switched off by name. git has no setting that switches off a filter it was not
 * told the name of.
 */
private fun showSettings(dir: String, environment: Map<String, String>): Map<String, String>? {
  val keys = runGit(dir, "config", "--name-only", "--list", "-z", extraEnvironment = environment - "GIT_CONFIG_COUNT", unset = SHOW_UNSET)
  if (!keys.ok) return null
  val pairs = listOf("core.fsmonitor" to "false", "core.hooksPath" to "/dev/null") + filtersOff(filterNamesIn(keys.fields()))
  val settings = HashMap<String, String>()
  // Nothing is fetched: a repository can say that what it lacks comes from a remote, and reaching one runs a program.
  settings["GIT_NO_LAZY_FETCH"] = "1"
  settings["GIT_ALLOW_PROTOCOL"] = "none"
  settings["GIT_CONFIG_COUNT"] = pairs.size.toString()
  pairs.forEachIndexed { index, (key, value) ->
    settings["GIT_CONFIG_KEY_$index"] = key
    settings["GIT_CONFIG_VALUE_$index"] = value
  }
  return settings
}

/**
 * Runs a git command in [dir] that only reads, to show something or to decide something. Unlike [runGit] it runs
 * nothing that the repository or the user's configuration names ([showSettings]). A `diff` or a `show` among
 * these also needs `--no-ext-diff` and `--no-textconv` from its caller. What the user asks git to do (a worktree, a
 * push) goes through [runGit] or [runProcess], with the user's configuration.
 */
internal fun showGit(
  dir: String, vararg args: String, extraEnvironment: Map<String, String> = emptyMap(), maxOutputBytes: Int = GIT_MAX_OUTPUT_BYTES,
): GitRun = oneGitAtATime(dir) {
  val settings = showSettings(dir, extraEnvironment) ?: return@oneGitAtATime GitRun(false, ByteArray(0), "git could not list its settings.")
  runGit(dir, *args, extraEnvironment = extraEnvironment + settings, maxOutputBytes = maxOutputBytes, unset = SHOW_UNSET)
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
    val builder = ProcessBuilder((GROUP_LAUNCHER ?: emptyList()) + command).directory(Path.of(dir).toFile())
    val grouped = GROUP_LAUNCHER != null
    // By its name: a path that is not of the default file system has no `toFile`, and a restore works with such paths in the app.
    if (stdoutTo != null) builder.redirectOutput(java.io.File(stdoutTo.toString()))
    builder.environment().putAll(environment)
    for (name in unset) builder.environment().remove(name)
    val process = try {
      builder.start()
    }
    catch (_: IOException) {
      throw GitUnavailable()
    }
    // Asked now: a process that has ended does not say when it began.
    val family = Family(process, grouped, process.info().startInstant().orElse(null))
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
            for (handle in family.members()) handle.destroyForcibly()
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
      killAndWait(family)
      throw e
    }
    if (!finished) {
      killAndWait(family)
      reader.join(2_000)
      return GitRun(false, ByteArray(0), "${command.take(2).joinToString(" ")} did not finish within $timeoutSeconds seconds.")
    }
    reader.join(readerWaitMs)
    if (overflow.get()) {
      killAndWait(family)
      return GitRun(false, ByteArray(0), "${command.take(2).joinToString(" ")} printed more than ${maxOutputBytes / 1024} KB.")
    }
    // The command is over and the end of its output did not come: something it started holds the output open. What
    // was read may be a part of the answer, and a part is never given out as an answer. The command is its parent
    // no more, so it is found by the process group that the command led.
    if (reader.isAlive) {
      killAndWait(family)
      try { process.inputStream.close() } catch (_: IOException) {}
      try { process.errorStream.close() } catch (_: IOException) {}
      return GitRun(false, ByteArray(0), "The output of ${command.take(2).joinToString(" ")} could not be read to its end.")
    }
    val stdout = kept.toByteArray()
    errorReader.join(10_000)
    val errors = if (errorReader.isAlive) "" else keptErrors.toString(Charsets.UTF_8).trim()
    if (grouped && process.exitValue() == NOT_STARTED_EXIT && errors.endsWith(NOT_STARTED)) throw GitUnavailable()
    return GitRun(process.exitValue() == 0, stdout, errors)
  }
}

private const val MAX_ERROR_BYTES = 64 * 1024

private const val NOT_STARTED = "j3: the command could not be started"
private const val NOT_STARTED_EXIT = 127

/**
 * What a command is started through, so that it leads a process group of its own; null where that cannot be done.
 * A process that the command started stays in that group when the command ends, and can be found there. Without a
 * group, a process whose parent ended cannot be told from any other process of the machine.
 */
private val GROUP_LAUNCHER: List<String>? = run {
  val perl = Path.of("/usr/bin/perl")
  if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true) || !Files.isExecutable(perl) || !Files.isExecutable(Path.of(PS))) null
  else listOf(perl.toString(), "-e", "setpgrp(0,0); exec { \$ARGV[0] } @ARGV; print STDERR \"$NOT_STARTED\"; exit $NOT_STARTED_EXIT;", "--")
}

private const val PS = "/bin/ps"

/**
 * The processes of the group that [leader] leads or led, itself left out. [began] is when the leader began. A
 * process that began before it, or whose beginning is not known, is not one of them: it is in a group that got the
 * number of the old one.
 */
private fun groupOf(leader: ProcessHandle, began: java.time.Instant?): List<ProcessHandle> {
  if (began == null) return emptyList()
  val listed = try {
    val ps = ProcessBuilder(PS, "-A", "-o", "pid=,pgid=").redirectError(ProcessBuilder.Redirect.DISCARD).start()
    ps.outputStream.close()
    val text = ps.inputStream.bufferedReader().readText()
    ps.waitFor()
    text
  }
  catch (_: IOException) {
    return emptyList()
  }
  return listed.lines().mapNotNull { line ->
    val (pid, group) = line.trim().split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }.takeIf { it.size == 2 } ?: return@mapNotNull null
    if (group != leader.pid() || pid == leader.pid()) return@mapNotNull null
    ProcessHandle.of(pid).orElse(null)?.takeIf { member -> member.info().startInstant().map { !it.isBefore(began) }.orElse(false) }
  }
}

/** A command and everything it started. [grouped]: it was started through [GROUP_LAUNCHER], so what it started is also found after it ended. */
internal class Family(val process: Process, private val grouped: Boolean = false, private val began: java.time.Instant? = null) {
  /** What the command is the ancestor of and, when it leads a group, what is in its group; then the command itself. */
  fun members(): List<ProcessHandle> {
    val found = LinkedHashSet<ProcessHandle>()
    process.descendants().forEach { found += it }
    if (grouped) found += groupOf(process.toHandle(), began)
    found += process.toHandle()
    return found.toList()
  }
}

/**
 * Kills [process] and everything it started, and waits until they are gone, for a few seconds at most. Whoever
 * goes on after this may remove the files the command was writing. An interruption of the caller is kept for it.
 */
internal fun killAndWait(process: Process) = killAndWait(Family(process))

internal fun killAndWait(family: Family) {
  val handles = family.members()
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
 * As for [runGit], [dir] must be the top of a checkout. The command only shows something: it runs as [showGit] does.
 */
internal fun gitFields(dir: String, limit: Int, vararg args: String): List<String>? = oneGitAtATime(dir) {
  val settings = showSettings(dir, emptyMap()) ?: return@oneGitAtATime null
  runFields(dir, listOf("git") + args, limit, GIT_TIMEOUT_SECONDS, mapOf("GIT_TERMINAL_PROMPT" to "0", "GIT_OPTIONAL_LOCKS" to "0") + settings, SHOW_UNSET)
}

/** Runs [command] and returns the first [limit] NUL-separated fields it prints; null when it failed or took longer than [timeoutSeconds]. */
internal fun runFields(
  dir: String, command: List<String>, limit: Int, timeoutSeconds: Long, environment: Map<String, String> = emptyMap(), unset: Set<String> = emptySet(),
): List<String>? {
  val builder = ProcessBuilder(command).directory(Path.of(dir).toFile()).redirectError(ProcessBuilder.Redirect.DISCARD)
  builder.environment().putAll(environment)
  for (name in unset) builder.environment().remove(name)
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
