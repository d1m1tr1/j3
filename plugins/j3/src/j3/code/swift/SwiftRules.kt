package j3.code.swift

import j3.code.CrossFile
import j3.code.Decl
import j3.code.FileSymbols
import j3.code.IndexView
import j3.code.Lang
import j3.code.Resolution
import j3.code.SymbolKind
import j3.code.Target
import j3.code.TokKind
import j3.code.Use
import j3.code.langOf
import j3.code.nearestFirst
import j3.code.resolveLocal
import j3.code.swiftLocalRivals
import j3.code.safeRelative

private val TARGET_KINDS = setOf("target", "executableTarget", "testTarget", "macro", "plugin")

/**
 * The targets a `Package.swift` declares, each with its folder relative to the manifest: the `path:` it states, else
 * `Sources/<name>` (`Tests/<name>` for a test target). A folder that leaves the package is dropped. Nothing of the
 * manifest is run: only `.target(name: "…", path: "…")` and its like are read, with plain strings.
 */
fun swiftModules(packageSwift: String): Map<String, String> {
  val tokens = swiftLex(packageSwift).tokens.filter { it.kind != TokKind.COMMENT && it.kind != TokKind.SEMI }
  val out = LinkedHashMap<String, String>()
  fun word(i: Int): String = packageSwift.substring(tokens[i].start, tokens[i].end)
  fun punct(i: Int, c: Char): Boolean = i < tokens.size && tokens[i].kind == TokKind.PUNCT && tokens[i].end - tokens[i].start == 1 && packageSwift[tokens[i].start] == c
  fun plain(i: Int): String? {
    if (i >= tokens.size || tokens[i].kind != TokKind.STRING) return null
    val text = word(i)
    if (text.length < 2 || text.length > 400 || text[0] != '"' || text[text.length - 1] != '"') return null
    val inner = text.substring(1, text.length - 1)
    // Only a string that is the whole value: one that is joined to something (`"a" + b`) is not its first part.
    if (i + 1 < tokens.size && !punct(i + 1, ',') && !punct(i + 1, ')')) return null
    return if (inner.indexOf('"') >= 0 || inner.indexOf('\\') >= 0) null else inner
  }
  var i = 0
  while (i + 2 < tokens.size && out.size < TARGETS_MAX) {
    if (punct(i, '.') && tokens[i + 1].kind == TokKind.IDENT && punct(i + 2, '(') && word(i + 1) in TARGET_KINDS) {
      var depth = 0
      var k = i + 2
      var name: String? = null
      var named = false
      var path: String? = null
      var stated = false
      while (k < tokens.size) {
        if (punct(k, '(') || punct(k, '[') || punct(k, '{')) depth++
        else if (punct(k, ')') || punct(k, ']') || punct(k, '}')) {
          if (--depth == 0) break
        }
        else if (depth == 1 && tokens[k].kind == TokKind.IDENT && punct(k + 1, ':')) {
          if (word(k) == "name" && !named) {
            named = true
            name = plain(k + 2)
          }
          else if (word(k) == "path" && !stated) {
            stated = true
            path = plain(k + 2)
          }
        }
        k++
      }
      // A path that is stated in a way that is not read (a raw string, a value put together) is not taken for the usual one: the target is left out.
      if (name != null && name.isNotEmpty() && (path != null || !stated)) {
        val written = path ?: ((when (word(i + 1)) { "testTarget" -> "Tests/"; "plugin" -> "Plugins/"; else -> "Sources/" }) + name)
        val folder = written.trimEnd('/').let { if (it == ".") "" else it.removePrefix("./") }
        if (!written.startsWith("/") && safeRelative(folder)) out.putIfAbsent(name, folder)
      }
      i = k
    }
    i++
  }
  return out
}

private const val TARGETS_MAX = 500
private const val OPTIONAL = "Optional"
private const val MANIFESTS_MAX = 50
private const val FOLDER_NAMES_MAX = 20_000

/** What Swift's own library brings and nearly every file uses: said to be outside whatever the file imports. */
private val SWIFT_STD = setOf(
  "Int", "Int8", "Int16", "Int32", "Int64", "UInt", "UInt8", "UInt16", "UInt32", "UInt64", "Double", "Float", "Bool", "String", "Substring", "Character", "Array",
  "Dictionary", "Set", "Optional", "Void", "Never", "AnyObject", "AnyHashable", "Error", "Result", "Range", "ClosedRange", "Equatable", "Hashable", "Comparable",
  "Codable", "Encodable", "Decodable", "Identifiable", "Sendable", "CaseIterable", "RawRepresentable", "CustomStringConvertible", "CustomDebugStringConvertible",
  "Sequence", "Collection", "IteratorProtocol", "Task", "TaskGroup", "MainActor", "Actor", "AsyncSequence", "AsyncStream", "CheckedContinuation", "Duration",
  "KeyPath", "WritableKeyPath", "ObjectIdentifier", "Mirror", "StaticString", "Unmanaged", "UnsafePointer", "UnsafeMutablePointer", "OptionSet", "Strideable",
  "print", "debugPrint", "dump", "min", "max", "abs", "zip", "stride", "swap", "fatalError", "precondition", "preconditionFailure", "assert", "assertionFailure",
  "type", "sequence", "repeatElement", "readLine", "numericCast", "withExtendedLifetime", "withUnsafePointer", "withUnsafeMutablePointer", "withUnsafeBytes",
  "withCheckedContinuation", "withCheckedThrowingContinuation", "withTaskGroup", "withThrowingTaskGroup", "unsafeBitCast", "isKnownUniquelyReferenced",
)

/**
 * The protocols and raw types of Swift's own library whose members are few and known: a type that takes after one of
 * them alone still has all its other names in the project. Any other type from outside may hold any name.
 */
