package j3.sessions

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A command has output only while a Details window watches its transcript item in this session. */
internal class CodexTails {
  private class Entry {
    var views = 0
    val tail = MutableStateFlow<TailRead>(TailRead.Empty)
  }

  private val watched = mutableMapOf<String, Entry>()

  @Synchronized
  fun watch(key: String): StateFlow<TailRead> {
    val entry = watched.getOrPut(key) { Entry() }
    entry.views++
    return entry.tail
  }

  @Synchronized
  fun release(key: String) {
    val entry = watched[key] ?: return
    if (--entry.views == 0) {
      watched.remove(key)
      entry.tail.value = TailRead.Empty
    }
  }

  /** ACP content replaces the previous text. An update without content only changes the status. */
  fun update(key: String, output: String?) {
    if (output == null) return
    val entry = synchronized(this) { watched[key] } ?: return
    val tail = commandTail(output)
    synchronized(this) {
      if (watched[key] === entry) entry.tail.value = tail
    }
  }
}

internal fun commandTail(output: String): TailRead {
  // One extra character distinguishes an exact fit from a cut through a line.
  val bytes = output.takeLast(TAIL_MAX_BYTES + 1).toByteArray()
  val start = (bytes.size - TAIL_MAX_BYTES).coerceAtLeast(0)
  val part = bytes.copyOfRange(start, bytes.size)
  val whole = if (start > 0 && bytes[start - 1] != '\n'.code.toByte()) wholeLines(part) else part
  val text = cleanOutput(whole.toString(Charsets.UTF_8)).trimEnd('\n')
  if (text.isEmpty()) return TailRead.Empty
  return TailRead.Text(text.split('\n').takeLast(TAIL_MAX_LINES).joinToString("\n"))
}
