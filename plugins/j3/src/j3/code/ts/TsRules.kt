package j3.code.ts

import j3.code.CrossFile
import j3.code.Decl
import j3.code.FileSymbols
import j3.code.IndexView
import j3.code.Lang
import j3.code.Resolution
import j3.code.SymbolKind
import j3.code.Target
import j3.code.fileTarget
import j3.code.MARKUP_USE
import j3.code.Use
import j3.code.css.CssRules
import j3.code.jsonObject
import j3.code.langOf
import j3.code.nearestFirst
import j3.code.resolveLocal
import j3.code.vendoredPath

/** Names the languages and their usual hosts bring: a browser's, Node's, TypeScript's own types, a test runner's. */
private val GLOBALS = setOf(
  "console", "window", "document", "globalThis", "self", "process", "Math", "JSON", "Object", "Array", "String", "Number", "Boolean", "Symbol", "BigInt", "Promise",
  "Map", "Set", "WeakMap", "WeakSet", "WeakRef", "Date", "RegExp", "Error", "TypeError", "RangeError", "SyntaxError", "ReferenceError", "EvalError", "AggregateError",
  "Function", "Reflect", "Proxy", "Intl", "Atomics", "parseInt", "parseFloat", "isNaN", "isFinite", "setTimeout", "clearTimeout", "setInterval", "clearInterval",
  "setImmediate", "clearImmediate", "queueMicrotask", "requestAnimationFrame", "cancelAnimationFrame", "requestIdleCallback", "fetch", "navigator", "location",
  "history", "localStorage", "sessionStorage", "indexedDB", "alert", "confirm", "prompt", "URL", "URLSearchParams", "Headers", "Request", "Response", "FormData",
  "Blob", "File", "FileReader", "AbortController", "AbortSignal", "Event", "CustomEvent", "EventTarget", "Node", "Element", "HTMLElement", "HTMLInputElement",
  "HTMLDivElement", "HTMLFormElement", "HTMLButtonElement", "HTMLAnchorElement", "HTMLImageElement", "HTMLCanvasElement", "SVGElement", "MouseEvent",
  "KeyboardEvent", "PointerEvent", "TouchEvent", "FocusEvent", "InputEvent", "DragEvent", "MutationObserver", "ResizeObserver", "IntersectionObserver",
  "Buffer", "require", "module", "exports", "__dirname", "__filename", "structuredClone", "encodeURIComponent", "decodeURIComponent", "encodeURI", "decodeURI",
  "atob", "btoa", "performance", "crypto", "TextEncoder", "TextDecoder", "WebSocket", "Worker", "Uint8Array", "Uint16Array", "Uint32Array", "Int8Array",
  "Int16Array", "Int32Array", "Float32Array", "Float64Array", "ArrayBuffer", "SharedArrayBuffer", "DataView", "Iterator", "Generator", "Partial", "Required",
  "Readonly", "Record", "Pick", "Omit", "Exclude", "Extract", "NonNullable", "Parameters", "ReturnType", "InstanceType", "Awaited", "ReadonlyArray", "PromiseLike",
  "Iterable", "AsyncIterable", "IterableIterator", "ArrayLike", "ThisType", "Uppercase", "Lowercase", "Capitalize", "JSX", "NodeJS", "arguments", "NaN", "Infinity",
  "describe", "it", "test", "expect", "beforeEach", "afterEach", "beforeAll", "afterAll", "jest", "vi", "Image", "Audio", "CSS", "DOMParser", "XMLHttpRequest",
  "ReadableStream", "WritableStream", "TransformStream", "BroadcastChannel", "MessageChannel", "Notification", "screen", "matchMedia", "getComputedStyle", "eval",
)

/**
 * TypeScript and JavaScript across files. A name an `import` or a `require` brings is what its module exports under
 * that name, the module being found by [moduleFile] and re-exports followed at most five deep. A member goes to the
 * type of what stands before the dot where the files state it (`this`, a stated type, `new X`, a declared result, an
 * object literal a variable is declared with, a namespace, a module), through the type's own members and then what
 * it extends and implements; where the type is not stated every member of that name is listed; where the type is
 * wholly known and has no such member, nothing is. A module that is in no root and a name the language or its host
 * brings are said to be outside. A name of no import is left to be looked for by name, and listed.
 */
