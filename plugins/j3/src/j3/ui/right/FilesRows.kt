package j3.ui.right

import j3.ui.J3Palette
import j3.ui.Shade

/** The sizes of a row of Files, as the board draws them, before the scale of the screen. */
object FilesLook {
  const val ROW = 24
  const val STEP = 18
  const val MARK = 12
  const val PICTURE = 16
  const val GAP = 6
  const val PAD = 4
  const val SIDE = 6
  const val CORNER = 6
  const val NAME_SP = 13

  /** The part left of a folder's picture that opens and closes it, not the row: the mark and the gap after it. */
  const val HANDLE = MARK + GAP
}

/** Where the name of a row at the board's [depth] starts, from the left of its ground. */
fun nameLeft(depth: Int): Int = FilesLook.PAD + depth * FilesLook.STEP + FilesLook.MARK + FilesLook.GAP + FilesLook.PICTURE + FilesLook.GAP

/** Where the mark of a folder at the platform's [depth] starts, from the left of the tree. The platform's depth of the project's row is 1. */
fun markLeft(depth: Int): Int = FilesLook.SIDE + FilesLook.PAD + (depth - 1).coerceAtLeast(0) * FilesLook.STEP

/** Where the picture of a row at the platform's [depth] starts, from the left of the tree: the drawn row begins with it. */
fun rendererLeft(depth: Int): Int = markLeft(depth) + FilesLook.MARK + FilesLook.GAP

/** The folders that hold tests, by one of the names on the way. `src/test` is one by its `test`. */
private val TEST_FOLDERS = setOf("test", "tests", "__tests__", "testSrc")

/** The endings of code: only a file of code is a file of tests. */
private val CODE_ENDINGS = setOf(
  "kt", "kts", "java", "go", "py", "rs", "rb", "php", "ts", "tsx", "js", "jsx", "mjs", "cjs", "mts", "cts", "swift", "c", "cc", "cpp", "cxx", "h", "hpp",
  "cs", "scala", "groovy", "dart", "ex", "exs", "lua", "m", "mm", "vue", "svelte", "clj", "hs", "ml", "fs", "jl", "zig", "sh",
)

/** Whether [path] is a file of tests, by its name alone. */
fun isTestFile(path: String): Boolean {
  val name = path.substringAfterLast('/')
  val dot = name.lastIndexOf('.')
  if (dot <= 0 || name.substring(dot + 1).lowercase() !in CODE_ENDINGS) return false
  if (path.split('/').dropLast(1).any { it in TEST_FOLDERS }) return true
  val stem = name.substring(0, dot)
  return name.startsWith("test_") || stem.endsWith("_test") || stem.endsWith(".test") || stem.endsWith(".spec") || stem.endsWith("Test") || stem.endsWith("Tests")
}

/** The ground of a row. */
enum class FilesGround { NONE, TEST, HOVER, PICKED }

/** The ground of a row: the picked one wins over the one under the pointer, and that over a file of tests. */
fun filesGround(test: Boolean, under: Boolean, picked: Boolean): FilesGround = when {
  picked -> FilesGround.PICKED
  under -> FilesGround.HOVER
  test -> FilesGround.TEST
  else -> FilesGround.NONE
}

/**
 * The colour of a name with [status] on [ground]. On a lit ground a stronger shade of the same colour, so that it
 * reads at 4.5 to 1. An ignored name on a plain row stays as it was.
 */
fun nameShade(status: FileStatus?, ground: FilesGround): Shade {
  val lit = ground != FilesGround.NONE
  return when (status) {
    FileStatus.ADDED -> if (lit) J3Palette.stateGreen else J3Palette.fileAdded
    FileStatus.MODIFIED -> if (lit) J3Palette.blue else J3Palette.fileModified
    FileStatus.IGNORED -> if (lit) J3Palette.onSelection else J3Palette.fileIgnored
    null -> J3Palette.text
  }
}

private fun FileStatus.word(): String = name.lowercase()

/** What a name says under the pointer: its status, and for a link where it leads. Null for nothing. */
fun rowTip(status: FileStatus?, link: String?): String? = when {
  link != null && status != null -> "${status.word()}. ${linkTip(link)}"
  link != null -> linkTip(link)
  else -> status?.word()
}

/** What a screen reader hears for the row of [node]: the name, its status, and that it is a file of tests. */
fun rowSaid(node: FileNode): String =
  listOfNotNull(node.name, node.status?.word(), "test file".takeIf { !node.folder && isTestFile(node.path) }).joinToString(", ")

/**
 * Whether a press at [x], [y] of the tree is on the mark of a folder, whose picture starts at [labelLeft], in a
 * row from [rowTop] that is [rowHeight] high: the platform opens and closes the folder there. Sizes are on screen.
 */
fun onFolderMark(x: Int, y: Int, labelLeft: Int, rowTop: Int, rowHeight: Int, scale: (Int) -> Int = { it }): Boolean {
  val high = scale(MARK_HIGH)
  val top = rowTop + (rowHeight - high) / 2
  return x >= labelLeft - scale(FilesLook.HANDLE) && x < labelLeft - scale(FilesLook.GAP) && y >= top && y < top + high
}

/** How high the place is where the platform takes a press on the mark of a folder. */
private const val MARK_HIGH = 14
