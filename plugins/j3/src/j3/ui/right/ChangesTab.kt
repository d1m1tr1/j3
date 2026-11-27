package j3.ui.right

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.FrameDiffTool
import com.intellij.diff.impl.DiffRequestPanelImpl
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.tools.fragmented.UnifiedDiffTool
import com.intellij.diff.tools.fragmented.UnifiedDiffViewer
import com.intellij.diff.util.DiffUserDataKeysEx
import com.intellij.diff.util.Side
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.event.SelectionEvent
import com.intellij.openapi.editor.event.SelectionListener
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.LocalFileSystem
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
import j3.review.commentTarget
import j3.ui.chat.J3_DIFF_PATH
import j3.ui.chat.J3_DIFF_THREAD
import j3.ui.panel.ThreadPanelState
import j3.ui.panel.changeName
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
internal class ChangesTabActions(val commit: () -> Unit = {}, val gitLog: () -> Unit = {}, val refresh: () -> Unit = {})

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

/** One changed file as a row: its name, the folder dim, and its counts at the right. */
private class ChangeRow : JPanel(BorderLayout()), ListCellRenderer<FileChange> {
  private val name = SimpleColoredComponent()
  private val tag = SimpleColoredComponent()

  /** A dot marks a file that still has something uncommitted. It says nothing where every file listed is uncommitted. */
  var dots = true

  init {
    border = JBUI.Borders.empty(2, 6)
    name.isOpaque = false
    tag.isOpaque = false
    add(name, BorderLayout.CENTER)
    add(tag, BorderLayout.EAST)
  }

  override fun getListCellRendererComponent(list: JList<out FileChange>, value: FileChange, index: Int, selected: Boolean, focused: Boolean): Component {
    val (file, folder) = changeName(value.path)
    val text = UIUtil.getListForeground(selected, focused)
    val dim = if (selected) SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, text) else SimpleTextAttributes.GRAYED_ATTRIBUTES
    name.clear()
    if (dots) name.append(if (value.committed) "   " else "● ", dim)
    name.append(file, SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, text))
    if (folder.isNotEmpty()) name.append("  $folder", dim)
    tag.clear()
    tag.append(changeTag(value), dim)
    background = UIUtil.getListBackground(selected, focused)
    return this
  }
}

/** Which diff the tab wants on screen. [reads] goes up when the folder was read again: the file may differ although its counts do not. */
private data class DiffKey(val threadId: String, val workDir: String, val base: String, val change: FileChange, val reads: Long)

/** The two sides of a diff as read, or why there is none to show. */
private class LoadedDiff(val key: DiffKey, val before: String, val after: String, val problem: String?)

/** The diff that is on screen: comments are made on this one, whatever is selected in the list by then. */
private class ShownDiff(val threadId: String, val workDir: String, val path: String, val before: String, val after: String)

