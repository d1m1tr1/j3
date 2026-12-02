package j3.code

/** How many usages are shown; more are counted and said (board `Usages`). */
const val USAGES_SHOWN: Int = 500

/** How many uses of the name are looked at in one search; beyond that the result says it is [UsageResult.partial]. */
const val USAGES_EXAMINED: Int = 50_000

/** How many characters of a line a usage's row shows at most, around the name: what [usages] crops a row's text to. A caller that finds a row again crops the same way. */
const val USAGE_TEXT_MAX: Int = 200
private const val USAGE_TEXT_BEFORE = 80
private const val LINE_SEARCH = 5_000
private const val ALIAS_ROUNDS = 5
private const val ALIAS_NAMES = 200
private const val MEMBERS_KEPT = 64
private const val READS_KEPT = 2_000
private const val READ_CHARS_KEPT = 16_000_000

/**
 * One usage: where it is ([line] and [column] from 1, the column counted in the whole line), the line's [text]
 * without the blanks around it and cut to 200 characters around the name, and where in that text the name stands ([match]).
 * [certain] says a click on it goes to the declaration and nowhere else; else it is found by its name.
 */
data class UsageHit(val root: String, val relative: String, val line: Int, val column: Int, val text: String, val certain: Boolean, val match: IntRange)

/**
 * The usages in one file, all [certain] or all by name. [hits] are those shown, in the file's order; [count] is how
 * many the file has, which is more where the cut fell in it.
 */
data class UsageFile(val root: String, val relative: String, val certain: Boolean, val hits: List<UsageHit>, val count: Int)

/**
 * The usages of one declaration called [name] ([owner] is the type it belongs to). [groups] hold what is shown: the
 * files with certain usages first, then the files with usages by name, each in the order of the roots and of the
 * paths. [certain] and [byName] count all that were found, [files] the files they are in; [cut] says more were found
 * than are shown. [partial] says the name is used in more places than one search looks at, so the counts are of
 * what was looked at.
 */
data class UsageResult(
  val name: String,
  val owner: String?,
  val groups: List<UsageFile>,
  val certain: Int,
  val byName: Int,
  val files: Int,
  val cut: Boolean,
  val partial: Boolean = false,
) {
  val total: Int get() = certain + byName
  val shown: Int get() = groups.sumOf { it.hits.size }
}

/**
 * A root as one search sees it: what it reads of configuration files is read once, and of the members that share the
 * searched name only so many are given beside the searched one itself, so a list by name costs the same however
 * many types have a member of that name. Names of the file level are all given: a language's rules find one
 * declaration among them, and must see two where there are two.
 */
private class SearchView(val inner: IndexView, private val wanted: Target, private val budget: IntArray) : IndexView {
  override val root: String get() = inner.root
  private val reads = HashMap<String, Any>()
  private val lists = HashMap<String, List<String>>()
  private val finds = HashMap<String, List<String>>()
  private val names = HashMap<String, List<Target>>()
  private val anyCase = HashMap<String, List<Target>>()

  override fun file(relative: String): FileSymbols? = inner.file(relative)
  override fun paths(): Collection<String> = inner.paths()
  override fun inFolder(folder: String): Collection<String> = inner.inFolder(folder)
  override fun vendored(relative: String): FileSymbols? = inner.vendored(relative)
  override val mainCheckout: String? get() = inner.mainCheckout

  private fun kept(all: List<Target>): List<Target> {
    if (all.size <= MEMBERS_KEPT) return all
    val out = ArrayList<Target>()
    var members = 0
    for (target in all) {
      val mine = target.root == wanted.root && target.relative == wanted.relative && target.decl.start == wanted.decl.start
      if (mine || !memberOfType(target.decl) || members++ < MEMBERS_KEPT) out += target
    }
    return out
  }

  override fun named(name: String): List<Target> = names.getOrPut(name) { kept(inner.named(name)) }