object TsRules : CrossFile {
  override fun targets(views: List<IndexView>, from: String, symbols: FileSymbols, use: Use): Resolution? {
    if (views.isEmpty()) return null
    if (use.labels == MARKUP_USE) return CssRules.targets(views, from, symbols, use)
    return TsContext(views, from, symbols, TsShared()).ask(use)
  }

  override fun session(): CrossFile = TsSession()
}

/** The rules for one search: the context of the file that is being asked about is kept from one use to the next, and what was read of the roots for the whole search. */
private class TsSession : CrossFile {
  private val shared = TsShared()
  private var last: TsContext? = null

  override fun targets(views: List<IndexView>, from: String, symbols: FileSymbols, use: Use): Resolution? {
    if (views.isEmpty()) return null
    if (use.labels == MARKUP_USE) return CssRules.targets(views, from, symbols, use)
    var context = last
    if (context == null || !context.isFor(views, from, symbols)) {
      context = TsContext(views, from, symbols, shared)
      last = context
    }
    return context.ask(use)
  }
}

/** What the rules read of the roots and may keep while the views do not change. Everything here is the same for whichever use asks. */
private class TsShared {
  val configs = java.util.IdentityHashMap<IndexView, Map<String, TsPaths>>()
  val packages = java.util.IdentityHashMap<IndexView, Map<String, String>>()

  /** The module a specifier names, by the view, the file it is written in, the specifier and whether a `require` asks; empty where it names none. */
  val modules = java.util.IdentityHashMap<IndexView, HashMap<Triple<String, String, Boolean>, java.util.Optional<Place>>>()
}

/** A file of a root, and a declaration in one. */
private open class Place(val view: IndexView, val path: String, val symbols: FileSymbols)
private class Found(view: IndexView, path: String, symbols: FileSymbols, val decl: Decl) : Place(view, path, symbols)

private sealed interface Ref
private class ModuleRef(val module: Place) : Ref
private class TypeRef(val found: Found) : Ref
private class OutsideRef(val what: String) : Ref

private fun isType(kind: SymbolKind): Boolean = kind == SymbolKind.TYPE || kind == SymbolKind.INTERFACE

private fun relative(specifier: String): Boolean = specifier == "." || specifier == ".." || specifier.startsWith("./") || specifier.startsWith("../")

private class TsContext(private val views: List<IndexView>, private val from: String, private val symbols: FileSymbols, private val shared: TsShared) {
  private val home = views[0]
  private val here = Place(home, from, symbols)

  fun isFor(views: List<IndexView>, from: String, symbols: FileSymbols): Boolean = this.views === views && this.from == from && this.symbols === symbols

  /** The answer for one use; what the use before it found out is forgotten first. */
  fun ask(use: Use): Resolution? {
    lost = false
    untyped = false
    outsideSuper = null
    followed = 0
    passedFrom = null
    if (use.labels == TS_MODULE_PATH || use.labels == TS_REQUIRED_PATH) return path(use)
    return if (use.member) member(use) else plain(use)
  }

  /** A module's specifier: the file it names, at line 1; a package that is in no root is outside. */
  private fun path(use: Use): Resolution {
    val module = moduleOf(here, use.name, use.labels == TS_REQUIRED_PATH) ?: return missing(use.name)
    return Resolution.Exact(fileTarget(module.view, module.path))
  }

  /** Set when something that could hold the name is not known: a type that is not stated, a re-export too deep, a name that is not exported. Then nothing is exact. */
  private var lost = false

  /** Set when the value's type is not stated at all. */
  private var untyped = false

  /** What a type takes members from and lies outside the roots. */
  private var outsideSuper: String? = null

  /** How many names have been followed for this click: a type that names itself, or two that name each other, end here. */
  private var followed = 0

