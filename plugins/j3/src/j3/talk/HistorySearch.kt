package j3.talk

import j3.projects.safeLine
import j3.threads.TranscriptItem
import j3.threads.saidKey
import j3.threads.visibleItems
import j3.ui.chat.startsTurn
import j3.ui.chat.turnOf
import j3.ui.threadLink
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

private const val PAGE_CHARS = 512 * 1024
private const val PAGE_MESSAGES = 2_000
private const val MESSAGE_CHARS = 32 * 1024
private const val KEY_CHARS = 256
private const val EXCERPT_CHARS = 360

private fun messageText(item: TranscriptItem, includeReceived: Boolean): String? = when (item) {
  is TranscriptItem.UserMessage -> item.text
  is TranscriptItem.AgentMessage -> item.text
  is TranscriptItem.FromThread -> if (includeReceived && !item.j3) item.text else null
  else -> null
}

/** One text that a search looks at: an item, or one message of a stay in the terminal. */
private class Searched(val item: TranscriptItem, val key: String, val text: String?)

/** Search the visible conversation. A cursor must still name a message the caller can read. */
internal fun searchHistory(
  threadId: String, items: List<TranscriptItem>, query: String, limit: Int, before: String?,
  redact: (String) -> String = { withoutSecrets(it, emptyList()) }, includeReceived: Boolean = true,
): JsonObject? {
  val visible = visibleItems(items)
  val matches = ArrayList<JsonObject>()
  var turn = turnOf(visible)
  var seek = before != null
  var remaining = PAGE_CHARS
  var scanned = 0
  var cursor: String? = null
  var partial = false
  var more = false
  val searched = visible.flatMap { item ->
    if (item is TranscriptItem.Visit) item.messages.mapIndexed { n, message -> Searched(item, saidKey(item, n), message.text) }
    else listOf(Searched(item, item.key, messageText(item, includeReceived)))
  }
  for (one in searched.asReversed()) {
    val item = one.item
    val number = turn
    if (startsTurn(item)) turn--
    val text = one.text ?: continue
    if (one.key.length !in 1..KEY_CHARS) {
      partial = true
      continue
    }
    if (seek) {
      if (one.key == before) seek = false
      continue
    }
    if (matches.size >= limit || scanned >= PAGE_MESSAGES || minOf(text.length, MESSAGE_CHARS) > remaining) {
      more = true
      break
    }
    cursor = one.key
    scanned++
    if (text.length > MESSAGE_CHARS) {
      partial = true
      continue
    }
    remaining -= text.length
    val clean = maskSecrets(redact(text))
    if (!clean.contains(query, ignoreCase = true)) continue
    val safe = clean.lineSequence().joinToString("\n") { line ->
      if (line.length > 1_024 && ('"' in line || '\'' in line) && (':' in line || '=' in line)) {
        partial = true
        "…"
      }
      else safeLine(line)
    }
    val at = safe.indexOf(query, ignoreCase = true)
    if (at == -1) continue
    matches += buildJsonObject {
      put("key", one.key)
      put("turn", number)
      when (item) {
        is TranscriptItem.UserMessage -> put("role", "user")
        is TranscriptItem.AgentMessage -> put("role", "agent")
        is TranscriptItem.Visit -> put("role", "terminal")
        is TranscriptItem.FromThread -> {
          put("role", if (item.note) "note" else "thread")
          put("fromThread", item.fromThread.take(KEY_CHARS))
        }
        else -> error("Unknown message")
      }
      put("excerpt", excerpt(safe, at))
    }
  }
  if (seek) return null
  return buildJsonObject {
    put("threadId", threadId)
    put("link", threadLink(threadId))
    putJsonArray("matches") { matches.forEach { add(it) } }
    put("partial", partial)
    put("truncated", more || partial)
    if (more) put("nextBefore", cursor)
  }
}

private fun excerpt(text: String, at: Int): String {
  var start = (at - 100).coerceIn(0, maxOf(0, text.length - EXCERPT_CHARS))
  var end = minOf(text.length, start + EXCERPT_CHARS)
  if (start > 0 && text[start].isLowSurrogate()) start++
  if (end < text.length && text[end - 1].isHighSurrogate()) end--
  return (if (start > 0) "…" else "") + text.substring(start, end) + (if (end < text.length) "…" else "")
}
