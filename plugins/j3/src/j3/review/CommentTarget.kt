package j3.review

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
  val path = if (file.startsWith(root) && file != root) root.relativize(file).toString() else file.toString()
  return CommentTarget(path, first + 1, last + 1, lines.subList(first, last + 1).joinToString("\n"))
}