  /** A module outside the roots that a module on the way passes a name on from. */
  private var passedFrom: String? = null

  private fun target(found: Found): Target = Target(found.view.root, found.path, found.decl)
  private fun key(found: Found): Triple<String, String, Int> = Triple(found.view.root, found.path, found.decl.start)

  private fun answer(name: String, found: List<Found>, certain: Boolean, byName: Boolean = false): Resolution {
    val distinct = found.distinctBy { key(it) }
    return when {
      distinct.isEmpty() -> Resolution.Nothing
      distinct.size == 1 && certain -> Resolution.Exact(target(distinct[0]))
      else -> Resolution.Candidates(name, nearestFirst(from, distinct.map { target(it) }, home.root), distinct.size, byName)
    }
  }

  private fun unknown(): List<Ref> {
    lost = true
    untyped = true
    return emptyList()
  }

  // ---- modules

  private fun folderOf(path: String): String = path.substringBeforeLast('/', "")

  /** The config files of a root: every `tsconfig.json` and `jsconfig.json`, and what they extend inside the root. */
  private fun configsOf(view: IndexView): Map<String, TsPaths> = shared.configs.getOrPut(view) {
    val out = LinkedHashMap<String, TsPaths>()
    for (name in listOf("tsconfig.json", "jsconfig.json")) {
      for (path in view.find(name).take(CONFIGS_MAX)) view.read(path)?.let { tsPaths(it) }?.let { out[path] = it }
    }
    var round = out.entries.map { it.key to it.value }
    var depth = 0
    while (round.isNotEmpty() && depth++ < 5 && out.size < CONFIGS_MAX * 3) {
      val next = ArrayList<Pair<String, TsPaths>>()
      for ((path, config) in round) {
        val parent = config.extends ?: continue
        if (!relative(parent)) continue
        val named = joinInside(folderOf(path), parent) ?: continue
        val file = if (named.endsWith(".json")) named else "$named.json"
        if (file in out) continue
        val read = view.read(file)?.let { tsPaths(it) } ?: continue
        out[file] = read
        next += file to read
      }
      round = next
    }
    out
  }

  /** The packages of a root by their names: the folders its `package.json` names as workspaces, else every folder with a named `package.json`. The root's own is not among them. */
  private fun packagesOf(view: IndexView): Map<String, String> = shared.packages.getOrPut(view) {
    val named = LinkedHashMap<String, String>()
    for (path in view.find("package.json").take(PACKAGES_MAX)) {
      val folder = folderOf(path)
      if (folder.isEmpty()) continue
      val name = view.read(path)?.let { jsonObject(it) }?.get("name") as? String ?: continue
      named.putIfAbsent(name, folder)
    }
    val allowed = view.read("package.json")?.let { workspaceDirs(it, named.values.toList()) }.orEmpty().toSet()
    if (allowed.isEmpty()) named else named.filterValues { it in allowed }
  }

  private fun exists(view: IndexView, path: String): Boolean =
    view.file(path) != null || (vendoredPath(path) && path.substringAfterLast('/') in view.list(folderOf(path)))

  /** The module a specifier written in [file] names, when it is a file of that root. */
  private fun moduleOf(file: Place, specifier: String, required: Boolean = false): Place? =
    shared.modules.getOrPut(file.view) { HashMap() }.getOrPut(Triple(file.path, specifier, required)) { java.util.Optional.ofNullable(moduleNow(file, specifier, required)) }.orElse(null)

  private fun moduleNow(file: Place, specifier: String, required: Boolean): Place? {
    val view = file.view
    val path = moduleFile(file.path, specifier, tsConfigFor(file.path, configsOf(view)), packagesOf(view), { exists(view, it) }, { view.read(it) }, required) ?: return null
    val parsed = view.file(path) ?: (if (vendoredPath(path)) view.vendored(path) else null) ?: return null
    return Place(view, path, parsed)
  }

