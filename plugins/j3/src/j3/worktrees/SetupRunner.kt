package j3.worktrees

import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** How a setup script ended: whether it succeeded, how long it took, and the end of what it printed. */
data class SetupResult(val ok: Boolean, val seconds: Long, val tail: String)

/**
 * Runs a project's setup script in a new worktree and waits for it, within a time limit: an agent should not start in
 * a checkout whose dependencies are half installed, and should not wait for ever on a script that hangs either.
 *
 * [environment] is added to the process's own. The app passes the login shell's environment, so a script finds the
 * same `PATH` (Homebrew, version managers) as it would in a terminal.
 */
class SetupRunner(private val timeoutSeconds: Long = 600, private val environment: Map<String, String> = emptyMap()) {
  /** [cancelled] is asked a few times a second; once it says yes the script and everything it started are killed. */
  fun run(command: String, dir: String, cancelled: () -> Boolean = { false }): SetupResult {
    val started = System.nanoTime()
    val builder = ProcessBuilder("/bin/sh", "-c", command).directory(Path.of(dir).toFile()).redirectErrorStream(true)
    builder.environment().putAll(environment)
    val process = builder.start()
    process.outputStream.close()
    val lines = ArrayDeque<String>()
    // Read on the side so a script that never ends cannot hold the reader, and this thread, for ever.
    val reader = Thread({
      try {
        val input = process.inputStream.bufferedReader()
        val line = StringBuilder()
        fun endLine() {
          synchronized(lines) {
            lines.addLast(line.toString())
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
    while (!process.waitFor(POLL_MS, TimeUnit.MILLISECONDS)) {
      ending = when {
        cancelled() -> "Stopped."
        System.nanoTime() > deadline -> "Stopped after $timeoutSeconds s."
        else -> null
      }
      if (ending != null) {
        process.descendants().forEach { it.destroyForcibly() }
        process.destroyForcibly()
        // Who called waits for the end of the process, not only for the order to end: what it held is given away after this.
        process.waitFor(KILL_WAIT_S, TimeUnit.SECONDS)
        break
      }
    }
    reader.join(2_000)
    val seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started)
    val tail = synchronized(lines) { lines.toList() } + listOfNotNull(ending)
    return SetupResult(ending == null && process.exitValue() == 0, seconds, tail.joinToString("\n"))
  }

  private companion object {
    const val TAIL_LINES = 20
    const val MAX_LINE_LENGTH = 200
    const val POLL_MS = 100L
    const val KILL_WAIT_S = 10L
  }
}