  override fun namedAnyCase(name: String): List<Target> = anyCase.getOrPut(asciiLower(name)) { kept(inner.namedAnyCase(name)) }

  override fun read(relative: String): String? {
    val known = reads[relative]
    if (known != null) return known as? String
    val text = inner.read(relative)
    if (reads.size < READS_KEPT && (text == null || budget[0] >= text.length)) {
      reads[relative] = text ?: NONE
      if (text != null) budget[0] -= text.length
    }
    return text
  }

  override fun list(folder: String): List<String> = lists.getOrPut(folder) { inner.list(folder) }

  override fun find(fileName: String): List<String> = finds.getOrPut(fileName) { inner.find(fileName) }

  private companion object {
    val NONE = Any()
  }
}

/** Whether a declaration is a member of a type and not a name of the file level: PHP gives a file-level name of a second namespace an owner that starts with a backslash. */
internal fun memberOfType(decl: Decl): Boolean = decl.owner != null && !decl.owner.startsWith("\\")

/** Whether the language takes no note of the case of a name of this kind (PHP's classes, functions and methods). */
private fun foldsCase(lang: Lang?, kind: SymbolKind): Boolean =
  lang == Lang.PHP && (kind == SymbolKind.TYPE || kind == SymbolKind.INTERFACE || kind == SymbolKind.FUNCTION || kind == SymbolKind.METHOD)

/** The name a use is looked for under: PHP writes a static property with its `$` after the colons, and declares it without. */
private fun written(use: Use): String = if (use.member && use.name.length > 1 && use.name[0] == '$') use.name.substring(1) else use.name

private class Raw(val view: Int, val path: String, val use: Use, val certain: Boolean)

/**
 * The declaration a search is for. A click on `this`, `$this` or Swift's `self` lands on the mark the parsers leave where the
 * class begins; what is searched then is the class. Null when that class cannot be told.
 */
private fun searched(views: List<IndexView>, target: Target): Target? {
  val decl = target.decl
  val inside = decl.name == "this" || decl.name == "\$this" || (decl.name == "self" && langOf(target.relative) == Lang.SWIFT)
  if (decl.kind != SymbolKind.PARAMETER || !inside) return target
  val view = views.firstOrNull { it.root == target.root } ?: return null
  val symbols = view.file(target.relative) ?: view.vendored(target.relative) ?: return null
  val owner = symbols.decls.firstOrNull { it.start == decl.start && it.kind != SymbolKind.PARAMETER && it.kind != SymbolKind.IMPORT } ?: return null
  return Target(target.root, target.relative, owner)
}

/**
 * The usages of [target] in the indexed files of [views]: the root the search is made from first (a thread's own
 * folder), then the project's other repositories. Files of vendored and installed packages are not indexed and so
 * never searched, though the declaration itself may lie in one. A use is certain when a click on it goes to the
 * declaration and nowhere else; by name when the click gives a list that holds it; a use that goes elsewhere, or
 * nowhere, is left out. A name the declaration is imported or passed on under counts as its name. A local name, a
 * parameter and an import are searched in their own file only.
 *
 * [rulesOf] gives a language's rules. [textOf] gives a file's text for the lines shown (the root and the path in it);
 * without it the root's own reader is asked. A use that no longer stands where the index has it is left out. At most
 * [limit] usages are shown and at most [examined] uses of the name looked at. The time taken is in proportion to
 * the size of the index plus the uses looked at.
 */
