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
  data class Found(val result: UsageResult, val ownRoot: String) : UsagesAnswer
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
    val seen = viewsFor(root, all).map { other -> index.view(other.root).also { index.refresh(other.root) } }
    val own = seen.firstOrNull() ?: return null
    return listOf(own) + seen.drop(1).filterNotNull()
  }

  private fun asked(path: String, text: String, withViews: Boolean = true): Asked? {
    val (root, relative) = place(path) ?: return null
    val parser = parserFor(relative) ?: return null
    return Asked(root, relative, parser.parse(text, relative), if (withViews) views(root) else null)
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

  /** [target] as it is in its file now, read again: to be asked right before its tab opens. */
  fun reopen(target: Target): NavAnswer {
    val gone = NavAnswer.Say(goneParts(target))
    // Only a folder that is a root now is read.
    if (roots().none { it.root == target.root }) return gone
    val view = index.view(target.root) ?: return gone
    val parser = parserFor(target.relative) ?: return gone
    val fresh = view.read(target.relative) ?: return gone
    val moved = relocate(target, parser.parse(fresh, target.relative), view.file(target.relative) ?: view.vendored(target.relative))
    return moved?.let { NavAnswer.Open(it) } ?: gone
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
    if (declared != null) return UsagesAnswer.Found(usages(views, Target(asked.root.root, asked.relative, declared)), asked.root.root)
    return when (val found = found(asked, views, offset)) {
      is Resolution.Exact -> UsagesAnswer.Found(usages(views, found.target), asked.root.root)
      is Resolution.Candidates -> UsagesAnswer.Choose(found, asked.root.root)
      is Resolution.Outside -> UsagesAnswer.Say(outsideParts(found.what))
      Resolution.Nothing -> UsagesAnswer.Say(notFoundParts())
    }
  }

  /** The usages of [target], searched from the root [ownRoot]. */
  fun usagesOf(target: Target, ownRoot: String): UsagesAnswer {
    val root = roots().firstOrNull { it.root == ownRoot } ?: return UsagesAnswer.Say(notFoundParts())
    val views = views(root) ?: return UsagesAnswer.Say(stillIndexing(root))
    return UsagesAnswer.Found(usages(views, target), ownRoot)
  }

  /** The structure of the file at [path] from its [text]; null for a language with no parser. */
  fun structure(path: String, text: String): List<OutlineRow>? = parserFor(path.substringAfterLast('/'))?.let { outline(it.parse(text, path.substringAfterLast('/'))) }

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
