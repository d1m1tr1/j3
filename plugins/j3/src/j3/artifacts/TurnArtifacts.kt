package j3.artifacts

import j3.threads.CallEnd
import j3.threads.SUBAGENT_TOOLS
import j3.threads.TranscriptItem
import j3.threads.TurnArtifactFile
import j3.threads.TurnArtifactRecord
import j3.threads.callEnd
import j3.threads.isHtmlPath
import j3.threads.isLaunchReceipt
import j3.threads.isMarkdownPath

/** Max changed document/picture files recorded for a single turn before emitting an overflow summary line. */
const val TURN_ARTIFACTS_MAX = 200

private val DOC_END = Regex("\\.(?:md|markdown|html?)$", RegexOption.IGNORE_CASE)
private val PIC_END = Regex("\\.(?:png|jpe?g|gif|webp|svg)$", RegexOption.IGNORE_CASE)
private val IGNORED_SEGMENTS = setOf(
  ".git", "node_modules", "build", "dist", "out", "target", ".gradle", ".idea", "__pycache__", ".cache",
)

/** Returns `"document"`, `"picture"`, or null for a path by its extension. */
fun isArtifactDocumentOrPicture(path: String): String? = when {
  isMarkdownPath(path) || isHtmlPath(path) -> "document"
  PIC_END.containsMatchIn(path) -> "picture"
  else -> null
}

/** True when any directory segment of [relativePath] is a common ignored/build directory. */
fun isIgnoredBuildPath(relativePath: String): Boolean {
  val parts = relativePath.trim('/').split('/')
  return parts.dropLast(1).any { it in IGNORED_SEGMENTS }
}

/**
 * Build the stored [TurnArtifactRecord] for [turn] from paths that changed between the start and end of the turn.
 * Excludes ignored/build paths and files that only another thread edited ([otherThreadsEditedPaths]).
 * Marks rows as `changedDuringTurn` when [concurrentChange] is true.
 * When more than [TURN_ARTIFACTS_MAX] document/picture files changed, lists none and stores [TurnArtifactRecord.overflowCount].
 */
fun captureTurnArtifacts(
  turn: Int,
  changedPaths: Collection<String>,
  otherThreadsEditedPaths: Set<String>,
  concurrentChange: Boolean,
  workDir: String,
): TurnArtifactRecord? {
  if (turn <= 0) return null
  val otherNormalized = otherThreadsEditedPaths.mapNotNullTo(HashSet()) { insideFolder(it, workDir) }
  val found = LinkedHashMap<String, TurnArtifactFile>()
  for (raw in changedPaths) {
    val rel = insideFolder(raw, workDir) ?: continue
    if (isIgnoredBuildPath(rel)) continue
    val kind = isArtifactDocumentOrPicture(rel) ?: continue
    if (rel in otherNormalized) continue
    found.putIfAbsent(rel, TurnArtifactFile(rel, kind, changedDuringTurn = concurrentChange))
  }
  if (found.isEmpty()) return null
  if (found.size > TURN_ARTIFACTS_MAX) {
    return TurnArtifactRecord(turn = turn, files = emptyList(), overflowCount = found.size)
  }
  return TurnArtifactRecord(turn = turn, files = found.values.toList())
}

private fun docWord(word: String): Boolean =
  word.length in 4..1000 && word.all { it.isLetterOrDigit() || it == '_' || it == '.' || it == '/' || it == '-' }

internal fun pathWordsMatching(text: String, end: Regex): Sequence<String> =
  text.splitToSequence(' ', '\n', '\t', '\r', '(', ')', '[', ']', '<', '>', '"', '\'', '`', ',', ';')
    .map { it.trimEnd('.', ':', '!', '?', '*') }
    .filter { docWord(it) && end.containsMatchIn(it) }

private fun finishedSubagentOutput(item: TranscriptItem, answered: Map<String, TranscriptItem.Permission>): String? {
  if (item !is TranscriptItem.ToolCall || item.toolName !in SUBAGENT_TOOLS) return null
  if (item.interrupted || item.answered != true) return null
  if (callEnd(item, answered[item.key]) != CallEnd.DONE) return null
  val output = item.output?.takeIf { it.isNotBlank() && !isLaunchReceipt(it) } ?: return null
  return output
}

/**
 * Documents (Markdown/HTML) named in agent messages or finished subagent final answers inside [folder].
 * A named path counts only when it lies inside [folder] and [exists] returns true.
 */
fun namedDocumentsOf(
  items: List<TranscriptItem>,
  folder: String,
  exists: (String) -> Boolean = { true },
): List<FileFacts> {
  val answered = HashMap<String, TranscriptItem.Permission>()
  for (item in items) if (item is TranscriptItem.Permission && item.resolved) answered[item.toolCallKey] = item
  val latest = LinkedHashMap<String, FileFacts>()
  var turn = 0
  for (item in items) {
    if (j3.ui.chat.startsTurn(item)) turn++
    val (text, fromSubagent) = when {
      item is TranscriptItem.AgentMessage -> item.text to false
      else -> (finishedSubagentOutput(item, answered) ?: continue) to true
    }
    for (word in pathWordsMatching(text, DOC_END)) {
      val inside = insideFolder(word, folder) ?: continue
      if (!exists(inside)) continue
      val existing = latest[inside]
      if (existing != null) latest[inside] = existing.copy(turn = turn, subagent = existing.subagent || fromSubagent)
      else if (latest.size < PICTURES_MAX) latest[inside] = FileFacts(inside, "", turn, subagent = fromSubagent)
    }
  }
  return latest.values.toList()
}

internal fun subagentPicturesOf(
  items: List<TranscriptItem>,
  folder: String,
  exists: (String) -> Boolean,
): List<FileFacts> {
  val answered = HashMap<String, TranscriptItem.Permission>()
  for (item in items) if (item is TranscriptItem.Permission && item.resolved) answered[item.toolCallKey] = item
  val latest = LinkedHashMap<String, FileFacts>()
  var turn = 0
  for (item in items) {
    if (j3.ui.chat.startsTurn(item)) turn++
    val output = finishedSubagentOutput(item, answered) ?: continue
    for (word in pathWordsMatching(output, PIC_END)) {
      val inside = insideFolder(word, folder) ?: continue
      if (!exists(inside)) continue
      if (inside in latest || latest.size < PICTURES_MAX) latest[inside] = FileFacts(inside, "", turn, subagent = true)
    }
  }
  return latest.values.toList()
}
