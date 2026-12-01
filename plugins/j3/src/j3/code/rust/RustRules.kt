package j3.code.rust

import j3.code.CrossFile
import j3.code.Decl
import j3.code.FileSymbols
import j3.code.IndexView
import j3.code.Lang
import j3.code.Resolution
import j3.code.SymbolKind
import j3.code.Target
import j3.code.Use
import j3.code.langOf
import j3.code.nearestFirst
import j3.code.resolveLocal
import j3.code.rustBlockRivals

// ---- Cargo.toml: the little of TOML a manifest's names need.

/** A dependency as a manifest states it: by [path] (relative to the manifest's folder), taken from the workspace, and the package's own name. */
data class CargoDep(val path: String?, val workspace: Boolean, val packageName: String)

/** A package: its [name], its library's own [libName] and [libPath] where `[lib]` states them, and its dependencies by the name the code uses (`-` kept). */
data class CargoPackage(val name: String?, val libName: String?, val libPath: String?, val deps: Map<String, CargoDep>)

private sealed interface TomlValue
private data class TomlString(val value: String) : TomlValue
private data class TomlBool(val value: Boolean) : TomlValue
private data class TomlArray(val items: List<TomlValue>) : TomlValue
private data class TomlTable(val entries: Map<String, TomlValue>) : TomlValue
private data object TomlOther : TomlValue

/** One `key = value` of a manifest: the table it stands in and its key, each as its dotted parts. */
private class TomlEntry(val table: List<String>, val key: List<String>, val value: TomlValue)

private const val TOML_MAX = 1_000_000
private const val TOML_DEPTH = 8

/** The entries of a TOML text, read without fail: what cannot be read is passed over to the end of its line. */
private fun tomlEntries(text: String): List<TomlEntry> {
  val s = if (text.length > TOML_MAX) text.substring(0, TOML_MAX) else text
  val out = ArrayList<TomlEntry>()
  var table: List<String> = emptyList()
  var i = 0
  val n = s.length

  fun skipBlank(lines: Boolean) {
    while (i < n) {
      val c = s[i]
      if (c == ' ' || c == '\t' || c == '\r' || (lines && c == '\n')) i++
      else if (c == '#') {
        while (i < n && s[i] != '\n') i++
      }
      else break
    }
  }

  fun lineEnd() {
    while (i < n && s[i] != '\n') i++
  }

  fun quoted(): String {
    val quote = s[i]
    val out = StringBuilder()
    i++
    while (i < n && s[i] != quote && s[i] != '\n') {
      if (quote == '"' && s[i] == '\\' && i + 1 < n) {
        val e = s[i + 1]
        val digits = if (e == 'u') 4 else if (e == 'U') 8 else 0
        if (digits > 0) {
          val code = s.substring(i + 2, minOf(n, i + 2 + digits)).takeIf { it.length == digits }?.toIntOrNull(16)
          if (code != null && Character.isValidCodePoint(code)) out.appendCodePoint(code) else out.append('\uFFFD')
          i += 2 + digits
          continue
        }
        out.append(when (e) { 'n' -> '\n'; 't' -> '\t'; 'r' -> '\r'; 'b' -> '\b'; 'f' -> '\u000C'; '"', '\\' -> e; else -> '\uFFFD' })
        i += 2
      }
      else out.append(s[i++])
    }
    if (i < n && s[i] == quote) i++
    return out.toString()
  }

  fun keyParts(stop: Char): List<String> {
    val parts = ArrayList<String>()
    while (i < n) {
      skipBlank(false)
      if (i >= n) break
      val c = s[i]
      if (c == '"' || c == '\'') parts += quoted()
      else {
        val from = i
        while (i < n && (s[i].isLetterOrDigit() || s[i] == '_' || s[i] == '-')) i++
        if (i == from) break
        parts += s.substring(from, i)
      }
      skipBlank(false)
      if (i < n && s[i] == '.') i++ else break
    }
    skipBlank(false)
    if (i < n && s[i] == stop) i++ else return emptyList()
    return parts
  }

  fun value(depth: Int): TomlValue {
    skipBlank(false)
    if (i >= n) return TomlOther
    val c = s[i]
    return when {
      c == '"' || c == '\'' -> TomlString(quoted())
      c == '[' && depth < TOML_DEPTH -> {
        i++
        val items = ArrayList<TomlValue>()
        while (i < n) {
          skipBlank(true)
          if (i >= n || s[i] == ']') break
          val before = i
          items += value(depth + 1)
          skipBlank(true)
          if (i < n && s[i] == ',') i++
          else if (i < n && s[i] != ']') {
            if (i == before) i++
          }
        }
        if (i < n && s[i] == ']') i++
        TomlArray(items)
      }
      c == '{' && depth < TOML_DEPTH -> {
        i++
        val entries = LinkedHashMap<String, TomlValue>()
        while (i < n && s[i] != '\n') {
          skipBlank(false)
          if (i >= n || s[i] == '}') break
          val before = i
          val key = keyParts('=')
          if (key.isEmpty()) {
            if (i == before) i++
            continue
          }
          entries[key.joinToString(".")] = value(depth + 1)
          skipBlank(false)
          if (i < n && s[i] == ',') i++
        }
        if (i < n && s[i] == '}') i++
        TomlTable(entries)
      }
      s.startsWith("true", i) -> {
        i += 4
        TomlBool(true)
      }
      s.startsWith("false", i) -> {
        i += 5
        TomlBool(false)
      }
      else -> {
        while (i < n && s[i] != '\n' && s[i] != ',' && s[i] != '}' && s[i] != ']') i++
        TomlOther
      }
    }
  }

  while (i < n) {
    skipBlank(true)
    if (i >= n) break
    if (s[i] == '[') {
      i++
      if (i < n && s[i] == '[') i++
      val parts = keyParts(']')
      if (i < n && s[i] == ']') i++
      table = parts
      lineEnd()
      continue
    }
    val before = i
    val key = keyParts('=')
    if (key.isEmpty()) {
      if (i == before) i++
      lineEnd()
      continue
    }
    out += TomlEntry(table, key, value(0))
    lineEnd()
  }
  return out
}

private fun strings(value: TomlValue): List<String> = (value as? TomlArray)?.items?.mapNotNull { (it as? TomlString)?.value } ?: emptyList()

/** Whether a folder written in a manifest stays inside the manifest's folder: relative, with no step up. */
private fun inside(folder: String): Boolean =
  folder.isNotEmpty() && !folder.startsWith("/") && folder.indexOf('\\') < 0 && folder.split('/').none { it == ".." }

/** The members of the workspace a manifest declares, as written (a `*` is kept); one that would leave its folder is dropped. */
fun cargoMembers(cargoToml: String): List<String> {
  val out = ArrayList<String>()
  for (entry in tomlEntries(cargoToml)) {
    val whole = entry.table + entry.key
    if (whole == listOf("workspace", "members")) out += strings(entry.value).filter { inside(it) }
  }
  return out
}

private val DEPENDENCY_TABLES = setOf("dependencies", "dev-dependencies", "build-dependencies")

/** The dependencies of a manifest's entries, wherever it writes them: `[dependencies]`, `[target.'…'.dependencies]`, `[dependencies.x]`, `x.path = …`; under [prefix] when it is given. */
private fun dependencies(entries: List<TomlEntry>, prefix: List<String>): Map<String, CargoDep> {
  val raw = LinkedHashMap<String, LinkedHashMap<String, TomlValue>>()
  for (entry in entries) {
    val whole = entry.table + entry.key
    val nameAt = when {
      prefix.isNotEmpty() -> if (whole.size > prefix.size && whole.subList(0, prefix.size) == prefix) prefix.size else continue
      whole.size >= 2 && whole[0] in DEPENDENCY_TABLES -> 1
      whole.size >= 4 && whole[0] == "target" && whole[2] in DEPENDENCY_TABLES -> 3
      else -> continue
    }
    val name = whole[nameAt]
    val rest = whole.subList(nameAt + 1, whole.size)
    val fields = raw.getOrPut(name) { LinkedHashMap() }
    when {
      rest.isEmpty() -> when (val value = entry.value) {
        is TomlTable -> fields.putAll(value.entries)
        else -> fields["version"] = value
      }
      rest.size == 1 -> fields[rest[0]] = entry.value
    }
  }
  return raw.mapValues { (name, fields) ->
    val path = (fields["path"] as? TomlString)?.value
    val workspace = (fields["workspace"] as? TomlBool)?.value == true
    val packageName = (fields["package"] as? TomlString)?.value ?: name
    CargoDep(path, workspace, packageName)
  }
}