/**
 * The Changes tab of the right panel: the files the thread in front changed, and the diff of the selected one. Both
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
) : JPanel(BorderLayout()), Disposable {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
  private val chips = ChangeScope.entries.associateWith { scope -> StripButton(scope.label).also { it.addActionListener { _ -> pickScope(scope) } } }
  private val totals = JBLabel().apply { foreground = UIUtil.getContextHelpForeground() }
  private val note = plainText()
  private val files = CollectionListModel<FileChange>()
  private val row = ChangeRow()
  private val list = JBList(files).apply {
    selectionMode = ListSelectionModel.SINGLE_SELECTION
    cellRenderer = row
    emptyText.text = ""
  }
  private val listScroll = JBScrollPane(list).apply { border = JBUI.Borders.customLine(JBColor.border(), 1, 0, 1, 0) }
  private val cards = CardLayout()
  private val center = JPanel(cards)
  private val message = plainText().apply { border = JBUI.Borders.empty(14); foreground = UIUtil.getContextHelpForeground() }
  private val commentButton = JButton("Comment on lines").apply { isEnabled = false }
  private val commentText = JBTextArea(3, 20).apply { lineWrap = true; wrapStyleWord = true }
  private val commentBox = JPanel(BorderLayout(0, JBUI.scale(4)))
  private val status = plainText().apply { foreground = UIUtil.getContextHelpForeground() }
  private val openButton = JButton("Open in editor")
  private val commitButton = JButton("Commit…")

  private val wanted = MutableStateFlow<DiffKey?>(null)
  private var state: ChangesTabState? = null
  private var thread: ThreadPanelState? = null
  private var shown: ShownDiff? = null
  private var viewer: UnifiedDiffViewer? = null

  /** The comment box is open for these lines of [shown]. */
  private var commenting: CommentLines? = null

  /** True while the list is filled from the state: a selection made then is not the user's. */
  private var filling = false

  /** The file as it was, of the last diff read: it does not change while the thread, the commit and the path stay. */
  private var beforeKept: Pair<Triple<String, String, String>, String?>? = null

  // The diff is forced to one column: the panel is narrow. The viewer of this panel reports to viewerCreated.
  private val diff = DiffRequestPanelImpl(project, null, UserDataHolderBase().apply {
    putUserData(DiffUserDataKeysEx.FORCE_DIFF_TOOL, UnifiedDiffTool.INSTANCE)
    putUserData(J3_RIGHT_PANEL) { created -> viewerCreated(created) }
  })

  init {
    Disposer.register(this, diff)
    val header = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(2), 0)).apply {
      isOpaque = false
      for (chip in chips.values) add(chip)
      add(totals.apply { border = JBUI.Borders.emptyLeft(10) })
    }
    val top = JPanel(VerticalLayout(JBUI.scale(4))).apply {
      border = JBUI.Borders.emptyTop(6)
      add(header.apply { border = JBUI.Borders.empty(0, 8) })
      add(note.apply { border = JBUI.Borders.empty(0, 12) })
      add(listScroll)
    }
    center.add(message, MESSAGE)
    center.add(diff.component, DIFF)

    commentBox.add(JBScrollPane(commentText), BorderLayout.CENTER)
    commentBox.add(JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0)).apply {
      add(JButton("Add to message").apply { addActionListener { addComment() } })
      add(JButton("Cancel").apply { addActionListener { closeComment() } })
    }, BorderLayout.SOUTH)
    commentBox.isVisible = false
    commentButton.addActionListener { openComment() }
    openButton.addActionListener { openInEditor() }
    commitButton.addActionListener { actions.commit() }
    val bottom = JPanel(VerticalLayout(JBUI.scale(6))).apply {
      border = JBUI.Borders.compound(JBUI.Borders.customLineTop(JBColor.border()), JBUI.Borders.empty(8))
      add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply { add(commentButton) })
      add(commentBox)
      add(status)
      add(JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0)).apply {
        add(commitButton)
        add(JButton("Git log").apply { addActionListener { actions.gitLog() } })
        add(openButton)
      })
    }
    add(top, BorderLayout.NORTH)
    add(center, BorderLayout.CENTER)
    add(bottom, BorderLayout.SOUTH)

    list.addListSelectionListener { event ->
      if (filling || event.valueIsAdjusting) return@addListSelectionListener
      val picked = list.selectedValue ?: return@addListSelectionListener
      thread?.threadId?.let { id -> choices.choose(id) { it.copy(selected = picked.path, notice = null) } }
    }
    scope.launch {
      combine(threadState, choices.changes, refreshing) { thread, _, busy -> thread to busy }.collect { (thread, busy) -> render(thread, busy) }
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
    "files=${files.items.map { it.path }} selected=${state?.selected} scope=${state?.scope} note=${state?.note} diff=${shown?.path} viewer=${viewer != null} " +
    "comment='${commentButton.text}' enabled=${commentButton.isEnabled} message='${message.text}' status='${status.text}'"

  /** For the dev command that tries the comment out: selects all of the diff, opens the box and adds [text]. */
  fun commentOnAll(text: String) {
    viewer?.let { editorOf(it).selectionModel.setSelection(0, editorOf(it).document.textLength) }
    refreshCommentButton()
    openComment()
    commentText.text = text
    addComment()
  }

  private fun pickScope(scope: ChangeScope) {
    val id = thread?.threadId ?: return
    choices.choose(id) { it.copy(scope = scope, notice = null) }
    // The other scope may not be read yet.
    actions.refresh()
  }

  private fun render(thread: ThreadPanelState?, busy: Boolean) {
    val before = this.thread
    this.thread = thread?.takeIf { !it.scratch }
    val now = this.thread
    if (before?.threadId != now?.threadId) {
      // Nothing of the thread that was shown stays: its diff, its comment and its lines go.
      clearDiff("")
      status.text = ""
      beforeKept = null
    }
    if (now == null) {
      state = null
      fill(emptyList(), null)
      for (chip in chips.values) chip.isVisible = false
      totals.text = ""
      note.text = ""
      note.isVisible = false
      commitButton.isEnabled = false
      openButton.isEnabled = false
      wanted.value = null
      clearDiff("Open a thread of a project to see its changes.")
      return
    }
    val choice = choices.choiceOf(now.threadId)
    val changes = if (choice.scope == ChangeScope.SINCE_START) now.sinceStart else now.uncommitted
    val state = changesTabState(choice.scope, changes, choice.selected, choice.notice)
    this.state = state
    for ((scope, chip) in chips) {
      chip.isVisible = true
      chip.shown = scope == state.scope
    }
    totals.text = listOf(state.totals, if (busy || changes == null) "refreshing…" else "").filter { it.isNotEmpty() }.joinToString(" · ")
    note.text = state.note.orEmpty()
    note.isVisible = state.note != null
    note.foreground = if (state.problem) JBColor.RED else UIUtil.getContextHelpForeground()
    row.dots = state.scope == ChangeScope.SINCE_START
    fill(state.files, state.selected)
    commitButton.isEnabled = true
    openButton.isEnabled = state.selected != null
    val change = state.files.firstOrNull { it.path == state.selected }
    val base = changes?.base
    if (change == null || base == null) {
      wanted.value = null
      clearDiff(if (changes == null) "" else "No file is selected.")
    }
    else {
      wanted.value = DiffKey(now.threadId, now.folder, base, change, now.folderReads)
    }
    revalidate()
    repaint()
  }

  private fun fill(changes: List<FileChange>, selected: String?) {
    filling = true
    try {
      if (files.items != changes) files.replaceAll(changes)
      val at = changes.indexOfFirst { it.path == selected }
      if (at < 0) list.clearSelection() else if (list.selectedIndex != at) list.selectedIndex = at
      list.visibleRowCount = changes.size.coerceIn(1, MAX_ROWS)
      listScroll.isVisible = changes.isNotEmpty()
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
    // The path is git's: it is shown only when it is a file inside the thread's folder, links followed.
    val file = insideFolder(Path.of(key.workDir), change.path) ?: return problem("${change.path} is not inside the thread's folder, so it is not shown.")
    return when (val text = readText(file.file)) {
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
    val scopeStart = if (state?.scope == ChangeScope.UNCOMMITTED) "Last commit" else "When the thread started"
    val leftTitle = if (key.change.kind == ChangeKind.ADDED) "New file" else scopeStart
    val rightTitle = if (key.change.kind == ChangeKind.DELETED) "Deleted" else "Now"
    viewer = null
    shown = ShownDiff(key.threadId, key.workDir, key.change.path, loaded.before, loaded.after)
    diff.setRequest(SimpleDiffRequest(key.change.path, side(loaded.before), side(loaded.after), leftTitle, rightTitle))
    cards.show(center, DIFF)
    refreshCommentButton()
  }

  /** Takes the diff off the screen and says [text] in its place. */
  private fun clearDiff(text: String) {
    closeComment()
    if (shown != null) diff.setRequest(null)
    shown = null
    viewer = null
    message.text = text
    cards.show(center, MESSAGE)
    refreshCommentButton()
  }

  private fun viewerCreated(created: FrameDiffTool.DiffViewer) {
    val unified = created as? UnifiedDiffViewer
    viewer = unified
    unified?.let { editorOf(it) }?.selectionModel?.addSelectionListener(object : SelectionListener {
      override fun selectionChanged(e: SelectionEvent) = refreshCommentButton()
    })
    refreshCommentButton()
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

  private fun refreshCommentButton() {
    val lines = if (commenting == null) selectedLines() else commenting
    commentButton.isEnabled = lines != null && commenting == null
    commentButton.text = if (lines == null) "Comment on lines" else commentRange(lines.first + 1, lines.last + 1) + if (lines.now) "" else " (as it was)"
  }

  private fun openComment() {
    val lines = selectedLines() ?: return
    commenting = lines
    commentText.text = ""
    commentBox.isVisible = true
    status.text = ""
    refreshCommentButton()
    revalidate()
    commentText.requestFocusInWindow()
  }

  private fun closeComment() {
    if (commenting == null && !commentBox.isVisible) return
    commenting = null
    commentText.text = ""
    commentBox.isVisible = false
    refreshCommentButton()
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

  /** Opens the selected file itself in the editor area, where it can be edited. */
  private fun openInEditor() {
    val now = thread ?: return
    val path = state?.selected ?: return
    scope.launch {
      val file = withContext(Dispatchers.IO) {
        val inside = insideFolder(Path.of(now.folder), path)
        val found = inside?.let { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(it.file) }?.takeIf { !it.isDirectory }
        // Looked at again after the file was found: a link put on the way in the meantime is refused.
        found?.takeIf { insideFolder(Path.of(now.folder), path)?.file == inside.file && !it.`is`(com.intellij.openapi.vfs.VFileProperty.SYMLINK) }
      }
      if (file == null) {
        if (thread?.threadId == now.threadId) status.text = "$path cannot be opened: it is gone, or it is not inside the thread's folder."
      }
      else if (!project.isDisposed) FileEditorManager.getInstance(project).openFile(file, true)
    }
  }

  private companion object {
    const val MESSAGE = "message"
    const val DIFF = "diff"
    const val MAX_ROWS = 8
  }
}