  /** A module not found: a path or a package's own `#` name that leads nowhere is nothing, a package's name is outside. */
  private fun missing(specifier: String): Resolution = if (relative(specifier) || specifier.startsWith("#")) Resolution.Nothing else Resolution.Outside(specifier)

  /** What a file brings in under [name]: the module's specifier ([first]), the name it has there ([second]), and whether a `require` brought it. */
  private class Brought(val first: String, val second: String, val required: Boolean)

  private fun binding(file: FileSymbols, name: String): Brought? {
    val import = file.imports.lastOrNull { it.alias != TS_EXPORT && it.alias != TS_EXPORT_ALL && name in it.names } ?: return null
    return Brought(import.target, import.names.getValue(name), import.required)
  }

  private fun level(file: Place, name: String): List<Found> {
    val out = ArrayList<Found>()
    for (decl in file.symbols.decls) {
      if (decl.name == name && decl.scope == null && decl.owner == null && decl.kind != SymbolKind.IMPORT) out += Found(file.view, file.path, file.symbols, decl)
    }
    return out
  }

  /** What [module] exports as [name]: through its export lists, its exported declarations, what it passes on from other modules. */
  private fun exports(module: Place, name: String, depth: Int = 0, seen: HashSet<String> = HashSet()): List<Found> {
    if (depth > EXPORTS_DEPTH) {
      lost = true
      return emptyList()
    }
    if (!seen.add(module.view.root + "\u0000" + module.path + "\u0000" + name)) return emptyList()
    val out = ArrayList<Found>()
    // Said by name it is that export and no other: where the module it comes from is not in the roots, nothing else is looked at.
    var said = false
    for (import in module.symbols.imports) {
      if (import.alias != TS_EXPORT) continue
      val local = import.names[name] ?: continue
      var specifier = import.target
      var imported = local
      var required = false
      if (specifier.isEmpty()) {
        val own = level(module, local)
        if (own.isNotEmpty()) {
          out += own
          continue
        }
        // A name the module itself brought in and passes on.
        val brought = binding(module.symbols, local) ?: continue
        specifier = brought.first
        imported = brought.second
        required = brought.required
      }
      said = true
      if (imported == "*") continue
      val next = moduleOf(module, specifier, required)
      if (next != null) out += exports(next, imported, depth + 1, seen)
      else {
        lost = true
        if (!relative(specifier) && !specifier.startsWith("#") && passedFrom == null) passedFrom = specifier
      }
    }
    if (out.isNotEmpty() || said) return out
    for (found in level(module, name)) if (found.decl.exported || name == TS_DEFAULT) out += found
    if (out.isNotEmpty() || name == TS_DEFAULT) return out
    for (import in module.symbols.imports) {
      if (import.alias != TS_EXPORT_ALL) continue
      val next = moduleOf(module, import.target)
      if (next != null) out += exports(next, name, depth + 1, seen)
      // All that a module which is not in the roots passes on may hold the name too: what is found beside it is not certain.
      else lost = true
    }
    if (out.isNotEmpty()) return out
    // Declared there and not exported in a way that is read here: offered, not opened.
    val hidden = level(module, name)
    if (hidden.isNotEmpty()) lost = true
    return hidden
  }

  /** A name of a module as one writes `module.name`: what it exports, or a member of what it exports whole (`module.exports = x`). */
  private fun ofModule(module: Place, name: String): List<Found> {
    // A CSS module (`import styles from './x.module.css'`): `styles.name` is that stylesheet's class.
    if (module.symbols.lang == Lang.CSS) {
      val classes = CssRules.moduleClass(module.view, module.path, module.symbols, name)
      if (!classes.certain) lost = true
      return classes.targets.map { Found(module.view, module.path, module.symbols, it.decl) }
    }
    val direct = exports(module, name)
    if (direct.isNotEmpty()) return direct
    val out = ArrayList<Found>()
    for (whole in exports(module, TS_DEFAULT)) {
      for (ref in valueOf(whole, false)) if (ref is TypeRef) out += members(ref.found, name, 0, HashSet())
    }
    return out
  }