/** The package a manifest declares, or null when it has no `[package]` (a workspace's own manifest). */
fun cargoPackage(cargoToml: String): CargoPackage? {
  val entries = tomlEntries(cargoToml)
  var hasPackage = false
  var name: String? = null
  var libName: String? = null
  var libPath: String? = null
  for (entry in entries) {
    val whole = entry.table + entry.key
    if (whole.firstOrNull() == "package") hasPackage = true
    if (whole == listOf("package", "name")) name = (entry.value as? TomlString)?.value
    if (whole == listOf("lib", "name")) libName = (entry.value as? TomlString)?.value
    if (whole == listOf("lib", "path")) libPath = (entry.value as? TomlString)?.value?.takeIf { inside(it) }
  }
  if (!hasPackage) return null
  return CargoPackage(name, libName, libPath, dependencies(entries, emptyList()))
}

/** The dependencies a workspace's manifest declares for its members to take (`[workspace.dependencies]`). */
fun cargoWorkspaceDeps(cargoToml: String): Map<String, CargoDep> = dependencies(tomlEntries(cargoToml), listOf("workspace", "dependencies"))

// ---- modules and files

private fun folderOf(path: String): String = path.substringBeforeLast('/', "")

private fun under(folder: String, rest: String): String = if (folder.isEmpty()) rest else if (rest.isEmpty()) folder else "$folder/$rest"

private const val CARGO = "Cargo.toml"

/**
 * The root file of the crate [from] belongs to, by where it stands in its package (the nearest folder above it with a
 * `Cargo.toml`): itself for `src/lib.rs`, `src/main.rs`, `build.rs`, `src/bin/x.rs` and a file directly in `tests`,
 * `examples` or `benches`; `src/bin/x/main.rs` for a file under `src/bin/x/`; for any other file under `src/` the
 * library ([libPath]) when there is one, else `src/main.rs`. Null where none of these holds.
 */
internal fun rustCrateRoot(from: String, exists: (String) -> Boolean, libPath: String? = null): String? {
  var folder = folderOf(from)
  var guard = 0
  while (!exists(under(folder, CARGO))) {
    if (folder.isEmpty() || guard++ > 64) return null
    folder = folderOf(folder)
  }
  val rel = if (folder.isEmpty()) from else from.removePrefix("$folder/")
  val lib = libPath ?: "src/lib.rs"
  val parts = rel.split('/')
  return when {
    rel == lib || rel == "src/main.rs" || rel == "build.rs" -> from
    parts.size == 3 && parts[0] == "src" && parts[1] == "bin" -> from
    parts.size == 2 && parts[0] in setOf("tests", "examples", "benches") -> from
    parts.size >= 4 && parts[0] == "src" && parts[1] == "bin" -> under(folder, "src/bin/${parts[2]}/main.rs").takeIf { exists(it) }
    parts.size >= 2 && parts[0] == "src" -> under(folder, lib).takeIf { exists(it) } ?: under(folder, "src/main.rs").takeIf { exists(it) }
    else -> null
  }
}

/** The module path of [file] in the crate whose root is [root] by the folders it stands in (`a/b.rs` and `a/b/mod.rs` are `a::b`); null when it lies outside the root's folder. */
internal fun rustModulePath(root: String, file: String): List<String>? {
  if (file == root) return emptyList()
  val base = folderOf(root)
  val rel = if (base.isEmpty()) file else if (file.startsWith("$base/")) file.substring(base.length + 1) else return null
  if (!rel.endsWith(".rs")) return null
  val parts = rel.removeSuffix(".rs").split('/').toMutableList()
  if (parts.last() == "mod") parts.removeAt(parts.size - 1)
  if (parts.isEmpty() || parts.any { it.isEmpty() || it == "." || it == ".." }) return null
  return parts
}

/** The file of the module at [modulePath] in the crate whose root is [root]: the root itself, else `a/b.rs`, else `a/b/mod.rs`, beside the root. */
internal fun rustModuleFileIn(root: String, modulePath: List<String>, exists: (String) -> Boolean): String? {
  if (modulePath.isEmpty()) return root
  val base = under(folderOf(root), modulePath.joinToString("/"))
  return "$base.rs".takeIf { exists(it) } ?: "$base/mod.rs".takeIf { exists(it) }
}

/**
 * The file of the module [path] leads to from the module of the file [from]: `crate` is the crate's root, `super` the
 * module above, `self` this one, any other name a module declared by `mod name;` in the one before it, whose file is
 * `name.rs` or `name/mod.rs` in the folder that module's children live in. Null when a file is missing, the path
 * climbs above the crate, or [from] lies in no package [exists] knows. A module written in place or moved by
 * `#[path]` is the rules' to follow, not this function's.
 */
fun rustModuleFile(from: String, path: List<String>, exists: (String) -> Boolean): String? {
  val root = rustCrateRoot(from, exists) ?: return null
  val current = rustModulePath(root, from)?.toMutableList() ?: return null
  for (segment in path) {
    when (segment) {
      "crate" -> current.clear()
      "self" -> Unit
      "super" -> if (current.isEmpty()) return null else current.removeAt(current.size - 1)
      else -> {
        if (segment.isEmpty() || segment == "." || segment == ".." || segment.any { it == '/' || it == '\\' }) return null
        current += segment
      }
    }
  }
  return rustModuleFileIn(root, current, exists)
}

// ---- the rules

private val PRIMITIVES = setOf(
  "bool", "char", "str", "u8", "u16", "u32", "u64", "u128", "usize", "i8", "i16", "i32", "i64", "i128", "isize", "f32", "f64",
)

private val PRELUDE = setOf(
  "Option", "Some", "None", "Result", "Ok", "Err", "Vec", "String", "Box", "ToString", "ToOwned", "Clone", "Copy", "Default", "Drop", "Eq",
  "PartialEq", "Ord", "PartialOrd", "Iterator", "IntoIterator", "Extend", "FromIterator", "Fn", "FnMut", "FnOnce", "Send", "Sync", "Sized",
  "Unpin", "AsRef", "AsMut", "Into", "From", "TryFrom", "TryInto", "DoubleEndedIterator", "ExactSizeIterator", "drop", "Debug", "Hash",
)

private val STD_MACROS = setOf(
  "println", "print", "eprintln", "eprint", "format", "vec", "panic", "assert", "assert_eq", "assert_ne", "debug_assert", "debug_assert_eq",
  "debug_assert_ne", "write", "writeln", "todo", "unimplemented", "unreachable", "matches", "dbg", "include", "include_str", "include_bytes",
  "env", "option_env", "concat", "stringify", "cfg", "line", "file", "column", "module_path", "format_args", "compile_error", "thread_local",
)

private val STD_CRATES = setOf("std", "core", "alloc", "proc_macro", "test")

private const val DEPTH_MAX = 12
private const val REFS_MAX = 16
private const val CARGO_MAX = 500

/**
 * Rust across files, by Rust's own rules for names: a plain name is the module's (its items, what it imports by name,
 * then what its globs bring), then a crate it depends on, then the standard prelude; a path goes from `crate`,
 * `self`, `super`, `Self`, a name of the module or a crate through modules (files found as [rustModuleFile] says,
 * modules written in place), `pub use` re-exports and globs, to an item or an associated item of a type; a member
 * after a dot goes to the type the file states for what stands before it, its fields, its own methods, then the
 * methods of the traits it implements (an implementation's own, else the trait's default). A one-word macro is the
 * last `macro_rules!` before it in the file, else as a path. Whatever cannot be followed (a type not stated, a glob
 * from outside, a module moved by `#[path]`) leaves no answer certain: the name is then listed, never opened.
 */
