package j3.code.go

import j3.code.CrossFile
import j3.code.Decl
import j3.code.FileSymbols
import j3.code.Import
import j3.code.IndexView
import j3.code.Lang
import j3.code.Resolution
import j3.code.SymbolKind
import j3.code.Target
import j3.code.Use
import j3.code.langOf
import j3.code.nearestFirst
import j3.code.resolveLocal
import j3.code.vendoredPath

/** A module as its `go.mod` states it: its [path], and what it replaces (module path to a folder or to another module path). */
data class GoModule(val path: String, val replaces: Map<String, String>)

private fun words(line: String): List<String> = line.substringBefore("//").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

private fun unquoted(word: String): String = word.trim('"', '`')

/** The module of a `go.mod`, or null when it names none. Only the `module` and `replace` lines are read. */
fun goModule(goMod: String): GoModule? {
  var path: String? = null
  val replaces = LinkedHashMap<String, String>()
  var inReplace = false
  for (line in goMod.lineSequence().take(LINES_MAX)) {
    val parts = words(line)
    if (parts.isEmpty()) continue
    var spec = parts
    when {
      inReplace && parts[0] == ")" -> {
        inReplace = false
        continue
      }
      inReplace -> Unit
      parts[0] == "module" && parts.size >= 2 -> {
        if (path == null) path = unquoted(parts[1])
        continue
      }
      parts[0] == "replace" && parts.getOrNull(1) == "(" -> {
        inReplace = true
        continue
      }
      parts[0] == "replace" -> spec = parts.drop(1)
      else -> continue
    }
    val arrow = spec.indexOf("=>")
    if (arrow >= 1 && arrow + 1 < spec.size) replaces[unquoted(spec[0])] = unquoted(spec[arrow + 1])
  }
  return path?.takeIf { it.isNotEmpty() }?.let { GoModule(it, replaces) }
}

/** The folders a `go.work` uses, relative to it, "" being its own folder. */
fun goWorkUses(goWork: String): List<String> {
  val out = ArrayList<String>()
  var inUse = false
  for (line in goWork.lineSequence().take(LINES_MAX)) {
    val parts = words(line)
    if (parts.isEmpty()) continue
    val folder = when {
      inUse && parts[0] == ")" -> {
        inUse = false
        continue
      }
      inUse -> parts[0]
      parts[0] == "use" && parts.getOrNull(1) == "(" -> {
        inUse = true
        continue
      }
      parts[0] == "use" && parts.size >= 2 -> parts[1]
      else -> continue
    }
    joined("", unquoted(folder))?.let { out += it }
  }
  return out
}

private const val LINES_MAX = 20_000

/** [relative] seen from [base], with `.` and `..` worked out; an absolute [relative] stands for itself. Null when it climbs above a relative base. */
private fun joined(base: String, relative: String): String? {
  val absolute = relative.startsWith("/") || base.startsWith("/")
  val parts = ArrayList<String>()
  if (!relative.startsWith("/")) for (part in base.split('/')) if (part.isNotEmpty()) parts += part
  for (part in relative.split('/')) {
    when (part) {
      "", "." -> Unit
      ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.size - 1)
      else -> parts += part
    }
  }
  return (if (absolute) "/" else "") + parts.joinToString("/")
}

private fun under(folder: String, rest: String): String = when {
  rest.isEmpty() -> folder
  folder.isEmpty() -> rest
  folder.endsWith("/") -> folder + rest
  else -> "$folder/$rest"
}

/**
 * The folder of the package an import path names, or null when it lies in none of the [modules] (the standard
 * library, a dependency that is not vendored). [modules] are by their folder, the importing file's own first;
 * [exists] says whether a folder holds a package and answers only inside the project's roots, never through a link,
 * which is what keeps a `replace` to somewhere else from being followed. Tried in order: a replacement by a folder,
 * the module whose path is the longest prefix, `vendor/<importPath>` of a module.
 */
