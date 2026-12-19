package j3.talk

import com.intellij.diagnostic.rethrowControlFlowException
import j3.agents.FileDiff
import j3.agents.ToolStatus
import j3.changes.firstBytes
import j3.changes.namesOf
import j3.changes.readInside
import j3.checkpoints.jdkFileSystem
import j3.projects.RemovedProjects
import j3.projects.hiddenByRemoval
import j3.projects.safeLine
import j3.threads.J3Thread
import j3.threads.SelectionRef
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.visibleItems
import j3.ui.chat.startsTurn
import j3.ui.right.relativeInFolder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.IOException
import java.util.UUID

internal const val TOOL_EDITOR_CONTEXT = "editor_context"
internal const val TOOL_SHOW_LOCATION = "show_location"
internal val editorToolNames = setOf(TOOL_EDITOR_CONTEXT, TOOL_SHOW_LOCATION)
private val revisionPattern = Regex("[0-9a-f]{64}")
private const val MAX_SELECTIONS = 16
private const val MAX_FILE_BYTES = 1_048_576
private val locationArgs = setOf("path", "view", "start_line", "end_line", "expected_revision")

internal fun validCodePath(path: String): Boolean =
  path.length in 1..1024 && path.none { it.isISOControl() || it == '\\' || it == ':' } &&
  namesOf(path)?.none { it.equals(".git", true) } == true &&
  safeLine(maskBearer(withoutSecrets(path, emptyList()))) == path

/** Read only references sent with this turn. Neither the active editor nor the file supplies selection text. */
private fun editorContext(thread: J3Thread, items: List<TranscriptItem>, mask: (String) -> String): JsonObject {
  val from = items.indexOfLast(::startsTurn)
  val turn = if (from < 0) emptyList() else items.subList(from, items.size)
  val shared = turn.filterIsInstance<TranscriptItem.UserMessage>().flatMap { it.selections }
    .asReversed().distinctBy { Triple(it.path, it.startLine, it.endLine) }
  val root = jdkFileSystem().getPath(thread.workDir)
  var shown = 0
  return buildJsonObject {
    put("authority", "context_only")
    putJsonArray("selections") {
      for (ref in shared.take(MAX_SELECTIONS)) {
        if (!validCodePath(ref.path) || mask(ref.path) != ref.path || ref.startLine < 1 || ref.endLine < ref.startLine) continue
        val revision = ref.revision?.takeIf(revisionPattern::matches)
        val disk = revision?.let { artifactStamp(root, root.fileSystem.getPath(ref.path))?.revision }
        addJsonObject {
          put("path", ref.path)
          put("start_line", ref.startLine)
          put("end_line", ref.endLine)
          put("revision", revision)
          put("unsaved", ref.unsaved)
          put("stale", revision?.let { disk != it })
        }
        shown++
      }
    }
    put("partial", shown < shared.size)
  }
}

private data class Destination(val revision: String, val edit: TranscriptItem.ToolCall?)

/** Verify the saved source and its range without following links. Do not return source text to the caller. */
private fun destination(
  thread: J3Thread, items: List<TranscriptItem>, ref: SelectionRef, view: String, expected: String?,
): Destination? {
  if (!validCodePath(ref.path) || ref.startLine < 1 || ref.endLine < ref.startLine) return null
  if (view == "diagram" && !ref.path.endsWith(".mmd", ignoreCase = true)) return null
  if (view !in setOf("source", "diff", "diagram")) return null
  try {
    val root = jdkFileSystem().getPath(thread.workDir)
    val file = root.resolve(ref.path)
    val stamp = artifactStamp(root, file) ?: return null
    if (expected != null && expected != stamp.revision || stamp.size !in 0L..MAX_FILE_BYTES.toLong()) return null
    val bytes = readInside(root, ref.path, timeoutMs = 5_000, strict = true, rootIsReal = true) {
      firstBytes(it, stamp.size.toInt() + 1)
    }
    if (bytes.size.toLong() != stamp.size || artifactStamp(root, file) != stamp) return null
    val text = bytes.decodeToString(throwOnInvalidSequence = true)
    if ('\u0000' in text || text.lineSequence().take(ref.endLine).count() < ref.endLine) return null
    val edit = if (view == "diff") {
      val last = items.filterIsInstance<TranscriptItem.ToolCall>().lastOrNull { call ->
        call.status == ToolStatus.DONE && call.diff?.let { relativeInFolder(it.path, thread.workDir) } == ref.path
      } ?: return null
      if (last.diff?.after != text || last.diff.tooLarge) return null
      last
    }
    else null
    return Destination(stamp.revision, edit)
  }
  catch (e: Exception) {
    rethrowControlFlowException(e)
    return null
  }
}