object RustRules : CrossFile {
  override fun targets(views: List<IndexView>, from: String, symbols: FileSymbols, use: Use): Resolution? {
    if (views.isEmpty()) return null
    return rustAnswer(views, from, symbols, use, RustShared(views), RustBudget(RUST_STEPS_MAX))
  }

  override fun session(): CrossFile = RustSession()
}

/**
 * The answer for [use], and where its file belongs to both the library and the binary of a package (both declare
 * its module), the answer in either crate: one place when both agree, else what both give as a list.
 */
private fun rustAnswer(views: List<IndexView>, from: String, symbols: FileSymbols, use: Use, shared: RustShared, budget: RustBudget): Resolution? {
  val first = RustContext(views, from, symbols, shared, budget, preferMain = false)
  val one = first.ask(use)
  // One budget for the click: when it ran out anywhere, nothing found is said, whatever either crate gave.
  if (budget.spent) return Resolution.Nothing
  if (!first.ambiguous) return one
  val other = RustContext(views, from, symbols, shared, budget, preferMain = true).ask(use)
  if (budget.spent) return Resolution.Nothing
  if (one == other) return one
  fun targets(found: Resolution?): List<Target> = when (found) {
    is Resolution.Exact -> listOf(found.target)
    is Resolution.Candidates -> found.targets
    else -> emptyList()
  }
  val all = (targets(one) + targets(other)).distinctBy { Triple(it.root, it.relative, it.decl.start) }
  return if (all.isEmpty()) null else Resolution.Candidates(use.name, nearestFirst(from, all, views[0].root), all.size)
}

private class RustSession : CrossFile {
  private var shared: RustShared? = null

  override fun targets(views: List<IndexView>, from: String, symbols: FileSymbols, use: Use): Resolution? {
    if (views.isEmpty()) return null
    var known = shared
    if (known == null || !known.isFor(views)) {
      known = RustShared(views)
      shared = known
    }
    return rustAnswer(views, from, symbols, use, known, RustBudget(RUST_STEPS_MAX))
  }
}

/** One Rust file and where it is. */
private class RFile(val view: IndexView, val path: String, val symbols: FileSymbols)

/** A package's crate: the [root] file it starts from, in [view], in the package folder [dir]. */
private class Crate(val view: IndexView, val dir: String, val root: String, val pkg: CargoPackage?) {
  val isLib: Boolean get() = root == under(dir, pkg?.libPath ?: "src/lib.rs")
}

/**
 * A module: the [file] it is written in and the [inline] modules inside that file that lead to it; [path] is its
 * whole path from the crate's root. [decl] is where it is declared (none for a crate's root). [crate] null: the file
 * stands in no package, and is taken as its own root.
 */
private class Mod(val crate: Crate?, val file: RFile, val inline: List<String>, val path: List<String>, val decl: Target?) {
  val inlinePath: String = inline.joinToString("::")
  fun same(other: Mod): Boolean = file.view === other.file.view && file.path == other.file.path && inline == other.inline
}

private sealed interface Ref

/** A module named by a path; [mod] null when its contents cannot be followed (a module moved by `#[path]`, a file missing). */
private class ModRef(val target: Target?, val mod: Mod?) : Ref
private class ItemRef(val target: Target, val file: RFile) : Ref
private class OutsideRef(val what: String) : Ref

/** What the rules work out of the roots and may keep while the views do not change. */
private class RustShared(val views: List<IndexView>) {
  fun isFor(other: List<IndexView>): Boolean = other.size == views.size && other.indices.all { other[it] === views[it] }

  private val files = HashMap<Pair<Int, String>, RFile?>()
  private val manifests = HashMap<Pair<Int, String>, String?>()
  private val cargoDirs = HashMap<Int, Set<String>>()
  val crates = HashMap<Pair<Int, String>, Crate?>()

  fun index(view: IndexView): Int = views.indexOfFirst { it === view }

  fun file(view: IndexView, path: String): RFile? = files.getOrPut(index(view) to path) {
    if (langOf(path) != Lang.RUST) null else view.file(path)?.let { RFile(view, path, it) }
  }

  fun manifest(view: IndexView, dir: String): String? = manifests.getOrPut(index(view) to dir) {
    if (dir !in dirs(view)) null else view.read(under(dir, CARGO))
  }

  fun dirs(view: IndexView): Set<String> = cargoDirs.getOrPut(index(view)) {
    view.find(CARGO).take(CARGO_MAX).map { folderOf(it) }.toSet()
  }

  // By the symbols themselves: the file a click is made in may be read anew, apart from the index's copy.
  private val inline = java.util.IdentityHashMap<FileSymbols, List<Pair<Decl, RustMeta>>>()
  private val importsBy = java.util.IdentityHashMap<FileSymbols, Map<String, List<j3.code.Import>>>()

  /** The modules a file writes in place, with what the parser noted of each. */
  fun inlineMods(file: RFile): List<Pair<Decl, RustMeta>> = inline.getOrPut(file.symbols) {
    file.symbols.decls.filter { it.kind == SymbolKind.IMPORT && it.type == MOD_INLINE && it.scope == null }
      .map { it to rustMeta(it) }.filter { it.second.body != null }
  }

  private val members = java.util.IdentityHashMap<FileSymbols, Map<Int, List<Decl>>>()

  /** A file's members by the offset of the name of what they belong to (a type, trait or `impl`). */
  fun membersAt(file: RFile): Map<Int, List<Decl>> = members.getOrPut(file.symbols) {
    file.symbols.decls.filter { it.owner != null }.groupBy { rustMeta(it).at }
  }

  /** A file's imports by the inline module they stand in ([moduleAt] gives it for an offset). */
  fun importsByModule(file: RFile, moduleAt: (Int) -> String): Map<String, List<j3.code.Import>> = importsBy.getOrPut(file.symbols) {
    file.symbols.imports.groupBy { moduleAt(it.start) }
  }

  /** Every `impl` block of the roots, by the last name of the type it is for. */
  val impls: Map<String, List<Pair<RFile, Decl>>> by lazy {
    val out = HashMap<String, ArrayList<Pair<RFile, Decl>>>()
    for (view in views) for (path in view.paths()) {
      if (langOf(path) != Lang.RUST) continue
      val file = file(view, path) ?: continue
      for (decl in file.symbols.decls) {
        // An impl inside a function is for a type of that function, which no other place can name.
        if (decl.kind == SymbolKind.IMPORT && decl.type?.startsWith(IMPL_OF) == true) out.getOrPut(decl.name) { ArrayList() } += file to decl
      }
    }
    out
  }
}

private class Found(val refs: List<Ref>, val unsure: Boolean, val outside: String? = null) {
  companion object {
    val EMPTY = Found(emptyList(), false)
    val UNSURE = Found(emptyList(), true)
  }
}

private const val NS_ANY = 0
private const val NS_MACRO = 1

