package j3.code.ui

import j3.code.IndexPhase
import j3.code.IndexStatus
import j3.code.NOT_FOUND_LINE
import j3.code.OutlineRow
import j3.code.Resolution
import j3.code.SymbolRow
import j3.code.Target
import j3.code.USAGES_BY_NAME_HEADING
import j3.code.UsageFile
import j3.code.UsageHit
import j3.code.UsageResult
import j3.code.candidateRow
import j3.code.capMark
import j3.code.capNoticeTitle
import j3.code.goneLine
import j3.code.hoverText
import j3.code.indexCounts
import j3.code.indexFooter
import j3.code.indexTitle
import j3.code.indexingLine
import j3.code.listFooter
import j3.code.listTitle
import j3.code.moreInFile
import j3.code.outlineFilter
import j3.code.outlineTitle
import j3.code.outsideLine
import j3.code.placeOf
import j3.code.stillIndexingLine
import j3.code.usagesCutLine
import j3.code.usagesEmptyLine
import j3.code.usagesHeader
import j3.code.usagesTitle
import j3.ui.ListKey
import j3.ui.listMove

/**
 * One row of a list popup as the boards draw it: the [kind] word in its narrow column, the [text] in the code font,
 * what stands [middle] (a repository's name; cut with dots when there is no room) and the [place] at the end.
 */
data class NavRow(val kind: String, val text: String, val middle: String, val place: String)

/** A list popup: its [title] above the rows and its [footer] under them; [none] is the one line that stands in place of the rows where there are none to show. */
data class NavList(val title: String, val rows: List<NavRow>, val footer: String, val none: List<Part> = emptyList())

/** A piece of a line: in the code font ([mono]), quieter ([dim]) or heavier ([bold]) than the words around it. */
data class Part(val text: String, val mono: Boolean = false, val dim: Boolean = false, val bold: Boolean = false)

/** How long a one-line answer stays at the caret (board `Definition`, 3). */
const val ANSWER_SHOWN_MILLIS: Int = 4_000

/** How many usages of a file are shown before `N more in this file` (board `Usages`). */
const val USAGE_ROWS_PER_FILE: Int = 2

/** A file with at most this many usages shows them all (ruling of 2026-12-01: the board's file of 4 has no `more` line, its file of 8 has). */
const val USAGE_ROWS_ALL: Int = 4

const val LIST_KEYS_OPEN: String = "↑↓ to move · ⏎ to open"
const val STRUCTURE_KEYS: String = "type to filter · ⏎ to go"
const val ADD_TO_MESSAGE: String = "Add to message"
const val ADD_TO_MESSAGE_TIP: String = "Add the list to the message"
const val VENDORED_MARK: String = "vendored"
const val SYMBOLS_HEADING: String = "Symbols"
private const val TYPED_MAX = 100

/** The list a click with several answers opens (board `Definition`, 2): the title says why it is a list, the footer the keys and, for names found by name alone, that too. */
fun candidatesList(found: Resolution.Candidates, ownRoot: String?): NavList {
  val rows = found.targets.map { target ->
    val row = candidateRow(target, ownRoot)
    NavRow(row.kind, row.head, listOfNotNull(row.repository, if (row.vendored) VENDORED_MARK else null).joinToString(" · "), row.place)
  }
  val why = listFooter(found)
  return NavList(listTitle(found), rows, if (why == null) LIST_KEYS_OPEN else "$LIST_KEYS_OPEN · $why")
}

/** A symbol as a row of the palette's section (board `Structure`, 2). */
fun symbolNavRow(row: SymbolRow): NavRow {
  return NavRow(row.kind, row.name, row.repository, row.place)
}

/** The rows of a file's structure as the popup draws them: a member two blanks in under its type, the line at the end. */
fun structureRows(rows: List<OutlineRow>): List<NavRow> {
  return rows.map { NavRow(it.label, "  ".repeat(it.depth.coerceIn(0, 8)) + it.text.ifEmpty { it.name }, "", it.line.toString()) }
}

/** The structure popup as it stands: all [rows] of the file, what was [typed] to filter them, and which of the rows [shown] is picked (-1 when none is shown). */
data class StructureState(val rows: List<OutlineRow>, val typed: String = "", val selected: Int = 0) {
  val shown: List<OutlineRow> get() = outlineFilter(rows, typed)
}

