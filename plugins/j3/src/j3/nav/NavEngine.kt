package j3.nav

import j3.code.CodeIndexService
import j3.code.CodeRoot
import j3.code.CrossFile
import j3.code.FileSymbols
import j3.code.IndexLimits
import j3.code.IndexStatus
import j3.code.IndexView
import j3.code.OutlineRow
import j3.code.Resolution
import j3.code.Target
import j3.code.UsageResult
import j3.code.declAt
import j3.code.fileNotIndexedLine
import j3.code.langOf
import j3.code.outline
import j3.code.parserFor
import j3.code.relocate
import j3.code.resolve
import j3.code.rootOf
import j3.code.rulesFor
import j3.code.ui.Part
import j3.code.ui.goneParts
import j3.code.ui.hoverParts
import j3.code.ui.notFoundParts
import j3.code.ui.outsideParts
import j3.code.ui.stillIndexingParts
import j3.code.useAt
import j3.code.usages
import j3.code.viewsFor

/** What a click on a name comes to: a place to open, a list to choose from, or one line to say. */
sealed interface NavAnswer {
  data class Open(val target: Target) : NavAnswer
  data class Choose(val found: Resolution.Candidates, val ownRoot: String) : NavAnswer
  data class Say(val parts: List<Part>) : NavAnswer
}

/** What Find usages comes to: the usages of one declaration, a list of declarations to choose from first, or one line to say. */
sealed interface UsagesAnswer {
  /** [project] is the folder of the project the usages were searched in: a list of them goes to no thread of another one. */
  data class Found(val result: UsageResult, val ownRoot: String, val project: String) : UsagesAnswer
  data class Choose(val found: Resolution.Candidates, val ownRoot: String) : UsagesAnswer
  data class Say(val parts: List<Part>) : UsagesAnswer
}

/**
 * Navigation as the app asks for it, over the code index: the answer to a click in a file, the name under the
 * pointer, the hover line, the usages of a name and the structure of a file. A file is known by its whole path and
 * the text its tab holds; it belongs to the deepest of [roots] that holds it, so a thread in a worktree resolves
 * inside its worktree. A file outside every root gets no answer, and nothing outside the roots is read.
 *
 * Nothing here waits for a reading of a root: with no index yet the answer is that it is still being read, and a
 * reading is asked for beside every answer. Every method parses or reads files: none is for the UI thread. Nothing
 * is logged.
 */
class NavEngine(private val index: CodeIndexService, private val roots: () -> List<CodeRoot>, private val limits: IndexLimits = IndexLimits()) {
  /** A file as it was asked about: its root, its path in it, what its text declares and uses, and the indexes it resolves into (null while its own is not there). */
  private class Asked(val root: CodeRoot, val relative: String, val symbols: FileSymbols, val views: List<IndexView>?)

  private val noRules = CrossFile { _, _, _, _ -> null }

  /** The root that holds the file at [path], and the path from its top; null for a file of no root. */
  fun place(path: String): Pair<CodeRoot, String>? {
    val root = rootOf(path, roots()) ?: return null
    val relative = path.removePrefix(root.root.trimEnd('/') + "/")
    return if (relative == path || relative.isEmpty()) null else root to relative
  }

  /** The indexes a file of [root] resolves into as they are now, its own first; null while its own is not there. A reading is asked for beside, and not waited for. */
  private fun views(root: CodeRoot): List<IndexView>? {
    val all = roots()
    // Not more roots than the index keeps at once: a project of many repositories does not have one click read and drop them in turn.
    val seen = viewsFor(root, all).take(ROOTS_ASKED).map { other -> index.view(other.root).also { index.refresh(other.root) } }
    val own = seen.firstOrNull() ?: return null
    return listOf(own) + seen.drop(1).filterNotNull()
  }

  private fun asked(path: String, text: String, withViews: Boolean = true): Asked? {
    val (root, relative) = place(path) ?: return null
    val parser = parserFor(relative) ?: return null
    if (!fits(text)) return null
    return Asked(root, relative, parser.parse(text, relative), if (withViews) views(root) else null)
  }

  /** Whether [text] is within what is ever parsed: not over the size cap, and with no line over the cap of a line (a minified or generated file). */
  private fun fits(text: String): Boolean {
    if (text.length > limits.maxFileBytes) return false
    var run = 0
    for (c in text) {
      if (c == '\n') run = 0 else if (++run > limits.maxLine) return false
    }
    return true
  }

  private fun stillIndexing(root: CodeRoot): List<Part> = index.status(root.root).let { stillIndexingParts(it.done, it.total) }

  private fun found(asked: Asked, views: List<IndexView>, offset: Int): Resolution =
    resolve(views, asked.relative, asked.symbols, offset, langOf(asked.relative)?.let(::rulesFor) ?: noRules, limits)

  /** The characters of the name at [offset] of [text] that a click would follow; null where there is none. */
  fun nameAt(path: String, text: String, offset: Int): IntRange? {
    val asked = asked(path, text, withViews = false) ?: return null
    return useAt(asked.symbols, offset)?.let { it.start until it.start + it.name.length }
  }

  /** The answer to a click at [offset] of [text], the text of the file at [path]; null where there is nothing to follow. */
  fun definition(path: String, text: String, offset: Int): NavAnswer? {
    val asked = asked(path, text) ?: return null
    if (useAt(asked.symbols, offset) == null) return null
    val views = asked.views ?: return NavAnswer.Say(stillIndexing(asked.root))
    return when (val found = found(asked, views, offset)) {
      is Resolution.Exact -> reopen(found.target)
      is Resolution.Candidates -> NavAnswer.Choose(found, asked.root.root)
      is Resolution.Outside -> NavAnswer.Say(outsideParts(found.what))
      Resolution.Nothing -> NavAnswer.Say(notFoundParts())
    }
  }

