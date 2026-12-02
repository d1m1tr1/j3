package j3.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.CustomComponentAction
import com.intellij.openapi.components.service
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Key
import com.intellij.openapi.wm.impl.ExpandableComboAction
import com.intellij.openapi.wm.impl.ToolbarComboButton
import com.intellij.util.ui.JBUI
import j3.ui.panel.ThreadPanelController
import j3.ui.windows.J3Icons
import j3.workspace.J3Workspace
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.KeyStroke

/** The colour of [tone] in the title bar: the shade that fits the header, which may be dark in a light theme. */
internal fun toneColor(tone: Tone, paint: HeaderPaint = currentHeaderPaint()): Color = when (tone) {
  Tone.AMBER -> headerShade(J3Palette.amber, paint.dark)
  Tone.GREEN -> headerShade(J3Palette.green, paint.dark)
  Tone.DIM -> paint.dim
}

/** [icon] in the variant that fits the header: a light theme's dark header has the dark variant. */
private fun headerIcon(icon: Icon, paint: HeaderPaint): Icon = com.intellij.openapi.util.IconLoader.getDarkIcon(icon, paint.dark)

/** The `worktree` mark beside a branch, as the boards draw it: small words on a rounded ground. */
internal class WordMark(private val words: String) : Icon {
  private val font: Font get() = JBUI.Fonts.label(11f)
  private fun metrics() = javax.swing.JLabel().getFontMetrics(font)

  override fun getIconWidth(): Int = metrics().stringWidth(words) + JBUI.scale(12)
  override fun getIconHeight(): Int = metrics().height + JBUI.scale(2)

  override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
      val dark = currentHeaderPaint().dark
      g2.color = headerShade(J3Palette.markGround, dark)
      g2.fillRoundRect(x, y, iconWidth, iconHeight, JBUI.scale(16), JBUI.scale(16))
      g2.color = headerShade(J3Palette.markText, dark)
      g2.font = font
      val metrics = g2.fontMetrics
      g2.drawString(words, x + JBUI.scale(6), y + (iconHeight - metrics.height) / 2 + metrics.ascent)
    }
    finally {
      g2.dispose()
    }
  }
}

/**
 * A button of the title bar that j3 draws itself, after the boards: an icon or a dot, words, dimmer words after
 * them, and a chevron. The run widget has an outline and a ground of its own. A click, Space or Enter runs [onClick].
 */
internal class BarButton(private val outlined: Boolean, private val onClick: (JComponent) -> Unit) : JComponent() {
  var icon: Icon? = null
  var dot: Color? = null
  var words: String = ""
  var note: String = ""
  /** The colour of the note; null for the header's dimmer words. */
  var noteColor: Color? = null
  var chevron: Boolean = false
  private var hovered = false

  private val wordsFont: Font get() = JBUI.Fonts.label()
  private val noteFont: Font get() = JBUI.Fonts.label(12f)
  private val gap: Int get() = JBUI.scale(if (outlined) 8 else 6)
  private val pad: Int get() = JBUI.scale(10)
  private val dotSize: Int get() = JBUI.scale(8)

  init {
    isOpaque = false
    isFocusable = true
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    addMouseListener(object : MouseAdapter() {
      override fun mousePressed(e: MouseEvent) {
        if (isEnabled) onClick(this@BarButton)
      }

      override fun mouseEntered(e: MouseEvent) {
        hovered = true
        repaint()
      }

      override fun mouseExited(e: MouseEvent) {
        hovered = false
        repaint()
      }
    })
    addFocusListener(object : java.awt.event.FocusAdapter() {
      override fun focusGained(e: java.awt.event.FocusEvent) = repaint()
      override fun focusLost(e: java.awt.event.FocusEvent) = repaint()
    })
    for (key in listOf(KeyEvent.VK_SPACE, KeyEvent.VK_ENTER)) {
      registerKeyboardAction({ if (isEnabled) onClick(this) }, KeyStroke.getKeyStroke(key, 0), WHEN_FOCUSED)
    }
  }

