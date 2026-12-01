package j3.nav

import j3.code.CodeRoot
import j3.code.RootIdentity
import j3.code.UsageHit

/** What a folder is to navigation at the moment a tab is to open in it. */
enum class RootNow { ATTACHED, DETACHED, MOVED }

/**
 * What the folder [root] is now: [RootNow.DETACHED] when it is none of [roots], [RootNow.MOVED] when it is but is
 * no longer the folder that was attached ([identity] is what was recorded then, null for nothing; [same] asks the
 * disk whether the folder is still that one), else [RootNow.ATTACHED]. Asks the disk through [same]: not for the UI thread.
 */
fun rootNow(root: String, roots: List<CodeRoot>, identity: RootIdentity?, same: (RootIdentity) -> Boolean): RootNow = when {
  roots.none { it.root == root } -> RootNow.DETACHED
  identity == null || !same(identity) -> RootNow.MOVED
  else -> RootNow.ATTACHED
}

/** The one line that says why nothing was opened in [root]; null when it may be opened in. */
fun openRefusal(now: RootNow, root: String): String? = when (now) {
  RootNow.ATTACHED -> null
  RootNow.MOVED -> j3.code.rootMovedLine(root)
  RootNow.DETACHED -> "${root.trimEnd('/').substringAfterLast('/').ifEmpty { root }} is no longer attached: nothing was opened"
}

/** What is said when a tab opened and the name is not in its text any more: `Save is no longer in store.go`. The tab is then at its top. */
fun noLongerIn(name: String, file: String): String = "$name is no longer in ${file.substringAfterLast('/')}"

/**
 * The line of [text], counted from 1, on which [hit] stands now: its own when the line there is still the one that
 * was shown, else the nearest line that reads the same; null when the text has no such line any more.
 */
fun lineOfHit(text: String, hit: UsageHit): Int? {
  val lines = text.lines()
  // What was shown of a long line is a piece of it: such a line is known by that piece.
  val wanted = hit.text.trim()
  fun same(line: String): Boolean = line.trim() == wanted || (wanted.length >= 40 && line.contains(wanted))
  if (lines.getOrNull(hit.line - 1)?.let(::same) == true) return hit.line
  return lines.indices.filter { same(lines[it]) }.minByOrNull { kotlin.math.abs(it + 1 - hit.line) }?.let { it + 1 }
}

/**
 * The row [row] of a file's structure as it is among [rows], the structure of the text the tab holds now: the row
 * of the same name, kind and depth, the nearest to the old line; null when the text declares it no longer.
 */
fun outlineRowAgain(rows: List<j3.code.OutlineRow>, row: j3.code.OutlineRow): j3.code.OutlineRow? =
  rows.filter { it.name == row.name && it.kind == row.kind && it.depth == row.depth }.minByOrNull { kotlin.math.abs(it.line - row.line) }
