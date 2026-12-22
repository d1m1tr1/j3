package j3.ui.chat

import j3.ui.dropWord
import j3.ui.right.touchesGit
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** Where dropped files go in a message: [mentions] into the text, [attach] among the attachments. [refusal] is why something goes nowhere. */
data class PlacedDrop(val mentions: List<String>, val attach: List<Path>, val refusal: String?)

/**
 * Sorts [files] for a message of a thread that works in [workDir]. A file or folder of that folder is a mention, as
 * one picked with `@`: a link by its own path, and a folder with `/` at its end. All else is attached: also a path
 * that leaves the folder through a link on the way. The names of the disk decide, not the way they were written.
 * Reads the disk: not for the UI thread.
 */
fun placeDrop(files: List<Path>, workDir: Path?): PlacedDrop {
  val top = try { workDir?.toRealPath() } catch (_: IOException) { null }
  val mentions = LinkedHashSet<String>()
  val attach = ArrayList<Path>()
  var refusal: String? = null
  for (file in files) {
    val own = try { ownPath(file) } catch (_: IOException) { null }
    if (own == null || top == null || !own.startsWith(top)) {
      // The check of an attachment takes `..` out of the words of a path: a path with one goes there as the disk has it.
      attach.add(if (own != null && file.any { it.toString() == ".." }) own else file)
      continue
    }
    val path = top.relativize(own).joinToString("/")
    val why = when {
      own == top -> dropWord("refused.top")
      touchesGit(path) -> dropWord("refused.git")
      // Such a name would write lines of its own into the message.
      path.any { it.isISOControl() || it == ' ' || it == ' ' } -> dropWord("refused.name")
      else -> null
    }
    if (why != null) refusal = refusal ?: why
    else mentions += mention(if (Files.isDirectory(own, LinkOption.NOFOLLOW_LINKS)) "$path/" else path)
  }
  return PlacedDrop(mentions.toList(), attach, refusal)
}

/** [file] by the names of the disk, with the links on the way followed. A link itself is not. `..` is the disk's too: behind a link it is another folder than the words say. */
private fun ownPath(file: Path): Path {
  val written = file.toAbsolutePath()
  val parent = written.parent ?: return written.toRealPath()
  return if (Files.isSymbolicLink(written)) parent.toRealPath().resolve(written.fileName) else written.toRealPath()
}

/**
 * [draft] with [mentions] at [caret], and the caret after them. A space stands on both sides, and the caret is behind
 * the last one: the menu of files does not open for a mention that is whole.
 */
fun insertMentions(draft: String, caret: Int, mentions: List<String>): Pair<String, Int> {
  val at = caret.coerceIn(0, draft.length)
  val before = draft.substring(0, at)
  val after = draft.substring(at)
  val lead = if (before.isEmpty() || before.last().isWhitespace()) "" else " "
  val words = before + lead + mentions.joinToString(" ") + " "
  return words + after.removePrefix(" ") to words.length
}
