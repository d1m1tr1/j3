package j3.palette

import j3.threads.TranscriptItem

/**
 * The text of the messages of the user and of the agent, per thread, in memory. It keeps at most [maxThreads]
 * threads, the ones put last. It is safe to use from several threads at once.
 */
class MessageIndex(private val maxThreads: Int = 500) {
  private class Message(val key: String, val text: String) {
    /** For searching whatever the case. Its length can differ from that of [text] for a few letters. */
    val lower: String = text.lowercase()
  }

  private class Entry(val title: String, val messages: List<Message>)

  /** In the order they were put, oldest first. */
  private val threads = LinkedHashMap<String, Entry>()

  val size: Int get() = synchronized(this) { threads.size }

  /** Adds a thread or replaces what is known about it. The thread then counts as put last. */
  fun put(threadId: String, title: String, items: List<TranscriptItem>) {
    val known = synchronized(this) { threads[threadId] }?.messages?.associateBy { it.key }.orEmpty()
    val messages = items.mapNotNull { item ->
      val text = when (item) {
        is TranscriptItem.UserMessage -> item.text
        is TranscriptItem.AgentMessage -> item.text
        else -> return@mapNotNull null
      }
      // A message that did not change keeps its lower-case copy: a thread is put again for every change to it.
      known[item.key]?.takeIf { it.text == text } ?: Message(item.key, text)
    }
    synchronized(this) {
      threads.remove(threadId)
      threads[threadId] = Entry(title, messages)
      while (threads.size > maxThreads) threads.remove(threads.keys.first())
    }
  }

  fun remove(threadId: String) {
    synchronized(this) { threads.remove(threadId) }
  }

  /**
   * The messages that hold [query], whatever the case: the thread put last first, and its newest message first.
   * A query of fewer than two characters finds nothing. [goOn] is asked before each thread; false ends the search.
   */
  fun search(query: String, limit: Int = 8, goOn: () -> Boolean = { true }): List<PaletteItem.MessageItem> {
    val wanted = query.trim()
    if (wanted.length < 2) return emptyList()
    val lower = wanted.lowercase()
    val snapshot = synchronized(this) { threads.entries.map { it.key to it.value } }
    val found = ArrayList<PaletteItem.MessageItem>()
    for ((threadId, entry) in snapshot.asReversed()) {
      if (!goOn()) break
      for (message in entry.messages.asReversed()) {
        val at = message.lower.indexOf(lower)
        if (at < 0) continue
        found += PaletteItem.MessageItem(threadId, message.key, snippet(message, at, wanted), entry.title)
        if (found.size >= limit) return found
      }
    }
    return found
  }

  /** About [SNIPPET] characters of the message around the match, on one line, with `…` where text was left out. */
  private fun snippet(message: Message, lowerAt: Int, wanted: String): String {
    val text = message.text
    val at = if (message.lower.length == text.length) lowerAt else text.indexOf(wanted, ignoreCase = true).coerceAtLeast(0)
    val start = if (at <= BEFORE) 0 else at - BEFORE
    val end = (start + SNIPPET).coerceAtMost(text.length)
    val shown = text.substring(start, end).replace(BLANKS, " ").trim()
    return (if (start > 0) "…" else "") + shown + (if (end < text.length) "…" else "")
  }

  private companion object {
    const val SNIPPET = 80
    const val BEFORE = 30
    val BLANKS = Regex("\\s+")
  }
}