/** The popup when it opens: on the row of the [line] the caret is in or the last one before it, else the first. */
fun structureOpened(rows: List<OutlineRow>, line: Int? = null): StructureState {
  var at = if (rows.isEmpty()) -1 else 0
  if (line != null) {
    var best = -1
    for ((index, row) in rows.withIndex()) if (row.line <= line && (best < 0 || row.line >= rows[best].line)) best = index
    if (best >= 0) at = best
  }
  return StructureState(rows, "", at)
}

private fun fitsItself(row: OutlineRow, typed: String): Boolean {
  val wanted = typed.trim()
  return wanted.isEmpty() || row.text.contains(wanted, ignoreCase = true) || row.name.contains(wanted, ignoreCase = true)
}

private fun refiltered(state: StructureState, typed: String): StructureState {
  val shown = outlineFilter(state.rows, typed)
  // The first row that fits by itself: a type kept above its member only shows where the member is.
  val first = shown.indexOfFirst { fitsItself(it, typed) }
  return StructureState(state.rows, typed, if (shown.isEmpty()) -1 else maxOf(0, first))
}

/** After a character was typed: the rows are filtered anew and the first that fits is picked. A control character and a hundred-and-first one change nothing. */
fun structureTyped(state: StructureState, typed: Char): StructureState {
  if (typed.isISOControl() || state.typed.length >= TYPED_MAX || (state.typed.isEmpty() && typed.isWhitespace())) return state
  return refiltered(state, state.typed + typed)
}

/** After backspace: one character less; nothing typed, nothing changes. */
fun structureErased(state: StructureState): StructureState {
  if (state.typed.isEmpty()) return state
  return refiltered(state, state.typed.dropLast(1))
}

/** After an arrow, Home or End: the picked row moves among those shown and stops at the ends. */
fun structureMoved(state: StructureState, key: ListKey): StructureState {
  return state.copy(selected = listMove(state.selected, state.shown.size, key))
}

/** The row Enter goes to, or null when none is shown. */
fun structurePicked(state: StructureState): OutlineRow? {
  return state.shown.getOrNull(state.selected)
}

/** The one row of a structure popup whose filter fits nothing: the words, quieter, and what was typed in the code font (as the `$` menu's `No skill named …`). */
fun structureNoMatch(typed: String): List<Part> {
  return listOf(Part("Nothing in this file matches ", dim = true), Part("\"$typed\"", mono = true))
}

/** The structure popup as it is drawn (board `Structure`, 1). What was typed is said in the footer in place of the hint to type. */
fun structureList(fileName: String, state: StructureState): NavList {
  val footer = if (state.typed.isEmpty()) STRUCTURE_KEYS else "filter: ${state.typed} · ⏎ to go"
  val shown = state.shown
  return NavList(outlineTitle(fileName), structureRows(shown), footer, if (shown.isEmpty() && state.typed.isNotEmpty()) structureNoMatch(state.typed) else emptyList())
}

/** `fmt` in the code font, then ` is defined outside the project`. */
fun outsideParts(what: String): List<Part> {
  return listOf(Part(what, mono = true), Part(outsideLine(what).removePrefix(what)))
}

/** `lookup` and `store.go` in the code font around ` is no longer in `. */
fun goneParts(target: Target): List<Part> {
  val name = target.decl.name
  val file = target.relative.substringAfterLast('/')
  return listOf(Part(name, mono = true), Part(goneLine(target).removePrefix(name).removeSuffix(file)), Part(file, mono = true))
}

/** `Still indexing · 62%`. */
fun stillIndexingParts(done: Int, total: Int): List<Part> {
  return listOf(Part(stillIndexingLine(done, total)))
}

/** `Not found in this project`. */
fun notFoundParts(): List<Part> {
  return listOf(Part(NOT_FOUND_LINE))
}

