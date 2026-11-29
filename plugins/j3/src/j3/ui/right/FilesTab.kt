package j3.ui.right

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.impl.FileEditorOpenOptions
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.InputValidatorEx
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.PopupHandler
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.tree.TreeUtil
import j3.changes.FileChange
import j3.ui.J3Colors
import j3.ui.chat.ComposerRequests
import j3.ui.chat.ignoredEntries
import j3.ui.chat.listFiles
import j3.ui.chat.mention
import j3.ui.files.TypeMarkIcon
import j3.ui.panel.ThreadPanelState
import j3.ui.windows.J3Icons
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
import java.awt.Cursor
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.datatransfer.StringSelection
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.KeyStroke
import javax.swing.event.DocumentEvent
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath
import javax.swing.tree.TreeSelectionModel

/**
 * Opens the file at [path] of a thread's [folder] as a tab of the editor area. False when there is no such file
 * inside the folder: it is gone, or the path leaves the folder, links followed. The file is opened only if
 * [stillWanted] says so after the disk was read. With [preview] it opens in the one tab that the next such file
 * uses again, and the focus stays where it is. The tab is read-only unless [editable]: then this file, and no
 * other, can be changed until its last tab closes. [owner] is whom the tab is opened for; the tab remembers it.
 * Called on the UI thread; the disk is read off it.
 */
internal suspend fun openInEditor(
  project: Project, folder: String, path: String, preview: Boolean = false, editable: Boolean = false, owner: j3.ui.files.Owner? = null,
  stillWanted: () -> Boolean = { true },
): Boolean {
  val file = withContext(Dispatchers.IO) {
    val inside = insideFolder(Path.of(folder), path)
    val found = inside?.let { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(it.file) }?.takeIf { !it.isDirectory }
    // Looked at again after the file was found: a link put on the way in the meantime is refused.
    found?.takeIf { insideFolder(Path.of(folder), path)?.file == inside.file && !it.`is`(com.intellij.openapi.vfs.VFileProperty.SYMLINK) }
  } ?: return false
  // The panel may have gone on to another thread while the disk was read: its file is not opened then.
  if (project.isDisposed || !stillWanted()) return true
  if (owner != null) file.putUserData(j3.ui.files.OWNER, owner)
  if (editable) j3.ui.files.UnlockedFiles.of(project).unlock(file)
  val manager = FileEditorManagerEx.getInstanceEx(project)
  manager.openFile(file, null, FileEditorOpenOptions(requestFocus = !preview, usePreviewTab = preview))
  // A file that was in the tab of a click and is now opened to stay keeps its tab.
  if (!preview) (manager.getComposite(file) as? com.intellij.openapi.fileEditor.impl.EditorComposite)?.let { if (it.isPreview) it.isPreview = false }
  return true
}

/** What was read of a folder for the tree. */
private data class Listed(val paths: List<String>, val ignored: List<String>, val touched: Set<String>, val repository: Boolean)

/** The first row of the tree, with the folder it stands for. */
private data class TopRow(val row: RootRow)

/** One entry of the switch over the tree, as the boards draw it: small words in a rounded outline, filled when it is the choice. */
private class Pill(val show: FilesShow, onClick: (FilesShow) -> Unit) : JBLabel() {
  var chosen = false
    set(value) {
      field = value
      foreground = if (value) UIUtil.getLabelForeground() else J3Colors.soft
      repaint()
    }

  init {
    font = JBUI.Fonts.label(12f)
    border = JBUI.Borders.empty(1, 9)
    foreground = J3Colors.soft
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    isFocusable = true
    for (key in listOf(KeyEvent.VK_SPACE, KeyEvent.VK_ENTER)) registerKeyboardAction({ onClick(show) }, KeyStroke.getKeyStroke(key, 0), WHEN_FOCUSED)
    addFocusListener(object : java.awt.event.FocusAdapter() {
      override fun focusGained(e: java.awt.event.FocusEvent) = repaint()
      override fun focusLost(e: java.awt.event.FocusEvent) = repaint()
    })
    addMouseListener(object : MouseAdapter() {
      override fun mousePressed(e: MouseEvent) = onClick(show)
    })
  }

  override fun paintComponent(g: Graphics) {
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      val arc = height
      if (chosen) {
        g2.color = J3Colors.selection
        g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
      }
      g2.color = if (isFocusOwner) JBUI.CurrentTheme.Focus.focusColor() else if (chosen) J3Colors.selection else J3Colors.line
      g2.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
    }
    finally {
      g2.dispose()
    }
    super.paintComponent(g)
  }
}

