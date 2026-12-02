package j3.code

import kotlin.math.abs

/**
 * A language's rules across files: packages, imports, members of a known type. [views] are the roots the file may
 * resolve into, the first being the one that holds [from] (the file's path in it). Null means the rules have nothing
 * to say and the name is looked for by name; any other answer is final.
 */
fun interface CrossFile {
  fun targets(views: List<IndexView>, from: String, symbols: FileSymbols, use: Use): Resolution?

  /**
   * The same rules for one search that asks about many uses, file after file: what they work out of the roots
   * (modules, configuration files, the files of a package) may be kept from one use to the next. It answers each
   * use exactly as the rules themselves do. It is for one thread, and only for as long as the views it is asked
   * with do not change; it must be thrown away with the search.
   */
  fun session(): CrossFile = this
}

private const val WORD_MAX = 200

/** The range of the name at [offset] (or ending just before it), or null when there is none. */
fun wordAt(text: String, offset: Int): IntRange? {
  if (offset < 0 || offset > text.length) return null
  val at = when {
    offset < text.length && namePart(text[offset]) -> offset
    offset > 0 && namePart(text[offset - 1]) -> offset - 1
    else -> return null
  }
  var first = at
  while (first > 0 && at - first < WORD_MAX && namePart(text[first - 1])) first--
  var last = at
  while (last + 1 < text.length && last - at < WORD_MAX && namePart(text[last + 1])) last++
  // A name longer than the bound is not a name worth looking for, and a part of it is another name.
  if ((first > 0 && namePart(text[first - 1])) || (last + 1 < text.length && namePart(text[last + 1]))) return null
  return first..last
}

/** The use whose name holds [offset] (its end counts as inside), or null. */
fun useAt(symbols: FileSymbols, offset: Int): Use? {
  val uses = symbols.uses
  var low = 0
  var high = uses.size - 1
  var found = -1
  while (low <= high) {
    val middle = (low + high) ushr 1
    if (uses[middle].start <= offset) {
      found = middle
      low = middle + 1
    }
    else high = middle - 1
  }
  if (found < 0) return null
  val use = uses[found]
  return if (offset <= use.start + use.name.length) use else null
}

/** The declaration whose name holds [offset], or null. */
fun declAt(symbols: FileSymbols, offset: Int): Decl? =
  symbols.decls.firstOrNull { offset >= it.start && offset <= it.start + it.name.length }

/**
 * What a plain name means by the file's own scopes: the declaration of the innermost scope that holds the use; of
 * several in one scope the last one before the use. A member (`x.name`) and a name that belongs to a type are never
 * found here.
 */
fun resolveLocal(symbols: FileSymbols, use: Use): Decl? {
  if (use.member) return null
  // A class or id that markup names is a stylesheet's, never a name of the file's code.
  if (use.labels == MARKUP_USE) return null
  // A module's path names a file, never a name of the file's code.
  if (use.labels == j3.code.ts.TS_MODULE_PATH || use.labels == j3.code.ts.TS_REQUIRED_PATH) return null
  if (symbols.lang == Lang.RUST && use.labels == RUST_MACRO_CALL) return null
  var best: Decl? = null
  var ofFile = 0
  // PHP meets a class or a function in any case: two of the file that differ only in that are either of them.
  val anyCase = symbols.lang == Lang.PHP && (use.role == SymbolKind.TYPE || use.role == SymbolKind.INTERFACE || use.role == SymbolKind.FUNCTION)
  var inAnyCase = 0
  for (decl in symbols.decls) {
    if (anyCase && decl.scope == null && decl.owner == null && fitsRole(decl.kind, use.role) && sameAsciiCase(decl.name, use.name)) inAnyCase++
    if (decl.name != use.name || decl.owner != null || !fitsRole(decl.kind, use.role)) continue
    // Rust keeps macros apart from every other name: `ping` is never a macro (a macro's call is the rules', by textual order).
    if (symbols.lang == Lang.RUST && (decl.type == RUST_MACRO || (decl.kind == SymbolKind.IMPORT && decl.type?.startsWith("impl:") == true))) continue
    val scope = decl.scope
    if (scope != null && use.start !in scope) continue
    if (scope == null) ofFile++
    if (best == null || closer(decl, best, use.start)) best = decl
  }
  // A function or class the file declares twice (under a condition) is either of them: the language's rules list both.
  if (best != null && best.scope == null && ofFile > 1 && use.role != null) return null
  if (best != null && best.scope == null && inAnyCase > 1) return null
  // In Swift a name of the file level is one of all the module's of that name, told apart by their argument labels: the rules say which.
  if (best != null && best.scope == null && symbols.lang == Lang.SWIFT) return null
  // A stylesheet's names of the file level are the document's: every declaration of that name counts, the rules list them.
  if (best != null && best.scope == null && (symbols.lang == Lang.CSS || symbols.lang == Lang.HTML)) return null
  // A component's own style names are its file's, of which there may be several: the rules list them.
  if (best != null && best.type == COMPONENT_SCOPED && symbols.lang == Lang.HTML) return null
  // In Rust a name of the file level is its module's, which may be an inline module that sees nothing of the file around it: the rules say.
  if (best != null && best.scope == null && symbols.lang == Lang.RUST) return null
  // Two items of one name in one block stand under build conditions: either may be meant, the rules list both.
  if (best != null && symbols.lang == Lang.RUST && rustBlockRivals(symbols, best).size > 1) return null
  // And a local one that stands beside another with nothing here to choose by is the rules' too.
  // One under a build condition may not be there at all: what the name is without it, the rules look for.
  if (best != null && symbols.lang == Lang.SWIFT && (underCondition(best) || swiftRivalsOf(symbols, use, best).isNotEmpty())) return null
  return best
}

