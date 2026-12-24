package j3.talk

import j3.agents.PermissionChoice
import j3.permissions.PermissionDecision
import j3.permissions.PermissionMode
import j3.permissions.PermissionRequest
import j3.permissions.decide
import j3.projects.safeLine
import j3.threads.J3Thread
import j3.threads.NOTES_HEADINGS
import j3.threads.NotesSave
import j3.threads.notesSeen
import j3.threads.notesSeenOf
import j3.threads.readNotes
import j3.threads.saveAgentNotes
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

internal const val TOOL_READ_NOTES = "read_notes"
internal const val TOOL_UPDATE_NOTES = "update_notes"
internal const val TOOL_ADD_NOTE = "add_note"
internal val notesToolNames = setOf(TOOL_READ_NOTES, TOOL_UPDATE_NOTES, TOOL_ADD_NOTE)
internal const val NOTES_UNAVAILABLE = "Notes are unavailable for this thread or turn."
internal const val NOTES_EDIT_LIMIT = 16_384
internal const val ADD_NOTE_LIMIT = 2_000
internal const val ADD_NOTE_MAX_RETRIES = 3
internal const val ADD_NOTE_CACHE_MAX = 200
private const val PAGE_SIZE = 4_096
private const val BUSY = "The notes editor has pending changes. Wait for the user to save them, then call read_notes."
private const val ADD_NOTE_BUSY = "The user is typing in the notes. Wait and try again."
private const val ADD_NOTE_CONFLICT = "The notes keep changing. Try again."
private const val ADD_NOTE_SECRET = "Take out what looks like a secret."
private const val ADD_NOTE_HEADINGS = "The notes need the four original headings. No edit was made."
private val edits = setOf("section", "expected_revision", "text", "append")
private val addNoteArgs = setOf("section", "line", "request_id")
internal val NOTES_REQUEST_ID = Regex("^[A-Za-z0-9_-]{1,64}$")

internal data class AddNoteRecord(val section: String, val line: String, val result: JsonObject)

internal fun J3Thread.mayEditNotes(): Boolean = !isReview && permissionMode != PermissionMode.PLAN

private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun conflict(revision: String?) = toolResult(buildJsonObject {
  put("error", "Notes changed. Call read_notes and reconcile the edit before retrying.")
  put("revision", revision)
}.toString(), true)

private fun updated(revision: String, changed: Boolean) = toolResult(buildJsonObject {
  put("revision", revision)
  put("changed", changed)
}.toString(), false)

/** Never split a credential across pages before masking it. */
private fun cleaned(body: String, mask: (String) -> String): String =
  maskSecrets(withoutSecrets(mask(body), emptyList())).lineSequence().joinToString("\n") { line ->
    if (line.length > 1_024 && ('"' in line || '\'' in line) && (':' in line || '=' in line)) "…" else safeLine(line)
  }

