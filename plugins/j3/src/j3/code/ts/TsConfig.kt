package j3.code.ts

import j3.code.jsonMap
import j3.code.jsonObject
import j3.code.jsonStrings

/** A JSON text with comments and trailing commas, as `tsconfig.json` allows them, made plain JSON: both are blanked out, strings are left as they are. */
fun looseJson(text: String): String {
  val out = StringBuilder(text.length)
  val n = text.length
  var i = 0
  // Where the last character that is neither blank nor comment was put, to take back a comma before a closing bracket.
  var last = -1
  while (i < n) {
    val c = text[i]
    when {
      c == '"' -> {
        val start = i
        i++
        while (i < n && text[i] != '"') i += if (text[i] == '\\') 2 else 1
        i = minOf(n, i + 1)
        out.append(text, start, i)
        last = out.length - 1
      }
      c == '/' && i + 1 < n && text[i + 1] == '/' -> {
        while (i < n && text[i] != '\n') i++
      }
      c == '/' && i + 1 < n && text[i + 1] == '*' -> {
        val close = text.indexOf("*/", i + 2)
        i = if (close < 0) n else close + 2
      }
      else -> {
        if ((c == '}' || c == ']') && last >= 0 && out[last] == ',') out.setCharAt(last, ' ')
        out.append(c)
        if (!c.isWhitespace()) last = out.length - 1
        i++
      }
    }
  }
  return out.toString()
}

/** What a `tsconfig.json` or `jsconfig.json` says of where modules are: its `baseUrl`, its `paths`, and the config it extends, each as written. */
data class TsPaths(val baseUrl: String?, val paths: Map<String, List<String>>, val extends: String?)

/** The paths of a config file's text, or null when it is not JSON even with comments and trailing commas taken out. */
fun tsPaths(tsconfig: String): TsPaths? {
  val root = jsonObject(looseJson(tsconfig)) ?: return null
  val options = jsonMap(root, "compilerOptions")
  val paths = LinkedHashMap<String, List<String>>()
  for ((pattern, targets) in jsonMap(options, "paths")) {
    if (paths.size >= PATHS_MAX) break
    paths[pattern] = jsonStrings(targets).take(TARGETS_MAX)
  }
  return TsPaths(options["baseUrl"] as? String, paths, jsonStrings(root["extends"]).firstOrNull())
}

private const val PATHS_MAX = 500
private const val TARGETS_MAX = 20
private const val EXTENDS_MAX = 5

/** [relative] seen from the folder [base] ("" is the root), `.` and `..` worked out; null when it is absolute or climbs out of the root. */
internal fun joinInside(base: String, relative: String): String? {
  if (relative.startsWith("/") || relative.indexOf('\\') >= 0 || relative.indexOf('\u0000') >= 0) return null
  val parts = ArrayList<String>()
  for (part in base.split('/')) if (part.isNotEmpty()) parts += part
  for (part in relative.split('/')) {
    when (part) {
      "", "." -> Unit
      ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.size - 1)
      else -> parts += part
    }
  }
  return parts.joinToString("/")
}

private fun folderOf(path: String): String = path.substringBeforeLast('/', "")

/**
 * The config in force for [file]: the nearest `tsconfig.json`, else `jsconfig.json`, in a folder above it, among
 * [configs] (by their paths in the root), with what it extends followed at most five deep and only inside the root.
 * In the answer the base folder and the targets of the paths are folders of the root ("" the root itself), a target
 * that leaves the root is dropped, and `extends` is null.
 */
fun tsConfigFor(file: String, configs: Map<String, TsPaths>): TsPaths? {
  var folder = folderOf(file)
  var found: String? = null
  while (true) {
    val prefix = if (folder.isEmpty()) "" else "$folder/"
    found = listOf("${prefix}tsconfig.json", "${prefix}jsconfig.json").firstOrNull { it in configs }
    if (found != null || folder.isEmpty()) break
    folder = folderOf(folder)
  }
  var path = found ?: return null
  var base: String? = null
  var paths: Map<String, List<String>> = emptyMap()
  val seen = HashSet<String>()
  var depth = 0
  while (depth++ <= EXTENDS_MAX && seen.add(path)) {
    val config = configs[path] ?: break
    val home = folderOf(path)
    val ownBase = config.baseUrl?.let { joinInside(home, it) }
    if (base == null) base = ownBase
    if (paths.isEmpty() && config.paths.isNotEmpty()) {
      val from = ownBase ?: home
      paths = config.paths.mapValues { (_, targets) -> targets.mapNotNull { joinInside(from, it) } }
    }
    val parent = config.extends ?: break
    if (!(parent.startsWith("./") || parent.startsWith("../"))) break
    val named = joinInside(home, parent) ?: break
    path = if (named in configs || named.endsWith(".json")) named else "$named.json"
  }
  return TsPaths(base, paths, null)
}

