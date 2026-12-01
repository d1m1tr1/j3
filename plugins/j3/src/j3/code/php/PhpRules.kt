package j3.code.php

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
import j3.code.asciiLower
import j3.code.fitsRole
import j3.code.jsonMap
import j3.code.jsonObject
import j3.code.jsonStrings
import j3.code.langOf
import j3.code.nearestFirst
import j3.code.resolveLocal
import j3.code.sameAsciiCase
import j3.code.vendoredPath

/** [relative] as a folder inside the folder it is written in, ending in `/` ("" is that folder itself); null when it is absolute or climbs out. */
private fun folderInside(relative: String): String? {
  if (relative.startsWith("/") || relative.indexOf('\\') >= 0 || relative.indexOf(':') >= 0 || relative.indexOf('\u0000') >= 0) return null
  val parts = ArrayList<String>()
  for (part in relative.split('/')) {
    when (part) {
      "", "." -> Unit
      ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.size - 1)
      else -> parts += part
    }
  }
  return if (parts.isEmpty()) "" else parts.joinToString("/") + "/"
}

/**
 * The PSR-4 map of a `composer.json`: namespace prefix to its folders, from `autoload` and `autoload-dev`, each
 * folder relative to the file's own and ending in `/`. A folder that leaves it is dropped.
 */
fun psr4(composerJson: String): Map<String, List<String>> {
  val root = jsonObject(composerJson) ?: return emptyMap()
  val out = LinkedHashMap<String, LinkedHashSet<String>>()
  for (section in listOf("autoload", "autoload-dev")) {
    for ((prefix, folders) in jsonMap(jsonMap(root, section), "psr-4")) {
      if (out.size >= PSR4_MAX && prefix !in out) break
      for (folder in jsonStrings(folders).take(PSR4_MAX)) {
        val inside = folderInside(folder) ?: continue
        out.getOrPut(prefix) { LinkedHashSet() } += inside
      }
    }
  }
  return out.mapValues { it.value.toList() }
}

private const val PSR4_MAX = 2_000

/** The file PSR-4 gives the class [fqn], the longest prefix first; null when no prefix holds it or no such file [exists]. */
fun phpClassFile(fqn: String, psr4: Map<String, List<String>>, exists: (String) -> Boolean): String? = phpClassFiles(fqn, psr4, exists).firstOrNull()

/** As [phpClassFile], every file of the longest prefix that has one: two folders that both hold the class are two places it may be. */
internal fun phpClassFiles(fqn: String, psr4: Map<String, List<String>>, exists: (String) -> Boolean): List<String> {
  val name = fqn.trimStart('\\')
  if (name.isEmpty() || name.split('\\').any { it.isEmpty() || it == "." || it == ".." || it.indexOf('/') >= 0 }) return emptyList()
  for (prefix in psr4.keys.sortedByDescending { it.length }) {
    if (!name.startsWith(prefix) || name.length == prefix.length || (prefix.isNotEmpty() && !prefix.endsWith("\\"))) continue
    val rest = name.substring(prefix.length).replace('\\', '/') + ".php"
    val found = psr4.getValue(prefix).map { it + rest }.filter(exists).distinct()
    if (found.isNotEmpty()) return found
  }
  return emptyList()
}

private fun inNamespace(namespace: String?, name: String): String = if (namespace.isNullOrEmpty()) name else "$namespace\\$name"

/**
 * The full name a written [name] stands for in [namespace], given the `use` lines in force ([uses], as the parser
 * gives them): a leading backslash is the full name already, `namespace\` is the namespace itself, the first part of
 * a name with backslashes may be the alias of a class's or namespace's `use`, and a single name may be brought by a
 * `use` of its [kind]. Anything else is the namespace's own. A function or constant that is not found there is
 * PHP's global one, which the rules try next. An alias is met in any case, as PHP has it, but a constant's only as written.
 */
fun phpFqn(name: String, namespace: String?, uses: List<Import>, kind: SymbolKind): String {
  if (name.startsWith("\\")) return name.trimStart('\\')
  if (name.length > 10 && name.regionMatches(0, "namespace\\", 0, 10, ignoreCase = true)) return inNamespace(namespace, name.substring(10))
  val cut = name.indexOf('\\')
  if (cut >= 0) {
    val first = name.substring(0, cut)
    val full = broughtAs(uses, null, first, anyCase = true) ?: return inNamespace(namespace, name)
    return full + name.substring(cut)
  }
  val wanted = when (kind) {
    SymbolKind.FUNCTION -> "function"
    SymbolKind.CONSTANT -> "const"
    else -> null
  }
  return broughtAs(uses, wanted, name, anyCase = kind != SymbolKind.CONSTANT) ?: inNamespace(namespace, name)
}

/** The full name the last `use` of the kind [wanted] gives the local name [local], or null. */
private fun broughtAs(uses: List<Import>, wanted: String?, local: String, anyCase: Boolean): String? {
  for (k in uses.indices.reversed()) {
    val use = uses[k]
    if (use.alias != wanted) continue
    use.names[local]?.let { return it }
    if (anyCase) for ((name, full) in use.names) if (sameAsciiCase(name, local)) return full
  }
  return null
}