fun usages(
  views: List<IndexView>,
  target: Target,
  rulesOf: (Lang) -> CrossFile? = ::rulesFor,
  textOf: ((root: String, relative: String) -> String?)? = null,
  limit: Int = USAGES_SHOWN,
  examined: Int = USAGES_EXAMINED,
): UsageResult {
  val wanted = searched(views, target)
  val decl = wanted?.decl ?: target.decl
  val owner = decl.owner?.takeIf { memberOfType(decl) }
  if (wanted == null || views.none { it.root == wanted.root }) return UsageResult(decl.name, owner, emptyList(), 0, 0, 0, false)
  val lang = langOf(wanted.relative)
  val budget = intArrayOf(READ_CHARS_KEPT)
  val seen = views.map { SearchView(it, wanted, budget) }
  // A Rust module is declared as an import (`mod x;`) and is used from other files as well.
  val module = lang == Lang.RUST && decl.kind == SymbolKind.IMPORT && decl.scope == null && decl.type?.startsWith("mod") == true
  val local = decl.scope != null || (decl.kind == SymbolKind.IMPORT && !module) || decl.kind == SymbolKind.PARAMETER
  val folds = foldsCase(lang, decl.kind)
  val names = HashSet<String>()
  names += decl.name
  // A CSS module's class is used under its camelCase name too (`styles.cardTitle` for `.card-title`).
  if (lang == Lang.CSS && decl.kind == SymbolKind.TYPE && j3.code.css.CssRules.cssModule(wanted.relative)) names += cssCamel(decl.name)
  var partial = false
  if (!local && !memberOfType(decl)) partial = !otherNames(seen, lang, names, folds)
  // A Go import is met by its package's own name where that is not the last part of its path: every plain name of the file is asked.
  val anyName = decl.kind == SymbolKind.IMPORT && lang == Lang.GO
  val folded = if (folds) names.mapTo(HashSet()) { asciiLower(it) } else null

  val raw = ArrayList<Raw>()
  // One session of a language's rules for the whole search: what they read of a package is read once, not once for every use.
  val sessions = HashMap<Lang, CrossFile?>()
  var looked = 0
  search@ for ((index, view) in seen.withIndex()) {
    if (local && view.root != wanted.root) continue
    val paths = if (local) listOf(wanted.relative) else view.paths().sorted()
    val around = listOf<IndexView>(view) + seen.filter { it !== view }
    for (path in paths) {
      if (!(sameFamily(langOf(path), lang) || ((lang == Lang.CSS || lang == Lang.HTML) && langOf(path) in MARKUP_HOLDERS)) || vendoredPath(path)) continue
      val symbols = view.file(path) ?: continue
      val rules = if (symbols.lang in sessions) sessions[symbols.lang] else rulesOf(symbols.lang)?.session().also { sessions[symbols.lang] = it }
      val home = view.root == wanted.root && path == wanted.relative
      for (use in symbols.uses) {
        val name = written(use)
        val fits = name in names || (folded != null && asciiLower(name) in folded) || (anyName && !use.member)
        if (!fits || (home && use.start == decl.start)) continue
        if (looked++ >= examined) {
          partial = true
          break@search
        }
        val certain = means(around, path, symbols, use, rules, wanted) ?: continue
        raw += Raw(index, path, use, certain)
      }
    }
  }
  return shown(seen, raw, decl.name, owner, textOf, limit, partial)
}

/**
 * Whether [use] means [wanted]: true when it certainly does, false when it may (found by name), null when it does
 * not. The steps are those of [resolve]: the file's own scopes, the language's rules, and where the rules say
 * nothing, every declaration of that name.
 */
private fun cssCamel(name: String): String = name.replace(Regex("[-_]([a-z0-9])")) { it.groupValues[1].uppercase() }

/** The languages whose files name a stylesheet's classes and ids (markup, JSX, a CSS module's `styles.name`). */
private val MARKUP_HOLDERS = setOf(Lang.TS, Lang.JS, Lang.HTML, Lang.CSS)