/** The conditions that hold for an `import`, and for a CommonJS `require`. As Node has it, the first of an object's conditions that holds is taken, in the order they are written. */
private val CONDITIONS = setOf("types", "import", "module", "browser", "node", "default")
private val REQUIRE_CONDITIONS = setOf("types", "require", "node", "default")

/** What a condition that holds gives when it is written as null: the export is closed, and no later condition is looked at. */
private const val CLOSED = "\u0000closed"

private fun open(found: String?): String? = if (found == CLOSED) null else found

private fun condition(value: Any?, depth: Int, holds: Set<String>): String? {
  if (depth > 8) return null
  if (value == null) return CLOSED
  if (value is String) return value
  // In a list what gives nothing is passed over for the next; a list that gave nothing and held a null closes the export, as Node has it.
  if (value is List<*>) {
    var closed = false
    for (item in value.take(TARGETS_MAX)) {
      val found = condition(item, depth + 1, holds)
      if (found == CLOSED) closed = true else if (found != null) return found
    }
    return if (closed) CLOSED else null
  }
  if (value is Map<*, *>) {
    var looked = 0
    for ((name, inner) in value) {
      if (looked++ > PATHS_MAX) break
      if (name in holds) condition(inner, depth + 1, holds)?.let { return it }
    }
  }
  return null
}

/**
 * The file a `package.json` gives for [subpath] (`.` for the package itself, `./feature/x` for a path into it), as
 * written there: through `exports` (a string, the subpaths, one `*`, the conditions `types`, `import`, `default`
 * and their like), else `types`, `module`, `main`. With `exports`, a subpath that is not exported is null; without,
 * a path into the package is that path. For a CommonJS `require` ([require]) the condition `require` holds and
 * `import` does not, so what is exported for `import` alone is null; the fields outside `exports` are then `types`, `main`, `module`.
 */
fun packageEntry(packageJson: String, subpath: String, require: Boolean = false): String? {
  val root = jsonObject(packageJson) ?: return null
  val order = if (require) REQUIRE_CONDITIONS else CONDITIONS
  if ("exports" in root) {
    val exports = root["exports"]
    val keyed = exports is Map<*, *> && exports.keys.any { it is String && it.startsWith(".") }
    if (!keyed) return if (subpath == ".") open(condition(exports, 0, order)) else null
    return keyedEntry(exports as Map<*, *>, subpath, order)
  }
  if (subpath != ".") return subpath
  val fields = if (require) listOf("types", "typings", "main", "module") else listOf("types", "typings", "module", "main")
  return fields.firstNotNullOfOrNull { root[it] as? String }
}

/**
 * What a package's own `imports` give for [specifier] (`#util/x`), as written there: a path in the package
 * (`./src/x.ts`) or another package's name; null when they map nothing (the compiler's `loadModuleFromImports`).
 */
fun packageImport(packageJson: String, specifier: String, require: Boolean = false): String? {
  val imports = jsonObject(packageJson)?.get("imports") as? Map<*, *> ?: return null
  return keyedEntry(imports, specifier, if (require) REQUIRE_CONDITIONS else CONDITIONS)
}

/** The entry of a map keyed by subpaths (`exports`, `imports`) for [subpath]: an exact key, else the pattern of one `*` that fits best. */
private fun keyedEntry(map: Map<*, *>, subpath: String, order: Set<String>): String? {
  if (subpath in map) return open(condition(map[subpath], 0, order))
  // The pattern with the longest part before its star is the one, of two such the longer pattern; what it gives, or that it is closed, is the answer.
  var best: Any? = null
  var bestMiddle = ""
  var bestPrefix = -1
  var bestLength = -1
  var count = 0
  for ((key, value) in map) {
    // Past the entries read a more fitting one may stand: then nothing is certain.
    if (count++ > PATHS_MAX) return null
    if (key !is String) continue
    val star = key.indexOf('*')
    if (star < 0 || key.indexOf('*', star + 1) >= 0) continue
    val prefix = key.substring(0, star)
    val suffix = key.substring(star + 1)
    if (subpath.length < prefix.length + suffix.length || !subpath.startsWith(prefix) || !subpath.endsWith(suffix)) continue
    if (prefix.length < bestPrefix || (prefix.length == bestPrefix && key.length <= bestLength)) continue
    best = value
    bestLength = key.length
    bestMiddle = subpath.substring(prefix.length, subpath.length - suffix.length)
    bestPrefix = prefix.length
  }
  if (bestPrefix < 0) return null
  return open(condition(best, 0, order))?.replace("*", bestMiddle)
}