private val KNOWN_OUTSIDE: Map<String, Set<String>> = mapOf(
  "Equatable" to emptySet(), "Comparable" to emptySet(), "Sendable" to emptySet(), "AnyObject" to emptySet(), "Actor" to emptySet(),
  "Hashable" to setOf("hash", "hashValue"), "Codable" to setOf("encode", "init"), "Encodable" to setOf("encode"), "Decodable" to setOf("init"),
  "Identifiable" to setOf("id"), "CaseIterable" to setOf("allCases"), "Error" to setOf("localizedDescription"),
  "LocalizedError" to setOf("errorDescription", "failureReason", "recoverySuggestion", "helpAnchor", "localizedDescription"),
  "CustomStringConvertible" to setOf("description"), "CustomDebugStringConvertible" to setOf("debugDescription"), "ObservableObject" to setOf("objectWillChange"),
  "String" to setOf("rawValue", "init"), "Int" to setOf("rawValue", "init"), "Int8" to setOf("rawValue", "init"), "Int16" to setOf("rawValue", "init"),
  "Int32" to setOf("rawValue", "init"), "Int64" to setOf("rawValue", "init"), "UInt" to setOf("rawValue", "init"), "UInt8" to setOf("rawValue", "init"),
  "UInt16" to setOf("rawValue", "init"), "UInt32" to setOf("rawValue", "init"), "UInt64" to setOf("rawValue", "init"), "Double" to setOf("rawValue", "init"),
  "Float" to setOf("rawValue", "init"), "Character" to setOf("rawValue", "init"), "CodingKey" to setOf("stringValue", "intValue", "init"),
)

/** The mark before the name of a type from outside that is itself looked into (the roots extend it), not taken after: all its own names are unknown. */
private const val ITSELF = "\u0000"

private fun mayHold(outside: String, name: String): Boolean = outside.startsWith(ITSELF) || (KNOWN_OUTSIDE[outside.substringAfterLast('.')]?.contains(name) ?: true)

/**
 * Whether a call written with the labels [written] (a blank between them, `_` for none, `+` where a closure follows)
 * can be a call of a function declared with [declared] (each label with `:`, `=` for a default, `*` for any number).
 * It leans to yes: where it cannot tell, both declarations stay and the answer is a list.
 */
internal fun swiftLabelsFit(written: String, declared: String): Boolean {
  val args = if (written.isEmpty()) emptyList() else written.split(' ')
  val trailing = args.lastOrNull() == "+"
  val given = if (trailing) args.subList(0, args.size - 1) else args
  val params = if (declared.isEmpty()) emptyList() else declared.split(' ')
  var g = 0
  for (param in params) {
    if (param.isEmpty()) continue
    val flag = param[param.length - 1]
    val label = param.substring(0, param.length - 1)
    if (g < given.size && given[g] == label) {
      g++
      if (flag == '*') while (g < given.size && given[g] == "_") g++
    }
    else if (flag == '=' || flag == '*') continue
    // The closures after the call stand for the parameters that are left.
    else if (trailing && g == given.size) return true
    else return false
  }
  return g == given.size
}

/**
 * Swift across files. A module is a target of a `Package.swift` (its folder); the files of a root that lie in no
 * target are one module. A plain name is a member of the type it stands in (the type's own, its extensions' in
 * any file of the modules seen, then what it inherits), else a name of the file's module, else one a module it
 * imports makes public. Functions of one name are told apart by the labels a call is written with. A member goes
 * to the type of what stands before the dot where the files state it; where they do not, every member of that name
 * is listed. One declaration written under several `#if` branches is a list of build variants. A type from outside
 * the roots may hold any name: what is found beside it is listed, not opened. Nothing is ever inferred from the
 * types of arguments.
 */
object SwiftRules : CrossFile {
  override fun targets(views: List<IndexView>, from: String, symbols: FileSymbols, use: Use): Resolution? {
    if (views.isEmpty()) return null
    return SwiftContext(views, from, symbols, SwiftShared()).ask(use)
  }

  override fun session(): CrossFile = SwiftSession()
}

/** The rules for one search: the context of the file that is being asked about is kept from one use to the next, and the modules for the whole search. */
private class SwiftSession : CrossFile {
  private val shared = SwiftShared()
  private var last: SwiftContext? = null

  override fun targets(views: List<IndexView>, from: String, symbols: FileSymbols, use: Use): Resolution? {
    if (views.isEmpty()) return null
    var context = last
    if (context == null || !context.isFor(views, from, symbols)) {
      context = SwiftContext(views, from, symbols, shared)
      last = context
    }
    return context.ask(use)
  }
}

/** One file with where it is. */
private class SwiftFileAt(val view: IndexView, val path: String, val symbols: FileSymbols)

private class Member(val file: SwiftFileAt, val decl: Decl)

private fun isType(kind: SymbolKind): Boolean = kind == SymbolKind.TYPE || kind == SymbolKind.INTERFACE

private fun isFunction(decl: Decl): Boolean = decl.kind == SymbolKind.FUNCTION || decl.kind == SymbolKind.METHOD

private val MARKS = SWIFT_MARKS.toCharArray()

/** The marks the parser put before a declaration's labels. */
private fun marks(decl: Decl): String = decl.labels?.takeWhile { it in SWIFT_MARKS } ?: ""

/** The names of some files by what they are asked for: those of the file level, the members by their owner's path, and what each owner inherits. */
private class Names {
  val top = HashMap<String, ArrayList<Member>>()
  val owned = HashMap<String, HashMap<String, ArrayList<Member>>>()
  val supers = HashMap<String, ArrayList<Member>>()

  fun add(file: SwiftFileAt) {
    for (decl in file.symbols.decls) {
      if (decl.scope != null) continue
      val member = Member(file, decl)
      val owner = decl.owner
      when {
        owner != null && decl.kind == SymbolKind.IMPORT -> supers.getOrPut(owner) { ArrayList() } += member
        owner != null -> owned.getOrPut(owner) { HashMap() }.getOrPut(decl.name) { ArrayList() } += member
        decl.kind != SymbolKind.IMPORT && decl.kind != SymbolKind.PARAMETER -> top.getOrPut(decl.name) { ArrayList() } += member
      }
    }
  }
}

/** One module: a target's files, or the files of a root that lie in no target ([name] null). Its names are read when first asked for. */
private class SwiftModule(val name: String?, val view: IndexView) {
  val paths = ArrayList<String>()
  var mixed = false
  val names: Names by lazy {
    val all = Names()
    for (path in paths) view.file(path)?.let { all.add(SwiftFileAt(view, path, it)) }
    all
  }
}

/** The modules of the roots as one order of views finds them. */
private class SwiftWorld(val views: List<IndexView>) {
  val byName = LinkedHashMap<String, SwiftModule>()
  private val folders = java.util.IdentityHashMap<IndexView, HashMap<String, SwiftModule>>()
  private val rest = java.util.IdentityHashMap<IndexView, SwiftModule>()