/** [Use.labels] of a class or id that markup names (`class="card"`, `className="card"`): the stylesheets' rules answer it. */
const val MARKUP_USE = "markup"

/** [Decl.type] of a name a component's own `<style>` declares (Vue's `scoped`, every Svelte `<style>`): its file's alone. */
const val COMPONENT_SCOPED = "scoped"

/** [Decl.owner] of a target that is a file itself (an `@import`'s), at its start: [relocate] keeps it as it is. */
const val FILE_TARGET = "\u0000file"

/** A file of [view] as a click's target: its first line, at its start ([FILE_TARGET]). */
fun fileTarget(view: IndexView, path: String): Target {
  val head = view.read(path)?.lineSequence()?.firstOrNull()?.trim()?.take(200) ?: ""
  return Target(view.root, path, Decl(path.substringAfterLast('/'), SymbolKind.IMPORT, FILE_TARGET, 0, 1, null, false, head))
}

/** How Rust's parser marks a macro's call ([Use.labels]) and a macro's definition ([Decl.type]). */
internal const val RUST_MACRO_CALL = "!"
internal const val RUST_MACRO = "macro!"

/** [Decl.labels] of a `static` declared in a block, which is an item, not a `let`. */
internal const val RUST_STATIC = "static"

private val RUST_ITEMS = setOf(SymbolKind.FUNCTION, SymbolKind.TYPE, SymbolKind.INTERFACE, SymbolKind.CONSTANT)

/**
 * For Rust's rules: the items of a block that stand beside [item] under its name in the same block (functions,
 * types, traits, constants; a `let` shadows instead). One alone, [item] itself, when it has no rival.
 */
internal fun rustBlockRivals(symbols: FileSymbols, item: Decl): List<Decl> {
  val scope = item.scope ?: return listOf(item)
  fun isItem(decl: Decl) = (decl.kind in RUST_ITEMS || decl.labels == RUST_STATIC) && decl.type != RUST_MACRO
  if (!isItem(item)) return listOf(item)
  return symbols.decls.filter { it.name == item.name && it.scope == scope && it.owner == null && isItem(it) }
}

/** The mark Swift's parser puts before the labels of a declaration that stands under a build condition. */
private const val SWIFT_UNDER_CONDITION = '#'

private fun underCondition(decl: Decl): Boolean {
  val labels = decl.labels ?: return false
  for (c in labels) {
    if (c == SWIFT_UNDER_CONDITION) return true
    if (c != '^' && c != '~' && c != '!') return false
  }
  return false
}

/**
 * The other local declarations of a Swift file that a use may mean as well as [best], the one its scopes give: local
 * functions of the same name in the same block (told apart by the labels of the call, which the scopes do not
 * read), and, where [best] stands under a build condition, every other local name it would hide: without the
 * condition that one is meant.
 */
