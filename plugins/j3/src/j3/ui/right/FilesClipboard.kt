package j3.ui.right

import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.nio.file.Path

/** A cut of Files: the row that was cut, as it was then, and the number of that cut. */
data class CutMark(val id: Long, val target: FileTarget)

/** The flavour of a cut: an object of this app alone, so a cut never leaves it. Finder takes the files as a copy. */
internal val CUT_FLAVOR: DataFlavor = DataFlavor(DataFlavor.javaJVMLocalObjectMimeType + ";class=" + CutMark::class.java.name, "j3 cut", CutMark::class.java.classLoader)

/** The flavour of a copy made in j3: the row it was, as an object of this app alone. */
internal val SOURCE_FLAVOR: DataFlavor = DataFlavor(DataFlavor.javaJVMLocalObjectMimeType + ";class=" + FileTarget::class.java.name, "j3 copy", FileTarget::class.java.classLoader)

/** Files for the system's clipboard: a list of files, their paths as text, and [cut] for j3 alone. */
internal class FilesTransferable(val files: List<Path>, val cut: CutMark?, val source: FileTarget? = null) : Transferable {
  private val flavors = listOfNotNull(DataFlavor.javaFileListFlavor, DataFlavor.stringFlavor, CUT_FLAVOR.takeIf { cut != null }, SOURCE_FLAVOR.takeIf { source != null })

  override fun getTransferDataFlavors(): Array<DataFlavor> = flavors.toTypedArray()

  override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = flavors.any { it == flavor }

  override fun getTransferData(flavor: DataFlavor?): Any = when {
    flavor == DataFlavor.javaFileListFlavor -> files.map { it.toFile() }
    flavor == DataFlavor.stringFlavor -> files.joinToString("\n") { it.toString() }
    flavor == CUT_FLAVOR && cut != null -> cut
    flavor == SOURCE_FLAVOR && source != null -> source
    else -> throw UnsupportedFlavorException(flavor)
  }
}

/** What Paste does with the files of the clipboard. */
sealed interface PastePlan {
  data class Copy(val files: List<Path>) : PastePlan
  data class Move(val target: FileTarget) : PastePlan
  data class Not(val reason: String) : PastePlan
}

const val PASTE_SAME_FOLDER = "It is in this folder already."
const val PASTE_INTO_ITSELF = "A folder cannot go into itself."

/** The folder of [into] that a paste goes into, from the top of its folder: the row's own folder, or the folder of a file or a link. */
fun pasteBase(into: FileTarget): String =
  if (into.kind == RowKind.FOLDER || into.kind == RowKind.TOP) into.path else into.path.substringBeforeLast('/', "")

/**
 * What Paste does with [files] that came from the clipboard, with [cut] the mark of a cut that came with them and
 * [standing] the cut of this window that still stands: the same cut moves its row; files with no standing cut are
 * copied. A cut pasted in its own folder does nothing, and a folder does not go into itself.
 */
fun pastePlan(files: List<Path>?, cut: CutMark?, standing: CutMark?, into: FileTarget): PastePlan {
  if (files.isNullOrEmpty()) return PastePlan.Not(WHY_NO_FILES_TO_PASTE)
  if (cut == null || standing == null || cut.id != standing.id) return PastePlan.Copy(files)
  val moved = cut.target
  val base = pasteBase(into)
  if (moved.root.folder.trimEnd('/') == into.root.folder.trimEnd('/')) {
    if (moved.path.substringBeforeLast('/', "") == base) return PastePlan.Not(PASTE_SAME_FOLDER)
    if (moved.kind == RowKind.FOLDER && (base == moved.path || base.startsWith(moved.path + "/"))) return PastePlan.Not(PASTE_INTO_ITSELF)
  }
  return PastePlan.Move(moved)
}

/** Why the row of [target] is not cut, from memory: the top row, and a repository or a folder that holds one ([repos], their paths from the top). */
fun cutRefusal(target: FileTarget, repos: List<String>): String? = when {
  target.kind == RowKind.TOP -> WHY_TOP_STAYS
  touchesGit(target.path) -> WHY_GIT
  target.kind == RowKind.FOLDER && repos.any { it == target.path || it.startsWith(target.path + "/") } -> "${target.path} is a repository, or holds one: j3 does not move it."
  else -> null
}

/** The line after a paste: [act] is [FileAct.COPY] for a copy and [FileAct.CUT] for a move. What was done, and what was not. */
fun actLine(act: FileAct, end: ActEnd): String {
  val made = end.made ?: return end.reason ?: "Nothing was done."
  val name = made.substringAfterLast('/')
  if (act == FileAct.CUT) return end.reason ?: "Moved ${end.done.first().substringAfterLast('/')} to $made."
  val done = if (end.done.size > 1) "Pasted ${end.done.size} files" else "Pasted $name"
  return when (end.left.size) {
    0 -> "$done."
    1 -> "$done, but ${end.left[0]} was not copied whole."
    else -> "$done, but ${end.left.size} files were not copied whole: " + end.left.take(3).joinToString(", ") + (if (end.left.size > 3) " and ${end.left.size - 3} more." else ".")
  }
}
