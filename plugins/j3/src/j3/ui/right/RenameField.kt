package j3.ui.right

import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import j3.ui.kit.KitColor
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import java.awt.Rectangle
import javax.swing.JComponent
import javax.swing.JTextArea

const val RENAME_NO_NAME = "Type a name."
const val RENAME_SPACE = "A name cannot begin or end with a space."
const val RENAME_SLASH = "A name cannot hold /."
const val RENAME_DOTS = "A name cannot be . or .."
const val RENAME_CONTROL = "A name cannot hold a control character."
const val RENAME_LONG = "The name is too long."
const val RENAME_TAKEN = "A file with this name is already there."

/**
 * Why [typed] is refused as the new name of a row called [now]; null when it can be tried. [there] are the names in
 * its folder, [now] among them. The same name, and the same name in another case, are not refused: the first does
 * nothing, the second changes the case alone. A name that no file can have on [windows] is refused with its reason.
 * [ignoresCase] says whether the disk takes a name in another case as
 * the same name. The disk decides at the rename: a name that is taken there is refused then too.
 */
fun renameRefusal(now: String, typed: String, there: Set<String>, ignoresCase: Boolean, windows: Boolean = j3.agents.ON_WINDOWS): String? = when {
  typed.isBlank() -> RENAME_NO_NAME
  typed != typed.trim() -> RENAME_SPACE
  '/' in typed -> RENAME_SLASH
  typed == "." || typed == ".." -> RENAME_DOTS
  typed.any { it.isISOControl() } -> RENAME_CONTROL
  j3.disk.isGitName(typed, windows) -> WHY_GIT
  typed.toByteArray(Charsets.UTF_8).size > NAME_BYTES -> RENAME_LONG
  windows && j3.disk.windowsNameProblem(typed) != null -> "$typed ${j3.disk.windowsNameProblem(typed)}."
  typed != now && typed in there -> RENAME_TAKEN
  typed.equals(now, ignoreCase = true) -> null
  ignoresCase && there.any { it.equals(typed, ignoreCase = true) } -> RENAME_TAKEN
  else -> null
}

/** The file key of the row of [target] as it is now; null when it cannot be read. Reads the disk: not for the UI thread. */
internal fun keyOf(target: FileTarget): Any? = (lookAgain(target) as? Look.Found)?.at?.let { at ->
  try { j3.disk.attributesOf(at.file, java.nio.file.LinkOption.NOFOLLOW_LINKS).fileKey() } catch (_: java.io.IOException) { null }
}

/** Why the row [at] is not the file whose key was [seen] when the field opened; null when it is. Reads the disk. */
internal fun changedSince(seen: Any?, at: OnDisk, act: String = "renamed"): String? {
  val now = try {
    j3.disk.attributesOf(at.file, java.nio.file.LinkOption.NOFOLLOW_LINKS).fileKey()
  }
  catch (_: java.io.IOException) {
    null
  }
  return if (seen != null && now != null && seen.toString() == now.toString()) null else "${at.relative} is another file now: it is not $act."
}

/** How much of [name] is picked when the field opens: the part before the ending; the whole name of a folder and of a name with no ending. */
fun pickedPart(name: String, folder: Boolean): Int {
  val dot = if (folder) -1 else name.lastIndexOf('.')
  return if (dot <= 0) name.length else dot
}

/** The name that the field of the row at [path] shows: its last name, also for the row of a chain of folders `a/b/c`. */
fun renamedName(path: String): String = path.substringAfterLast('/')

/** The path of the row at [path] once its last name is [name]. */
fun renamedPath(path: String, name: String): String = path.substringBeforeLast('/', "").let { if (it.isEmpty()) name else "$it/$name" }

/**
 * The field of Rename in place (board `Files`, frame 4): it stands in the tree over the name of its row, 20 high,
 * with the part before the ending picked, and the refusal under it while the user types. Enter gives the name to
 * [keep] when it can be tried; Esc and a click elsewhere [leave]. The keys in it are its own: the acts of the tree
 * take a key only while the tree itself has the focus. Made and used on the UI thread.
 */
internal class RenameField(
  private val tree: JComponent,
  val target: FileTarget,
  private val there: Set<String>,
  private val ignoresCase: Boolean,
  private val keep: (String) -> Unit,
  /** Leaves with no rename; true for Esc, false for a click elsewhere. */
  leave: (byKey: Boolean) -> Unit,
) {
  private val now = renamedName(target.path)
  private val edit = j3.ui.NameField(now, tree.font, FilesLook.GAP - 1, onEnter = ::enter, leave = leave)
  val field: JBTextField get() = edit.field

  /** The refusal, under the field. */
  val said: JTextArea = JTextArea().apply {
    isEditable = false
    isFocusable = false
    lineWrap = true
    wrapStyleWord = true
    isOpaque = true
    background = KitSwing.color(KitColor.SurfaceIsland)
    foreground = KitSwing.color(KitColor.Danger)
    font = KitSwingType().secondary
    border = JBUI.Borders.empty(KitSpace.s0_5, KitSpace.s1_5)
    isVisible = false
  }

  init {
    field.document.addDocumentListener(object : com.intellij.ui.DocumentAdapter() {
      override fun textChanged(e: javax.swing.event.DocumentEvent) = showRefusal()
    })
  }

  /** The refusal of the typed name; null when it can be tried. */
  fun refusal(): String? = renameRefusal(now, field.text, there, ignoresCase)

  private fun showRefusal() {
    val why = refusal()?.takeIf { field.text != now }
    said.text = why.orEmpty()
    said.isVisible = why != null
    place(field.bounds)
  }

  private fun enter() {
    val typed = field.text
    if (typed == now) return end(byKey = true)
    if (refusal() != null) return showRefusal()
    if (edit.close()) keep(typed)
  }

  /** Leaves the field: nothing is renamed. */
  fun end(byKey: Boolean) = edit.end(byKey)

  /** Puts the field at [bounds] of the tree, and the refusal under it. */
  fun place(bounds: Rectangle) {
    field.bounds = bounds
    if (said.isVisible) {
      val width = (tree.width - bounds.x).coerceAtLeast(1)
      said.setSize(width, Short.MAX_VALUE.toInt())
      said.setBounds(bounds.x, bounds.y + bounds.height + JBUI.scale(KitSpace.s0_5), width, said.preferredSize.height)
    }
    tree.repaint()
  }

  /** Puts the field into the tree, with the part before the ending picked, and gives it the focus. */
  fun open(bounds: Rectangle) {
    tree.add(field)
    tree.add(said)
    place(bounds)
    field.select(0, pickedPart(now, target.kind == RowKind.FOLDER))
    field.requestFocusInWindow()
  }

  /** Takes the field out of the tree. */
  fun remove() {
    edit.close()
    tree.remove(field)
    tree.remove(said)
    tree.repaint()
  }
}