private fun swiftRivalsOf(symbols: FileSymbols, use: Use, best: Decl): List<Decl> {
  val scope = best.scope ?: return emptyList()
  val conditional = underCondition(best)
  if (best.kind != SymbolKind.FUNCTION && !conditional) return emptyList()
  var out: ArrayList<Decl>? = null
  for (decl in symbols.decls) {
    val other = decl.scope ?: continue
    if (decl.name != use.name || decl.owner != null || decl.start == best.start || use.start !in other) continue
    val rival = conditional || (best.kind == SymbolKind.FUNCTION && decl.kind == SymbolKind.FUNCTION && other.last == scope.last)
    if (rival) (out ?: ArrayList<Decl>().also { out = it }) += decl
  }
  return out ?: emptyList()
}

/**
 * For Swift's rules: the local declarations a plain use may mean where the file's scopes hold more than one with
 * nothing to choose by, the one the scopes give among them, and one alone that stands under a build condition; empty
 * where the scopes answer alone or not at all.
 */
internal fun swiftLocalRivals(symbols: FileSymbols, use: Use): List<Decl> {
  if (use.member || symbols.lang != Lang.SWIFT) return emptyList()
  var best: Decl? = null
  for (decl in symbols.decls) {
    if (decl.name != use.name || decl.owner != null || !fitsRole(decl.kind, use.role)) continue
    val scope = decl.scope ?: continue
    if (use.start !in scope) continue
    if (best == null || closer(decl, best, use.start)) best = decl
  }
  if (best == null) return emptyList()
  val rivals = swiftRivalsOf(symbols, use, best)
  return if (rivals.isEmpty() && !underCondition(best)) emptyList() else (rivals + best).sortedBy { it.start }
}

private fun width(scope: IntRange?): Long = if (scope == null) Long.MAX_VALUE else scope.last.toLong() - scope.first

private fun closer(candidate: Decl, best: Decl, at: Int): Boolean {
  val a = width(candidate.scope)
  val b = width(best.scope)
  if (a != b) return a < b
  val candidateBefore = candidate.start <= at
  val bestBefore = best.start <= at
  if (candidateBefore != bestBefore) return candidateBefore
  return if (candidateBefore) candidate.start > best.start else candidate.start < best.start
}

/**
 * The answer to a click at [offset] in the file [from] of the first of [views]: the file's own scopes, then the
 * language's [rules] (whose list keeps their order), then every declaration of that name in the language, nearest
 * first. One certain target is [Resolution.Exact];
 * whatever is found by name alone is a list, even of one, and never opened as if it were certain.
 */
fun resolve(views: List<IndexView>, from: String, symbols: FileSymbols, offset: Int, rules: CrossFile, limits: IndexLimits): Resolution {
  val own = views.firstOrNull()?.root ?: ""
  val use = useAt(symbols, offset)
  if (use == null) {
    val decl = declAt(symbols, offset) ?: return Resolution.Nothing
    return Resolution.Exact(Target(own, from, decl))
  }
  resolveLocal(symbols, use)?.let { return Resolution.Exact(Target(own, from, it)) }
  return when (val ruled = rules.targets(views, from, symbols, use)) {
    null -> {
      val found = views.flatMap { it.named(use.name) }
        .filter { sameFamily(langOf(it.relative), symbols.lang) && (use.member || it.decl.owner == null) }
      listed(use.name, found, found.size, from, own, limits, sort = true, byName = true)
    }
    is Resolution.Candidates -> listed(ruled.name, ruled.targets, ruled.total, from, own, limits, sort = false, byName = ruled.byName, variants = ruled.variants)
    else -> ruled
  }
}

/** A list as it is shown: each place once, cut at the cap, counted whole. A language's rules order their own list; names found by name alone are ordered here. */
private fun listed(name: String, targets: List<Target>, total: Int, from: String, own: String, limits: IndexLimits, sort: Boolean, byName: Boolean, variants: Boolean = false): Resolution {
  val distinct = targets.distinctBy { Triple(it.root, it.relative, it.decl.start) }
  if (distinct.isEmpty()) return Resolution.Nothing
  val count = maxOf(distinct.size, total - (targets.size - distinct.size))
  val ordered = if (sort) nearestFirst(from, distinct, own) else distinct
  return Resolution.Candidates(name, ordered.take(limits.maxCandidates), count, byName, variants)
}