  /** The parts from left to right, each with its width. */
  private fun widths(): List<Int> {
    val parts = ArrayList<Int>()
    icon?.let { parts += it.iconWidth }
    if (dot != null) parts += dotSize
    if (words.isNotEmpty()) parts += getFontMetrics(wordsFont).stringWidth(words)
    if (note.isNotEmpty()) parts += getFontMetrics(noteFont).stringWidth(note)
    if (chevron) parts += AllIcons.General.ChevronDown.iconWidth
    return parts
  }

  override fun getPreferredSize(): Dimension {
    val parts = widths()
    val height = getFontMetrics(wordsFont).height + JBUI.scale(8)
    return Dimension(parts.sum() + gap * (parts.size - 1).coerceAtLeast(0) + pad * 2, height)
  }

  override fun getMinimumSize(): Dimension = preferredSize
  override fun getMaximumSize(): Dimension = preferredSize

  override fun paintComponent(g: Graphics) {
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
      val arc = JBUI.scale(12)
      // The header's colours, not the panel's: the header of a light theme may be dark.
      val paint = currentHeaderPaint()
      if (outlined) {
        g2.color = paint.pillGround
        g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
        g2.color = if (isFocusOwner) JBUI.CurrentTheme.Focus.focusColor() else J3Colors.line
        g2.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
      }
      else if (hovered || isFocusOwner) {
        g2.color = paint.hover
        g2.fillRoundRect(0, 0, width, height, arc, arc)
      }
      var x = pad
      icon?.let { headerIcon(it, paint) }?.let {
        it.paintIcon(this, g2, x, (height - it.iconHeight) / 2)
        x += it.iconWidth + gap
      }
      dot?.let {
        g2.color = it
        g2.fillOval(x, (height - dotSize) / 2, dotSize, dotSize)
        x += dotSize + gap
      }
      if (words.isNotEmpty()) {
        g2.font = wordsFont
        g2.color = paint.foreground
        val metrics = g2.fontMetrics
        g2.drawString(words, x, (height - metrics.height) / 2 + metrics.ascent)
        x += metrics.stringWidth(words) + gap
      }
      if (note.isNotEmpty()) {
        g2.font = noteFont
        g2.color = noteColor ?: paint.dim
        val metrics = g2.fontMetrics
        g2.drawString(note, x, (height - metrics.height) / 2 + metrics.ascent)
        x += metrics.stringWidth(note) + gap
      }
      if (chevron) headerIcon(AllIcons.General.ChevronDown, paint).let { it.paintIcon(this, g2, x, (height - it.iconHeight) / 2) }
    }
    finally {
      g2.dispose()
    }
  }
}

private fun workspace(e: AnActionEvent): Project? = e.project?.takeIf { J3Workspace.isWorkspace(it) }

/** The run widget of the thread the tool windows are about, as it is kept: nothing is read here. */
private fun runBar(project: Project): RunBar? {
  val controller = project.service<ThreadPanelController>()
  return controller.runBar.value?.takeIf { it.threadId == controller.selectedThreadId() }
}

/** What the windows know about the selected thread, and nothing of the thread before it. */
private fun panel(project: Project) = project.service<ThreadPanelController>().let { panelFor(it.state.value, it.selectedThreadId()) }

private val WORKTREE: Key<Boolean> = Key.create("j3.bar.worktree")

/**
 * The branch widget, beside the project chooser: the branch the thread in front works on, with a `worktree` mark for
 * a worktree j3 made. Its popup says the folder and the branch, and has Copy Path and Show Git Log.
 */
internal class J3BranchAction : ExpandableComboAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    val widget = workspace(e)?.let { branchWidget(panel(it)) }
    e.presentation.isEnabledAndVisible = widget != null
    e.presentation.text = widget?.text.orEmpty()
    e.presentation.description = "Where the thread in front works"
    e.presentation.putClientProperty(WORKTREE, widget?.worktree == true)
  }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    super.updateCustomComponent(component, presentation)
    (component as? ToolbarComboButton)?.let {
      it.leftIcons = listOf(headerIcon(J3Icons.Branch, currentHeaderPaint()))
      it.rightIcons = if (presentation.getClientProperty(WORKTREE) == true) listOf(WordMark("worktree")) else emptyList()
      it.isVisible = presentation.isVisible
    }
  }

  override fun createPopup(event: AnActionEvent): JBPopup? = event.project?.let { branchPopup(it, event.dataContext) }
}

