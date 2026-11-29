package j3.ui.right

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.FrameDiffTool
import com.intellij.diff.impl.DiffRequestPanelImpl
import com.intellij.diff.impl.ui.DiffHeaderToolbarPanel
import com.intellij.diff.tools.util.base.DiffViewerListener
import com.intellij.icons.AllIcons
import com.intellij.ide.DataManager
import com.intellij.ide.ui.laf.darcula.ui.DarculaButtonUI
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.ClientProperty
import javax.swing.SwingUtilities
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.tools.fragmented.UnifiedDiffTool
import com.intellij.diff.tools.fragmented.UnifiedDiffViewer
import com.intellij.diff.util.DiffUserDataKeysEx
import com.intellij.diff.util.Side
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.event.SelectionEvent
import com.intellij.openapi.editor.event.SelectionListener
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.ui.CollectionListModel
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import j3.changes.ChangeKind
import j3.changes.ChangesReader
import j3.changes.FileChange
import j3.review.ReviewComments
import j3.ui.J3Colors
import j3.review.commentTarget
import j3.ui.chat.J3_DIFF_PATH
import j3.ui.chat.J3_DIFF_THREAD
import j3.ui.panel.ThreadPanelState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Component
import java.awt.FlowLayout
import java.nio.file.Path
import javax.swing.JButton
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel

/**
 * Set in the context of a diff panel of the right side. [J3DiffExtension] hands each viewer made in such a panel
 * to the function kept under it.
 */
internal val J3_RIGHT_PANEL: Key<(FrameDiffTool.DiffViewer) -> Unit> = Key.create("j3.right.panel")

/** What the Changes tab asks of the window around it. */
internal class ChangesTabActions(
  val commit: () -> Unit = {}, val refresh: () -> Unit = {},
  /** Works out what a push of the thread would do and shows it. Pushes nothing. */
  val askPush: (threadId: String) -> Unit = {},
  /** Runs the push that is shown for the thread. */
  val confirmPush: (threadId: String) -> Unit = {},
  val dismissPush: (threadId: String) -> Unit = {},
  /** Opens a web address in the browser. */
  val browse: (String) -> Unit = {},
  /** Marks a file of a thread as viewed, or takes the mark back. */
  val setViewed: (threadId: String, path: String, viewed: Boolean) -> Unit = { _, _, _ -> },
)

/** The line under Commit… and Push about a thread's push, and the buttons that go with it: label to what it does. */
internal class PushLine(val text: String, val problem: Boolean = false, val confirm: Boolean = false, val dismiss: String? = null, val link: String? = null)

/** What the Changes tab says about a push in [state]. Null when there is nothing to say. */
internal fun pushLine(state: j3.git.PushState): PushLine? {
  fun place(target: j3.git.PushTarget) = "the branch ${target.branch} to ${target.remote} (${target.url})"
  return when (state) {
    j3.git.PushState.Idle -> null
    is j3.git.PushState.Asking -> PushLine("Push ${place(state.target)}? Nothing is forced.", confirm = true, dismiss = "Cancel")
    is j3.git.PushState.Running -> PushLine("Pushing ${place(state.target)}…")
    is j3.git.PushState.Pushed -> PushLine("Pushed ${place(state.target)}.", dismiss = "Close", link = state.link)
    is j3.git.PushState.Failed -> PushLine("Not pushed. ${state.reason}", problem = true, dismiss = "Close")
  }
}

/** Text that wraps and is never read as markup: file names come from the repository. */
internal fun plainText(): JBTextArea = JBTextArea().apply {
  isEditable = false
  isOpaque = false
  lineWrap = true
  wrapStyleWord = true
  border = JBUI.Borders.empty()
  font = UIUtil.getLabelFont()
  isFocusable = false
}

/**
 * One row of the list as board 2 draws it. A group: a chevron, a folder, the folder's name and the number of its
 * files. A file: the icon of its type, its name in the colour of its status, a tick when it is viewed, and its
 * counts. The row that is picked has a rounded ground.
 */
private class ChangeRowView : JPanel(BorderLayout(JBUI.scale(6), 0)), ListCellRenderer<ChangeRow> {
  private val chevron = JBLabel()
  private val name = SimpleColoredComponent().apply { isOpaque = false; iconTextGap = JBUI.scale(6); ipad = JBUI.emptyInsets(); myBorder = null }
  private val tag = SimpleColoredComponent().apply { isOpaque = false; ipad = JBUI.emptyInsets(); myBorder = null }
  private var picked = false

  init {
    isOpaque = false
    add(chevron, BorderLayout.WEST)
    add(name, BorderLayout.CENTER)
    add(tag, BorderLayout.EAST)
  }

