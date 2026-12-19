package j3.talk

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import j3.code.CodeIndexService
import j3.code.CodeRoot
import j3.code.INDEXED_LANGUAGES
import j3.code.IndexLimits
import j3.code.IndexPhase
import j3.code.IndexView
import j3.code.SymbolKind
import j3.code.Target
import j3.code.langName
import j3.code.langOf
import j3.code.parserFor
import j3.code.rootOf
import j3.code.searchSymbols
import j3.code.skipReason
import j3.code.usages
import j3.nav.CodeNav
import j3.nav.RootNow
import j3.projects.J3Projects
import j3.projects.safeLine
import j3.threads.J3Thread
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

private const val MAX_RESULTS = 20
private val symbolKeys = setOf("query", "limit")
private val usageKeys = setOf("path", "line", "column", "limit")

internal fun attachedCodeProject(root: String): Project? {
  if (ApplicationManager.getApplication() == null) return null
  for (project in ProjectManager.getInstance().openProjects) {
    if (project.isDisposed) continue
    val nav = project.getServiceIfCreated(CodeNav::class.java) ?: continue
    if (nav.rootNow(root) == RootNow.ATTACHED) return project
  }
  return null
}

/** Keep all nested boundaries, including roots that belong to other threads or projects. */
internal class NavigationRoots(
  thread: J3Thread, val index: CodeIndexService, private val roots: List<CodeRoot>, private val attached: (String) -> Boolean,
) {
  private val checkout = J3Projects.normalise(thread.workDir)
  private val project = J3Projects.normalise(thread.projectPath)
  private val owner = thread.id.takeIf { thread.worktreePath != null }
  private val top = checkout.trimEnd('/') + "/"
  private val eligible = roots.filter {
    it.project == project && it.threadId == owner && (it.root == checkout || it.root.startsWith(top))
  }.map { it.root }.distinct().sorted()

  fun owns(root: String): Boolean = root in eligible && attached(root)
  fun empty(): Boolean = eligible.isEmpty()
  fun ownerOf(path: String): String? = rootOf(top + path, roots)?.root?.takeIf(::owns)
  fun prefix(root: String): String = if (root == checkout) "" else root.removePrefix(top) + "/"
  fun contains(root: String, path: String): Boolean = rootOf("$root/$path", roots)?.root == root
  fun ordered(first: String?): List<String> = if (first == null) eligible else listOf(first) + (eligible - first)
}

private fun navigationRoots(thread: J3Thread): NavigationRoots? {
  if (ApplicationManager.getApplication() == null) return null
  for (project in ProjectManager.getInstance().openProjects) {
    if (project.isDisposed) continue
    val nav = project.getServiceIfCreated(CodeNav::class.java) ?: continue
    val roots = nav.roots()
    val scope = NavigationRoots(thread, nav.index, roots) {
      !project.isDisposed && roots == nav.roots() && nav.rootNow(it) == RootNow.ATTACHED
    }
    if (!scope.empty()) return scope
  }
  return null
}

internal fun attachedCodeRoot(thread: J3Thread, path: String): String? =
  if (validCodePath(path)) navigationRoots(thread)?.ownerOf(path) else null

internal fun navigationLookup(thread: J3Thread, name: String, args: JsonObject, mask: (String) -> String): JsonObject =
  navigationLookupIn(name, args, mask) { navigationRoots(thread) }

private fun JsonObjectBuilder.position(path: String, line: Int, column: Int) {
  put("path", path)
  put("line", line)
  put("column", column)
}