  init {
    for (view in views) {
      val targets = HashMap<String, SwiftModule>()
      for (manifest in view.find("Package.swift").take(MANIFESTS_MAX)) {
        val text = view.read(manifest) ?: continue
        val dir = manifest.substringBeforeLast('/', "")
        for ((name, folder) in swiftModules(text)) {
          val module = SwiftModule(name, view)
          val place = if (dir.isEmpty()) folder else if (folder.isEmpty()) dir else "$dir/$folder"
          val there = targets.putIfAbsent(place, module)
          if (there == null) byName.putIfAbsent(name, module)
          else {
            // Two targets in one folder (told apart by lists of sources, which are not read) are one module here, and nothing in it is certain.
            there.mixed = true
            byName.putIfAbsent(name, there)
          }
        }
      }
      folders[view] = targets
      rest[view] = SwiftModule(null, view)
      for (path in view.paths()) if (langOf(path) == Lang.SWIFT) moduleOf(view, path)?.paths?.add(path)
    }
    // The order of the index's paths is not said: the files of a module are gone through in the order of their paths.
    for (targets in folders.values) for (module in targets.values) module.paths.sort()
    for (module in rest.values) module.paths.sort()
  }

  private val folderNames = java.util.IdentityHashMap<IndexView, Set<String>>()

  /** The module of the files of [view] that lie in no target. */
  fun restOf(view: IndexView): SwiftModule? = rest[view]

  /**
   * Whether [name], imported by a file of [view], may be that root's own module: the root has no manifest (an Xcode
   * project's targets are not read), no manifest of the roots declares a module of that name, and the root itself or
   * a folder of its Swift files is called so. It is a guess by name: what is found through it is offered, never opened.
   */
  fun ownModule(view: IndexView, name: String): Boolean {
    val targets = folders[view] ?: return false
    if (targets.isNotEmpty() || byName.containsKey(name) || name.isEmpty()) return false
    if (view.root.trimEnd('/').substringAfterLast('/') == name) return true
    val names = folderNames.getOrPut(view) {
      val all = HashSet<String>()
      for (path in view.paths()) if (langOf(path) == Lang.SWIFT) {
        var end = path.lastIndexOf('/')
        while (end > 0) {
          val from = path.lastIndexOf('/', end - 1)
          if (!all.add(path.substring(from + 1, end)) && all.size > FOLDER_NAMES_MAX) break
          end = from
        }
      }
      all
    }
    return name in names
  }

  /** The module a file of [view] belongs to by its path: the deepest target's folder that holds it, else the root's own. */
  fun moduleOf(view: IndexView, path: String): SwiftModule? {
    val targets = folders[view] ?: return null
    if (targets.isNotEmpty()) {
      var folder = path.substringBeforeLast('/', "")
      while (true) {
        targets[folder]?.let { return it }
        if (folder.isEmpty()) break
        folder = folder.substringBeforeLast('/', "")
      }
    }
    return rest[view]
  }
}

/** What the rules work out of the roots and may keep while the views do not change. */
private class SwiftShared {
  private val worlds = ArrayList<SwiftWorld>()

  fun worldOf(views: List<IndexView>): SwiftWorld {
    for (known in worlds) {
      if (known.views.size == views.size && known.views.indices.all { known.views[it] === views[it] }) return known
    }
    return SwiftWorld(ArrayList(views)).also { worlds += it }
  }
}

private sealed interface Ref

/** A type by its path. [module] is where it is declared; null for a type from outside the roots that the roots extend. */
private class TypeRef(val path: String, val module: SwiftModule?, val decls: List<Member>, val optional: Boolean = false) : Ref

/** [refs] as values that are optional or not: what is asked of an optional one without unwrapping it is Optional's. */
private fun optional(refs: List<Ref>, flag: Boolean): List<Ref> =
  if (refs.none { it is TypeRef && it.optional != flag }) refs else refs.map { if (it is TypeRef && it.optional != flag) TypeRef(it.path, it.module, it.decls, flag) else it }
private class ModuleRef(val module: SwiftModule) : Ref
private class OutsideRef(val what: String) : Ref

/** A file as names are looked up from it: its module, and the modules of the roots it imports (each with whether all of it is seen, as `@testable` makes it). */
private class Ctx(val file: SwiftFileAt, val module: SwiftModule?, val imported: List<Pair<SwiftModule, Boolean>>, val outsideImports: Boolean)

private class SwiftContext(private val views: List<IndexView>, private val from: String, private val symbols: FileSymbols, shared: SwiftShared) {
  private val home = views[0]
  private val world = shared.worldOf(views)
  private val here = SwiftFileAt(home, from, symbols)
  private val hereModule = world.moduleOf(home, from)

  /** The clicked file is asked with the symbols of its text as it is now, which may be newer than the index's. */
  private val fresh = home.file(from) !== symbols
  private val own: Names by lazy { Names().also { it.add(here) } }
  private val contexts = HashMap<String, Ctx>()
  private val hereCtx = ctxOf(here)

  fun isFor(views: List<IndexView>, from: String, symbols: FileSymbols): Boolean = this.views === views && this.from == from && this.symbols === symbols

  /** Set when something that could hold the name is not known. Then nothing is exact. */
  private var lost = false

  /** The members found in protocols and their extensions: what a type has under the same name stands for them. */
  private val fromProtocol = java.util.IdentityHashMap<Member, Boolean>()

  /** How many names have been followed for this click: a type that names itself, or two that name each other, end here. */
  private var followed = 0

  /** The answer for one use; what the use before it found out is forgotten first. */
  fun ask(use: Use): Resolution? {
    lost = hereModule?.mixed == true || hereCtx.imported.any { it.first.mixed }
    followed = 0
    fromProtocol.clear()
    if (!use.member) local(use)?.let { return it }
    return when {
      use.member && use.qualifier == SWIFT_IMPLICIT -> implicit(use)
      use.member -> member(use)
      else -> plain(use)
    }
  }

  /**
   * A name the file's own scopes hold more than once with nothing to choose by ([swiftLocalRivals]): local functions of
   * one name are told apart by the labels of the call where exactly one fits; anything else is a list.
   */
  private fun local(use: Use): Resolution? {
    val rivals = swiftLocalRivals(symbols, use)
    if (rivals.isEmpty()) return null
    val functions = rivals.all { it.kind == SymbolKind.FUNCTION }
    val fitting = if (functions && use.labels != null) rivals.filter { fits(use, it) } else rivals
    val conditional = rivals.any { SWIFT_CONDITIONAL in marks(it) }
    if (functions && use.labels != null && fitting.size == 1 && !conditional) return Resolution.Exact(Target(home.root, from, fitting[0]))
    val shown = fitting.ifEmpty { rivals }.map { Target(home.root, from, it) }
    if (!conditional) return Resolution.Candidates(use.name, shown, shown.size, byName = false)
    // Without the condition the name is what it would be with no local one: a member of the type around it, a name of the modules.
    val beyond = when (val other = implicit(use)) {
      is Resolution.Exact -> listOf(other.target)
      is Resolution.Candidates -> other.targets
      else -> emptyList()
    }
    val all = (shown + beyond).distinctBy { Triple(it.root, it.relative, it.decl.start) }
    // Even one alone is offered, not opened: without the condition the name may be Swift's own or an imported module's, which the roots do not show.
    return Resolution.Candidates(use.name, all, all.size, byName = false, variants = all.size > 1 && beyond.isEmpty() && rivals.all { SWIFT_CONDITIONAL in marks(it) })
  }

