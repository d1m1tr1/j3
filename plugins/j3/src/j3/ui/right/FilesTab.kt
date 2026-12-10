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
import j3.ui.J3Palette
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
 * With [line] the caret goes to that line, which is brought into the middle of the tab.
 * Called on the UI thread; the disk is read off it.
 */
internal suspend fun openInEditor(
  project: Project, folder: String, path: String, preview: Boolean = false, editable: Boolean = false, owner: j3.ui.files.Owner? = null,
  /** The line the tab is to show, counted from 1; null for wherever the tab is. */
  line: Int? = null,
  /** Where the tab opens when not where the platform puts it: asked on the UI thread right before the opening. */
  column: (() -> TabColumn)? = null,
  stillWanted: () -> Boolean = { true },
): Boolean = openPlaced(project, folder, path, preview, editable, owner, line, stillWanted = stillWanted, column = column) != Placed.REFUSED

/** The column of tabs a tab opens in: one that is there ([window]), or a new one split off to the right of the tab in front. */
internal class TabColumn(val window: com.intellij.openapi.fileEditor.impl.EditorWindow?)

/**
 * How [openPlaced] ended: nothing opened because the file is not one of the folder ([REFUSED]) or is not wanted any
 * more ([NOT_WANTED]); a tab opened, at the place asked for or left where the user put it meanwhile ([OPENED]); or,
 * that place not being in its text, left where it was ([AT_TOP]: a tab that just opened is at its top).
 */
internal enum class Placed { REFUSED, NOT_WANTED, OPENED, AT_TOP }

/**
 * [openInEditor], for a caller that has more to ask. [inside] is asked off the UI thread once the file was found,
 * as the last thing before the tab opens: false opens nothing ([Placed.REFUSED]). [stillWanted] is asked on the UI
 * thread right before the opening and reads only what is kept in memory. [place] finds the line to show, counted
 * from 1, in the text the tab holds once it is open, off the UI thread: the place is looked for in what is shown,
 * not in what was read before; null from it, or a text that changed under every look, moves nothing
 * ([Placed.AT_TOP]), and a caret the user moved or a text the user typed in since the tab opened is never moved
 * ([findPlace]). Call on the UI thread.
 */
internal suspend fun openPlaced(
  project: Project, folder: String, path: String, preview: Boolean = false, editable: Boolean = false, owner: j3.ui.files.Owner? = null,
  line: Int? = null,
  inside: () -> Boolean = { true },
  stillWanted: () -> Boolean = { true },
  column: (() -> TabColumn)? = null,
  place: (suspend (String) -> Int?)? = null,
): Placed {
  // What the user does from here on in a tab of the file: a caret they moved and a text they typed in are theirs, and
  // stay. Watched from the ask, in the tabs of the file that are open already, and in the tab that opens.
  val asking = com.intellij.ide.IdeEventQueue.getInstance().trueCurrentEvent
  var ours = false
  var touched = false
  fun seen() {
    val event = com.intellij.ide.IdeEventQueue.getInstance().trueCurrentEvent
    val external = com.intellij.psi.ExternalChangeActionUtil.isExternalChangeInProgress() || com.intellij.psi.ExternalChangeActionUtil.isExternalDocumentChangeInProgress()
    if (userTouched(isInput(event), asking = event != null && event === asking, external = external, ours = ours)) touched = true
  }
  val watch = com.intellij.openapi.util.Disposer.newDisposable("j3 place of a tab")
  val watched = HashSet<com.intellij.openapi.editor.Editor>()
  val documents = HashSet<com.intellij.openapi.editor.Document>()
  fun watch(editor: com.intellij.openapi.editor.Editor) {
    if (watched.add(editor)) editor.caretModel.addCaretListener(object : com.intellij.openapi.editor.event.CaretListener {
      override fun caretPositionChanged(event: com.intellij.openapi.editor.event.CaretEvent) = seen()
    }, watch)
    if (documents.add(editor.document)) editor.document.addDocumentListener(object : com.intellij.openapi.editor.event.DocumentListener {
      override fun documentChanged(event: com.intellij.openapi.editor.event.DocumentEvent) = seen()
    }, watch)
  }
  try {
    val wanted = folder.trimEnd('/') + "/" + path
    if (place != null || line != null) {
      for (open in com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).allEditors) {
        if (open is com.intellij.openapi.fileEditor.TextEditor && open.file?.path == wanted) watch(open.editor)
      }
      // A tab of the file that another ask opens while the disk is read here is watched from its start too.
      com.intellij.openapi.editor.EditorFactory.getInstance().addEditorFactoryListener(object : com.intellij.openapi.editor.event.EditorFactoryListener {
        override fun editorCreated(event: com.intellij.openapi.editor.event.EditorFactoryEvent) {
          val made = event.editor
          if (made.project == project && com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().getFile(made.document)?.path == wanted) watch(made)
        }
      }, watch)
    }
    val file = withContext(Dispatchers.IO) {
      val inside = insideFolder(Path.of(folder), path)
      val found = inside?.let { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(it.file) }?.takeIf { !it.isDirectory }
      // Looked at again after the file was found: a link put on the way in the meantime is refused.
      found?.takeIf { insideFolder(Path.of(folder), path)?.file == inside.file && !it.`is`(com.intellij.openapi.vfs.VFileProperty.SYMLINK) && inside() }
    } ?: return Placed.REFUSED
    // The panel may have gone on to another thread while the disk was read: its file is not opened then.
    if (project.isDisposed || !stillWanted()) return Placed.NOT_WANTED
    if (owner != null) file.putUserData(j3.ui.files.OWNER, owner)
    if (editable) j3.ui.files.UnlockedFiles.of(project).unlock(file)
    val manager = FileEditorManagerEx.getInstanceEx(project)
    val beside = column?.invoke()
    val options = FileEditorOpenOptions(requestFocus = !preview, usePreviewTab = preview)
    val opened = when {
      beside == null -> manager.openFile(file, null, options)
      beside.window != null -> manager.openFile(file, beside.window, options)
      else -> manager.openFile(file, null, options.copy(openMode = com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl.OpenMode.RIGHT_SPLIT))
    }
    val editor = opened.allEditors.filterIsInstance<com.intellij.openapi.fileEditor.TextEditor>().firstOrNull()?.editor
    // A file that was in the tab of a click and is now opened to stay keeps its tab.
    if (!preview) (manager.getComposite(file) as? com.intellij.openapi.fileEditor.impl.EditorComposite)?.let { if (it.isPreview) it.isPreview = false }
    if (editor == null) return Placed.OPENED
    watch(editor)
    val document = editor.document
    fun show(at: Int) {
      ours = true
      try {
        editor.caretModel.moveToLogicalPosition(com.intellij.openapi.editor.LogicalPosition(at, 0))
        editor.scrollingModel.scrollToCaret(com.intellij.openapi.editor.ScrollType.CENTER)
      }
      finally {
        ours = false
      }
    }
    // A line that was asked for is put only into a tab the user left alone since the ask.
    if (line != null && !touched) j3.nav.caretLineFor(line, document.lineCount)?.let(::show)
    if (place == null) return Placed.OPENED
    // The place is found in the text the tab shows, which may be newer than what was read to find the file.
    val tab = TabText({ document.modificationStamp }, { document.immutableCharSequence.toString() }, { touched }, { editor.isDisposed })
    return when (val found = findPlace(tab, PLACE_LOOKS) { text -> withContext(Dispatchers.Default) { place(text) } }) {
      is PlaceFound.Put -> j3.nav.caretLineFor(found.line, document.lineCount)?.let { show(it); Placed.OPENED } ?: Placed.AT_TOP
      // The user is at work in the tab: it is theirs, and nothing is said of a place.
      PlaceFound.Touched -> Placed.OPENED
      PlaceFound.NotFound -> Placed.AT_TOP
      PlaceFound.Gone -> Placed.NOT_WANTED
    }
  }
  finally {
    com.intellij.openapi.util.Disposer.dispose(watch)
  }
}

