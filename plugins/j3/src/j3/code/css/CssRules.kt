package j3.code.css

import j3.code.CrossFile
import j3.code.Decl
import j3.code.FILE_TARGET
import j3.code.FileSymbols
import j3.code.IndexView
import j3.code.Lang
import j3.code.Resolution
import j3.code.SymbolKind
import j3.code.Target
import j3.code.Use
import j3.code.langOf
import j3.code.nearestFirst
import j3.code.ts.joinInside
import j3.code.vendoredPath

/**
 * Stylesheets across files, and markup into them. CSS is global: a class, an id, a custom property, a keyframes or a
 * mixin is every declaration of that name and kind in the stylesheets of the roots; one is opened, several are a
 * counted list, none is nothing. (A SCSS or Less variable of a block is the block's, which the file's own scopes
 * answer first.) The path of an `@import`, `@use` or `@forward` is the file it names: relative first, as SCSS and Less
 * look for it (`_name.scss`, `name/_index.scss`), then a package's under `node_modules` (ruling 6); a path that leads
 * to none and is no relative one is outside, as `sass:math` is.
 */
object CssRules : CrossFile {
  override fun targets(views: List<IndexView>, from: String, symbols: FileSymbols, use: Use): Resolution? {
    if (views.isEmpty()) return null
    if (use.labels == CSS_IMPORT) return imported(views[0], from, use.name)
    val fits = wanted(use) ?: return Resolution.Nothing
    // A component's own styles (`<style scoped>`) are seen from its own file only.
    val own = symbols.decls.filter { it.type == CSS_SCOPED && it.name == use.name && fits(it) }.map { Target(views[0].root, from, it) }
    return declared(views, from, use.name, fits, own)
  }

  /** The classes a CSS module's `styles.name` means, and whether that is certain: the bundler's naming may make it a list. */
  class ModuleClasses(val targets: List<Target>, val certain: Boolean)

  /**
   * The classes called [name] that the stylesheet [file] of [view] declares, as a CSS module exports them: as written,
   * and, unless the project's config keeps the names as written (`localsConvention: 'asIs'`), a camelCase [name]
   * as the kebab-case or snake_case class it is made of (`cardTitle` → `card-title`). A config that names its
   * convention other than as plain data makes the answer a list.
   */
  fun moduleClass(view: IndexView, file: String, symbols: FileSymbols, name: String): ModuleClasses {
    val convention = convention(view, file)
    val spellings = LinkedHashSet<String>()
    spellings += name
    if (convention != AS_IS) {
      val kebab = name.replace(CAMEL) { "-" + it.value.lowercase() }
      spellings += kebab
      spellings += kebab.replace('-', '_')
    }
    val found = symbols.decls.filter { it.name in spellings && it.kind == SymbolKind.TYPE && it.labels == CSS_CLASS && it.scope == null }.map { Target(view.root, file, it) }
    return ModuleClasses(found, convention != UNREAD)
  }

  private const val AS_IS = "asIs"
  private const val UNREAD = "?"
  private val CAMEL = Regex("[A-Z]")
  private val CONFIGS = listOf("vite.config.ts", "vite.config.js", "vite.config.mjs", "vite.config.mts", "webpack.config.js", "webpack.config.ts", "webpack.config.cjs")
  private val KEY = Regex("""['"]?(?:exportLocalsConvention|localsConvention)['"]?\s*:""")
  private val LITERAL = Regex("""\s*(['"])([\w-]+)\1\s*(?=[,}\n;]|$)""")
  private const val CONFIG_MAX = 200_000

  /**
   * What the bundler's config nearest above the CSS module [file] says of its names: [AS_IS], another convention,
   * [UNREAD] (a value that is not a plain literal, a config that could not be read whole), or null when none says.
   */
  private fun convention(view: IndexView, file: String): String? {
    val folder = file.substringBeforeLast('/', "")
    var nearest: String? = null
    for (config in CONFIGS) for (path in view.find(config)) {
      val home = path.substringBeforeLast('/', "")
      val above = home.isEmpty() || folder == home || folder.startsWith("$home/")
      if (above && (nearest == null || home.length > nearest.substringBeforeLast('/', "").length)) nearest = path
    }
    val path = nearest ?: return null
    val text = view.read(path) ?: return UNREAD
    if (text.length > CONFIG_MAX) return UNREAD
    val said = LinkedHashSet<String>()
    for (key in KEY.findAll(text)) {
      val literal = LITERAL.matchAt(text, key.range.last + 1) ?: return UNREAD
      val value = literal.groups[2]!!.value
      said += if (value == "asIs" || value == "as-is") AS_IS else value
    }
    return when (said.size) {
      0 -> null
      1 -> said.first()
      else -> UNREAD
    }
  }

