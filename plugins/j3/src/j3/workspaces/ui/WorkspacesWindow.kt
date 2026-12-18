package j3.workspaces.ui

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.wm.IdeFrame
import com.intellij.openapi.wm.WelcomeFrameProvider
import com.intellij.openapi.wm.WelcomeScreen
import com.intellij.openapi.wm.WelcomeScreenProvider
import com.intellij.openapi.wm.impl.welcomeScreen.WelcomeFrame
import com.intellij.util.ui.JBUI
import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import j3.workspace.J3Workspace
import j3.workspaces.DEFAULT_ID
import j3.workspaces.WorkspaceRow
import j3.workspaces.WorkspacesService
import j3.workspaces.workingNote
import j3.workspaces.workspaceActionProblem
import j3.workspaces.workspaceReadProblem
import j3.workspaces.workspaceStatus
import j3.workspaces.workspaceRows
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JRootPane
import javax.swing.Timer

/*
 * The Workspaces window (board `Workspaces`, 1): what j3 shows when its last window is closed. It takes the place of
 * the platform's welcome window: j3 gives the platform's frame of welcome ([WelcomeFrame], found through the
 * extension point `com.intellij.welcomeFrameProvider`, put first) a screen of its own (`com.intellij.welcomeScreen`).
 * The platform's `New Project` / `Open` / `Clone Repository` / `Customize` are never shown.
 */

/** The platform's frame of welcome, which shows j3's screen ([WorkspacesScreenProvider]) in place of its own. */
internal class WorkspacesFrameProvider : WelcomeFrameProvider {
  override fun createFrame(): IdeFrame = WelcomeFrame()
}

internal class WorkspacesScreenProvider : WelcomeScreenProvider {
  override fun createWelcomeScreen(rootPane: JRootPane): WelcomeScreen = WorkspacesScreen()

  override fun isAvailable(): Boolean = true
}

private class WorkspacesScreen : WelcomeScreen {
  private val panel = WorkspacesPanel()

  override fun getWelcomePanel(): JComponent = panel

  override fun setupFrame(frame: JFrame) {
    frame.size = JBUI.size(760, 520)
    frame.minimumSize = JBUI.size(520, 360)
    frame.setLocationRelativeTo(null)
  }

  override fun dispose() = panel.stop()
}


/** The window's content: the head with `New Workspace…`, a row for each workspace, and the foot. */
internal class WorkspacesPanel : JPanel(BorderLayout()) {
  private val list = JPanel().apply {
    layout = BoxLayout(this, BoxLayout.Y_AXIS)
    isOpaque = false
    border = JBUI.Borders.empty(KitSpace.s2)
  }
  private val foot = JLabel()

  /** What the last rename or delete said when it did not work; shown in the status line until the next action. Read and set on the UI thread. */
  private var problem: String? = null

  /** What the last read of the workspaces said when it failed; null after a read that worked. UI thread. */
  private var readProblem: String? = null

  /** The version and work note of the last read that worked. UI thread. */
  private var note = ""
  private val timer = Timer(2_000) { reload() }

  /** The rows as drawn last; for a dev command. */
  @Volatile
  var shown: List<WorkspaceRow> = emptyList()
    private set