/** How often the place of a tab is looked for in its text when the text changed under the look. */
private const val PLACE_LOOKS = 3

/**
 * What was read of a folder for the tree. [notes] are the branches of the repositories in it, by their folders, and
 * [repos] those folders with what each repository is called: both empty for a folder with one repository at most.
 */
private data class Listed(
  val paths: List<String>, val ignored: List<String>, val touched: Set<String>, val repository: Boolean,
  val notes: Map<String, String> = emptyMap(), val repos: List<Pair<String, String>> = emptyList(),
  /** The links among [paths], with where each leads. */
  val links: Map<String, String> = emptyMap(),
)

/** What the window lists: the folders, and what is known of each when it was asked for. */
private data class ListKey(val roots: List<FilesRoot>, val reads: Long, val repos: List<j3.repos.Repo>)

/** The first row of a folder of the tree. */
private data class TopRow(val row: RootRow, val root: FilesRoot)

/** A row below it: a file or a folder of [root]. */
private data class Entry(val root: FilesRoot, val node: FileNode)

/** The dot of a project, in its colour, before its name. */
private class Dot(private val colour: java.awt.Color) : javax.swing.Icon {
  override fun getIconWidth(): Int = JBUI.scale(16)
  override fun getIconHeight(): Int = JBUI.scale(16)
  override fun paintIcon(c: java.awt.Component?, g: Graphics, x: Int, y: Int) {
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      g2.color = colour
      val size = JBUI.scale(8)
      g2.fillOval(x + (iconWidth - size) / 2, y + (iconHeight - size) / 2, size, size)
    }
    finally {
      g2.dispose()
    }
  }
}

