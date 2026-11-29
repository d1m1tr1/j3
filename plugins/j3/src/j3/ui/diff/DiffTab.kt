package j3.ui.diff

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.FrameDiffTool
import com.intellij.diff.impl.DiffRequestPanelImpl
import com.intellij.diff.impl.ui.DiffHeaderToolbarPanel
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.tools.fragmented.UnifiedDiffTool
import com.intellij.diff.tools.fragmented.UnifiedDiffViewer
import com.intellij.diff.tools.simple.SimpleDiffTool
import com.intellij.diff.tools.simple.SimpleDiffViewer
import com.intellij.diff.tools.util.PrevNextDifferenceIterable
import com.intellij.diff.tools.util.base.DiffViewerBase
import com.intellij.diff.tools.util.base.DiffViewerListener
import com.intellij.diff.tools.util.base.IgnorePolicy
import com.intellij.diff.tools.util.base.TextDiffSettingsHolder.TextDiffSettings
import com.intellij.diff.util.DiffUserDataKeysEx
import com.intellij.diff.util.Side
import com.intellij.ide.DataManager
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.SelectionEvent
import com.intellij.openapi.editor.event.SelectionListener
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import j3.changes.ChangeKind
import j3.changes.FileChange
import j3.review.commentTarget
import j3.sessions.ThreadSessions
import j3.threads.ThreadState
import j3.ui.J3Colors
import j3.ui.chat.J3_DIFF_PATH
import j3.ui.chat.J3_DIFF_THREAD
import j3.ui.panel.ThreadPanelController
import j3.ui.panel.ThreadPanelState
import j3.ui.right.ActionView
import j3.ui.right.CHANGES_ACTION_IDS
import j3.ui.right.CHANGES_COLLAPSE
import j3.ui.right.CHANGES_COMMENT
import j3.ui.right.CHANGES_NEXT
import j3.ui.right.CHANGES_OPEN
import j3.ui.right.CHANGES_OPTIONS
import j3.ui.right.CHANGES_PREVIOUS
import j3.ui.right.ChangeScope
import j3.ui.right.ChangesActionsState
import j3.ui.right.ChangesIconButton
import j3.ui.right.CommentLines
import j3.ui.right.J3_RIGHT_PANEL
import j3.ui.right.changeTree
import j3.ui.right.changesActions
import j3.ui.right.changesGrouped
import j3.ui.right.changesShortcuts
import j3.ui.right.commentLines
import j3.ui.right.commentRange
import j3.ui.right.groupOf
import j3.ui.right.openInEditor
import j3.ui.right.plainText
import j3.ui.right.scopeLabel
import j3.ui.right.scopeShown
import j3.ui.right.scopesFor
import j3.ui.windows.HeaderChoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Component
import java.awt.FlowLayout
import java.awt.GridLayout
import java.nio.file.Path
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities

/** The diff that is on screen: comments are made on this one, whatever is chosen by then. */
private class ShownDiff(val threadId: String, val workDir: String, val path: String, val before: String, val after: String)

/**
 * The diff of a thread as an editor tab, as board 2 draws it: a toolbar, a label over each side, the two sides of
 * the file that is chosen in Changes, and a footer. Both sides are read-only texts. The tab follows what is chosen
 * for its own thread and nothing else: with no diff to show it says a plain sentence.
 * Made and used on the UI thread; git and the disk are read off it. What it makes ends when it is disposed.
 */
internal class DiffTab(private val project: Project, private val file: DiffTabFile) : JPanel(BorderLayout()), Disposable {
  val threadId: String get() = file.threadId

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
  private val controller = project.service<ThreadPanelController>()
  private val sessions = ThreadSessions.getInstance()

