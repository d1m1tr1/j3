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
    return declared(views, from, use.name, fits)
  }

  /** The classes called [name] that the stylesheet [file] of [view] declares: what a CSS module's `styles.name` means. */
  fun moduleClass(view: IndexView, file: String, symbols: FileSymbols, name: String): List<Target> =
    symbols.decls.filter { it.name == name && it.kind == SymbolKind.TYPE && it.labels == CSS_CLASS && it.scope == null }.map { Target(view.root, file, it) }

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

  private fun declared(views: List<IndexView>, from: String, name: String, fits: (Decl) -> Boolean): Resolution {
    val found = ArrayList<Target>()
    for (view in views) {
      for (target in view.named(name)) {
        if (langOf(target.relative) != Lang.CSS || vendoredPath(target.relative) || target.decl.scope != null || !fits(target.decl)) continue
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