internal fun editorCall(
  store: ThreadStore, thread: J3Thread, name: String, args: JsonObject, mask: (String) -> String, current: () -> Boolean,
): JsonObject {
  fun invalid() = toolResult("Supply a checkout-relative path and a valid source range, diff or diagram.", true)
  fun denied() = toolResult("The location is unavailable or changed. Check the file and its revision.", true)
  fun string(key: String) = (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
  fun line(key: String) = (args[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
  if (thread.archivedAt != null || !current()) return denied()
  val items = visibleItems(store.peekTranscriptOrNull(thread.id) ?: return denied())
  if (name == TOOL_EDITOR_CONTEXT) {
    if (args.isNotEmpty()) return invalid()
    val result = editorContext(thread, items, mask)
    return if (current()) toolResult(result.toString(), false) else denied()
  }
  if (name != TOOL_SHOW_LOCATION || args.keys.any { it !in locationArgs }) return invalid()
  val path = string("path") ?: return invalid()
  if (!validCodePath(path) || mask(path) != path) return invalid()
  val view = if ("view" in args) string("view") ?: return invalid() else "source"
  if (view != "source" && ("start_line" in args || "end_line" in args)) return invalid()
  val start = if (view == "source") line("start_line") ?: return invalid() else 1
  val end = if ("end_line" in args) line("end_line") ?: return invalid() else start
  val expected = string("expected_revision")
  if ("expected_revision" in args && (expected == null || !revisionPattern.matches(expected))) return invalid()
  val ref = SelectionRef(path, start, end)
  val target = destination(thread, items, ref, view, expected) ?: return denied()
  val caption = when {
    view != "source" -> path
    start == end -> "$path · $start"
    else -> "$path · $start–$end"
  }
  val notice = TranscriptItem.Notice("location-${UUID.randomUUID()}", caption, false, location = ref,
                                     locationRevision = target.revision, locationView = view, locationDiffKey = target.edit?.key)
  if (!current()) return denied()
  try {
    if (!store.appendFlushed(thread.id, notice)) return denied()
  }
  catch (_: IOException) {
    return denied()
  }
  return toolResult("Offered the location in chat. The user can open it.", false)
}

private fun checkedLocation(store: ThreadStore, threadId: String, notice: TranscriptItem.Notice): Destination? {
  val ref = notice.location ?: return null
  val revision = notice.locationRevision ?: return null
  val thread = store.get(threadId) ?: return null
  if (thread.archivedAt != null || hiddenByRemoval(thread.projectPath, RemovedProjects().list().toSet())) return null
  val items = visibleItems(store.peekTranscriptOrNull(threadId) ?: return null)
  if (notice !in items) return null
  val target = destination(thread, items, ref, notice.locationView, revision) ?: return null
  if (target.edit?.key != notice.locationDiffKey) return null
  val now = store.get(threadId) ?: return null
  if (now.workDir != thread.workDir || now.projectPath != thread.projectPath || now.archivedAt != null) return null
  if (notice !in visibleItems(store.peekTranscriptOrNull(threadId) ?: return null)) return null
  return target
}

internal fun shownLocation(store: ThreadStore, threadId: String, notice: TranscriptItem.Notice): SelectionRef? =
  checkedLocation(store, threadId, notice)?.let { notice.location }

internal fun shownDiff(store: ThreadStore, threadId: String, notice: TranscriptItem.Notice): FileDiff? =
  checkedLocation(store, threadId, notice)?.edit?.diff
