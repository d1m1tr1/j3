package j3.palette

import j3.threads.TranscriptItem
import j3.threads.saidKey
import kotlinx.coroutines.flow.update

/**
 * The text of the messages of the user and of the agent, per thread, in memory. It keeps at most [maxThreads]
 * threads. It keeps at most `maxThreadBytes` of text of a thread, its newest messages, and `maxBytes` in all, at
 * two bytes a character: over that, whole threads go, the ones updated longest ago. It is safe to use from
 * several threads at once.
 */
class MessageIndex(private val maxThreads: Int = 500, maxBytes: Int = MAX_BYTES, maxThreadBytes: Int = MAX_THREAD_BYTES) {
  // Text is counted as it is kept in memory: two bytes a character.
  private val maxChars = maxBytes / BYTES_PER_CHAR
  private val maxThreadChars = maxThreadBytes / BYTES_PER_CHAR

  /** [id] is the item's key, and that of the one message for a stay in the terminal; [key] is what a click goes to. */
  private class Message(val id: String, val key: String, val text: String)

  private class Entry(val title: String, val messages: List<Message>, val updatedAt: Long) {
    val chars: Int = messages.sumOf { it.text.length }
  }

  /** In the order they were put, oldest first. */
  private val threads = LinkedHashMap<String, Entry>()

  /** The characters of all the threads kept. Used under the lock. */
  private var total = 0

  val size: Int get() = synchronized(this) { threads.size }

  /** How many characters of text are kept. */
  val chars: Int get() = synchronized(this) { total }

  private val _revision = kotlinx.coroutines.flow.MutableStateFlow(0L)

  /** Goes up when what can be found changed. */
  val revision: kotlinx.coroutines.flow.StateFlow<Long> = _revision

  /**
   * Adds a thread or replaces what is known about it. The thread then counts as put last. [updatedAt] is when the
   * thread last changed: over a limit, the thread that changed longest ago goes.
   */
  fun put(threadId: String, title: String, items: List<TranscriptItem>, updatedAt: Long = Long.MAX_VALUE) {
    val before = synchronized(this) { threads[threadId] }
    val known = before?.messages?.associateBy { it.id }.orEmpty()
    // Newest first, until the thread's share is used up. A newest message that is over it by itself is cut.
    val kept = ArrayList<Message>()
    var left = maxThreadChars
    val said = sequence {
      for (item in items.asReversed()) when (item) {
        is TranscriptItem.UserMessage -> yield(Triple(item.key, item.key, item.text))
        is TranscriptItem.AgentMessage -> yield(Triple(item.key, item.key, item.text))
        is TranscriptItem.Visit -> for (n in item.messages.indices.reversed()) yield(Triple(saidKey(item, n), item.key, item.messages[n].text))
        else -> {}
      }
    }
    for ((id, key, whole) in said) {
      if (whole.length > left && kept.isNotEmpty()) break
      // A message that did not change stays the object it was: a thread is put again for every change to it.
      val same = known[id]?.takeIf { it.text.length == minOf(whole.length, left) && whole.startsWith(it.text) }
      // A copy, so that the cut text does not hold on to the whole one.
      val message = same ?: Message(id, key, if (whole.length > left) String(whole.toCharArray(0, left)) else whole)
      kept += message
      left -= message.text.length
      if (left <= 0) break
    }
    val messages = kept.asReversed().toList()
    val same = before != null && before.title == title && before.messages.size == messages.size && before.messages.indices.all { before.messages[it] === messages[it] }
    synchronized(this) {
      threads.remove(threadId)?.let { total -= it.chars }
      val entry = Entry(title, messages, updatedAt)
      threads[threadId] = entry
      total += entry.chars
      // The thread just put stays. Of the others, the one updated longest ago goes; of two alike, the one put first.
      while (threads.size > 1 && (threads.size > maxThreads || total > maxChars)) {
        var oldest: String? = null
        for ((id, other) in threads) if (id != threadId && (oldest == null || other.updatedAt < threads.getValue(oldest).updatedAt)) oldest = id
        threads.remove(oldest ?: break)?.let { total -= it.chars }
      }
    }
    if (!same) _revision.update { it + 1 }
  }

  fun remove(threadId: String) {
    if (synchronized(this) { threads.remove(threadId)?.also { total -= it.chars } } != null) _revision.update { it + 1 }
  }

