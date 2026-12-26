package j3.ui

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
import com.intellij.openapi.util.Key
import com.intellij.openapi.wm.impl.ExpandableComboAction
import com.intellij.openapi.wm.impl.ToolbarComboButton
import j3.ui.kit.BadgeSize
import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSizes
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing.space
import j3.ui.kit.KitSwingType
import j3.ui.kit.PILL_STOP_SQUARE
import j3.ui.kit.STOP_CORNER
import j3.ui.kit.TRIGGER_CHEVRON
import j3.ui.kit.pillStopSaid
import j3.ui.kit.swingColor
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
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.KeyStroke

/** Resolve the colour against the actual toolbar. Some light themes have a dark header. */
private fun toneToken(tone: Tone): KitColor = when (tone) {
  Tone.AMBER -> KitColor.Warning
  Tone.GREEN -> KitColor.Success
  Tone.DIM -> KitColor.InkMuted
}

private fun headerDark() = currentHeaderPaint().dark

private fun Graphics2D.smooth() {
  setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
  setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
}

/** The platform owns the combo, popup and keyboard. Use the same inset and type for the workspace and the branch. */
internal fun ToolbarComboButton.titleCombo(presentation: Presentation) {
  val dark = headerDark()
  isVisible = presentation.isVisible
  font = KitSwingType().body
  foreground = swingColor(KitColor.Ink, dark)
  hoverBackground = swingColor(KitColor.SurfaceControl, dark)
  iconTextGap = space(KitSpace.s1_5)
  margin = java.awt.Insets(space(KitSpace.s1), iconTextGap, space(KitSpace.s1), iconTextGap)
  accessibleContext?.accessibleName = presentation.text
}

/** The workspace mark and the worktree tag. Both follow the Appearance font. */
internal class WordMark(private val words: String, private val brand: Boolean = false) : Icon {
  private val font: Font get() = KitSwingType().badge
  private fun metrics() = javax.swing.JLabel().getFontMetrics(font)

  override fun getIconWidth(): Int = if (brand) iconHeight.coerceAtLeast(metrics().stringWidth(words) + space(KitSpace.s1))
                                    else metrics().stringWidth(words) + space(KitSpace.s1_5) * 2
  override fun getIconHeight(): Int = maxOf(space(BadgeSize.Large.px), metrics().height + space(KitSpace.s0_5))

  override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
    val g2 = g.create() as Graphics2D
    try {
      g2.smooth()
      val dark = headerDark()
      val arc = space(KitRadius.control) * 2
      g2.color = swingColor(KitColor.SurfaceControl, dark)
      g2.fillRoundRect(x, y, iconWidth, iconHeight, arc, arc)
      g2.color = swingColor(KitColor.Ink, dark)
      g2.font = font
      val metrics = g2.fontMetrics
      g2.drawString(words, x + (iconWidth - metrics.stringWidth(words)) / 2, y + (iconHeight - metrics.height) / 2 + metrics.ascent)
    }
    finally {
      g2.dispose()
    }
  }
}

/** The platform owns the Stop action. The square uses the same kit size as the Compose pill. */
internal class StopMark(private val dark: () -> Boolean = ::headerDark) : Icon {
  override fun getIconWidth(): Int = space(KitSizes.ICON)
  override fun getIconHeight(): Int = iconWidth
  override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
    val g2 = g.create() as Graphics2D
    try {
      g2.smooth()
      val side = space(PILL_STOP_SQUARE)
      val inset = (iconWidth - side) / 2
      val arc = space(STOP_CORNER) * 2
      g2.color = swingColor(KitColor.Danger, dark())
      g2.fillRoundRect(x + inset, y + inset, side, side, arc, arc)
    }
    finally {
      g2.dispose()
    }
  }
}

