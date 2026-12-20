package j3.talk

import com.intellij.util.diff.Diff
import com.intellij.util.diff.FilesTooBigForDiffException
import j3.projects.safeLine
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val MAX_SIDE_LINES = 50_000
private const val MAX_PAGE_LINES = 80
private const val MAX_PAGE_CHARS = 12_000

/** Keep each line ending. A final newline changes the last line, as in the Changes panel. */
private fun diffLines(text: String): Array<String>? {
  if (text.length > 1_048_576 || '\u0000' in text) return null
  val lines = ArrayList<String>()
  var start = 0
  while (start < text.length) {
    if (lines.size == MAX_SIDE_LINES) return null
    val lf = text.indexOf('\n', start)
    val end = if (lf < 0) text.length else lf + 1
    lines.add(text.substring(start, end))
    start = end
  }
  return lines.toTypedArray()
}

/** Mask the entire side first. Hide it if a multiline credential changes the line numbers. */
private fun maskedLines(text: String, raw: Array<String>, mask: (String) -> String): Array<String> {
  val masked = maskSecrets(withoutSecrets(mask(text), emptyList()))
  if (masked == text) return raw
  return diffLines(masked)?.takeIf { it.size == raw.size } ?: Array(raw.size) { "…" }
}

/** Starts are one-based. The offset counts removed lines then added lines in each change. */
internal fun turnHunks(before: String, after: String, offset: Int, mask: (String) -> String): JsonObject? {
  if (offset < 0) return null
  val old = diffLines(before) ?: return null
  val new = diffLines(after) ?: return null
  var change = try {
    Diff.buildChanges(old, new)
  }
  catch (_: FilesTooBigForDiffException) {
    return null
  }
  val left = maskedLines(before, old, mask)
  val right = maskedLines(after, new, mask)
  val hunks = ArrayList<JsonObject>()
  var skipped = 0
  var count = 0
  var chars = 0
  var redacted = false

  fun take(lines: Array<String>, raw: Array<String>, from: Int, end: Int): JsonArray {
    val result = ArrayList<JsonPrimitive>()
    for (index in from until end) {
      if (count == MAX_PAGE_LINES) break
      val line = lines[index]
      val ending = when {
        line.endsWith("\r\n") -> "\r\n"
        line.endsWith('\n') -> "\n"
        else -> ""
      }
      val body = line.dropLast(ending.length)
      val text = (if (body.length > 1_024) "…" else safeLine(body)) + ending
      if (chars + text.length > MAX_PAGE_CHARS) break
      if (text != raw[index]) redacted = true
      result.add(JsonPrimitive(text))
      chars += text.length
      count++
    }
    return JsonArray(result)
  }

  while (change != null) {
    val part = change
    val size = part.deleted + part.inserted
    if (skipped + size <= offset) {
      skipped += size
      change = part.link
      continue
    }
    val skip = maxOf(0, offset - skipped)
    val fromOld = part.line0 + minOf(skip, part.deleted)
    val fromNew = part.line1 + maxOf(0, skip - part.deleted)
    val removed = take(left, old, fromOld, part.line0 + part.deleted)
    val added = if (removed.size + fromOld < part.line0 + part.deleted) JsonArray(emptyList())
                else take(right, new, fromNew, part.line1 + part.inserted)
    if (removed.isEmpty() && added.isEmpty()) break
    hunks.add(buildJsonObject {
      put("oldStart", fromOld + 1)
      put("newStart", fromNew + 1)
      put("removed", removed)
      put("added", added)
    })
    if (skip + removed.size + added.size < size) break
    skipped += size
    change = part.link
  }
  if (offset > 0 && count == 0) return null
  return buildJsonObject {
    put("hunks", JsonArray(hunks))
    put("redacted", redacted)
    if (change != null) put("nextOffset", offset + count)
  }
}