  private fun unknown(): List<Ref> {
    lost = true
    return emptyList()
  }

  private fun ctxOf(file: SwiftFileAt): Ctx = contexts.getOrPut(file.view.root + "\u0000" + file.path) {
    val imported = ArrayList<Pair<SwiftModule, Boolean>>()
    var outside = false
    for (import in file.symbols.imports.take(IMPORTS_MAX)) {
      val module = world.byName[import.target]
      // A root without a manifest that is imported by its own name is the file's own module, which is seen whole already.
      if (module == null) outside = outside || !world.ownModule(file.view, import.target)
      else if (imported.none { it.first === module }) imported += module to (import.alias == SWIFT_TESTABLE)
    }
    Ctx(file, world.moduleOf(file.view, file.path), imported, outside)
  }

  // ---- the names of a module, the clicked file's being those of its text

  /** [all] of a module with the clicked file's part of it replaced by what its text declares now ([mine] picks that out of the file's own names). */
  private inline fun merged(module: SwiftModule, all: List<Member>?, mine: (Names) -> List<Member>?): List<Member> {
    if (module !== hereModule || !fresh) return all ?: emptyList()
    val others = all?.filter { !(it.file.view === home && it.file.path == from) } ?: emptyList()
    val now = mine(own) ?: return others
    return others + now
  }

  private fun top(module: SwiftModule, name: String): List<Member> = merged(module, module.names.top[name]) { it.top[name] }

  private fun ownedIn(module: SwiftModule, path: String, name: String): List<Member> = merged(module, module.names.owned[path]?.get(name)) { it.owned[path]?.get(name) }

  private fun supersIn(module: SwiftModule, path: String): List<Member> = merged(module, module.names.supers[path]) { it.supers[path] }

  private fun extends(module: SwiftModule, path: String): Boolean =
    module.names.owned.containsKey(path) || module.names.supers.containsKey(path) || (module === hereModule && fresh && (own.owned.containsKey(path) || own.supers.containsKey(path)))

  /** The names of the file level called [name] that a file sees: its own module's, else those the modules it imports make public. */
  private fun topVisible(ctx: Ctx, name: String): List<Member> {
    val module = ctx.module ?: return emptyList()
    val mine = top(module, name)
    if (mine.isNotEmpty()) return mine
    val out = ArrayList<Member>()
    for ((other, all) in ctx.imported) for (member in top(other, name)) if (all || member.decl.exported) out += member
    return out
  }

  /** The modules whose members of a type the clicked file sees, each with whether all of them are seen: the type's own module, the file's, and those the file imports. */
  private fun seeing(type: TypeRef): List<Pair<SwiftModule, Boolean>> {
    val out = ArrayList<Pair<SwiftModule, Boolean>>(4)
    hereModule?.let { out += it to true }
    for (pair in hereCtx.imported) if (out.none { it.first === pair.first }) out += pair
    val declaring = type.module
    if (declaring != null && out.none { it.first === declaring }) out += declaring to false
    val head = type.path.substringBefore('.')
    // A module that has a type of that name itself extends its own, not this one.
    return out.filter { (module, _) -> module === declaring || top(module, head).none { isType(it.decl.kind) } }
  }

  private fun owned(type: TypeRef, name: String): List<Member> {
    val out = ArrayList<Member>()
    // An extension may name the type with its module before it.
    val full = type.module?.name?.let { it + "." + type.path }
    for ((module, all) in seeing(type)) {
      for (member in ownedIn(module, type.path, name)) if (all || member.decl.exported) out += member
      if (full != null) for (member in ownedIn(module, full, name)) if (all || member.decl.exported) out += member
    }
    return out
  }

  /** The type parameter called [name] of a type, which its extensions see as its body does. */
  private fun genericOf(type: TypeRef, name: String): Member? {
    for (member in type.decls) {
      val at = member.decl.start
      for (decl in member.file.symbols.decls) {
        val scope = decl.scope ?: continue
        if (decl.kind == SymbolKind.TYPE && decl.owner == null && decl.name == name && scope.first == at) return Member(member.file, decl)
      }
    }
    return null
  }

  private fun moduleOf(file: SwiftFileAt): SwiftModule? = world.moduleOf(file.view, file.path)

  private fun typeRefOf(member: Member): TypeRef {
    val decl = member.decl
    return TypeRef(if (decl.owner == null) decl.name else decl.owner + "." + decl.name, moduleOf(member.file), listOf(member))
  }

  /**
   * The members called [name] of a type, by how far up they stand: its own and its extensions' first, then those of
   * what it inherits, conforms to or is another name of, level by level. What of that lies outside the roots is
   * written to [outside] where one is given.
   */
  private fun gather(type: TypeRef, name: String, outside: MutableList<String>? = null): List<List<Member>> {
    val out = ArrayList<ArrayList<Member>>()
    gather(type, name, 0, HashSet(), out, outside)
    return out
  }

  private fun gather(type: TypeRef, name: String, depth: Int, seen: HashSet<String>, out: ArrayList<ArrayList<Member>>, outsideSupers: MutableList<String>?) {
    if (depth > DEPTH_MAX) {
      lost = true
      return
    }
    if (!seen.add(type.path + "\u0000" + System.identityHashCode(type.module))) return
    while (out.size <= depth) out.add(ArrayList())
    val own = owned(type, name)
    out[depth].addAll(own)
    if (type.decls.any { it.decl.kind == SymbolKind.INTERFACE }) for (member in own) fromProtocol[member] = true
    if (type.module == null) outsideSupers?.add(if (depth == 0) ITSELF + type.path else type.path)
    val written = ArrayList<Pair<String, Member>>()
    val full = type.module?.name?.let { it + "." + type.path }
    for ((module, _) in seeing(type)) {
      for (member in supersIn(module, type.path).take(SUPERS_MAX)) member.decl.type?.let { written += it to member }
      if (full != null) for (member in supersIn(module, full).take(SUPERS_MAX)) member.decl.type?.let { written += it to member }
    }
    // What a type is another name of.
    for (member in type.decls) if (member.decl.kind == SymbolKind.TYPE) member.decl.type?.let { if (!it.startsWith("[")) written += it to member }
    for ((named, member) in written.take(SUPERS_MAX)) {
      // What is not known of a type further up does not make what was found nearer uncertain: it is written down as from outside.
      val before = lost
      val refs = typeRefs(named, ctxOf(member.file), member.decl.start)
      lost = before
      if (refs.isEmpty()) outsideSupers?.add(named)
      for (ref in refs) {
        when (ref) {
          is TypeRef -> gather(ref, name, depth + 1, seen, out, outsideSupers)
          is OutsideRef -> outsideSupers?.add(ref.what)
          is ModuleRef -> Unit
        }
      }
    }
  }

