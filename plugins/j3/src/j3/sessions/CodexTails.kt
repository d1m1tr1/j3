package j3.sessions

import j3.projects.safeLine
import j3.talk.maskBearer
import j3.talk.withoutSecrets
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// At most one MiB of UTF-8 output per session outside the currently open views.
internal const val RECENT_CODEX_TAILS = 16

/** Keep only cleaned, masked tails, keyed by transcript item so repeated command IDs never share output. */
internal class CodexTails {
  private class Entry(initial: TailRead) {
    var views = 0
    val tail = MutableStateFlow(initial)
  }

  private val watched = mutableMapOf<String, Entry>()

  private val recent = linkedMapOf<String, TailRead.Text>()
  private val snapshots = MutableStateFlow<Map<String, TailRead.Text>>(emptyMap())
  val available: StateFlow<Map<String, TailRead.Text>> get() = snapshots

  @Synchronized
  fun watch(key: String): StateFlow<TailRead> {
    val entry = watched.getOrPut(key) { Entry(recent[key] ?: TailRead.Empty) }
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
  @Synchronized
  fun update(key: String, tail: TailRead?) {
    if (tail == null) return
    recent.remove(key)
    if (tail is TailRead.Text) recent[key] = tail
    if (recent.size > RECENT_CODEX_TAILS) recent.remove(recent.keys.first())
    snapshots.value = recent.toMap()
    watched[key]?.tail?.value = tail
  }

  @Synchronized
  fun clear() {
    recent.clear()
    snapshots.value = emptyMap()
    for (entry in watched.values) entry.tail.value = TailRead.Empty
  }
}

/** Bound the work before matching credentials. A single huge line may start halfway through a secret. */
internal fun maskedCommandTail(output: String, secrets: Collection<String>): TailRead {
  val clean = (commandTail(output) as? TailRead.Text)?.text ?: return TailRead.Empty
  val masked = maskBearer(withoutSecrets(clean, secrets)).lineSequence().joinToString("\n") {
    if (it.length > 1_024) "…" else safeLine(it)
  }
  return commandTail(masked)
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