/**
 * The Files window: the switch All / Changed / This thread, and the files of the folder of the thread in front as
 * a tree, each with the mark of its type and its name in the colour of what git says of it. The list is git's when
 * the folder is a checkout; links are never followed. A click opens the file in the tab of a click, a double click
 * or Enter opens it to stay. It follows [threadState] and reads only while it is on screen. Made and used on the UI
 * thread; git and the disk are read off it. What it makes ends when it is disposed.
 */
internal class FilesTab(
  private val project: Project,
  private val threadState: StateFlow<ThreadPanelState?>,
  private val choices: RightPanelController,
  /** The thread whose conversation is in front, or null. */
  private val visibleThread: () -> String?,
  /** The files that the conversation of the thread with this id touched, from the top of the folder. Off the UI thread. */
  private val touchedOf: (threadId: String, folder: String) -> Set<String> = { _, _ -> emptySet() },
) : JPanel(BorderLayout()), Disposable {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
  private val filter = JBTextField().apply { emptyText.text = "Go to file" }
  private val filterRow = JPanel(BorderLayout()).apply { border = JBUI.Borders.empty(0, 8, 6, 8); add(filter, BorderLayout.CENTER); isVisible = false; isOpaque = false }
  private val pills = FilesShow.entries.map { Pill(it) { show -> pick(show) } }
  private val pillRow = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(4), 0)).apply { border = JBUI.Borders.empty(0, 6, 8, 10); isOpaque = false }
  private val root = DefaultMutableTreeNode()
  private val model = DefaultTreeModel(root)
  private val tree = Tree(model).apply {
    isRootVisible = true
    showsRootHandles = true
    selectionModel.selectionMode = TreeSelectionModel.SINGLE_TREE_SELECTION
    emptyText.text = ""
    // Every row is as high as the next: a tree of thousands of rows is laid out without asking each one.
    isLargeModel = true
  }
  private val status = plainText().apply { foreground = J3Colors.dim; border = JBUI.Borders.empty(0, 12, 4, 12) }
  private val legend = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(10), 0)).apply {
    border = JBUI.Borders.empty(4, 2, 8, 12)
    isOpaque = false
    for ((word, colour) in listOf("added" to J3Colors.fileAdded, "modified" to J3Colors.fileModified, "ignored" to J3Colors.fileIgnored)) {
      add(JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(4), 0)).apply {
        isOpaque = false
        add(JBLabel("■").apply { foreground = colour; font = JBUI.Fonts.label(12f) })
        add(JBLabel(word).apply { foreground = J3Colors.dim; font = JBUI.Fonts.label(12f) })
      })
    }
  }

  private val listWanted = MutableStateFlow<FilesList?>(null)
  private var thread: ThreadPanelState? = null
  private var listed: Listed? = null
  private var rows: List<FileNode>? = null
  private var top: RootRow? = null

  /** What the tree on screen was built from. */
  private var built: TreeKey? = null

  /** Goes up when this window changed the folder itself: the folder is listed again. */
  private var ownReads = 0L

  /** True while the tree is filled: a selection made then is not the user's. */
  private var filling = false

  init {
    tree.rowHeight = JBUI.scale(22)
    tree.cellRenderer = object : ColoredTreeCellRenderer() {
      override fun customizeCellRenderer(tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean) {
        when (val node = (value as? DefaultMutableTreeNode)?.userObject) {
          is TopRow -> {
            icon = J3Icons.of(FolderTone.OTHER)
            append(node.row.name, SimpleTextAttributes(SimpleTextAttributes.STYLE_BOLD, null))
            append("  " + node.row.path, SimpleTextAttributes(SimpleTextAttributes.STYLE_SMALLER, J3Colors.dim))
          }
          is FileNode -> {
            icon = if (node.folder) J3Icons.of(treeFolderTone(node.name)) else TypeMarkIcon(typeMark(node.name.substringAfterLast('/')))
            val colour = when (node.status) {
              FileStatus.ADDED -> J3Colors.fileAdded
              FileStatus.MODIFIED -> J3Colors.fileModified
              FileStatus.IGNORED -> J3Colors.fileIgnored
              null -> null
            }
            append(node.name, if (colour == null || selected) SimpleTextAttributes.REGULAR_ATTRIBUTES else SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, colour))
          }
        }
      }
    }
    add(JPanel().apply {
      layout = BoxLayout(this, BoxLayout.Y_AXIS)
      isOpaque = false
      add(filterRow)
      add(pillRow)
    }, BorderLayout.NORTH)
    add(JBScrollPane(tree).apply { border = JBUI.Borders.empty(0, 6) }, BorderLayout.CENTER)
    add(JPanel(BorderLayout()).apply {
      isOpaque = false
      add(status, BorderLayout.NORTH)
      add(legend, BorderLayout.CENTER)
    }, BorderLayout.SOUTH)
    status.isVisible = false
    legend.isVisible = false

    filter.document.addDocumentListener(object : DocumentAdapter() {
      override fun textChanged(e: DocumentEvent) {
        if (!filling) showRows()
      }
    })
    filter.registerKeyboardAction({ hideFilter() }, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_FOCUSED)
    tree.addTreeSelectionListener {
      if (filling) return@addTreeSelectionListener
      val node = selectedNode() ?: return@addTreeSelectionListener
      val id = thread?.threadId ?: return@addTreeSelectionListener
      if (!node.folder) choices.pickFile(id, node.path)
    }
    tree.addMouseListener(object : MouseAdapter() {
      override fun mouseClicked(e: MouseEvent) {
        if (e.button != MouseEvent.BUTTON1 || e.isPopupTrigger) return
        val path = tree.getClosestPathForLocation(e.x, e.y) ?: return
        // A click beside the rows, or on the handle of a folder, opens nothing.
        if (tree.getPathBounds(path)?.contains(e.point) != true) return
        val node = (path.lastPathComponent as? DefaultMutableTreeNode)?.userObject as? FileNode ?: return
        if (node.folder) return
        if (e.clickCount == 1) open(node.path, preview = true) else if (e.clickCount == 2) open(node.path, preview = false)
      }
    })
    tree.registerKeyboardAction({ selectedNode()?.takeIf { !it.folder }?.let { open(it.path, preview = false) } }, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), JComponent.WHEN_FOCUSED)
    tree.addMouseListener(object : PopupHandler() {
      override fun invokePopup(comp: java.awt.Component, x: Int, y: Int) {
        val path = tree.getClosestPathForLocation(x, y) ?: return
        if (tree.getPathBounds(path)?.contains(x, y) != true) return
        tree.selectionPath = path
        rowMenu((path.lastPathComponent as? DefaultMutableTreeNode)?.userObject)?.show(comp, x, y)
      }
    })
    scope.launch {
      combine(threadState, choices.files, choices.shows) { thread, _, _ -> thread }.collect { render(it) }
    }
    // A window that is hidden reads nothing; it reads again when it is back in sight.
    addHierarchyListener { event ->
      if (event.changeFlags and java.awt.event.HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) render(thread)
    }
    scope.launch {
      listWanted.collectLatest { key ->
        if (key == null) return@collectLatest
        // Interruptible: a thread that the window leaves stops the git command that lists for it.
        val read = runInterruptible(Dispatchers.IO) {
          val folder = Path.of(key.folder)
          Listed(listFiles(folder), ignoredEntries(folder), touchedOf(key.threadId, key.folder), Files.exists(folder.resolve(".git")))
        }
        // Asked for by a thread or a folder that the window has left since.
        if (listWanted.value != key) return@collectLatest
        listed = read
        showRows()
      }
    }
  }

  override fun dispose() {
    scope.cancel()
    removeAll()
  }

  private fun selectedNode(): FileNode? = (tree.lastSelectedPathComponent as? DefaultMutableTreeNode)?.userObject as? FileNode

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
      if (inside == null) say("${absolutePath.substringAfterLast('/')} is not inside the thread's folder.")
      else {
        say("")
        // The file may not be among what the filter finds, or among what the switch lists.
        if (filter.text.isNotEmpty()) filter.text = ""
        if (inside.relative !in shown()) choices.show(now.threadId, FilesShow.ALL)
        choices.pickFile(now.threadId, inside.relative)
      }
    }
  }

  /** Shows the field Go to file over the tree, with the caret in it. */
  fun goToFile() {
    filterRow.isVisible = true
    revalidate()
    filter.requestFocusInWindow()
  }

  private fun hideFilter() {
    filter.text = ""
    filterRow.isVisible = false
    revalidate()
    tree.requestFocusInWindow()
  }

  /** Opens every folder of the tree, [EXPAND_ALL_ROWS] rows at most: more than that would hold the window up. */
  fun expandAll() {
    val folders = ArrayList<TreePath>()
    var files = 0
    val nodes = root.breadthFirstEnumeration()
    while (nodes.hasMoreElements() && files + folders.size < EXPAND_ALL_ROWS) {
      val node = nodes.nextElement() as DefaultMutableTreeNode
      if (node.childCount > 0) folders += TreePath(node.path) else files++
    }
    // Deepest first: a folder that is opened with its folders already open is laid out once.
    for (path in folders.asReversed()) tree.expandPath(path)
    if (nodes.hasMoreElements()) say("Opened the first $EXPAND_ALL_ROWS rows. Open a folder to see the rest of it.")
  }

  fun collapseAll() {
    TreeUtil.collapseAll(tree, 1)
  }

  /** Whether there is a thread to act for. */
  fun hasThread(): Boolean = thread != null

  /** A line for whoever checks the window without looking at it. */
  fun describe(): String {
    val now = thread
    val labels = pills.filter { it.isVisible }.map { it.text }
    val drawn = (0 until minOf(tree.rowCount, 60)).mapNotNull { row ->
      when (val node = (tree.getPathForRow(row).lastPathComponent as? DefaultMutableTreeNode)?.userObject) {
        is FileNode -> (if (node.folder) "[${treeFolderTone(node.name).name.lowercase()}]" else typeMark(node.name.substringAfterLast('/')).text) + " " + node.name + " " + (node.status?.name?.lowercase() ?: "plain")
        else -> null
      }
    }
    return "show=${now?.let { choices.showOf(it.threadId) }} labels=$labels root=${top?.let { "${it.name} ${it.path}" }} files=${listed?.paths?.size} " +
           "rows=${tree.rowCount} shown=$drawn selected=${now?.threadId?.let { choices.fileOf(it) }} filter=${filterRow.isVisible} legend=${legend.isVisible} status='${status.text}'"
  }

  private fun say(text: String) {
    status.text = text
    status.isVisible = text.isNotEmpty()
  }

  private fun pick(show: FilesShow) {
    val id = thread?.threadId ?: return
    choices.show(id, show)
  }

  private fun render(state: ThreadPanelState?) {
    val before = thread
    thread = state
    if (!samePlace(before?.threadId, before?.folder, state?.threadId, state?.folder)) {
      // Nothing of the thread that was shown stays: its files, its filter, the entries of its switch and its legend go.
      listed = null
      rows = null
      top = null
      built = null
      pillRow.removeAll()
      for (pill in pills) pill.isVisible = false
      pillRow.revalidate()
      pillRow.repaint()
      legend.isVisible = false
      filling = true
      try {
        filter.text = ""
        filterRow.isVisible = false
        root.userObject = null
        root.removeAllChildren()
        model.reload()
      }
      finally {
        filling = false
      }
      say("")
      tree.emptyText.text = if (state == null) "Open a thread to see its files." else ""
    }
    tree.isRootVisible = state != null
    pillRow.isVisible = state != null
    val work = filesWork(state?.threadId, state?.folder, isShowing, null, (state?.folderReads ?: 0) + ownReads)
    // Set also when there is nothing to read: a read that is on its way for what the window has left is dropped.
    listWanted.value = work.list
    // The colours follow the changes, also when the list of files is the same; so do the switch and the selection.
    if (work.list != null && listed != null) showRows()
  }

  private fun changes(): List<FileChange> = thread?.sinceStart?.files.orEmpty()

  /** The paths that the switch lists now. */
  private fun shown(): List<String> {
    val now = thread ?: return emptyList()
    val read = listed ?: return emptyList()
    return shownPaths(choices.showOf(now.threadId), read.paths, changes(), read.touched)
  }

  /** Puts the switch and the files on screen, as a tree or as what the filter finds. The tree is left alone when its rows are the same. */
  private fun showRows() {
    val now = thread ?: return
    val read = listed ?: return
    val changes = changes()
    val show = choices.showOf(now.threadId)
    val wantedTop = rootRow(now.project.ifEmpty { now.folder.trimEnd('/').substringAfterLast('/') }, now.folder, System.getProperty("user.home"))
    val key = TreeKey(read.paths, read.ignored, changes, show, filter.text.trim(), wantedTop, read.touched)
    // This runs with every word of the agent: the same files, changes and choice are the tree that is there.
    if (key == built) {
      reveal()
      return
    }
    built = key
    val labels = showLabels(if (read.repository) changedCount(read.paths, changes) else null, read.paths.any { it in read.touched }).toMap()
    // A choice that has no entry any more is All again.
    val shownAs = show.takeIf { it in labels } ?: FilesShow.ALL
    pillRow.removeAll()
    for (pill in pills) {
      val label = labels[pill.show]
      pill.isVisible = label != null
      if (label != null) {
        pill.text = label
        pill.toolTipText = label
        pill.chosen = pill.show == shownAs
        pillRow.add(pill)
      }
    }
    pillRow.revalidate()
    pillRow.repaint()
    legend.isVisible = read.repository
    val paths = shownPaths(shownAs, read.paths, changes, read.touched)
    val wanted = if (key.query.isNotEmpty()) filteredFiles(paths, key.query, changes)
    else fileTree(paths, changes, if (shownAs == FilesShow.ALL) read.ignored else emptyList())
    if (wanted == rows && wantedTop == top) {
      reveal()
      return
    }
    val first = rows == null
    rows = wanted
    top = wantedTop
    val open = HashSet<String>()
    for (row in 0 until tree.rowCount) {
      val path = tree.getPathForRow(row)
      if (tree.isExpanded(path)) ((path.lastPathComponent as? DefaultMutableTreeNode)?.userObject as? FileNode)?.let { open += it.path }
    }
    val selected = choices.fileOf(now.threadId)
    // The folders on the way to the selected file are open, so the file is in sight.
    if (selected != null) {
      var at = selected.substringBeforeLast('/', "")
      while (at.isNotEmpty()) {
        open += at
        at = at.substringBeforeLast('/', "")
      }
    }
    val onWay = withFoldersAbove(open)
    filling = true
    try {
      root.userObject = TopRow(wantedTop)
      root.removeAllChildren()
      val toOpen = ArrayList<DefaultMutableTreeNode>()
      var toSelect: DefaultMutableTreeNode? = null
      fun add(parent: DefaultMutableTreeNode, nodes: List<FileNode>) {
        for (node in nodes) {
          val made = DefaultMutableTreeNode(node)
          parent.add(made)
          // A row of several folders is on the way when the path goes through it. A short list is all open.
          if (node.folder && (shownAs != FilesShow.ALL || node.path in onWay)) toOpen += made
          if (!node.folder && node.path == selected) toSelect = made
          add(made, node.children)
        }
      }
      add(root, wanted)
      model.reload()
      tree.expandPath(TreePath(root.path))
      for (node in toOpen) tree.expandPath(TreePath(node.path))
      toSelect?.let { tree.selectionPath = TreePath(it.path) }
      if (first) tree.scrollRowToVisible(0)
    }
    finally {
      filling = false
    }
  }

  /** Opens the folders on the way to the selected file and selects it, when the tree has it and does not show it selected yet. */
  private fun reveal() {
    val selected = thread?.threadId?.let { choices.fileOf(it) } ?: return
    if (selectedNode()?.path == selected) return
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

  /** The menu of a row: of a file, or of a folder. */
  private fun rowMenu(node: Any?): javax.swing.JPopupMenu? {
    val entries: List<Pair<String, () -> Unit>> = when {
      node is FileNode && !node.folder -> listOf(
        "Open" to { open(node.path, preview = false) },
        "Edit File" to { edit(node.path) },
        "Add File to Message" to { addToMessage(node.path) },
        "Copy Path" to { copyPath(node.path) },
      )
      node is FileNode -> listOfNotNull("Copy Path" to { copyPath(node.path) }, ("New File…" to { askNewFile(node.path) }).takeIf { node.status != FileStatus.IGNORED })
      node is TopRow -> listOf("Copy Path" to { copyPath("") }, "New File…" to { askNewFile("") })
      else -> return null
    }
    return javax.swing.JPopupMenu().apply { for ((name, run) in entries) add(javax.swing.JMenuItem(name).apply { addActionListener { run() } }) }
  }

  /**
   * Opens the file at [path] of the thread's folder as a tab that is read. A file that is binary or too large is
   * not opened: the line under the tree says why.
   */
  internal fun open(path: String, preview: Boolean) {
    val now = thread ?: return
    scope.launch {
      val refusal = withContext(Dispatchers.IO) { notShown(now.folder, path) }
      if (thread?.threadId != now.threadId || thread?.folder != now.folder) return@launch
      if (refusal != null) {
        say(refusal)
        return@launch
      }
      val opened = openInEditor(project, now.folder, path, preview, owner = owner(now)) { thread?.threadId == now.threadId && thread?.folder == now.folder }
      if (thread?.threadId == now.threadId) say(if (opened) "" else cannotOpen(path))
    }
  }

  /** Opens the file at [path] where it can be edited. */
  internal fun edit(path: String) {
    val now = thread ?: return
    scope.launch {
      val refusal = withContext(Dispatchers.IO) { notShown(now.folder, path) }
      if (thread?.threadId != now.threadId || thread?.folder != now.folder) return@launch
      if (refusal != null) {
        say(refusal)
        return@launch
      }
      val opened = openInEditor(project, now.folder, path, editable = true, owner = owner(now)) { thread?.threadId == now.threadId && thread?.folder == now.folder }
      if (thread?.threadId == now.threadId) say(if (opened) "" else cannotOpen(path))
    }
  }

  /** Why the file at [path] of [folder] is not opened as text: it is binary, or too large. Null for a file that is. Off the UI thread. */
  private fun notShown(folder: String, path: String): String? {
    val inside = insideFolder(Path.of(folder), path) ?: return null
    return when (readText(Path.of(folder), inside)) {
      FileText.TooLarge -> previewMessage(PreviewKind.TOO_LARGE)
      FileText.Binary -> previewMessage(PreviewKind.BINARY)
      else -> null
    }
  }

  /** Whom a tab opened from this window belongs to: the thread that is shown. */
  private fun owner(now: ThreadPanelState) = j3.ui.files.Owner(now.threadId, now.projectPath, now.folder)

  private fun cannotOpen(path: String) = "$path cannot be opened: it is gone, or it is not inside the thread's folder."

  /**
   * Puts a mention of the file into the draft of the thread's message. A conversation that is not in front, as
   * behind the tab of a file, is brought to the front with the caret in its box. Nothing is sent.
   */
  internal fun addToMessage(path: String) {
    val now = thread ?: return
    if (visibleThread() == now.threadId) ComposerRequests.insert(now.threadId, mention(path))
    else j3.ui.files.addToThread(project, now.threadId, path)
    say("Added to the message.")
  }

  private fun copyPath(path: String) {
    val now = thread ?: return
    CopyPasteManager.getInstance().setContents(StringSelection(if (path.isEmpty()) now.folder else Path.of(now.folder, path).toString()))
    say("Copied.")
  }

  /** The folder a new file goes into: that of the selected row, and the top with nothing selected. */
  fun newFileBase(): String = selectedNode()?.takeIf { it.status != FileStatus.IGNORED }?.let { if (it.folder) it.path else it.path.substringBeforeLast('/', "") }.orEmpty()

  /** Asks for the name of a new file in the folder [base] of the thread's folder, and makes it. */
  fun askNewFile(base: String = newFileBase()) {
    val existing = listed?.paths?.toSet().orEmpty()
    val asked = Messages.showInputDialog(
      project, if (base.isEmpty()) "Name of the new file:" else "Name of the new file in $base:", "New File", null, "",
      object : InputValidatorEx {
        override fun getErrorText(input: String): String? = (newFileTarget(base, input, existing) as? NewFileTarget.Refused)?.reason
        override fun checkInput(input: String): Boolean = getErrorText(input) == null
        override fun canClose(input: String): Boolean = checkInput(input)
      },
    ) ?: return
    newFile(base, asked)
  }

  /** Makes the empty file that [typed] names below [base], never over a file that is there, and opens it for editing. What happened is said under the tree. */
  internal fun newFile(base: String, typed: String) {
    val now = thread ?: return
    val target = newFileTarget(base, typed, listed?.paths?.toSet().orEmpty())
    if (target !is NewFileTarget.Ok) {
      say((target as NewFileTarget.Refused).reason)
      return
    }
    scope.launch {
      val refusal = withContext(Dispatchers.IO) { createNewFile(Path.of(now.folder), target.relative) }
      if (thread?.threadId != now.threadId || thread?.folder != now.folder) return@launch
      if (refusal != null) {
        say(refusal)
        return@launch
      }
      ownReads++
      choices.pickFile(now.threadId, target.relative)
      render(thread)
      edit(target.relative)
    }
  }

  private companion object {
    /** Expand all opens this many rows at most. */
    const val EXPAND_ALL_ROWS = 5_000
  }
}