  init {
    background = KitSwing.color(KitColor.SurfaceIsland)
    val head = JPanel(BorderLayout()).apply {
      isOpaque = false
      border = BorderFactory.createCompoundBorder(JBUI.Borders.customLineBottom(KitSwing.color(KitColor.Border)), JBUI.Borders.empty(KitSpace.s3, KitSpace.s4))
      add(JLabel("Workspaces").apply { font = KitSwingType().title; foreground = KitSwing.color(KitColor.Ink) }, BorderLayout.CENTER)
      add(j3.ui.diff.OutlineButton("New Workspace…", main = true).apply { addActionListener { newWorkspace(this) } }, BorderLayout.EAST)
    }
    add(head, BorderLayout.NORTH)
    add(com.intellij.ui.components.JBScrollPane(list).apply {
      border = null
      isOpaque = false
      viewport.isOpaque = false
    }, BorderLayout.CENTER)
    add(JPanel(BorderLayout()).apply {
      isOpaque = false
      border = BorderFactory.createCompoundBorder(JBUI.Borders.customLineTop(KitSwing.color(KitColor.Border)), JBUI.Borders.empty(KitSpace.s2, KitSpace.s4))
      add(foot.apply {
        font = KitSwingType().secondary
        foreground = KitSwing.color(KitColor.InkMuted)
      }, BorderLayout.CENTER)
      add(iconButton(j3.ui.windows.J3Icons.Settings, "Settings") {
        com.intellij.openapi.actionSystem.ActionManager.getInstance().getAction("ShowSettings")?.let { settings ->
          com.intellij.openapi.actionSystem.ex.ActionUtil.invokeAction(settings, this, com.intellij.openapi.actionSystem.ActionPlaces.WELCOME_SCREEN, null, null)
        }
      }, BorderLayout.EAST)
    }, BorderLayout.SOUTH)
    reload()
    timer.start()
  }

  fun stop() = timer.stop()

  /** Reads the workspaces and the threads off the UI thread, and draws the rows. */
  fun reload() {
    ApplicationManager.getApplication().executeOnPooledThread {
      try {
        readAndShow()
      }
      catch (e: Exception) {
        com.intellij.diagnostic.rethrowControlFlowException(e)
        val said = workspaceReadProblem(e)
        ApplicationManager.getApplication().invokeLater({ readProblem = said; foot.text = workspaceStatus(problem, readProblem, note) }, com.intellij.openapi.application.ModalityState.any())
      }
    }
  }

  private fun readAndShow() {
    val service = WorkspacesService.getInstance()
    val workspaces = service.reload()
    val removed = service.removed.value
    val threads = j3.projects.visibleThreads(j3.sessions.ThreadSessions.getInstance().store.list(), removed)
    val open = openIds()
    val rows = workspaceRows(workspaces, threads, open, System.currentTimeMillis(), j3.threads.Scratch::isScratch, registered = j3.projects.J3Projects().list(), removed = removed)
    val note = listOfNotNull("j3 ${j3.J3Version.shown}", workingNote(threads)).joinToString(" · ")
    ApplicationManager.getApplication().invokeLater({ show(rows, note) }, com.intellij.openapi.application.ModalityState.any())
  }

  /** The ids of the workspaces that have a window now. */
  private fun openIds(): Set<String> =
    ProjectManager.getInstance().openProjects.mapNotNull { if (it.isDisposed) null else J3Workspace.workspaceIdOf(it) }.toSet()

  /** Runs [action] and gives its result: a throw is a result too, except a cancellation. */
  private fun attempt(action: () -> Boolean): Result<Boolean> = try {
    Result.success(action())
  }
  catch (e: Exception) {
    com.intellij.diagnostic.rethrowControlFlowException(e)
    Result.failure(e)
  }

  /** Puts the problem of [result], or nothing, in the status line, and draws the rows again. */
  private fun finish(result: Result<Boolean>, action: String, name: String) {
    val said = workspaceActionProblem(result, action, name)
    // At once, whether the rows can be read again or not.
    ApplicationManager.getApplication().invokeLater({ problem = said; foot.text = workspaceStatus(problem, readProblem, note) }, com.intellij.openapi.application.ModalityState.any())
    reload()
  }

  private fun show(rows: List<WorkspaceRow>, note: String) {
    this.note = note
    readProblem = null
    foot.text = workspaceStatus(problem, null, note)
    if (rows == shown) return
    shown = rows
    list.removeAll()
    for (row in rows) {
      list.add(RowPanel(row).apply { alignmentX = Component.LEFT_ALIGNMENT })
      list.add(Box.createVerticalStrut(KitSwing.space(KitSpace.s0_5)))
    }
    list.revalidate()
    list.repaint()
  }

  private fun newWorkspace(near: JComponent) {
    val made = NewWorkspaceDialog(null).takeIf { it.showAndGet() }?.made ?: return
    J3Workspace.openWorkspace(made.id)
    reload()
  }

