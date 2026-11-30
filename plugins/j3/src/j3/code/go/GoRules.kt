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
  return if (decl.kind == SymbolKind.IMPORT || decl.kind == SymbolKind.TYPE || decl.kind == SymbolKind.INTERFACE) null else decl.type
}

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
    val context = GoContext(views, from, symbols)
    return if (use.member) context.member(use) else context.plain(use)
  }
}

/** One file of a package with where it is. */
private class GoFileAt(val view: IndexView, val path: String, val symbols: FileSymbols)

private sealed interface Ref
private class PackageRef(val view: IndexView, val dir: String) : Ref
private class OutsideRef(val path: String) : Ref

/** A type by its package and name. [unit] is the package clause it is looked for under; null takes the package as an importer sees it. */
private class TypeRef(val view: IndexView, val dir: String, val name: String, val unit: String?) : Ref
private class Member(val file: GoFileAt, val decl: Decl)

private class GoContext(private val views: List<IndexView>, private val from: String, private val symbols: FileSymbols) {
  private val home = views[0]
  private val dir = from.substringBeforeLast('/', "")
  private val unit = symbols.unit ?: ""

  /** Set when a reading of what stands before the dot was lost: a declaration that states no type, or more readings than are followed. Then nothing is exact. */
  private var unsure = false

  private fun followed(refs: List<Ref>): List<Ref> {
    if (refs.size > REFS_MAX) unsure = true
    return refs.take(REFS_MAX)
  }

  private val modules: Map<String, GoModule> by lazy {
    val found = ArrayList<Pair<String, GoModule>>()
    for (view in views) {
      for (path in view.find("go.mod").take(MODULES_MAX)) {
        val module = view.read(path)?.let { goModule(it) } ?: continue
        found += under(view.root, path.substringBeforeLast('/', "")) to module
      }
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

  private fun holdsPackage(absolute: String): Boolean {
    val (view, folder) = locate(absolute) ?: return false
    return goFilesIn(view, folder).isNotEmpty() || vendoredFilesIn(view, folder).isNotEmpty()
  }

  /** The files of one package of a folder. [unit] picks a package clause; null takes the package as an importer sees it, without its tests. */
  private fun files(view: IndexView, folder: String, unit: String?): List<GoFileAt> {
    val indexed = goFilesIn(view, folder).mapNotNull { path -> view.file(path)?.let { GoFileAt(view, path, it) } }
    val found = indexed.ifEmpty { vendoredFilesIn(view, folder).mapNotNull { path -> view.vendored(path)?.let { GoFileAt(view, path, it) } } }
    return if (unit != null) found.filter { it.symbols.unit == unit }
    else found.filter { !it.path.endsWith("_test.go") && it.symbols.unit?.endsWith("_test") != true }
  }

  private fun target(file: GoFileAt, decl: Decl): Target = Target(file.view.root, file.path, decl)

  private fun ownPackage(): List<GoFileAt> = files(home, dir, unit).filter { it.path != from }

  private fun topLevel(files: List<GoFileAt>, name: String): List<Member> {
    val out = ArrayList<Member>()
    for (file in files) for (decl in file.symbols.decls) {
      if (decl.name == name && decl.scope == null && decl.owner == null && decl.kind != SymbolKind.IMPORT) out += Member(file, decl)
    }
    return out
  }

  private fun answer(name: String, found: List<Member>, certain: Boolean = true): Resolution? = when {
    found.isEmpty() -> null
    found.size == 1 && certain -> Resolution.Exact(target(found[0].file, found[0].decl))
    else -> found.map { target(it.file, it.decl) }.let { Resolution.Candidates(name, ordered(it), it.size) }
  }

  /** The file's own imports come before the package's names of other files: Go's file scope lies inside the package's. */
  fun plain(use: Use): Resolution? =
    qualifierImport(use.name) ?: answer(use.name, topLevel(ownPackage(), use.name)) ?: if (use.name in PREDECLARED) Resolution.Outside(use.name) else null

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

  private fun declared(type: TypeRef): Boolean = files(type.view, type.dir, type.unit).any { file ->
    file.symbols.decls.any { it.name == type.name && it.scope == null && it.owner == null && (it.kind == SymbolKind.TYPE || it.kind == SymbolKind.INTERFACE) }
  }

  private fun keyAsName(use: Use): Resolution? {
    val plainUse = Use(use.name, use.start, null, false)
    resolveLocal(symbols, plainUse)?.let { return Resolution.Exact(Target(home.root, from, it)) }
    return plain(plainUse)
  }

  private fun importNamed(file: FileSymbols, name: String): Import? =
    file.imports.firstOrNull { it.alias == name } ?: file.imports.firstOrNull { it.alias == null && goImportName(it.target) == name }

  private fun imported(import: Import): Ref {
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
        else -> {
          val type = local.type
          if (type != null && '.' !in type && resolveLocal(symbols, Use(type, at, null, false))?.scope != null) emptyList()
          else typeRefs(type, home, dir, symbols, unit)
        }
      }
    }
    // A package whose name is not the last element of its path is known by the package clause of its files.
    namedByClause(name)?.let { return listOf(imported(it)) }
    return topLevel(ownPackage(), name).flatMap {
      if (it.decl.kind == SymbolKind.TYPE || it.decl.kind == SymbolKind.INTERFACE) listOf(TypeRef(home, dir, name, unit))
      else typeRefs(it.decl.type, home, dir, it.file.symbols, unit)
    }.let { followed(it) }
  }

