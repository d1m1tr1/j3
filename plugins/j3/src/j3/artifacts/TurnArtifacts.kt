package j3.artifacts

import j3.projects.safeLine
import j3.talk.maskBearer
import j3.talk.maskSecrets
import j3.talk.withoutSecrets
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

/** Max total document/picture entries kept across all turns of a thread; oldest whole turns are dropped first. */
const val TURN_ARTIFACTS_THREAD_MAX = 1_000

private val DOC_END = Regex("\\.(?:md|markdown|html?)$", RegexOption.IGNORE_CASE)
private val PIC_END = Regex("\\.(?:png|jpe?g|gif|webp|svg)$", RegexOption.IGNORE_CASE)

/** Returns `"document"`, `"picture"`, or null for a path by its extension. */
fun isArtifactDocumentOrPicture(path: String): String? = when {
  isMarkdownPath(path) || isHtmlPath(path) -> "document"
  PIC_END.containsMatchIn(path) -> "picture"
  else -> null
}

/** True when [relativePath] contains any known secret or token pattern (never stored or listed). */
internal fun pathHasSecret(relativePath: String, mask: (String) -> String): Boolean =
  safeLine(maskSecrets(maskBearer(withoutSecrets(mask(relativePath), emptyList())))) != relativePath

/**
 * Drop whole oldest turns until the total number of stored files across [records] is at most [maxFiles].
 * Always keeps at least the newest record if it alone exceeds nothing (overflow records hold 0 files).
 */
fun boundTurnArtifacts(records: List<TurnArtifactRecord>, maxFiles: Int = TURN_ARTIFACTS_THREAD_MAX): List<TurnArtifactRecord> {
  var total = 0
  val kept = ArrayList<TurnArtifactRecord>()
  for (record in records.sortedBy { it.turn }.asReversed()) {
    val count = record.files.size
    if (kept.isNotEmpty() && total + count > maxFiles) break
    kept += record
    total += count
  }
  return kept.asReversed()
}

/**
 * Build the stored [TurnArtifactRecord] for [turn] from paths that changed between the start and end of the turn.
 * What git ignores is already absent from [changedPaths]; no hard-coded folder list is applied.
 * Paths containing known secrets are skipped so they are never stored or listed.
 * Excludes files attributable only to overlapping other threads ([otherThreadsEditedPaths]).
 * Every checkpoint-only row is marked `changedDuringTurn = true`, because snapshot diffs alone cannot prove who edited it.
 * When more than [TURN_ARTIFACTS_MAX] document/picture files changed, lists none and stores [TurnArtifactRecord.overflowCount].
 */
fun captureTurnArtifacts(
  turn: Int,
  changedPaths: Collection<String>,
  otherThreadsEditedPaths: Set<String>,
  workDir: String,
  mask: (String) -> String = { it },
): TurnArtifactRecord? {
  if (turn <= 0) return null
  val otherNormalized = otherThreadsEditedPaths.mapNotNullTo(HashSet()) { insideFolder(it, workDir) }
  val found = LinkedHashMap<String, TurnArtifactFile>()
  for (raw in changedPaths) {
    val rel = insideFolder(raw, workDir) ?: continue
    val kind = isArtifactDocumentOrPicture(rel) ?: continue
    if (rel in otherNormalized) continue
    if (pathHasSecret(rel, mask)) continue
    found.putIfAbsent(rel, TurnArtifactFile(rel, kind, changedDuringTurn = true))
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
  return item.output?.takeIf { it.isNotBlank() && !isLaunchReceipt(it) }
}

/**
 * Documents (Markdown/HTML) named in agent messages or finished subagent final answers inside [folder].
 * Collects up to [PICTURES_MAX] candidate paths first, then calls [exists] for the listed ones alone.
 */
fun namedDocumentsOf(
  items: List<TranscriptItem>,
  folder: String,
  exists: (String) -> Boolean = { true },
): List<FileFacts> {
  val answered = HashMap<String, TranscriptItem.Permission>()
  for (item in items) if (item is TranscriptItem.Permission && item.resolved) answered[item.toolCallKey] = item
  val candidates = LinkedHashMap<String, FileFacts>()
  var turn = 0
  for (item in items) {
    if (j3.ui.chat.startsTurn(item)) turn++
    val (text, fromSubagent) = when {
      item is TranscriptItem.AgentMessage -> item.text to false
      else -> (finishedSubagentOutput(item, answered) ?: continue) to true
    }
    for (word in pathWordsMatching(text, DOC_END)) {
      val inside = insideFolder(word, folder) ?: continue
      val existing = candidates[inside]
      if (existing != null) candidates[inside] = existing.copy(turn = turn, subagent = existing.subagent || fromSubagent)
      else if (candidates.size < PICTURES_MAX) candidates[inside] = FileFacts(inside, "", turn, subagent = fromSubagent)
    }
  }
  return candidates.values.filter { exists(it.path) }
}

/**
 * Pictures named in finished subagent final answers inside [folder].
 * Collects up to [PICTURES_MAX] candidate paths first, then calls [exists] for the listed ones alone.
 */
internal fun subagentPicturesOf(
  items: List<TranscriptItem>,
  folder: String,
  exists: (String) -> Boolean,
): List<FileFacts> {
  val answered = HashMap<String, TranscriptItem.Permission>()
  for (item in items) if (item is TranscriptItem.Permission && item.resolved) answered[item.toolCallKey] = item
  val candidates = LinkedHashMap<String, FileFacts>()
  var turn = 0
  for (item in items) {
    if (j3.ui.chat.startsTurn(item)) turn++
    val output = finishedSubagentOutput(item, answered) ?: continue
    for (word in pathWordsMatching(output, PIC_END)) {
      val inside = insideFolder(word, folder) ?: continue
      if (inside in candidates || candidates.size < PICTURES_MAX) candidates[inside] = FileFacts(inside, "", turn, subagent = true)
    }
  }
  return candidates.values.filter { exists(it.path) }
}
