package j3.worktrees

import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** How a setup script ended: whether it succeeded, how long it took, and the end of what it printed. */
data class SetupResult(val ok: Boolean, val seconds: Long, val tail: String)

/**
 * Runs a project's setup script in a new worktree and waits for it, within a time limit: an agent should not start in
 * a checkout whose dependencies are half installed, and should not wait for ever on a script that hangs either.
 */
class SetupRunner(private val timeoutSeconds: Long = 600) {
  fun run(command: String, dir: String): SetupResult {
    val started = System.nanoTime()
    val process = ProcessBuilder("/bin/sh", "-c", command).directory(Path.of(dir).toFile()).redirectErrorStream(true).start()
    process.outputStream.close()
    val lines = ArrayDeque<String>()
    // Read on the side so a script that never ends cannot hold the reader, and this thread, for ever.
    val reader = Thread({
      try {
        process.inputStream.bufferedReader().forEachLine { line ->
          synchronized(lines) {
            lines.addLast(line)
            if (lines.size > TAIL_LINES) lines.removeFirst()
          }
        }
      }
      catch (_: Exception) {
        // The stream closes when the process is stopped.
      }
    }, "j3-setup-output").apply { isDaemon = true; start() }
    val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
    if (!finished) {
      process.descendants().forEach { it.destroyForcibly() }
      process.destroyForcibly()
    }
    reader.join(2_000)
    val seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started)
    val tail = synchronized(lines) { lines.toList() } + listOfNotNull("Stopped after $timeoutSeconds s.".takeIf { !finished })
    return SetupResult(finished && process.exitValue() == 0, seconds, tail.joinToString("\n"))
  }

  private companion object {
    const val TAIL_LINES = 20
  }
}