private fun means(views: List<IndexView>, path: String, symbols: FileSymbols, use: Use, rules: CrossFile?, wanted: Target): Boolean? {
  val decl = wanted.decl
  // Two declarations may stand at one place (a constructor's parameter and the property it makes): the kind and the owner tell them apart.
  fun same(target: Target): Boolean = target.root == wanted.root && target.relative == wanted.relative && target.decl.start == decl.start &&
                                      target.decl.name == decl.name && target.decl.kind == decl.kind && target.decl.owner == decl.owner
  resolveLocal(symbols, use)?.let { return if (same(Target(views[0].root, path, it))) true else null }
  return when (val ruled = rules?.targets(views, path, symbols, use)) {
    // What `resolve` lists here is every declaration of the use's own name in the language, a member only for a use after a dot.
    null -> {
      val listed = decl.scope == null && decl.kind != SymbolKind.IMPORT && decl.kind != SymbolKind.PARAMETER && use.name == decl.name &&
                   sameFamily(langOf(wanted.relative), symbols.lang) && !vendoredPath(wanted.relative) && (use.member || decl.owner == null)
      if (listed) false else null
    }
    is Resolution.Exact -> if (same(ruled.target)) true else null
    is Resolution.Candidates -> if (ruled.targets.any { same(it) }) false else null
    else -> null
  }
}

/**
 * Adds to [names] the other names the declaration goes under: what an import or a passing-on calls it (`import
 * { make as create }`, `export { inner as outer }`, a default import, PHP's `use Repo as R`), followed as far as
 * re-exports are. Whether a use under such a name really means the declaration is still for the rules to say.
 * False when there are more such names than are followed: then some usages are not found.
 */
private fun otherNames(views: List<IndexView>, lang: Lang?, names: HashSet<String>, folds: Boolean): Boolean {
  val have = if (folds) names.mapTo(HashSet()) { asciiLower(it) } else names
  // One round more than names are followed through: if that one still finds a name, there may be more.
  repeat(ALIAS_ROUNDS + 1) { round ->
    var grew = false
    for (view in views) for (path in view.paths()) {
      if (!sameFamily(langOf(path), lang)) continue
      val symbols = view.file(path) ?: continue
      for (import in symbols.imports) {
        for ((given, imported) in import.names) {
          val part = imported.substringAfterLast('\\')
          if (given in names || !(if (folds) asciiLower(part) in have else part in have)) continue
          if (names.size >= ALIAS_NAMES) return false
          names += given
          if (folds) have += asciiLower(given)
          grew = true
        }
      }
    }
    if (!grew) return true
    if (round == ALIAS_ROUNDS) return false
  }
  return true
}

/**
 * The result as it is shown: the certain ones first, cut at [limit], each with its line read from the file as it is
 * now. A use that no longer stands where the index has it is left out and not counted, and the next ones take its
 * place; files are read only until the list is full, so what lies beyond it is counted as the index has it.
 */
private fun shown(views: List<SearchView>, raw: List<Raw>, name: String, owner: String?, textOf: ((String, String) -> String?)?, limit: Int, partial: Boolean): UsageResult {
  val ordered = raw.filter { it.certain } + raw.filter { !it.certain }
  val ofFile = HashMap<Pair<Int, String>, ArrayList<Raw>>()
  for (one in raw) ofFile.getOrPut(one.view to one.path) { ArrayList() } += one
  val checked = HashMap<Pair<Int, String>, Map<Raw, UsageHit>>()
  val gone = HashSet<Raw>()
  val perFile = LinkedHashMap<Triple<Int, String, Boolean>, ArrayList<UsageHit>>()
  var listed = 0
  for (one in ordered) {
    val key = one.view to one.path
    var hits = checked[key]
    if (hits == null && listed < limit) {
      hits = lines(views[one.view], one.path, ofFile.getValue(key), textOf)
      checked[key] = hits
    }
    if (hits == null) continue
    val hit = hits[one]
    if (hit == null) gone += one
    else if (listed < limit) {
      perFile.getOrPut(Triple(one.view, one.path, one.certain)) { ArrayList() } += hit
      listed++
    }
  }
  val counted = ordered.filter { it !in gone }
  val counts = HashMap<Triple<Int, String, Boolean>, Int>()
  for (one in counted) counts.merge(Triple(one.view, one.path, one.certain), 1, Int::plus)
  val groups = perFile.map { (key, hits) ->
    UsageFile(views[key.first].root, key.second, key.third, hits.sortedWith(compareBy({ it.line }, { it.column })), counts[key] ?: hits.size)
  }
  val certain = counted.count { it.certain }
  val files = counted.mapTo(HashSet()) { it.view to it.path }.size
  return UsageResult(name, owner, groups, certain, counted.size - certain, files, counted.size > listed, partial)
}