  /**
   * The messages that hold [query], whatever the case: the thread put last first, and its newest message first.
   * A query of fewer than two characters finds nothing. [goOn] is asked before each message; false ends the search.
   */
  fun search(query: String, limit: Int = 8, goOn: () -> Boolean = { true }): List<PaletteItem.MessageItem> {
    val wanted = query.trim()
    if (wanted.length < 2) return emptyList()
    val snapshot = synchronized(this) { threads.entries.map { it.key to it.value } }
    val found = ArrayList<PaletteItem.MessageItem>()
    for ((threadId, entry) in snapshot.asReversed()) {
      for (message in entry.messages.asReversed()) {
        if (!goOn()) return found
        val at = message.text.indexOf(wanted, ignoreCase = true)
        if (at < 0) continue
        // The messages of one stay in the terminal are at one line: its newest match stands for it.
        if (found.lastOrNull()?.let { it.threadId == threadId && it.itemKey == message.key } == true) continue
        found += PaletteItem.MessageItem(threadId, message.key, snippet(message.text, at), entry.title)
        if (found.size >= limit) return found
      }
    }
    return found
  }

  /**
   * The threads with a message that holds [query], at most [limit], each with its newest such message: the thread
   * put last first. With [only], no other thread is looked at, so the limit is not used up by threads the caller
   * does not show. A query of fewer than two characters finds nothing. [goOn] is asked before each message.
   */
  fun searchThreads(query: String, limit: Int, only: Set<String>? = null, goOn: () -> Boolean = { true }): List<PaletteItem.MessageItem> {
    val wanted = query.trim()
    if (wanted.length < 2) return emptyList()
    val snapshot = synchronized(this) { threads.entries.map { it.key to it.value } }
    val found = ArrayList<PaletteItem.MessageItem>()
    for ((threadId, entry) in snapshot.asReversed()) {
      if (only != null && threadId !in only) continue
      for (message in entry.messages.asReversed()) {
        if (!goOn()) return found
        val at = message.text.indexOf(wanted, ignoreCase = true)
        if (at < 0) continue
        found += PaletteItem.MessageItem(threadId, message.key, snippet(message.text, at), entry.title)
        break
      }
      if (found.size >= limit) return found
    }
    return found
  }

  /** About [SNIPPET] characters of the message around the match, on one line, with `…` where text was left out. */
  private fun snippet(text: String, at: Int): String {
    val start = if (at <= BEFORE) 0 else at - BEFORE
    val end = (start + SNIPPET).coerceAtMost(text.length)
    val shown = text.substring(start, end).replace(BLANKS, " ").trim()
    return (if (start > 0) "…" else "") + shown + (if (end < text.length) "…" else "")
  }

  companion object {
    const val MAX_BYTES = 2 * 1024 * 1024
    const val MAX_THREAD_BYTES = 64 * 1024
    private const val BYTES_PER_CHAR = 2
    private const val SNIPPET = 80
    private const val BEFORE = 30
    private val BLANKS = Regex("\\s+")
  }
}

/** Fills a [MessageIndex] from the threads and keeps it in step with them. */
class MessageIndexFeeder(
  private val index: MessageIndex,
  private val threads: () -> List<j3.threads.J3Thread>,
  private val thread: (String) -> j3.threads.J3Thread?,
  private val transcript: (String) -> List<TranscriptItem>,
  private val maxThreads: Int = 500,
) {
  /** The threads updated last, at most [maxThreads]. One that cannot be read is left out, and the rest go in. */
  fun build() {
    // Newest first in the list. They are put oldest first, so that the newest count as put last.
    // An archived thread takes no room: it is not searched.
    for (thread in threads().filter { it.archivedAt == null }.take(maxThreads).asReversed()) put(thread)
  }

  /** Looks again at the threads with these ids. A thread that is gone leaves the index. */
  fun changed(ids: Collection<String>) {
    for (id in ids) {
      val thread = thread(id)
      if (thread == null) index.remove(id) else put(thread)
    }
  }

  private fun put(thread: j3.threads.J3Thread) {
    // An archived thread's messages are found by no search: they leave the index, and come back with a restore.
    if (thread.archivedAt != null) {
      index.remove(thread.id)
      return
    }
    try {
      index.put(thread.id, thread.title, transcript(thread.id), thread.updatedAt)
    }
    catch (_: java.io.IOException) {
      // Deleted at this moment, or a disk that refuses. The next change of the thread tries again.
    }
  }
}