private class RustContext(
  private val views: List<IndexView>,
  private val from: String,
  private val symbols: FileSymbols,
  private val shared: RustShared,
  private val budget: RustBudget,
  private val preferMain: Boolean = false,
) {
  /** Set when a file met belongs to both the library and the binary of its package. */
  var ambiguous = false

  private val home = views[0]
  private val here: RFile = RFile(home, from, symbols)

  /** Names being looked up, so an import that leads back to itself ends. */
  private val visiting = HashSet<String>()

  /** What a name in a module was found to be in this click: looked up once, not again through every glob that leads there. */
  private val known = HashMap<String, Found>()

  private val spent: Boolean get() = budget.spent

  /** One step of the click's work; false once the budget is spent, and then every loop stops. */
  private fun take(): Boolean {
    if (budget.spent) return false
    budget.steps++
    return !budget.spent
  }

  fun ask(use: Use): Resolution? {
    val found = askOnce(use)
    return if (spent) Resolution.Nothing else found
  }

  private fun askOnce(use: Use): Resolution? {
    if (use.labels == MACRO_CALL) return macro(use)
    if (!use.member) return plain(use)
    val qualifier = use.qualifier ?: return if (use.role == SymbolKind.FIELD || use.role == SymbolKind.METHOD) everyMember(use.name, use.role) else null
    return when {
      qualifier.endsWith("{}") -> key(use, qualifier.removeSuffix("{}"))
      qualifier.endsWith("::") -> path(use, qualifier.removeSuffix("::"))
      else -> dotted(use, qualifier)
    }
  }

  // ---- answers

  private fun target(file: RFile, decl: Decl): Target = Target(file.view.root, file.path, decl)

  private fun answer(name: String, found: Found): Resolution? {
    val targets = ArrayList<Target>()
    var outside: String? = found.outside
    for (ref in found.refs) {
      when (ref) {
        is ModRef -> ref.target?.let { targets += it }
        is ItemRef -> targets += ref.target
        is OutsideRef -> if (outside == null) outside = ref.what
      }
    }
    val distinct = targets.distinctBy { Triple(it.root, it.relative, it.decl.start) }
    return when {
      distinct.isEmpty() -> if (outside != null && !found.unsure) Resolution.Outside(outside) else null
      distinct.size == 1 && !found.unsure && outside == null -> Resolution.Exact(distinct[0])
      else -> Resolution.Candidates(name, nearestFirst(from, distinct, home.root), distinct.size)
    }
  }

  /** Every field or method of that name in the roots: what is listed when the type before the dot is not known. */
  private fun everyMember(name: String, role: SymbolKind?): Resolution? {
    val found = views.flatMap { it.named(name) }
      .filter { it.decl.owner != null && langOf(it.relative) == Lang.RUST && fits(it.decl, role) }
    return if (found.isEmpty()) null else Resolution.Candidates(name, nearestFirst(from, found, home.root), found.size, byName = true)
  }

  private fun fits(decl: Decl, role: SymbolKind?): Boolean = when (role) {
    SymbolKind.FIELD -> decl.kind == SymbolKind.FIELD
    SymbolKind.METHOD -> decl.kind == SymbolKind.METHOD
    else -> decl.kind != SymbolKind.FIELD
  }

  // ---- crates

  private fun cargoExists(view: IndexView): (String) -> Boolean {
    val dirs = shared.dirs(view)
    return { path ->
      if (path.substringAfterLast('/') == CARGO) folderOf(path) in dirs && shared.manifest(view, folderOf(path))?.let { cargoPackage(it) } != null
      else shared.file(view, path) != null
    }
  }

  private fun packageDir(view: IndexView, path: String): String? {
    val dirs = shared.dirs(view)
    var folder = folderOf(path)
    var guard = 0
    while (guard++ < 64) {
      if (folder in dirs && shared.manifest(view, folder)?.let { cargoPackage(it) } != null) return folder
      if (folder.isEmpty()) return null
      folder = folderOf(folder)
    }
    return null
  }

  /** The crate a file belongs to; of a library and a binary beside it, the one whose root declares the file's first module. */
  private fun crateOf(view: IndexView, path: String): Crate? {
    val dir = packageDir(view, path) ?: return null
    val pkg = shared.manifest(view, dir)?.let { cargoPackage(it) }
    val exists = cargoExists(view)
    var root = rustCrateRoot(path, exists, pkg?.libPath) ?: return null
    val main = under(dir, "src/main.rs")
    if (root != main && root == under(dir, pkg?.libPath ?: "src/lib.rs") && path != root && exists(main)) {
      val first = rustModulePath(root, path)?.firstOrNull()
      val inLib = first != null && declaresMod(view, root, first)
      val inMain = first != null && declaresMod(view, main, first)
      if (inLib && inMain) {
        ambiguous = true
        if (preferMain) root = main
      }
      else if (!inLib && inMain) root = main
    }
    return shared.crates.getOrPut(shared.index(view) to root) { Crate(view, dir, root, pkg) }
  }

  private fun declaresMod(view: IndexView, root: String, name: String): Boolean =
    shared.file(view, root)?.symbols?.decls?.any { rustModuleDecl(it) && it.name == name && it.scope == null && rustMeta(it).mod.isEmpty() } == true

  /** The library crate of the package in [dir] of [view]. */
  private fun libraryOf(view: IndexView, dir: String): Crate? {
    val pkg = shared.manifest(view, dir)?.let { cargoPackage(it) } ?: return null
    val root = under(dir, pkg.libPath ?: "src/lib.rs")
    if (shared.file(view, root) == null) return null
    return shared.crates.getOrPut(shared.index(view) to root) { Crate(view, dir, root, pkg) }
  }

  /** An absolute folder as a root of the views and the folder in it: the deepest root that holds it. */
  private fun locate(absolute: String): Pair<IndexView, String>? {
    var best: IndexView? = null
    for (view in views) {
      val holds = absolute == view.root || absolute.startsWith(view.root.trimEnd('/') + "/")
      if (holds && (best == null || view.root.length > best.root.length)) best = view
    }
    val view = best ?: return null
    return view to absolute.removePrefix(view.root).trimStart('/')
  }

  private fun normalized(path: String): String? {
    val parts = ArrayList<String>()
    for (part in path.split('/')) {
      when (part) {
        "", "." -> Unit
        ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.size - 1)
        else -> parts += part
      }
    }
    return "/" + parts.joinToString("/")
  }

  /** The folder a dependency's `path` names, from the manifest in [dir]: only inside a root of the project. */
  private fun dependencyDir(view: IndexView, dir: String, path: String): Pair<IndexView, String>? {
    if (path.startsWith("/")) return null
    val absolute = normalized(view.root.trimEnd('/') + "/" + under(dir, path)) ?: return null
    locate(absolute)?.let { return it }
    // A worktree stands elsewhere than its main checkout: a path that leaves it is read as from the main checkout,
    // and leads to another root of the project, never into the main checkout itself (ruling 10).
    val base = view.mainCheckout ?: return null
    val fromBase = normalized(base.trimEnd('/') + "/" + under(dir, path)) ?: return null
    val found = locate(fromBase) ?: return null
    return found.takeIf { it.first.root != base && it.first !== view }
  }

  /** A workspace's manifest above [dir]: the nearest folder whose `Cargo.toml` declares `[workspace]`. */
  private fun workspaceDeps(view: IndexView, dir: String): Pair<String, Map<String, CargoDep>>? {
    var folder = dir
    var guard = 0
    while (guard++ < 64) {
      val text = if (folder in shared.dirs(view)) shared.manifest(view, folder) else null
      if (text != null && text.contains("[workspace")) return folder to cargoWorkspaceDeps(text)
      if (folder.isEmpty()) return null
      folder = folderOf(folder)
    }
    return null
  }

  /** What a crate's name means in [crate]: its own library, a dependency by path in the roots (a module), one from elsewhere (outside); null when it names none. */
  private fun externCrate(crate: Crate?, name: String): Ref? {
    if (name in STD_CRATES) return OutsideRef(name)
    crate ?: return null
    val pkg = crate.pkg ?: return null
    val own = pkg.libName ?: pkg.name?.replace('-', '_')
    if (name == own && !crate.isLib) return libraryOf(crate.view, crate.dir)?.let { ModRef(null, rootMod(it)) }
    for ((key, dep) in pkg.deps) {
      if (key.replace('-', '_') != name) continue
      var path = dep.path
      var base = crate.dir
      if (dep.workspace) {
        val (folder, deps) = workspaceDeps(crate.view, crate.dir) ?: return OutsideRef(name)
        val entry = deps[key] ?: return OutsideRef(name)
        path = entry.path
        base = folder
      }
      if (path == null) return OutsideRef(name)
      val (view, dir) = dependencyDir(crate.view, base, path) ?: return OutsideRef(name)
      val lib = libraryOf(view, dir) ?: return null
      return ModRef(null, rootMod(lib))
    }
    return null
  }

  // ---- modules

  private fun rootMod(crate: Crate): Mod? = shared.file(crate.view, crate.root)?.let { Mod(crate, it, emptyList(), emptyList(), null) }

  /** The module a file is: its crate's, at the path its folders give; its own root when it stands in no package. */
  private fun fileMod(file: RFile): Mod {
    val crate = crateOf(file.view, file.path)
    val path = crate?.let { rustModulePath(it.root, file.path) }
    return if (crate == null || path == null) Mod(null, file, emptyList(), emptyList(), null) else Mod(crate, file, emptyList(), path, null)
  }

  /** The inline modules of [file] that hold [offset], outermost first. */
  private fun inlineAt(file: RFile, offset: Int): List<String> {
    var best: Pair<Decl, RustMeta>? = null
    for (mod in shared.inlineMods(file)) {
      val body = mod.second.body!!
      if (offset !in body) continue
      if (best == null || body.first >= best.second.body!!.first) best = mod
    }
    val (decl, meta) = best ?: return emptyList()
    val parent = if (meta.mod.isEmpty()) emptyList() else meta.mod.split("::")
    // The one module past the limits stands for every module in it.
    if (meta.deep) return if (parent.lastOrNull() == DEEP) parent else parent + DEEP
    return parent + decl.name
  }

  private fun modAt(file: RFile, offset: Int): Mod {
    val base = fileMod(file)
    val inline = inlineAt(file, offset)
    if (inline.isEmpty()) return base
    return Mod(base.crate, file, inline, base.path + inline, inlineDecl(file, inline)?.let { target(file, it) })
  }

  private fun inlineDecl(file: RFile, inline: List<String>): Decl? {
    val parent = inline.dropLast(1).joinToString("::")
    return file.symbols.decls.firstOrNull { it.type == MOD_INLINE && it.scope == null && it.name == inline.last() && rustMeta(it).mod == parent }
  }

  /** The module a module declaration leads to; its [Mod] null when its contents cannot be followed. */
  private fun childMod(parent: Mod, decl: Decl): ModRef {
    val at = target(parent.file, decl)
    return when (decl.type) {
      MOD_INLINE -> if (rustMeta(decl).deep) ModRef(at, null) else ModRef(at, Mod(parent.crate, parent.file, parent.inline + decl.name, parent.path + decl.name, at))
      MOD_FILE -> {
        val crate = parent.crate ?: return ModRef(at, null)
        val exists = cargoExists(crate.view)
        val path = rustModuleFileIn(crate.root, parent.path + decl.name, exists) ?: return ModRef(at, null)
        val file = shared.file(crate.view, path) ?: return ModRef(at, null)
        ModRef(at, Mod(crate, file, emptyList(), parent.path + decl.name, at))
      }
      else -> ModRef(at, null)
    }
  }

  /** The module above [mod]; null at a crate's root. */
  private fun parentOf(mod: Mod): Mod? {
    if (mod.inline.isNotEmpty()) {
      val inline = mod.inline.dropLast(1)
      return Mod(mod.crate, mod.file, inline, mod.path.dropLast(1), if (inline.isEmpty()) null else inlineDecl(mod.file, inline)?.let { target(mod.file, it) })
    }
    if (mod.path.isEmpty()) return null
    val crate = mod.crate ?: return null
    return modByPath(crate, mod.path.dropLast(1))
  }

  /** The module at [path] of [crate], followed from its root through the declarations. */
  private fun modByPath(crate: Crate, path: List<String>): Mod? {
    var current = rootMod(crate) ?: return null
    for (segment in path) {
      val decl = itemsNamed(current, segment, NS_ANY).firstOrNull { rustModuleDecl(it) } ?: return null
      current = childMod(current, decl).mod ?: return null
    }
    return current
  }

  /** The items a module declares under [name]: those of its file that stand in its inline module, modules among them. */
  private fun itemsNamed(mod: Mod, name: String, ns: Int): List<Decl> = mod.file.symbols.decls.filter {
    it.name == name && it.scope == null && it.owner == null && (it.kind != SymbolKind.IMPORT || rustModuleDecl(it)) &&
    (if (ns == NS_MACRO) it.type == MACRO else it.type != MACRO) && rustMeta(it).mod == mod.inlinePath
  }

  /** The imports of a module (a file's `use`s that stand in its inline module). */
  private fun importsOf(mod: Mod): List<j3.code.Import> = shared.importsByModule(mod.file) { inlineAt(mod.file, it).joinToString("::") }[mod.inlinePath] ?: emptyList()

  /** What [name] is in [mod]: its items, else its imports by name, else what its globs bring. */
  private fun lookup(mod: Mod, name: String, ns: Int, depth: Int): Found {
    if (depth > DEPTH_MAX) return Found.UNSURE
    // Inside the one module past the limits several modules are one: nothing found there or through it is certain.
    if (DEEP in mod.inline) return lookupIn(mod, name, ns, depth).let { Found(it.refs, true, it.outside) }
    return lookupIn(mod, name, ns, depth)
  }

  private fun lookupIn(mod: Mod, name: String, ns: Int, depth: Int): Found {
    val key = "${mod.crate?.root}:${shared.index(mod.file.view)}:${mod.file.path}:${mod.inlinePath}:$name:$ns"
    // Counted also when it was found before: a click's every look costs.
    if (!take()) return Found.UNSURE
    known[key]?.let { return it }
    if (!visiting.add(key)) return Found.UNSURE
    try {
      val found = lookupNow(mod, name, ns, depth)
      // A lookup cut short by a cycle or the depth is not kept: from elsewhere it may go further.
      if (!found.unsure) known[key] = found
      return found
    }
    finally {
      visiting.remove(key)
    }
  }

  private fun lookupNow(mod: Mod, name: String, ns: Int, depth: Int): Found {
    run {
      val refs = ArrayList<Ref>()
      var unsure = false
      for (decl in itemsNamed(mod, name, ns)) {
        if (spent) return Found.UNSURE
        refs += if (rustModuleDecl(decl)) childMod(mod, decl) else ItemRef(target(mod.file, decl), mod.file)
      }
      val imports = importsOf(mod)
      for (import in imports) {
        if (spent) return Found.UNSURE
        if (import.alias == "*") continue
        val imported = import.names[name] ?: continue
        val found = resolvePath(segments(import.target) + imported, mod, -1, ns, depth + 1)
        refs += found.refs
        unsure = unsure || found.unsure
      }
      if (refs.isNotEmpty() || unsure) return distinct(refs).let { Found(it.take(REFS_MAX), unsure || it.size > REFS_MAX) }
      var outside: String? = null
      for (import in imports) {
        if (spent) return Found.UNSURE
        if (import.alias != "*") continue
        val found = glob(segments(import.target), mod, name, ns, depth + 1)
        refs += found.refs
        unsure = unsure || found.unsure
        if (found.outside != null) outside = found.outside
      }
      return distinct(refs).let { Found(it.take(REFS_MAX), unsure || it.size > REFS_MAX, outside) }
    }
  }

  /** [refs] with each declaration, module and outside name once: many globs may lead to one. */
  private fun distinct(refs: List<Ref>): List<Ref> = refs.distinctBy {
    when (it) {
      is ItemRef -> "i:${it.target.root}:${it.target.relative}:${it.target.decl.start}"
      is ModRef -> it.target?.let { t -> "m:${t.root}:${t.relative}:${t.decl.start}" } ?: it.mod?.let { m -> "r:${shared.index(m.file.view)}:${m.file.path}:${m.inlinePath}" } ?: "u:${System.identityHashCode(it)}"
      is OutsideRef -> "o:${it.what}"
    }
  }

  /** What a glob `use path::*` written in [mod] brings under [name]. */
  private fun glob(path: List<String>, mod: Mod, name: String, ns: Int, depth: Int): Found {
    if (!take()) return Found.UNSURE
    val into = resolvePath(path, mod, -1, NS_ANY, depth)
    val refs = ArrayList<Ref>()
    var unsure = into.unsure
    var outside: String? = into.outside
    if (into.refs.isEmpty() && !into.unsure && into.outside == null) unsure = true
    for (ref in into.refs) {
      if (spent) return Found.UNSURE
      when (ref) {
        is ModRef -> {
          val inner = ref.mod
          if (inner == null) {
            unsure = true
            continue
          }
          val found = lookup(inner, name, ns, depth + 1)
          refs += found.refs
          unsure = unsure || found.unsure
          if (found.outside != null) outside = found.outside
        }
        is ItemRef -> if (ns != NS_MACRO) {
          // An enum's variants.
          refs += ownMembers(ref, name, null).map { ItemRef(it.first, it.second) }
        }
        is OutsideRef -> outside = ref.what
      }
    }
    return Found(refs, unsure, outside)
  }

  private fun segments(target: String): List<String> = when {
    target.isEmpty() -> emptyList()
    target.startsWith("::") -> listOf("") + target.substring(2).split("::")
    else -> target.split("::")
  }

  /**
   * What a path means from [mod]; [at] is the offset in this file it is written at (-1 for a path read from an import),
   * where the names a block brings come first.
   */
  private fun resolvePath(path: List<String>, mod: Mod, at: Int, ns: Int, depth: Int): Found {
    if (path.isEmpty() || depth > DEPTH_MAX) return Found.UNSURE
    var unsure = DEEP in mod.inline
    var refs: List<Ref>
    var index = 1
    val first = path[0]
    val lastNs = { i: Int -> if (i == path.size - 1) ns else NS_ANY }
    when (first) {
      "" -> {
        if (path.size < 2) return Found.UNSURE
        refs = listOfNotNull(externCrate(mod.crate, path[1]))
        if (refs.isEmpty()) return Found.UNSURE
        index = 2
      }
      "crate" -> {
        val crate = mod.crate
        val root = if (crate != null) rootMod(crate) else Mod(null, mod.file, emptyList(), emptyList(), null)
        refs = if (root == null) emptyList() else listOf(ModRef(null, root))
        if (root == null) unsure = true
      }
      "self" -> refs = listOf(ModRef(mod.decl, mod))
      "super" -> refs = listOfNotNull(parentOf(mod)?.let { ModRef(it.decl, it) })
      "Self" -> {
        val found = selfType(mod.file, if (at >= 0) at else -1)
        refs = found.refs
        unsure = found.unsure
      }
      else -> {
        val found = name(first, mod, at, lastNs(0), depth)
        refs = found.refs
        unsure = found.unsure || (found.outside != null && found.refs.isNotEmpty())
        if (refs.isEmpty()) return found
      }
    }
    for (i in index until path.size) {
      val segment = path[i]
      val next = ArrayList<Ref>()
      for (ref in refs.take(REFS_MAX)) {
        if (spent) return Found.UNSURE
        when (ref) {
          is OutsideRef -> next += ref
          is ModRef -> {
            val inner = ref.mod
            if (inner == null) {
              unsure = true
              continue
            }
            when (segment) {
              "super" -> parentOf(inner)?.let { next += ModRef(it.decl, it) } ?: run { unsure = true }
              "self" -> next += ref
              else -> {
                val found = lookup(inner, segment, lastNs(i), depth + 1)
                next += found.refs
                unsure = unsure || found.unsure
                if (found.outside != null) {
                  if (found.refs.isEmpty()) next += OutsideRef(found.outside) else unsure = true
                }
              }
            }
          }
          is ItemRef -> {
            val members = associated(ref, segment, depth + 1)
            next += members.refs
            unsure = unsure || members.unsure
          }
        }
      }
      refs = next
      if (refs.isEmpty()) break
    }
    return Found(refs, unsure || refs.size > REFS_MAX)
  }

  /** A path's first name written in [mod]: a block's own names first (at [at] in this file), then the module's, a crate, the prelude. */
  private fun name(name: String, mod: Mod, at: Int, ns: Int, depth: Int): Found {
    if (at >= 0 && mod.file === here && ns == NS_MACRO) {
      // A macro's name is brought into a block only by a `use`. A glob under a build condition in a block inside the
      // one of the named `use` (or with none) may bring another of that name: the call is a list (R.1).
      val named = blockImport(name, at)
      if (conditionalBlockGlob(at, inside = named?.scope)) return Found.UNSURE
      named?.let { decl ->
        // Under a build condition it may not be there at all.
        if (decl.labels == CONDITIONAL) return Found.UNSURE
        return resolvePath(segments(decl.type!!.removePrefix(USE_OF)), modAt(here, decl.start), -1, NS_MACRO, depth + 1)
      }
    }
    if (at >= 0 && mod.file === here && ns != NS_MACRO) {
      local(name, at)?.let { return it }
      val globs = blockGlobs(name, at, ns, depth)
      if (globs != null) return globs
    }
    val found = lookup(mod, name, ns, depth)
    if (found.refs.isNotEmpty() || found.unsure) return found
    if (ns != NS_MACRO) externCrate(mod.crate, name)?.let { return Found(listOf(it), false) }
    if (found.outside != null) return Found(listOf(OutsideRef(found.outside)), false)
    if (ns == NS_MACRO) return if (name in STD_MACROS) Found(listOf(OutsideRef(name)), false) else Found.EMPTY
    if (name in PRELUDE || name in PRIMITIVES) return Found(listOf(OutsideRef(name)), false)
    return Found.EMPTY
  }

  /** A name a block of this file brings by `use` (its declaration stands in the block): the path it was brought by. */
  private fun local(name: String, at: Int): Found? {
    val rivals = blockItems(name, at)
    if (rivals.size > 1) return Found(rivals.map { ItemRef(target(here, it), here) }, true)
    val decl = resolveLocal(symbols, Use(name, at, null, false)) ?: return null
    return when {
      decl.kind == SymbolKind.IMPORT && decl.type?.startsWith(USE_OF) == true ->
        resolvePath(segments(decl.type!!.removePrefix(USE_OF)), modAt(here, decl.start), -1, NS_ANY, 1)
      decl.kind == SymbolKind.TYPE || decl.kind == SymbolKind.INTERFACE -> Found(listOf(ItemRef(target(here, decl), here)), decl.type != null)
      else -> null
    }
  }

  /**
   * Whether a block around [at] has a glob `use` under a build condition: it may bring any name, a macro's too. With
   * [inside], only a block strictly inside that one counts: a named `use` beats a glob of its own block or of one around it.
   */
  private fun conditionalBlockGlob(at: Int, inside: IntRange? = null): Boolean = symbols.decls.any {
    val scope = it.scope
    it.name == "*" && it.kind == SymbolKind.IMPORT && it.labels == CONDITIONAL && scope != null && at in scope && it.type?.startsWith(USE_OF) == true &&
    (inside == null || (scope.last - scope.first < inside.last - inside.first && scope.first >= inside.first && scope.last <= inside.last))
  }

  /** The innermost `use` of a block around [at] that brings [name]. */
  private fun blockImport(name: String, at: Int): Decl? = symbols.decls
    .filter { it.name == name && it.kind == SymbolKind.IMPORT && it.type?.startsWith(USE_OF) == true && it.scope?.contains(at) == true }
    .minByOrNull { it.scope!!.last - it.scope!!.first }

  /** The items of the innermost block around [at] that declare [name], when it declares more than one (build variants). */
  private fun blockItems(name: String, at: Int): List<Decl> {
    var inner: Decl? = null
    for (decl in symbols.decls) {
      val scope = decl.scope ?: continue
      if (decl.name != name || at !in scope || decl.owner != null || decl.type == MACRO) continue
      if (inner == null || scope.last - scope.first < inner.scope!!.last - inner.scope!!.first) inner = decl
    }
    return inner?.let { rustBlockRivals(symbols, it) } ?: emptyList()
  }

  /** What the globs of the blocks around [at] bring under [name], the innermost block first; null when none of them is about it. */
  private fun blockGlobs(name: String, at: Int, ns: Int, depth: Int): Found? {
    val globs = symbols.decls.filter { it.name == "*" && it.kind == SymbolKind.IMPORT && it.scope?.contains(at) == true && it.type?.startsWith(USE_OF) == true }
    // The globs of one block are one level: what any of them brings stands beside what the others bring. An inner block's come first.
    if (globs.isEmpty()) return null
    val levels = globs.groupBy { it.scope!! }.entries.sortedBy { it.key.last - it.key.first }
    // A block is no module: its globs are read from the module the click stands in.
    val around = modAt(here, at)
    var unsure = false
    for ((_, level) in levels) {
      val refs = ArrayList<Ref>()
      for (decl in level) {
        if (spent) return Found.UNSURE
        val found = glob(segments(decl.type!!.removePrefix(USE_OF)), around, name, ns, depth + 1)
        refs += found.refs
        if (found.unsure || found.outside != null) unsure = true
      }
      if (refs.isNotEmpty()) return Found(refs, unsure)
    }
    return if (unsure) Found.UNSURE else null
  }

  // ---- uses

  private fun plain(use: Use): Resolution? {
    if (use.name == "Self") return answer(use.name, selfType(here, use.start))
    if (use.name == "self") return null
    val mod = modAt(here, use.start)
    return answer(use.name, name(use.name, mod, use.start, NS_ANY, 0))
  }

  private fun path(use: Use, qualifier: String): Resolution? {
    val path = segments(qualifier) + use.name
    val mod = modAt(here, use.start)
    val ns = if (use.labels == MACRO_CALL) NS_MACRO else NS_ANY
    return answer(use.name, resolvePath(path, mod, use.start, ns, 0))
  }

  private fun macro(use: Use): Resolution? {
    val qualifier = use.qualifier
    if (use.member && qualifier != null && qualifier.endsWith("::")) return path(use, qualifier.removeSuffix("::"))
    if (use.member) return null
    // The last definition before the call that the call's module sees: its own or one of the modules around it in this file.
    val inline = inlineAt(here, use.start).joinToString("::")
    val textual = symbols.decls.lastOrNull {
      it.type == MACRO && it.name == use.name && it.start < use.start &&
      (it.scope?.contains(use.start) ?: rustMeta(it).mod.let { mod -> mod.isEmpty() || inline == mod || inline.startsWith("$mod::") })
    }
    // A module with #[macro_use] declared after the definition and before the call may bring one that hides it.
    val hidden = textual != null && (symbols.decls.any { rustModuleDecl(it) && it.start > textual.start && it.start < use.start && rustMeta(it).macroUse } ||
                                     DEEP in inline.split("::") || DEEP in rustMeta(textual).mod.split("::") || blockImport(use.name, use.start) != null ||
                                     conditionalBlockGlob(use.start))
    if (textual != null && !hidden) return Resolution.Exact(target(here, textual))
    if (hidden) {
      val all = (views.flatMap { it.named(use.name) }.filter { it.decl.type == MACRO && langOf(it.relative) == Lang.RUST } + target(here, textual!!))
        .distinctBy { Triple(it.root, it.relative, it.decl.start) }
      return Resolution.Candidates(use.name, nearestFirst(from, all, home.root), all.size, byName = true)
    }
    val mod = modAt(here, use.start)
    val found = name(use.name, mod, use.start, NS_MACRO, 0)
    val answered = answer(use.name, found)
    if (answered != null) return answered
    if (found.unsure) return null
    // Not in scope by any rule followed here: a macro of a module declared earlier with #[macro_use] may be meant. Listed, never opened.
    val all = views.flatMap { it.named(use.name) }.filter { it.decl.type == MACRO && langOf(it.relative) == Lang.RUST }
    return if (all.isEmpty()) null else Resolution.Candidates(use.name, nearestFirst(from, all, home.root), all.size, byName = true)
  }

  /** A struct literal's or pattern's field: `Order { id: 1 }`, `Status::Closed { at }`. */
  private fun key(use: Use, written: String): Resolution? {
    val mod = modAt(here, use.start)
    val types = resolvePath(segments(written), mod, use.start, NS_ANY, 0)
    val found = ArrayList<Ref>()
    var unsure = types.unsure
    for (ref in types.refs) {
      if (ref !is ItemRef) {
        unsure = true
        continue
      }
      val members = members(ref, use.name, SymbolKind.FIELD, 0)
      found += members.refs
      unsure = unsure || members.unsure
    }
    return answer(use.name, Found(found, unsure)) ?: everyMember(use.name, SymbolKind.FIELD)
  }

  /** A name after a dot: through the stated types of the chain before it. */
  private fun dotted(use: Use, qualifier: String): Resolution? {
    val parts = qualifier.split('.')
    var types = valueTypes(parts[0], use.start)
    for (k in 1 until parts.size) {
      val next = ArrayList<Ref>()
      var unsure = types.unsure
      for (ref in types.refs) {
        if (ref !is ItemRef) {
          unsure = true
          continue
        }
        val fields = members(ref, parts[k], SymbolKind.FIELD, 0)
        unsure = unsure || fields.unsure
        for (field in fields.refs) {
          if (field !is ItemRef) continue
          val typed = typeOf(field.file, field.target.decl.type, field.target.decl.start)
          next += typed.refs
          unsure = unsure || typed.unsure
        }
      }
      types = Found(next, unsure)
    }
    if (types.refs.isEmpty() || types.refs.any { it !is ItemRef }) return everyMember(use.name, use.role)
    val found = ArrayList<Ref>()
    var unsure = types.unsure
    for (ref in types.refs) {
      val members = members(ref as ItemRef, use.name, use.role, 0)
      found += members.refs
      unsure = unsure || members.unsure
    }
    if (found.isEmpty()) return everyMember(use.name, use.role)
    return answer(use.name, Found(found, unsure))
  }

  /** The types of the value a chain starts with: a local's stated type, `self`, a constant or static of the module. */
  private fun valueTypes(head: String, at: Int): Found {
    val local = resolveLocal(symbols, Use(head, at, null, false))
    if (local != null) {
      if (local.kind != SymbolKind.PARAMETER && local.kind != SymbolKind.VARIABLE) return Found.UNSURE
      return typeOf(here, local.type, local.start)
    }
    val found = name(head, modAt(here, at), at, NS_ANY, 0)
    val out = ArrayList<Ref>()
    var unsure = found.unsure
    for (ref in found.refs) {
      if (ref is ItemRef && (ref.target.decl.kind == SymbolKind.CONSTANT || ref.target.decl.kind == SymbolKind.VARIABLE) && ref.target.decl.owner == null) {
        val typed = typeOf(ref.file, ref.target.decl.type, ref.target.decl.start)
        out += typed.refs
        unsure = unsure || typed.unsure
      }
      else unsure = true
    }
    return Found(out, unsure)
  }

  /** The type [type] names, written in [file] at [at]: a struct, enum, union or trait; an alias followed. */
  private fun typeOf(file: RFile, type: String?, at: Int, depth: Int = 0): Found {
    if (!take()) return Found.UNSURE
    if (type == null || depth > 4) return Found.UNSURE
    if (type == "Self") return selfType(file, at)
    val mod = modAt(file, at)
    val found = if (file === here) resolvePath(segments(type), mod, at, NS_ANY, 0) else resolvePath(segments(type), mod, -1, NS_ANY, 0)
    val out = ArrayList<Ref>()
    var unsure = found.unsure
    for (ref in found.refs) {
      if (ref !is ItemRef || (ref.target.decl.kind != SymbolKind.TYPE && ref.target.decl.kind != SymbolKind.INTERFACE && ref.target.decl.kind != SymbolKind.CONSTANT)) {
        unsure = true
        continue
      }
      val decl = ref.target.decl
      if (decl.kind == SymbolKind.TYPE && decl.type != null && decl.owner == null && decl.scope == null) {
        val aliased = typeOf(ref.file, decl.type, decl.start, depth + 1)
        out += aliased.refs
        unsure = unsure || aliased.unsure
      }
      else if (decl.kind == SymbolKind.CONSTANT) unsure = true
      else out += ref
    }
    return Found(out, unsure)
  }

  /** `Self` at [at] of [file]: the type of the `impl` around it; nothing certain inside a trait. */
  private fun selfType(file: RFile, at: Int): Found {
    var best: Decl? = null
    var bestBody: IntRange? = null
    for (decl in file.symbols.decls) {
      if (decl.kind != SymbolKind.IMPORT || decl.type?.startsWith(IMPL_OF) != true) continue
      // Every impl looked at is a step of the click (R.2).
      if (!take()) return Found.UNSURE
      val body = rustMeta(decl).body ?: continue
      if (at !in body) continue
      if (bestBody == null || body.first >= bestBody.first) {
        best = decl
        bestBody = body
      }
    }
    val impl = best ?: return Found.UNSURE
    val written = impl.type!!.removePrefix(IMPL_OF)
    if (written.isEmpty()) return Found.UNSURE
    blockType(file, written, impl)?.let { return Found(listOf(ItemRef(target(file, it), file)), false) }
    if (impl.scope != null && blockNames(file, impl)) return Found.UNSURE
    return typeOf(file, written, impl.start)
  }

  // ---- members

  /** The members a type, trait or variant declares in its own body: fields, variants, a trait's items. */
  private fun ownMembers(container: ItemRef, name: String, role: SymbolKind?): List<Pair<Target, RFile>> {
    val decl = container.target.decl
    return (shared.membersAt(container.file)[decl.start] ?: emptyList()).filter {
      it.name == name && it.owner == decl.name && fits(it, role)
    }.map { target(container.file, it) to container.file }
  }

  /** The type a block declares under the name an `impl` inside it is written for, when there is one around the impl. */
  private fun blockType(file: RFile, written: String, impl: Decl): Decl? {
    if (impl.scope == null || "::" in written) return null
    return file.symbols.decls
      .filter { it.name == written && it.owner == null && (it.kind == SymbolKind.TYPE || it.kind == SymbolKind.INTERFACE) && it.scope?.contains(impl.start) == true }
      .minByOrNull { it.scope!!.last - it.scope!!.first }
  }

  /** Whether the blocks around an `impl` inside a function bring names by `use` or declare types. */
  private fun blockNames(file: RFile, impl: Decl): Boolean = file.symbols.decls.any {
    it.scope?.contains(impl.start) == true && it.owner == null &&
    ((it.kind == SymbolKind.IMPORT && it.type?.startsWith(USE_OF) == true) || it.kind == SymbolKind.TYPE || it.kind == SymbolKind.INTERFACE)
  }

  /** Whether two references are one declaration. */
  private fun same(a: Target, b: Target): Boolean = a.root == b.root && a.relative == b.relative && a.decl.start == b.decl.start && a.decl.name == b.decl.name

  /** The `impl` blocks for the type [type] is: those that are certainly for it, and whether any could not be told. */
  private fun implsOf(type: ItemRef, depth: Int): Pair<List<Pair<RFile, Decl>>, Boolean> {
    val out = ArrayList<Pair<RFile, Decl>>()
    var unsure = false
    for ((file, impl) in shared.impls[type.target.decl.name] ?: emptyList()) {
      if (!take()) return out to true
      if (depth > DEPTH_MAX) {
        unsure = true
        break
      }
      val written = impl.type!!.removePrefix(IMPL_OF)
      // An impl inside a function is for the type its block declares under that name, if it declares one; else for the module's.
      val local = blockType(file, written, impl)
      if (local != null) {
        if (same(target(file, local), type.target)) out += file to impl
        continue
      }
      // A block that imports or declares types may name another type so: not followed, and nothing certain beside it.
      if (impl.scope != null && blockNames(file, impl)) {
        unsure = true
        continue
      }
      val found = typeOf(file, written, impl.start)
      if (found.refs.any { it is ItemRef && same(it.target, type.target) }) out += file to impl
      else if (found.unsure) unsure = true
    }
    return out to unsure
  }

  /**
   * The members of a type called [name] that a use in [role] can mean: what its own body declares (fields,
   * variants), its inherent methods and associated items, else those of the traits it implements, an
   * implementation's own before the trait's default. A trait's own items for a trait.
   */
  private fun members(type: ItemRef, name: String, role: SymbolKind?, depth: Int): Found {
    val own = ownMembers(type, name, role)
    val decl = type.target.decl
    if (decl.kind == SymbolKind.INTERFACE || decl.kind == SymbolKind.CONSTANT) return Found(own.map { ItemRef(it.first, it.second) }, false)
    val (impls, unsure) = implsOf(type, depth)
    val inherent = ArrayList<Ref>()
    val ofTraits = ArrayList<Ref>()
    val traits = ArrayList<Triple<RFile, Decl, Boolean>>()
    for ((file, impl) in impls) {
      // Every impl looked at here is a step too (Codex on 852b9b5aab).
      if (!take()) return Found.UNSURE
      val defined = (shared.membersAt(file)[impl.start] ?: emptyList()).filter { it.name == name && it.owner == impl.name && fits(it, role) }
      val trait = rustMeta(impl).trait
      for (member in defined) (if (trait == null) inherent else ofTraits) += ItemRef(target(file, member), file)
      if (trait != null) traits += Triple(file, impl, defined.isNotEmpty())
    }
    if (own.isNotEmpty() || inherent.isNotEmpty()) return Found(own.map { ItemRef(it.first, it.second) } + inherent, unsure)
    var traitUnsure = unsure
    for ((file, impl, defines) in traits) {
      // The loop stops once the click's budget is spent (R.3).
      if (!take()) return Found.UNSURE
      if (defines) continue
      val trait = typeOf(file, rustMeta(impl).trait, impl.start)
      traitUnsure = traitUnsure || trait.unsure
      for (ref in trait.refs) if (ref is ItemRef) ofTraits += ownMembers(ref, name, role).map { ItemRef(it.first, it.second) }
    }
    return Found(ofTraits, traitUnsure)
  }

  /** `Type::name`: an associated item of a type or trait, a variant of an enum. Fields are no associated items. */
  private fun associated(ref: ItemRef, name: String, depth: Int): Found {
    val decl = ref.target.decl
    if (decl.kind != SymbolKind.TYPE && decl.kind != SymbolKind.INTERFACE) return Found.UNSURE
    if (decl.kind == SymbolKind.TYPE && decl.type != null && decl.owner == null && decl.scope == null) {
      val aliased = typeOf(ref.file, decl.type, decl.start, 1)
      val out = ArrayList<Ref>()
      var unsure = aliased.unsure
      for (inner in aliased.refs) {
        val found = members(inner as ItemRef, name, null, depth)
        out += found.refs
        unsure = unsure || found.unsure
      }
      return Found(out, unsure)
    }
    return members(ref, name, null, depth)
  }
}

/** The most lookups one click may take; past it nothing is said to be found. */
internal const val RUST_STEPS_MAX = 20_000

/** The work one click may take, shared by the crates it is answered in. */
internal class RustBudget(val max: Int) {
  var steps = 0
  val spent: Boolean get() = steps > max
}

/** For tests: the rules' answer for [use], in both crates where its file belongs to both, and the steps it took. */
internal fun rustTargetsCounting(views: List<IndexView>, from: String, symbols: FileSymbols, use: Use): Pair<Resolution?, Int> {
  val budget = RustBudget(RUST_STEPS_MAX)
  return rustAnswer(views, from, symbols, use, RustShared(views), budget) to budget.steps
}