  private fun fits(use: Use, decl: Decl): Boolean {
    val written = use.labels ?: return true
    if (decl.kind != SymbolKind.FUNCTION && decl.kind != SymbolKind.METHOD) return true
    val declared = decl.labels ?: return true
    return swiftLabelsFit(written, declared.trimStart(*MARKS))
  }

  /** Those of [found] the call's labels fit; where none does, all of them, and the answer is not certain. */
  private fun byLabels(use: Use, found: List<Member>): Pair<List<Member>, Boolean> {
    if (use.labels == null || found.isEmpty()) return found to true
    val fitting = found.filter { fits(use, it.decl) }
    return if (fitting.isNotEmpty()) fitting to true else found to false
  }

  /** The members a use means among the [levels] of a type: the nearest whose labels fit the call; where no labels are written or none fits, the nearest there are. */
  private fun picked(levels: List<List<Member>>, use: Use, itself: Boolean = false): Pair<List<Member>, Boolean> {
    var index = -1
    var fitting: List<Member> = emptyList()
    if (use.labels != null) {
      for ((at, level) in levels.withIndex()) {
        val here = level.filter { fits(use, it.decl) }
        if (here.isNotEmpty()) {
          index = at
          fitting = here
          break
        }
      }
    }
    if (index < 0) {
      index = levels.indexOfFirst { it.isNotEmpty() }
      if (index < 0) return emptyList<Member>() to true
      if (use.labels != null) return levels[index] to false
      fitting = levels[index]
    }
    var sure = true
    val functions = fitting.filter { isFunction(it.decl) }
    // In an extension that holds under a condition only, it may not be there at all: what stands further up may be the one.
    val conditional = fitting.any { SWIFT_CONSTRAINED in marks(it.decl) }
    // A function beside one of the same labels further up differs from it by the types of its arguments, which are not read;
    // one named without its arguments (`let f = s.run`) may be any of them.
    val called = functions.isNotEmpty()
    if (conditional || called) {
      val rest = levels.drop(index + 1).flatten().filter { fits(use, it.decl) }
      val further = if (conditional) rest
      else {
        val classes = rest.filter { isFunction(it.decl) && !fromProtocol.containsKey(it) }
        val protocols = rest.filter { isFunction(it.decl) && fromProtocol.containsKey(it) }
        // One that overrides stands for the one further up that overrides nothing: where there are two of those, which of them is not known.
        val overloads = functions.any { SWIFT_OVERRIDE !in marks(it.decl) } || classes.count { SWIFT_OVERRIDE !in marks(it.decl) } > 1
        // What a protocol asks for is what the type has. What an extension of a protocol has under those labels may differ by the
        // types of its arguments (`f(_: Int)` asked for and had, `f(_: String)` in the extension), so it is listed beside the type's own.
        val asked = protocols.any { SWIFT_REQUIREMENT in marks(it.decl) }
        val extended = protocols.filter { SWIFT_REQUIREMENT !in marks(it.decl) }
        (if (overloads) classes else emptyList()) + (if (asked) extended else protocols)
      }
      if (further.isNotEmpty()) fitting = fitting + further
      if (conditional) sure = false
    }
    // A type from outside has functions of its own that are not seen: one the roots add under the same name may not be the one.
    if (itself && index == 0 && functions.isNotEmpty()) sure = false
    return fitting to sure
  }

  private fun target(member: Member): Target = Target(member.file.view.root, member.file.path, member.decl)

  private fun answer(name: String, found: List<Member>, certain: Boolean): Resolution {
    val distinct = found.distinctBy { Triple(it.file.view.root, it.file.path, it.decl.start) }
    if (distinct.isEmpty()) return Resolution.Nothing
    if (distinct.size == 1 && certain && !lost) return Resolution.Exact(target(distinct[0]))
    val first = distinct[0].decl
    val variants = distinct.size > 1 && distinct.any { SWIFT_CONDITIONAL in marks(it.decl) } && distinct.all {
      it.decl.name == first.name && it.decl.kind == first.kind && it.decl.owner == first.owner &&
      it.decl.labels?.trimStart(*MARKS).orEmpty() == first.labels?.trimStart(*MARKS).orEmpty()
    }
    return Resolution.Candidates(name, nearestFirst(from, distinct.map { target(it) }, home.root), distinct.size, byName = false, variants = variants)
  }

  // ---- types

  /** The types whose bodies hold the offset [at] of a file, the innermost first; each also by the types its path is written through. */
  private fun enclosing(ctx: Ctx, at: Int): List<TypeRef> {
    val marks = ArrayList<Decl>()
    for (decl in ctx.file.symbols.decls) {
      val scope = decl.scope ?: continue
      if (decl.kind == SymbolKind.PARAMETER && (decl.name == "self" || decl.name == SWIFT_EXTENDED) && decl.type != null && at in scope) marks += decl
    }
    if (marks.isEmpty()) return emptyList()
    marks.sortBy { it.scope!!.last.toLong() - it.scope.first }
    val paths = LinkedHashSet<String>()
    for (mark in marks.take(ENCLOSING_MAX)) {
      var path = mark.type!!
      while (true) {
        paths += path
        val dot = path.lastIndexOf('.')
        if (dot < 0) break
        path = path.substring(0, dot)
      }
    }
    return paths.take(ENCLOSING_MAX).map { refOfPath(it, ctx) }
  }

