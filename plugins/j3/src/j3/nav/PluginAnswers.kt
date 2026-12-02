package j3.nav

import j3.code.CodeRoot
import j3.code.Decl
import j3.code.Resolution
import j3.code.SymbolKind
import j3.code.Target
import j3.code.rootOf
import j3.code.ui.notFoundParts
import j3.code.ui.outsideParts
import j3.code.viewsFor

/**
 * One declaration a plugin found for a click: the whole [path] of its file, its [line] counted from 1, the offset
 * [start] of its name, the declaring line [head], and [container], the name of what holds it as the language says
 * it (`java.io.PrintStream`), when known.
 */
data class PluginFound(
  val path: String, val line: Int, val name: String, val kind: SymbolKind, val owner: String?, val start: Int, val head: String, val container: String?,
)

/** As many places as a list shows, as for j3's own index. */
private const val LISTED = 50

/**
 * The answer to a click from what a plugin found, in the same shapes as j3's own index gives: one place in the
 * roots the clicked file's root [own] resolves into opens; several are the counted list; places outside every
 * root are said in one line (`java.io.PrintStream is defined outside the project`); none is `Not found`. A place
 * in a root that [own] does not resolve into (a worktree's main checkout, another thread's worktree) is left out.
 */
fun pluginAnswer(name: String, found: List<PluginFound>, own: CodeRoot, roots: List<CodeRoot>): NavAnswer {
  val seen = viewsFor(own, roots).mapTo(HashSet()) { it.root }
  val inside = ArrayList<Target>()
  val outside = ArrayList<PluginFound>()
  for (place in found) {
    val root = rootOf(place.path, roots)
    if (root == null) {
      outside += place
      continue
    }
    if (root.root !in seen) continue
    val relative = place.path.removePrefix(root.root.trimEnd('/') + "/")
    inside += Target(root.root, relative, Decl(place.name, place.kind, place.owner, place.start, place.line, null, true, place.head.trim().take(200)))
  }
  return when {
    inside.size == 1 -> NavAnswer.Open(inside.single())
    inside.size > 1 -> NavAnswer.Choose(Resolution.Candidates(name, inside.take(LISTED), inside.size), own.root)
    outside.isNotEmpty() -> NavAnswer.Say(outsideParts(outside.first().let { it.container ?: it.name }))
    else -> NavAnswer.Say(notFoundParts())
  }
}

/**
 * The line, counted from 1, on which [target] stands in [text], the text its tab holds now: its own line when that
 * still reads the same or still holds the name, else the nearest line that reads the same; null when there is none.
 */
fun pluginDeclLine(target: Target, text: String): Int? {
  val lines = text.lines()
  val head = target.decl.head.trim()
  val own = lines.getOrNull(target.decl.line - 1)
  if (own != null && own.trim() == head) return target.decl.line
  val same = lines.indices.filter { lines[it].trim() == head }.minByOrNull { kotlin.math.abs(it + 1 - target.decl.line) }
  if (same != null) return same + 1
  val word = Regex("(?<![\\w$])" + Regex.escape(target.decl.name) + "(?![\\w$])")
  return if (own != null && word.containsMatchIn(own)) target.decl.line else null
}

/** What the bottom bar says while the platform reads the sources of [lang] for the first time: `Reading Java sources · 38%`, never 100. */
fun readingLine(lang: j3.code.Lang, percent: Int?): String =
  "Reading ${j3.code.langName(lang)} sources" + (percent?.let { " · ${it.coerceIn(0, 99)}%" } ?: "")

/** What the bottom bar says in front of a Java or Kotlin file when no JDK was found on the machine (board `IndexStatus`, 5). */
const val NO_JDK_LINE = "Java: no JDK found · names of the JDK do not resolve"

/** The usage at [start] of [text], [length] characters long, as j3's own usages show one: its line, column and the trimmed text of its line. */
fun pluginHit(root: String, relative: String, text: String, start: Int, length: Int): j3.code.UsageHit {
  var line = 1
  var lineStart = 0
  for (i in 0 until minOf(start, text.length)) if (text[i] == '\n') { line++; lineStart = i + 1 }
  var first = lineStart
  while (first < start && (text[first] == ' ' || text[first] == '\t')) first++
  var end = start + length
  while (end < text.length && text[end] != '\n' && text[end] != '\r') end++
  var last = end
  while (last > start + length && (text[last - 1] == ' ' || text[last - 1] == '\t')) last--
  if (last - first > j3.code.USAGE_TEXT_MAX) {
    first = maxOf(first, start - 80)
    last = minOf(last, maxOf(first + j3.code.USAGE_TEXT_MAX, start + length))
  }
  return j3.code.UsageHit(root, relative, line, start - lineStart + 1, text.substring(first, last), true, (start - first) until (start - first + length))
}

/**
 * The usages a plugin found of [name] ([owner] is the type it belongs to), as j3's own usages are shown: one group
 * per file, the files in the order of the roots [own] resolves into (its own first) and then of their paths, the usages of a file in its order. All are
 * certain: the plugin resolved each. Usages in a root that [own] does not resolve into are left out. More than
 * [j3.code.USAGES_SHOWN] are cut.
 */
fun pluginUsages(name: String, owner: String?, hits: List<j3.code.UsageHit>, own: CodeRoot, roots: List<CodeRoot>): j3.code.UsageResult {
  // Only the roots the searched root resolves into, its own first: never a worktree's main checkout or another thread's worktree.
  val views = viewsFor(own, roots)
  val order = views.withIndex().associate { it.value.root to it.index }
  val seen = order.keys
  val kept = hits.filter { it.root in seen }
  val files = kept.groupBy { it.root to it.relative }.entries.sortedWith(compareBy({ order[it.key.first] ?: Int.MAX_VALUE }, { it.key.second }))
  var left = j3.code.USAGES_SHOWN
  val groups = ArrayList<j3.code.UsageFile>()
  for ((key, inFile) in files) {
    if (left <= 0) break
    val sorted = inFile.sortedWith(compareBy({ it.line }, { it.column }))
    val shown = sorted.take(left)
    left -= shown.size
    groups += j3.code.UsageFile(key.first, key.second, true, shown, sorted.size)
  }
  return j3.code.UsageResult(name, owner, groups, kept.size, 0, files.size, kept.size > j3.code.USAGES_SHOWN)
}
