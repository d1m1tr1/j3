package j3.worktrees

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * How a setup script ended: whether it succeeded, how long it took, and the end of what it printed. [ran] is false
 * when the guard found another folder than the one that was looked at, and nothing was run.
 */
data class SetupResult(
  val ok: Boolean, val seconds: Long, val tail: String, val ran: Boolean = true,
  /**
   * False when the process was told to stop and was not seen to end in the time a stop may take: it may still run.
   * Then [gone] completes when it has ended.
   */
  val exited: Boolean = true, val gone: java.util.concurrent.CompletableFuture<*>? = null,
)

/** What [SetupResult.tail] says when the folder of commands could not take the command. */
const val SETUP_NOT_HANDED = "the command could not be handed over"

/** What [SetupResult.tail] says when nobody knows which folder the worktree was when it was made. */
const val SETUP_NOT_CHECKED = "the worktree folder could not be checked"

/** What [SetupResult.tail] says when the process of the guard could not be started. */
const val SETUP_NOT_STARTED = "the command could not be started"

/** What the thread says of a setup command that did not run ([SetupResult.ran] is false): the folder was replaced, or the other reason the [result] gives. */
fun setupNotRun(command: String, result: SetupResult): String =
  "Setup: $command — not run: " + if (result.tail in setOf(SETUP_NOT_HANDED, SETUP_NOT_CHECKED, SETUP_NOT_STARTED, j3.ui.panel.RUN_FOLDER_NAME, j3.ui.panel.RUN_SHARE, j3.ui.panel.RUN_LINES, j3.ui.panel.RUN_LONG)) result.tail else "the worktree folder was replaced"

/**
 * Runs a project's setup script in a new worktree and waits for it, within a time limit: an agent should not start in
 * a checkout whose dependencies are half installed, and should not wait for ever on a script that hangs either.
 *
 * [environment] is added to the process's own, as it is when the script runs. The app passes the login shell's environment, so a script finds the
 * same `PATH` (Homebrew, version managers) as it would in a terminal.
 */
class SetupRunner(
  /**
   * Where the command is kept for the guard, for a moment: the folder `run` of the j3 home. Always said by who
   * makes the runner: a test that forgot it would write into the home of the user.
   */
  private val runDir: () -> Path,
  private val timeoutSeconds: Long = 600,
  /** Asked each time a script runs, so a script gets the environment of that moment. */
  private val environment: () -> Map<String, String> = { emptyMap() },
  /** For how long the end of a process that was told to stop is waited for. */
  private val killWaitMs: Long = 10_000,
  /** Stops the process and everything it started. A seam for tests. */
  private val kill: (Process) -> Unit = { process ->
    process.descendants().forEach { it.destroyForcibly() }
    process.destroyForcibly()
  },
) {
  /**
   * Runs [command] in [dir], the folder with every link resolved, when it is still the folder that [identity] names
   * ([j3.ui.panel.folderIdentity], taken when the folder was made). The process is j3's guard, which looks at the
   * folder itself right before the command, and the command reaches it in a file that only the user reads. Another
   * folder under the name, or none: nothing runs, and the result says so ([SetupResult.ran]).
   * [started] gets the process the moment there is one: who holds something for the command knows by it when the
   * process is gone, also when this run ends with an exception.
   * [cancelled] is asked a few times a second; once it says yes the script and everything it started are killed.
   */
  fun run(command: String, dir: String, identity: String?, started: (Process) -> Unit = {}, cancelled: () -> Boolean = { false }): SetupResult {
    val began = System.nanoTime()
    if (identity == null) return SetupResult(false, 0, SETUP_NOT_CHECKED, ran = false)
    (j3.ui.panel.guardCannotCheck(dir) ?: j3.ui.panel.commandCannotRun(command))?.let { return SetupResult(false, 0, it, ran = false) }
    val file = try {
      j3.ui.panel.sweepRunFiles(runDir(), System.currentTimeMillis())
      j3.ui.panel.writeRunFile(runDir(), command)
    }
    catch (_: Exception) {
      return SetupResult(false, 0, SETUP_NOT_HANDED, ran = false)
    }
    try {
      return guarded(file, dir, identity, began, started, cancelled)
    }
    finally {
      runCatching { Files.deleteIfExists(file) }
    }
  }

  private fun guarded(file: Path, dir: String, identity: String, started: Long, onProcess: (Process) -> Unit, cancelled: () -> Boolean): SetupResult {
    // The process is not started in the folder by the platform: a folder that is gone is the guard's to find.
    val process = try {
      val builder = ProcessBuilder(j3.ui.panel.guardedSetup(dir, identity, file.toString()).argv).redirectErrorStream(true)
      // The whole environment is the guard's to say: j3's own and the login shell's, without what a shell acts on before its first word.
      val whole = if (j3.agents.ON_WINDOWS) j3.ui.panel.windowsEnvironment(HashMap(builder.environment()), environment()) else HashMap(builder.environment()) + environment()
      val guard = j3.ui.panel.guardedSetup(dir, identity, file.toString(), whole)
      builder.environment().clear()
      builder.environment().putAll(guard.env)
      builder.start()
    }
    catch (_: java.io.IOException) {
      return SetupResult(false, 0, SETUP_NOT_STARTED, ran = false)
    }
    onProcess(process)
    process.outputStream.close()
    val lines = ArrayDeque<String>()
    // Read on the side so a script that never ends cannot hold the reader, and this thread, for ever.
    val reader = Thread({
      try {
        val input = process.inputStream.bufferedReader()
        val line = StringBuilder()
        fun endLine() {
          synchronized(lines) {
            lines.addLast(if (j3.agents.ON_WINDOWS) line.toString().removeSuffix("\r") else line.toString())
            if (lines.size > TAIL_LINES) lines.removeFirst()
          }
          line.setLength(0)
        }
        while (true) {
          val c = input.read()
          if (c < 0) break
          // Output without line breaks (a progress bar, binary data) must not grow one line without limit.
          if (c == '\n'.code) endLine() else if (line.length < MAX_LINE_LENGTH) line.append(c.toChar())
        }
        if (line.isNotEmpty()) endLine()
      }
      catch (_: Exception) {
        // The stream closes when the process is stopped.
      }
    }, "j3-setup-output").apply { isDaemon = true; start() }

    val deadline = started + TimeUnit.SECONDS.toNanos(timeoutSeconds)
    var ending: String? = null
    var exited = true
    while (!process.waitFor(POLL_MS, TimeUnit.MILLISECONDS)) {
      ending = when {
        cancelled() -> "Stopped."
        System.nanoTime() > deadline -> "Stopped after $timeoutSeconds s."
        else -> null
      }
      if (ending != null) {
        kill(process)
        // Who called waits for the end of the process, not only for the order to end: what it held is given away after this.
        // Whether it ended in that time is said: a process that did not may still hold what it held.
        exited = process.waitFor(killWaitMs, TimeUnit.MILLISECONDS)
        break
      }
    }
    reader.join(2_000)
    val seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started)
    val tail = synchronized(lines) { lines.toList() } + listOfNotNull(ending)
    // The guard takes the file before the command: with its own exit code and the file still there, nothing ran.
    val exit = runCatching { process.exitValue() }.getOrNull()
    val ran = !j3.ui.panel.nothingRan(exit, Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS), folderProven = true)
    return SetupResult(ran && ending == null && exit == 0, seconds, tail.joinToString("\n"), ran, exited, if (exited) null else process.onExit())
  }

  private companion object {
    const val TAIL_LINES = 20
    const val MAX_LINE_LENGTH = 200
    const val POLL_MS = 100L
  }
}
