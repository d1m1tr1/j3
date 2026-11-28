package j3.ui.right

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBColor
import com.intellij.ui.JBSplitter
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import j3.changes.FileChange
import j3.ui.chat.ComposerRequests
import j3.ui.chat.listFiles
import j3.ui.chat.mention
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
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.FlowLayout
import java.awt.datatransfer.StringSelection
import java.nio.file.Path
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.event.DocumentEvent
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath
import javax.swing.tree.TreeSelectionModel

/**
 * Opens the file at [path] of a thread's [folder] in the editor area, where it can be edited. False when there is no
 * such file inside the folder: it is gone, or the path leaves the folder, links followed. The file is opened only
 * if [stillWanted] says so after the disk was read. Called on the UI thread; the disk is read off it.
 */
internal suspend fun openInEditor(project: Project, folder: String, path: String, stillWanted: () -> Boolean = { true }): Boolean {
  val file = withContext(Dispatchers.IO) {
    val inside = insideFolder(Path.of(folder), path)
    val found = inside?.let { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(it.file) }?.takeIf { !it.isDirectory }
    // Looked at again after the file was found: a link put on the way in the meantime is refused.
    found?.takeIf { insideFolder(Path.of(folder), path)?.file == inside.file && !it.`is`(com.intellij.openapi.vfs.VFileProperty.SYMLINK) }
  } ?: return false
  // The panel may have gone on to another thread while the disk was read: its file is not opened then.
  if (project.isDisposed || !stillWanted()) return true
  FileEditorManager.getInstance(project).openFile(file, true)
  return true
}

/** What is under the tree: the text of the file at [path], or a line in its place. */
private data class Preview(val key: FilesPreview, val text: String?, val message: String)

/**
 * The Files window: the files of the folder of the thread in front as a tree, with a mark on each
 * changed file, a filter, and a read-only preview of the selected file. The list is git's when the folder is a
 * checkout, so ignored files are left out; links are never followed. It follows [threadState] and reads only while
 * it is on screen. Made and used on the UI thread; git and the disk are read off it. What it makes ends
 * when it is disposed.
 */