private fun segmentFits(pattern: String, name: String): Boolean {
  val star = pattern.indexOf('*')
  if (star < 0) return pattern == name
  val prefix = pattern.substring(0, star)
  val suffix = pattern.substring(star + 1).replace("*", "")
  return name.length >= prefix.length + suffix.length && name.startsWith(prefix) && name.endsWith(suffix)
}

private fun globFits(pattern: List<String>, at: Int, path: List<String>, from: Int, budget: IntArray): Boolean {
  if (budget[0]-- <= 0) return false
  if (at == pattern.size) return from == path.size
  if (pattern[at] == "**") return (from..path.size).any { globFits(pattern, at + 1, path, it, budget) }
  return from < path.size && segmentFits(pattern[at], path[from]) && globFits(pattern, at + 1, path, from + 1, budget)
}

/** Those of [folders] (each holding a `package.json`, by their paths in the root) that the `workspaces` of a root `package.json` name, in the patterns' order. */
fun workspaceDirs(packageJson: String, folders: List<String>): List<String> {
  val root = jsonObject(packageJson) ?: return emptyList()
  val patterns = jsonStrings(root["workspaces"]).ifEmpty { jsonStrings(jsonMap(root, "workspaces")["packages"]) }
  val out = LinkedHashSet<String>()
  for (written in patterns.take(TARGETS_MAX * 5)) {
    if (written.startsWith("!")) continue
    val pattern = (joinInside("", written) ?: continue).split('/').take(16)
    for (folder in folders) if (globFits(pattern, 0, folder.split('/'), 0, intArrayOf(2_000))) out += folder
  }
  return out.toList()
}

private val EXTENSIONS = listOf(".ts", ".tsx", ".d.ts", ".js", ".jsx", ".mjs", ".cjs")
private val WRITTEN = mapOf(".js" to listOf(".ts", ".tsx", ".d.ts", ".js", ".jsx"), ".jsx" to listOf(".tsx", ".jsx"), ".mjs" to listOf(".mts", ".d.mts", ".mjs"), ".cjs" to listOf(".cts", ".d.cts", ".cjs"))
private val SOURCE = listOf(".ts", ".tsx", ".mts", ".cts")
private val STYLES = listOf(".css", ".scss", ".less")

/** The file a path without or with an extension stands for: itself, its TypeScript twin for a `.js` name, the extensions in their order, then its `index`. */
private fun probe(path: String, exists: (String) -> Boolean, read: ((String) -> String?)? = null): String? {
  if (path.isEmpty()) return null
  for ((written, tried) in WRITTEN) {
    if (!path.endsWith(written)) continue
    val stem = path.substring(0, path.length - written.length)
    for (extension in tried) if (exists(stem + extension)) return stem + extension
  }
  if (SOURCE.any { path.endsWith(it) } && exists(path)) return path
  // A stylesheet imported for its classes (a CSS module) is itself.
  if (STYLES.any { path.endsWith(it) } && exists(path)) return path
  for (extension in EXTENSIONS) if (exists(path + extension)) return path + extension
  // A folder with a `package.json` is the file its `types`, `typings` or `main` names, before its index (the compiler's `loadNodeModuleFromDirectory`).
  if (read != null) {
    val manifest = read("$path/package.json")
    val fields = manifest?.let { jsonObject(it) }
    // A package.json that cannot be read (half-written) may name another file: its folder is not answered by its index.
    if (manifest != null && fields == null) return null
    val entry = listOf("types", "typings", "main").firstNotNullOfOrNull { fields?.get(it) as? String }
    if (entry != null) joinInside(path, entry)?.let { inside -> probe(inside, exists)?.let { return it } }
  }
  for (extension in EXTENSIONS) if (exists("$path/index$extension")) return "$path/index$extension"
  return null
}

/** The file of [subpath] of the package in [folder], through its `package.json` when [read] gives one. */
private fun inPackage(folder: String, subpath: String, exists: (String) -> Boolean, read: (String) -> String?, require: Boolean, manifest: String? = read("$folder/package.json")): String? {
  val text = manifest
  if (text != null) {
    if (jsonObject(text) == null) return null
    val entry = packageEntry(text, subpath, require)
    if (entry != null) joinInside(folder, entry)?.let { inside -> probe(inside, exists)?.let { return it } }
    if (jsonObject(text)?.containsKey("exports") == true) return null
  }
  return joinInside(folder, subpath)?.let { probe(it, exists) }
}