  /**
   * The symbols that answer [query] for a thread that works in [folder], at most [limit] ([j3.code.searchSymbols]):
   * of the folder's own index first, then of the project's other repositories. None for a folder that is no root,
   * and none while its index is not there: a reading is asked for beside, and not waited for.
   */
  fun symbols(folder: String, query: String, limit: Int): List<j3.code.SymbolRow> {
    val at = folder.trimEnd('/')
    val root = roots().firstOrNull { it.root.trimEnd('/') == at } ?: return emptyList()
    val views = views(root) ?: return emptyList()
    return j3.code.searchSymbols(views, query, limit).map { j3.code.symbolRow(it) }
  }

  /** [target] as it is in its file now, read again: to be asked right before its tab opens. */
  fun reopen(target: Target): NavAnswer {
    val gone = NavAnswer.Say(goneParts(target))
    // Only a folder that is a root now is read.
    if (roots().none { it.root == target.root }) return gone
    val view = index.view(target.root) ?: return gone
    val parser = parserFor(target.relative) ?: return gone
    val fresh = view.read(target.relative) ?: return gone
    if (!fits(fresh)) return gone
    val moved = relocate(target, parser.parse(fresh, target.relative), view.file(target.relative) ?: view.vendored(target.relative))
    // Asked once more after the reading: a folder that was detached meanwhile is not opened into.
    if (roots().none { it.root == target.root }) return gone
    return moved?.let { NavAnswer.Open(it) } ?: gone
  }

  /**
   * The line, counted from 1, on which [target] is declared in [text], the text its tab holds now: found again as
   * [reopen] finds it, in what is shown and not in what the disk held a moment before. Null when the text declares
   * it no longer, or is none that is parsed.
   */
  fun declLine(target: Target, text: String): Int? {
    val parser = parserFor(target.relative) ?: return null
    if (!fits(text)) return null
    val old = index.view(target.root)?.let { it.file(target.relative) ?: it.vendored(target.relative) }
    return relocate(target, parser.parse(text, target.relative), old)?.decl?.line
  }

  /** The hover line for the name at [offset]: only for a name with one certain declaration. */
  fun hover(path: String, text: String, offset: Int): List<Part>? {
    val asked = asked(path, text) ?: return null
    if (useAt(asked.symbols, offset) == null) return null
    val exact = found(asked, asked.views ?: return null, offset) as? Resolution.Exact ?: return null
    return hoverParts(exact.target, asked.root.root)
  }

  /** The usages of the name at [offset], or of the declaration that stands there. */
  fun usagesAt(path: String, text: String, offset: Int): UsagesAnswer? {
    val asked = asked(path, text) ?: return null
    val declared = declAt(asked.symbols, offset)
    if (declared == null && useAt(asked.symbols, offset) == null) return null
    val views = asked.views ?: return UsagesAnswer.Say(stillIndexing(asked.root))
    if (declared != null) return UsagesAnswer.Found(usages(views, Target(asked.root.root, asked.relative, declared)), asked.root.root, asked.root.project)
    return when (val found = found(asked, views, offset)) {
      is Resolution.Exact -> UsagesAnswer.Found(usages(views, found.target), asked.root.root, asked.root.project)
      is Resolution.Candidates -> UsagesAnswer.Choose(found, asked.root.root)
      is Resolution.Outside -> UsagesAnswer.Say(outsideParts(found.what))
      Resolution.Nothing -> UsagesAnswer.Say(notFoundParts())
    }
  }

  /** The usages of [target], searched from the root [ownRoot]. */
  fun usagesOf(target: Target, ownRoot: String): UsagesAnswer {
    val root = roots().firstOrNull { it.root == ownRoot } ?: return UsagesAnswer.Say(notFoundParts())
    val views = views(root) ?: return UsagesAnswer.Say(stillIndexing(root))
    return UsagesAnswer.Found(usages(views, target), ownRoot, root.project)
  }

  /**
   * The line [hit] stands on now, counted from 1: its own when the line there is still the one that was shown, else
   * the nearest line that reads the same; null when its file has no such line any more, or is of no root now.
   */
  fun hitLine(hit: j3.code.UsageHit): Int? {
    if (roots().none { it.root == hit.root }) return null
    val text = index.view(hit.root)?.read(hit.relative) ?: return null
    return lineOfHit(text, hit)
  }

  /** The structure of the file at [path] from its [text]; null for a language with no parser. */
  fun structure(path: String, text: String): List<OutlineRow>? = parserFor(path.substringAfterLast('/'))?.takeIf { fits(text) }?.let { outline(it.parse(text, path.substringAfterLast('/'))) }

  private companion object {
    /** As many roots as the index keeps ([j3.code.CodeIndexService]). */
    const val ROOTS_ASKED = 8
  }

  /** What is shown of the index of the root of the file at [path]; null for a file of no root. */
  fun status(path: String): IndexStatus? = place(path)?.let { index.status(it.first.root) }

  /** Why the file at [path] is not indexed, as its tab says it; null when it is, or nothing is known. */
  fun notIndexed(path: String): String? = place(path)?.let { (root, relative) -> index.skipOf(root.root, relative) }?.let { fileNotIndexedLine(it, limits) }

  /** A tab of an indexed language came in front: its root is read when it was not, or not lately. */
  fun tabShown(path: String) {
    val (root, relative) = place(path) ?: return
    if (parserFor(relative) != null) index.refresh(root.root)
  }
}