  private fun wanted(use: Use): ((Decl) -> Boolean)? = when (use.role) {
    SymbolKind.TYPE -> if (use.name.startsWith("%")) { decl -> decl.kind == SymbolKind.INTERFACE } else { decl -> decl.kind == SymbolKind.TYPE && decl.labels == CSS_CLASS }
    SymbolKind.INTERFACE -> { decl -> decl.kind == SymbolKind.INTERFACE }
    SymbolKind.CONSTANT -> if (use.labels == CSS_FONT) { decl -> decl.kind == SymbolKind.CONSTANT && decl.labels == CSS_FONT }
    else { decl -> decl.kind == SymbolKind.CONSTANT && decl.labels == CSS_ID }
    SymbolKind.VARIABLE -> { decl -> decl.kind == SymbolKind.VARIABLE }
    SymbolKind.FUNCTION -> { decl -> decl.kind == SymbolKind.FUNCTION && decl.labels == CSS_KEYFRAMES }
    SymbolKind.METHOD -> { decl -> decl.kind == SymbolKind.METHOD && decl.labels == CSS_MIXIN }
    else -> null
  }

  private fun declared(views: List<IndexView>, from: String, name: String, fits: (Decl) -> Boolean, own: List<Target>): Resolution {
    val found = ArrayList<Target>(own)
    for (view in views) {
      for (target in view.named(name)) {
        // A stylesheet's names, and those of a component's `<style>` that is not scoped.
        val lang = langOf(target.relative)
        if ((lang != Lang.CSS && lang != Lang.HTML) || vendoredPath(target.relative) || target.decl.scope != null || !fits(target.decl)) continue
        // A CSS module's names are its importers' (`styles.name`), made unique by the bundler: no markup's class.
        if (cssModule(target.relative)) continue
        found += target
      }
    }
    val distinct = found.distinctBy { Triple(it.root, it.relative, it.decl.start) }
    if (distinct.isEmpty()) return Resolution.Nothing
    if (distinct.size == 1) return Resolution.Exact(distinct[0])
    val home = views[0].root
    // The file's own first, then the nearest.
    val (own, rest) = distinct.partition { it.root == home && it.relative == from }
    return Resolution.Candidates(name, own + nearestFirst(from, rest, home), distinct.size)
  }

  private const val FILE_FORMS = 7

  /** Whether a stylesheet is a CSS module (`card.module.css`): its classes are local to what imports it. */
  fun cssModule(path: String): Boolean = path.substringAfterLast('/').lowercase().let { it.contains(".module.css") || it.contains(".module.scss") || it.contains(".module.less") }

  private fun relative(spec: String): Boolean = spec.startsWith("./") || spec.startsWith("../")

  /** The files a path written in [folder] may be, in the order SCSS, Less and CSS look for them. */
  private fun candidates(folder: String, spec: String): List<String> {
    val path = joinInside(folder, spec) ?: return emptyList()
    if (path.isEmpty()) return emptyList()
    val dir = path.substringBeforeLast('/', "")
    val base = path.substringAfterLast('/')
    val under = if (dir.isEmpty()) "" else "$dir/"
    // With its extension written (`theme.scss`) the partial is `_theme.scss`; without, either extension is tried.
    return listOf(
      path, "$path.scss", "$path.css", "$path.less", "${under}_$base.scss", "${under}_$base.css", "${under}_$base",
      "$path/_index.scss", "$path/index.scss", "$path/index.css", "$path/index.less",
    )
  }

  private fun imported(view: IndexView, from: String, spec: String): Resolution {
    if (spec.startsWith("sass:") || spec.contains("://") || spec.startsWith("//") || spec.startsWith("/")) return Resolution.Outside(spec)
    val folder = from.substringBeforeLast('/', "")
    val packaged = spec.startsWith("~")
    if (!packaged) {
      val all = candidates(folder, spec)
      // The file forms first (`theme.scss`, `_theme.scss`, …), then a folder's index: two of one rank are the same path twice, which Sass refuses.
      for (rank in listOf(all.take(FILE_FORMS), all.drop(FILE_FORMS))) {
        val found = rank.filter { view.file(it) != null && langOf(it) == Lang.CSS }
        if (found.size == 1) return Resolution.Exact(fileTarget(view, found[0]))
        if (found.size > 1) return Resolution.Candidates(spec, found.map { fileTarget(view, it) }, found.size)
      }
    }
    if (!relative(spec)) {
      // A package's stylesheet under `node_modules`, in the folders above (ruling 6).
      val name = spec.removePrefix("~")
      var above = folder
      while (true) {
        val modules = if (above.isEmpty()) "node_modules" else "$above/node_modules"
        val all = candidates(modules, name)
        for (rank in listOf(all.take(FILE_FORMS), all.drop(FILE_FORMS))) {
          val found = rank.filter { path ->
            langOf(path) == Lang.CSS && path.substringAfterLast('/') in view.list(path.substringBeforeLast('/', "")) && view.vendored(path) != null
          }
          if (found.size == 1) return Resolution.Exact(fileTarget(view, found[0]))
          if (found.size > 1) return Resolution.Candidates(name, found.map { fileTarget(view, it) }, found.size)
        }
        if (above.isEmpty()) break
        above = above.substringBeforeLast('/', "")
      }
      return Resolution.Outside(name)
    }
    return Resolution.Nothing
  }

  /** A file as a click's target: its first line, at its start ([FILE_TARGET]). */
  private fun fileTarget(view: IndexView, path: String): Target {
    val head = view.read(path)?.lineSequence()?.firstOrNull()?.trim()?.take(200) ?: ""
    return Target(view.root, path, Decl(path.substringAfterLast('/'), SymbolKind.IMPORT, FILE_TARGET, 0, 1, null, false, head))
  }
}