/**
 * The file in the root that an import's [specifier], written in the file [from], names; null when it is in no file
 * of the root. Tried in order: a relative path; the `paths` and the base folder of [config] (as [tsConfigFor] gives
 * it); a package of the root by its name ([packages]: name to folder); `node_modules/<name>` in the folders above
 * [from] (ruling 6). [exists] says whether a path is a file of the root and [read] gives a `package.json`'s text;
 * both answer only inside the root, so nothing found here lies outside it. [require] says the specifier stands in a
 * CommonJS `require`, which reads a package's `exports` in its own order.
 */
fun moduleFile(
  from: String,
  specifier: String,
  config: TsPaths?,
  packages: Map<String, String>,
  exists: (String) -> Boolean,
  read: (String) -> String? = { null },
  require: Boolean = false,
): String? {
  if (specifier.isEmpty() || specifier.length > 500 || specifier.startsWith("/") || specifier.indexOf('\\') >= 0) return null
  val folder = folderOf(from)
  if (specifier == "." || specifier == ".." || specifier.startsWith("./") || specifier.startsWith("../")) {
    return joinInside(folder, specifier)?.let { probe(it, exists, read) }
  }
  if (specifier.startsWith("#")) {
    // A package's own `imports`: those of the nearest `package.json` above the file, whether or not it has any.
    var above = folder
    while (true) {
      val text = read(if (above.isEmpty()) "package.json" else "$above/package.json")
      if (text != null) {
        val entry = packageImport(text, specifier, require) ?: return null
        if (entry.startsWith("./")) return joinInside(above, entry)?.let { probe(it, exists, read) }
        // Another package's name, as Node allows; never another `#` name or a path out of the package.
        if (entry.startsWith("#") || entry.startsWith("/") || entry.startsWith(".")) return null
        // Looked for from the package that maps it, not from the file that imports it.
        return moduleFile(if (above.isEmpty()) "package.json" else "$above/package.json", entry, config, packages, exists, read, require)
      }
      if (above.isEmpty()) return null
      above = folderOf(above)
    }
  }
  if (specifier.split('/').any { it == ".." || it == "." }) return null
  if (config != null) {
    // The pattern with the longest part before its star wins, as the compiler has it; a pattern without a star must fit whole.
    var best: List<String>? = null
    var bestPrefix = -1
    var middle = ""
    for ((pattern, targets) in config.paths) {
      val star = pattern.indexOf('*')
      if (star < 0) {
        if (pattern == specifier && pattern.length > bestPrefix) {
          best = targets
          bestPrefix = pattern.length
          middle = ""
        }
        continue
      }
      val prefix = pattern.substring(0, star)
      val suffix = pattern.substring(star + 1)
      if (specifier.length < prefix.length + suffix.length || !specifier.startsWith(prefix) || !specifier.endsWith(suffix) || prefix.length <= bestPrefix) continue
      best = targets
      bestPrefix = prefix.length
      middle = specifier.substring(prefix.length, specifier.length - suffix.length)
    }
    if (best != null) for (target in best) joinInside("", target.replace("*", middle))?.let { inside -> probe(inside, exists, read)?.let { return it } }
    val base = config.baseUrl
    if (base != null) joinInside(base, specifier)?.let { inside -> probe(inside, exists, read)?.let { return it } }
  }
  val parts = specifier.split('/')
  val nameParts = if (specifier.startsWith("@")) 2 else 1
  if (parts.size < nameParts) return null
  val name = parts.take(nameParts).joinToString("/")
  val subpath = if (parts.size == nameParts) "." else "./" + parts.drop(nameParts).joinToString("/")
  val own = packages[name]
  if (own != null) return inPackage(own, subpath, exists, read, require)
  var above = folder
  while (true) {
    val home = if (above.isEmpty()) "node_modules/$name" else "$above/node_modules/$name"
    if (exists("$home/package.json")) {
      // Read once: a half-written package.json of the nearer package hides the outer ones, nothing is certain there.
      val manifest = read("$home/package.json")
      if (manifest != null && jsonObject(manifest) == null) return null
      inPackage(home, subpath, exists, read, require, manifest)?.let { return it }
    }
    else if (subpath != ".") probe("$home/${subpath.substring(2)}", exists)?.let { return it }
    else probe(home, exists)?.let { return it }
    if (above.isEmpty()) return null
    above = folderOf(above)
  }
}