/**
 * The Files window: the switch All / Changed / This thread, and the files of where the user is as a tree: the
 * folder of the thread in front, else the folder of the project of the filter, else every project as a row of its own, each with the mark of its type and its name in the colour of what git says of it. The list is git's when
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
  /** Where the user is; null while that is not known yet. */
  private val place: StateFlow<j3.repos.Place?> = MutableStateFlow(null),
  /** The projects of j3, in their order. Off the UI thread. */
  private val projects: () -> List<String> = { emptyList() },
) : JPanel(BorderLayout()), Disposable {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
  private val filter = JBTextField().apply { emptyText.text = "Go to file" }
  private val filterRow = JPanel(BorderLayout()).apply { border = JBUI.Borders.empty(0, 8, 6, 8); add(filter, BorderLayout.CENTER); isVisible = false; isOpaque = false }
  /** The entries of the switch that are on show, in the order of its tabs. */
  private var shows: List<FilesShow> = emptyList()

  /** The switch, as the board `Filters` draws it: underlined tabs, the count of Changed dim beside its word, 6 by 10 around the row and a line under it. */
  private val tabs = j3.ui.J3Tabs { at -> shows.getOrNull(at)?.let { pick(it) } }
  private val pillRow = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply { border = JBUI.Borders.compound(JBUI.Borders.customLineBottom(J3Colors.line), JBUI.Borders.empty(6, 10)); isOpaque = false; add(tabs) }
  private val treeRoot = DefaultMutableTreeNode()
  private val model = DefaultTreeModel(treeRoot)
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

  private val listWanted = MutableStateFlow<ListKey?>(null)

  /** The folders that are shown, and the thread in front when the one folder is its. */
  private var roots: List<FilesRoot> = emptyList()
  private var thread: ThreadPanelState? = null

  /** What was read of each folder, by the key of its root. */
  private var listed: Map<String, Listed>? = null
  private var rows: List<Pair<FilesRoot, List<FileNode>>>? = null

  /** Whether the changes were read when the tree on screen was built. */
  private var builtKnown = false

  /** What the tree on screen was built from. */
  private var built: List<TreeKey>? = null

  /** The projects of j3 as they were last read, for the place that is every project. */
  private val known = MutableStateFlow<List<String>>(emptyList())

  /** Whether the window is on screen. */
  private val onScreen = MutableStateFlow(false)

  /** The repositories of the thread whose conversation was last in front, with its id. */
  private var threadRepos: Pair<String, List<j3.repos.Repo>>? = null

  /** The one folder that is shown; null when there is none, or several. */
  private val root: FilesRoot? get() = roots.singleOrNull()

  /** Goes up when this window changed the folder itself: the folder is listed again. */
  private var ownReads = 0L

  private val treeScroll = JBScrollPane(tree).apply { border = JBUI.Borders.empty(0, 6) }

  /** Before the first read ends, and after it ended with nothing (board `FilesStates`). */
  private val reading = ReadingView(24) { project.getService(j3.ui.panel.ThreadPanelController::class.java)?.refresh(); ownReads++; render() }.apply { isVisible = false }

  /** When the read of the folders shown now began: the reading state shows once it ran [READING_SHOWN_AFTER_MS]. */
  private var readingSince = System.currentTimeMillis()
  private val readingTimer = javax.swing.Timer(READING_SHOWN_AFTER_MS.toInt()) { showReadState() }.apply { isRepeats = false }

  /** What the list shows now, for a dev run. */
  fun readSaid(): String = if (reading.isVisible) reading.said else "rows"

  /**
   * The reading state, or the rows: before the files are listed, and in Changed before the changes are read, the
   * turning mark with its words; an empty Changed says so; a failed read of the changes says why, with Try again.
   */
  private fun showReadState() {
    val only = root
    val show = showKey()?.let { choices.showOf(it) } ?: FilesShow.ALL
    // A place of several repositories reads each by itself: Changed is read once each of them was.
    val changesRead = only == null || thread?.sinceStart != null || thread?.repoChanges?.all { it.changes != null || it.notRead } == true
    val listedEnded = listed != null
    val changed = show == FilesShow.CHANGED && listedEnded && only != null && shows.contains(FilesShow.CHANGED)
    val ended = listedEnded && (!changed || changesRead)
    // All lists what is there, also nothing; Changed says when nothing changed.
    val rows = if (changed && ended && only != null) shownOf(only).size else 1
    val problem = if (changed) thread?.sinceStart?.problem else null
    val state = if (roots.isEmpty()) ListShown.Rows
                else listShown(ended, System.currentTimeMillis() - readingSince, rows, problem, if (show == FilesShow.CHANGED) Reading.CHANGES else Reading.FILES, only?.name.orEmpty())
    if (state == ListShown.Waiting && !readingTimer.isRunning) readingTimer.restart()
    val shown = state != ListShown.Rows && state != ListShown.Waiting
    reading.isVisible = shown
    if (shown) reading.show(state, only?.let { rootRow(it.name, it.folder, System.getProperty("user.home")) })
    treeScroll.isVisible = !shown
  }

  /** True while the tree is filled: a selection made then is not the user's. */
  private var filling = false

  init {
    tree.rowHeight = JBUI.scale(22)
    tree.cellRenderer = object : ColoredTreeCellRenderer() {
      override fun customizeCellRenderer(tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean) {
        font = tree.font
        toolTipText = null
        when (val shown = (value as? DefaultMutableTreeNode)?.userObject) {
          is TopRow -> {
            // One folder has the mark of a folder. Among several, each project has its dot, in its colour.
            icon = if (roots.size > 1) J3Palette.projects[j3.ui.projectColor(shown.row.name)].let { Dot(com.intellij.ui.JBColor(it.light, it.dark)) } else J3Icons.of(FolderTone.OTHER)
            // The board's weight 500: the name alone is drawn with it, by a font of its own.
            font = mediumWeight(tree.font)
            append(shown.row.name, SimpleTextAttributes.REGULAR_ATTRIBUTES)
            append("  " + shown.row.path, SimpleTextAttributes(SimpleTextAttributes.STYLE_SMALLER, J3Colors.dim))
          }
          is Entry -> {
            val node = shown.node
            val mark = if (node.folder) J3Icons.of(treeFolderTone(node.name)) else TypeMarkIcon(typeMark(node.name.substringAfterLast('/')))
            // A link has the small arrow at its mark, and says where it leads under the pointer.
            icon = if (node.link != null) j3.ui.files.LinkMarkIcon(mark) else mark
            node.link?.let { toolTipText = linkTip(it) }
            val colour = when (node.status) {
              FileStatus.ADDED -> J3Colors.fileAdded
              FileStatus.MODIFIED -> J3Colors.fileModified
              FileStatus.IGNORED -> J3Colors.fileIgnored
              null -> null
            }
            append(node.name, if (colour == null || selected) SimpleTextAttributes.REGULAR_ATTRIBUTES else SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, colour))
            // The branch of a repository, or the count of its files: dim, after the name.
            node.note?.let { append("  $it", SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, J3Colors.dim)) }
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
    add(JPanel(BorderLayout()).apply {
      isOpaque = false
      add(reading, BorderLayout.NORTH)
      add(treeScroll, BorderLayout.CENTER)
    }, BorderLayout.CENTER)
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
      val entry = selectedEntry() ?: return@addTreeSelectionListener
      if (!entry.node.folder) choices.pickFile(entry.root.key, entry.node.path)
    }
    // On the release, along the whole row (a folder's handle aside): a click that moved a pixel still opens, and the
    // row is found again by its folder and path when the tree was built anew between press and release.
    val rowClick = j3.ui.ReleaseClick(j3.ui.ReleaseClick.slop(), at = { point -> rowKeyAt(point) }) { (rootKey, path), clicks ->
      // A project's own row: it opens and closes.
      if (path == null) {
        topNode(rootKey)?.let { node ->
          val at = TreePath(node.path)
          tree.selectionPath = at
          if (clicks == 1) { if (tree.isExpanded(at)) tree.collapsePath(at) else tree.expandPath(at) }
        }
        return@ReleaseClick
      }
      val entry = entryOf(rootKey, path) ?: return@ReleaseClick
      selectEntry(entry)
      if (entry.node.folder) {
        if (clicks == 1) toggleFolder(entry)
      }
      else if (clicks == 1) open(entry.node.path, preview = true, entry.root) else if (clicks == 2) open(entry.node.path, preview = false, entry.root)
    }
    tree.addMouseListener(rowClick)
    tree.addMouseMotionListener(rowClick)
    // Our single click opens and closes a folder: the tree's own double click would turn it back.
    tree.toggleClickCount = 0
    // The row under the pointer is lit along its whole width: it is one target.
    com.intellij.ui.hover.TreeHoverListener.DEFAULT.addTo(tree)
    tree.registerKeyboardAction({ selectedEntry()?.takeIf { !it.node.folder }?.let { open(it.node.path, preview = false, it.root) } }, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), JComponent.WHEN_FOCUSED)
    tree.addMouseListener(object : PopupHandler() {
      override fun invokePopup(comp: java.awt.Component, x: Int, y: Int) {
        val path = tree.getClosestPathForLocation(x, y) ?: return
        if (tree.getPathBounds(path)?.contains(x, y) != true) return
        tree.selectionPath = path
        rowMenu((path.lastPathComponent as? DefaultMutableTreeNode)?.userObject)?.show(comp, x, y)
      }
    })
    scope.launch {
      combine(threadState, place, known, choices.files, choices.shows) { _, _, _, _, _ -> }.collect { render() }
    }
    scope.launch {
      // The projects of j3 are a file: read off the UI thread, when the place is told, and again with it.
      // Only while the window is on screen, and again when it comes back: a hidden window reads nothing.
      combine(place, onScreen) { _, shown -> shown }.collectLatest { shown -> if (shown) known.value = runInterruptible(Dispatchers.IO) { projects() } }
    }
    // A window that is hidden reads nothing; it reads again when it is back in sight.
    addHierarchyListener { event ->
      if (event.changeFlags and java.awt.event.HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) {
        onScreen.value = isShowing
        render()
      }
    }
    scope.launch {
      listWanted.collectLatest { key ->
        if (key == null) return@collectLatest
        // Interruptible: a place that the window leaves stops the git command that lists for it.
        val read = runInterruptible(Dispatchers.IO) { key.roots.associate { it.key to list(it, key) } }
        // Asked for by a place that the window has left since.
        if (listWanted.value != key) return@collectLatest
        listed = read
        showRows()
      }
    }
  }

  /** Reads one folder: its files, what git ignores, what the thread touched, and its repositories with their branches, each asked once. Off the UI thread. */
  private fun list(root: FilesRoot, key: ListKey): Listed {
    val folder = Path.of(root.folder)
    // Several folders share the cap of one.
    val limit = (20_000 / key.roots.size).coerceAtLeast(2_000)
    val below = reposBelow(root.folder, key.repos)
    fun real(path: String): String? = try { Path.of(path).toRealPath().toString() } catch (_: java.io.IOException) { null }
    // A repository inside the folder has its files listed by itself: git names a submodule in its parent as one entry.
    // Each is checked before it is read, and git runs in the real path that was checked: see [readRepos].
    val read = readRepos(
      real(root.folder), below, { real(it) },
      note = { at, repo ->
        val branch = if (!repo.initialised) null else j3.git.showGit(at, "symbolic-ref", "--short", "-q", "HEAD", folder = root.folder).takeIf { it.ok }?.output?.takeIf { it.isNotEmpty() }
        val head = if (!repo.initialised || branch != null) null else j3.git.showGit(at, "rev-parse", "--short", "HEAD", folder = root.folder).takeIf { it.ok }?.output?.takeIf { it.isNotEmpty() }
        branchNote(repo.initialised, branch, head)
      },
      files = { at -> listFiles(Path.of(at), limit) },
    )
    val all = below.map { it.second }
    val paths = withoutBlocked(withRepoFiles(listFiles(folder, limit), read.files), read.blocked).take(limit)
    return Listed(
      paths, withoutBlocked(ignoredEntries(folder), read.blocked),
      root.threadId?.let { touchedOf(it, root.folder) }.orEmpty(),
      // Changes are known for the folder of a thread only: a project with no thread in front has no Changed and no legend.
      repository = root.threadId != null && (Files.exists(folder.resolve(".git")) || below.isNotEmpty()),
      notes = read.notes, repos = below.map { (at, repo) -> at to j3.repos.repoLabel(repo, all) },
      // A link is told from a file here, where the disk is read; its row says so and names where it leads.
      links = linksAmong(folder, paths),
    )
  }

  override fun dispose() {
    scope.cancel()
    removeAll()
  }

  private fun selectedEntry(): Entry? = (tree.lastSelectedPathComponent as? DefaultMutableTreeNode)?.userObject as? Entry

  /**
   * Selects the file at [absolutePath] in the tree, when it is inside a folder that is shown. The disk is asked off
   * the UI thread. A file of another place is said in the line under the tree.
   */
  fun locate(absolutePath: String) {
    val shown = roots
    if (shown.isEmpty()) return
    scope.launch {
      val found = withContext(Dispatchers.IO) { shown.firstNotNullOfOrNull { root -> insideFolder(Path.of(root.folder), absolutePath)?.let { root to it } } }
      // The window may have gone on to another place while the disk was read.
      if (roots != shown) return@launch
      if (found == null) say("${absolutePath.substringAfterLast('/')} is not inside ${if (shown.size == 1 && shown[0].threadId != null) "the thread's folder" else "a folder that is shown"}.")
      else {
        say("")
        // The file may not be among what the filter finds, or among what the switch lists.
        if (filter.text.isNotEmpty()) filter.text = ""
        val key = showKey()
        if (key != null && found.second.relative !in shownOf(found.first)) choices.show(key, FilesShow.ALL)
        choices.pickFile(found.first.key, found.second.relative)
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
    val nodes = treeRoot.breadthFirstEnumeration()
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

  /** Whether there is a folder to act in. */
  fun hasThread(): Boolean = roots.isNotEmpty()

  /** A line for whoever checks the window without looking at it. */
  fun describe(): String {
    val labels = tabs.said()
    val drawn = (0 until minOf(tree.rowCount, 60)).mapNotNull { row ->
      when (val shown = (tree.getPathForRow(row).lastPathComponent as? DefaultMutableTreeNode)?.userObject) {
        is Entry -> shown.node.let { node ->
          (if (node.folder) "[${treeFolderTone(node.name).name.lowercase()}]" else typeMark(node.name.substringAfterLast('/')).text) + " " + node.name + (node.note?.let { " ($it)" } ?: "") + " " + (node.status?.name?.lowercase() ?: "plain")
        }
        is TopRow -> "<${shown.row.name} ${shown.row.path}>"
        else -> null
      }
    }
    return "show=${showKey()?.let { choices.showOf(it) }} labels=$labels roots=${roots.map { it.name }} files=${listed?.values?.sumOf { it.paths.size }} links=${listed?.values?.flatMap { it.links.keys }} " +
           "rows=${tree.rowCount} shown=$drawn selected=${root?.let { choices.fileOf(it.key) }} filter=${filterRow.isVisible} legend=${legend.isVisible} status='${status.text}'"
  }

  private fun say(text: String) {
    status.text = text
    status.isVisible = text.isNotEmpty()
  }

  /** What the choice of the switch is remembered under: the one folder's key, and one key for every project together. */
  private fun showKey(): String? = when (roots.size) {
    0 -> null
    1 -> roots[0].key
    else -> "projects"
  }

  private fun pick(show: FilesShow) {
    choices.show(showKey() ?: return, show)
  }

  private fun render() {
    val state = threadState.value
    // The thread the windows are about keeps the tree while a file or a diff of it is in front.
    val about = state?.let { FilesRoot(it.threadId, it.threadId, it.projectPath, it.project.ifEmpty { it.folder.trimEnd('/').substringAfterLast('/') }, it.folder) }
    val wanted = filesRoots(place.value, known.value, about)
    if (wanted != roots) {
      // Nothing of the place that was shown stays: its files, its filter, the entries of its switch and its legend go.
      roots = wanted
      readingSince = System.currentTimeMillis()
      listed = null
      rows = null
      built = null
      shows = emptyList()
      tabs.show(emptyList(), -1)
      legend.isVisible = false
      filling = true
      try {
        filter.text = ""
        filterRow.isVisible = false
        treeRoot.userObject = null
        treeRoot.removeAllChildren()
        model.reload()
      }
      finally {
        filling = false
      }
      say("")
      tree.emptyText.text = if (wanted.isEmpty()) "Open a thread to see its files." else ""
    }
    // What is known of the thread in front counts only for the folder that is its.
    thread = state?.takeIf { now -> root?.let { it.threadId == now.threadId && it.folder == now.folder } == true }
    tree.isRootVisible = roots.size == 1
    tree.showsRootHandles = true
    pillRow.isVisible = roots.isNotEmpty()
    (place.value as? j3.repos.Place.Thread)?.let { threadRepos = it.threadId to it.repos }
    val work = if (roots.isEmpty() || !isShowing) null else ListKey(roots, (thread?.folderReads ?: 0) + ownReads, placeRepos(place.value, about, threadRepos))
    // Set also when there is nothing to read: a read that is on its way for what the window has left is dropped.
    listWanted.value = work
    // The colours follow the changes, also when the list of files is the same; so do the switch and the selection.
    if (work != null && listed != null) showRows()
    showReadState()
  }

  /** The changes of [root]: known for the folder of the thread in front, of its own repository and of every other one in it. */
  private fun changes(root: FilesRoot): List<FileChange> {
    val now = thread?.takeIf { it.threadId == root.threadId } ?: return emptyList()
    val others = underRoot(root.folder, (now.repoChanges.orEmpty() + now.others).map { it.repo.root to it.changes?.files.orEmpty() })
    return (now.sinceStart?.files.orEmpty() + others).distinctBy { it.path }
  }

  /** The paths of [root] that the switch lists now. */
  private fun shownOf(root: FilesRoot): List<String> {
    val read = listed?.get(root.key) ?: return emptyList()
    return shownPaths(showKey()?.let { choices.showOf(it) } ?: FilesShow.ALL, read.paths, changes(root), read.touched)
  }

  /** Puts the switch and the files on screen, as a tree or as what the filter finds. The tree is left alone when its rows are the same. */
  private fun showRows() {
    val read = listed ?: return
    val key = showKey() ?: return
    val show = choices.showOf(key)
    val home = System.getProperty("user.home")
    val query = filter.text.trim()
    val keys = roots.mapNotNull { root ->
      read[root.key]?.let { TreeKey(it.paths, it.ignored, changes(root), show, query, rootRow(root.name, root.folder, home), it.touched, it.notes, it.repos, it.links) }
    }
    // This runs with every word of the agent: the same files, changes and choice are the tree that is there.
    // The tree is the same; whether the changes are read may not be: the count and the state follow it.
    val changesKnown = thread?.sinceStart != null || thread?.repoChanges != null
    if (keys == built && changesKnown == builtKnown) {
      reveal()
      return
    }
    builtKnown = changesKnown
    built = keys
    val one = root?.let { read[it.key] }
    val words = (if (one != null) showTabs(if (one.repository) changedCount(one.paths, changes(root!!)) else null, one.paths.any { it in one.touched }) else showTabs(null, false))
      // Until the changes are read, Changed counts «…», never 0.
      .map { (show, word) -> show to if (show == FilesShow.CHANGED && !changesKnown) word.copy(countText = countShown(word.count, readEnded = false)) else word }
    // A choice that has no entry any more is All again.
    val shownAs = show.takeIf { wanted -> words.any { it.first == wanted } } ?: FilesShow.ALL
    shows = words.map { it.first }
    tabs.show(words.map { it.second }, shows.indexOf(shownAs))
    showReadState()
    pillRow.revalidate()
    pillRow.repaint()
    legend.isVisible = one?.repository == true
    val wanted = roots.map { root ->
      val of = read[root.key]
      val changes = changes(root)
      val paths = if (of == null) emptyList() else shownPaths(shownAs, of.paths, changes, of.touched)
      root to when {
        of == null -> emptyList()
        query.isNotEmpty() -> filteredFiles(paths, query, changes, links = of.links)
        // A short list of a place with several repositories has the repository as its first level, with its count.
        shownAs != FilesShow.ALL && of.repos.isNotEmpty() -> byRepository(paths, changes, of.repos, of.links)
        else -> fileTree(paths, changes, if (shownAs == FilesShow.ALL) of.ignored else emptyList(), if (shownAs == FilesShow.ALL) of.notes else emptyMap(), of.links)
      }
    }
    if (wanted == rows) {
      reveal()
      return
    }
    val first = rows == null
    rows = wanted
    val open = HashSet<Pair<String, String>>()
    for (row in 0 until tree.rowCount) {
      val path = tree.getPathForRow(row)
      if (!tree.isExpanded(path)) continue
      when (val shown = (path.lastPathComponent as? DefaultMutableTreeNode)?.userObject) {
        is Entry -> open += shown.root.key to shown.node.path
        is TopRow -> open += shown.root.key to ""
      }
    }
    val selected = root?.let { choices.fileOf(it.key) }
    val onWay = roots.associate { root ->
      val mine = open.filter { it.first == root.key }.mapTo(HashSet()) { it.second }
      // The folders on the way to the selected file are open, so the file is in sight.
      if (selected != null && roots.size == 1) mine += selected.substringBeforeLast('/', "")
      root.key to withFoldersAbove(mine)
    }
    filling = true
    try {
      treeRoot.removeAllChildren()
      val toOpen = ArrayList<DefaultMutableTreeNode>()
      var toSelect: DefaultMutableTreeNode? = null
      fun add(parent: DefaultMutableTreeNode, root: FilesRoot, nodes: List<FileNode>) {
        for (node in nodes) {
          val made = DefaultMutableTreeNode(Entry(root, node))
          parent.add(made)
          // A row of several folders is on the way when the path goes through it. A short list is all open.
          if (node.folder && (shownAs != FilesShow.ALL || node.path in onWay[root.key].orEmpty())) toOpen += made
          if (!node.folder && roots.size == 1 && node.path == selected) toSelect = made
          add(made, root, node.children)
        }
      }
      if (roots.size == 1) {
        val only = roots[0]
        treeRoot.userObject = TopRow(rootRow(only.name, only.folder, home), only)
        add(treeRoot, only, wanted[0].second)
        toOpen += treeRoot
      }
      else {
        treeRoot.userObject = null
        for ((root, nodes) in wanted) {
          val top = DefaultMutableTreeNode(TopRow(rootRow(root.name, root.folder, home), root))
          treeRoot.add(top)
          add(top, root, nodes)
          // A project is closed until it is opened: every project at once would be a long list.
          if ((root.key to "") in open) toOpen += top
        }
      }
      model.reload()
      for (node in toOpen) tree.expandPath(TreePath(node.path))
      toSelect?.let { tree.selectionPath = TreePath(it.path) }
      if (first) tree.scrollRowToVisible(0)
    }
    finally {
      filling = false
    }
  }

  /** Opens the folders on the way to the selected file and selects it, when the tree has it and does not show it selected yet. */
  /**
   * For a dev run: a press 80 px right of the label of [path]'s row and a release 2 px from it, as a trackpad gives.
   * Says the press point. Whether a row is lit is [hoverForDev]'s.
   */
  internal fun clickRightOfLabelForDev(path: String): String {
    val row = (0 until tree.rowCount).firstOrNull { ((tree.getPathForRow(it)?.lastPathComponent as? DefaultMutableTreeNode)?.userObject as? Entry)?.node?.path == path } ?: return "no row"
    val bounds = tree.getRowBounds(row) ?: return "no bounds"
    val x = bounds.x + bounds.width + 80
    val y = bounds.y + bounds.height / 2
    fun send(id: Int, dx: Int, mask: Int) = tree.dispatchEvent(MouseEvent(tree, id, System.currentTimeMillis(), mask, x + dx, y, 1, false, MouseEvent.BUTTON1))
    send(MouseEvent.MOUSE_PRESSED, 0, MouseEvent.BUTTON1_DOWN_MASK)
    send(MouseEvent.MOUSE_DRAGGED, 1, MouseEvent.BUTTON1_DOWN_MASK)
    send(MouseEvent.MOUSE_RELEASED, 2, 0)
    return "row=$row labelEnd=${bounds.x + bounds.width} pressedAt=$x"
  }

  /**
   * For a dev run: the pointer moved over the row of [path], near the right edge of the tree, as the window gets it.
   * A move sent to the tree itself is never seen by the platform's hover service, which follows the event queue;
   * this one goes through the queue. Says the row it was sent to.
   */
  internal fun hoverForDev(path: String): String {
    val row = (0 until tree.rowCount).firstOrNull { ((tree.getPathForRow(it)?.lastPathComponent as? DefaultMutableTreeNode)?.userObject as? Entry)?.node?.path == path } ?: return "no row"
    // In sight first: the hover service does not know what the scroll pane hides.
    tree.scrollRowToVisible(row)
    val bounds = tree.getRowBounds(row) ?: return "no bounds"
    val x = tree.visibleRect.let { it.x + it.width } - JBUI.scale(8)
    j3.ui.postPointerMoveForDev(tree, x, bounds.y + bounds.height / 2)
    return "row=$row labelEnd=${bounds.x + bounds.width} at=$x of ${tree.width}"
  }

  /** For a dev run: the row the tree has as hovered. */
  internal fun hoveredForDev(): Int = com.intellij.ui.hover.TreeHoverListener.getHoveredRow(tree)

  /**
   * The row of the file tree under [point], along the whole row's width, as its folder's key and its path (null for
   * a project's own row); null beside the rows and on a folder's handle.
   */
  private fun rowKeyAt(point: java.awt.Point): Pair<String, String?>? {
    val row = tree.getClosestRowForLocation(point.x, point.y).takeIf { it >= 0 } ?: return null
    val bounds = tree.getRowBounds(row) ?: return null
    if (point.y < bounds.y || point.y >= bounds.y + bounds.height) return null
    val handle = com.intellij.util.ui.JBUI.scale(TREE_HANDLE)
    return when (val shown = (tree.getPathForRow(row)?.lastPathComponent as? DefaultMutableTreeNode)?.userObject) {
      is Entry -> (shown.root.key to shown.node.path).takeIf { j3.ui.rowTakesClick(shown.node.folder, point.x, bounds.x, handle) }
      is TopRow -> (shown.root.key to null).takeIf { j3.ui.rowTakesClick(true, point.x, bounds.x, handle) }
      else -> null
    }
  }

  private fun topNode(rootKey: String): DefaultMutableTreeNode? = treeRoot.depthFirstEnumeration().asSequence().filterIsInstance<DefaultMutableTreeNode>()
    .firstOrNull { (it.userObject as? TopRow)?.root?.key == rootKey }

  /** The entry of the tree as it is now with the folder [rootKey] and [path]. */
  private fun entryOf(rootKey: String, path: String): Entry? = treeRoot.depthFirstEnumeration().asSequence().filterIsInstance<DefaultMutableTreeNode>()
    .mapNotNull { it.userObject as? Entry }.firstOrNull { it.root.key == rootKey && it.node.path == path }

  private fun nodeOf(entry: Entry): DefaultMutableTreeNode? = treeRoot.depthFirstEnumeration().asSequence().filterIsInstance<DefaultMutableTreeNode>().firstOrNull { it.userObject === entry }

  private fun selectEntry(entry: Entry) {
    val node = nodeOf(entry) ?: return
    tree.selectionPath = TreePath(node.path)
  }

  private fun toggleFolder(entry: Entry) {
    val path = TreePath((nodeOf(entry) ?: return).path)
    if (tree.isExpanded(path)) tree.collapsePath(path) else tree.expandPath(path)
  }

  private fun reveal() {
    val only = root ?: return
    val selected = choices.fileOf(only.key) ?: return
    if (selectedEntry()?.node?.path == selected) return
    val node = treeRoot.depthFirstEnumeration().asSequence().filterIsInstance<DefaultMutableTreeNode>()
      .firstOrNull { (it.userObject as? Entry)?.node?.let { file -> !file.folder && file.path == selected } == true } ?: return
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
  private fun rowMenu(shown: Any?): javax.swing.JPopupMenu? {
    val entries: List<Pair<String, () -> Unit>> = when {
      shown is Entry && !shown.node.folder -> fileMenu(shown.node.path.substringAfterLast('/')).map { name ->
        name to when (name) {
          MENU_OPEN -> { -> open(shown.node.path, preview = false, shown.root) }
          MENU_EDIT -> { -> edit(shown.node.path, shown.root) }
          MENU_ADD -> { -> addToMessage(shown.node.path, shown.root) }
          else -> { -> copyPath(shown.node.path, shown.root) }
        }
      }
      shown is Entry -> listOfNotNull("Copy Path" to { copyPath(shown.node.path, shown.root) }, ("New File…" to { askNewFile(shown.node.path, shown.root) }).takeIf { shown.node.status != FileStatus.IGNORED })
      shown is TopRow -> listOf("Copy Path" to { copyPath("", shown.root) }, "New File…" to { askNewFile("", shown.root) })
      else -> return null
    }
    return javax.swing.JPopupMenu().apply { for ((name, run) in entries) add(javax.swing.JMenuItem(name).apply { addActionListener { run() } }) }
  }

  /**
   * Opens the file at [path] of [at], the one folder when none is named, as a tab that is read. A file that is
   * binary or too large is not opened: the line under the tree says why. A picture and a PDF open in their own tab.
   */
  internal fun open(path: String, preview: Boolean, at: FilesRoot? = root) {
    val now = at ?: return
    scope.launch {
      val refusal = withContext(Dispatchers.IO) { notShown(now.folder, path) }
      if (now !in roots) return@launch
      if (refusal != null) {
        say(refusal)
        return@launch
      }
      val opened = openInEditor(project, now.folder, path, preview, owner = owner(now)) { now in roots }
      if (now in roots) say(if (opened) "" else cannotOpen(path, now))
    }
  }

  /** Opens the file at [path] where it can be edited. A picture and a PDF have no text to edit: they open as [open] opens them. */
  internal fun edit(path: String, at: FilesRoot? = root) {
    val now = at ?: return
    if (opensInOwnTab(path.substringAfterLast('/'))) return open(path, preview = false, at)
    scope.launch {
      val refusal = withContext(Dispatchers.IO) { notShown(now.folder, path) }
      if (now !in roots) return@launch
      if (refusal != null) {
        say(refusal)
        return@launch
      }
      val opened = openInEditor(project, now.folder, path, editable = true, owner = owner(now)) { now in roots }
      if (now in roots) say(if (opened) "" else cannotOpen(path, now))
    }
  }

  /**
   * Why the file at [path] of [folder] is not opened as text: it is binary, or too large. Null for a file that is.
   * Null also for a picture and a PDF: their tab reads the file itself, and the file is not read as text here.
   * Off the UI thread.
   */
  private fun notShown(folder: String, path: String): String? {
    if (opensInOwnTab(path.substringAfterLast('/'))) return null
    val inside = insideFolder(Path.of(folder), path) ?: return null
    return when (readText(Path.of(folder), inside)) {
      FileText.TooLarge -> previewMessage(PreviewKind.TOO_LARGE)
      FileText.Binary -> previewMessage(PreviewKind.BINARY)
      else -> null
    }
  }

  /** Whom a tab opened from this window belongs to: the thread of the folder, or its project when no thread is in front. */
  private fun owner(now: FilesRoot) = j3.ui.files.Owner(now.threadId, now.project, now.folder)

  private fun cannotOpen(path: String, at: FilesRoot) =
    "$path cannot be opened: it is gone, or it is not inside ${if (at.threadId != null) "the thread's folder" else "the project's folder"}."

  /**
   * Puts a mention of the file into the draft of the thread's message. A conversation that is not in front, as
   * behind the tab of a file, is brought to the front with the caret in its box. Nothing is sent. A project with
   * no thread in front has no message to add to.
   */
  internal fun addToMessage(path: String, at: FilesRoot? = root) {
    val threadId = at?.threadId
    if (threadId == null) {
      say("Open a thread to add a file to its message.")
      return
    }
    if (visibleThread() == threadId) ComposerRequests.insert(threadId, mention(path))
    else j3.ui.files.addToThread(project, threadId, path)
    say("Added to the message.")
  }

  private fun copyPath(path: String, at: FilesRoot) {
    CopyPasteManager.getInstance().setContents(StringSelection(if (path.isEmpty()) at.folder else Path.of(at.folder, path).toString()))
    say("Copied.")
  }

  /** The folder a new file goes into: that of the selected row, and the top with nothing selected. */
  fun newFileBase(): String = selectedEntry()?.node?.takeIf { it.status != FileStatus.IGNORED }?.let { if (it.folder) it.path else it.path.substringBeforeLast('/', "") }.orEmpty()

  /** Asks for the name of a new file in the folder [base] of [at], and makes it. With several folders shown, the folder of the selected row. */
  fun askNewFile(base: String = newFileBase(), at: FilesRoot? = selectedEntry()?.root ?: (tree.lastSelectedPathComponent as? DefaultMutableTreeNode)?.userObject.let { (it as? TopRow)?.root } ?: root) {
    if (at == null) {
      say("Select a project to make a file in it.")
      return
    }
    val existing = listed?.get(at.key)?.paths?.toSet().orEmpty()
    val asked = Messages.showInputDialog(
      project, if (base.isEmpty()) "Name of the new file in ${at.name}:" else "Name of the new file in $base:", "New File", null, "",
      object : InputValidatorEx {
        override fun getErrorText(input: String): String? = (newFileTarget(base, input, existing) as? NewFileTarget.Refused)?.reason
        override fun checkInput(input: String): Boolean = getErrorText(input) == null
        override fun canClose(input: String): Boolean = checkInput(input)
      },
    ) ?: return
    newFile(base, asked, at)
  }

  /** Makes the empty file that [typed] names below [base], never over a file that is there, and opens it for editing. What happened is said under the tree. */
  internal fun newFile(base: String, typed: String, at: FilesRoot? = root) {
    val now = at ?: return
    val target = newFileTarget(base, typed, listed?.get(now.key)?.paths?.toSet().orEmpty())
    if (target !is NewFileTarget.Ok) {
      say((target as NewFileTarget.Refused).reason)
      return
    }
    scope.launch {
      val refusal = withContext(Dispatchers.IO) { createNewFile(Path.of(now.folder), target.relative) }
      if (now !in roots) return@launch
      if (refusal != null) {
        say(refusal)
        return@launch
      }
      ownReads++
      choices.pickFile(now.key, target.relative)
      render()
      edit(target.relative, now)
    }
  }

  private companion object {
    /** Expand all opens this many rows at most. */
    const val EXPAND_ALL_ROWS = 5_000
  }
}

/** How wide a folder's handle is, left of its label: the tree's own to open and close. */
private const val TREE_HANDLE = 20