/** The popup of the branch widget: the folder and the branch of the thread in front, Copy Path and Show Git Log. Null with no such thread. */
private fun branchPopup(project: Project, context: com.intellij.openapi.actionSystem.DataContext): JBPopup? {
  val controller = project.service<ThreadPanelController>()
  val state = panel(project) ?: return null
  val group = DefaultActionGroup()
  var actions = false
  for (row in branchPopupRows(state)) {
    // A line between what the popup says and what it does.
    if (!row.info && !actions) group.addSeparator()
    actions = actions || !row.info
    group.add(object : DumbAwareAction(row.text) {
      override fun getActionUpdateThread() = ActionUpdateThread.EDT
      override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = !row.info
      }

      override fun actionPerformed(e: AnActionEvent) {
        when (row.text) {
          COPY_PATH -> j3.ui.chat.copyToClipboard(state.folder)
          SHOW_GIT_LOG -> controller.actions.gitLog()
        }
      }
    })
  }
  return j3.ui.selectPopup(null, group, context, showDisabled = true)
}

/** Shows the popup of the branch widget where the pointer is: for the place a thread's tab names. On the UI thread only. */
internal fun showBranchPopup(project: Project) {
  val frame = com.intellij.openapi.wm.WindowManager.getInstance().getFrame(project) ?: return
  val popup = branchPopup(project, com.intellij.ide.DataManager.getInstance().getDataContext(frame.rootPane)) ?: return
  val pointer = java.awt.MouseInfo.getPointerInfo()?.location
  if (pointer != null) popup.showInScreenCoordinates(frame.rootPane, pointer) else popup.showInCenterOf(frame.rootPane)
}

private val RUN: Key<RunWidget> = Key.create("j3.bar.run")

/** The run widgets that are drawn, one for each title bar. Held weakly: a bar that is gone takes its widget with it. */
private val runButtons: MutableSet<JComponent> = java.util.Collections.newSetFromMap(java.util.WeakHashMap())

/**
 * Has the title bars ask their actions now, so the run widget and Stop say what [ThreadPanelController.runBar] says.
 * The platform asks them by itself only twice a second, and every five seconds while another application is in
 * front: a thread that goes on meanwhile would read `needs approval` after it was answered. On the UI thread.
 */
/** What the run widgets on screen say now, the word beside the title of each: for a dev command that looks at the bar. On the UI thread. */
internal fun runBarNotes(): List<String> = runButtons.toList().filter { it.isShowing && it.isVisible }.mapNotNull { (it as? BarButton)?.note }

internal fun runBarChanged() {
  for (button in runButtons.toList()) {
    if (button.isShowing) com.intellij.openapi.actionSystem.ActionToolbar.findToolbarBy(button)?.let { runToolbars += it }
  }
  // Also a bar whose widget is not drawn now: with no thread in front the widget is taken off its bar, and comes back with a thread.
  for (bar in runToolbars.toList()) if (bar.component.isShowing) bar.updateActionsAsync()
}

/** The title bars that have drawn a run widget. Held weakly. */
private val runToolbars: MutableSet<com.intellij.openapi.actionSystem.ActionToolbar> = java.util.Collections.newSetFromMap(java.util.WeakHashMap())

/**
 * The run widget: the thread in front with a word for where it stands. Its popup lists the threads that need the
 * user, then the ones that work; choosing one opens it.
 */