  override fun getListCellRendererComponent(list: JList<out ChangeRow>, value: ChangeRow, index: Int, selected: Boolean, focused: Boolean): Component {
    picked = selected
    val small = SimpleTextAttributes.STYLE_SMALLER
    val dim = SimpleTextAttributes(small, J3Colors.dim)
    name.clear()
    tag.clear()
    when (value) {
      is ChangeRow.Folder -> {
        border = JBUI.Borders.empty(3, 6)
        chevron.icon = if (value.open) AllIcons.General.ArrowDown else AllIcons.General.ArrowRight
        chevron.isVisible = true
        name.icon = AllIcons.Nodes.Folder
        name.append(value.label, SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, UIUtil.getListForeground()))
        name.append("  ${value.count}", dim)
      }
      is ChangeRow.File -> {
        // Under the name of its group, as drawn. A file in no group stands under the icons of the groups.
        val grouped = value.folder.isEmpty() && '/' in value.change.path
        border = JBUI.Borders.empty(3, if (grouped) FILE_INDENT else TOP_INDENT, 3, 6)
        chevron.isVisible = false
        name.icon = FileTypeManager.getInstance().getFileTypeByFileName(value.change.path.substringAfterLast('/')).icon
        name.append(value.name, SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, statusColor(value.change.kind) ?: UIUtil.getListForeground()))
        if (value.folder.isNotEmpty()) name.append("  ${value.folder}", SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, J3Colors.dim))
        if (value.viewed) tag.append("✓  ", SimpleTextAttributes(small, J3Colors.tick))
        val (added, removed) = changeCounts(value.change)
        added?.let { tag.append(it, SimpleTextAttributes(small, J3Colors.green)) }
        if (added != null && removed != null) tag.append(" ", dim)
        removed?.let { tag.append(it, SimpleTextAttributes(small, J3Colors.red)) }
        changeWord(value.change)?.let { tag.append(it, dim) }
      }
    }
    return this
  }

  override fun paintComponent(g: java.awt.Graphics) {
    if (picked) {
      val g2 = g.create() as java.awt.Graphics2D
      try {
        g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
        g2.color = J3Colors.selection
        val arc = JBUI.scale(4) * 2
        g2.fillRoundRect(0, 0, width, height, arc, arc)
      }
      finally {
        g2.dispose()
      }
    }
    super.paintComponent(g)
  }

  private companion object {
    val FILE_INDENT get() = 40
    val TOP_INDENT get() = 22

    /** The colour the theme gives a file of this status. */
    fun statusColor(kind: ChangeKind): java.awt.Color? = when (kind) {
      ChangeKind.ADDED -> com.intellij.openapi.vcs.FileStatus.ADDED.color
      ChangeKind.MODIFIED -> com.intellij.openapi.vcs.FileStatus.MODIFIED.color
      ChangeKind.DELETED -> com.intellij.openapi.vcs.FileStatus.DELETED.color
    }
  }
}

/** The bar of the viewed files: 4 px high, [share] of it filled. */
private class ViewedBar : javax.swing.JComponent() {
  var share = 0f

  override fun getPreferredSize() = java.awt.Dimension(JBUI.scale(40), JBUI.scale(4))

  override fun paintComponent(g: java.awt.Graphics) {
    val g2 = g.create() as java.awt.Graphics2D
    try {
      g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
      val arc = height
      g2.color = J3Colors.hover
      g2.fillRoundRect(0, 0, width, height, arc, arc)
      val filled = (width * share).toInt().coerceAtLeast(if (share > 0f) height else 0)
      g2.color = J3Colors.viewedBar
      if (filled > 0) g2.fillRoundRect(0, 0, filled, height, arc, arc)
    }
    finally {
      g2.dispose()
    }
  }
}

/** Which diff the tab wants on screen. [reads] goes up when the folder was read again: the file may differ although its counts do not. */
private data class DiffKey(val threadId: String, val workDir: String, val base: String, val change: FileChange, val reads: Long)

/** The two sides of a diff as read, or why there is none to show. */
private class LoadedDiff(val key: DiffKey, val before: String, val after: String, val problem: String?)

/** The diff that is on screen: comments are made on this one, whatever is selected in the list by then. */
private class ShownDiff(val threadId: String, val workDir: String, val path: String, val before: String, val after: String)

/**
 * The Changes window: the files the thread in front changed, and the diff of the selected one. Both
 * sides of the diff are read-only texts. It follows [threadState]; what was picked per thread is kept in [choices].
 * Made and used on the UI thread; git and the disk are read off it. What it makes ends when it is disposed.
 */