/** Check saved declarations and uses against the same index snapshot. Never return a source line. */
private class Matches(
  private val scope: NavigationRoots, private val views: List<IndexView>, private val limit: Int, private val mask: (String) -> String,
) {
  private val checked = mutableMapOf<String, String?>()
  val rows = mutableListOf<JsonObject>()
  var truncated = false
  var partial = false
  var stale = false

  private fun text(view: IndexView, path: String): String? {
    val key = scope.prefix(view.root) + path
    if (!scope.contains(view.root, path)) {
      partial = true
      return null
    }
    if (key in checked) return checked[key]
    if (checked.size >= MAX_RESULTS + 1 || !validCodePath(key) || mask(key) != key) {
      partial = true
      return null
    }
    val symbols = view.file(path)
    val source = view.read(path)?.takeIf {
      symbols != null && !symbols.broken && skipReason(path, it.length.toLong(), false, it, IndexLimits()) == null &&
      parserFor(path)?.parse(it, path) == symbols
    }
    if (source == null) stale = true
    checked[key] = source
    return source
  }

  private fun safe(name: String): Boolean =
    name.length in 1..200 && safeLine(maskBearer(withoutSecrets(name, emptyList()))) == name && mask(name) == name

  fun symbols(query: String) {
    val hits = searchSymbols(views, query, limit + 1)
    truncated = hits.size > limit
    for (target in hits.take(limit)) {
      val decl = target.decl
      val view = views.firstOrNull { it.root == target.root }
      if (view == null || !safe(decl.name)) {
        partial = true
        continue
      }
      val source = text(view, target.relative) ?: continue
      val column = decl.start - source.lastIndexOf('\n', decl.start - 1)
      rows += buildJsonObject {
        position(scope.prefix(view.root) + target.relative, decl.line, column)
        put("name", decl.name)
        put("kind", decl.kind.name.lowercase())
        put("language", langOf(target.relative)?.let(::langName))
      }
    }
  }

  fun references(path: String, line: Int, column: Int): String {
    val view = views.first()
    val symbols = view.file(path) ?: return "not_indexed"
    val source = text(view, path) ?: return "stale"
    val at = symbols.decls.filter {
      it.line == line && it.start - source.lastIndexOf('\n', it.start - 1) == column
    }
    // A type and its implicit receiver can share an offset.
    val decl = at.singleOrNull() ?: at.singleOrNull {
      it.scope == null && it.kind != SymbolKind.PARAMETER && it.kind != SymbolKind.IMPORT
    } ?: return "not_declaration"
    if (!safe(decl.name)) return "unavailable"
    val result = usages(views, Target(view.root, path, decl), textOf = { root, file ->
      views.firstOrNull { it.root == root }?.let { text(it, file) }
    }, limit = limit)
    partial = partial || result.partial
    truncated = result.cut
    for (group in result.groups) {
      for (hit in group.hits) rows += buildJsonObject {
        position(scope.prefix(hit.root) + hit.relative, hit.line, hit.column)
        put("certain", hit.certain)
      }
    }
    return "ready"
  }
}

internal fun navigationLookupIn(
  name: String, args: JsonObject, mask: (String) -> String, attached: () -> NavigationRoots?,
): JsonObject {
  fun invalid() = toolResult("Check the search arguments. Use a declaration's one-based line and column for usages.", true)
  fun string(key: String) = (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
  fun positive(key: String) = (args[key] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toIntOrNull()?.takeIf { it > 0 }
  fun report(state: String, matches: Matches? = null, incomplete: Boolean = false) = toolResult(buildJsonObject {
    put("authority", "context_only")
    put("status", state)
    putJsonArray("supported_languages") { for (lang in INDEXED_LANGUAGES) add(langName(lang)) }
    putJsonArray("results") { matches?.rows?.forEach { add(it) } }
    put("truncated", matches?.truncated == true)
    put("stale", matches?.stale == true)
    put("partial", state != "ready" || incomplete || matches?.let { it.partial || it.truncated || it.stale } == true)
  }.toString(), false)

  val limit = if ("limit" in args) positive("limit")?.takeIf { it <= MAX_RESULTS } ?: return invalid() else 10
  val query: String?
  val path: String?
  when (name) {
    TOOL_FIND_SYMBOL -> {
      if (args.keys.any { it !in symbolKeys }) return invalid()
      query = string("query")?.takeIf { it.length in 1..100 && it.isNotBlank() && it.none(Char::isISOControl) } ?: return invalid()
      path = null
    }
    TOOL_FIND_USAGES -> {
      if (args.keys.any { it !in usageKeys }) return invalid()
      path = string("path")?.takeIf { validCodePath(it) && mask(it) == it } ?: return invalid()
      if (positive("line") == null || positive("column") == null) return invalid()
      if (parserFor(path) == null) return report("unsupported")
      query = null
    }
    else -> return invalid()
  }
  val scope = attached() ?: return report("unavailable")
  val first = path?.let { scope.ownerOf(it) ?: return report("unavailable") }
  val roots = scope.ordered(first)
  val index = scope.index
  val views = mutableListOf<IndexView>()
  var incomplete = false
  var indexing = false
  for (root in roots.take(CodeIndexService.MAX_ROOTS)) {
    if (!scope.owns(root) || !index.refresh(root)) return report("unavailable")
    val status = index.status(root)
    if (status.failed) return report("failed")
    val view = index.view(root)
    if (view == null && root == first) return report("indexing")
    if (view != null) views += view
    if (view == null || status.phase == IndexPhase.INDEXING) indexing = true
    if (status.capped || status.skipped > 0) incomplete = true
  }
  if (views.isEmpty()) return report(if (indexing) "indexing" else "unavailable")
  val matches = Matches(scope, views, limit, mask)
  val state = if (query != null) {
    matches.symbols(query)
    "ready"
  }
  else {
    val relative = checkNotNull(path).removePrefix(scope.prefix(checkNotNull(first)))
    matches.references(relative, checkNotNull(positive("line")), checkNotNull(positive("column")))
  }
  if (roots.size > CodeIndexService.MAX_ROOTS) matches.truncated = true
  if (views.any { !scope.owns(it.root) }) return report("unavailable")
  if (views.any { index.view(it.root) !== it }) return report("indexing")
  return report(if (indexing && state == "ready") "indexing" else state, matches, incomplete || indexing)
}