private fun folders(relative: String): List<String> = relative.split('/').dropLast(1)

/**
 * [targets] with the nearest package first: those of [fromRoot] before any other root, then those that share the
 * most leading folders with [from], then the ones fewer folders further down, then by path.
 */
fun nearestFirst(from: String, targets: List<Target>, fromRoot: String? = null): List<Target> {
  val mine = folders(from)
  fun shared(target: Target): Int {
    if (fromRoot != null && target.root != fromRoot) return 0
    val theirs = folders(target.relative)
    var same = 0
    while (same < mine.size && same < theirs.size && mine[same] == theirs[same]) same++
    return same
  }
  return targets.sortedWith(
    compareBy<Target>({ if (fromRoot != null && it.root != fromRoot) 1 else 0 }, { -shared(it) }, { folders(it.relative).size - shared(it) },
                      { it.root }, { it.relative }, { it.decl.start })
  )
}

/** The title of a list of candidates: `2 possible definitions of Save`, `120 possible definitions of Get · first 50`. */
fun candidatesTitle(found: Resolution.Candidates): String {
  val base = if (found.total == 1) "1 possible definition of ${found.name}" else "${found.total} possible definitions of ${found.name}"
  return if (found.total > found.targets.size) "$base · first ${found.targets.size}" else base
}

/**
 * Where [target] is now, given the [fresh] symbols of its file read just before it is opened (ruling 8): the
 * declaration of the same name, kind and owner, the nearest to the old line when there are several; null when the
 * file no longer declares it. A local name is the same one only when its declaring line reads the same and, given the
 * symbols the target came from ([old]), when it stands in the same function; so another function's local of that
 * name is not taken for it. A caller that opens a local should pass [old].
 */
fun relocate(target: Target, fresh: FileSymbols, old: FileSymbols? = null): Target? {
  val was = target.decl
  if (was.owner == FILE_TARGET) return target
  // A stylesheet tells an id from a font of one name, both constants, by their labels only.
  val byLabels = langOf(target.relative) == Lang.CSS || langOf(target.relative) == Lang.HTML
  var found = fresh.decls
    .filter { it.name == was.name && it.kind == was.kind && it.owner == was.owner && (it.scope == null) == (was.scope == null) && (!byLabels || it.labels == was.labels) }
    .filter { was.scope == null || it.head == was.head }
  // A stylesheet's block or a component's `<style>` holds its names, not a function: its head and labels tell it.
  if (was.scope != null && byLabels) {
    // Of a stylesheet's names alike in several blocks (one name, labels and line), none can be told once their number changed.
    val before = old?.decls?.filter { it.name == was.name && it.kind == was.kind && it.owner == was.owner && it.scope != null && it.labels == was.labels && it.head == was.head }?.sortedBy { it.start }
    if (before != null && before.size != found.size) return null
    // Found already in this text (the target was read again from it): itself.
    found.firstOrNull { it.start == was.start && it.line == was.line }?.let { return Target(target.root, target.relative, it) }
    // Else the one of the same rank in the text.
    if (before != null) {
      val rank = before.indexOfFirst { it.start == was.start }
      if (rank < 0) return null
      return Target(target.root, target.relative, found.sortedBy { it.start }[rank])
    }
  }
  if (was.scope != null && old != null && !byLabels) {
    val home = enclosing(old, was)
    found = found.filter { candidate ->
      val now = enclosing(fresh, candidate)
      // Two locals of nameless functions cannot be told to be in the same one: then it is not found again.
      home != null && now != null && home.name == now.name && home.kind == now.kind && home.owner == now.owner
    }
  }
  val nearest = found.minByOrNull { abs(it.line - was.line) } ?: return null
  return Target(target.root, target.relative, nearest)
}

/**
 * The function or method a local name stands in: the last name of the file level that starts before it, when that is
 * one. A local that follows a value of the file level stands in a nameless function, which cannot be told from another.
 */
private fun enclosing(symbols: FileSymbols, local: Decl): Decl? = symbols.decls
  .filter { it.scope == null && it.kind != SymbolKind.IMPORT && it.start <= local.start }
  .maxByOrNull { it.start }
  ?.takeIf { it.kind == SymbolKind.FUNCTION || it.kind == SymbolKind.METHOD }