/** A Swing button keeps its native keyboard, pointer and accessibility behavior. Paint the content from the kit. */
internal class BarButton(
  private val outlined: Boolean,
  private val dark: () -> Boolean = ::headerDark,
  private val type: () -> KitSwingType = { KitSwingType() },
  onClick: (JComponent) -> Unit,
) : javax.swing.JButton() {
  var tone: Tone? = null
  var words: String = ""
  var note: String = ""
  var chevron: Boolean = false
  private val gap: Int get() = space(if (outlined) KitSpace.s2 else KitSpace.s1_5)
  private val pad: Int get() = space(if (outlined) KitSpace.s3 else KitSpace.s1_5)
  private val dotSize: Int get() = space(KitSizes.DOT)
  private val arrow: Int get() = space(TRIGGER_CHEVRON)

  init {
    isOpaque = false
    isBorderPainted = false
    isContentAreaFilled = false
    isFocusable = true
    isRolloverEnabled = true
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    addActionListener { onClick(this) }
    // Swing already binds Space. Use the same press and release actions for Enter.
    val keys = getInputMap(WHEN_FOCUSED)
    for (released in listOf(false, true)) {
      keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0, released), keys.get(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0, released)))
    }
  }

  override fun updateUI() {
    setUI(javax.swing.plaf.basic.BasicButtonUI())
  }

  /** Always leave room for the dot or the icon and the chevron. */
  private fun fixedWidth(): Int {
    var fixed = pad * 2
    icon?.let { fixed += it.iconWidth + gap }
    if (tone != null) fixed += dotSize + gap
    if (chevron) fixed += arrow + gap
    return fixed
  }

  fun showRun(widget: RunWidget) {
    tone = widget.tone
    words = barTitle(widget.title)
    note = widget.status
    getAccessibleContext().accessibleName = "${widget.title}, ${widget.status}"
    val tip = "${widget.title} · ${widget.status}"
    toolTipText = if (javax.swing.plaf.basic.BasicHTML.isHTMLString(tip)) " $tip" else tip
  }

  private fun compactAction(): Boolean = !outlined && icon != null &&
    (rootPane?.width ?: 0) in 1..space(j3.ui.kit.COMPACT_TITLE_WIDTH)

  override fun getPreferredSize(): Dimension {
    if (compactAction()) return minimumSize
    val fonts = type()
    val titleWidth = getFontMetrics(fonts.body).stringWidth(words)
    val noteWidth = if (note.isEmpty()) 0 else getFontMetrics(fonts.secondary).stringWidth(note) + gap
    val natural = fixedWidth() + titleWidth + noteWidth
    return Dimension(natural, space(fonts.sizes.controlH))
  }

  override fun getMinimumSize(): Dimension {
    val fonts = type()
    // MainToolbar compresses the widest components first. Keep the live status and leave Stop at its native size.
    val minimum = if (outlined) {
      val title = getFontMetrics(fonts.body)
      val suffix = if (note.isEmpty()) 0 else gap + getFontMetrics(fonts.secondary).stringWidth(note)
      fixedWidth() + minOf(title.stringWidth("…"), title.stringWidth(words)) + suffix
    }
    else pad * 2 + (icon?.iconWidth ?: 0)
    return Dimension(minimum, space(fonts.sizes.controlH))
  }

  override fun getMaximumSize(): Dimension = preferredSize

  internal fun shownText(width: Int, fonts: KitSwingType = type()): BarText {
    val metrics = getFontMetrics(fonts.body)
    val room = width - fixedWidth()
    if (compactAction() || (!outlined && room < metrics.stringWidth(words))) return BarText("", "")
    return fitBarText(words, note, room, getFontMetrics(fonts.secondary).stringWidth(note), gap, metrics::stringWidth)
  }

  override fun paintComponent(g: Graphics) {
    val g2 = g.create() as Graphics2D
    try {
      g2.smooth()
      val dark = dark()
      val fonts = type()
      val arc = space(if (outlined) KitRadius.card else KitRadius.control) * 2
      val h = minOf(height, space(fonts.sizes.controlH))
      val y = (height - h) / 2
      val active = model.isRollover || model.isPressed
      if (outlined || active) {
        g2.color = swingColor(if (active) KitColor.SurfaceControl else KitColor.SurfaceIsland, dark)
        val inset = if (outlined || isFocusOwner) 1 else 0
        g2.fillRoundRect(0, y, width - inset, h - inset, arc, arc)
      }
      if (outlined || isFocusOwner) {
        g2.color = swingColor(if (isFocusOwner) KitColor.FocusRing else KitColor.Border, dark)
        g2.drawRoundRect(0, y, width - 1, h - 1, arc, arc)
      }
      val shown = shownText(width, fonts)
      // The toolbar can paint with fractional metrics even when Swing measured the button with whole pixels.
      var x = if (!outlined && shown.title.isNotEmpty()) {
        val label = g2.getFontMetrics(fonts.body).stringWidth(shown.title)
        val key = if (shown.note.isEmpty()) 0 else gap + g2.getFontMetrics(fonts.secondary).stringWidth(shown.note)
        val content = fixedWidth() - 2 * pad + label + key
        ((width - content) / 2).coerceAtLeast(0)
      }
      else pad
      icon?.let {
        if (shown.title.isEmpty()) {
          val half = space(KitSpace.s1_5)
          val cx = width / 2
          val cy = height / 2
          g2.color = swingColor(KitColor.Ink, dark)
          g2.stroke = java.awt.BasicStroke(space(KitSpace.s0_5).toFloat())
          g2.drawLine(cx - half, cy, cx + half, cy)
          g2.drawLine(cx, cy - half, cx, cy + half)
        }
        else com.intellij.openapi.util.IconLoader.getDarkIcon(it, dark).paintIcon(this, g2, x, (height - it.iconHeight) / 2)
        x += it.iconWidth + gap
      }
      val noteInk = tone?.let { swingColor(toneToken(it), dark) } ?: swingColor(KitColor.InkMuted, dark)
      if (tone != null) {
        g2.color = noteInk
        g2.fillOval(x, (height - dotSize) / 2, dotSize, dotSize)
        x += dotSize + gap
      }
      fun draw(text: String, font: Font, ink: Color) {
        if (text.isEmpty()) return
        g2.font = font
        g2.color = ink
        val metrics = g2.fontMetrics
        g2.drawString(text, x, (height - metrics.height) / 2 + metrics.ascent)
        x += metrics.stringWidth(text) + gap
      }
      draw(shown.title, fonts.body, swingColor(KitColor.Ink, dark))
      draw(shown.note, fonts.secondary, noteInk)
      if (chevron) {
        val center = width - pad - arrow / 2
        val half = arrow / 3
        g2.color = swingColor(KitColor.InkMuted, dark)
        g2.stroke = java.awt.BasicStroke(space(KitSpace.s0_5).toFloat() * 0.75f, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND)
        val top = height / 2 - half / 2
        g2.drawPolyline(intArrayOf(center - half, center, center + half), intArrayOf(top, top + half, top), 3)
      }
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
    component.putClientProperty("html.disable", true)
    super.updateCustomComponent(component, presentation)
    (component as? ToolbarComboButton)?.let {
      it.titleCombo(presentation)
      it.leftIcons = listOf(com.intellij.openapi.util.IconLoader.getDarkIcon(J3Icons.Branch, headerDark()))
      val worktree = presentation.getClientProperty(WORKTREE) == true
      it.rightIcons = if (worktree) listOf(WordMark("worktree")) else emptyList()
      if (worktree) it.accessibleContext?.accessibleName = "${presentation.text} · worktree"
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
          COPY_PATH -> j3.ui.chat.copyToClipboard(j3.shownFullPath(state.folder))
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
      for (row in rows) group.add(object : DumbAwareAction("${barTitle(row.title)}   ${row.status}"), RowIcon {
        override val rowIcon: Icon = ProjectDotIcon(toneToken(row.tone))
        override fun actionPerformed(e: AnActionEvent) = controller.actions.open(row.threadId)
      })
      j3.ui.selectPopup(null, group, context, showDisabled = true, icons = true).showUnderneathOf(component)
    }
  }.apply { chevron = true }.also { runButtons += it }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    val button = component as? BarButton ?: return
    com.intellij.openapi.actionSystem.ActionToolbar.findToolbarBy(button)?.let { runToolbars += it }
    val widget = presentation.getClientProperty(RUN)
    button.isVisible = widget != null
    if (widget == null) return
    button.showRun(widget)
    button.revalidate()
    button.repaint()
  }
}

