package j3.code

/**
 * The parts of navigation through the IDE's own Java, Kotlin and Python plugins that need no platform: which folders
 * of a root are the plugins' source roots, and which modules the j3 window holds for them. A module is made only for
 * a root in which a tab of one of these languages was opened, and its content is only the source roots found here,
 * never the whole repository (plan ruling 11).
 */

/** The languages whose clicks go through the IDE's own plugins, not through j3's index. */
val PLUGIN_LANGUAGES: Set<Lang> = setOf(Lang.JAVA, Lang.KOTLIN, Lang.PYTHON)

/** Whether a file of this name is of a language of [PLUGIN_LANGUAGES]. */
fun pluginLanguage(fileName: String): Boolean = langOf(fileName) in PLUGIN_LANGUAGES

private val PACKAGE = Regex("""package\s+([A-Za-z_$][\w$]*(?:\s*\.\s*[A-Za-z_$][\w$]*)*)""")
private val ANNOTATION = Regex("""@[\w:.]+(?:\s*\((?:[^()]|\([^()]*\))*\))?""")

/**
 * The package a Java or Kotlin file declares, from the head of its text: the `package` line that comes before
 * anything else but comments and annotations. Null when there is none.
 */
fun packageOf(head: String): String? {
  var at = 0
  while (at < head.length) {
    val c = head[at]
    when {
      c.isWhitespace() -> at++
      head.startsWith("//", at) -> at = head.indexOf('\n', at).let { if (it < 0) head.length else it + 1 }
      head.startsWith("/*", at) -> at = head.indexOf("*/", at + 2).let { if (it < 0) return null else it + 2 }
      c == '@' -> at = ANNOTATION.matchAt(head, at)?.range?.last?.plus(1) ?: return null
      else -> {
        val match = PACKAGE.matchAt(head, at) ?: return null
        return match.groupValues[1].filterNot { it.isWhitespace() }
      }
    }
  }
  return null
}

private fun parentOf(path: String): String = path.substringBeforeLast('/', "")

/**
 * The source roots of [files] (paths from the top of a root): the folder left when the folders of a file's package
 * are taken off the file's folder. A file with no package gives its own folder. A file whose folder does not end in
 * its package gives nothing when [strict] (Java), and its own folder otherwise (Kotlin allows it). Sorted.
 */
fun sourceRoots(files: List<String>, strict: Boolean, packageOf: (String) -> String?): List<String> {
  val roots = sortedSetOf<String>()
  for (file in files) {
    val folder = parentOf(file)
    val pkg = packageOf(file)?.takeIf { it.isNotEmpty() }
    if (pkg == null) {
      roots += folder
      continue
    }
    val tail = pkg.replace('.', '/')
    when {
      folder == tail -> roots += ""
      folder.endsWith("/$tail") -> roots += folder.removeSuffix("/$tail")
      !strict -> roots += folder
    }
  }
  return roots.toList()
}

private val PYTHON_MARKERS = setOf("pyproject.toml", "setup.py", "setup.cfg")

/**
 * The source roots of Python in [files]: each folder with a `pyproject.toml`, `setup.py` or `setup.cfg`, or its
 * `src` folder when it keeps its packages there; with no such file, the top of the root. None for a root with no
 * Python file at all. Sorted.
 */
fun pythonRoots(files: List<String>): List<String> {
  val markers = files.filter { it.substringAfterLast('/') in PYTHON_MARKERS }.map(::parentOf).toSortedSet()
  if (markers.isEmpty()) return if (files.any { it.endsWith(".py") }) listOf("") else emptyList()
  return markers.map { folder ->
    val src = if (folder.isEmpty()) "src" else "$folder/src"
    if (files.any { it.startsWith("$src/") && it.endsWith("/__init__.py") }) src else folder
  }.sorted()
}

private fun inside(path: String, folder: String): Boolean = folder.isEmpty() || path == folder || path.startsWith("$folder/")

/** The source roots of [sourceRoots] that lie inside no other one: what a module holds as its content. Sorted. */
fun contentRoots(sourceRoots: List<String>): List<String> =
  sourceRoots.distinct().filter { root -> sourceRoots.none { other -> other != root && inside(root, other) } }.sorted()

/**
 * The folders of [children] (the folders right under [content]) that hold none of [files]: the module leaves them
 * out, so the platform reads no folder of dependencies, build output or another language under a root that is
 * the top of a repository.
 */
fun idleFolders(content: String, children: List<String>, files: List<String>): List<String> =
  children.filter { child ->
    val folder = if (content.isEmpty()) child else "$content/$child"
    files.none { it.startsWith("$folder/") }
  }.sorted()

/** One module of the j3 window for the plugins: [name] is j3's own, [sourceRoots] are whole paths. */
data class PluginModulePlan(val name: String, val root: String, val sourceRoots: List<String>, val dependsOn: List<String>)

/** The name of the module of [root]: `j3-` and the first 12 hex digits of the SHA-256 of its path. */
fun moduleName(root: String): String {
  val digest = java.security.MessageDigest.getInstance("SHA-256").digest(root.toByteArray(Charsets.UTF_8))
  return "j3-" + digest.joinToString("") { "%02x".format(it) }.take(12)
}

/**
 * The modules the window is to hold: one for each root of [withTab] (the roots in which a tab of a plugin language
 * was opened) that has source roots in [sources]. A module depends on the modules of the roots its files resolve
 * into ([viewsFor]): never on a worktree's main checkout, and never on a root that has no module.
 */
fun pluginModules(roots: List<CodeRoot>, withTab: Set<String>, sources: Map<String, List<String>>): List<PluginModulePlan> {
  val made = roots.filter { it.root in withTab && !sources[it.root].isNullOrEmpty() }
  val names = made.mapTo(HashSet()) { it.root }
  return made.map { root ->
    val others = viewsFor(root, roots).drop(1).map { it.root }.filter { it in names }
    PluginModulePlan(moduleName(root.root), root.root, sources.getValue(root.root), others.map(::moduleName))
  }
}

/** What is to change: the modules to make, and the names of j3's modules to take away. */
data class ModuleChange(val add: List<PluginModulePlan>, val remove: List<String>)

/**
 * From the modules [wanted] and those [present] (by name; the plan is known for j3's own and null for any other):
 * a module that changed is taken away and made again; only modules whose name starts with `j3-` are ever taken away.
 */
fun moduleChange(wanted: List<PluginModulePlan>, present: Map<String, PluginModulePlan?>): ModuleChange {
  val byName = wanted.associateBy { it.name }
  val remove = present.keys.filter { name -> name.startsWith("j3-") && present[name] != byName[name] }.sorted()
  val add = wanted.filter { plan -> present[plan.name] != plan }
  return ModuleChange(add, remove)
}

/** The feature release of a JDK from the version the platform reads in its `release` file: `21.0.4` → 21, `1.8.0_402` → 8; null for none. */
fun jdkFeature(version: String?): Int? {
  val digits = Regex("""(\d+)(?:\.(\d+))?""").find(version ?: return null) ?: return null
  val first = digits.groupValues[1].toIntOrNull() ?: return null
  return if (first == 1) digits.groupValues[2].toIntOrNull() else first
}
