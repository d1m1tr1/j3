package j3.review

import j3.form
import j3.threads.J3Thread
import j3.threads.ThreadState
import java.nio.file.Path

/** Where a review comment points: a file, a 1-based inclusive line range, and the text of those lines. */
data class CommentTarget(val path: String, val startLine: Int, val endLine: Int, val quote: String)

/**
 * Works out what the user is commenting on from an editor's selection. Lines and columns come in as editors count
 * them, from 0; the result counts lines from 1, as people and agents do.
 *
 * [filePath] is the file the editor shows; [taggedPath] is set by j3 on the side of a diff that is not a real file
 * (the "before" side). The path comes out relative to [workDir] when the file lies inside it. A selection that ends
 * right at the start of a line does not include that line. Null when there is nothing to point at.
 */
fun commentTarget(
  filePath: String?, taggedPath: String?, workDir: String,
  startLine: Int, endLine: Int, endColumn: Int, hasSelection: Boolean, documentText: String,
): CommentTarget? {
  val absolute = filePath ?: taggedPath ?: return null
  val lines = documentText.lines()
  if (documentText.isEmpty()) return null
  val first = startLine.coerceIn(0, lines.lastIndex)
  var last = endLine.coerceIn(first, lines.lastIndex)
  if (hasSelection && endColumn == 0 && last > first) last--
  val root = Path.of(workDir).normalize()
  val file = Path.of(absolute).normalize()
  val path = if (file.startsWith(root) && file != root) root.relativize(file).form() else file.form()
  return CommentTarget(path, first + 1, last + 1, lines.subList(first, last + 1).joinToString("\n"))
}

/**
 * Which thread a comment is for. A diff that a thread opened carries that thread's id and that settles it. Otherwise the
 * file decides: the one thread in use whose folder holds it. When several threads share that folder, the selected one
 * is taken if it is among them; when a file is in no thread's folder, the selected thread is the only candidate.
 * Null means there is no thread the comment clearly belongs to, and the user has to be told rather than guessed for.
 */
fun threadForComment(taggedThreadId: String?, filePath: String?, threads: List<J3Thread>, selectedThreadId: String?): String? {
  val active = threads.filter { it.state != ThreadState.SETTLED }
  if (taggedThreadId != null && active.any { it.id == taggedThreadId }) return taggedThreadId
  val selected = selectedThreadId?.takeIf { id -> active.any { it.id == id } }
  if (filePath == null) return selected
  val file = Path.of(filePath).normalize()
  val holders = active.filter { thread ->
    val dir = Path.of(thread.workDir).normalize()
    file.startsWith(dir) && file != dir
  }
  return when {
    holders.isEmpty() -> selected
    holders.size == 1 -> holders.single().id
    else -> selected?.takeIf { id -> holders.any { it.id == id } }
  }
}