  /** A row: mark, name with `open`, projects, counts, `Open` or `Show`, and `⋮`. */
  private inner class RowPanel(private val row: WorkspaceRow) : JPanel(BorderLayout(KitSwing.space(KitSpace.s3), 0)) {
    private var hovered = false

    init {
      isOpaque = false
      border = JBUI.Borders.empty(KitSpace.s2, KitSpace.s3)
      add(Mark(row.mark, row.name), BorderLayout.WEST)
      val words = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
          isOpaque = false
          alignmentX = Component.LEFT_ALIGNMENT
          add(JLabel(row.name).apply { font = KitSwingType().bodyStrong; foreground = KitSwing.color(KitColor.Ink) })
          if (row.open) add(JLabel("open").apply {
            font = KitSwingType().badge
            foreground = KitSwing.color(KitColor.InkMuted)
            border = BorderFactory.createCompoundBorder(JBUI.Borders.emptyLeft(KitSpace.s1_5), LabelLine(KitSwing.color(KitColor.BorderStrong)))
          })
        })
        add(JLabel(row.projects).apply {
          font = KitSwingType().body
          foreground = KitSwing.color(KitColor.InkMuted)
          alignmentX = Component.LEFT_ALIGNMENT
        })
        add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
          isOpaque = false
          alignmentX = Component.LEFT_ALIGNMENT
          val small = KitSwingType().secondary
          if (row.working > 0) {
            add(JLabel("${row.working} working").apply { font = small; foreground = KitSwing.color(KitColor.Success) })
            add(JLabel(" · ").apply { font = small; foreground = KitSwing.color(KitColor.InkMuted) })
          }
          add(JLabel(row.rest).apply { font = small; foreground = KitSwing.color(KitColor.InkMuted) })
        })
      }
      add(words, BorderLayout.CENTER)
      add(JPanel(FlowLayout(FlowLayout.RIGHT, KitSwing.space(KitSpace.s2), 0)).apply {
        isOpaque = false
        add(j3.ui.diff.OutlineButton(row.button).apply { addActionListener { J3Workspace.openWorkspace(row.id) } })
        add(textButton("⋮", "More for ${row.name}") { more(it) })
      }, BorderLayout.EAST)
      addMouseListener(object : MouseAdapter() {
        override fun mouseEntered(e: MouseEvent) { hovered = true; repaint() }
        override fun mouseExited(e: MouseEvent) {
          if (!contains(e.point)) { hovered = false; repaint() }
        }
      })
    }

    override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, preferredSize.height)

    override fun paintComponent(g: Graphics) {
      if (!hovered && !row.open) return
      val g2 = g.create() as Graphics2D
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      g2.color = KitSwing.color(KitColor.SurfaceControl)
      g2.fillRoundRect(0, 0, width, height, KitSwing.space(KitRadius.card) * 2, KitSwing.space(KitRadius.card) * 2)
      g2.dispose()
    }

    /** `⋮`: Open in New Window, Rename…, Delete Workspace… (not for Default, which cannot be deleted). */
    private fun more(at: JComponent) {
      val group = DefaultActionGroup()
      group.add(action("Open in New Window") { J3Workspace.openWorkspace(row.id) })
      group.add(action("Rename…") { rename() })
      if (row.id != DEFAULT_ID) {
        group.addSeparator()
        group.add(action("Delete Workspace…") { delete() })
      }
      j3.ui.selectPopup(null, group, com.intellij.ide.DataManager.getInstance().getDataContext(at), icons = true).showUnderneathOf(at)
    }

    private fun rename() {
      val workspaces = WorkspacesService.getInstance()
      val others = shown.filter { it.id != row.id }.map { it.name }
      val name = Messages.showInputDialog(this, "Name of the workspace:", "Rename Workspace", null, row.name, object : com.intellij.openapi.ui.InputValidatorEx {
        override fun getErrorText(inputString: String): String? = j3.workspaces.nameProblem(inputString, others)
        override fun checkInput(inputString: String): Boolean = getErrorText(inputString) == null
        override fun canClose(inputString: String): Boolean = checkInput(inputString)
      }) ?: return
      if (name.trim() == row.name) return
      ApplicationManager.getApplication().executeOnPooledThread {
        finish(attempt { workspaces.store.rename(row.id, name) }, "rename", row.name)
      }
    }

    private fun delete() {
      if (row.open) {
        Messages.showInfoMessage(this, "Close the window of ${row.name} first.", "Delete Workspace")
        return
      }
      val sure = Messages.showOkCancelDialog(
        this, "Delete the workspace ${row.name}?\n\nOnly the set is removed: its projects, threads and worktrees stay, and stay reachable from Default or any other workspace that has the project.",
        "Delete Workspace", "Delete", "Cancel", null,
      ) == Messages.OK
      if (!sure) return
      ApplicationManager.getApplication().executeOnPooledThread {
        // A window may have opened while the question was shown: ask again here, off the UI thread.
        val result = if (row.id in openIds()) Result.failure(IllegalStateException("its window is open")) else attempt {
          val service = WorkspacesService.getInstance()
          service.store.delete(row.id).also { service.reload() }
        }
        finish(result, "delete", row.name)
      }
    }
  }
}