private fun page(args: JsonObject, sections: Map<String, String>, revision: String, mask: (String) -> String): JsonObject {
  val section = args.string("section")
  val offset = if ("offset" in args) (args["offset"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull else 0
  if (args.keys.any { it != "section" && it != "offset" } || "section" in args && section !in NOTES_HEADINGS ||
      offset == null || offset < 0 || section == null && "offset" in args) return toolResult("Invalid notes section or offset.", true)
  val values = sections.filterKeys { section == null || section == it }.mapValues { cleaned(it.value, mask) }
  if (values.values.any { offset > it.length || it.getOrNull(offset)?.isLowSurrogate() == true }) {
    return toolResult("Invalid notes offset. Read the section again.", true)
  }
  val next = mutableMapOf<String, Int>()
  val result = buildJsonObject {
    put("revision", revision)
    put("authority", "context_only")
    putJsonObject("sections") {
      for ((key, value) in values) {
        var end = minOf(value.length, offset + if (section == null) PAGE_SIZE else NOTES_EDIT_LIMIT)
        if (value.getOrNull(end)?.isLowSurrogate() == true) end--
        put(key, value.substring(offset, end))
        if (end < value.length) next[key] = end
      }
    }
    putJsonObject("nextOffset") { for ((key, end) in next) put(key, end) }
    put("redacted", values.any { (key, value) -> sections[key] != value })
  }
  return toolResult(result.toString(), false)
}

internal fun notesCall(
  thread: J3Thread, file: Path, name: String, args: JsonObject, mask: (String) -> String,
  valid: () -> Boolean, busy: () -> Boolean, approve: (String, String, Boolean) -> Boolean, changed: (String) -> Unit,
): JsonObject {
  fun refused() = toolResult(NOTES_UNAVAILABLE, true)
  if (!valid()) return refused()
  if (busy()) return toolResult(BUSY, true)
  val original = readNotes(file) ?: return refused()
  val base = notesSeenOf(original.toByteArray())
  if (notesSeen(file.parent) != base) return toolResult("The notes changed or are not valid UTF-8. Read them again.", true)
  val sections = notesSections(original) ?: return toolResult("The notes need the four original headings. No edit was made.", true)
  if (name == TOOL_READ_NOTES) {
    val result = page(args, sections, base.hash, mask)
    return if (valid() && !busy()) result else refused()
  }
  if (name != TOOL_UPDATE_NOTES || !thread.mayEditNotes()) return refused()
  val section = args.string("section")
  val text = args.string("text")
  val expected = args.string("expected_revision")
  val append = if ("append" in args) (args["append"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull else false
  if (args.keys.any { it !in edits } || section == null || section !in sections || expected == null ||
      text == null || text.length > NOTES_EDIT_LIMIT || append == null || append && text.isBlank()) {
    return toolResult("Supply a section, expected_revision and text. Omit the heading.", true)
  }
  if (expected != base.hash) return conflict(base.hash)
  val old = sections.getValue(section)
  if (!append && (old.length > NOTES_EDIT_LIMIT || cleaned(old, mask) != old)) {
    return toolResult("This section is too long or contains masked text. Use append to keep the existing text.", true)
  }
  val input = text.replace("\r\n", "\n")
  if (cleaned(input, mask) != input) return toolResult("Remove sensitive values from the notes edit.", true)
  val body = if (append && old.isNotEmpty()) "$old\n$input" else input
  val next = replaceNotesSection(original, section, body)
    ?: return toolResult("Invalid notes body. Check headings, code fences and file size.", true)
  if (next == original) return updated(base.hash, false)
  val paths = listOf(file.toString())
  val request = PermissionRequest("edit", paths, listOf(PermissionChoice("once", "Allow once", allows = true)))
  if (decide(thread.permissionMode, request, thread.workDir, paths) == PermissionDecision.Ask && !approve(section, input, append)) {
    return toolResult("The notes edit was not approved.", true)
  }
  if (!valid()) return refused()
  if (busy()) return toolResult(BUSY, true)
  return when (val saved = saveAgentNotes(file.parent, next.toByteArray(), base) { valid() && !busy() }) {
    NotesSave.Changed -> if (valid()) conflict(notesSeen(file.parent)?.hash) else refused()
    NotesSave.Failed -> toolResult("j3 could not safely save the notes. No edit was made.", true)
    is NotesSave.Saved -> {
      changed(section)
      updated(saved.now.hash, true)
    }
  }
}

internal fun addNoteCall(
  thread: J3Thread, file: Path, args: JsonObject, mask: (String) -> String,
  requests: MutableMap<String, AddNoteRecord>,
  valid: () -> Boolean, busy: () -> Boolean, approve: (String, String, Boolean) -> Boolean, changed: (String) -> Unit,
): JsonObject {
  fun refused() = toolResult(NOTES_UNAVAILABLE, true)
  if (!valid() || !thread.mayEditNotes()) return refused()
  if (args.keys.any { it !in addNoteArgs }) return toolResult("Supply a section and line, and optionally request_id.", true)
  val section = args.string("section")
  val rawLine = args.string("line")
  val requestId = if ("request_id" in args) args.string("request_id") ?: return toolResult("Supply a valid request_id (1 to 64 letters, digits, - or _).", true) else null
  if (requestId != null && !NOTES_REQUEST_ID.matches(requestId)) {
    return toolResult("Supply a valid request_id (1 to 64 letters, digits, - or _).", true)
  }
  if (section == null || section !in NOTES_HEADINGS || rawLine == null || rawLine.isBlank() || rawLine.length > ADD_NOTE_LIMIT) {
    return toolResult("Supply a section and a line of 1 to 2,000 characters without a heading.", true)
  }
  val input = rawLine.replace("\r\n", "\n")
  if ('\n' in input || '\r' in input || !isValidNotesLine(input)) {
    return toolResult("Supply one line without a heading, open code block or control characters.", true)
  }
  if (cleaned(input, mask) != input) return toolResult(ADD_NOTE_SECRET, true)
  if (requestId != null) {
    synchronized(requests) {
      requests[requestId]?.let { existing ->
        return if (existing.section == section && existing.line == input) existing.result
        else toolResult("This request_id was already used with a different note.", true)
      }
    }
  }
  val needsApproval = decide(
    thread.permissionMode,
    PermissionRequest("edit", listOf(file.toString()), listOf(PermissionChoice("once", "Allow once", allows = true))),
    thread.workDir,
    listOf(file.toString()),
  ) == PermissionDecision.Ask
  // Ask for user approval outside the request-cache lock so other add_note calls on this thread never stall.
  if (needsApproval) {
    if (!valid()) return refused()
    if (busy()) return toolResult(ADD_NOTE_BUSY, true)
    val previewFile = readNotes(file) ?: return refused()
    if (notesSections(previewFile) == null) return toolResult(ADD_NOTE_HEADINGS, true)
    if (!approve(section, input, true)) return toolResult("The notes edit was not approved.", true)
  }
  synchronized(requests) {
    if (requestId != null) {
      requests[requestId]?.let { existing ->
        return if (existing.section == section && existing.line == input) existing.result
        else toolResult("This request_id was already used with a different note.", true)
      }
    }
    for (attempt in 0..ADD_NOTE_MAX_RETRIES) {
      if (!valid() || !thread.mayEditNotes()) return refused()
      if (busy()) return toolResult(ADD_NOTE_BUSY, true)
      val original = readNotes(file) ?: return refused()
      val base = notesSeenOf(original.toByteArray())
      if (notesSeen(file.parent) != base) {
        if (attempt == ADD_NOTE_MAX_RETRIES) return toolResult(ADD_NOTE_CONFLICT, true)
        continue
      }
      val sections = notesSections(original) ?: return toolResult(ADD_NOTE_HEADINGS, true)
      if (cleaned(input, mask) != input) return toolResult(ADD_NOTE_SECRET, true)
      val old = sections.getValue(section)
      val body = if (old.isNotEmpty()) "$old\n$input" else input
      val next = replaceNotesSection(original, section, body)
        ?: return toolResult("Invalid notes line. Check headings, code fences and file size.", true)
      if (!valid() || !thread.mayEditNotes()) return refused()
      if (busy()) return toolResult(ADD_NOTE_BUSY, true)
      when (val saved = saveAgentNotes(file.parent, next.toByteArray(), base) { valid() && !busy() }) {
        NotesSave.Changed -> {
          if (!valid()) return refused()
          if (attempt == ADD_NOTE_MAX_RETRIES) return toolResult(ADD_NOTE_CONFLICT, true)
        }
        NotesSave.Failed -> return toolResult("j3 could not safely save the notes. No edit was made.", true)
        is NotesSave.Saved -> {
          // Mask the full section before taking the last three lines so multiline credentials are never split.
          val lastLines = cleaned(body, mask).lines().takeLast(3)
          val result = toolResult(buildJsonObject {
            put("added", true)
            put("revision", saved.now.hash)
            putJsonArray("last_lines") { lastLines.forEach { add(JsonPrimitive(it)) } }
          }.toString(), false)
          if (requestId != null) {
            if (requests.size >= ADD_NOTE_CACHE_MAX) {
              requests.keys.firstOrNull()?.let { requests.remove(it) }
            }
            requests[requestId] = AddNoteRecord(section, input, result)
          }
          changed(section)
          return result
        }
      }
    }
    return toolResult(ADD_NOTE_CONFLICT, true)
  }
}
