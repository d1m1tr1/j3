package j3.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.tabs.impl.JBTabsImpl
import com.intellij.util.ui.JBUI
import j3.ui.chat.ThreadVirtualFile
import j3.ui.kit.KitSpace
import java.awt.Component
import java.awt.Insets
import java.awt.Point
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import javax.swing.JLayeredPane
import javax.swing.SwingUtilities
import javax.swing.text.AttributeSet
import javax.swing.text.DocumentFilter

/** The size of the field on a tab (board `ThreadName`, N3), in px at 100 %. Over a longer name it is as wide as that: nothing of the name looks out. */
private const val TAB_FIELD_WIDTH = 240
private const val TAB_FIELD_HEIGHT = 20

/**
 * The field for the name of a thread on its tab: it stands over the words of [name], the label of the tab, behind the badge. The label is made
 * wider while the field is there, so the tabs after it move and nothing of them is covered. The field itself is in [over], as the platform
 * lays out what is in a tab. Used on the UI thread.
 */
internal class TabNameField(
  private val name: SimpleColoredComponent, private val over: JLayeredPane, renaming: Renaming, private val keep: (String) -> Unit, private val leave: (byKey: Boolean) -> Unit,
  private val showing: () -> Boolean = { name.isShowing },
) {
  private val pads: Insets = name.ipad
  private val inset = KitSpace.s1
  private val edit = NameField(renaming.text, name.font, inset, onEnter = ::enter, leave = ::left)
  val field get() = edit.field

  private val moves = object : ComponentAdapter() {
    override fun componentMoved(e: ComponentEvent) = place()
    override fun componentResized(e: ComponentEvent) = place()
  }
  // The tab was closed, or another one took its place out of sight.
  private val hides = HierarchyListener { e -> if (e.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L && !name.isShowing) edit.end(byKey = false) }
  private val watched = ArrayList<Component>()

  /** What the field needs for the name that it opened with. The label can measure the same words narrower, as on Linux. */
  private var least = 0

  init {
    field.emptyText.text = renaming.automatic
    // Also with the caret in it: it says what Enter brings back.
    com.intellij.ui.components.TextComponentEmptyText.setupPlaceholderVisibility(field)
    // The room beside the words is that of the border alone, so they stand where they stood in the tab.
    field.putClientProperty("TextFieldWithoutMargins", true)
    field.accessibleContext.accessibleName = renameWord("rename.field.a11y")
    (field.document as javax.swing.text.AbstractDocument).documentFilter = object : DocumentFilter() {
      override fun insertString(by: FilterBypass, offset: Int, text: String?, attributes: AttributeSet?) = replace(by, offset, 0, text, attributes)
      override fun replace(by: FilterBypass, offset: Int, length: Int, text: String?, attributes: AttributeSet?) =
        by.replace(offset, length, nameTakes(by.document.length - length, text.orEmpty()), attributes)
    }
  }

  /** Where the words of the label begin, from its left. */
  private fun wordsAt(): Int = pads.left + (name.icon?.let { it.iconWidth + name.iconTextGap } ?: 0)

  /** Puts the field over the name, with all of it picked, and gives it the focus. */
  fun open() {
    // Another field was opened, or the tab went, while this one waited for the focus.
    if (edit.ended) return
    if (!showing()) return edit.end(byKey = false)
    over.add(field, JLayeredPane.PALETTE_LAYER)
    least = field.preferredSize.width
    // The tab moves with the tabs before it: each part around the label is looked at.
    var at: Component? = name
    while (at != null && at !== over && at !is JBTabsImpl) { at.addComponentListener(moves); watched += at; at = at.parent }
    name.addHierarchyListener(hides)
    place()
    if (edit.ended) return
    field.selectAll()
    field.requestFocusInWindow()
  }

  /** Gives the label the room that the field needs beside its words, which can change while the field is open. */
  private fun widen() {
    // The words stand in the field where they stood in the tab.
    val words = name.preferredSize.width - (name.ipad.right - pads.right)
    // Behind a long name there is room for the edge of the field and the caret: else the field scrolls, and cuts the first letter.
    val needs = maxOf(wordsAt() - JBUI.scale(inset) - 1 + maxOf(JBUI.scale(TAB_FIELD_WIDTH), least), words - pads.right + JBUI.scale(inset) + JBUI.scale(KitSpace.s0_5))
    val right = pads.right + (needs - words).coerceAtLeast(0)
    if (name.ipad.right == right) return
    name.ipad = Insets(pads.top, pads.left, pads.bottom, right)
    name.revalidate()
  }

  private fun place() {
    if (edit.ended || name.parent == null) return
    widen()
    // Only what is seen of the tab: a full row of tabs cuts the last one, and lays those out of sight at nothing.
    val seen = name.visibleRect
    val from = (wordsAt() - JBUI.scale(inset) - 1).let { if (seen.x > 0) maxOf(it, seen.x) else it }
    val wide = seen.x + seen.width - from
    if (wide <= 0) return edit.end(byKey = false)
    val at = SwingUtilities.convertPoint(name, Point(from, 0), over)
    val high = JBUI.scale(TAB_FIELD_HEIGHT)
    field.setBounds(at.x, at.y + (name.height - high) / 2, wide, high)
    over.repaint()
  }

  private fun enter() {
    val typed = field.text
    if (!edit.close()) return
    remove()
    keep(typed)
  }

  private fun left(byKey: Boolean) {
    remove()
    leave(byKey)
  }

  /** Leaves the field, as a click elsewhere does. */
  fun end() = edit.end(byKey = false)

  private fun remove() {
    for (part in watched) part.removeComponentListener(moves)
    watched.clear()
    name.removeHierarchyListener(hides)
    name.ipad = pads
    name.revalidate()
    over.remove(field)
    over.repaint()
  }
}

/**
 * Opens the field for the name of a thread on its tab: that of [window] when it has one, else the first tab of the thread. Null when no tab
 * of it is in sight. After Enter and Esc the focus goes back to where it was.
 */
internal fun openTabName(project: Project, renaming: Renaming, window: EditorWindow?, keep: (String) -> Unit, leave: () -> Unit): TabNameField? {
  val windows = FileEditorManagerEx.getInstanceEx(project).windows.toList().let { all -> listOfNotNull(window) + all.filter { it !== window } }
  for (each in windows) {
    val tabs = each.tabbedPane.tabs as? JBTabsImpl ?: continue
    val info = tabs.tabs.firstOrNull { (it.`object` as? ThreadVirtualFile)?.threadId == renaming.threadId } ?: continue
    val name = tabs.getTabLabel(info)?.labelComponent as? SimpleColoredComponent ?: continue
    val over = name.takeIf { it.isShowing }?.let { SwingUtilities.getRootPane(it) }?.layeredPane ?: continue
    val focus = IdeFocusManager.getInstance(project)
    val before = focus.focusOwner
    fun back() { if (before != null && before.isShowing) focus.requestFocus(before, true) }
    return TabNameField(name, over, renaming, keep = { back(); keep(it) }, leave = { byKey -> if (byKey) back(); leave() }).also { field ->
      // The menu that this came from gives the focus back when it closes: after that.
      focus.doWhenFocusSettlesDown { ApplicationManager.getApplication().invokeLater { field.open() } }
    }
  }
  return null
}