  /** The type a path written in a file names, each part a type declared in the one before it; a first part that the roots do not declare is a type from outside. */
  private fun refOfPath(path: String, ctx: Ctx): TypeRef {
    val parts = path.split('.')
    var found = topVisible(ctx, parts[0]).filter { isType(it.decl.kind) }
    if (found.isEmpty() && parts.size > 1) {
      // An extension may name the type with its module before it (`extension Core.Note`).
      val named = world.byName[parts[0]]
      if (named != null && ctx.file.symbols.imports.any { it.target == parts[0] }) {
        val all = ctx.imported.firstOrNull { it.first === named }?.second == true || named === ctx.module
        var inside = top(named, parts[1]).filter { isType(it.decl.kind) && (all || it.decl.exported) }
        var walked = parts[1]
        for (part in parts.drop(2)) {
          if (inside.isEmpty()) break
          inside = owned(TypeRef(walked, named, emptyList()), part).filter { isType(it.decl.kind) && (all || it.decl.exported) }
          walked += ".$part"
        }
        // A type the module does not make public, or does not have: nothing found through it is certain.
        if (inside.isEmpty()) lost = true
        return TypeRef(parts.drop(1).joinToString("."), named, inside)
      }
    }
    if (found.isEmpty()) return TypeRef(path, null, emptyList())
    val module = moduleOf(found[0].file)
    var walked = parts[0]
    for (part in parts.drop(1)) {
      found = owned(TypeRef(walked, module, emptyList()), part).filter { isType(it.decl.kind) }
      walked += ".$part"
    }
    return TypeRef(path, module, found)
  }

  private fun declaredAnywhere(name: String): Boolean = views.any { view -> view.named(name).any { it.decl.owner == null && langOf(it.relative) == Lang.SWIFT } }

  /** What a first name is when nothing of the roots answers to it: a module the file imports, a type from outside that the roots extend, a name of Swift's own. */
  private fun beyond(name: String, ctx: Ctx): List<Ref> {
    if (ctx.file.symbols.imports.any { it.target == name }) {
      world.byName[name]?.let { return listOf(ModuleRef(it)) }
      val own = if (world.ownModule(ctx.file.view, name)) world.restOf(ctx.file.view) else null
      if (own == null) return listOf(OutsideRef(name))
      // The root's own module by its name alone: what is found in it is offered, not opened.
      lost = true
      return listOf(ModuleRef(own))
    }
    val probe = TypeRef(name, null, emptyList())
    if (seeing(probe).any { extends(it.first, name) }) return listOf(probe)
    if (name in SWIFT_STD) return listOf(OutsideRef(name))
    if (name[0].isUpperCase() && ctx.outsideImports && !declaredAnywhere(name)) return listOf(OutsideRef(name))
    return unknown()
  }

  /** The types a type's name written at [at] of a file stands for: by the file's own scopes, the types it stands in, its module, what it imports. */
  private fun typeNamed(name: String, ctx: Ctx, at: Int): List<Ref> {
    if (name == "Self") return enclosing(ctx, at).take(1).ifEmpty { unknown() }
    if (swiftLocalRivals(ctx.file.symbols, Use(name, at, null, false)).isNotEmpty()) return unknown()
    val local = resolveLocal(ctx.file.symbols, Use(name, at, null, false))
    if (local != null && isType(local.kind)) return local.type?.let { typeRefs(it, ctx, local.start) } ?: unknown()
    for (type in enclosing(ctx, at)) {
      val nested = gather(type, name).firstOrNull { it.isNotEmpty() }?.filter { isType(it.decl.kind) }
      if (!nested.isNullOrEmpty()) return nested.map { typeRefOf(it) }
      genericOf(type, name)?.let { generic -> return generic.decl.type?.let { typeRefs(it, ctxOf(generic.file), generic.decl.start) } ?: unknown() }
    }
    val found = topVisible(ctx, name).filter { isType(it.decl.kind) }
    if (found.isNotEmpty()) return found.map { typeRefOf(it) }
    return beyond(name, ctx)
  }

  /** What a declaration's stated type stands for: a type's name (`Store`, `Outer.Inner`), or `=` and the chain its value is made by. */
  private fun typeRefs(written: String, ctx: Ctx, at: Int): List<Ref> {
    if (++followed > FOLLOWED_MAX) return unknown()
    if (written.startsWith("=")) return chain(written.substring(1), ctx, at)
    if (written.startsWith(SWIFT_ELEMENT)) return elements(written.substring(SWIFT_ELEMENT.length), ctx, at)
    // An array's own members are Array's, which are not followed: as a value whose type is not known.
    if (written.startsWith("[")) return unknown()
    if (written.endsWith("?")) return optional(typeRefs(written.substring(0, written.length - 1), ctx, at), true)
    val parts = written.split('.')
    var refs = typeNamed(parts[0], ctx, at)
    for (part in parts.drop(1).take(CHAIN_STEPS)) {
      val next = ArrayList<Ref>()
      for (ref in refs.take(REFS_MAX)) {
        when (ref) {
          is OutsideRef -> next += ref
          is ModuleRef -> top(ref.module, part).filter { isType(it.decl.kind) && (it.decl.exported || ref.module === hereModule) }.mapTo(next) { typeRefOf(it) }
          is TypeRef -> gather(ref, part).firstOrNull { it.isNotEmpty() }?.filter { isType(it.decl.kind) }?.mapTo(next) { typeRefOf(it) }
        }
      }
      if (next.isEmpty()) return unknown()
      refs = next
    }
    return refs
  }