fun goPackageDir(importPath: String, modules: Map<String, GoModule>, exists: (String) -> Boolean): String? {
  if (importPath.isEmpty() || importPath.startsWith("/") || importPath.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
  fun rest(prefix: String): String? = when {
    importPath == prefix -> ""
    importPath.startsWith("$prefix/") -> importPath.substring(prefix.length + 1)
    else -> null
  }
  for ((folder, module) in modules) {
    for ((from, to) in module.replaces) {
      val tail = rest(from) ?: continue
      if (!(to.startsWith("./") || to.startsWith("../") || to.startsWith("/") || to == "." || to == "..")) continue
      val place = joined(folder, to) ?: continue
      val found = under(place, tail)
      if (exists(found)) return found
    }
  }
  var best: String? = null
  var bestLength = -1
  for ((folder, module) in modules) {
    val tail = rest(module.path) ?: continue
    if (module.path.length > bestLength) {
      val found = under(folder, tail)
      if (exists(found)) {
        best = found
        bestLength = module.path.length
      }
    }
  }
  if (best != null) return best
  for (folder in modules.keys) {
    val found = under(folder, "vendor/$importPath")
    if (exists(found)) return found
  }
  return null
}

/**
 * The type of the value before the dot of [use], where the file states it: `var s Store`, `s := Store{}`,
 * `s := &Store{}`, a parameter or receiver `s *Store`. Null when the file does not say (a call's result is not known),
 * and when what stands before the dot is not one plain name.
 */
fun goReceiverType(symbols: FileSymbols, use: Use): String? {
  val qualifier = use.qualifier ?: return null
  if ('.' in qualifier) return null
  val decl = resolveLocal(symbols, Use(qualifier, use.start, null, false)) ?: return null
  if (decl.kind == SymbolKind.IMPORT || decl.kind == SymbolKind.TYPE || decl.kind == SymbolKind.INTERFACE) return null
  val type = decl.type ?: return null
  // What a call, a range or a type switch gives is the rules' to work out; a slice or a map has no members.
  return if (derivedMark(type) || type.startsWith("[]") || type.startsWith("map[")) null else type
}

private fun derivedMark(type: String): Boolean = type.startsWith(GO_CALL) || type.startsWith(GO_RANGE) || type.startsWith(GO_SWITCH)

private val PREDECLARED = setOf(
  "any", "bool", "byte", "comparable", "complex64", "complex128", "error", "float32", "float64", "int", "int8", "int16", "int32", "int64",
  "rune", "string", "uint", "uint8", "uint16", "uint32", "uint64", "uintptr", "true", "false", "iota", "nil", "append", "cap", "clear",
  "close", "complex", "copy", "delete", "imag", "len", "make", "max", "min", "new", "panic", "print", "println", "real", "recover",
)

private const val EMBED_DEPTH = 4
private const val VENDORED_FILES = 200

/**
 * Go across files: a plain name is the package's (the files of the folder with the same package clause, so an
 * outside test package is apart; one name in two files of a package, as under build constraints, is a list);
 * `pkg.Name` goes through the import to the package's folder by [goPackageDir]; a member goes to the type of what
 * stands before the dot when the files state it, through fields and embedded types; else every member of that name
 * is listed, the file's own package and those it imports first. An import that leads out of every root is said to
 * be outside. No type is ever inferred from a call.
 */
object GoRules : CrossFile {
  override fun targets(views: List<IndexView>, from: String, symbols: FileSymbols, use: Use): Resolution? {
    if (views.isEmpty()) return null
    return GoContext(views, from, symbols, GoShared()).ask(use)
  }

  override fun session(): CrossFile = GoSession()
}

/** The rules for one search: the context of the file that is being asked about is kept from one use to the next, and what is known of the packages for the whole search. */
private class GoSession : CrossFile {
  private val shared = GoShared()
  private var last: GoContext? = null

  override fun targets(views: List<IndexView>, from: String, symbols: FileSymbols, use: Use): Resolution? {
    if (views.isEmpty()) return null
    var context = last
    if (context == null || !context.isFor(views, from, symbols)) {
      context = GoContext(views, from, symbols, shared)
      last = context
    }
    return context.ask(use)
  }
}

/** The names of one package's files, by what they are asked for; each list in the order of the files and of their declarations. */
private class GoPackage(files: List<GoFileAt>) {
  /** The names of the package level, imports apart. */
  val top = HashMap<String, ArrayList<Member>>()

  /** The fields and methods of a type, by the type's name. */
  val owned = HashMap<String, ArrayList<Member>>()

  /** What a type may take members through, by the type's name: its fields that state a type, and its own declaration when it states one. */
  val through = HashMap<String, ArrayList<Member>>()

  init {
    for (file in files) for (decl in file.symbols.decls) {
      val member = Member(file, decl)
      if (decl.scope == null && decl.owner == null && decl.kind != SymbolKind.IMPORT) top.getOrPut(decl.name) { ArrayList() } += member
      if (decl.scope == null && decl.owner != null) owned.getOrPut(decl.owner) { ArrayList() } += member
      if (decl.type != null) {
        if (decl.owner != null && decl.kind == SymbolKind.FIELD) through.getOrPut(decl.owner) { ArrayList() } += member
        else if (decl.owner == null && decl.scope == null && decl.kind == SymbolKind.TYPE) through.getOrPut(decl.name) { ArrayList() } += member
      }
    }
  }
}

/** The modules of the roots as one order of views finds them, and which folders hold a package. */
private class GoRoots(val views: List<IndexView>) {
  var found: List<Pair<String, GoModule>>? = null
  val holds = HashMap<String, Boolean>()
}

/**
 * What the rules work out of the roots and may keep while the views do not change: the files of each package, their
 * names, the modules. Everything here is the same for whichever use asks; what one use alone finds out is in [GoContext].
 */
private class GoShared {
  private val files = java.util.IdentityHashMap<IndexView, HashMap<Pair<String, String?>, List<GoFileAt>>>()
  private val all = java.util.IdentityHashMap<IndexView, HashMap<String, List<GoFileAt>>>()
  private val packages = java.util.IdentityHashMap<List<GoFileAt>, GoPackage>()
  private val roots = ArrayList<GoRoots>()

  fun files(view: IndexView, folder: String, unit: String?, gather: () -> List<GoFileAt>, pick: (List<GoFileAt>) -> List<GoFileAt>): List<GoFileAt> =
    files.getOrPut(view) { HashMap() }.getOrPut(folder to unit) { pick(all.getOrPut(view) { HashMap() }.getOrPut(folder, gather)) }

  fun packageOf(files: List<GoFileAt>): GoPackage = packages.getOrPut(files) { GoPackage(files) }

  fun rootsOf(views: List<IndexView>): GoRoots {
    for (known in roots) {
      if (known.views.size == views.size && known.views.indices.all { known.views[it] === views[it] }) return known
    }
    return GoRoots(ArrayList(views)).also { roots += it }
  }
}

/** One file of a package with where it is. */
private class GoFileAt(val view: IndexView, val path: String, val symbols: FileSymbols)

/** Where a type's name is written: the file, its folder and package clause, for its imports and its package's names. */
private class Origin(val view: IndexView, val folder: String, val file: FileSymbols, val unit: String?)

/** A type as it is written ([type]: `Store`, `pkg.Store`, `[]T`, `map[K]V`) and where. */
private class Typed(val type: String, val origin: Origin)

/** A declaration found and where it is written. */
private class Found(val decl: Decl, val origin: Origin)

private sealed interface Ref
private class PackageRef(val view: IndexView, val dir: String) : Ref
private class OutsideRef(val path: String) : Ref

/** A type by its package and name. [unit] is the package clause it is looked for under; null takes the package as an importer sees it. */
private class TypeRef(val view: IndexView, val dir: String, val name: String, val unit: String?) : Ref
private class Member(val file: GoFileAt, val decl: Decl)

private class GoContext(private val views: List<IndexView>, private val from: String, private val symbols: FileSymbols, private val shared: GoShared) {
  private val home = views[0]
  private val roots = shared.rootsOf(views)
  private val importedRefs = HashMap<String, Ref>()

  fun isFor(views: List<IndexView>, from: String, symbols: FileSymbols): Boolean = this.views === views && this.from == from && this.symbols === symbols

  /** The answer for one use; what the use before it found out is forgotten first. */
  fun ask(use: Use): Resolution? {
    unsure = false
    return if (use.member) member(use) else plain(use)
  }

  private val dir = from.substringBeforeLast('/', "")
  private val unit = symbols.unit ?: ""

  /** Set when a reading of what stands before the dot was lost: a declaration that states no type, or more readings than are followed. Then nothing is exact. */
  private var unsure = false

  private fun followed(refs: List<Ref>): List<Ref> {
    if (refs.size > REFS_MAX) unsure = true
    return refs.take(REFS_MAX)
  }

  private val modules: Map<String, GoModule> by lazy {
    val found = roots.found ?: ArrayList<Pair<String, GoModule>>().also { all ->
      for (view in views) {
        for (path in view.find("go.mod").take(MODULES_MAX)) {
          val module = view.read(path)?.let { goModule(it) } ?: continue
          all += under(view.root, path.substringBeforeLast('/', "")) to module
        }
      }
      roots.found = all
    }
    // The importing file's own module first, the deepest folder that holds it; then the others as they came.
    val mine = under(home.root, from)
    val (holding, others) = found.partition { mine.startsWith(it.first.trimEnd('/') + "/") }
    (holding.sortedByDescending { it.first.length } + others).toMap(LinkedHashMap())
  }

  /** The view and the path in it of an absolute folder: the deepest root that holds it. */
  private fun locate(absolute: String): Pair<IndexView, String>? {
    var best: IndexView? = null
    for (view in views) {
      val holds = absolute == view.root || absolute.startsWith(view.root.trimEnd('/') + "/")
      if (holds && (best == null || view.root.length > best.root.length)) best = view
    }
    val view = best ?: return null
    return view to absolute.removePrefix(view.root).trimStart('/')
  }

  private fun goFilesIn(view: IndexView, folder: String): List<String> = view.inFolder(folder).filter { langOf(it) == Lang.GO }

  private fun vendoredFilesIn(view: IndexView, folder: String): List<String> =
    if (!vendoredPath("$folder/")) emptyList()
    else view.list(folder).filter { it.endsWith(".go") && !it.endsWith("_test.go") }.take(VENDORED_FILES).map { under(folder, it) }

  private fun holdsPackage(absolute: String): Boolean = roots.holds.getOrPut(absolute) {
    val (view, folder) = locate(absolute) ?: return@getOrPut false
    goFilesIn(view, folder).isNotEmpty() || vendoredFilesIn(view, folder).isNotEmpty()
  }

  /** The files of one package of a folder. [unit] picks a package clause; null takes the package as an importer sees it, without its tests. */
  private fun files(view: IndexView, folder: String, unit: String?): List<GoFileAt> = shared.files(view, folder, unit, {
    val indexed = goFilesIn(view, folder).mapNotNull { path -> view.file(path)?.let { GoFileAt(view, path, it) } }
    indexed.ifEmpty { vendoredFilesIn(view, folder).mapNotNull { path -> view.vendored(path)?.let { GoFileAt(view, path, it) } } }
  }) { found ->
    if (unit != null) found.filter { it.symbols.unit == unit }
    else found.filter { !it.path.endsWith("_test.go") && it.symbols.unit?.endsWith("_test") != true }
  }

  private fun target(file: GoFileAt, decl: Decl): Target = Target(file.view.root, file.path, decl)

  /** The names called [name] of the package level of [files], which must be a list [files] gave. */
  private fun topLevel(files: List<GoFileAt>, name: String): List<Member> = shared.packageOf(files).top[name] ?: emptyList()

  /** Those of the file's own package that other files of it declare. */
  private fun ownTop(name: String): List<Member> = topLevel(files(home, dir, unit), name).filter { it.file.path != from }

  private fun answer(name: String, found: List<Member>, certain: Boolean = true): Resolution? = when {
    found.isEmpty() -> null
    found.size == 1 && certain -> Resolution.Exact(target(found[0].file, found[0].decl))
    else -> found.map { target(it.file, it.decl) }.let { Resolution.Candidates(name, ordered(it), it.size) }
  }

  /** The file's own imports come before the package's names of other files: Go's file scope lies inside the package's. */
  fun plain(use: Use): Resolution? =
    qualifierImport(use.name) ?: answer(use.name, ownTop(use.name)) ?: dotImported(use.name)
    ?: if (use.name in PREDECLARED) Resolution.Outside(use.name) else null

  /**
   * A name a dot import brings (`import . "pkg"`): the exported names of the package level of each such package. Of
   * none found, a name that only a dot import from outside the roots can bring is outside; with two such, nothing is said.
   */
  private fun dotImported(name: String): Resolution? {
    val (found, outside) = dotPackages(symbols, name)
    if (found.isNotEmpty()) return answer(name, found)
    return if (outside.size == 1 && name[0].isUpperCase()) Resolution.Outside(outside[0]) else null
  }

  /** The exported names called [name] that the dot imports of [file] bring, and the paths of its dot imports from outside the roots. */
  private fun dotPackages(file: FileSymbols, name: String): Pair<List<Member>, List<String>> {
    if (!name[0].isUpperCase()) return emptyList<Member>() to emptyList()
    val found = ArrayList<Member>()
    val outside = ArrayList<String>()
    for (import in file.imports.take(IMPORTS_MAX)) {
      if (import.alias != ".") continue
      when (val ref = imported(import)) {
        is PackageRef -> found += topLevel(files(ref.view, ref.dir, null), name)
        is OutsideRef -> outside += ref.path
        is TypeRef -> Unit
      }
    }
    return found to outside
  }

  /** The import a qualifier stands for when the package is named otherwise than the last element of its path: its line in this file. */
  private fun qualifierImport(name: String): Resolution? {
    val import = namedByClause(name) ?: return null
    val decl = symbols.decls.firstOrNull { it.kind == SymbolKind.IMPORT && it.start == import.start } ?: return null
    return Resolution.Exact(Target(home.root, from, decl))
  }

  /** The import without an alias whose package clause, as its files state it, is [name]. */
  private fun namedByClause(name: String): Import? {
    for (import in symbols.imports.take(IMPORTS_MAX)) {
      if (import.alias != null) continue
      val ref = imported(import) as? PackageRef ?: continue
      if (files(ref.view, ref.dir, null).firstOrNull()?.symbols?.unit == name) return import
    }
    return null
  }

  /**
   * A name after a dot, or a key of a literal (`T{}` as its qualifier). Every reading of what stands before it is
   * followed (one name can be declared twice under build constraints); only when all of them lead to one and the
   * same declaration is the answer exact.
   */
  fun member(use: Use): Resolution? {
    val written = use.qualifier ?: return everyMember(use.name)
    val key = written.endsWith("{}")
    val parts = written.removeSuffix("{}").split('.')
    var refs: List<Ref> = head(parts[0], use.start)
    for (k in 1 until parts.size) refs = followed(refs.flatMap { step(it, parts[k]) })
    if (refs.isEmpty()) return everyMember(use.name)
    val found = ArrayList<Member>()
    var certain = true
    var outside: String? = null
    for (ref in refs) {
      val here = when (ref) {
        is OutsideRef -> {
          outside = ref.path
          continue
        }
        is PackageRef -> topLevel(files(ref.view, ref.dir, null), use.name)
        is TypeRef -> members(ref, use.name, 0).let { all -> if (key) all.filter { it.decl.kind == SymbolKind.FIELD } else all }
      }
      if (here.isEmpty()) certain = false
      found += here
    }
    val distinct = found.distinctBy { Triple(it.file.view.root, it.file.path, it.decl.start) }
    if (distinct.isEmpty()) {
      return when {
        refs.all { it is OutsideRef } -> Resolution.Outside(outside ?: use.name)
        // A literal of a known type that has no such field is a map's or an array's: its key is a plain name.
        key && refs.all { it is TypeRef && declared(it) } -> keyAsName(use) ?: everyMember(use.name)
        refs.all { it is PackageRef } -> Resolution.Nothing
        else -> everyMember(use.name)
      }
    }
    return answer(use.name, distinct, certain && outside == null && !unsure)
  }

  private fun declared(type: TypeRef): Boolean =
    topLevel(files(type.view, type.dir, type.unit), type.name).any { it.decl.kind == SymbolKind.TYPE || it.decl.kind == SymbolKind.INTERFACE }

  private fun keyAsName(use: Use): Resolution? {
    val plainUse = Use(use.name, use.start, null, false)
    resolveLocal(symbols, plainUse)?.let { return Resolution.Exact(Target(home.root, from, it)) }
    return plain(plainUse)
  }

  private fun importNamed(file: FileSymbols, name: String): Import? =
    file.imports.firstOrNull { it.alias == name } ?: file.imports.firstOrNull { it.alias == null && goImportName(it.target) == name }

  private fun imported(import: Import): Ref = importedRefs.getOrPut(import.target) { importedNow(import) }

  private fun importedNow(import: Import): Ref {
    val folder = goPackageDir(import.target, modules) { holdsPackage(it) } ?: return OutsideRef(import.target)
    val (view, relative) = locate(folder) ?: return OutsideRef(import.target)
    return PackageRef(view, relative)
  }

  /** What the first name of a chain can be: a local value's type, an import, or a name of the package (each of its declarations). */
  private fun head(name: String, at: Int): List<Ref> {
    val local = resolveLocal(symbols, Use(name, at, null, false))
    if (local != null) {
      return when (local.kind) {
        SymbolKind.IMPORT -> listOfNotNull(importNamed(symbols, name)?.let { imported(it) })
        // A type declared inside a function: its members are not indexed, and it is not the package's type of that name.
        SymbolKind.TYPE, SymbolKind.INTERFACE -> if (local.scope != null) emptyList() else listOf(TypeRef(home, dir, name, unit))
        else -> valueRefs(local.type, homeOrigin, at)
      }
    }
    // A package whose name is not the last element of its path is known by the package clause of its files.
    namedByClause(name)?.let { return listOf(imported(it)) }
    return ownTop(name).flatMap {
      when (it.decl.kind) {
        SymbolKind.TYPE, SymbolKind.INTERFACE -> listOf(TypeRef(home, dir, name, unit))
        SymbolKind.FUNCTION, SymbolKind.METHOD -> noMembers()
        else -> valueRefs(it.decl.type, originOf(it.file, unit), -1)
      }
    }.let { followed(it) }
  }

  private val homeOrigin = Origin(home, dir, symbols, unit)

  private fun originOf(file: GoFileAt, unit: String?) = Origin(file.view, file.path.substringBeforeLast('/', ""), file.symbols, unit)

  /** A function, not called, has no members: nothing it leads to is known. */
  private fun noMembers(): List<Ref> {
    unsure = true
    return emptyList()
  }

  /** The types a value's [type] as its declaration states it means, at [at] where it is the file's own (a type switch's guard). */
  private fun valueRefs(type: String?, origin: Origin, at: Int): List<Ref> = typed(type, origin, at).flatMap { refsOf(it, at) }

  private fun refsOf(typed: Typed, at: Int): List<Ref> {
    val type = typed.type
    if (type.startsWith("[]") || type.startsWith("map[")) return noMembers()
    val origin = typed.origin
    // A type declared inside a function: its members are not indexed, and it is not the package's type of that name.
    if (origin.file === symbols && at >= 0 && '.' !in type && resolveLocal(symbols, Use(type, at, null, false))?.scope != null) return emptyList()
    return typeRefs(type, origin.view, origin.folder, origin.file, origin.unit)
  }

  /** How deep a call's result or a range's element is being worked out: past [DERIVE_DEPTH] nothing more is followed. */
  private var deriving = 0

  /** The types written for a value: its own when it is a type's name, else what its call, range or type switch gives. */
  private fun typed(type: String?, origin: Origin, at: Int): List<Typed> {
    if (type.isNullOrEmpty()) {
      unsure = true
      return emptyList()
    }
    if (type.startsWith(GO_SWITCH)) {
      // Only the file's own guard is read at a place; another file's has no place here.
      val case = if (origin.file !== symbols) null else type.removePrefix(GO_SWITCH).split(';').firstNotNullOfOrNull { part ->
        val from = part.substringBefore('-').toIntOrNull()
        val to = part.substringAfter('-').substringBefore('=').toIntOrNull()
        if (from != null && to != null && '=' in part && at in from..to) part.substringAfter('=') else null
      }
      if (case.isNullOrEmpty()) {
        unsure = true
        return emptyList()
      }
      return listOf(Typed(case, origin))
    }
    if (!type.startsWith(GO_CALL) && !type.startsWith(GO_RANGE)) return listOf(Typed(type, origin))
    if (deriving >= DERIVE_DEPTH) {
      unsure = true
      return emptyList()
    }
    deriving++
    try {
      return derived(type, origin)
    }
    finally {
      deriving--
    }
  }

  /** What a call's result (or a conversion) or a range's key or element is, by [GO_CALL] or [GO_RANGE]. */
  private fun derived(type: String, origin: Origin): List<Typed> {
    val call = type.startsWith(GO_CALL)
    val body = type.removePrefix(if (call) GO_CALL else GO_RANGE)
    val at = body.substringBefore(':').toIntOrNull()
    val chain = body.substringAfter(':').substringBeforeLast('#')
    val position = body.substringAfterLast('#').toIntOrNull()
    if (at == null || position == null || chain.isEmpty()) {
      unsure = true
      return emptyList()
    }
    val out = ArrayList<Typed>()
    for (found in lastOf(chain, at, origin)) {
      val decl = found.decl
      when {
        call && (decl.kind == SymbolKind.TYPE || decl.kind == SymbolKind.INTERFACE) && decl.scope == null && position == 0 -> out += Typed(decl.name, found.origin)
        call && (decl.kind == SymbolKind.FUNCTION || decl.kind == SymbolKind.METHOD) ->
          out += typed(decl.type?.split(',')?.getOrNull(position), found.origin, -1)
        !call && decl.kind in VALUES -> for (value in typed(decl.type, found.origin, if (found.origin.file === symbols) at else -1)) {
          val element = elementsOf(value.type).let { if (value.type.startsWith("[]")) listOf(null) + it else it }.getOrNull(position)
          out += typed(element, value.origin, -1)
        }
        else -> unsure = true
      }
    }
    return out
  }

  /** The declarations the last name of [chain], written at [at] in [origin], means. */
  private fun lastOf(chain: String, at: Int, origin: Origin): List<Found> {
    val parts = chain.split('.')
    val clicked = origin.file === symbols
    if (parts.size == 1) {
      val name = parts[0]
      if (clicked) {
        val local = resolveLocal(symbols, Use(name, at, null, false))
        if (local != null) {
          if (local.kind == SymbolKind.IMPORT) unsure = true
          return if (local.kind == SymbolKind.IMPORT) emptyList() else listOf(Found(local, homeOrigin))
        }
        val own = ownTop(name)
        if (own.isNotEmpty()) return own.map { Found(it.decl, originOf(it.file, unit)) }
        return dotPackages(symbols, name).first.map { Found(it.decl, originOf(it.file, null)) }
      }
      val top = topLevel(files(origin.view, origin.folder, origin.unit), name)
      if (top.isNotEmpty()) return top.map { Found(it.decl, originOf(it.file, origin.unit)) }
      return dotPackages(origin.file, name).first.map { Found(it.decl, originOf(it.file, null)) }
    }
    var refs = if (clicked) head(parts[0], at) else headElsewhere(parts[0], origin)
    for (k in 1 until parts.size - 1) refs = followed(refs.flatMap { step(it, parts[k]) })
    val last = parts.last()
    val out = ArrayList<Found>()
    for (ref in refs) when (ref) {
      is PackageRef -> topLevel(files(ref.view, ref.dir, null), last).mapTo(out) { Found(it.decl, originOf(it.file, null)) }
      is TypeRef -> members(ref, last, 0).mapTo(out) { Found(it.decl, originOf(it.file, unitOf(it.file, ref))) }
      is OutsideRef -> unsure = true
    }
    return out
  }

  /** What the first name of a chain written in another file than the clicked one is: an import of that file, or a name of its package. */
  private fun headElsewhere(name: String, origin: Origin): List<Ref> {
    importNamed(origin.file, name)?.let { return listOf(imported(it)) }
    return topLevel(files(origin.view, origin.folder, origin.unit), name).flatMap {
      when (it.decl.kind) {
        SymbolKind.TYPE, SymbolKind.INTERFACE -> listOf(TypeRef(origin.view, origin.folder, name, origin.unit))
        SymbolKind.FUNCTION, SymbolKind.METHOD -> noMembers()
        else -> valueRefs(it.decl.type, originOf(it.file, origin.unit), -1)
      }
    }.let { followed(it) }
  }

  /** The type a name like `Store` or `store.Store` means, written in a [file] of the package [unit] in [folder] of [view]. */
  private fun typeRefs(type: String?, view: IndexView, folder: String, file: FileSymbols, unit: String?): List<Ref> {
    if (type == null) {
      unsure = true
      return emptyList()
    }
    val dot = type.indexOf('.')
    if (dot < 0) {
      // A type the package does not declare may be one a dot import brings.
      if (file.imports.any { it.alias == "." } && topLevel(files(view, folder, unit), type).none { it.decl.kind == SymbolKind.TYPE || it.decl.kind == SymbolKind.INTERFACE }) {
        val (found, _) = dotPackages(file, type)
        val types = found.filter { it.decl.kind == SymbolKind.TYPE || it.decl.kind == SymbolKind.INTERFACE }
        if (types.isNotEmpty()) return types.map { TypeRef(it.file.view, it.file.path.substringBeforeLast('/', ""), type, null) }.distinctBy { it.view.root to it.dir }
      }
      return listOf(TypeRef(view, folder, type, unit))
    }
    val import = importNamed(file, type.substring(0, dot))
    if (import == null) {
      unsure = true
      return emptyList()
    }
    return when (val ref = imported(import)) {
      is PackageRef -> listOf(TypeRef(ref.view, ref.dir, type.substring(dot + 1), null))
      else -> listOf(ref)
    }
  }

  private fun step(ref: Ref, name: String): List<Ref> = when (ref) {
    is OutsideRef -> listOf(ref)
    is PackageRef -> topLevel(files(ref.view, ref.dir, null), name).flatMap {
      when (it.decl.kind) {
        SymbolKind.TYPE, SymbolKind.INTERFACE -> listOf(TypeRef(ref.view, ref.dir, name, null))
        SymbolKind.FUNCTION, SymbolKind.METHOD -> noMembers()
        else -> valueRefs(it.decl.type, originOf(it.file, null), -1)
      }
    }
    is TypeRef -> members(ref, name, 0).flatMap {
      if (it.decl.kind == SymbolKind.METHOD) noMembers() else valueRefs(it.decl.type, originOf(it.file, unitOf(it.file, ref)), -1)
    }
  }

  /** The package clause to go on with from a member's file: the type's own while it stays in the type's package. */
  private fun unitOf(file: GoFileAt, type: TypeRef): String? =
    if (file.view === type.view && file.path.substringBeforeLast('/', "") == type.dir) type.unit else null

  /** The fields and methods called [name] of a type: its own, else those of the types it embeds or is an alias of. */
  private fun members(type: TypeRef, name: String, depth: Int): List<Member> {
    val all = shared.packageOf(files(type.view, type.dir, type.unit))
    val declarations = all.top[type.name] ?: emptyList()
    val own = ArrayList<Member>()
    // What an interface embeds is no member of it under that name, as a struct's embedded type is.
    val anInterface = declarations.any { it.decl.kind == SymbolKind.INTERFACE }
    for (member in all.owned[type.name] ?: emptyList()) {
      if (member.decl.name == name && !(anInterface && member.decl.kind == SymbolKind.FIELD)) own += member
    }
    // A type declared twice (under build constraints) is each of them: what one embeds counts beside what the other has itself.
    val twice = declarations.count { it.decl.kind == SymbolKind.TYPE || it.decl.kind == SymbolKind.INTERFACE } > 1
    if (twice) unsure = true
    if (own.isNotEmpty() && !twice) return own
    if (depth >= EMBED_DEPTH) {
      // What lies deeper is not looked at, so it is not known either.
      unsure = true
      return own
    }
    val through = ArrayList<Member>(own)
    for (member in all.through[type.name] ?: emptyList()) {
      val file = member.file
      val decl = member.decl
      val inner = decl.type ?: continue
      // A field counts when it is embedded: named as its type is. The type's own declaration counts as what it is another name of.
      if (decl.kind == SymbolKind.FIELD && decl.owner != null && inner.substringAfterLast('.') != decl.name) continue
      for (next in typeRefs(inner, file.view, type.dir, file.symbols, type.unit)) {
        // What an embedded type from outside the roots has is not known: then nothing found beside it is certain.
        if (next !is TypeRef) unsure = true
        if (next !is TypeRef || (next.name == type.name && next.dir == type.dir && next.view === type.view)) continue
        through += members(next, name, depth + 1)
      }
    }
    return through
  }

  /** Every field and method of that name in every root: what is shown when the type before the dot is not known. */
  private fun everyMember(name: String): Resolution? {
    val found = views.flatMap { it.named(name) }.filter { it.decl.owner != null && langOf(it.relative) == Lang.GO }
    return if (found.isEmpty()) null else Resolution.Candidates(name, ordered(found), found.size, byName = true)
  }

  /** Nearest first, and before that: the file's own package, then the packages it imports. */
  private fun ordered(targets: List<Target>): List<Target> {
    val importedDirs = HashSet<Pair<String, String>>()
    for (import in symbols.imports.take(IMPORTS_MAX)) (imported(import) as? PackageRef)?.let { importedDirs += it.view.root to it.dir }
    fun rank(target: Target): Int {
      val folder = target.relative.substringBeforeLast('/', "")
      return when {
        target.root == home.root && folder == dir -> 0
        (target.root to folder) in importedDirs -> 1
        else -> 2
      }
    }
    return nearestFirst(from, targets, home.root).sortedBy { rank(it) }
  }

  private companion object {
    const val MODULES_MAX = 200
    const val IMPORTS_MAX = 100
    const val REFS_MAX = 8
    const val DERIVE_DEPTH = 4
    val VALUES = setOf(SymbolKind.VARIABLE, SymbolKind.CONSTANT, SymbolKind.FIELD, SymbolKind.PARAMETER)
  }
}
