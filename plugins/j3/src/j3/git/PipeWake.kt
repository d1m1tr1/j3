package j3.git

import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Ends a read on the output or the error pipe of [process] that nothing else will end. A process that the command
 * started can hold such a pipe open after the command has ended. On macOS, closing the stream ends the read. On
 * Linux it does not: the read stays in the system call, and its thread stays with it. The pipe is therefore woken
 * with one byte, written through `/proc/self/fd`. That path opens the pipe for writing, which Linux allows.
 *
 * A spare read end of each pipe is opened at the start. The Java process class closes its own end when the command
 * ends, and the spare keeps a way to the pipe. A spare is no writer, so the end of the output is still seen.
 * Where `/proc` has no such paths, nothing is done and [wake] is a no-op.
 */
internal class PipeWake(process: Process, streams: List<Int> = listOf(1, 2)) {
  private class Pipe(val link: String, val spare: FileInputStream)

  private val pipes = ArrayList<Pipe>()

  init {
    for (fd in streams) {
      try {
        val link = Files.readSymbolicLink(Path.of("/proc/${process.pid()}/fd/$fd")).toString()
        if (!link.startsWith("pipe:")) continue
        val own = ownPath(link) ?: continue
        pipes += Pipe(link, FileInputStream(own))
      }
      catch (_: IOException) {
      }
      catch (_: UnsupportedOperationException) {
      }
      catch (_: SecurityException) {
      }
    }
  }

  /** Writes one byte into each pipe that [waiting] says has a reader in its read, so that the read returns. */
  fun wake(waiting: (index: Int) -> Boolean) {
    for ((index, pipe) in pipes.withIndex()) {
      if (!waiting(index)) continue
      try {
        // A pipe with bytes in it may be full, and a write to a full pipe waits: the read has bytes to take then.
        if (pipe.spare.available() != 0) continue
        val own = ownPath(pipe.link) ?: continue
        FileOutputStream(own).use { it.write(0) }
      }
      catch (_: IOException) {
      }
    }
  }

  /** Closes the spare ends. Call it once, when the run is over. */
  fun release() {
    for (pipe in pipes) {
      try { pipe.spare.close() } catch (_: IOException) {}
    }
    pipes.clear()
  }

  /** The path in `/proc/self/fd` of a descriptor of this process that [link] names; null when none is open. */
  private fun ownPath(link: String): String? = try {
    Files.list(Path.of("/proc/self/fd")).use { list ->
      list.filter { path -> try { Files.readSymbolicLink(path).toString() == link } catch (_: IOException) { false } }.findFirst().map { it.toString() }.orElse(null)
    }
  }
  catch (_: IOException) {
    null
  }
}
