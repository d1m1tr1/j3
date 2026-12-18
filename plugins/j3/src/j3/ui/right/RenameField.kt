package j3.ui.right

import com.intellij.ui.RoundedLineBorder
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import java.awt.Rectangle
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import javax.swing.JComponent
import javax.swing.JTextArea
import javax.swing.KeyStroke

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
 * nothing, the second changes the case alone. [ignoresCase] says whether the disk takes a name in another case as
 * the same name. The disk decides at the rename: a name that is taken there is refused then too.
 */
fun renameRefusal(now: String, typed: String, there: Set<String>, ignoresCase: Boolean): String? = when {
  typed.isBlank() -> RENAME_NO_NAME
  typed != typed.trim() -> RENAME_SPACE
  '/' in typed -> RENAME_SLASH
  typed == "." || typed == ".." -> RENAME_DOTS
  typed.any { it.isISOControl() } -> RENAME_CONTROL
  typed.equals(".git", ignoreCase = true) -> WHY_GIT
  typed.toByteArray(Charsets.UTF_8).size > NAME_BYTES -> RENAME_LONG
  typed != now && typed in there -> RENAME_TAKEN
  typed.equals(now, ignoreCase = true) -> null
  ignoresCase && there.any { it.equals(typed, ignoreCase = true) } -> RENAME_TAKEN
  else -> null
}

/** The file key of the row of [target] as it is now; null when it cannot be read. Reads the disk: not for the UI thread. */
internal fun keyOf(target: FileTarget): Any? = (lookAgain(target) as? Look.Found)?.at?.let { at ->
  try { java.nio.file.Files.readAttributes(at.file, java.nio.file.attribute.BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS).fileKey() } catch (_: java.io.IOException) { null }
}

/** Why the row [at] is not the file whose key was [seen] when the field opened; null when it is. Reads the disk. */
internal fun changedSince(seen: Any?, at: OnDisk, act: String = "renamed"): String? {
  val now = try {
    java.nio.file.Files.readAttributes(at.file, java.nio.file.attribute.BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS).fileKey()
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
  private val leave: (byKey: Boolean) -> Unit,
) {
  private val now = renamedName(target.path)
  private var ended = false

  val field: JBTextField = JBTextField(now).apply {
    font = tree.font
    border = JBUI.Borders.compound(RoundedLineBorder(KitSwing.color(KitColor.FocusRing), JBUI.scale(KitRadius.control * 2), 1), KitSwing.horizontalInsets(FilesLook.GAP - 1))
    background = KitSwing.color(KitColor.SurfaceIsland)
    selectionColor = KitSwing.color(KitColor.Selection)
    selectedTextColor = KitSwing.color(KitColor.Ink)
    putClientProperty("JTextField.variant", null)
  }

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
    field.registerKeyboardAction({ enter() }, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), JComponent.WHEN_FOCUSED)
    field.registerKeyboardAction({ end(byKey = true) }, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_FOCUSED)
    field.addFocusListener(object : FocusAdapter() {
      override fun focusLost(e: FocusEvent) {
        // A click elsewhere leaves; a window of the system that takes the focus a moment does not.
        if (!e.isTemporary) end(byKey = false)
      }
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
    ended = true
    keep(typed)
  }

  /** Leaves the field: nothing is renamed. */
  fun end(byKey: Boolean) {
    if (ended) return
    ended = true
    leave(byKey)
  }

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
    ended = true
    tree.remove(field)
    tree.remove(said)
    tree.repaint()
  }
}
