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