  /** The type a name like `Store` or `store.Store` means, written in a [file] of the package [unit] in [folder] of [view]. */
  private fun typeRefs(type: String?, view: IndexView, folder: String, file: FileSymbols, unit: String?): List<Ref> {
    if (type == null) {
      unsure = true
      return emptyList()
    }
    val dot = type.indexOf('.')
    if (dot < 0) return listOf(TypeRef(view, folder, type, unit))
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
      if (it.decl.kind == SymbolKind.TYPE || it.decl.kind == SymbolKind.INTERFACE) listOf(TypeRef(ref.view, ref.dir, name, null))
      else typeRefs(it.decl.type, ref.view, ref.dir, it.file.symbols, null)
    }
    is TypeRef -> members(ref, name, 0).flatMap { typeRefs(it.decl.type, it.file.view, it.file.path.substringBeforeLast('/', ""), it.file.symbols, unitOf(it.file, ref)) }
  }

  /** The package clause to go on with from a member's file: the type's own while it stays in the type's package. */
  private fun unitOf(file: GoFileAt, type: TypeRef): String? =
    if (file.view === type.view && file.path.substringBeforeLast('/', "") == type.dir) type.unit else null

  /** The fields and methods called [name] of a type: its own, else those of the types it embeds or is an alias of. */
  private fun members(type: TypeRef, name: String, depth: Int): List<Member> {
    val all = files(type.view, type.dir, type.unit)
    val own = ArrayList<Member>()
    // What an interface embeds is no member of it under that name, as a struct's embedded type is.
    val anInterface = all.any { file -> file.symbols.decls.any { it.name == type.name && it.scope == null && it.owner == null && it.kind == SymbolKind.INTERFACE } }
    for (file in all) for (decl in file.symbols.decls) {
      if (decl.owner == type.name && decl.name == name && decl.scope == null && !(anInterface && decl.kind == SymbolKind.FIELD)) own += Member(file, decl)
    }
    // A type declared twice (under build constraints) is each of them: what one embeds counts beside what the other has itself.
    val twice = all.sumOf { file -> file.symbols.decls.count { it.name == type.name && it.scope == null && it.owner == null && (it.kind == SymbolKind.TYPE || it.kind == SymbolKind.INTERFACE) } } > 1
    if (twice) unsure = true
    if (own.isNotEmpty() && !twice) return own
    if (depth >= EMBED_DEPTH) {
      // What lies deeper is not looked at, so it is not known either.
      unsure = true
      return own
    }
    val through = ArrayList<Member>(own)
    for (file in all) for (decl in file.symbols.decls) {
      val inner = decl.type ?: continue
      val embedded = decl.owner == type.name && decl.kind == SymbolKind.FIELD && inner.substringAfterLast('.') == decl.name
      val alias = decl.owner == null && decl.scope == null && decl.kind == SymbolKind.TYPE && decl.name == type.name
      if (!embedded && !alias) continue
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
  }
}