private fun action(words: String, run: () -> Unit) = object : DumbAwareAction(words) {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT
  override fun actionPerformed(e: AnActionEvent) = run()
}

/** Words that act on a click, dim: the `⋮` of a row. */
private fun textButton(words: String, name: String, onClick: (JComponent) -> Unit): JComponent = JLabel(words).apply {
  foreground = KitSwing.color(KitColor.InkMuted)
  border = JBUI.Borders.empty(KitSpace.s0_5, KitSpace.s1)
  cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
  accessibleContext.accessibleName = name
  toolTipText = name
  addMouseListener(object : MouseAdapter() {
    override fun mousePressed(e: MouseEvent) = onClick(this@apply)
  })
}

private fun iconButton(icon: javax.swing.Icon, name: String, onClick: () -> Unit): JComponent = JLabel(icon).apply {
  cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
  accessibleContext.accessibleName = name
  toolTipText = name
  addMouseListener(object : MouseAdapter() {
    override fun mousePressed(e: MouseEvent) = onClick()
  })
}

/** The mark of a workspace: its first letter on a rounded square of the colour its name gives. */
private class Mark(private val letter: Char, name: String) : JComponent() {
  private val ground = KitSwing.color(KitColor.projects[j3.ui.projectColor(name)])
  private val type = KitSwingType()

  override fun getPreferredSize(): Dimension = JBUI.size(type.sizes.controlH, type.sizes.controlH)
  override fun getMinimumSize(): Dimension = preferredSize
  override fun getMaximumSize(): Dimension = preferredSize

  override fun paintComponent(g: Graphics) {
    val g2 = g.create() as Graphics2D
    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    val size = preferredSize.width
    val top = (height - size) / 2
    g2.color = ground
    g2.fillRoundRect(0, top, size, size, KitSwing.space(KitRadius.control) * 2, KitSwing.space(KitRadius.control) * 2)
    g2.font = type.bodyStrong
    g2.color = KitSwing.color(KitColor.InkOnAgent)
    val metrics = g2.fontMetrics
    val text = letter.toString()
    g2.drawString(text, (size - metrics.stringWidth(text)) / 2, top + (size - metrics.height) / 2 + metrics.ascent)
    g2.dispose()
  }
}

/** The rounded line round the `open` label of a row. */
private class LabelLine(private val color: Color) : javax.swing.border.AbstractBorder() {
  override fun paintBorder(c: Component, g: Graphics, x: Int, y: Int, width: Int, height: Int) {
    val g2 = g.create() as Graphics2D
    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g2.color = color
    g2.drawRoundRect(x, y, width - 1, height - 1, KitSwing.space(KitRadius.card) * 2, KitSwing.space(KitRadius.card) * 2)
    g2.dispose()
  }

  override fun getBorderInsets(c: Component) = JBUI.insets(KitSpace.s0_5, KitSpace.s1_5)
}