internal class J3RunWidgetAction : DumbAwareAction(), CustomComponentAction {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    val widget = workspace(e)?.let { runBar(it) }?.widget
    e.presentation.isEnabledAndVisible = widget != null
    e.presentation.text = widget?.title.orEmpty()
    e.presentation.putClientProperty(RUN, widget)
  }

  override fun actionPerformed(e: AnActionEvent) {}

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent = BarButton(outlined = true) { component ->
    val context = com.intellij.ide.DataManager.getInstance().getDataContext(component)
    val project = com.intellij.openapi.actionSystem.CommonDataKeys.PROJECT.getData(context) ?: return@BarButton
    val controller = project.service<ThreadsController>()
    // The threads are read off the UI thread; the popup comes when they are.
    project.service<ThreadPanelController>().runRows { rows ->
      if (!component.isShowing) return@runRows
      val group = DefaultActionGroup()
      if (rows.isEmpty()) group.add(object : DumbAwareAction("No thread needs you, and none works") {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun update(e: AnActionEvent) {
          e.presentation.isEnabled = false
        }

        override fun actionPerformed(e: AnActionEvent) {}
      })
      for (row in rows) group.add(object : DumbAwareAction("${barTitle(row.title)}   ${row.status}") {
        override fun actionPerformed(e: AnActionEvent) = controller.actions.open(row.threadId)
      })
      j3.ui.selectPopup(null, group, context).showUnderneathOf(component)
    }
  }.apply { chevron = true }.also { runButtons += it }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    val button = component as? BarButton ?: return
    com.intellij.openapi.actionSystem.ActionToolbar.findToolbarBy(button)?.let { runToolbars += it }
    val widget = presentation.getClientProperty(RUN)
    button.isVisible = widget != null
    if (widget == null) return
    val color = toneColor(widget.tone)
    button.dot = color
    button.words = barTitle(widget.title)
    button.note = widget.status
    button.noteColor = color
    button.toolTipText = "${widget.title} · ${widget.status}"
    button.revalidate()
    button.repaint()
  }
}

/** Stop, beside the run widget: there only while a turn of that thread runs. */
internal class J3StopBarAction : DumbAwareAction("Stop", "Stop the turn", J3Icons.Stop) {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  /** The thread whose turn Stop ends: the one the run widget shows, while its turn runs. */
  private fun stoppable(e: AnActionEvent): String? = workspace(e)?.let { runBar(it) }?.takeIf { it.widget.stoppable }?.threadId

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = stoppable(e) != null
  }

  override fun actionPerformed(e: AnActionEvent) {
    val threadId = stoppable(e) ?: return
    e.project?.service<ThreadsController>()?.stop(threadId)
  }
}

/** New thread, with its key: `New thread ⌘N`. */
internal class J3NewThreadBarAction : DumbAwareAction(), CustomComponentAction {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = workspace(e) != null
    e.presentation.text = "New thread"
    e.presentation.description = "Start a new thread"
  }

  override fun actionPerformed(e: AnActionEvent) {
    workspace(e)?.service<ThreadsController>()?.actions?.newThread?.invoke()
  }

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent = BarButton(outlined = false) { component ->
    val context = com.intellij.ide.DataManager.getInstance().getDataContext(component)
    com.intellij.openapi.actionSystem.CommonDataKeys.PROJECT.getData(context)?.takeIf { J3Workspace.isWorkspace(it) }?.service<ThreadsController>()?.actions?.newThread?.invoke()
  }.apply {
    icon = J3Icons.NewThread
    words = "New thread"
  }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    val button = component as? BarButton ?: return
    // The bar this button is on is the run widget's bar, and this button is always drawn: so the bar is known before
    // the first thread of the window is in front, and is asked at once when that thread's widget is to come.
    com.intellij.openapi.actionSystem.ActionToolbar.findToolbarBy(button)?.let { runToolbars += it }
    button.isVisible = presentation.isVisible
    // The key as the keymap has it now.
    val key = ActionManager.getInstance().getAction("j3.NewThread")?.let { KeymapUtil.getFirstKeyboardShortcutText(it) }.orEmpty()
    if (button.note != key) {
      button.note = key
      button.revalidate()
      button.repaint()
    }
  }
}

/** Search, at the right of the title bar: opens j3's palette. */
internal class J3SearchBarAction : DumbAwareAction("Search Everywhere", "Find a thread, a file, text or a j3 action", J3Icons.Search) {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = workspace(e) != null
  }

  override fun actionPerformed(e: AnActionEvent) {
    ActionManager.getInstance().getAction("j3.Palette")?.actionPerformed(e)
  }
}