/** Stop, beside the run widget: there only while a turn of that thread runs. */
internal class J3StopBarAction : DumbAwareAction("Stop", "Stop the turn", StopMark()) {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  /** The thread whose turn Stop ends: the one the run widget shows, while its turn runs. */
  private fun stoppable(e: AnActionEvent): String? = workspace(e)?.let { runBar(it) }?.takeIf { it.widget.stoppable }?.threadId

  override fun update(e: AnActionEvent) {
    val current = workspace(e)?.let { runBar(it) }?.widget?.takeIf { it.stoppable }
    e.presentation.isEnabledAndVisible = current != null
    if (current != null) e.presentation.text = pillStopSaid(current.title)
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
    getAccessibleContext().accessibleName = words
  }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    val button = component as? BarButton ?: return
    // The bar this button is on is the run widget's bar, and this button is always drawn: so the bar is known before
    // the first thread of the window is in front, and is asked at once when that thread's widget is to come.
    com.intellij.openapi.actionSystem.ActionToolbar.findToolbarBy(button)?.let { runToolbars += it }
    button.isVisible = presentation.isVisible
    // The key as the keymap has it now.
    val key = ActionManager.getInstance().getAction("j3.NewThread")?.let { KeymapUtil.getFirstKeyboardShortcutText(it) }.orEmpty()
    button.toolTipText = listOf(button.words, key).filter { it.isNotBlank() }.joinToString(" · ")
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
