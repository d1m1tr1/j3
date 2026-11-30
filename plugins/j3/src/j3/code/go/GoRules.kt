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
private class TypeRef(val view: IndexView, val dir: String, val name: String) : Ref
private class Member(val file: GoFileAt, val decl: Decl)

private class GoContext(private val views: List<IndexView>, private val from: String, private val symbols: FileSymbols) {
  private val home = views[0]
  private val dir = from.substringBeforeLast('/', "")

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

  /** The files of a folder. [unit] picks one package clause; null takes the package as an importer sees it, without its tests. */
  private fun files(view: IndexView, folder: String, unit: String?, all: Boolean = false): List<GoFileAt> {
    val indexed = goFilesIn(view, folder).mapNotNull { path -> view.file(path)?.let { GoFileAt(view, path, it) } }
    val found = indexed.ifEmpty { vendoredFilesIn(view, folder).mapNotNull { path -> view.vendored(path)?.let { GoFileAt(view, path, it) } } }
    return when {
      all -> found
      unit != null -> found.filter { it.symbols.unit == unit }
      else -> found.filter { !it.path.endsWith("_test.go") && it.symbols.unit?.endsWith("_test") != true }
    }
  }

  private fun target(file: GoFileAt, decl: Decl): Target = Target(file.view.root, file.path, decl)

  private fun ownPackage(): List<GoFileAt> = files(home, dir, symbols.unit ?: "").filter { it.path != from }

  private fun topLevel(files: List<GoFileAt>, name: String): List<Member> {
    val out = ArrayList<Member>()
    for (file in files) for (decl in file.symbols.decls) {
      if (decl.name == name && decl.scope == null && decl.owner == null && decl.kind != SymbolKind.IMPORT) out += Member(file, decl)
    }
    return out
  }

  private fun answer(name: String, found: List<Member>): Resolution? = when (found.size) {
    0 -> null
    1 -> Resolution.Exact(target(found[0].file, found[0].decl))
    else -> found.map { target(it.file, it.decl) }.let { Resolution.Candidates(name, ordered(it), it.size) }
  }

  fun plain(use: Use): Resolution? =
    answer(use.name, topLevel(ownPackage(), use.name)) ?: if (use.name in PREDECLARED) Resolution.Outside(use.name) else null

  fun member(use: Use): Resolution? {
    val qualifier = use.qualifier ?: return everyMember(use.name)
    val parts = qualifier.split('.')
    var at: Ref? = head(parts[0], use.start)
    for (k in 1 until parts.size) at = at?.let { step(it, parts[k]) }
    return when (val ref = at) {
      null -> everyMember(use.name)
      is OutsideRef -> Resolution.Outside(ref.path)
      is PackageRef -> answer(use.name, topLevel(files(ref.view, ref.dir, null), use.name)) ?: Resolution.Nothing
      is TypeRef -> answer(use.name, members(ref, use.name, 0)) ?: everyMember(use.name)
    }
  }

  private fun importNamed(file: FileSymbols, name: String): Import? =
    file.imports.firstOrNull { it.alias == name } ?: file.imports.firstOrNull { it.alias == null && goImportName(it.target) == name }

  private fun imported(import: Import): Ref {
    val folder = goPackageDir(import.target, modules) { holdsPackage(it) } ?: return OutsideRef(import.target)
    val (view, relative) = locate(folder) ?: return OutsideRef(import.target)
    return PackageRef(view, relative)
  }

  /** What the first name of a chain is: a local value, an import, or a name of the package. */
  private fun head(name: String, at: Int): Ref? {
    val local = resolveLocal(symbols, Use(name, at, null, false))
    if (local != null) {
      return when (local.kind) {
        SymbolKind.IMPORT -> importNamed(symbols, name)?.let { imported(it) }
        SymbolKind.TYPE, SymbolKind.INTERFACE -> TypeRef(home, dir, name)
        else -> typeRef(local.type, home, dir, symbols)
      }
    }
    // A package whose name is not the last element of its path is known by the package clause of its files.
    for (import in symbols.imports) {
      if (import.alias != null) continue
      val ref = imported(import) as? PackageRef ?: continue
      if (files(ref.view, ref.dir, null).firstOrNull()?.symbols?.unit == name) return ref
    }
    val found = topLevel(ownPackage(), name).firstOrNull() ?: return null
    return when (found.decl.kind) {
      SymbolKind.TYPE, SymbolKind.INTERFACE -> TypeRef(home, dir, name)
      else -> typeRef(found.decl.type, home, dir, found.file.symbols)
    }
  }

  /** The type a name like `Store` or `store.Store` means, written in a file of [folder] of [view]. */
  private fun typeRef(type: String?, view: IndexView, folder: String, file: FileSymbols): Ref? {
    if (type == null) return null
    val dot = type.indexOf('.')
    if (dot < 0) return TypeRef(view, folder, type)
    val import = importNamed(file, type.substring(0, dot)) ?: return null
    return when (val ref = imported(import)) {
      is PackageRef -> TypeRef(ref.view, ref.dir, type.substring(dot + 1))
      else -> ref
    }
  }

  private fun step(ref: Ref, name: String): Ref? = when (ref) {
    is OutsideRef -> ref
    is PackageRef -> topLevel(files(ref.view, ref.dir, null), name).firstOrNull()?.let {
      if (it.decl.kind == SymbolKind.TYPE || it.decl.kind == SymbolKind.INTERFACE) TypeRef(ref.view, ref.dir, name)
      else typeRef(it.decl.type, ref.view, ref.dir, it.file.symbols)
    }
    is TypeRef -> members(ref, name, 0).firstOrNull()?.let { typeRef(it.decl.type, it.file.view, it.file.path.substringBeforeLast('/', ""), it.file.symbols) }
  }

  /** The fields and methods called [name] of a type: its own, else those of the types it embeds or is an alias of. */
  private fun members(type: TypeRef, name: String, depth: Int): List<Member> {
    val all = files(type.view, type.dir, null, all = true)
    val own = ArrayList<Member>()
    for (file in all) for (decl in file.symbols.decls) if (decl.owner == type.name && decl.name == name && decl.scope == null) own += Member(file, decl)
    if (own.isNotEmpty() || depth >= EMBED_DEPTH) return own
    val through = ArrayList<Member>()
    for (file in all) for (decl in file.symbols.decls) {
      val inner = decl.type ?: continue
      val embedded = decl.owner == type.name && decl.kind == SymbolKind.FIELD && inner.substringAfterLast('.') == decl.name
      val alias = decl.owner == null && decl.scope == null && decl.kind == SymbolKind.TYPE && decl.name == type.name
      if (!embedded && !alias) continue
      val next = typeRef(inner, file.view, type.dir, file.symbols) as? TypeRef ?: continue
      if (next.name == type.name && next.dir == type.dir && next.view === type.view) continue
      through += members(next, name, depth + 1)
    }
    return through
  }

  /** Every field and method of that name in every root: what is shown when the type before the dot is not known. */
  private fun everyMember(name: String): Resolution? {
    val found = views.flatMap { it.named(name) }.filter { it.decl.owner != null && langOf(it.relative) == Lang.GO }
    return if (found.isEmpty()) null else Resolution.Candidates(name, ordered(found), found.size)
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
  }
}