/** Whether a declaration of [kind] is met by its name in any case: PHP's classes, functions and methods are, its constants and properties are not. */
private fun anyCase(kind: SymbolKind): Boolean = kind == SymbolKind.TYPE || kind == SymbolKind.INTERFACE || kind == SymbolKind.FUNCTION || kind == SymbolKind.METHOD

private fun sameName(kind: SymbolKind, declared: String, written: String): Boolean =
  declared == written || (anyCase(kind) && sameAsciiCase(declared, written))

private val BUILTIN_FUNCTIONS_LOWER: Set<String> by lazy { BUILTIN_FUNCTIONS.mapTo(HashSet()) { asciiLower(it) } }
private val BUILTIN_CLASSES_LOWER: Set<String> by lazy { BUILTIN_CLASSES.mapTo(HashSet()) { asciiLower(it) } }

private fun builtinClass(name: String): Boolean = asciiLower(name) in BUILTIN_CLASSES_LOWER

private fun isType(kind: SymbolKind): Boolean = kind == SymbolKind.TYPE || kind == SymbolKind.INTERFACE

/** The class whose body holds [offset], innermost: where the parser put its `$this`. */
private fun classAt(symbols: FileSymbols, offset: Int): Decl? {
  var best: Decl? = null
  for (decl in symbols.decls) {
    val scope = decl.scope ?: continue
    // A static method's `$this` has no type and is no class's.
    if (decl.kind != SymbolKind.PARAMETER || decl.name != "\$this" || decl.type == null || offset !in scope) continue
    if (best == null || scope.first >= best.scope!!.first) best = decl
  }
  val self = best ?: return null
  return symbols.decls.firstOrNull { it.start == self.start && isType(it.kind) }
}