/** The hover line (board `Structure`, 3): the declaration's line in the code font, then ` · store/store.go:63`, quieter. */
fun hoverParts(target: Target, ownRoot: String? = null): List<Part> {
  val whole = hoverText(target, ownRoot)
  // The place is the end of the line and is known by itself: a dot in the declaration or in the path cuts nothing.
  val place = placeOf(target)
  val repository = if (ownRoot != null && ownRoot != target.root) target.root.trimEnd('/').substringAfterLast('/') + " › " else ""
  val tail = " · $repository$place"
  return if (!whole.endsWith(tail)) listOf(Part(whole, mono = true)) else listOf(Part(whole.removeSuffix(tail), mono = true), Part(tail, dim = true))
}

/** What the status bar shows of a root's index: the [text], how far the reading is ([percent]; null when no bar is drawn), and whether it is a warning ([warn]). */
data class IndexBar(val text: String, val percent: Int?, val warn: Boolean)

/** The status bar's part (board `IndexStatus`, 1 and 3): the count and a bar while a root is read for the first time, the quiet mark once it stopped at the cap, else nothing. */
fun indexBar(status: IndexStatus): IndexBar? {
  val reading = indexingLine(status)
  if (reading != null) {
    val percent = if (status.total <= 0) 0 else ((minOf(status.done, status.total).toLong() * 100 + status.total / 2) / status.total).toInt().coerceIn(0, 100)
    return IndexBar(reading, percent, false)
  }
  return capMark(status)?.let { IndexBar(it, null, true) }
}

/** What the bar is called for a reader of the screen: `Indexing, 62 percent`. */
fun indexBarSaid(percent: Int): String {
  return "Indexing, $percent percent"
}

/** The three lines of the hover on the breadcrumb once a root is indexed (board `IndexStatus`, 2); null while there is no index. */
fun indexHoverLines(status: IndexStatus): List<String>? {
  if (status.phase == IndexPhase.NONE || (status.phase == IndexPhase.INDEXING && status.first)) return null
  return listOf(indexTitle(status), indexCounts(status), indexFooter(status))
}

/** The notice's first line with the root's name in the code font: `Only the first 50,000 files of `, `monorepo`, ` are indexed for navigation`. */
fun capNoticeParts(status: IndexStatus): List<Part> {
  val whole = capNoticeTitle(status)
  val name = status.root.trimEnd('/').substringAfterLast('/')
  val tail = " are indexed for navigation"
  if (name.isEmpty() || !whole.endsWith(name + tail)) return listOf(Part(whole))
  return listOf(Part(whole.substring(0, whole.length - name.length - tail.length)), Part(name, mono = true), Part(tail))
}

/** The head of the usages tab: `Usages of ` and the name in the code font, both heavy. */
fun usagesTitleParts(result: UsageResult): List<Part> {
  val whole = usagesTitle(result)
  val lead = "Usages of "
  return listOf(Part(lead, bold = true), Part(whole.removePrefix(lead), mono = true, bold = true))
}

/** What stands in place of an empty list, the name in the code font and as loud as text. */
fun usagesEmptyParts(result: UsageResult): List<Part> {
  val whole = usagesEmptyLine(result)
  // The name stands where the sentence without it parts: a name that is a word of the sentence is still the name.
  val bare = usagesEmptyLine(result.copy(name = ""))
  var at = 0
  while (at < bare.length && at < whole.length && bare[at] == whole[at]) at++
  if (result.name.isEmpty() || !whole.startsWith(result.name, at)) return listOf(Part(whole, dim = true))
  return listOf(Part(whole.substring(0, at), dim = true), Part(result.name, mono = true), Part(whole.substring(at + result.name.length), dim = true))
}

/** A file of the usages list: its root, its path and whether its usages are certain or by name. */
data class UsageFileKey(val root: String, val relative: String, val certain: Boolean)

/** A row of the usages list (board `Usages`). */
sealed interface UsageRow {
  /** A file's own row: its [label] (the repository's name before the path when it is another root) and how many usages it has. */
  data class File(val key: UsageFileKey, val label: String, val count: Int) : UsageRow

  /** One usage: its line, the text, the name marked in it. */
  data class Hit(val hit: UsageHit) : UsageRow

  /** `6 more in this file`. [opens] says a click shows them; else they lie beyond what one search shows. */
  data class More(val key: UsageFileKey, val text: String, val opens: Boolean) : UsageRow

  /** The heading above the usages found by name. */
  data object ByName : UsageRow
}