  /**
   * What a `for … in` over the chain [written] gives each name: the element of the array the chain's declaration
   * states (`[Note]`), or of the array a type alias of it stands for. Anything else (a call, a sequence of the
   * project's own, an optional) is not known.
   */
  private fun elements(written: String, ctx: Ctx, at: Int): List<Ref> {
    val parts = written.split('.')
    val last = parts.last()
    val found = ArrayList<Pair<Decl, Ctx>>()
    if (parts.size == 1) {
      if (swiftLocalRivals(ctx.file.symbols, Use(last, at, null, false)).isNotEmpty()) return unknown()
      val local = resolveLocal(ctx.file.symbols, Use(last, at, null, false))
      if (local != null) found += local to ctx
      else {
        val members = enclosing(ctx, at).firstNotNullOfOrNull { type -> gather(type, last).firstOrNull { it.isNotEmpty() } } ?: topVisible(ctx, last)
        for (member in members) found += member.decl to ctxOf(member.file)
      }
    }
    else {
      // Walked here rather than by [chain]: a member on the way that stands under a condition makes the whole unknown.
      val first = parts[0]
      if (swiftLocalRivals(ctx.file.symbols, Use(first, at, null, false)).isNotEmpty()) return unknown()
      val local = resolveLocal(ctx.file.symbols, Use(first, at, null, false))
      if (local != null) {
        if (marked(local)) return unknown()
      }
      else {
        val members = enclosing(ctx, at).firstNotNullOfOrNull { type -> gather(type, first).firstOrNull { it.isNotEmpty() } } ?: topVisible(ctx, first)
        if (members.any { marked(it.decl) }) return unknown()
      }
      var refs = head(first, ctx, at)
      for (part in parts.subList(1, parts.size - 1).take(CHAIN_STEPS)) {
        val next = ArrayList<Ref>()
        for (ref in refs.take(REFS_MAX)) {
          if (ref !is TypeRef || ref.optional) return unknown()
          val members = gather(ref, part).firstOrNull { it.isNotEmpty() } ?: return unknown()
          if (members.any { marked(it.decl) }) return unknown()
          for (member in members) next += valueOf(member, false)
        }
        refs = next
      }
      for (ref in refs.take(REFS_MAX)) {
        if (ref !is TypeRef || ref.optional) return unknown()
        for (member in gather(ref, last).firstOrNull { it.isNotEmpty() }.orEmpty()) found += member.decl to ctxOf(member.file)
      }
    }
    if (found.isEmpty()) return unknown()
    // A member of an extension under a condition, or one under `#if`, may not be the one: the constraint is not weighed here.
    if (found.any { (decl, _) -> marked(decl) }) return unknown()
    return found.flatMap { (decl, where) -> if (isType(decl.kind) || isFunction(decl)) unknown() else elementOf(decl.type, where, decl.start, 0) }
  }

  /** Whether [decl] stands under a condition: in an extension with a `where`, or under `#if`. */
  private fun marked(decl: Decl): Boolean = marks(decl).let { SWIFT_CONSTRAINED in it || SWIFT_CONDITIONAL in it }

  private fun elementOf(type: String?, ctx: Ctx, at: Int, depth: Int): List<Ref> {
    if (type == null || depth > ALIAS_DEPTH || type.endsWith("?")) return unknown()
    if (type.startsWith("[") && type.endsWith("]")) return typeRefs(type.substring(1, type.length - 1), ctx, at)
    if (type.startsWith("=") || type.startsWith(SWIFT_ELEMENT)) return unknown()
    // A type alias of an array: `typealias Notes = [Note]`.
    val out = ArrayList<Ref>()
    for (ref in typeRefs(type, ctx, at)) {
      val aliases = (ref as? TypeRef)?.decls?.filter { it.decl.kind == SymbolKind.TYPE && it.decl.type != null }
      if (aliases.isNullOrEmpty() || aliases.size != (ref as TypeRef).decls.size || aliases.any { marked(it.decl) }) return unknown()
      for (alias in aliases) out += elementOf(alias.decl.type, ctxOf(alias.file), alias.decl.start, depth + 1)
    }
    return out.ifEmpty { unknown() }
  }

  /** What a declaration is when a name means it: a type, or the type of a value ([call]: of what it gives when called). */
  private fun valueOf(member: Member, call: Boolean): List<Ref> {
    val decl = member.decl
    if (isType(decl.kind)) return listOf(typeRefOf(member))
    val function = decl.kind == SymbolKind.FUNCTION || decl.kind == SymbolKind.METHOD
    if (function != call) return unknown()
    val type = decl.type ?: return unknown()
    return typeRefs(type, ctxOf(member.file), decl.start)
  }

  /** What the first name of a chain is, written at [at] of a file. */
  private fun head(part: String, ctx: Ctx, at: Int): List<Ref> {
    val call = part.endsWith("()")
    val name = part.removeSuffix("()")
    if (name == "self" || name == "Self") return enclosing(ctx, at).take(1).ifEmpty { unknown() }
    if (name == "super") {
      val type = enclosing(ctx, at).firstOrNull() ?: return unknown()
      val out = ArrayList<Ref>()
      for ((module, _) in seeing(type)) for (member in supersIn(module, type.path).take(SUPERS_MAX)) {
        member.decl.type?.let { out += typeRefs(it, ctxOf(member.file), member.decl.start) }
      }
      return out.ifEmpty { unknown() }
    }
    if (swiftLocalRivals(ctx.file.symbols, Use(name, at, null, false)).isNotEmpty()) return unknown()
    val local = resolveLocal(ctx.file.symbols, Use(name, at, null, false))
    if (local != null) {
      if (isType(local.kind)) return local.type?.let { typeRefs(it, ctx, local.start) } ?: unknown()
      if ((local.kind == SymbolKind.FUNCTION) != call) return unknown()
      return local.type?.let { typeRefs(it, ctx, local.start) } ?: unknown()
    }
    for (type in enclosing(ctx, at)) {
      val members = gather(type, name).firstOrNull { it.isNotEmpty() }
      if (members != null) return members.flatMap { valueOf(it, call) }
      genericOf(type, name)?.let { generic -> return generic.decl.type?.let { typeRefs(it, ctxOf(generic.file), generic.decl.start) } ?: unknown() }
    }
    val found = topVisible(ctx, name)
    if (found.isNotEmpty()) return found.flatMap { valueOf(it, call) }
    return beyond(name, ctx)
  }

  /** One step along a chain: from what stands before a dot to what the name after it is. */
  private fun follow(refs: List<Ref>, step: String): List<Ref> {
    val call = step.endsWith("()")
    val name = step.removeSuffix("()")
    val out = ArrayList<Ref>()
    for (ref in refs.take(REFS_MAX)) {
      when (ref) {
        is OutsideRef -> out += ref
        is ModuleRef -> {
          val found = top(ref.module, name).filter { it.decl.exported || ref.module === hereModule }
          if (found.isEmpty()) unknown()
          for (one in found) out += valueOf(one, call)
        }
        // What is asked of an optional value that is not unwrapped is Optional's own.
        is TypeRef -> if (ref.optional) out += OutsideRef(OPTIONAL)
        else {
          val found = gather(ref, name).firstOrNull { it.isNotEmpty() }
          if (found == null) unknown()
          else for (one in found) out += valueOf(one, call)
        }
      }
    }
    if (refs.size > REFS_MAX) lost = true
    return out
  }