/**
 * The type of the value before the arrow or the colons of [use], as the file writes it: the class of `$this`, `self`
 * and `static`, what `parent` extends, the stated type of a parameter, a property hint (`/** @var X $x */`) or
 * `new X`, a class named before `::`. Null when the file does not say, and when what stands there is a chain,
 * which is the rules' to follow.
 */
fun phpValueType(symbols: FileSymbols, use: Use): String? {
  val before = use.qualifier ?: return null
  if (!use.member || before.endsWith("\\") || before.endsWith("()") || "->" in before || "::" in before) return null
  if (before.startsWith("new ")) return before.substring(4)
  val written = if (before.startsWith("$")) resolveLocal(symbols, Use(before, use.start, null, false))?.type ?: return null else before
  return when (written.lowercase()) {
    "self", "static" -> classAt(symbols, use.start)?.name
    "parent" -> classAt(symbols, use.start)?.type
    else -> written
  }
}

private val BUILTIN_FUNCTIONS = setOf(
  "strlen", "count", "sizeof", "in_array", "array_map", "array_filter", "array_reduce", "array_merge", "array_keys", "array_values", "array_key_exists", "array_sum",
  "array_slice", "array_splice", "array_unique", "array_reverse", "array_search", "array_shift", "array_unshift", "array_push", "array_pop", "array_flip", "array_fill",
  "array_column", "array_combine", "array_diff", "array_intersect", "array_walk", "array_chunk", "array_key_first", "array_key_last", "array_is_list", "range", "compact",
  "extract", "sort", "rsort", "usort", "uasort", "uksort", "ksort", "krsort", "asort", "arsort", "reset", "end", "current", "key", "next", "prev", "each", "implode",
  "explode", "join", "str_replace", "str_contains", "str_starts_with", "str_ends_with", "str_repeat", "str_pad", "str_split", "strtolower", "strtoupper", "strpos",
  "strrpos", "stripos", "strstr", "strrev", "strcmp", "strcasecmp", "strtr", "substr", "substr_count", "trim", "ltrim", "rtrim", "ucfirst", "ucwords", "lcfirst",
  "nl2br", "sprintf", "printf", "vsprintf", "number_format", "htmlspecialchars", "htmlentities", "html_entity_decode", "strip_tags", "addslashes", "md5", "sha1",
  "hash", "crc32", "base64_encode", "base64_decode", "urlencode", "urldecode", "rawurlencode", "http_build_query", "parse_url", "parse_str", "json_encode",
  "json_decode", "serialize", "unserialize", "var_dump", "var_export", "print_r", "is_array", "is_string", "is_int", "is_integer", "is_float", "is_bool", "is_null",
  "is_numeric", "is_object", "is_callable", "is_iterable", "is_a", "is_subclass_of", "intval", "floatval", "strval", "boolval", "settype", "gettype", "get_class",
  "get_parent_class", "get_object_vars", "method_exists", "property_exists", "class_exists", "interface_exists", "function_exists", "call_user_func",
  "call_user_func_array", "func_get_args", "abs", "ceil", "floor", "round", "max", "min", "pow", "sqrt", "rand", "mt_rand", "random_int", "random_bytes", "intdiv",
  "fmod", "time", "date", "strtotime", "mktime", "microtime", "sleep", "usleep", "file_get_contents", "file_put_contents", "file_exists", "is_file", "is_dir",
  "mkdir", "rmdir", "unlink", "rename", "copy", "fopen", "fclose", "fread", "fwrite", "fgets", "feof", "glob", "scandir", "dirname", "basename", "pathinfo",
  "realpath", "tempnam", "sys_get_temp_dir", "preg_match", "preg_match_all", "preg_replace", "preg_replace_callback", "preg_split", "preg_quote", "mb_strlen",
  "mb_substr", "mb_strtolower", "mb_strtoupper", "mb_strpos", "iterator_to_array", "spl_autoload_register", "spl_object_id", "error_log", "trigger_error",
  "set_error_handler", "error_reporting", "ini_set", "ini_get", "getenv", "putenv", "header", "headers_sent", "session_start", "setcookie", "ob_start",
  "ob_get_clean", "define", "defined", "constant", "uniqid", "password_hash", "password_verify", "filter_var", "ctype_digit", "ctype_alpha", "array_flip",
  "array_rand", "shuffle", "str_word_count", "wordwrap", "chr", "ord", "bin2hex", "hex2bin", "dechex", "hexdec", "php_sapi_name", "phpversion", "gc_collect_cycles",
  "assert", "debug_backtrace", "func_num_args", "is_resource", "array_pad", "array_product", "array_fill_keys", "array_replace", "array_walk_recursive", "list",
)
private val BUILTIN_CLASSES = setOf(
  "stdClass", "Exception", "ErrorException", "Error", "TypeError", "ValueError", "ArithmeticError", "DivisionByZeroError", "ArgumentCountError", "Throwable",
  "RuntimeException", "LogicException", "InvalidArgumentException", "DomainException", "LengthException", "OutOfRangeException", "OutOfBoundsException",
  "RangeException", "OverflowException", "UnderflowException", "UnexpectedValueException", "BadFunctionCallException", "BadMethodCallException", "JsonException",
  "Closure", "Generator", "Traversable", "Iterator", "IteratorAggregate", "ArrayAccess", "Countable", "Stringable", "JsonSerializable", "Serializable", "UnitEnum",
  "BackedEnum", "ArrayObject", "ArrayIterator", "SplObjectStorage", "SplStack", "SplQueue", "SplFixedArray", "SplFileInfo", "SplFileObject", "DateTime",
  "DateTimeImmutable", "DateTimeInterface", "DateInterval", "DateTimeZone", "DatePeriod", "PDO", "PDOStatement", "PDOException", "ReflectionClass",
  "ReflectionMethod", "ReflectionProperty", "ReflectionFunction", "ReflectionNamedType", "ReflectionException", "Attribute", "WeakMap", "WeakReference",
  "SimpleXMLElement", "DOMDocument", "DOMElement", "DOMNode", "Directory", "Stringable", "IteratorIterator", "RecursiveIteratorIterator",
  "RecursiveDirectoryIterator", "SensitiveParameter", "Override", "AllowDynamicProperties", "ReturnTypeWillChange",
)
private val BUILTIN_CONSTANTS = setOf(
  "PHP_EOL", "PHP_INT_MAX", "PHP_INT_MIN", "PHP_INT_SIZE", "PHP_FLOAT_EPSILON", "PHP_VERSION", "PHP_OS", "PHP_OS_FAMILY", "PHP_SAPI", "DIRECTORY_SEPARATOR",
  "PATH_SEPARATOR", "E_ALL", "E_ERROR", "E_WARNING", "E_NOTICE", "E_STRICT", "E_DEPRECATED", "E_USER_ERROR", "E_USER_WARNING", "E_USER_NOTICE", "E_USER_DEPRECATED",
  "JSON_PRETTY_PRINT", "JSON_THROW_ON_ERROR", "JSON_UNESCAPED_SLASHES", "JSON_UNESCAPED_UNICODE", "SORT_REGULAR", "SORT_NUMERIC", "SORT_STRING", "COUNT_RECURSIVE",
  "ENT_QUOTES", "FILE_APPEND", "LOCK_EX", "M_PI", "INF", "NAN", "STDIN", "STDOUT", "STDERR", "ARRAY_FILTER_USE_KEY", "ARRAY_FILTER_USE_BOTH", "PREG_SPLIT_NO_EMPTY",
  "FILTER_VALIDATE_INT", "FILTER_VALIDATE_EMAIL", "FILTER_VALIDATE_BOOLEAN", "PASSWORD_DEFAULT", "PASSWORD_BCRYPT", "STR_PAD_LEFT", "STR_PAD_RIGHT",
)

/**
 * PHP across files. A class's name becomes its full name by the namespace and the `use` lines ([phpFqn]) and is the
 * class of that full name in the roots, or in a vendored package found through Composer's own files (ruling 6). A
 * function or constant is the namespace's, else the global one. A member goes to the class of what stands before it
 * where the files state that (`$this`, `self`, `static`, `parent`, a stated type, `new X`, a declared result),
 * through the class's own members, then its traits, what it extends, what it implements. Where the type is not
 * stated every member of that name is listed; where the class is wholly known and has no such member, nothing is.
 * A class PHP itself brings, or one whose namespace no root holds, is said to be outside. The names of classes,
 * functions, methods and namespaces are met in any case of their ASCII letters, as PHP meets them; where two
 * declarations differ only in that, both are listed. Constants, properties and variables are met as written.
 */
object PhpRules : CrossFile {
  override fun targets(views: List<IndexView>, from: String, symbols: FileSymbols, use: Use): Resolution? {
    if (views.isEmpty()) return null
    return PhpContext(views, from, symbols, PhpShared()).ask(use)
  }

  override fun session(): CrossFile = PhpSession()
}

/** The rules for one search: the context of the file that is being asked about is kept from one use to the next, and what was read of the roots for the whole search. */
private class PhpSession : CrossFile {
  private val shared = PhpShared()
  private var last: PhpContext? = null

  override fun targets(views: List<IndexView>, from: String, symbols: FileSymbols, use: Use): Resolution? {
    if (views.isEmpty()) return null
    var context = last
    if (context == null || !context.isFor(views, from, symbols)) {
      context = PhpContext(views, from, symbols, shared)
      last = context
    }
    return context.ask(use)
  }
}

/** What the rules read of the roots and may keep while the views do not change. Everything here is the same for whichever use asks. */
private class PhpShared {
  /** The namespace statements of the files looked into, read once each: where they start and what they name. */
  val namespaces = java.util.IdentityHashMap<FileSymbols, Pair<IntArray, List<String>>>()

  /** The PSR-4 maps of the packages under a folder's `vendor`, by view and folder. */
  val vendorMaps = java.util.IdentityHashMap<IndexView, HashMap<String, Map<String, List<String>>>>()

  /** The PSR-4 prefixes a `composer.json` states, by view and path; null where it cannot be read. */
  val prefixes = java.util.IdentityHashMap<IndexView, HashMap<String, java.util.Optional<Set<String>>>>()
}

/** A declaration with the file it stands in. */
private class Found(val view: IndexView, val path: String, val symbols: FileSymbols, val decl: Decl)

private fun namespaceAt(file: FileSymbols, offset: Int): String {
  var found = ""
  for (import in file.imports) {
    if (import.alias != PHP_NAMESPACE) continue
    if (import.start > offset) break
    found = import.target
  }
  return found
}

/** The `use` lines in force at [offset]: those of the namespace statement that holds it. */
private fun usesAt(file: FileSymbols, offset: Int): List<Import> {
  var from = -1
  var to = Int.MAX_VALUE
  for (import in file.imports) {
    if (import.alias != PHP_NAMESPACE) continue
    if (import.start <= offset) from = import.start
    else {
      to = import.start
      break
    }
  }
  return file.imports.filter { it.alias != PHP_NAMESPACE && it.start >= from && it.start < to }
}

/** Whether [decl] is a name of the file level: a class, function or constant, not a member. In a file of several namespaces such a name is owned by its namespace, which starts with a backslash. */
@Suppress("UNUSED_PARAMETER")
private fun topLevel(file: FileSymbols, decl: Decl): Boolean {
  if (decl.scope != null || decl.kind == SymbolKind.IMPORT) return false
  return decl.owner == null || decl.owner.startsWith(PHP_GLOBAL)
}

private class PhpContext(private val views: List<IndexView>, private val from: String, private val symbols: FileSymbols, private val shared: PhpShared) {
  private val home = views[0]

  fun isFor(views: List<IndexView>, from: String, symbols: FileSymbols): Boolean = this.views === views && this.from == from && this.symbols === symbols

  /** The answer for one use; what the use before it found out is forgotten first. */
  fun ask(use: Use): Resolution {
    lost = false
    untyped = false
    outside = null
    vendorHolds = false
    return if (use.member && use.qualifier?.endsWith("\\") != true) member(use) else plain(use)
  }

  /** Set when something that could hold the member is not known: a type that is not stated, a class that is not in the roots. Then nothing is exact. */
  private var lost = false

  /** Set when the value's type is not stated at all. */
  private var untyped = false

  /** The first class that was named and is in no root. */
  private var outside: String? = null

  /** Whether a vendored package claims the namespace of the class last looked for. */
  private var vendorHolds = false

  /** As [namespaceAt], for a file whose many declarations are asked for one after another. */
  private fun namespaceOf(file: FileSymbols, offset: Int): String {
    val (starts, names) = shared.namespaces.getOrPut(file) {
      val marks = file.imports.filter { it.alias == PHP_NAMESPACE }.sortedBy { it.start }
      IntArray(marks.size) { marks[it].start } to marks.map { it.target }
    }
    var low = 0
    var high = starts.size - 1
    var found = -1
    while (low <= high) {
      val middle = (low + high) ushr 1
      if (starts[middle] <= offset) {
        found = middle
        low = middle + 1
      }
      else high = middle - 1
    }
    return if (found < 0) "" else names[found]
  }

  private fun target(found: Found): Target = Target(found.view.root, found.path, found.decl)
  private fun key(found: Found): Triple<String, String, Int> = Triple(found.view.root, found.path, found.decl.start)

  private fun answer(name: String, found: List<Found>, certain: Boolean = true, byName: Boolean = false): Resolution {
    val distinct = found.distinctBy { key(it) }
    return when {
      distinct.isEmpty() -> Resolution.Nothing
      distinct.size == 1 && certain -> Resolution.Exact(target(distinct[0]))
      else -> Resolution.Candidates(name, nearestFirst(from, distinct.map { target(it) }, home.root), distinct.size, byName)
    }
  }

  /** The names of the file level called [name] of a kind [wanted] takes, in [namespace] (null: in any). */
  private fun named(name: String, namespace: String?, wanted: (SymbolKind) -> Boolean): List<Found> {
    val out = ArrayList<Found>()
    for (view in views) {
      for (target in view.namedAnyCase(name)) {
        if (langOf(target.relative) != Lang.PHP || !wanted(target.decl.kind) || !sameName(target.decl.kind, target.decl.name, name)) continue
        val file = view.file(target.relative) ?: continue
        if (topLevel(file, target.decl) && (namespace == null || sameAsciiCase(namespaceOf(file, target.decl.start), namespace))) out += Found(view, target.relative, file, target.decl)
      }
    }
    return out
  }

  private fun classes(fqn: String): List<Found> {
    vendorHolds = false
    return named(fqn.substringAfterLast('\\'), fqn.substringBeforeLast('\\', ""), ::isType).ifEmpty { vendored(fqn) }
  }

  // ---- vendored packages (ruling 6)

  private fun under(folder: String, rest: String): String = if (folder.isEmpty()) rest else "$folder/$rest"

  private fun exists(view: IndexView, path: String): Boolean =
    view.file(path) != null || (vendoredPath(path) && path.substringAfterLast('/') in view.list(path.substringBeforeLast('/', "")))

  /** The class [fqn] in a package under a `vendor` folder beside a `composer.json` of a root, parsed now. */
  private fun vendored(fqn: String): List<Found> {
    val out = ArrayList<Found>()
    for (view in views) {
      for (composer in view.find("composer.json").take(COMPOSERS_MAX)) {
        val maps = vendorMaps(view, composer.substringBeforeLast('/', ""))
        if (maps.keys.any { it.isNotEmpty() && fqn.startsWith(it, ignoreCase = true) }) vendorHolds = true
        val name = fqn.substringAfterLast('\\')
        val namespace = fqn.substringBeforeLast('\\', "")
        val paths = phpClassFiles(fqn, maps) { exists(view, it) }
        // More places than are looked into: none of them is taken for the one.
        if (paths.size > REFS_MAX) {
          lost = true
          continue
        }
        for (path in paths) {
          val file = view.vendored(path) ?: continue
          for (decl in file.decls) {
            if (sameAsciiCase(decl.name, name) && isType(decl.kind) && topLevel(file, decl) && sameAsciiCase(namespaceOf(file, decl.start), namespace)) out += Found(view, path, file, decl)
          }
        }
      }
    }
    return out
  }

  /** PSR-4 prefix to folders (from the root, ending in `/`) of the packages under [folder]'s `vendor`: Composer's own map when it is there, else each package's `composer.json`. */
  private fun vendorMaps(view: IndexView, folder: String): Map<String, List<String>> =
    shared.vendorMaps.getOrPut(view) { HashMap() }.getOrPut(folder) { vendorMapsNow(view, folder) }

  private fun vendorMapsNow(view: IndexView, folder: String): Map<String, List<String>> {
    val vendor = under(folder, "vendor")
    val out = LinkedHashMap<String, ArrayList<String>>()
    val generated = view.read("$vendor/composer/autoload_psr4.php")
    if (generated != null) {
      for (line in generated.lineSequence().take(LINES_MAX)) {
        if (line.length > LINE_MAX) continue
        val open = line.indexOf('\'')
        val close = if (open < 0) -1 else line.indexOf('\'', open + 1)
        if (close < 0 || line.indexOf("=>", close) < 0) continue
        val prefix = line.substring(open + 1, close).replace("\\\\", "\\")
        var at = line.indexOf(VENDOR_DIR, close)
        while (at >= 0) {
          val from = at + VENDOR_DIR.length
          val to = line.indexOf('\'', from)
          if (to < 0) break
          folderInside(line.substring(from, to).trimStart('/'))?.let { out.getOrPut(prefix) { ArrayList() } += "$vendor/$it" }
          at = line.indexOf(VENDOR_DIR, to)
        }
      }
      return out
    }
    var read = 0
    for (owner in view.list(vendor).take(PACKAGES_MAX)) {
      if (owner.startsWith(".") || owner == "composer" || owner == "bin") continue
      for (name in view.list("$vendor/$owner").take(PACKAGES_MAX)) {
        if (read++ >= PACKAGES_MAX) return out
        val text = view.read("$vendor/$owner/$name/composer.json") ?: continue
        for ((prefix, folders) in psr4(text)) for (inside in folders) out.getOrPut(prefix) { ArrayList() } += "$vendor/$owner/$name/$inside"
      }
    }
    return out
  }

  /** Whether a class of the full name [fqn] would be the project's own: under a PSR-4 prefix of a root's `composer.json`, or in the clicked file's namespace. */
  private fun own(fqn: String, at: Int): Boolean {
    val namespace = fqn.substringBeforeLast('\\', "")
    if (sameAsciiCase(namespace, namespaceAt(symbols, at))) return true
    for (view in views) {
      for (composer in view.find("composer.json").take(COMPOSERS_MAX)) {
        val prefixes = shared.prefixes.getOrPut(view) { HashMap() }.getOrPut(composer) { java.util.Optional.ofNullable(view.read(composer)?.let { psr4(it).keys.toSet() }) }.orElse(null) ?: continue
        if (prefixes.any { it.isNotEmpty() && fqn.startsWith(it, ignoreCase = true) }) return true
      }
    }
    return false
  }

  // ---- types

  private fun self(at: Int): Found? = classAt(symbols, at)?.let { Found(home, from, symbols, it) }

  private fun unknown(): List<Found> {
    lost = true
    untyped = true
    return emptyList()
  }

  /** The classes a type's name, written at [at] of [file], stands for; [self] is the class it is written in. None, and noted, when it is in no root. */
  private fun types(written: String, file: Found, at: Int, self: Found?): List<Found> {
    when (written.lowercase()) {
      "self", "static" -> return self?.let { listOf(it) } ?: unknown()
      "parent" -> return self?.let { parents(it) } ?: unknown()
    }
    if (written == PHP_ANONYMOUS) {
      val nameless = file.symbols.decls.filter { it.name == PHP_ANONYMOUS && it.kind == SymbolKind.TYPE }
      return if (nameless.size == 1) listOf(Found(file.view, file.path, file.symbols, nameless[0])) else unknown()
    }
    val fqn = phpFqn(written, namespaceAt(file.symbols, at), usesAt(file.symbols, at), SymbolKind.TYPE)
    val found = classes(fqn)
    if (found.isEmpty()) {
      lost = true
      if (outside == null) outside = fqn
    }
    return found
  }

  /** What a class extends. A class that says it extends `parent` or `self` (no PHP, yet it can be typed) extends nothing that can be followed. */
  private fun parents(of: Found): List<Found> {
    val written = of.decl.type ?: return emptyList()
    return when (written.lowercase()) {
      "self", "static", "parent" -> unknown()
      else -> types(written, of, of.decl.start, of)
    }
  }

  /** Whether [member] stands in the body of [of] and not of another type of that name in the same file. */
  private fun belongs(of: Found, member: Decl, sameName: List<Decl>): Boolean {
    if (sameName.size <= 1) return true
    var nearest: Decl? = null
    for (decl in sameName) if (decl.start <= member.start && (nearest == null || decl.start > nearest.start)) nearest = decl
    return nearest != null && nearest.start == of.decl.start
  }

  /** The members called [name] of a kind [role] asks for: the class's own, else its traits', else its parent's, else its interfaces'. */
  private fun members(of: Found, name: String, role: SymbolKind?, depth: Int, seen: HashSet<Triple<String, String, Int>>): List<Found> {
    if (depth > DEPTH_MAX) {
      lost = true
      return emptyList()
    }
    if (!seen.add(key(of))) return emptyList()
    val file = of.symbols
    val sameName = file.decls.filter { it.name == of.decl.name && isType(it.kind) }
    val own = ArrayList<Found>()
    val traits = ArrayList<Decl>()
    val extended = ArrayList<Decl>()
    val implemented = ArrayList<Decl>()
    val body = file.decls.firstOrNull { it.kind == SymbolKind.PARAMETER && it.name == "\$this" && it.start == of.decl.start }?.scope?.first ?: Int.MAX_VALUE
    for (decl in file.decls) {
      if (decl.owner != of.decl.name || decl.scope != null || !belongs(of, decl, sameName)) continue
      if (decl.kind == SymbolKind.IMPORT) {
        when {
          decl.start > body -> traits += decl
          decl.type == of.decl.type && of.decl.kind != SymbolKind.INTERFACE -> extended += decl
          else -> implemented += decl
        }
      }
      else if (sameName(decl.kind, decl.name, name) && fitsRole(decl.kind, role) && !topLevel(file, decl)) own += Found(of.view, of.path, file, decl)
    }
    // A member only the doc comment declares is the class's when nothing real is found through its traits and parents.
    val onlyDoc = own.isNotEmpty() && own.all { it.decl.labels == PHP_DOC_MEMBER }
    if (own.isNotEmpty() && !onlyDoc) return own
    if (onlyDoc) {
      val wasLost = lost
      var unknown = false
      for (group in listOf(traits, extended, implemented)) {
        val through = ArrayList<Found>()
        for (from in group.take(SUPERS_MAX)) {
          // Traits whose methods are renamed may bring a real one: then the doc member is not certain.
          val written = from.type ?: run {
            unknown = true
            null
          } ?: continue
          for (type in types(written, of, from.start, of)) through += members(type, name, role, depth + 1, seen)
        }
        val real = through.filter { it.decl.labels != PHP_DOC_MEMBER }
        if (real.isNotEmpty()) return real
      }
      lost = wasLost || unknown
      return own
    }
    for (group in listOf(traits, extended, implemented)) {
      val through = ArrayList<Found>()
      for (from in group.take(SUPERS_MAX)) {
        val written = from.type
        if (written == null) {
          // Traits whose methods are renamed: what comes through them is not known.
          lost = true
          continue
        }
        for (type in types(written, of, from.start, of)) through += members(type, name, role, depth + 1, seen)
      }
      if (through.isNotEmpty()) return through
    }
    return emptyList()
  }

  /** The class a member's declaration stands in. */
  private fun classOf(member: Found): Found? {
    var nearest: Decl? = null
    for (decl in member.symbols.decls) {
      if (decl.name == member.decl.owner && isType(decl.kind) && decl.start <= member.decl.start && (nearest == null || decl.start > nearest.start)) nearest = decl
    }
    return nearest?.let { Found(member.view, member.path, member.symbols, it) }
  }

  /** The classes of the value a member or function gives, by the type its declaration states; [receiver] is what `static` means. */
  private fun valueOf(declared: Found, receiver: Found?): List<Found> {
    val type = declared.decl.type ?: return unknown()
    val within = if (declared.decl.owner != null && !topLevel(declared.symbols, declared.decl)) classOf(declared) else null
    return when (type.lowercase()) {
      "static" -> (receiver ?: within)?.let { listOf(it) } ?: unknown()
      // The class that says it, or, said in a trait, the class that uses it: which of the two is not told here, so both are followed.
      "self" -> listOfNotNull(receiver, within).distinctBy { key(it) }.ifEmpty { unknown() }
      else -> types(type, declared, declared.decl.start, within)
    }
  }

  private fun head(written: String, at: Int): List<Found> {
    val here = Found(home, from, symbols, Decl("", SymbolKind.IMPORT, null, at, 1, null, false, ""))
    return when {
      written.startsWith("$") -> {
        val decl = resolveLocal(symbols, Use(written, at, null, false)) ?: return unknown()
        if (decl.name == "\$this") return symbols.decls.firstOrNull { it.start == decl.start && isType(it.kind) }?.let { listOf(Found(home, from, symbols, it)) } ?: unknown()
        val type = decl.type ?: return unknown()
        types(type, here, decl.start, self(at))
      }
      written.startsWith("new ") -> types(written.substring(4), here, at, self(at))
      written.endsWith("()") -> functions(written.dropLast(2), at).ifEmpty { return unknown() }.flatMap { valueOf(it, null) }
      else -> types(written, here, at, self(at))
    }
  }

  /** A name after an arrow or two colons. */
  fun member(use: Use): Resolution {
    val before = use.qualifier ?: return every(use)
    // The chain as the parser wrote it: a head, then steps each led in by `->` or `::`.
    val steps = ArrayList<Pair<Boolean, String>>()
    var cut = before.length
    var at = before.length
    var guard = 0
    while (at > 0 && guard++ < CHAIN_STEPS) {
      val arrow = before.lastIndexOf("->", at - 1)
      val colons = before.lastIndexOf("::", at - 1)
      val split = maxOf(arrow, colons)
      if (split < 0) break
      steps += (split == colons) to before.substring(split + 2, cut)
      cut = split
      at = split
    }
    var classes = head(before.substring(0, cut), use.start)
    for ((static, step) in steps.asReversed()) {
      val call = step.endsWith("()")
      val name = step.removeSuffix("()").removePrefix("$")
      val role = if (call) SymbolKind.METHOD else if (static && !step.startsWith("$")) SymbolKind.CONSTANT else SymbolKind.FIELD
      val next = ArrayList<Found>()
      for (of in classes.take(REFS_MAX)) {
        val found = members(of, name, role, 0, HashSet())
        if (found.isEmpty()) {
          lost = true
          untyped = true
        }
        for (one in found) next += valueOf(one, of)
      }
      if (classes.size > REFS_MAX) lost = true
      classes = next.distinctBy { key(it) }
    }
    if (classes.isEmpty()) {
      val known = outside
      if (known == null || untyped) return every(use)
      return if (builtinClass(known) || !(vendorHolds || own(known, use.start))) Resolution.Outside(known) else every(use)
    }
    val name = use.name.removePrefix("$")
    val found = ArrayList<Found>()
    for (of in classes.take(REFS_MAX)) {
      val here = members(of, name, use.role, 0, HashSet())
      if (here.isEmpty()) lost = true
      found += here
    }
    if (classes.size > REFS_MAX) lost = true
    val distinct = found.distinctBy { key(it) }
    return when {
      distinct.isNotEmpty() -> answer(name, distinct, !lost)
      // Wholly known and without such a member: there is none. Else it may come from what is not known.
      classes.size == 1 && outside == null && !untyped -> Resolution.Nothing
      else -> every(use)
    }
  }

  /** Every member of that name in every root: what is shown when the type before the arrow is not known. */
  private fun every(use: Use): Resolution {
    val name = use.name.removePrefix("$")
    val found = ArrayList<Found>()
    for (view in views) {
      for (target in view.namedAnyCase(name)) {
        if (langOf(target.relative) != Lang.PHP || target.decl.owner == null || !fitsRole(target.decl.kind, use.role) || !sameName(target.decl.kind, target.decl.name, name)) continue
        val file = view.file(target.relative) ?: continue
        if (!topLevel(file, target.decl)) found += Found(view, target.relative, file, target.decl)
      }
    }
    return answer(name, found, certain = false, byName = true)
  }

  // ---- names of the file level

  private fun functions(written: String, at: Int): List<Found> = callables(written, at, SymbolKind.FUNCTION)

  /** The functions or constants a written name stands for: the namespace's, else the global ones. */
  private fun callables(written: String, at: Int, kind: SymbolKind): List<Found> {
    val namespace = namespaceAt(symbols, at)
    val fqn = phpFqn(written, namespace, usesAt(symbols, at), kind)
    val found = named(fqn.substringAfterLast('\\'), fqn.substringBeforeLast('\\', "")) { it == kind }
    if (found.isNotEmpty() || '\\' in written || fqn != inNamespace(namespace, written) || namespace.isEmpty()) return found
    return named(written, "") { it == kind }
  }

  fun plain(use: Use): Resolution {
    if (use.name.startsWith("$")) return if (use.name in PHP_SUPERGLOBALS) Resolution.Outside(use.name) else Resolution.Nothing
    val written = (use.qualifier ?: "") + use.name
    val at = use.start
    return when (use.role) {
      SymbolKind.TYPE, SymbolKind.INTERFACE -> type(written, at)
      SymbolKind.FUNCTION, SymbolKind.CONSTANT -> {
        val kind = use.role
        val found = callables(written, at, kind)
        if (found.isNotEmpty()) return answer(use.name, found)
        val bare = '\\' !in written
        if (bare && (if (kind == SymbolKind.FUNCTION) asciiLower(written) in BUILTIN_FUNCTIONS_LOWER else written in BUILTIN_CONSTANTS)) return Resolution.Outside(written)
        if (kind == SymbolKind.CONSTANT) {
          // A bare name where the parser saw no sign of a type may still be one.
          val types = classes(phpFqn(written, namespaceAt(symbols, at), usesAt(symbols, at), SymbolKind.TYPE))
          if (types.isNotEmpty()) return answer(use.name, types, certain = false)
        }
        if (!bare) Resolution.Nothing else answer(use.name, named(written, null) { it == kind }, certain = false, byName = true)
      }
      else -> Resolution.Nothing
    }
  }

  private fun type(written: String, at: Int): Resolution {
    when (written.lowercase()) {
      "self", "static" -> return self(at)?.let { Resolution.Exact(target(it)) } ?: Resolution.Nothing
      "parent" -> {
        val of = self(at) ?: return Resolution.Nothing
        val found = parents(of)
        if (found.isNotEmpty()) return answer(written, found, !lost)
        val known = outside ?: return Resolution.Nothing
        return if (builtinClass(known) || !(vendorHolds || own(known, at))) Resolution.Outside(known) else Resolution.Nothing
      }
    }
    val uses = usesAt(symbols, at)
    val fqn = phpFqn(written, namespaceAt(symbols, at), uses, SymbolKind.TYPE)
    val found = classes(fqn)
    if (found.isNotEmpty()) return answer(fqn.substringAfterLast('\\'), found, !lost)
    val held = vendorHolds
    if (builtinClass(fqn)) return Resolution.Outside(fqn)
    val bare = '\\' !in written && broughtAs(uses, null, written, anyCase = true) == null
    if (!bare) return if (held || own(fqn, at)) Resolution.Nothing else Resolution.Outside(fqn)
    if (builtinClass(written)) return Resolution.Outside(written)
    // Nowhere under its own namespace: every class of that name is listed, none is opened.
    return answer(written, named(written, null, ::isType), certain = false, byName = true)
  }

  private companion object {
    const val COMPOSERS_MAX = 20
    const val PACKAGES_MAX = 300
    const val LINES_MAX = 20_000
    const val LINE_MAX = 2_000
    const val DEPTH_MAX = 8
    const val SUPERS_MAX = 50
    const val REFS_MAX = 8
    const val CHAIN_STEPS = 16
    const val VENDOR_DIR = "\$vendorDir . '"
  }
}