  // ---- types and members

  /** What a declaration is when a name means it: a module, a type, or the type of a value ([call]: of what it gives when called). */
  private fun valueOf(found: Found, call: Boolean): List<Ref> {
    val decl = found.decl
    return when {
      decl.kind == SymbolKind.IMPORT -> {
        if (call) return unknown()
        val import = found.symbols.imports.lastOrNull { it.alias == decl.name } ?: return unknown()
        val specifier = import.target
        val module = moduleOf(found, specifier, import.required)
        if (module != null) listOf(ModuleRef(module)) else if (relative(specifier) || specifier.startsWith("#")) unknown() else listOf(OutsideRef(specifier))
      }
      isType(decl.kind) -> if (call) unknown() else listOf(TypeRef(found))
      (decl.kind == SymbolKind.FUNCTION || decl.kind == SymbolKind.METHOD) != call -> unknown()
      else -> {
        val type = decl.type ?: return unknown()
        if (type == TS_OBJECT) listOf(TypeRef(found)) else types(type, found, decl.start)
      }
    }
  }

  /** What the name [name], written at [at] of [file], is: by the file's scopes, then what it imports, then what the language brings. */
  private fun named(name: String, file: Place, at: Int, call: Boolean, type: Boolean = false, value: Boolean = false): List<Ref> {
    // Where a type is asked for, a type of that name comes before a value of it.
    val local = (if (type) resolveLocal(file.symbols, Use(name, at, null, false, SymbolKind.TYPE)) else null) ?: resolveLocal(file.symbols, Use(name, at, null, false))
    // An interface is no value: where a value is asked for (`new A`), the value of that name is another declaration, not followed here.
    if (local != null && value) {
      // Several things of one name (a value beside a type's other name): which of them the value is, is not followed here.
      var sameName = 0
      for (decl in file.symbols.decls) {
        val scope = decl.scope
        if (decl.name == name && decl.owner == null && (scope == null || at in scope)) sameName++
      }
      if (local.kind == SymbolKind.INTERFACE || sameName > 1) return unknown()
    }
    if (local != null) return valueOf(Found(file.view, file.path, file.symbols, local), call)
    val brought = binding(file.symbols, name)
    if (brought != null) {
      val module = moduleOf(file, brought.first, brought.required) ?: return if (relative(brought.first) || brought.first.startsWith("#")) unknown() else listOf(OutsideRef(brought.first))
      // A CSS module's default import is the stylesheet's classes; a named one is one class's name, a string.
      if (module.symbols.lang == Lang.CSS) return if (call || brought.second != TS_DEFAULT) unknown() else listOf(ModuleRef(module))
      val found = exports(module, brought.second)
      if (found.isEmpty()) return unknown()
      return found.flatMap { valueOf(it, call) }
    }
    return if (name in GLOBALS) listOf(OutsideRef(name)) else unknown()
  }

  /** The types a written type's name (`Repo`, `ns.Repo`) stands for, written at [at] of [file]. */
  private fun types(written: String, file: Place, at: Int, value: Boolean = false): List<Ref> {
    if (++followed > FOLLOWED_MAX) return unknown()
    // A value kept from `new X` is of what the value X makes, not of a type of that name.
    if (written.startsWith("new ")) return types(written.substring(4), file, at, value = true)
    val parts = written.split('.')
    var refs = named(parts[0], file, at, false, type = parts.size == 1 && !value, value = value && parts.size == 1)
    for (part in parts.drop(1).take(CHAIN_STEPS)) refs = follow(refs, part)
    return refs
  }

  /** Whether [member] stands in [of] and not in another declaration of that name in the file: names of the file level are one (they merge), a local one is itself. */
  private fun belongs(of: Found, member: Decl, sameName: List<Decl>): Boolean {
    if (sameName.size <= 1) return true
    var nearest: Decl? = null
    for (decl in sameName) if (decl.start <= member.start && (nearest == null || decl.start > nearest.start || (decl.start == nearest.start && decl.scope != null))) nearest = decl
    if (nearest == null) return false
    return if (of.decl.scope == null) nearest.scope == null else nearest.start == of.decl.start
  }