internal class FilesTab(
  private val project: Project,
  private val threadState: StateFlow<ThreadPanelState?>,
  private val choices: RightPanelController,
  /** The thread whose conversation is in front, or null. */
  private val visibleThread: () -> String?,
) : JPanel(BorderLayout()), Disposable {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
  private val filter = JBTextField().apply { emptyText.text = "Go to file" }
  private val root = DefaultMutableTreeNode()
  private val model = DefaultTreeModel(root)
  private val tree = Tree(model).apply {
    isRootVisible = false
    showsRootHandles = true
    selectionModel.selectionMode = TreeSelectionModel.SINGLE_TREE_SELECTION
    emptyText.text = ""
  }
  private val cards = CardLayout()
  private val previewArea = JPanel(cards)
  private val message = plainText().apply { border = JBUI.Borders.empty(14); foreground = UIUtil.getContextHelpForeground() }
  private val editorHolder = JPanel(BorderLayout())
  private val status = plainText().apply { foreground = UIUtil.getContextHelpForeground() }
  private val buttons = listOf(
    JButton("Open in editor").apply { addActionListener { open() } },
    JButton("Add to message").apply { addActionListener { addToMessage() } },
    JButton("Copy path").apply { addActionListener { copyPath() } },
  )

  private val listWanted = MutableStateFlow<FilesList?>(null)
  private val previewWanted = MutableStateFlow<FilesPreview?>(null)
  private var thread: ThreadPanelState? = null
  private var paths: List<String> = emptyList()
  private var rows: List<FileNode>? = null
  private var preview: Preview? = null
  private var editor: Editor? = null

  /** True while the tree is filled: a selection made then is not the user's. */
  private var filling = false

  init {
    tree.cellRenderer = object : ColoredTreeCellRenderer() {
      override fun customizeCellRenderer(tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean) {
        val node = (value as? DefaultMutableTreeNode)?.userObject as? FileNode ?: return
        append(node.name)
        node.mark?.let { append("  $it", SimpleTextAttributes.GRAYED_BOLD_ATTRIBUTES) }
      }
    }
    previewArea.add(message, MESSAGE)
    previewArea.add(editorHolder, EDITOR)
    val split = JBSplitter(true, 0.55f).apply {
      firstComponent = JBScrollPane(tree).apply { border = JBUI.Borders.customLine(JBColor.border(), 1, 0, 1, 0) }
      secondComponent = previewArea
    }
    add(JPanel(BorderLayout()).apply { border = JBUI.Borders.empty(6, 8); add(filter, BorderLayout.CENTER) }, BorderLayout.NORTH)
    add(split, BorderLayout.CENTER)
    add(JPanel(VerticalLayout(JBUI.scale(6))).apply {
      border = JBUI.Borders.compound(JBUI.Borders.customLineTop(JBColor.border()), JBUI.Borders.empty(8))
      add(status)
      add(JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0)).apply { for (button in buttons) add(button) })
    }, BorderLayout.SOUTH)

    filter.document.addDocumentListener(object : DocumentAdapter() {
      override fun textChanged(e: DocumentEvent) {
        if (!filling) showRows()
      }
    })
    tree.addTreeSelectionListener {
      if (filling) return@addTreeSelectionListener
      val node = (tree.lastSelectedPathComponent as? DefaultMutableTreeNode)?.userObject as? FileNode ?: return@addTreeSelectionListener
      val id = thread?.threadId ?: return@addTreeSelectionListener
      if (!node.folder) choices.pickFile(id, node.path)
    }
    scope.launch {
      combine(threadState, choices.files) { thread, _ -> thread }.collect { render(it) }
    }
    // A panel that is hidden reads nothing and holds no preview; it reads again when it is back in sight.
    addHierarchyListener { event ->
      if (event.changeFlags and java.awt.event.HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) render(thread)
    }
    scope.launch {
      listWanted.collectLatest { key ->
        if (key == null) return@collectLatest
        // Interruptible: a thread that the tab leaves stops the git command that lists for it.
        val listed = runInterruptible(Dispatchers.IO) { listFiles(Path.of(key.folder)) }
        // Asked for by a thread or a folder that the tab has left since.
        if (listWanted.value != key) return@collectLatest
        paths = listed
        showRows()
      }
    }
    scope.launch {
      previewWanted.collectLatest { key ->
        if (key == null) return@collectLatest
        val read = runInterruptible(Dispatchers.IO) { read(key) }
        if (previewWanted.value == key) show(read)
      }
    }
  }

  override fun dispose() {
    scope.cancel()
    releaseEditor()
    removeAll()
  }

  /**
   * Selects the file at [absolutePath] in the tree, when it is inside the folder of the thread that is shown. The
   * disk is asked off the UI thread. A file of another place is said in the line under the tree.
   */
  fun locate(absolutePath: String) {
    val now = thread ?: return
    scope.launch {
      val inside = withContext(Dispatchers.IO) { insideFolder(Path.of(now.folder), absolutePath) }
      // The window may have gone on to another thread while the disk was read.
      if (thread?.threadId != now.threadId || thread?.folder != now.folder) return@launch
      if (inside == null) status.text = "${absolutePath.substringAfterLast('/')} is not inside the thread's folder."
      else {
        status.text = ""
        // The file may not be among what the filter finds.
        if (filter.text.isNotEmpty()) filter.text = ""
        choices.pickFile(now.threadId, inside.relative)
      }
    }
  }

  /** A line for whoever checks the tab without looking at it. */
  fun describe(): String =
    "files=${paths.size} rows=${rows?.map { it.name + (it.mark?.let { mark -> " $mark" } ?: "") }} selected=${thread?.threadId?.let { choices.fileOf(it) }} " +
    "preview=${preview?.key?.path} text=${preview?.text?.length} message='${message.text}' editor=${editor != null} viewer=${editor?.isViewer} status='${status.text}'"

  private fun render(state: ThreadPanelState?) {
    val before = thread
    thread = state
    if (before?.threadId != state?.threadId) {
      // Nothing of the thread that was shown stays: its files, its filter and its preview go.
      paths = emptyList()
      rows = null
      filling = true
      try {
        filter.text = ""
        root.removeAllChildren()
        model.reload()
      }
      finally {
        filling = false
      }
      status.text = ""
      clearPreview(if (state == null) "Open a thread to see its files." else "")
    }
    for (button in buttons) button.isEnabled = state != null && choices.fileOf(state.threadId) != null
    val work = filesWork(
      state?.threadId, state?.folder, isShowing,
      state?.let { choices.fileOf(it.threadId) }, state?.folderReads ?: 0,
    )
    // Set also when there is nothing to read: a read that is on its way for what the tab has left is dropped.
    listWanted.value = work.list
    previewWanted.value = work.preview
    // A preview of another file, folder or thread goes at once: the buttons act on the file that is selected now.
    if (!samePreviewFile(preview?.key, work.preview)) clearPreview(if (state == null) "Open a thread to see its files." else "")
    // The marks follow the changes, also when the list of files is the same; so does the selection.
    if (work.list != null && rows != null) showRows()
  }

  private fun changes(): List<FileChange> = thread?.sinceStart?.files.orEmpty()

  /** Puts the files into the tree, as a tree or as what the filter finds. The tree is left alone when its rows are the same. */
  private fun showRows() {
    val id = thread?.threadId ?: return
    val query = filter.text.trim()
    val wanted = if (query.isEmpty()) fileTree(paths, changes()) else filteredFiles(paths, query, changes())
    if (wanted == rows) {
      reveal()
      return
    }
    rows = wanted
    val open = HashSet<String>()
    for (row in 0 until tree.rowCount) {
      val path = tree.getPathForRow(row)
      if (tree.isExpanded(path)) ((path.lastPathComponent as? DefaultMutableTreeNode)?.userObject as? FileNode)?.let { open += it.path }
    }
    val selected = choices.fileOf(id)
    // The folders on the way to the selected file are open, so the file is in sight.
    if (selected != null) {
      var at = selected.substringBeforeLast('/', "")
      while (at.isNotEmpty()) {
        open += at
        at = at.substringBeforeLast('/', "")
      }
    }
    filling = true
    try {
      root.removeAllChildren()
      val toOpen = ArrayList<DefaultMutableTreeNode>()
      var toSelect: DefaultMutableTreeNode? = null
      fun add(parent: DefaultMutableTreeNode, nodes: List<FileNode>) {
        for (node in nodes) {
          val made = DefaultMutableTreeNode(node)
          parent.add(made)
          // A row of several folders is on the way when the path goes through it.
          if (node.folder && (node.path in open || open.any { it.startsWith(node.path + "/") })) toOpen += made
          if (!node.folder && node.path == selected) toSelect = made
          add(made, node.children)
        }
      }
      add(root, wanted)
      model.reload()
      for (node in toOpen) tree.expandPath(TreePath(node.path))
      toSelect?.let { tree.selectionPath = TreePath(it.path) }
    }
    finally {
      filling = false
    }
  }

  /** Opens the folders on the way to the selected file and selects it, when the tree has it and does not show it selected yet. */
  private fun reveal() {
    val selected = thread?.threadId?.let { choices.fileOf(it) } ?: return
    if (((tree.lastSelectedPathComponent as? DefaultMutableTreeNode)?.userObject as? FileNode)?.path == selected) return
    val node = root.depthFirstEnumeration().asSequence().filterIsInstance<DefaultMutableTreeNode>()
      .firstOrNull { (it.userObject as? FileNode)?.let { file -> !file.folder && file.path == selected } == true } ?: return
    filling = true
    try {
      tree.selectionPath = TreePath(node.path)
      tree.scrollPathToVisible(TreePath(node.path))
    }
    finally {
      filling = false
    }
  }

  /** Reads the file of [key] for the preview. The path is shown only when it is a file inside the thread's folder, links followed. Off the UI thread. */
  private fun read(key: FilesPreview): Preview {
    fun says(text: String) = Preview(key, null, text)
    val file = insideFolder(Path.of(key.folder), key.path) ?: return says("${key.path} is not inside the thread's folder, so it is not shown.")
    return when (val text = readText(Path.of(key.folder), file)) {
      is FileText.Text -> Preview(key, text.text, "")
      FileText.TooLarge -> says(previewMessage(PreviewKind.TOO_LARGE)!!)
      FileText.Binary -> says(previewMessage(PreviewKind.BINARY)!!)
      FileText.Missing -> says("This file is not there now.")
    }
  }

  private fun show(read: Preview) {
    // The same text of the same file: the preview stays as it is, with its scroll position.
    val now = preview
    if (now != null && samePreviewFile(now.key, read.key) && now.text == read.text && now.message == read.message) {
      preview = read
      return
    }
    if (read.text == null) {
      clearPreview(read.message)
      preview = read
      return
    }
    releaseEditor()
    val document = EditorFactory.getInstance().createDocument(StringUtil.convertLineSeparators(read.text))
    val made = EditorFactory.getInstance().createViewer(document, project, EditorKind.PREVIEW)
    (made as? EditorEx)?.highlighter = EditorHighlighterFactory.getInstance().createEditorHighlighter(project, read.key.path.substringAfterLast('/'))
    made.settings.apply {
      isLineNumbersShown = true
      isFoldingOutlineShown = false
      isLineMarkerAreaShown = false
      isCaretRowShown = false
      additionalLinesCount = 0
    }
    editor = made
    preview = read
    editorHolder.add(made.component, BorderLayout.CENTER)
    cards.show(previewArea, EDITOR)
    previewArea.revalidate()
    previewArea.repaint()
  }

  private fun clearPreview(text: String) {
    releaseEditor()
    preview = null
    message.text = text
    cards.show(previewArea, MESSAGE)
  }

  private fun releaseEditor() {
    val shown = editor ?: return
    editor = null
    editorHolder.removeAll()
    if (!shown.isDisposed) EditorFactory.getInstance().releaseEditor(shown)
  }

  private fun selected(): Pair<ThreadPanelState, String>? {
    val now = thread ?: return null
    return choices.fileOf(now.threadId)?.let { now to it }
  }

  private fun open() {
    val (now, path) = selected() ?: return
    scope.launch {
      val opened = openInEditor(project, now.folder, path) { thread?.threadId == now.threadId && thread?.folder == now.folder }
      if (!opened && thread?.threadId == now.threadId) status.text = "$path cannot be opened: it is gone, or it is not inside the thread's folder."
    }
  }

  /** Puts a mention of the file into the draft of the thread's message. Nothing is sent. */
  private fun addToMessage() {
    val (now, path) = selected() ?: return
    if (visibleThread() != now.threadId) {
      status.text = "Bring the thread's conversation to the front to add to its message."
      return
    }
    ComposerRequests.insert(now.threadId, mention(path))
    status.text = "Added to the message."
  }

  private fun copyPath() {
    val (now, path) = selected() ?: return
    CopyPasteManager.getInstance().setContents(StringSelection(Path.of(now.folder, path).toString()))
    status.text = "Copied."
  }

  private companion object {
    const val MESSAGE = "message"
    const val EDITOR = "editor"
  }
}