private fun keyOf(file: UsageFile): UsageFileKey = UsageFileKey(file.root, file.relative, file.certain)

/**
 * The rows of the usages list: each file with all its usages when it has at most [allUpTo], else its first [perFile]
 * and `N more in this file`; the files with
 * certain usages first, then the heading and the files with usages by name. A file among [open] shows all it has.
 * A file of another root than [ownRoot] has its repository's name before its path.
 */
fun usageRows(result: UsageResult, ownRoot: String?, open: Set<UsageFileKey> = emptySet(), perFile: Int = USAGE_ROWS_PER_FILE, allUpTo: Int = USAGE_ROWS_ALL): List<UsageRow> {
  val out = ArrayList<UsageRow>()
  var headed = false
  for (file in result.groups.filter { it.certain } + result.groups.filter { !it.certain }) {
    if (!file.certain && !headed) {
      out += UsageRow.ByName
      headed = true
    }
    val key = keyOf(file)
    val repository = if (ownRoot != null && ownRoot != file.root) file.root.trimEnd('/').substringAfterLast('/') + " › " else ""
    out += UsageRow.File(key, repository + file.relative, file.count)
    val all = key in open || file.hits.size <= maxOf(1, perFile) || file.count <= allUpTo
    val shown = if (all) file.hits.size else maxOf(1, perFile)
    for (hit in file.hits.take(shown)) out += UsageRow.Hit(hit)
    moreInFile(file, shown)?.let { out += UsageRow.More(key, it, opens = shown < file.hits.size) }
  }
  return out
}

/** Whether the keys stop at a row: a usage, and a line that opens more. */
fun usageRowTaken(row: UsageRow): Boolean {
  return row is UsageRow.Hit || (row is UsageRow.More && row.opens)
}

/** The row the keys are on after [key] from [selected] (-1 for none): only rows the keys stop at, stopping at the ends; -1 when there is none. */
fun usageMoved(rows: List<UsageRow>, selected: Int, key: ListKey): Int {
  val stops = rows.indices.filter { usageRowTaken(rows[it]) }
  if (stops.isEmpty()) return -1
  val at = stops.indexOf(selected)
  return when (key) {
    ListKey.HOME -> stops.first()
    ListKey.END -> stops.last()
    ListKey.UP -> if (at < 0) stops.lastOrNull { it < selected } ?: stops.first() else stops[maxOf(0, at - 1)]
    ListKey.DOWN -> if (at < 0) stops.firstOrNull { it > selected } ?: stops.last() else stops[minOf(stops.size - 1, at + 1)]
  }
}

/** The files open after a click or Enter on [row]: a line that opens more opens its file; anything else leaves them. */
fun usageOpened(open: Set<UsageFileKey>, row: UsageRow?): Set<UsageFileKey> {
  return if (row is UsageRow.More && row.opens) open + row.key else open
}

/** The counts beside the title; nothing when there is no usage. */
fun usagesCounts(result: UsageResult): String {
  return if (result.total == 0) "" else usagesHeader(result)
}

/**
 * The list as `Add to message` puts it into the composer, for the user to send or not: the title and the counts,
 * then each usage shown as `path:line  text`, the ones by name under their heading, and the cut line when there is one.
 */
fun usagesMessage(result: UsageResult, ownRoot: String?): String {
  val out = StringBuilder()
  out.append(usagesTitle(result))
  if (result.total > 0) out.append(" (").append(usagesHeader(result)).append(')')
  out.append('\n')
  if (result.total == 0) return out.append(usagesEmptyLine(result)).append('\n').toString()
  var headed = false
  for (file in result.groups.filter { it.certain } + result.groups.filter { !it.certain }) {
    if (!file.certain && !headed) {
      out.append(USAGES_BY_NAME_HEADING).append('\n')
      headed = true
    }
    val repository = if (ownRoot != null && ownRoot != file.root) file.root.trimEnd('/').substringAfterLast('/') + " › " else ""
    for (hit in file.hits) out.append(repository).append(hit.relative).append(':').append(hit.line).append("  ").append(hit.text).append('\n')
  }
  usagesCutLine(result)?.let { out.append(it).append('\n') }
  return out.toString()
}