  /** What a chain of names is (`a`, `Store()`, `self.repo?.find()`): a part with `?` or `!` after it is unwrapped there, and one `?` makes the whole optional. [before] says it stands before a dot. */
  private fun chain(written: String, ctx: Ctx, at: Int, before: Boolean = false): List<Ref> {
    val parts = written.split('.')
    var refs: List<Ref> = emptyList()
    var chained = false
    for ((index, part) in parts.take(CHAIN_STEPS).withIndex()) {
      val clean = part.trimEnd('?', '!')
      val unwraps = clean.length < part.length
      refs = if (index == 0) head(clean, ctx, at) else follow(refs, clean)
      if (unwraps) refs = optional(refs, false)
      if (part.indexOf('?', clean.length) >= 0) chained = true
    }
    // Standing before a dot it is asked as it is; as a value it is optional once a `?` chained it, unless its end unwraps it.
    return if (chained && !before && !written.endsWith("!")) optional(refs, true) else refs
  }

  // ---- the three kinds of use

  /** A name after a dot. */
  private fun member(use: Use): Resolution {
    var before = use.qualifier ?: return every(use.name)
    // After a leading dot the type is what the place gives, which the parser read off what stands beside it: it may be another.
    val guessed = before.startsWith(".")
    val unsure = before.startsWith(".?")
    if (guessed) before = before.substring(if (unsure) 2 else 1)
    val refs = chain(before, hereCtx, use.start, before = true)
    if (refs.isEmpty()) return every(use.name)
    val found = ArrayList<Member>()
    var certain = true
    var outside: String? = null
    var gaps = false
    val outsideSupers = ArrayList<String>()
    for (ref in refs.take(REFS_MAX)) {
      // A case written with a leading dot is looked for through an optional; anything else asked of one is Optional's own.
      if (ref is TypeRef && ref.optional && !guessed) {
        if (outside == null) outside = OPTIONAL
        continue
      }
      when (ref) {
        is OutsideRef -> if (outside == null) outside = ref.what
        is ModuleRef -> {
          val (fitting, sure) = byLabels(use, top(ref.module, use.name).filter { it.decl.exported || ref.module === hereModule })
          if (fitting.isEmpty()) gaps = true
          if (!sure) certain = false
          found += fitting
        }
        is TypeRef -> {
          val (fitting, sure) = picked(gather(ref, use.name, outsideSupers), use, ref.module == null)
          if (fitting.isEmpty()) gaps = true
          if (!sure) certain = false
          found += fitting
        }
      }
    }
    if (refs.size > REFS_MAX) lost = true
    if (found.isNotEmpty()) return answer(use.name, found, certain && !gaps && outside == null && !unsure)
    if (outside != null && !gaps) return Resolution.Outside(outside)
    val further = outsideSupers.firstOrNull { mayHold(it, use.name) }
    return when {
      guessed -> every(use.name)
      further != null && !lost -> Resolution.Outside(further.removePrefix(ITSELF))
      // Wholly known and without such a member: there is none.
      !lost && outside == null -> Resolution.Nothing
      else -> every(use.name)
    }
  }

  /** Every member of that name in every root: what is shown when the type before the dot is not known. */
  private fun every(name: String): Resolution = byName(name) { it.decl.owner != null }

  private fun byName(name: String, wanted: (Target) -> Boolean): Resolution {
    val found = views.flatMap { it.named(name) }.filter { langOf(it.relative) == Lang.SWIFT && wanted(it) }
    return if (found.isEmpty()) Resolution.Nothing else Resolution.Candidates(name, nearestFirst(from, found, home.root), found.size, byName = true)
  }

  /** A plain name in a type's body that no local name answers to: a member of the types it stands in, the innermost first; else a name of the modules. */
  private fun implicit(use: Use): Resolution {
    var shadow: String? = null
    for (type in enclosing(hereCtx, use.start)) {
      val outsideSupers = ArrayList<String>()
      val levels = gather(type, use.name, outsideSupers)
      if (levels.any { it.isNotEmpty() }) {
        val (fitting, sure) = picked(levels, use, type.module == null)
        return answer(use.name, fitting, sure)
      }
      genericOf(type, use.name)?.let { return answer(use.name, listOf(it), true) }
      if (shadow == null) shadow = outsideSupers.firstOrNull { mayHold(it, use.name) }
    }
    return named(use, shadow) ?: byName(use.name) { it.decl.owner == null }.let { if (it is Resolution.Nothing && shadow != null) Resolution.Outside(shadow.removePrefix(ITSELF)) else it }
  }

  /**
   * A name of the modules: the file's own, else what an imported one makes public; a module the file imports; a
   * name of Swift's own. [shadow] is a type from outside that a type around the name takes after: it may hold a
   * function or a value of that name, so one found in the modules is then offered, not opened. Null when nothing answers.
   */
  private fun named(use: Use, shadow: String?): Resolution? {
    val name = use.name
    var found = topVisible(hereCtx, name)
    // A function of the file's own module does not hide one an imported module makes public under other types of arguments.
    if (found.isNotEmpty() && found.all { isFunction(it.decl) && moduleOf(it.file) === hereCtx.module }) {
      val beside = ArrayList<Member>()
      for ((other, all) in hereCtx.imported) for (member in top(other, name)) if (isFunction(member.decl) && (all || member.decl.exported)) beside += member
      if (beside.isNotEmpty()) found = found + beside
    }
    if (found.isNotEmpty()) {
      val (fitting, sure) = byLabels(use, found)
      // A type from outside that the name stands in itself may hold a type of that name too; one only taken after, in practice, a function or a value.
      return answer(name, fitting, sure && !(shadow != null && (!name[0].isUpperCase() || shadow.startsWith(ITSELF))))
    }
    symbols.decls.firstOrNull { it.kind == SymbolKind.IMPORT && it.owner == null && it.name == name }?.let { return Resolution.Exact(Target(home.root, from, it)) }
    if (name in SWIFT_STD) return Resolution.Outside(name)
    if (name[0].isUpperCase() && hereCtx.outsideImports && !declaredAnywhere(name)) return Resolution.Outside(name)
    return null
  }

  private fun plain(use: Use): Resolution? {
    val name = use.name
    // `self` gets here in an extension only (in a type's own body the file's scopes answer): it is the type that is extended.
    if (name == "Self" || name == "self") {
      val type = enclosing(hereCtx, use.start).firstOrNull() ?: return Resolution.Nothing
      return if (type.module == null) Resolution.Outside(type.path) else answer(name, type.decls, true)
    }
    if (name == "super" || name[0] == '$') return Resolution.Nothing
    return named(use, null)
  }

  private companion object {
    const val IMPORTS_MAX = 100
    const val DEPTH_MAX = 8
    const val SUPERS_MAX = 50
    const val REFS_MAX = 8
    const val CHAIN_STEPS = 16
    const val ALIAS_DEPTH = 4
    const val FOLLOWED_MAX = 200
    const val ENCLOSING_MAX = 8
  }
}