  /** The members called [name] of a type or of an object with members: its own, else those of what it extends, implements or is another name of. */
  private fun members(of: Found, name: String, depth: Int, seen: HashSet<Triple<String, String, Int>>): List<Found> {
    if (depth > DEPTH_MAX) {
      lost = true
      return emptyList()
    }
    if (!seen.add(key(of))) return emptyList()
    val file = of.symbols
    val owner = of.decl.name
    var sameName = file.decls.filter { it.name == owner && it.kind != SymbolKind.IMPORT && it.kind != SymbolKind.PARAMETER && it.owner == null && (isType(it.kind) || it.type == TS_OBJECT) }
    // Declarations of the file level merge into one: then every member under that name is its member, and none needs to be told apart.
    if (of.decl.scope == null && sameName.all { it.scope == null }) sameName = emptyList()
    else if (sameName.size > SAME_MAX) {
      lost = true
      sameName = emptyList()
    }
    val own = ArrayList<Found>()
    val supers = ArrayList<Decl>()
    for (decl in file.decls) {
      if (decl.owner != owner || decl.scope != null || !belongs(of, decl, sameName)) continue
      if (decl.kind == SymbolKind.IMPORT) supers += decl
      else if (decl.name == name) own += Found(of.view, of.path, file, decl)
    }
    if (own.isNotEmpty()) return own
    val through = ArrayList<Found>()
    val written = ArrayList<Pair<String, Int>>()
    for (decl in supers.take(SUPERS_MAX)) decl.type?.let { written += it to decl.start }
    // What a type is another name of, or a type parameter is bound by.
    val made = of.decl.type
    if (isType(of.decl.kind) && made != null && made != TS_OBJECT && written.none { it.first == made }) written += made to of.decl.start
    if (written.isEmpty() && isType(of.decl.kind) && of.decl.scope != null && sameName.size <= 1 && file.decls.none { it.owner == owner }) {
      // A type parameter with no bound: nothing is known of it.
      lost = true
      untyped = true
    }
    for ((type, at) in written) {
      for (ref in types(type, of, at)) {
        when (ref) {
          is TypeRef -> through += members(ref.found, name, depth + 1, seen)
          is OutsideRef -> {
            lost = true
            if (outsideSuper == null) outsideSuper = ref.what
          }
          is ModuleRef -> lost = true
        }
      }
    }
    return through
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
          val found = ofModule(ref.module, name)
          if (found.isEmpty()) unknown()
          for (one in found) out += valueOf(one, call)
        }
        is TypeRef -> {
          val found = members(ref.found, name, 0, HashSet())
          if (found.isEmpty()) unknown()
          for (one in found) out += valueOf(one, call)
        }
      }
    }
    if (refs.size > REFS_MAX) lost = true
    return out
  }

  private fun head(written: String, at: Int): List<Ref> {
    // After `new` stands a value: a class, or a variable that holds one, which is not followed.
    if (written.startsWith("new ")) return types(written.substring(4), here, at, value = true)
    val call = written.endsWith("()")
    val name = written.removeSuffix("()")
    if (name == "this" || name == "super") {
      if (call) return unknown()
      val self = resolveLocal(symbols, Use("this", at, null, false)) ?: return unknown()
      val type = self.type ?: return unknown()
      val owner = symbols.decls.firstOrNull { it.start == self.start && it.name == type && it.kind != SymbolKind.PARAMETER && it.kind != SymbolKind.IMPORT } ?: return unknown()
      val found = Found(home, from, symbols, owner)
      if (name == "this") return listOf(TypeRef(found))
      val parent = owner.type ?: return unknown()
      return types(parent, here, owner.start)
    }
    return named(name, here, at, call)
  }

  /** A name after a dot, a name inside an import's braces, an attribute of a JSX component. */
  fun member(use: Use): Resolution {
    if (use.name == "this" && use.qualifier == null) {
      // `this` itself: the class or object it is, where that is known.
      val owner = head("this", use.start).singleOrNull() as? TypeRef ?: return Resolution.Nothing
      return Resolution.Exact(target(owner.found))
    }
    val before = use.qualifier ?: return every(use.name)
    if (before.startsWith("import(") && before.endsWith(")")) {
      val specifier = before.substring(7, before.length - 1)
      val module = moduleOf(here, specifier) ?: return missing(specifier)
      return exported(use.name, exports(module, use.name))
    }
    var refs: List<Ref>
    val steps: List<String>
    if (before.startsWith("require(")) {
      var close = before.indexOf(").")
      if (close < 0) close = before.length - 1
      val specifier = before.substring(8, maxOf(8, close))
      val module = moduleOf(here, specifier, required = true) ?: return missing(specifier)
      refs = listOf(ModuleRef(module))
      steps = if (close + 2 < before.length) before.substring(close + 2).split('.') else emptyList()
    }
    else {
      val start = if (before.startsWith("new ")) 4 else 0
      val parts = before.substring(start).split('.')
      refs = head(before.substring(0, start) + parts[0], use.start)
      steps = parts.drop(1)
    }
    for (step in steps.take(CHAIN_STEPS)) refs = follow(refs, step)
    if (refs.isEmpty()) return every(use.name)
    val found = ArrayList<Found>()
    var outside: String? = null
    var gaps = false
    for (ref in refs.take(REFS_MAX)) {
      val here = when (ref) {
        is OutsideRef -> {
          if (outside == null) outside = ref.what
          continue
        }
        is ModuleRef -> ofModule(ref.module, use.name)
        is TypeRef -> members(ref.found, use.name, 0, HashSet())
      }
      if (here.isEmpty()) gaps = true
      found += here
    }
    if (refs.size > REFS_MAX) lost = true
    if (found.isNotEmpty()) return answer(use.name, found, !lost && !gaps && outside == null)
    if (outside != null && !gaps) return Resolution.Outside(outside)
    val beyond = outsideSuper
    return when {
      beyond != null && !untyped -> Resolution.Outside(beyond)
      // Wholly known and without such a member: there is none.
      !lost && outside == null -> Resolution.Nothing
      else -> every(use.name)
    }
  }

  /** The answer for a name a module exports: what was found, or the module outside the roots it is passed on from. */
  private fun exported(name: String, found: List<Found>): Resolution {
    val beyond = passedFrom
    return if (found.isEmpty() && beyond != null) Resolution.Outside(beyond) else answer(name, found, !lost)
  }

  /** Every member of that name in every root: what is shown when the type before the dot is not known. */
  private fun every(name: String): Resolution {
    val found = ArrayList<Found>()
    for (view in views) {
      for (target in view.named(name)) {
        val lang = langOf(target.relative)
        if (target.decl.owner == null || (lang != Lang.TS && lang != Lang.JS)) continue
        val file = view.file(target.relative) ?: continue
        found += Found(view, target.relative, file, target.decl)
      }
    }
    return answer(name, found, certain = false, byName = true)
  }

  /** A plain name the file's own scopes do not hold: what an import brings, or what the language does; else it is left to be found by name. */
  fun plain(use: Use): Resolution? {
    if (use.name == "this") return Resolution.Nothing
    val brought = binding(symbols, use.name)
    if (brought != null) {
      val module = moduleOf(here, brought.first, brought.required) ?: return missing(brought.first)
      return exported(use.name, exports(module, brought.second))
    }
    return if (use.name in GLOBALS) Resolution.Outside(use.name) else null
  }

  private companion object {
    const val CONFIGS_MAX = 50
    const val PACKAGES_MAX = 200
    const val EXPORTS_DEPTH = 5
    const val DEPTH_MAX = 8
    const val SUPERS_MAX = 50
    const val REFS_MAX = 8
    const val CHAIN_STEPS = 16
    const val FOLLOWED_MAX = 200
    const val SAME_MAX = 64
  }
}