internal class ChangesTab(
  private val project: Project,
  private val threadState: StateFlow<ThreadPanelState?>,
  private val choices: RightPanelController,
  refreshing: StateFlow<Boolean>,
  private val actions: ChangesTabActions,
  private val comments: () -> ReviewComments,
  private val pushes: StateFlow<Map<String, j3.git.PushState>> = MutableStateFlow(emptyMap()),
) : JPanel(BorderLayout()), Disposable {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
  private val counts = SimpleColoredComponent().apply { isOpaque = false; font = JBUI.Fonts.smallFont() }
  private val branchCount = JBLabel().apply { foreground = J3Colors.dim; font = JBUI.Fonts.smallFont() }
  private val summaryLine = JPanel(BorderLayout()).apply {
    isOpaque = false
    add(counts, BorderLayout.WEST)
    add(branchCount, BorderLayout.EAST)
  }

  /** How many of the listed files are viewed, as a bar and a line. Drawn only when a file is viewed, as board 2 has it. */
  private val viewedBar = ViewedBar()
  private val viewedWords = JBLabel().apply { foreground = J3Colors.dim; font = JBUI.Fonts.smallFont() }
  private val viewedPanel = JPanel(BorderLayout(0, JBUI.scale(3))).apply {
    isOpaque = false
    border = JBUI.Borders.empty(0, 12, 8, 12)
    add(viewedBar, BorderLayout.NORTH)
    add(viewedWords, BorderLayout.CENTER)
    isVisible = false
  }

  /** Whether the folder was being read when the window was last filled. */
  private var lastBusy = false

  /** What [summaryLine] says, for whoever checks the window without looking at it. */
  private var summaryText = ""
  private val note = plainText()
  private val rows = CollectionListModel<ChangeRow>()
  private val list = JBList(rows).apply {
    selectionMode = ListSelectionModel.SINGLE_SELECTION
    cellRenderer = ChangeRowView()
    emptyText.text = ""
    border = JBUI.Borders.empty(0, 6)
    // The row draws its own ground, rounded.
    selectionBackground = background
  }

  /** Whether the files are listed in groups, one for each folder. Kept for the application. */
  var grouped: Boolean = com.intellij.ide.util.PropertiesComponent.getInstance().getBoolean(GROUPED_KEY, true)
    private set
  private val listScroll = JBScrollPane(list).apply { border = JBUI.Borders.customLine(JBColor.border(), 1, 0, 1, 0) }
  private val cards = CardLayout()
  private val center = JPanel(cards)
  private val message = plainText().apply { border = JBUI.Borders.empty(14); foreground = UIUtil.getContextHelpForeground() }

  /** The icon buttons above the diff, each with the action of its id. [refreshToolbar] makes them say what [changesActions] says. */
  private val buttons: List<ChangesIconButton> = CHANGES_ACTION_IDS.mapNotNull { id -> ActionManager.getInstance().getAction(id)?.let { ChangesIconButton(id, it) } }
  private val toolbar = JPanel(BorderLayout()).apply {
    border = JBUI.Borders.compound(JBUI.Borders.customLineBottom(JBColor.border()), JBUI.Borders.empty(2, 6))
    fun group(ids: List<String>) = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(2), 0)).apply {
      isOpaque = false
      buttons.filter { it.id in ids }.forEach { add(it) }
    }
    add(group(listOf(CHANGES_PREVIOUS, CHANGES_NEXT, CHANGES_COMMENT, CHANGES_OPEN)), BorderLayout.WEST)
    add(group(listOf(CHANGES_COLLAPSE, CHANGES_OPTIONS)), BorderLayout.EAST)
  }

  /** The keys of the actions of [buttons], as the tooltips say them. Read again each time the window is filled. */
  private var shortcuts: Map<String, String> = emptyMap()
  private val commentTitle = JBLabel().apply { foreground = UIUtil.getContextHelpForeground(); font = JBUI.Fonts.smallFont() }
  private val commentText = JBTextArea(3, 20).apply { lineWrap = true; wrapStyleWord = true }
  private val commentBox = JPanel(BorderLayout(0, JBUI.scale(4)))
  private val status = plainText().apply { foreground = UIUtil.getContextHelpForeground() }
  /** The line about junk files, above the bottom area: how many, and the two links. */
  private val junkWords = JBLabel().apply { foreground = J3Colors.dim; font = JBUI.Fonts.smallFont() }
  private val junkToggleLink = com.intellij.ui.components.ActionLink("") { toggleJunk() }.apply { font = JBUI.Fonts.smallFont() }
  private val junkIgnoreLink = com.intellij.ui.components.ActionLink(j3.changes.JUNK_IGNORE) { ignoreJunk() }.apply { font = JBUI.Fonts.smallFont() }
  private val junkPanel = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
    border = JBUI.Borders.empty(0, 12, 6, 12)
    fun dot() = JBLabel(" · ").apply { foreground = J3Colors.dim; font = JBUI.Fonts.smallFont() }
    add(junkWords)
    add(dot())
    add(junkToggleLink)
    add(dot())
    add(junkIgnoreLink)
    isVisible = false
  }

  /** The lines of a `.gitignore` file that cover the junk of the list that is shown. */
  private var junkLines: List<String> = emptyList()
  private val commitButton = JButton("Commit…", AllIcons.Actions.Commit).apply {
    ClientProperty.put(this, DarculaButtonUI.DEFAULT_STYLE_KEY, true)
    toolTipText = commitTooltip()
  }
  private val pushButton = JButton("Push", AllIcons.Vcs.Push).apply { addActionListener { thread?.threadId?.let { id -> actions.askPush(id) } } }
  private val pushText = plainText()
  private val pushConfirm = JButton("Push now").apply { addActionListener { thread?.threadId?.let { id -> actions.confirmPush(id) } } }
  private val pushDismiss = JButton("Cancel").apply { addActionListener { thread?.threadId?.let { id -> actions.dismissPush(id) } } }
  private val pullRequest = JButton("Create pull request").apply { addActionListener { shownLink?.let { actions.browse(it) } } }
  private val pushButtons = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0))
  private val branchLine = JBLabel().apply { foreground = UIUtil.getContextHelpForeground() }

  /** The pull request page of the push that is shown as done. */
  private var shownLink: String? = null

  private val wanted = MutableStateFlow<DiffKey?>(null)
  private var state: ChangesTabState? = null
  private var thread: ThreadPanelState? = null
  private var shown: ShownDiff? = null
  private var viewer: UnifiedDiffViewer? = null

  /** The comment box is open for these lines of [shown]. */
  private var commenting: CommentLines? = null

  /** True while the list is filled from the state: a selection made then is not the user's. */
  private var filling = false

  /** The thread and the selected file that the list was last filled for. */
  private var filledFor: Pair<String?, String?>? = null

  /** The file as it was, of the last diff read: it does not change while the thread, the commit and the path stay. */
  private var beforeKept: Pair<Triple<String, String, String>, String?>? = null

  // The diff is forced to one column: the panel is narrow. The viewer of this panel reports to viewerCreated.
  private val diff = DiffRequestPanelImpl(project, null, UserDataHolderBase().apply {
    putUserData(DiffUserDataKeysEx.FORCE_DIFF_TOOL, UnifiedDiffTool.INSTANCE)
    putUserData(J3_RIGHT_PANEL) { created -> viewerCreated(created) }
  })

  init {
    Disposer.register(this, diff)
    // j3 draws the toolbar of the diff itself: the header of the platform's panel would show the same buttons again.
    UIUtil.findComponentOfType(diff.component, DiffHeaderToolbarPanel::class.java)?.parent?.isVisible = false
    val top = JPanel(VerticalLayout(JBUI.scale(4))).apply {
      add(summaryLine.apply { border = JBUI.Borders.empty(0, 12, 2, 12) })
      add(viewedPanel)
      add(note.apply { border = JBUI.Borders.empty(0, 12) })
      add(listScroll)
    }
    center.add(message, MESSAGE)
    center.add(diff.component, DIFF)

    commentBox.add(commentTitle, BorderLayout.NORTH)
    commentBox.add(JBScrollPane(commentText), BorderLayout.CENTER)
    commentBox.add(JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0)).apply {
      add(JButton("Add to message").apply { addActionListener { addComment() } })
      add(JButton("Cancel").apply { addActionListener { closeComment() } })
    }, BorderLayout.SOUTH)
    commentBox.isVisible = false
    commitButton.addActionListener { actions.commit() }
    val bottom = JPanel(VerticalLayout(JBUI.scale(6))).apply {
      border = JBUI.Borders.compound(JBUI.Borders.customLineTop(JBColor.border()), JBUI.Borders.empty(8))
      add(commentBox)
      add(status)
      add(JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0)).apply {
        add(commitButton)
        add(pushButton)
      })
      add(pushText)
      add(pushButtons.apply {
        add(pushConfirm)
        add(pullRequest)
        add(pushDismiss)
      })
      add(branchLine)
    }
    add(top, BorderLayout.NORTH)
    add(JPanel(BorderLayout()).apply {
      add(toolbar, BorderLayout.NORTH)
      add(center, BorderLayout.CENTER)
    }, BorderLayout.CENTER)
    add(JPanel(BorderLayout()).apply {
      add(junkPanel, BorderLayout.NORTH)
      add(bottom, BorderLayout.CENTER)
    }, BorderLayout.SOUTH)
    refreshToolbar()

    list.addListSelectionListener { event ->
      if (filling || event.valueIsAdjusting) return@addListSelectionListener
      // A group that is picked changes nothing: the file that is shown stays.
      val picked = list.selectedValue as? ChangeRow.File ?: return@addListSelectionListener
      thread?.threadId?.let { id -> choices.choose(id) { it.copy(selected = picked.change.path, notice = null) } }
    }
    list.addMouseListener(object : java.awt.event.MouseAdapter() {
      override fun mouseClicked(e: java.awt.event.MouseEvent) {
        if (e.button != java.awt.event.MouseEvent.BUTTON1) return
        val at = list.locationToIndex(e.point).takeIf { it >= 0 && list.getCellBounds(it, it)?.contains(e.point) == true } ?: return
        (rows.getElementAt(at) as? ChangeRow.Folder)?.let { toggle(it.key) }
      }
    })
    // A group opens and closes with the arrows, and with Enter and Space, as a folder of a tree does.
    fun onKey(key: Int, act: (ChangeRow.Folder) -> Unit) = list.registerKeyboardAction(
      { (list.selectedValue as? ChangeRow.Folder)?.let(act) }, javax.swing.KeyStroke.getKeyStroke(key, 0), javax.swing.JComponent.WHEN_FOCUSED,
    )
    onKey(java.awt.event.KeyEvent.VK_ENTER) { toggle(it.key) }
    onKey(java.awt.event.KeyEvent.VK_SPACE) { toggle(it.key) }
    onKey(java.awt.event.KeyEvent.VK_LEFT) { if (it.open) toggle(it.key) }
    onKey(java.awt.event.KeyEvent.VK_RIGHT) { if (!it.open) toggle(it.key) }
    list.addMouseListener(object : com.intellij.ui.PopupHandler() {
      override fun invokePopup(comp: Component, x: Int, y: Int) {
        val at = list.locationToIndex(java.awt.Point(x, y)).takeIf { it >= 0 && list.getCellBounds(it, it)?.contains(x, y) == true } ?: return
        val file = rows.getElementAt(at) as? ChangeRow.File ?: return
        list.selectedIndex = at
        val group = com.intellij.openapi.actionSystem.DefaultActionGroup()
        for ((label, act) in rowMenu(file)) group.add(object : com.intellij.openapi.project.DumbAwareAction(label) {
          override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) = act()
        })
        ActionManager.getInstance().createActionPopupMenu(ROW_MENU, group).component.show(comp, x, y)
      }
    })
    addHierarchyListener { event ->
      if (event.changeFlags and java.awt.event.HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) render(threadState.value, lastBusy)
    }
    scope.launch {
      combine(threadState, choices.changes, refreshing, pushes) { thread, _, busy, _ -> thread to busy }.collect { (thread, busy) -> render(thread, busy) }
    }
    scope.launch {
      wanted.collectLatest { key ->
        if (key == null) return@collectLatest
        val place = Triple(key.threadId, key.base, key.change.path)
        val kept = beforeKept?.takeIf { it.first == place }
        // Interruptible: a thread or a file that the tab leaves stops the git command that reads for it.
        val loaded = kotlinx.coroutines.runInterruptible(Dispatchers.IO) { load(key, kept != null, kept?.second) }
        if (loaded.problem == null) beforeKept = place to loaded.before
        show(loaded)
      }
    }
  }

  override fun dispose() {
    scope.cancel()
    viewer = null
    shown = null
    removeAll()
  }

  /** A line for whoever checks the tab without looking at it. */
  fun describe(): String =
    "files=${state?.files?.map { it.path }.orEmpty()} rows=${describeRows()} grouped=$grouped header=[${describeHeader()}] selected=${state?.selected} scope=${state?.scope} scopes=${scopeMenu()?.let { menu -> "${menu.label} of ${menu.entries.map { scopeLabel(it, menu.base) }}" }} summary='$summaryText' " +
    "note=${state?.note} viewed='${viewedWords.text}' bar=${if (viewedPanel.isVisible) "%.2f".format(java.util.Locale.ROOT, viewedBar.share) else "none"} junk='${describeJunk()}' diff=${shown?.path} viewer=${viewer != null} " +
    "push='${pushText.text}' pushButton=${pushButton.isVisible} branch='${branchLine.text}' toolbar=[${describeToolbar()}] " +
    "commit=${if (commitButton.isVisible) "'${commitButton.toolTipText}'" else "hidden"} pushTip='${pushButton.toolTipText}' message='${message.text}' status='${status.text}'"

  /** The icon buttons that are drawn: the action of each without the prefix of its id, whether it can be pressed, and its tooltip. */
  fun describeToolbar(): String = buttons.filter { toolbar.isVisible && it.isVisible }.joinToString(", ") {
    "${it.id.removePrefix("j3.Changes.")} ${if (it.presentation.isEnabled) "on" else "off"} '${it.presentation.text}'"
  }

  /** The rows of the list, each as a word: a group as `[label count]` with `+` when it is closed, a file as its name and counts. */
  fun describeRows(): List<String> = rows.items.map { row ->
    when (row) {
      is ChangeRow.Folder -> "[${row.label} ${row.count}${if (row.open) "" else " +"}]"
      is ChangeRow.File -> listOfNotNull(row.name, if (row.viewed) "✓" else null, changeCounts(row.change).first, changeCounts(row.change).second, changeWord(row.change)).joinToString(" ")
    }
  }

  /** The buttons of the header: the action of each without the prefix of its id, whether it can be pressed, and its tooltip. */
  fun describeHeader(): String = CHANGES_HEADER_IDS.mapNotNull { headerView(it) }.joinToString(", ") { "${it.id.removePrefix("j3.Changes.")} ${if (it.enabled) "on" else "off"} '${it.hover}'" }

  /** The button of the header action [id] as it would be drawn now. Null when it is not drawn. */
  fun headerView(id: String): ActionView? = changesHeaderActions(thread != null, grouped, groupKeys(state?.files.orEmpty()).size).firstOrNull { it.id == id }

  /** Does what the action [id] of the header does. The caller has checked that it can run. */
  fun performHeader(id: String) {
    val now = thread
    when (id) {
      CHANGES_REFRESH -> refresh()
      CHANGES_GROUP -> {
        grouped = !grouped
        com.intellij.ide.util.PropertiesComponent.getInstance().setValue(GROUPED_KEY, grouped, true)
      }
      CHANGES_EXPAND_ALL -> now?.let { choices.choose(it.threadId) { choice -> choice.copy(collapsed = emptySet()) } }
      CHANGES_COLLAPSE_ALL -> now?.let { choices.choose(it.threadId) { choice -> choice.copy(collapsed = groupKeys(state?.files.orEmpty())) } }
    }
    render(threadState.value, lastBusy)
  }

  /** Fills the bar and the line of the viewed files: [viewed] of the [total] files that are listed. */
  private fun showViewed(viewed: Int, total: Int) {
    viewedPanel.isVisible = viewed > 0
    viewedBar.share = j3.review.viewedShare(viewed, total)
    viewedWords.text = if (viewed > 0) j3.review.viewedText(viewed, total) else ""
    viewedBar.repaint()
  }

  /** Marks the file at [path] of the thread that is shown as viewed, or takes the mark back. */
  fun setViewed(path: String, viewed: Boolean) {
    thread?.threadId?.let { actions.setViewed(it, path, viewed) }
  }

  /** The line about junk as it is drawn: its words and its links; empty when it is not drawn. */
  fun describeJunk(): String = if (!junkPanel.isVisible) "" else "${junkWords.text} · ${junkToggleLink.text} · ${junkIgnoreLink.text}"

  /** Fills the line about junk for the list that is shown. */
  private fun showJunk(changes: j3.changes.ThreadChanges?, shown: Boolean) {
    val words = changes?.takeIf { it.problem == null }?.let { j3.changes.junkText(it.junk, shown) }
    junkLines = if (words == null) emptyList() else changes.junkLines
    junkWords.text = words.orEmpty()
    junkToggleLink.text = j3.changes.junkToggle(shown)
    junkPanel.isVisible = words != null
  }

  /** Lists the junk files with the others, or takes them out again. For this thread, until the app ends. */
  fun toggleJunk() {
    val id = thread?.threadId ?: return
    choices.choose(id) { it.copy(showJunk = !it.showJunk) }
    actions.refresh()
  }

  /**
   * Writes the lines that cover the junk into the `.gitignore` file of the thread's folder, off the UI thread, and
   * reads the folder again: git ignores the junk then, and the file itself is a change. Nothing is staged.
   */
  fun ignoreJunk() {
    val now = thread ?: return
    val lines = junkLines.takeIf { it.isNotEmpty() } ?: return
    scope.launch {
      val wrote = withContext(Dispatchers.IO) { j3.changes.addToGitignore(Path.of(now.folder), lines) }
      if (thread?.threadId == now.threadId) status.text = j3.changes.gitignoreNote(wrote)
      actions.refresh()
    }
  }

  private fun toggle(key: String) {
    val id = thread?.threadId ?: return
    choices.choose(id) { it.copy(collapsed = toggled(it.collapsed, key)) }
  }

  /** What the menu of the row of a file offers, in its order: each with what it does. */
  private fun rowMenu(row: ChangeRow.File): List<Pair<String, () -> Unit>> {
    val path = row.change.path
    return listOfNotNull(
      "Open Diff" to { thread?.threadId?.let { id -> choices.choose(id) { it.copy(selected = path, notice = null) } }; Unit },
      // A file that is gone has nothing to open.
      ("Open in Editor" to { openInEditor(path) }).takeIf { row.change.kind != ChangeKind.DELETED },
      (if (row.viewed) "Mark as Not Viewed" else "Mark as Viewed") to { setViewed(path, !row.viewed) },
      "Copy Path" to { thread?.let { com.intellij.openapi.ide.CopyPasteManager.getInstance().setContents(java.awt.datatransfer.StringSelection(Path.of(it.folder, path).toString())) }; Unit },
    )
  }

  /** The labels of the menu of the row of [path], for whoever checks the window without looking at it. */
  fun describeRowMenu(path: String): List<String> = rows.items.filterIsInstance<ChangeRow.File>().firstOrNull { it.change.path == path }?.let { row -> rowMenu(row).map { it.first } }.orEmpty()

  /** For the dev command that tries the comment out: selects all of the diff, opens the box and adds [text]. */
  fun commentOnAll(text: String) {
    viewer?.let { editorOf(it).selectionModel.setSelection(0, editorOf(it).document.textLength) }
    refreshToolbar()
    openComment()
    commentText.text = text
    addComment()
  }

  /** The scope drop-down of the header, for the thread that is shown. Null when there is none: no thread, or one with no repository. */
  fun scopeMenu(): ScopeMenu? = thread?.let { scopeMenu(choices.choiceOf(it.threadId).scope, it.turnSnapshot, it.branchBase) }

  /** The scope that is shown now. */
  fun scopeShownNow(): ChangeScope? = thread?.let { scopeShown(choices.choiceOf(it.threadId).scope, it.turnSnapshot, it.branchBase) }

  /** Reads the folder of the thread in front again. */
  fun refresh() = actions.refresh()

  /** Fills the line under the header. */
  private fun showSummary(summary: ChangesSummary?, busy: Boolean) {
    counts.clear()
    val dim = SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, J3Colors.dim)
    if (summary != null) {
      counts.append(summary.files, dim)
      summary.added?.let { counts.append("  $it", SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, J3Colors.green)) }
      summary.removed?.let { counts.append("  $it", SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, J3Colors.red)) }
    }
    if (busy) counts.append(if (summary == null) "refreshing…" else "  refreshing…", dim)
    branchCount.text = summary?.branch.orEmpty()
    summaryText = listOfNotNull(summary?.files, summary?.added, summary?.removed, if (busy) "refreshing…" else null, summary?.branch).joinToString(" ")
    summaryLine.isVisible = summary != null || busy
  }

  fun pickScope(scope: ChangeScope) {
    val id = thread?.threadId ?: return
    choices.choose(id) { it.copy(scope = scope, notice = null) }
    // The other scope may not be read yet.
    actions.refresh()
  }

  /** Shows where the push of the thread is, with the buttons that fit: every line names the branch, the remote and its address. */
  private fun showPush(now: ThreadPanelState?) {
    val line = now?.let { pushLine(pushes.value[it.threadId] ?: j3.git.PushState.Idle) }
    val running = now != null && pushes.value[now.threadId] is j3.git.PushState.Running
    // Only a thread with a branch of its own is pushed.
    pushButton.isVisible = now?.branch != null
    pushButton.isEnabled = !running
    pushButton.toolTipText = pushTooltip(running)
    pushText.text = line?.text.orEmpty()
    pushText.isVisible = line != null
    pushText.foreground = if (line?.problem == true) J3Colors.red else UIUtil.getLabelForeground()
    pushConfirm.isVisible = line?.confirm == true
    shownLink = line?.link
    pullRequest.isVisible = line?.link != null
    pushDismiss.isVisible = line?.dismiss != null
    pushDismiss.text = line?.dismiss ?: "Close"
    pushButtons.isVisible = line != null && (line.confirm || line.dismiss != null || line.link != null)
    branchLine.text = j3.git.branchStateText(now?.branchState)
    branchLine.isVisible = branchLine.text.isNotEmpty()
  }

  private fun render(thread: ThreadPanelState?, busy: Boolean) {
    lastBusy = busy
    val before = this.thread
    this.thread = thread?.takeIf { !it.scratch }
    val now = this.thread
    showPush(now)
    if (before?.threadId != now?.threadId) {
      // Nothing of the thread that was shown stays: its diff, its comment and its lines go.
      clearDiff("")
      status.text = ""
      beforeKept = null
    }
    if (now == null) {
      state = null
      fill(emptyList(), null)
      showSummary(null, false)
      showJunk(null, false)
      showViewed(0, 0)
      note.text = ""
      note.isVisible = false
      commitButton.isVisible = false
      wanted.value = null
      clearDiff(j3.ui.windows.changesEmptyText(thread != null, thread?.scratch == true).orEmpty())
      return
    }
    val choice = choices.choiceOf(now.threadId)
    val scope = scopeShown(choice.scope, now.turnSnapshot, now.branchBase)
    val changes = when (scope) {
      ChangeScope.SINCE_START -> now.sinceStart
      ChangeScope.THIS_TURN -> now.thisTurn
      ChangeScope.UNCOMMITTED -> now.uncommitted
      ChangeScope.BRANCH -> now.branchScope
    }
    val state = changesTabState(scope, changes, choice.selected, choice.notice, now.branchBase)
    this.state = state
    showSummary(changesSummary(state.scope, changes, now.sinceStart), busy || changes == null)
    note.text = state.note.orEmpty()
    note.isVisible = state.note != null
    note.foreground = if (state.problem) J3Colors.red else UIUtil.getContextHelpForeground()
    fill(changeTree(state.files, grouped, choice.collapsed, now.viewed), state.selected)
    showViewed(state.files.count { it.path in now.viewed }, state.files.size)
    showJunk(changes, choice.showJunk)
    commitButton.isVisible = true
    val change = state.files.firstOrNull { it.path == state.selected }
    val base = changes?.base
    if (change == null || base == null) {
      wanted.value = null
      clearDiff(if (changes == null) "" else "No file is selected.")
    }
    else {
      // A hidden window reads no file: the diff is read when the window is back on screen.
      wanted.value = j3.ui.windows.diffWanted(isShowing, DiffKey(now.threadId, now.folder, base, change, now.folderReads))
    }
    shortcuts = changesShortcuts(CHANGES_ACTION_IDS)
    refreshToolbar()
    revalidate()
    repaint()
  }

  /** Puts [wanted] into the list. The row of the [selected] file is picked, unless a group is: that one stays picked. */
  private fun fill(wanted: List<ChangeRow>, selected: String?) {
    filling = true
    try {
      val group = (list.selectedValue as? ChangeRow.Folder)?.key
      // Another thread, or another file asked for: the group the user stood on gives way.
      val place = thread?.threadId to selected
      val navigated = place != filledFor
      filledFor = place
      if (rows.items != wanted) rows.replaceAll(wanted)
      val at = pickedRow(wanted, group, selected, navigated)
      if (at < 0) list.clearSelection() else if (list.selectedIndex != at) list.selectedIndex = at
      list.visibleRowCount = wanted.size.coerceIn(1, MAX_ROWS)
      listScroll.isVisible = wanted.isNotEmpty()
    }
    finally {
      filling = false
    }
  }

  /** Reads both sides of the diff. [beforeText] is the file as it was when it [beforeKnown] already. Off the UI thread. */
  private fun load(key: DiffKey, beforeKnown: Boolean, beforeText: String?): LoadedDiff {
    val change = key.change
    val name = change.path.substringAfterLast('/')
    fun problem(text: String) = LoadedDiff(key, "", "", text)
    if (change.binary) return problem("$name is a binary file, so it cannot be shown as a text diff.")
    val before = when {
      change.kind == ChangeKind.ADDED -> ""
      beforeKnown -> beforeText
      else -> ChangesReader().before(key.workDir, key.base, change.path)
    } ?: return problem("$name is too large to show as a text diff, or was binary before.")
    if (change.kind == ChangeKind.DELETED) return LoadedDiff(key, before, "", null)
    // The path is git's: a link is shown as the place it names, and a file only when it is inside the thread's folder.
    val now = changedText(Path.of(key.workDir), change.path) ?: return problem("${change.path} is not inside the thread's folder, so it is not shown.")
    return when (val text = now) {
      is FileText.Text -> LoadedDiff(key, before, text.text, null)
      FileText.TooLarge -> problem("$name is too large to show as a text diff.")
      FileText.Binary -> problem("$name is a binary file, so it cannot be shown as a text diff.")
      FileText.Missing -> problem("$name can no longer be found.")
    }
  }

  private fun show(loaded: LoadedDiff) {
    val key = loaded.key
    // Asked for by a thread or a file that the tab has left since.
    if (wanted.value != key) return
    if (loaded.problem != null) {
      clearDiff(loaded.problem)
      return
    }
    val current = shown
    // The same two texts: the diff stays as it is, with its scroll position and its selection.
    if (current != null && current.threadId == key.threadId && current.path == key.change.path && current.before == loaded.before && current.after == loaded.after) return
    closeComment()
    val name = key.change.path.substringAfterLast('/')
    val type = FileTypeManager.getInstance().getFileTypeByFileName(name)
    val contents = DiffContentFactory.getInstance()
    val absolute = Path.of(key.workDir, key.change.path).toString()
    fun side(text: String) = contents.create(project, text, type).also {
      it.document.putUserData(J3_DIFF_PATH, absolute)
      it.document.putUserData(J3_DIFF_THREAD, key.threadId)
    }
    val scopeStart = when (state?.scope) {
      ChangeScope.UNCOMMITTED -> "Last commit"
      ChangeScope.THIS_TURN -> "Before this turn"
      // The branch and the commit that both branches have, as its short id.
      ChangeScope.BRANCH -> listOfNotNull(thread?.branchBase, key.base.take(j3.ui.panel.SHORT_ID)).joinToString(" · ")
      else -> "When the thread started"
    }
    val leftTitle = if (key.change.kind == ChangeKind.ADDED) "New file" else scopeStart
    val rightTitle = if (key.change.kind == ChangeKind.DELETED) "Deleted" else "Now"
    viewer = null
    shown = ShownDiff(key.threadId, key.workDir, key.change.path, loaded.before, loaded.after)
    diff.setRequest(SimpleDiffRequest(key.change.path, side(loaded.before), side(loaded.after), leftTitle, rightTitle))
    cards.show(center, DIFF)
    refreshToolbar()
  }

  /** Takes the diff off the screen and says [text] in its place. */
  private fun clearDiff(text: String) {
    closeComment()
    if (shown != null) diff.setRequest(null)
    shown = null
    viewer = null
    message.text = text
    cards.show(center, MESSAGE)
    refreshToolbar()
  }

  private fun viewerCreated(created: FrameDiffTool.DiffViewer) {
    val unified = created as? UnifiedDiffViewer
    viewer = unified
    // What the buttons can do follows the selection, the caret and the changes the viewer has found.
    unified?.let { editorOf(it) }?.let { editor ->
      editor.selectionModel.addSelectionListener(object : SelectionListener {
        override fun selectionChanged(e: SelectionEvent) = refreshToolbar()
      })
      editor.caretModel.addCaretListener(object : CaretListener {
        override fun caretPositionChanged(event: CaretEvent) = refreshToolbar()
      })
    }
    unified?.addListener(object : DiffViewerListener() {
      override fun onAfterRediff() = refreshToolbar()
    })
    refreshToolbar()
  }

  /** The viewer of the diff that is on screen, or null. */
  private fun liveViewer(): UnifiedDiffViewer? = viewer?.takeIf { !it.isDisposed && shown != null }

  /** What the toolbar depends on, as it is now. */
  private fun actionsState(): ChangesActionsState {
    val unified = liveViewer()
    val steps = unified?.differenceIterable
    val selected = state?.selected
    return ChangesActionsState(
      thread = thread != null, selected = selected, deleted = state?.files?.firstOrNull { it.path == selected }?.kind == ChangeKind.DELETED,
      diff = unified != null, lines = commenting ?: selectedLines(), commenting = commenting != null,
      previous = steps?.canGoPrev() == true, next = steps?.canGoNext() == true, collapsed = unified?.textSettings?.isExpandByDefault == false,
    )
  }

  /** The button of the action [id] as it would be drawn now. Null when it is not drawn. */
  fun actionView(id: String): ActionView? = changesActions(actionsState(), shortcuts).firstOrNull { it.id == id }

  /** Whether [focused] is where the user types a comment. */
  fun isTyping(focused: Component?): Boolean = focused != null && SwingUtilities.isDescendingFrom(focused, commentBox)

  /** Does what the action [id] of the toolbar does. The caller has checked that it can run. */
  fun perform(id: String) {
    when (id) {
      CHANGES_PREVIOUS -> liveViewer()?.differenceIterable?.takeIf { it.canGoPrev() }?.goPrev()
      CHANGES_NEXT -> liveViewer()?.differenceIterable?.takeIf { it.canGoNext() }?.goNext()
      CHANGES_COMMENT -> openComment()
      CHANGES_OPEN -> openInEditor()
      CHANGES_COLLAPSE -> liveViewer()?.let { unified ->
        // As the platform's own button does it: the choice is kept for the next diff, and this diff follows it now.
        val expand = !unified.textSettings.isExpandByDefault
        unified.textSettings.isExpandByDefault = expand
        unified.foldingModel.expandAll(expand)
      }
      CHANGES_OPTIONS -> showOptions()
    }
    refreshToolbar()
  }

  /** The platform's menu of how the diff is compared and drawn, under its button. */
  private fun showOptions() {
    val unified = liveViewer() ?: return
    val group = unified.createRightToolbarActions().filterIsInstance<ActionGroup>().firstOrNull() ?: return
    val context = DataManager.getInstance().getDataContext(editorOf(unified).contentComponent)
    val popup = JBPopupFactory.getInstance().createActionGroupPopup(null, group, context, JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, true)
    buttons.firstOrNull { it.id == CHANGES_OPTIONS && it.isShowing }?.let { popup.showUnderneathOf(it) } ?: popup.showInCenterOf(this)
  }

  private fun refreshToolbar() {
    val views = changesActions(actionsState(), shortcuts)
    for (button in buttons) {
      val view = views.firstOrNull { it.id == button.id }
      button.isVisible = view != null
      view?.let { button.show(it) }
    }
    toolbar.isVisible = views.isNotEmpty()
  }

  /** The viewer's editor as a plain editor. */
  private fun editorOf(unified: UnifiedDiffViewer): com.intellij.openapi.editor.Editor = unified.editor

  /** The lines of the file that are selected in the diff, or null. */
  private fun selectedLines(): CommentLines? {
    val unified = viewer?.takeIf { !it.isDisposed && shown != null } ?: return null
    val selection = editorOf(unified).selectionModel
    if (!selection.hasSelection()) return null
    val document = editorOf(unified).document
    val first = document.getLineNumber(selection.selectionStart)
    var last = document.getLineNumber(selection.selectionEnd)
    // A selection that ends at the start of a line does not include that line.
    if (last > first && selection.selectionEnd == document.getLineStartOffset(last)) last--
    return commentLines((first..last).map { line -> unified.transferLineFromOnesideStrict(Side.LEFT, line) to unified.transferLineFromOnesideStrict(Side.RIGHT, line) })
  }

  private fun openComment() {
    val lines = selectedLines() ?: return
    commenting = lines
    commentTitle.text = commentRange(lines.first + 1, lines.last + 1) + if (lines.now) "" else " (as it was)"
    commentText.text = ""
    commentBox.isVisible = true
    status.text = ""
    refreshToolbar()
    revalidate()
    commentText.requestFocusInWindow()
  }

  private fun closeComment() {
    if (commenting == null && !commentBox.isVisible) return
    commenting = null
    commentText.text = ""
    commentBox.isVisible = false
    refreshToolbar()
    revalidate()
  }

  /** Adds the comment to the thread whose diff is on screen, as "Comment for Agent…" does. It goes out with the next message. */
  private fun addComment() {
    val lines = commenting ?: return
    val on = shown ?: return
    val text = commentText.text.trim()
    if (text.isEmpty()) return
    val target = commentTarget(
      filePath = null, taggedPath = Path.of(on.workDir, on.path).toString(), workDir = on.workDir,
      startLine = lines.first, endLine = lines.last, endColumn = 1, hasSelection = true, documentText = if (lines.now) on.after else on.before,
    )
    closeComment()
    if (target == null) {
      status.text = "These lines cannot be commented."
      return
    }
    scope.launch {
      val saved = withContext(Dispatchers.IO) { runCatching { comments().add(on.threadId, target.path, target.startLine, target.endLine, target.quote, text) }.isSuccess }
      // Said only while the tab still shows that thread.
      if (thread?.threadId == on.threadId) status.text = if (saved) "Added. It goes to the agent with your next message." else "The comment could not be saved."
    }
  }

  /** Opens the file at [path] itself in the editor area, where it can be edited: the selected file when none is given. */
  private fun openInEditor(path: String? = state?.selected) {
    val now = thread ?: return
    if (path == null) return
    scope.launch {
      val opened = openInEditor(project, now.folder, path) { thread?.threadId == now.threadId && thread?.folder == now.folder }
      if (!opened && thread?.threadId == now.threadId) status.text = "$path cannot be opened: it is gone, or it is not inside the thread's folder."
    }
  }

  private companion object {
    const val MESSAGE = "message"
    const val DIFF = "diff"
    const val MAX_ROWS = 8
    const val GROUPED_KEY = "j3.changes.grouped"
    const val ROW_MENU = "j3.Changes.RowMenu"
  }
}
