package j3.code

/** A declaration for a test: [exported] by its first letter, the head made of its name. */
internal fun decl(
  name: String,
  kind: SymbolKind = SymbolKind.FUNCTION,
  owner: String? = null,
  line: Int = 1,
  start: Int = 0,
  scope: IntRange? = null,
  type: String? = null,
): Decl = Decl(name, kind, owner, start, line, scope, name.first().isUpperCase(), "head of $name", type)

internal fun symbols(
  vararg decls: Decl,
  lang: Lang = Lang.GO,
  unit: String? = null,
  uses: List<Use> = emptyList(),
  imports: List<Import> = emptyList(),
  broken: Boolean = false,
): FileSymbols = FileSymbols(lang, unit, decls.toList(), uses, imports, broken)

internal fun entry(relative: String, symbols: FileSymbols, stamp: FileStamp = FileStamp(1, 1, null)): FileEntry =
  FileEntry(relative, stamp, symbols)

internal fun index(root: String, vararg files: Pair<String, FileSymbols>): RepoIndex =
  RepoIndex(root, files.associate { it.first to entry(it.first, it.second) }, false)

/** A root held in memory: path to text. Nothing of the disk is read. */
internal class MapReader(private val files: Map<String, String>) : RootReader {
  override fun read(relative: String): String? = files[relative]

  override fun list(folder: String): List<String> {
    val prefix = if (folder.isEmpty()) "" else "$folder/"
    return files.keys.filter { it.startsWith(prefix) }.map { it.substring(prefix.length).substringBefore('/') }.distinct().sorted()
  }

  override fun find(fileName: String): List<String> =
    files.keys.filter { it.substringAfterLast('/') == fileName && !vendoredPath(it) }.sorted()
}

/** The index of an in-memory root: every file that [skipReason] lets through is parsed, vendored folders stay for the reader. */
internal fun indexOfTexts(root: String, files: Map<String, String>, parserOf: (String) -> LanguageParser?): RepoIndex {
  val entries = LinkedHashMap<String, FileEntry>()
  for ((path, text) in files.toSortedMap()) {
    if (skipReason(path, text.toByteArray().size.toLong(), false, text, IndexLimits()) != null) continue
    val parser = parserOf(path) ?: continue
    entries[path] = FileEntry(path, FileStamp(text.length.toLong(), 1, null), parser.parse(text, path))
  }
  return RepoIndex(root, entries, false, MapReader(files), parserOf = parserOf)
}

/** The offset of [on] inside the first [at] of [text]: how a click is named in a table. */
internal fun offsetOf(text: String, at: String, on: String): Int {
  val place = text.indexOf(at)
  require(place >= 0) { "no '$at' in the text" }
  val inside = at.indexOf(on)
  require(inside >= 0) { "no '$on' in '$at'" }
  return place + inside
}

/** What a click should give: one place ([E], by the start of its declaring line), a list ([C]), outside ([O]) or nothing ([N]). */
internal sealed interface Want

/** [root] null is the root of the first view. */
internal data class E(val file: String, val head: String, val root: String? = null, val line: Int? = null) : Want
internal data class C(val count: Int, val first: String) : Want
internal data class O(val what: String) : Want
internal data object N : Want

/** A click in [file] on the name [on] inside the first [at] of its text. */
internal data class Click(val file: String, val at: String, val on: String, val want: Want)

internal fun verdict(found: Resolution, want: Want, home: String): String = when {
  found is Resolution.Exact && want is E ->
    if (found.target.relative == want.file && found.target.root == (want.root ?: home) && found.target.decl.head.startsWith(want.head) &&
        (want.line == null || want.line == found.target.decl.line)) "exact" else "wrong"
  found is Resolution.Candidates && want is C ->
    if (found.total == want.count && found.targets.first().relative == want.first) "list" else "wrong"
  found is Resolution.Outside && want is O -> if (found.what == want.what) "outside" else "wrong"
  found is Resolution.Nothing && want is N -> "nothing"
  else -> "wrong"
}

internal fun describe(found: Resolution): String = when (found) {
  is Resolution.Exact -> "Exact ${found.target.root} ${found.target.relative}:${found.target.decl.line} '${found.target.decl.head}'"
  is Resolution.Candidates -> "Candidates ${found.total}: " + found.targets.joinToString { "${it.relative}:${it.decl.line}" }
  else -> found.toString()
}

/** Runs a click table through [resolve], prints its line, and fails on any wrong row. */
internal fun runClicks(lang: String, views: List<IndexView>, rows: List<Click>, files: Map<String, String>, parser: LanguageParser, rules: CrossFile): Map<String, Int> {
  val counts = linkedMapOf("exact" to 0, "list" to 0, "outside" to 0, "nothing" to 0, "wrong" to 0)
  val wrong = ArrayList<String>()
  for (row in rows) {
    val text = files.getValue(row.file)
    val found = resolve(views, row.file, parser.parse(text, row.file), offsetOf(text, row.at, row.on), rules, IndexLimits())
    val verdict = verdict(found, row.want, views.first().root)
    counts[verdict] = counts.getValue(verdict) + 1
    if (verdict == "wrong") wrong += "${row.file} '${row.at}' on '${row.on}': wanted ${row.want}, found ${describe(found)}"
  }
  println("j3 nav clicks $lang: ${counts["exact"]} exact, ${counts["list"]} lists, ${counts["outside"]} outside, ${counts["nothing"]} nothing, ${counts["wrong"]} wrong of ${rows.size}")
  org.junit.jupiter.api.Assertions.assertEquals(emptyList<String>(), wrong)
  return counts
}