/** The uses of one file that still stand where the index has them, each with its line; none when the file cannot be read. */
private fun lines(view: SearchView, path: String, uses: List<Raw>, textOf: ((String, String) -> String?)?): Map<Raw, UsageHit> {
  val text = (if (textOf != null) textOf(view.root, path) else view.inner.read(path)) ?: return emptyMap()
  val out = HashMap<Raw, UsageHit>()
  var line = 1
  var lineStart = 0
  var at = 0
  for (one in uses.sortedBy { it.use.start }) {
    val start = one.use.start
    if (start < at || start > text.length || !text.startsWith(one.use.name, start)) continue
    while (at < start) {
      if (text[at] == '\n') {
        line++
        lineStart = at + 1
      }
      at++
    }
    out[one] = hit(view.root, path, text, one, line, lineStart)
  }
  return out
}

private fun hit(root: String, relative: String, text: String, one: Raw, line: Int, lineStart: Int): UsageHit {
  val start = one.use.start
  val length = one.use.name.length
  // The line as far as it is looked at: an indexed file has no longer one.
  var first = maxOf(lineStart, start - LINE_SEARCH)
  var end = start + length
  val stop = minOf(text.length, end + LINE_SEARCH)
  while (end < stop && text[end] != '\n' && text[end] != '\r') end++
  while (first < start && (text[first] == ' ' || text[first] == '\t')) first++
  if (end - first > USAGE_TEXT_MAX) {
    if (start + length - first > USAGE_TEXT_MAX) first = maxOf(first, start - USAGE_TEXT_BEFORE)
    end = minOf(end, maxOf(first + USAGE_TEXT_MAX, start + length))
  }
  var last = end
  while (last > start + length && (text[last - 1] == ' ' || text[last - 1] == '\t')) last--
  return UsageHit(root, relative, line, start - lineStart + 1, text.substring(first, last), one.certain, (start - first) until (start - first + length))
}

/** The title of the usages tab: `Usages of Store.Resolve`. */
fun usagesTitle(result: UsageResult): String = "Usages of " + (result.owner?.let { "$it." } ?: "") + result.name

/** The counts beside the title: `12 certain · 3 by name · 5 files`. */
fun usagesHeader(result: UsageResult): String =
  "${grouped(result.certain)} certain · ${grouped(result.byName)} by name · ${grouped(result.files)} ${if (result.files == 1) "file" else "files"}"

/** The line under a cut list: `Showing the first 500 of 2,140 usages · narrow it with the text search`; null when all are shown. */
fun usagesCutLine(result: UsageResult): String? =
  if (!result.cut) null else "Showing the first ${grouped(result.shown)} of ${grouped(result.total)} usages · narrow it with the text search"

/** What stands in place of an empty list: `No usages of legacyResolve in this project`. */
fun usagesEmptyLine(result: UsageResult): String = "No usages of ${result.name} in this project"

/** The heading above the usages found by name. */
const val USAGES_BY_NAME_HEADING: String = "By name · the type is not known"

/** The line under the first [shown] rows of a file that has more: `6 more in this file`; null when it has no more. */
fun moreInFile(file: UsageFile, shown: Int): String? {
  val more = file.count - minOf(maxOf(0, shown), file.hits.size)
  return if (more <= 0) null else "${grouped(more)} more in this file"
}