  /** The six actions of the diff, each with the action of its id. [refreshToolbar] makes them say what [changesActions] says. */
  private val buttons: List<ChangesIconButton> = CHANGES_ACTION_IDS.mapNotNull { id -> ActionManager.getInstance().getAction(id)?.let { ChangesIconButton(id, it) } }
  private var shortcuts: Map<String, String> = emptyMap()
  private val position = JBLabel().apply { foreground = J3Colors.dim; font = JBUI.Fonts.smallFont(); border = JBUI.Borders.emptyRight(8) }
  private val scopeChoice = HeaderChoice { showScopes(it) }.apply { toolTipText = "Which changes are compared" }
  private val layoutPick = Segmented(DiffLayout.entries.map { it.label }) { pickLayout(DiffLayout.entries[it]) }.apply { toolTipText = "How the two sides are laid out" }
  private val whitespace = OutlineButton("Ignore whitespace", small = true).apply {
    toolTipText = "Hide whitespace-only changes"
    addActionListener { ignoreWhitespace(!on) }
  }
  private val viewedBox = JBCheckBox("Viewed").apply {
    isOpaque = false
    font = JBUI.Fonts.smallFont()
    foreground = J3Colors.soft
    addActionListener { if (!filling) path?.let { controller.setViewed(threadId, it, isSelected) } }
  }
  private val toolbar = JPanel(BorderLayout()).apply {
    border = JBUI.Borders.compound(JBUI.Borders.customLineBottom(J3Colors.hover), JBUI.Borders.empty(1, 6))
    fun icons(ids: List<String>, into: JPanel) = buttons.filter { it.id in ids }.forEach { into.add(it) }
    // The left part takes the room that is there and goes on in a second line in a narrow tab, as the board's row does.
    add(JPanel(com.intellij.util.ui.WrapLayout(FlowLayout.LEFT, JBUI.scale(4), JBUI.scale(4))).apply {
      isOpaque = false
      icons(listOf(CHANGES_PREVIOUS, CHANGES_NEXT), this)
      add(position)
      add(scopeChoice)
      add(layoutPick)
      add(whitespace)
    }, BorderLayout.CENTER)
    add(JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(4), JBUI.scale(4))).apply {
      isOpaque = false
      icons(listOf(CHANGES_COMMENT, CHANGES_OPEN, CHANGES_COLLAPSE, CHANGES_OPTIONS), this)
      add(viewedBox)
    }, BorderLayout.EAST)
  }

  private fun sideLabel() = JBLabel().apply { foreground = J3Colors.dim; font = JBUI.Fonts.smallFont() }
  private val leftLabel = sideLabel()
  private val rightLabel = sideLabel()
  private val oneLabel = sideLabel()
  private val labelCards = CardLayout()
  private val labels = JPanel(labelCards).apply {
    border = JBUI.Borders.compound(JBUI.Borders.customLineBottom(J3Colors.hover), JBUI.Borders.empty(4, 10))
    add(JPanel(GridLayout(1, 2, JBUI.scale(10), 0)).apply { isOpaque = false; add(leftLabel); add(rightLabel) }, DiffLayout.SIDE_BY_SIDE.name)
    add(oneLabel, DiffLayout.UNIFIED.name)
  }

  private val cards = CardLayout()
  private val center = JPanel(cards)
  private val message = plainText().apply { border = JBUI.Borders.empty(14); foreground = UIUtil.getContextHelpForeground() }
  private val diffHolder = JPanel(BorderLayout())

  private val commentTitle = JBLabel().apply { foreground = J3Colors.markText; font = JBUI.Fonts.smallFont() }
  private val commentText = JBTextArea(2, 20).apply { lineWrap = true; wrapStyleWord = true }
  private val commentBox = JPanel(BorderLayout(0, JBUI.scale(6))).apply {
    border = JBUI.Borders.empty(8, 10)
    add(commentTitle, BorderLayout.NORTH)
    add(JBScrollPane(commentText), BorderLayout.CENTER)
    add(JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0)).apply {
      isOpaque = false
      add(OutlineButton("Add to message", main = true).apply { toolTipText = "Attach to the next message"; addActionListener { addComment() } })
      add(OutlineButton("Cancel", bare = true).apply { addActionListener { closeComment() } })
    }, BorderLayout.SOUTH)
    isVisible = false
  }

  private val status = JBLabel().apply { foreground = J3Colors.dim; font = JBUI.Fonts.smallFont() }
  private val nextFileButton = OutlineButton("Next file").apply { addActionListener { goToFile(forward = true) } }
  private val footerLeft = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0)).apply { isOpaque = false; add(status) }
  private val footerRight = JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(8), 0)).apply { isOpaque = false; add(nextFileButton) }
  private val footer = JPanel(BorderLayout()).apply {
    border = JBUI.Borders.compound(JBUI.Borders.customLineTop(J3Colors.hover), JBUI.Borders.empty(8, 12))
    add(footerLeft, BorderLayout.WEST)
    add(footerRight, BorderLayout.EAST)
  }

  /** How the two sides are laid out. Kept for the application. */
  private var layoutNow = diffLayout(PropertiesComponent.getInstance().getValue(LAYOUT_KEY))

  /** How this tab compares: its own, so the diffs of the platform and of other tabs keep theirs. */
  private val settings = TextDiffSettings()
  private var panel: DiffRequestPanelImpl? = null

  private val wanted = MutableStateFlow<DiffKey?>(null)
  private var thread: ThreadPanelState? = null
  private var shownScope: ChangeScope = ChangeScope.SINCE_START
  private var path: String? = null
  private var change: FileChange? = null
  private var files: List<FileChange> = emptyList()
  private var shown: ShownDiff? = null
  private var loaded: LoadedDiff? = null
  private var viewer: DiffViewerBase? = null

  /** The comment box is open for these lines of [shown]. */
  private var commenting: CommentLines? = null

  /** True while the controls are filled from the state: a change made then is not the user's. */
  private var filling = false

  /** The file as it was, of the last diff read: it does not change while the thread, the commit and the path stay. */
  private var beforeKept: Pair<Triple<String, String, String>, String?>? = null

  init {
    makePanel()
    center.add(message, MESSAGE)
    center.add(diffHolder, DIFF)
    add(JPanel(BorderLayout()).apply {
      add(toolbar, BorderLayout.NORTH)
      add(labels, BorderLayout.SOUTH)
    }, BorderLayout.NORTH)
    add(JPanel(BorderLayout()).apply {
      add(center, BorderLayout.CENTER)
      add(commentBox, BorderLayout.SOUTH)
    }, BorderLayout.CENTER)
    add(footer, BorderLayout.SOUTH)
    layoutPick.picked = layoutNow.ordinal
    labelCards.show(labels, layoutNow.name)
    clearDiff("")

    addHierarchyListener { event ->
      if (event.changeFlags and java.awt.event.HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) {
        // The list of the scope is read for a diff tab that is on screen, also while Changes is hidden.
        controller.diffTabShown(threadId, isShowing)
        render()
      }
    }
    scope.launch {
      combine(controller.state, controller.right.changes, sessions.store.revision) { _, _, _ -> }.collect { render() }
    }
    scope.launch {
      wanted.collectLatest { key ->
        if (key == null) return@collectLatest
        val place = Triple(key.threadId, key.base, key.change.path)
        val kept = beforeKept?.takeIf { it.first == place }
        // Interruptible: a file that the tab leaves stops the git command that reads for it.
        val read = kotlinx.coroutines.runInterruptible(Dispatchers.IO) { loadDiff(key, kept != null, kept?.second) }
        if (read.problem == null) beforeKept = place to read.before
        show(read)
      }
    }
  }

  override fun dispose() {
    controller.diffTabShown(threadId, false)
    scope.cancel()
    panel?.let { Disposer.dispose(it) }
    panel = null
    viewer = null
    shown = null
    removeAll()
  }

  /** Where the focus goes when the tab comes to the front. */
  fun focusTarget(): JComponent? = panel?.preferredFocusedComponent ?: this

  /** A new panel of the platform for the layout that is picked. Its own toolbar is hidden: j3 draws the toolbar. */
  private fun makePanel() {
    panel?.let { Disposer.dispose(it) }
    viewer = null
    val made = DiffRequestPanelImpl(project, null, UserDataHolderBase().apply {
      putUserData(DiffUserDataKeysEx.FORCE_DIFF_TOOL, if (layoutNow == DiffLayout.UNIFIED) UnifiedDiffTool.INSTANCE else SimpleDiffTool.INSTANCE)
      putUserData(TextDiffSettings.KEY, settings)
      putUserData(J3_RIGHT_PANEL) { created -> viewerCreated(created) }
    })
    UIUtil.findComponentOfType(made.component, DiffHeaderToolbarPanel::class.java)?.parent?.isVisible = false
    panel = made
    diffHolder.removeAll()
    diffHolder.add(made.component, BorderLayout.CENTER)
    diffHolder.revalidate()
  }

  /** A line for whoever checks the tab without looking at it. */
  fun describe(): String =
    "title='${file.title}' position='${position.text}' scope='${scopeChoice.text}' layout=${layoutNow.label} whitespace=${whitespace.on} " +
    "labels=${if (layoutNow == DiffLayout.UNIFIED) "'${oneLabel.text}'" else "'${leftLabel.text}' | '${rightLabel.text}'"} viewed=${viewedBox.isSelected} " +
    "diff=${shown?.path} viewer=${viewer?.javaClass?.simpleName} platformToolbar=${platformToolbarShown()} message='${message.text}' " +
    "toolbar=[${describeToolbar()}] footer=[${describeFooter()}] status='${status.text}' comment=${if (commentBox.isVisible) "'${commentTitle.text}'" else "closed"}"

  /** The icon buttons that are drawn: the action of each without the prefix of its id, whether it can be pressed, and its tooltip. */
  fun describeToolbar(): String = buttons.filter { it.isVisible }.joinToString(", ") {
    "${it.id.removePrefix("j3.Changes.")} ${if (it.presentation.isEnabled) "on" else "off"} '${it.presentation.text}'"
  }

  /** The controls of the footer that are drawn, with what each says under the pointer. */
  fun describeFooter(): String = (footerLeft.components + footerRight.components).filter { it.isVisible }.mapNotNull { part ->
    when (part) {
      is OutlineButton -> "${part.text} ${if (part.isEnabled) "on" else "off"} '${part.toolTipText}'"
      is JBLabel -> part.text.takeIf { it.isNotEmpty() }?.let { "'$it'" }
      else -> null
    }
  }.joinToString(", ")

  /** Whether the toolbar of the platform's own panel is on screen. j3 hides it. */
  private fun platformToolbarShown(): Boolean = panel?.let { UIUtil.findComponentOfType(it.component, DiffHeaderToolbarPanel::class.java)?.parent?.isVisible } == true

  private fun render() {
    val record = sessions.store.get(threadId)
    val state = controller.state.value?.takeIf { it.threadId == threadId && !it.scratch }
    val choice = controller.right.choiceOf(threadId)
    val settled = record?.state == ThreadState.SETTLED
    if (record == null || settled) {
      thread = null
      files = emptyList()
      change = null
      path = choice.selected
      file.shownPath = null
      wanted.value = null
      clearDiff(diffTabSentence(record != null, settled, path, read = false, problem = null, listed = false).orEmpty())
      fillControls(null, null)
      return
    }
    // The windows are about another thread just now: what this tab shows of its own thread stays as it is.
    if (state == null) return
    thread = state
    val scopeNow = scopeShown(choice.scope, state.turnSnapshot, state.branchBase)
    val changes = when (scopeNow) {
      ChangeScope.SINCE_START -> state.sinceStart
      ChangeScope.THIS_TURN -> state.thisTurn
      ChangeScope.UNCOMMITTED -> state.uncommitted
      ChangeScope.BRANCH -> state.branchScope
    }
    shownScope = scopeNow
    path = choice.selected
    files = changes?.takeIf { it.problem == null }?.files.orEmpty()
    change = files.firstOrNull { it.path == path }
    file.shownPath = path
    val sentence = diffTabSentence(true, false, path, read = changes != null, problem = changes?.problem, listed = change != null)
    val found = change
    val base = changes?.base
    if (sentence != null || found == null || base == null) {
      wanted.value = null
      // While the list is read again, the diff of the same file stays; any other sentence takes it off the screen.
      if (!(sentence == "" && shown?.path == path)) clearDiff(sentence.orEmpty())
    }
    else {
      // A hidden tab reads no file: the diff is read when the tab is back on screen.
      wanted.value = if (isShowing) DiffKey(threadId, state.folder, base, found, state.folderReads) else null
    }
    fillControls(state, changes?.base)
  }

  /** Fills the toolbar, the labels and the footer for what the tab shows now. */
  private fun fillControls(state: ThreadPanelState?, baseId: String?) {
    filling = true
    try {
      val found = change
      project.service<DiffTabs>().retitle(file, diffTabTitle(shownScope, path))
      scopeChoice.text = scopeLabel(shownScope, state?.branchBase)
      scopeChoice.isEnabled = state != null
      scopeChoice.isVisible = state != null
      viewedBox.isVisible = found != null
      viewedBox.isSelected = found != null && state != null && found.path in state.viewed
      val both = if (found == null || state == null) "" to ""
      else revisionLabels(shownScope, found.kind, state.branchBase, baseId, state.branch ?: state.headBranch, state.head, uncommitted = !found.committed)
      leftLabel.text = both.first
      rightLabel.text = both.second
      oneLabel.text = if (found == null) "" else unifiedLabel(both)
      labels.isVisible = found != null
      val next = nextFile(rows(), path, forward = true)
      nextFileButton.isEnabled = next != null
      nextFileButton.isVisible = state != null
      val key = changesShortcuts(listOf(NEXT_FILE))[NEXT_FILE]
      nextFileButton.text = listOfNotNull("Next file", key).joinToString(" ")
      nextFileButton.toolTipText = when {
        next != null -> "Next changed file" + (key?.let { " ($it)" } ?: "")
        else -> "Next file: this is the last changed file"
      }
    }
    finally {
      filling = false
    }
    shortcuts = changesShortcuts(CHANGES_ACTION_IDS)
    refreshToolbar()
    revalidate()
    repaint()
  }

  /** The rows of Changes with every group open: the order of the files. */
  private fun rows() = changeTree(files, changesGrouped(), emptySet(), emptySet())

  private fun show(read: LoadedDiff) {
    val key = read.key
    // Asked for by a file that the tab has left since.
    if (wanted.value != key) return
    if (read.problem != null) {
      clearDiff(read.problem)
      return
    }
    val current = shown
    // The same two texts: the diff stays as it is, with its scroll position and its selection.
    if (current != null && current.threadId == key.threadId && current.path == key.change.path && current.before == read.before && current.after == read.after) return
    closeComment()
    shown = ShownDiff(key.threadId, key.workDir, key.change.path, read.before, read.after)
    loaded = read
    request(read)
  }

  /** Gives the two texts of [read] to the panel of the platform. */
  private fun request(read: LoadedDiff) {
    val key = read.key
    val type = FileTypeManager.getInstance().getFileTypeByFileName(key.change.path.substringAfterLast('/'))
    val contents = DiffContentFactory.getInstance()
    val absolute = Path.of(key.workDir, key.change.path).toString()
    fun side(text: String) = contents.create(project, text, type).also {
      it.document.putUserData(J3_DIFF_PATH, absolute)
      it.document.putUserData(J3_DIFF_THREAD, key.threadId)
    }
    viewer = null
    // No titles, and no row for them: j3 draws the label over each side itself.
    val request = SimpleDiffRequest(key.change.path, side(read.before), side(read.after), null, null)
    request.putUserData(DiffUserDataKeysEx.EDITORS_HIDE_TITLE, true)
    panel?.setRequest(request)
    cards.show(center, DIFF)
    refreshToolbar()
  }

  /** Takes the diff off the screen and says [text] in its place. */
  private fun clearDiff(text: String) {
    closeComment()
    if (shown != null) panel?.setRequest(null)
    shown = null
    loaded = null
    viewer = null
    message.text = text
    cards.show(center, MESSAGE)
    refreshToolbar()
  }

  private fun viewerCreated(created: FrameDiffTool.DiffViewer) {
    val made = created as? DiffViewerBase
    viewer = made?.takeIf { it is UnifiedDiffViewer || it is SimpleDiffViewer }
    // What the buttons can do follows the selection, the caret and the changes the viewer has found.
    for (editor in editors()) {
      editor.selectionModel.addSelectionListener(object : SelectionListener {
        override fun selectionChanged(e: SelectionEvent) = refreshToolbar()
      })
      editor.caretModel.addCaretListener(object : CaretListener {
        override fun caretPositionChanged(event: CaretEvent) = refreshToolbar()
      })
    }
    made?.addListener(object : DiffViewerListener() {
      override fun onAfterRediff() = refreshToolbar()
    })
    refreshToolbar()
  }

  /** The viewer of the diff that is on screen, or null. */
  private fun liveViewer(): DiffViewerBase? = viewer?.takeIf { !it.isDisposed && shown != null }

  private fun editors(): List<Editor> = when (val now = viewer?.takeIf { !it.isDisposed }) {
    is UnifiedDiffViewer -> listOf(now.editor)
    is SimpleDiffViewer -> now.editors
    else -> emptyList()
  }

  private fun steps(): PrevNextDifferenceIterable? = when (val now = liveViewer()) {
    is UnifiedDiffViewer -> now.differenceIterable
    is SimpleDiffViewer -> now.differenceIterable
    else -> null
  }

  private fun textSettings(): TextDiffSettings? = when (val now = liveViewer()) {
    is UnifiedDiffViewer -> now.textSettings
    is SimpleDiffViewer -> now.textSettings
    else -> null
  }

  /** The change the caret stands at and how many there are, counted in the side the caret is in. */
  private fun changePlace(): Pair<Int?, Int> = when (val now = liveViewer()) {
    is UnifiedDiffViewer -> {
      val starts = now.diffChanges.orEmpty().filter { !it.isSkipped }.map { it.line1 }
      changeAt(starts, now.editor.caretModel.logicalPosition.line) to starts.size
    }
    is SimpleDiffViewer -> {
      val side = now.currentSide
      val starts = now.diffChanges.filter { !it.isSkipped }.map { it.getStartLine(side) }
      changeAt(starts, now.getEditor(side).caretModel.logicalPosition.line) to starts.size
    }
    else -> null to 0
  }

  /** What the six buttons depend on, as it is now. */
  private fun actionsState(): ChangesActionsState {
    val live = liveViewer()
    val iterable = steps()
    return ChangesActionsState(
      thread = thread != null, selected = path?.takeIf { change != null }, deleted = change?.kind == ChangeKind.DELETED,
      diff = live != null, lines = commenting ?: selectedLines(), commenting = commenting != null,
      previous = iterable?.canGoPrev() == true, next = iterable?.canGoNext() == true, collapsed = textSettings()?.isExpandByDefault == false,
    )
  }

  /** The button of the action [id] as it would be drawn now. Null when it is not drawn. */
  fun actionView(id: String): ActionView? = changesActions(actionsState(), shortcuts).firstOrNull { it.id == id }

  /** Whether [focused] is where the user types a comment. */
  fun isTyping(focused: Component?): Boolean = focused != null && SwingUtilities.isDescendingFrom(focused, commentBox)

  /** Does what the action [id] does. The caller has checked that it can run. */
  fun perform(id: String) {
    when (id) {
      CHANGES_PREVIOUS -> steps()?.takeIf { it.canGoPrev() }?.goPrev()
      CHANGES_NEXT -> steps()?.takeIf { it.canGoNext() }?.goNext()
      CHANGES_COMMENT -> openComment()
      CHANGES_OPEN -> openFile()
      CHANGES_COLLAPSE -> textSettings()?.let { text ->
        // As the platform's own button does it: the choice is kept for the next diff, and this diff follows it now.
        val expand = !text.isExpandByDefault
        text.isExpandByDefault = expand
        when (val now = liveViewer()) {
          is UnifiedDiffViewer -> now.foldingModel.expandAll(expand)
          is SimpleDiffViewer -> now.foldingModel.expandAll(expand)
          else -> {}
        }
      }
      CHANGES_OPTIONS -> showOptions()
    }
    refreshToolbar()
  }

  /** The platform's menu of how the diff is compared and drawn, under its button. */
  private fun showOptions() {
    val live = liveViewer() ?: return
    val editor = editors().firstOrNull() ?: return
    // The menu of the viewer itself where it gives one; else the menus that the hidden toolbar of the panel holds.
    val group = (live as? UnifiedDiffViewer)?.createRightToolbarActions()?.filterIsInstance<ActionGroup>()?.firstOrNull() ?: hiddenMenus() ?: return
    val context = DataManager.getInstance().getDataContext(editor.contentComponent)
    val popup = JBPopupFactory.getInstance().createActionGroupPopup(null, group, context, JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, true)
    buttons.firstOrNull { it.id == CHANGES_OPTIONS && it.isShowing }?.let { popup.showUnderneathOf(it) } ?: popup.showInCenterOf(this)
  }

  /** The menus among the actions of the platform's hidden toolbar, as one menu; null when it holds none. */
  private fun hiddenMenus(): ActionGroup? {
    val header = panel?.let { UIUtil.findComponentOfType(it.component, DiffHeaderToolbarPanel::class.java) } ?: return null
    val menus = UIUtil.findComponentsOfType(header, com.intellij.openapi.actionSystem.impl.ActionToolbarImpl::class.java)
      .flatMap { bar -> (bar.actionGroup as? DefaultActionGroup)?.childActionsOrStubs?.toList().orEmpty() }
      .filterIsInstance<ActionGroup>().filter { it.templatePresentation.isPopupGroup }
    return if (menus.isEmpty()) null else DefaultActionGroup(menus.flatMap { (it as? DefaultActionGroup)?.childActionsOrStubs?.toList() ?: listOf(it) })
  }

  private fun refreshToolbar() {
    val views = changesActions(actionsState(), shortcuts)
    for (button in buttons) {
      val view = views.firstOrNull { it.id == button.id }
      button.isVisible = view != null
      view?.let { button.show(it) }
    }
    val (at, count) = changePlace()
    position.text = positionText(at, count, fileNumber(rows(), path), files.size)
    val live = liveViewer() != null
    layoutPick.isEnabled = thread != null
    whitespace.isEnabled = live
    whitespace.on = settings.ignorePolicy == IgnorePolicy.IGNORE_WHITESPACES
  }

  /** Lays the two sides out as [picked] says, for this tab and for the tabs opened after it. */
  fun pickLayout(picked: DiffLayout) {
    if (picked == layoutNow) return
    layoutNow = picked
    PropertiesComponent.getInstance().setValue(LAYOUT_KEY, picked.name)
    layoutPick.picked = picked.ordinal
    labelCards.show(labels, picked.name)
    closeComment()
    makePanel()
    loaded?.let { request(it) }
    refreshToolbar()
  }

  /** Leaves the changes of spaces alone out of the diff, or shows them again. For this tab only. */
  fun ignoreWhitespace(ignore: Boolean) {
    settings.ignorePolicy = if (ignore) IgnorePolicy.IGNORE_WHITESPACES else IgnorePolicy.DEFAULT
    refreshToolbar()
  }

  /** The scopes of the thread, under the choice of the toolbar. The pick is the pick of Changes: both follow it. */
  private fun showScopes(under: JComponent) {
    val state = thread ?: return
    val group = DefaultActionGroup()
    for (offered in scopesFor(state.turnSnapshot, state.branchBase)) group.add(object : DumbAwareToggleAction(scopeLabel(offered, state.branchBase)) {
      override fun getActionUpdateThread() = ActionUpdateThread.EDT
      override fun isSelected(e: AnActionEvent) = shownScope == offered
      override fun setSelected(e: AnActionEvent, state: Boolean) {
        if (state) pickScope(offered)
      }
    })
    val context = DataManager.getInstance().getDataContext(under)
    JBPopupFactory.getInstance().createActionGroupPopup(null, group, context, JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, false).showUnderneathOf(under)
  }

  fun pickScope(picked: ChangeScope) {
    controller.right.choose(threadId) { it.copy(scope = picked, notice = null) }
    // The other scope may not be read yet.
    controller.refresh()
  }

  /** Whether there is a changed file after the one that is shown, or before it. */
  fun hasFile(forward: Boolean): Boolean = thread != null && nextFile(rows(), path, forward) != null

  /** Shows the changed file after the one that is shown, or the one before it. Its group in Changes is opened. */
  fun goToFile(forward: Boolean) {
    val next = nextFile(rows(), path, forward) ?: return
    controller.right.choose(threadId) { it.copy(selected = next, notice = null, collapsed = groupOf(next)?.let { group -> it.collapsed - group } ?: it.collapsed) }
  }

  /** The lines of the file that are selected in the diff, or null. */
  private fun selectedLines(): CommentLines? = when (val now = liveViewer()) {
    is UnifiedDiffViewer -> {
      val selection = now.editor.selectionModel
      if (!selection.hasSelection()) null
      else {
        val (first, last) = selectedRows(now.editor)
        commentLines((first..last).map { line -> now.transferLineFromOnesideStrict(Side.LEFT, line) to now.transferLineFromOnesideStrict(Side.RIGHT, line) })
      }
    }
    is SimpleDiffViewer -> {
      // The side the caret is in first: a selection left behind in the other side is not what the user looks at.
      val side = listOf(now.currentSide, now.currentSide.other()).firstOrNull { now.getEditor(it).selectionModel.hasSelection() }
      side?.let { selectedRows(now.getEditor(it)).let { (first, last) -> CommentLines(it == Side.RIGHT, first, last) } }
    }
    else -> null
  }

  /** The first and the last line of the selection of [editor]. A selection that ends at the start of a line does not include that line. */
  private fun selectedRows(editor: Editor): Pair<Int, Int> {
    val selection = editor.selectionModel
    val document = editor.document
    val first = document.getLineNumber(selection.selectionStart)
    var last = document.getLineNumber(selection.selectionEnd)
    if (last > first && selection.selectionEnd == document.getLineStartOffset(last)) last--
    return first to last
  }

  /** For the dev command that tries the comment out: selects all of the side as it is now, opens the box and adds [text]. */
  fun commentOnAll(text: String) {
    val editor: Editor? = when (val now = liveViewer()) {
      is UnifiedDiffViewer -> now.editor
      is SimpleDiffViewer -> now.getEditor(Side.RIGHT)
      else -> null
    }
    editor?.let { it.selectionModel.setSelection(0, it.document.textLength) }
    refreshToolbar()
    openComment()
    commentText.text = text
    addComment()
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

  /** Adds the comment to the thread of this tab. It goes out with the next message. */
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
      val saved = withContext(Dispatchers.IO) { runCatching { sessions.comments.add(on.threadId, target.path, target.startLine, target.endLine, target.quote, text) }.isSuccess }
      status.text = if (saved) "Added. It goes to the agent with your next message." else "The comment could not be saved."
    }
  }

  /** Opens the file that is shown itself in the editor area, where it can be edited. */
  private fun openFile() {
    val now = thread ?: return
    val asked = path ?: return
    scope.launch {
      val opened = openInEditor(project, now.folder, asked)
      if (!opened) status.text = "$asked cannot be opened: it is gone, or it is not inside the thread's folder."
    }
  }

  private companion object {
    const val MESSAGE = "message"
    const val DIFF = "diff"
    const val LAYOUT_KEY = "j3.diff.layout"
  }
}

/** The action that goes to the next changed file from a diff tab. */
internal const val NEXT_FILE = "j3.Diff.NextFile"
internal const val PREVIOUS_FILE = "j3.Diff.PreviousFile"
