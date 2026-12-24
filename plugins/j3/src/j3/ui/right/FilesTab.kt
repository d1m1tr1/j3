package j3.ui.right

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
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
import j3.ui.chat.ComposerRequests
import j3.ui.chat.mention
import j3.ui.files.pictureSaid
import j3.ui.kit.KitColor
import j3.ui.kit.KitSizes
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.panel.ThreadPanelState
import j3.ui.windows.J3Icons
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Highlight the range briefly. Selecting the text could attach it to the next message. */
private fun markLocation(editor: com.intellij.openapi.editor.Editor, first: Int, last: Int) {
  val document = editor.document
  val mark = editor.markupModel.addRangeHighlighter(
    com.intellij.openapi.editor.colors.EditorColors.SEARCH_RESULT_ATTRIBUTES,
    document.getLineStartOffset(first), document.getLineEndOffset(last),
    com.intellij.openapi.editor.markup.HighlighterLayer.ADDITIONAL_SYNTAX, com.intellij.openapi.editor.markup.HighlighterTargetArea.LINES_IN_RANGE,
  )
  javax.swing.Timer(2_500) {
    if (!editor.isDisposed && mark.isValid) editor.markupModel.removeHighlighter(mark)
  }.apply { isRepeats = false }.start()
}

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
  html: Boolean = false,
  stillWanted: () -> Boolean = { true },
): Boolean = openPlaced(project, folder, path, preview, editable, owner, line, stillWanted = stillWanted, column = column, html = html) != Placed.REFUSED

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
  html: Boolean = false,
  /** For a location offered in chat, show the saved source from [line] through this line. */
  sourceEndLine: Int? = null,
  diagram: Boolean = false,
  /** Expected `artifactStamp.revision` for an offered HTML file (show_file); checked on first load and reloads an older open tab. */
  expectedStamp: String? = null,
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
    fun pageThread(): String? {
      if (owner == null || !html || !j3.threads.isHtmlPath(path)) return null
      if (owner.threadId != null) return owner.threadId
      val selected = project.service<j3.ui.panel.ThreadPanelController>().selectedThreadId() ?: return null
      return j3.ui.web.htmlThread(owner, j3.sessions.ThreadSessions.getInstance().store.get(selected))
    }
    val threadId = pageThread()
    val wantsPage = j3.ui.web.renderHtml(path, html, threadId, editable, line, place != null) &&
      owner?.folder == folder && j3.ui.web.htmlBrowserEnabled()
    val (file, page) = withContext(Dispatchers.IO) {
      val inside = insideFolder(Path.of(folder), path)
      val found = inside?.let { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(it.file) }?.takeIf { !it.isDirectory }
      // Looked at again after the file was found: a link put on the way in the meantime is refused.
      found?.takeIf { insideFolder(Path.of(folder), path)?.file == inside.file && !it.`is`(com.intellij.openapi.vfs.VFileProperty.SYMLINK) && inside() }
        ?.let { vfile ->
          val localPage = if (wantsPage) {
            j3.ui.web.LocalHtml.from(inside.file, folder, expectedStamp)
              ?: if (expectedStamp != null) return@withContext null else null
          }
          else null
          vfile to localPage
        }
    } ?: return Placed.REFUSED
    // The panel may have gone on to another thread while the disk was read: its file is not opened then.
    if (project.isDisposed || !stillWanted()) return Placed.NOT_WANTED
    if (wantsPage && pageThread() != threadId) return Placed.NOT_WANTED
    if ((sourceEndLine != null || diagram) && com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().isFileModified(file)) return Placed.REFUSED
    if (owner != null) file.putUserData(j3.ui.files.OWNER, owner)
    if (editable) j3.ui.files.UnlockedFiles.of(project).unlock(file)
    val manager = FileEditorManagerEx.getInstanceEx(project)
    val beside = column?.invoke()
    val options = FileEditorOpenOptions(requestFocus = !preview, usePreviewTab = preview)
    val target = if (page != null && threadId != null && j3.ui.web.htmlBrowserEnabled() &&
        j3.sessions.ThreadSessions.getInstance().store.get(threadId)?.workDir == folder) {
      val existing = manager.openFiles.filterIsInstance<j3.ui.web.BrowserTabFile>().firstOrNull {
        it.threadId == threadId && it.local?.file == page.file && it.currentAddress == it.local.url
      }
      if (existing != null && expectedStamp != null) {
        // Reload an older open version when the user opens a newly offered file version.
        manager.closeFile(existing)
        j3.ui.web.BrowserTabFile(threadId, false, page.url, local = page, segment = j3.ui.web.threadSegment(threadId))
      }
      else existing ?: j3.ui.web.BrowserTabFile(threadId, false, page.url, local = page, segment = j3.ui.web.threadSegment(threadId))
    }
    else {
      if (html && !editable && line == null && place == null && j3.threads.isHtmlPath(path)) {
        val reason = when {
          threadId == null -> "no matching thread"
          owner?.folder != folder -> "different folder"
          !wantsPage -> "browser unavailable"
          page == null -> "local page unavailable"
          !j3.ui.web.htmlBrowserEnabled() -> "browser disabled during open"
          else -> "thread folder changed"
        }
        LOG.info("j3 HTML opened as source: $reason")
      }
      file
    }
    val opened = when {
      beside == null -> manager.openFile(target, null, options)
      beside.window != null -> manager.openFile(target, beside.window, options)
      else -> manager.openFile(target, null, options.copy(openMode = com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl.OpenMode.RIGHT_SPLIT))
    }
    val textEditor = opened.allEditors.filterIsInstance<com.intellij.openapi.fileEditor.TextEditor>().firstOrNull()
    if (editable && textEditor is j3.ui.files.DiagramTextEditor) textEditor.revealSource()
    if (diagram) {
      if (textEditor !is j3.ui.files.DiagramTextEditor) return Placed.AT_TOP
      textEditor.showAs(j3.ui.files.DiagramLayout.DIAGRAM)
    }
    val editor = textEditor?.editor
    // A file that was in the tab of a click and is now opened to stay keeps its tab.
    if (!preview) (manager.getComposite(target) as? com.intellij.openapi.fileEditor.impl.EditorComposite)?.let { if (it.isPreview) it.isPreview = false }
    if (editor == null) return if (sourceEndLine == null) Placed.OPENED else Placed.AT_TOP
    if (sourceEndLine != null) {
      if (touched || line == null || line < 1 || sourceEndLine !in line..editor.document.lineCount ||
          com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().isDocumentUnsaved(editor.document)) return Placed.AT_TOP
      if (textEditor is j3.ui.files.DiagramTextEditor) textEditor.revealSource()
      if (textEditor is j3.ui.files.MarkdownFileEditor &&
          textEditor.getLayout() == com.intellij.openapi.fileEditor.TextEditorWithPreview.Layout.SHOW_PREVIEW) {
        textEditor.showAs(j3.ui.files.PreviewLayout.BOTH)
      }
    }
    watch(editor)
    val document = editor.document
    fun show(at: Int) {
      ours = true
      try {
        editor.caretModel.moveToLogicalPosition(com.intellij.openapi.editor.LogicalPosition(at, 0))
        editor.scrollingModel.scrollToCaret(com.intellij.openapi.editor.ScrollType.CENTER)
        if (sourceEndLine != null) markLocation(editor, at, sourceEndLine - 1)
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

private val LOG = com.intellij.openapi.diagnostic.logger<FilesTab>()


/** The first row of a folder of the tree. */
private data class TopRow(val row: RootRow, val place: String) : TreeRow {
  override val key: RowKey get() = RowKey(place, RowKey.TOP, true)
}

/** A row below it: a file or a folder of the folder at [place]. It names no thread: another one can come to the front in that folder. */
private data class Entry(val place: String, val node: FileNode) : TreeRow {
  override val key: RowKey get() = RowKey(place, node.path, node.folder)

  /** What is said under the pointer, and what a screen reader hears after the name: made once for the row. */
  val tip: String? by lazy { rowTip(node.status, node.link) }
  val saidAfter: String? by lazy { rowSaid(node).removePrefix(node.name).removePrefix(", ").ifEmpty { null } }
}

/** The dot of a project, in its colour, before its name. */
private class Dot(private val colour: java.awt.Color) : javax.swing.Icon {
  override fun getIconWidth(): Int = JBUI.scale(KitSizes.ICON)
  override fun getIconHeight(): Int = JBUI.scale(KitSizes.ICON)
  override fun paintIcon(c: java.awt.Component?, g: Graphics, x: Int, y: Int) {
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      g2.color = colour
      val size = JBUI.scale(KitSizes.DOT)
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
  /** The conversation of the thread with this id as it is in memory, the very list; null when it is not. Another one means that it changed. */
  private val conversationOf: (threadId: String) -> Any? = { null },
  /** Whether an agent or a command of j3 works in this folder now. On the UI thread. */
  private val works: (folder: String) -> Boolean = { false },
) : JPanel(BorderLayout()), Disposable {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
  private val filter = JBTextField().apply { emptyText.text = "Go to file" }
  private val filterRow = JPanel(BorderLayout()).apply { border = KitSwing.rowInsets(KitSpace.s2, KitSpace.s1_5, KitSpace.s2); add(filter, BorderLayout.CENTER); isVisible = false; isOpaque = false }
  /** The entries of the switch that are on show, in the order of its tabs. */
  private var shows: List<FilesShow> = emptyList()

  /** The switch, as the board `Filters` draws it: underlined tabs, the count of Changed dim beside its word, a line under the row. */
  private val tabs = j3.ui.J3Tabs { at -> shows.getOrNull(at)?.let { pick(it) } }
  private val pillRow = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply { border = JBUI.Borders.compound(JBUI.Borders.customLineBottom(KitSwing.color(KitColor.Border)), JBUI.Borders.empty(KitSpace.s0_5, KitSpace.s3)); isOpaque = false; add(tabs) }
  private val treeRoot = DefaultMutableTreeNode()
  private val model = DefaultTreeModel(treeRoot)
  private val tree = FilesTree(model).apply {
    isRootVisible = true
    showsRootHandles = true
    // Several rows can be picked to be dragged together. Each act of the menu and the keys is about one row.
    selectionModel.selectionMode = TreeSelectionModel.DISCONTIGUOUS_TREE_SELECTION
    emptyText.text = ""
    // Every row is as high as the next: a tree of thousands of rows is laid out without asking each one.
    isLargeModel = true
  }
  private val hand = TreeHand(tree, model)

  /** The acts of the menu and their keys in the tree. */
  private val acts = FilesActions(tree, object : FilesActions.Host {
    override fun several(): Boolean = tree.selectionCount > 1

    override fun picked(): FileTarget? = targetOf((tree.lastSelectedPathComponent as? DefaultMutableTreeNode)?.userObject)

    override fun facts(target: FileTarget): MenuFacts = MenuFacts(
      // A repository by the row's own path (issue #46), with or without a thread: History needs no thread. A file of a
      // plain folder that only holds repositories below is in none.
      repository = listed?.get(target.root.place)?.let { list -> repositoryFor(target.path, list.repos.map { it.first }, list.topRepository) != null } == true,
      thread = target.root.threadId != null,
      // A list whose last read failed keeps its rows, but what Git tracks may have changed since: not known.
      tracked = trackedOf(listed?.get(target.root.place), target.path, folder = target.kind == RowKind.FOLDER || target.kind == RowKind.TOP, failed = target.root.place in failed),
      change = if (target.root == root) changeOf(target.path, changes(target.root)) else null, changesKnown = builtKnown,
      ownTab = false, clipboard = com.intellij.ide.dnd.FileCopyPasteUtil.isFileListFlavorAvailable(),
      built = BUILT_ACTS,
      history = historyKnown(target),
      changesProblem = target.root == root && (thread?.sinceStart?.problem != null || (thread?.repoChanges.orEmpty() + thread?.others.orEmpty()).any { it.changes?.problem != null }),
      terminal = target.root.threadId?.let { j3.sessions.ThreadSessions.getInstance().store.get(it)?.state != j3.threads.ThreadState.SETTLED } ?: true,
      // As the switcher of this window keeps them: a scratch folder or a folder of no project of the window is not offered.
      removable = target.kind == RowKind.TOP && project.getService(j3.ui.ThreadsController::class.java)?.projectsOfWindow().orEmpty().any { path -> path.trimEnd('/') == target.root.project.trimEnd('/') },
    )

    override fun run(act: FileAct, target: FileTarget) = act(act, target)

    override fun top(): FileTarget? = root?.let { FileTarget(it, "", RowKind.TOP, ignored = false) }

    override fun say(text: String) = this@FilesTab.say(text)
  })
  private val status = plainText().apply { foreground = KitSwing.color(KitColor.InkMuted); border = KitSwing.rowInsets(KitSpace.s3, KitSpace.s1, KitSpace.s3) }

  /** What `Undo` beside the line does: put back what the last act changed. Null when the line has no Undo. */
  private var undo: (() -> Unit)? = null

  private val undoLink = com.intellij.ui.components.ActionLink("Undo") { undo?.invoke() }.apply { border = KitSwing.rowInsets(0, KitSpace.s1, KitSpace.s3); isVisible = false }

  /** The line under the tree, with `Undo` at its end after an act that can be undone. */
  private val lineRow = JPanel(BorderLayout()).apply { isOpaque = false; add(status, BorderLayout.CENTER); add(undoLink, BorderLayout.EAST); isVisible = false }
  /** One list at a time for the window, whatever the number of folders. */
  private val oneAtATime = kotlinx.coroutines.sync.Mutex()

  /** The folders that are listed now: those that are shown, while the window is on screen. */
  private var followers: List<Follower> = emptyList()

  /** The files that the threads that were in front last touched, each with the folder they were read for. */
  private val touched = object : LinkedHashMap<FilesRoot, Set<String>>() {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<FilesRoot, Set<String>>?): Boolean = size > 8
  }

  /** Wakes the reader of [touched]: something of the thread in front can have changed. */
  private val touchedWake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

  /** How many lists of the folders began, and how often the tree was built anew: what a dev run counts. On the UI thread. */
  internal var listsMade = 0
    private set
  internal var treesBuilt = 0
    private set

  /** Every building of the tree anew goes through here. */
  private fun reloadTree() {
    treesBuilt++
    model.reload()
  }

  /** The folders that are shown, and the thread in front when the one folder is its. */
  private val displayedRoots = MutableStateFlow<List<FilesRoot>>(emptyList())
  private val roots: List<FilesRoot> get() = displayedRoots.value
  private class Located(val place: String, val path: String) {
    private var original: FolderList? = null
    private var visible: FolderList? = null

    fun rows(lists: Map<String, FolderList>): Map<String, FolderList> {
      val list = lists[place] ?: return lists
      if (list !== original) {
        original = list
        visible = list.withLocatedFile(path)
      }
      return if (visible === list) lists else lists + (place to requireNotNull(visible))
    }
  }

  private var located: Located? = null
  private var locating: kotlinx.coroutines.Job? = null
  private var thread: ThreadPanelState? = null

  /** Whether the one folder shown is in a repository, with a thread in front: as the tree was last built. */
  private var inRepository = false

  /** What was read of each folder that is shown, by its place; null before the first of them was. */
  private var listed: Map<String, FolderList>? = null

  /** The lists of the last folders, and where the user was in their trees. */
  private val kept = KeptFolders()

  /** Which file is picked without a press in the tree: the one that was opened last, once. */
  private val reveals = Reveal()

  /** The folder is new on screen and its last opened file was not looked for yet. */
  private var newPlace = false

  /** The folders whose last list failed, by their places. */
  private var failed: Set<String> = emptySet()

  /** What was just said in the line under the tree: it goes with the next act, or after [SAID_MS]. */
  private var said = ""
  private val saidTimer = javax.swing.Timer(SAID_MS) { say("") }.apply { isRepeats = false }
  private var rows: List<Pair<FilesRoot, List<FileNode>>>? = null

  /** The entry of the switch and the text of the filter that the tree on screen was built for. */
  private var builtAs: Pair<FilesShow, String>? = null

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

  private val treeScroll = JBScrollPane(tree).apply { border = JBUI.Borders.empty() }

  /** Before the first read ends, and after it ended with nothing (board `FilesStates`). */
  private val reading = ReadingView(rendererLeft(2)) { reload() }.apply { isVisible = false }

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
    // A folder with no rows whose list failed says why; one that has rows keeps them.
    val notRead = only != null && only.place in failed && listed?.containsKey(only.place) != true
    val listedEnded = listed != null
    val changed = show == FilesShow.CHANGED && listedEnded && only != null && shows.contains(FilesShow.CHANGED)
    val ended = listedEnded && (!changed || changesRead)
    // All lists what is there, also nothing; Changed says when nothing changed.
    val rows = if (changed && ended && only != null) shownOf(only).size else 1
    val problem = if (notRead) failedLine(null) else if (changed) thread?.sinceStart?.problem else null
    val state = if (roots.isEmpty()) ListShown.Rows
                else listShown(ended, System.currentTimeMillis() - readingSince, rows, problem, if (show == FilesShow.CHANGED) Reading.CHANGES else Reading.FILES, only?.name.orEmpty())
    if (state == ListShown.Waiting && !readingTimer.isRunning) readingTimer.restart()
    val shown = state != ListShown.Rows && state != ListShown.Waiting
    reading.isVisible = shown
    if (shown) reading.show(state, only?.let { rootRow(it.name, it.folder, System.getProperty("user.home")) }, readingSince)
    treeScroll.isVisible = !shown
  }

  /** True while the tree is filled: a selection made then is not the user's. */
  private var filling = false

  init {
    background = KitSwing.color(KitColor.SurfaceIsland)
    treeScroll.viewport.background = background
    tree.cellRenderer = object : ColoredTreeCellRenderer() {
      private val inks = KitColor.entries.associateWith(KitSwing::color)

      /** What a screen reader hears after the name of the row: its status, and that it is a file of tests. */
      private var said: String? = null

      override fun getIconToolTipText(): String? = said

      override fun customizeCellRenderer(tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean) {
        // The tree draws the grounds itself: a row is drawn as one that is not picked, in the colours of its ground.
        mySelected = false
        font = tree.font
        ipad = JBUI.emptyInsets()
        iconTextGap = JBUI.scale(FilesLook.GAP)
        toolTipText = null
        said = null
        val detail = inks.getValue(if (selected) KitColor.InkOnSelectionMuted else KitColor.InkMuted)
        when (val shown = (value as? DefaultMutableTreeNode)?.userObject) {
          is TopRow -> {
            // One folder has the picture of a folder. Among several, each project has its dot, in its colour.
            icon = if (roots.size > 1) Dot(KitSwing.color(KitColor.projects[j3.ui.projectColor(shown.row.name)])) else j3.ui.files.FilePictures.folder
            // The board's weight 600: the name alone is drawn with it, by a font of its own.
            font = strongWeight(tree.font)
            append(shown.row.name, SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, inks.getValue(KitColor.Ink)))
            append("  " + shown.row.path, SimpleTextAttributes(SimpleTextAttributes.STYLE_SMALLER, detail))
          }
          is Entry -> {
            val node = shown.node
            val mark = if (node.folder) j3.ui.files.FilePictures.folder else j3.ui.files.FilePictures.of(node.name.substringAfterLast('/'))
            // A link has the small arrow at its picture.
            icon = if (node.link != null) j3.ui.files.LinkMarkIcon(mark) else mark
            // Under the pointer: added, modified, ignored, and where a link leads. A screen reader hears it after the name.
            toolTipText = shown.tip
            said = shown.saidAfter
            val shade = nameInk(node.status, (tree as FilesTree).groundOf(row))
            // A row that was cut is pale until it is pasted (board frame 4).
            val cut = standingCut?.target?.let { it.root.place == shown.place && it.path == node.path } == true
            if (cut) icon = icon?.let { com.intellij.openapi.util.IconLoader.getTransparentIcon(it, 0.5f) }
            val nameColour: java.awt.Color = inks.getValue(shade).let { if (cut) com.intellij.ui.ColorUtil.withAlpha(it, 0.5) else it }
            append(node.name, SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, nameColour))
            // The branch of a repository, or the count of its files: dim, after the name.
            node.note?.takeIf { it.isNotEmpty() }?.let { append("  $it", SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, detail)) }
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
    add(lineRow, BorderLayout.SOUTH)
    status.isVisible = false

    filter.document.addDocumentListener(object : DocumentAdapter() {
      override fun textChanged(e: DocumentEvent) {
        if (!filling) showRows()
      }
    })
    filter.registerKeyboardAction({ hideFilter() }, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_FOCUSED)
    tree.addTreeSelectionListener {
      if (filling) return@addTreeSelectionListener
      locating?.cancel()
      reveals.ended()
      val entry = selectedEntry() ?: return@addTreeSelectionListener
      val root = rootOf(entry.place) ?: return@addTreeSelectionListener
      if (!entry.node.folder) choices.pickFile(root.key, entry.node.path)
    }
    // On the release, along the whole row (a folder's handle aside): a click that moved a pixel still opens, and the
    // row is found again by its folder and path when the tree was built anew between press and release.
    val rowClick = j3.ui.ReleaseClick(j3.ui.ReleaseClick.slop(), at = { point -> rowKeyAt(point) }, takes = { !picksMore(it) }) { (at, path), clicks ->
      // A project's own row: it opens and closes.
      if (path == null) {
        topNode(at)?.let { node ->
          val top = TreePath(node.path)
          tree.selectionPath = top
          if (clicks == 1) { if (tree.isExpanded(top)) tree.collapsePath(top) else tree.expandPath(top) }
        }
        return@ReleaseClick
      }
      val entry = entryOf(at, path) ?: return@ReleaseClick
      selectEntry(entry)
      if (entry.node.folder) {
        if (clicks == 1) toggleFolder(entry)
      }
      else if (clicks == 1) open(entry.node.path, preview = true, rootOf(entry.place)) else if (clicks == 2) open(entry.node.path, preview = false, rootOf(entry.place))
    }
    tree.addMouseListener(rowClick)
    tree.addMouseMotionListener(rowClick)
    tree.transferHandler = FilesDrag()
    tree.dropMode = javax.swing.DropMode.ON
    if (!java.awt.GraphicsEnvironment.isHeadless()) tree.dragEnabled = true
    // The tree starts a drag at the name of a row. The rest of the row starts one here: the row is the user's along its whole width.
    val rowDrag = object : java.awt.event.MouseAdapter() {
      private var from: java.awt.Point? = null

      override fun mousePressed(e: java.awt.event.MouseEvent) {
        val named = tree.getPathForLocation(e.x, e.y) != null
        from = e.point.takeIf { !named && javax.swing.SwingUtilities.isLeftMouseButton(e) && !e.isPopupTrigger && rowKeyAt(it)?.second != null }
      }

      override fun mouseDragged(e: java.awt.event.MouseEvent) {
        val start = from ?: return
        if (start.distance(e.point) < java.awt.dnd.DragSource.getDragThreshold()) return
        from = null
        val path = tree.getPathForRow(tree.getClosestRowForLocation(start.x, start.y)) ?: return
        if (!tree.isPathSelected(path)) tree.selectionPath = path
        if (tree.dragEnabled) tree.transferHandler.exportAsDrag(tree, e, javax.swing.TransferHandler.COPY)
      }
    }
    tree.addMouseListener(rowDrag)
    tree.addMouseMotionListener(rowDrag)
    // Also null: after Escape, a drop, and when the pointer leaves the tree.
    tree.addPropertyChangeListener("dropLocation") { event -> showDropPlace((event.newValue as? JTree.DropLocation)?.dropPoint) }
    // The field of Rename follows its row when the tree changes, and closes when the row goes.
    model.addTreeModelListener(object : javax.swing.event.TreeModelListener {
      override fun treeNodesChanged(e: javax.swing.event.TreeModelEvent) = followLater()
      override fun treeNodesInserted(e: javax.swing.event.TreeModelEvent) = followLater()
      override fun treeNodesRemoved(e: javax.swing.event.TreeModelEvent) = followLater()
      override fun treeStructureChanged(e: javax.swing.event.TreeModelEvent) = followLater()
    })
    tree.addTreeExpansionListener(object : javax.swing.event.TreeExpansionListener {
      override fun treeExpanded(event: javax.swing.event.TreeExpansionEvent) = followLater()
      override fun treeCollapsed(event: javax.swing.event.TreeExpansionEvent) = followLater()
    })
    // Our single click opens and closes a folder: the tree's own double click would turn it back.
    tree.toggleClickCount = 0
    // Enter, F4, Cmd+N and the others: the same acts as the menu's, while the tree itself has the focus.
    acts.registerKeys(BUILT_ACTS)
    // Esc ends a cut while the tree itself has the focus; with no cut it does what it did.
    object : WindowKeyAction() {
      override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.EDT
      override fun update(e: com.intellij.openapi.actionSystem.AnActionEvent) {
        e.presentation.isEnabled = tree.isFocusOwner && standingCut != null
      }
      override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) = endCut()
    }.registerCustomShortcutSet(com.intellij.openapi.actionSystem.CustomShortcutSet(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0)), tree)
    // Another copy, here or in another app, ends the cut.
    CopyPasteManager.getInstance().addContentChangedListener({ _, now -> if (standingCut != null && (now as? FilesTransferable)?.cut != standingCut) endCut() }, this)
    tree.addMouseListener(object : PopupHandler() {
      override fun invokePopup(comp: java.awt.Component, x: Int, y: Int) {
        val path = tree.getClosestPathForLocation(x, y) ?: return
        if (tree.getPathBounds(path)?.contains(x, y) != true) return
        tree.selectionPath = path
        // What the menu acts on is taken now: the tree can change while it is open.
        targetOf((path.lastPathComponent as? DefaultMutableTreeNode)?.userObject)?.let { acts.showMenu(it, x, y) }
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
        if (!isShowing) locating?.cancel()
        render()
      }
    }
    scope.launch { j3.changes.FolderAsks.getInstance().counts.collect { for (follower in followers) follower.lookAtAsks() } }
    scope.launch { followTouched() }
    scope.launch {
      while (true) {
        kotlinx.coroutines.delay(SLOW_LOOK_MS)
        for (follower in followers) if (works(follower.place)) follower.ask(j3.changes.AskWhy.SLOW_LOOK)
      }
    }
    // What was done in another app while j3 was behind it.
    com.intellij.openapi.application.ApplicationManager.getApplication().messageBus.connect(this)
      .subscribe(com.intellij.openapi.application.ApplicationActivationListener.TOPIC, object : com.intellij.openapi.application.ApplicationActivationListener {
        override fun applicationActivated(ideFrame: com.intellij.openapi.wm.IdeFrame) {
          for (follower in followers) follower.ask(j3.changes.AskWhy.WINDOW_BACK)
        }
      })
  }

  /**
   * Follows one folder that is shown: lists it when it is asked for ([ListTurns]), with the repositories [repos] of its
   * place. An ask is counted before the list that answers it begins, so one that comes while git runs gives one more
   * list. The job ends when the panel leaves the folder or is hidden: that stops git, and nothing of it is drawn.
   */
  private inner class Follower(val place: String, private val folder: String, var repos: List<j3.repos.Repo>) {
    private val turns = ListTurns()
    private val wake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    /** How often the folder was asked for when that was last looked at. */
    private var asks = j3.changes.FolderAsks.getInstance().of(folder)
    private val job = scope.launch { follow() }

    init {
      ask(j3.changes.AskWhy.SHOWN, atOnce = true)
    }

    /** [why] says what makes the files be listed, to whoever reads the code of the caller. */
    @Suppress("UNUSED_PARAMETER")
    fun ask(why: j3.changes.AskWhy, atOnce: Boolean = false) {
      turns.asked(clock(), atOnce)
      wake.trySend(Unit)
    }

    /** Looks whether somebody said that files of the folder can have changed. */
    fun lookAtAsks() {
      val now = j3.changes.FolderAsks.getInstance().of(folder)
      if (now == asks) return
      asks = now
      ask(j3.changes.AskWhy.CALL_ENDED)
    }

    fun stop() = job.cancel()

    private suspend fun follow() {
      while (true) {
        val at = turns.startsAt()
        val wait = at?.let { it - clock() }
        when {
          wait == null -> wake.receive()
          wait > 0 -> kotlinx.coroutines.withTimeoutOrNull(wait) { wake.receive() }
          else -> oneAtATime.withLock { listNow() }
        }
      }
    }

    private suspend fun listNow() {
      turns.started(clock())
      listsMade++
      val repos = repos
      // Several folders share the cap of one.
      val limit = (FILES_LIMIT / roots.size.coerceAtLeast(1)).coerceAtLeast(2_000)
      try {
        // Interruptible: a folder that the window leaves stops the git command that lists it.
        take(place, runInterruptible(Dispatchers.IO) { readFolderList(folder, repos, limit) })
      }
      catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      }
      catch (e: Exception) {
        // Whatever went wrong: the folder is still followed, and the line says that it was not read.
        LOG.warn("j3: a folder was not listed", e)
        take(place, FolderRead.Failed(e.javaClass.simpleName))
      }
      finally {
        turns.ended(clock())
      }
    }
  }

  private fun clock(): Long = System.nanoTime() / 1_000_000

  /** Follows the folders that are shown, each with its repositories; none while the window is hidden. */
  private fun follow(repos: List<j3.repos.Repo>) {
    val wanted = if (onScreen.value) roots else emptyList()
    val before = followers
    val places = wanted.mapTo(HashSet()) { it.place }
    val stay = before.filter { it.place in places }
    for (gone in before - stay.toSet()) gone.stop()
    followers = wanted.map { root ->
      val follower = stay.firstOrNull { it.place == root.place } ?: return@map Follower(root.place, root.folder, repos)
      val others = reposBelow(root.folder, follower.repos) != reposBelow(root.folder, repos)
      follower.repos = repos
      if (others) follower.ask(j3.changes.AskWhy.REPOSITORIES)
      follower
    }
  }

  /** `Reload from Disk`: the folders are listed again now, and their changes are read. */
  fun reload() {
    project.getService(j3.ui.panel.ThreadPanelController::class.java)?.refresh()
    for (follower in followers) follower.ask(j3.changes.AskWhy.RELOAD, atOnce = true)
  }

  /** Takes what was read of the folder at [place]: a list that failed leaves the rows that are there, and the line under the tree says so. */
  private fun take(place: String, read: FolderRead) {
    // The window has left the folder since.
    if (roots.none { it.place == place }) return
    val before = listed?.get(place)
    failed = if (read is FolderRead.Failed) failed + place else failed - place
    if (read is FolderRead.Listed) {
      listed = listed.orEmpty() + (place to read.list)
      kept.keep(place, read.list, roots.mapTo(HashSet()) { it.place }, readAt = System.currentTimeMillis())
      lookAtMade(place)
      val requested = located
      if (requested != null && requested.place == place && requested.path !in read.list.paths) {
        scope.launch {
          val file = withContext(Dispatchers.IO) { locateFile(Path.of(read.list.folder), requested.path) }
          if (located === requested && file?.relative != requested.path) {
            located = null
            showRows()
          }
        }
      }
    }
    else if (listed == null) listed = emptyMap()
    // The same list as before is the tree that is there.
    if (changesRows(before, read)) showRows()
    showReadState()
    showLine()
  }

  /** The folders that j3 made in [place] are looked at off the UI thread: one that is gone or holds something is a row no more by itself. */
  private fun lookAtMade(place: String) {
    val made = kept.madeIn(place).takeIf { it.isNotEmpty() } ?: return
    scope.launch {
      val empty = withContext(Dispatchers.IO) {
        made.filterTo(HashSet()) { path ->
          val folder = Path.of(place, path)
          runCatching { java.nio.file.Files.isDirectory(folder, java.nio.file.LinkOption.NOFOLLOW_LINKS) && java.nio.file.Files.list(folder).use { it.findAny().isEmpty } }.getOrDefault(true)
        }
      }
      if (empty.size == made.size) return@launch
      // Only what this look found gone goes: a folder made while it ran stays.
      kept.letGoMade(place, made - empty)
      if (roots.any { it.place == place }) showRows()
    }
  }

  private fun touchedIn(root: FilesRoot): Set<String> = touched[root].orEmpty()

  /**
   * Keeps [touched] with the conversation of the thread in front: read again when that is another one than the one
   * that was read, every [TOUCHED_EVERY_MS] at most. The conversation grows with each word, the files of the folder do not.
   */
  private suspend fun followTouched() {
    var readOf: Pair<FilesRoot, Any?>? = null
    for (woken in touchedWake) {
      val root = root?.takeIf { onScreen.value } ?: continue
      val id = root.threadId ?: continue
      val conversation = conversationOf(id)
      val before = readOf
      if (before != null && before.first == root && before.second === conversation) continue
      readOf = root to conversation
      val found = withContext(Dispatchers.IO) { touchedOf(id, root.folder) }
      if (found != touchedIn(root)) {
        touched[root] = found
        if (listed != null) showRows()
      }
      kotlinx.coroutines.delay(TOUCHED_EVERY_MS)
    }
  }

  override fun dispose() {
    saidTimer.stop()
    scope.cancel()
    removeAll()
  }

  private fun selectedEntry(): Entry? = (tree.lastSelectedPathComponent as? DefaultMutableTreeNode)?.userObject as? Entry

  /**
   * Selects the file at [absolutePath] in the tree, when it is inside a folder that is shown. The disk is asked off
   * the UI thread. A file of another place is said in the line under the tree.
   */
  fun locate(absolutePath: String) {
    locating?.cancel()
    reveals.ended()
    locating = scope.launch {
      // On first activation the Files window can open before it knows which projects to display.
      val shown = displayedRoots.first { it.isNotEmpty() }
      val found = withContext(Dispatchers.IO) {
        shown.sortedByDescending { it.place.length }.firstNotNullOfOrNull { root ->
          locateFile(Path.of(root.folder), absolutePath)?.let { root to it }
        }
      }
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
        // Asked for by the user, so also a file that was the last one before.
        located = Located(found.first.place, found.second.relative)
        reveals.opened(found.first.key, found.second.relative)
        showRows()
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

  /** Opens every folder below the row of [node], [EXPAND_ALL_ROWS] rows at most, as [expandAll] does for the whole tree. */
  fun expandBelow(node: DefaultMutableTreeNode) {
    val folders = ArrayList<TreePath>()
    var files = 0
    val nodes = node.breadthFirstEnumeration()
    while (nodes.hasMoreElements() && files + folders.size < EXPAND_ALL_ROWS) {
      val next = nodes.nextElement() as DefaultMutableTreeNode
      if (next.childCount > 0) folders += TreePath(next.path) else files++
    }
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
          (if (node.folder) "[folder]" else pictureSaid(node.name.substringAfterLast('/'))) + " " + node.name + (node.note?.let { " ($it)" } ?: "") + " " + (node.status?.name?.lowercase() ?: "plain")
        }
        is TopRow -> "<${shown.row.name} ${shown.row.path}>"
        else -> null
      }
    }
    return "show=${showKey()?.let { choices.showOf(it) }} labels=$labels roots=${roots.map { it.name }} files=${listed?.values?.sumOf { it.paths.size }} links=${listed?.values?.flatMap { it.links.keys }} " +
           "rows=${tree.rowCount} shown=$drawn selected=${root?.let { choices.fileOf(it.key) }} filter=${filterRow.isVisible} status='${status.text}'"
  }

  /** Says [text] in the line under the tree for a while. With [undo] the line has `Undo` at its end, for longer. */
  private fun say(text: String, undo: (() -> Unit)? = null) {
    said = text
    this.undo = undo?.takeIf { text.isNotEmpty() }
    saidTimer.initialDelay = if (this.undo != null) UNDO_SHOWN_MS else SAID_MS
    if (text.isEmpty()) saidTimer.stop() else saidTimer.restart()
    showLine()
  }

  /** The line under the tree ([filesLine]): what was said, else what the lists of the folders say of themselves. */
  private fun showLine() {
    val failedRoot = roots.firstOrNull { it.place in failed && (roots.size > 1 || listed?.containsKey(it.place) == true) }
    val cut = roots.firstNotNullOfOrNull { root -> listed?.get(root.place)?.cutAt?.let { root to it } }
    val text = dropSaid ?: filesLine(said, failedRoot?.let { failedLine(kept.readAt(it.place)) }, cut?.second, cut?.first?.name?.takeIf { roots.size > 1 })
    if (status.text != text) status.text = text
    status.isVisible = text.isNotEmpty()
    undoLink.isVisible = undo != null && said.isNotEmpty() && text == said
    lineRow.isVisible = status.isVisible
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
    if (wanted.map { it.place } == roots.map { it.place }) {
      // The same folders: the tree is theirs and stays, whatever thread is in front. Its colours, counts and switch follow below.
      displayedRoots.value = wanted
    }
    else {
      // Nothing of the place that was shown stays: its files, its filter and the entries of its switch go.
      keepWhere()
      // Each folder is followed anew, also one that was among several: it is listed because it is shown, with its own share of the cap.
      for (follower in followers) follower.stop()
      followers = emptyList()
      reveals.ended()
      located = null
      displayedRoots.value = wanted
      newPlace = true
      readingSince = System.currentTimeMillis()
      // A folder that was shown a while ago is there at once, and a new list is made behind it.
      listed = wanted.mapNotNull { root -> kept.list(root.place)?.let { root.place to it } }.toMap().takeIf { it.isNotEmpty() }
      failed = emptySet()
      rows = null
      builtAs = null
      built = null
      shows = emptyList()
      tabs.show(emptyList(), -1)
      inRepository = false
      filling = true
      try {
        filter.text = ""
        filterRow.isVisible = false
        treeRoot.userObject = null
        treeRoot.removeAllChildren()
        reloadTree()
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
    follow(placeRepos(place.value, about, threadRepos))
    touchedWake.trySend(Unit)
    // The colours follow the changes, and no list is made for them; so do the switch and the selection.
    if (onScreen.value && listed != null) showRows()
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
    val read = listed?.get(root.place) ?: return emptyList()
    return shownPaths(showKey()?.let { choices.showOf(it) } ?: FilesShow.ALL, read.paths, changes(root), touchedIn(root))
  }

  /** Puts the switch and the files on screen, as a tree or as what the filter finds. The tree is left alone when its rows are the same. */
  private fun showRows() {
    val lists = listed ?: return
    val key = showKey() ?: return
    val show = choices.showOf(key)
    val read = located?.rows(lists) ?: lists
    val home = System.getProperty("user.home")
    val query = filter.text.trim()
    val keys = roots.mapNotNull { root ->
      read[root.place]?.let { TreeKey(it.paths, it.ignored, changes(root), show, query, rootRow(root.name, root.folder, home), touchedIn(root), it.notes + (it.empty + kept.madeIn(root.place)).associateWith { "" }, it.repos, it.links) }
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
    val one = root?.let { read[it.place] }
    // Changes are known for the folder of a thread only: a project with no thread in front has no Changed.
    val repository = root?.threadId != null && one?.inRepository == true
    val words = (if (one != null) showTabs(if (repository) changedCount(one.paths, changes(root!!)) else null, touchedIn(root!!).let { mine -> one.paths.any { it in mine } }) else showTabs(null, false))
      // Until the changes are read, Changed counts «…», never 0.
      .map { (show, word) -> show to if (show == FilesShow.CHANGED && !changesKnown) word.copy(countText = countShown(word.count, readEnded = false)) else word }
    // A choice that has no entry any more is All again.
    val shownAs = show.takeIf { wanted -> words.any { it.first == wanted } } ?: FilesShow.ALL
    shows = words.map { it.first }
    tabs.show(words.map { it.second }, shows.indexOf(shownAs))
    showReadState()
    pillRow.revalidate()
    pillRow.repaint()
    inRepository = repository
    if (shownAs == FilesShow.CHANGED && !changesKnown) {
      // Nothing is known of the changes yet, or while another thread comes to the front, and the reading state says so. An
      // empty list now would take away the place of the user in this one.
      built = null
      return
    }
    val wanted = roots.map { root ->
      val of = read[root.place]
      val changes = changes(root)
      val paths = if (of == null) emptyList() else shownPaths(shownAs, of.paths, changes, touchedIn(root))
      root to when {
        of == null -> emptyList()
        query.isNotEmpty() -> filteredFiles(paths, query, changes, links = of.links)
        // A short list of a place with several repositories has the repository as its first level, with its count.
        shownAs != FilesShow.ALL && of.repos.isNotEmpty() -> byRepository(paths, changes, of.repos, of.links)
        else -> fileTree(paths, changes, if (shownAs == FilesShow.ALL) of.ignored else emptyList(), if (shownAs == FilesShow.ALL) of.notes + (of.empty + kept.madeShown(root.place, of.paths) { true }).associateWith { "" } else emptyMap(), of.links)
      }
    }
    // Another entry of the switch can list the same files: which folders are open is its own.
    if (wanted == rows && shownAs to query == builtAs) {
      reveal()
      return
    }
    val before = rows
    val shape = shownAs to query
    // Another entry of the switch, or the filter: where the user was in the list that goes is kept.
    if (before != null && shape != builtAs) keepWhere()
    rows = wanted
    filling = true
    try {
      if (before == null || shape != builtAs || !putSteps(before, wanted, shownAs)) buildAnew(before, wanted, shownAs, query, other = shape != builtAs)
      builtAs = shape
      renamesShown(wanted)
    }
    finally {
      filling = false
    }
    reveal()
  }

  /**
   * The folders that j3 renamed, as the place, the new path and what was open of the folder under its new path, from
   * the rename until the tree has the new path. A list read while the rename ran can have neither folder.
   */
  private val renamedFolders = ArrayList<Triple<String, String, Set<RowKey>>>()

  /** [open] with what was open of each folder that j3 renamed, under its new path. */
  private fun withRenames(open: Set<RowKey>): Set<RowKey> = renamedFolders.fold(open) { all, (_, _, held) -> all + held }

  /** Lets go of the renames whose new folder is among [wanted], or whose folder is not shown any more. */
  private fun renamesShown(wanted: List<Pair<FilesRoot, List<FileNode>>>) {
    if (renamedFolders.isEmpty()) return
    val shown = wanted.flatMapTo(HashSet()) { (root, nodes) -> folderKeys(nodes, root.place) }
    renamedFolders.removeAll { (place, to, _) -> RowKey(place, to, true) in shown || roots.none { it.place == place } }
  }

  /** What the place in the whole tree is kept under: the folder, or all of several. */
  private fun wholePlace(): String = roots.joinToString("\n") { it.place }

  /** Keeps where the user is in the tree on screen. What a filter found is no place to come back to. */
  private fun keepWhere() {
    val (show, query) = builtAs ?: return
    val now = rows ?: return
    if (query.isEmpty() && roots.isNotEmpty()) kept.keepWhere(wholePlace(), show, hand.place().copy(folders = foldersOf(now)))
  }

  /** Every folder of [rows], with the row of each root that has something below it. */
  private fun foldersOf(rows: List<Pair<FilesRoot, List<FileNode>>>): Set<RowKey> =
    rows.filter { it.second.isNotEmpty() }.flatMapTo(HashSet()) { (root, nodes) -> folderKeys(nodes, root.place) + RowKey(root.place, RowKey.TOP, true) }

  /** Puts what differs between [before] and [wanted] into the tree that is there. False when it is too much, or the order is another: then nothing was done. */
  private fun putSteps(before: List<Pair<FilesRoot, List<FileNode>>>, wanted: List<Pair<FilesRoot, List<FileNode>>>, show: FilesShow): Boolean {
    val all = before.zip(wanted).map { (was, now) -> treeSteps(was.second, now.second) ?: return false }
    if (all.sumOf { it.rows } > TreeHand.REBUILD_OVER) return false
    val places = wanted.map { it.first.place }
    for ((index, steps) in all.withIndex()) {
      val (root, nodes) = wanted[index]
      val top = if (wanted.size == 1) treeRoot else treeRoot.getChildAt(index) as DefaultMutableTreeNode
      val had = before[index].second
      // The thread in front can call the folder by another name.
      val row = TopRow(rootRow(root.name, root.folder, System.getProperty("user.home")), root.place)
      if (top.userObject != row) {
        top.userObject = row
        model.nodeChanged(top)
      }
      hand.apply(top, steps.steps, { Entry(root.place, it) }) { seen ->
        val open = withRenames(seen)
        (if (show == FilesShow.ALL) openAfter(open, nodes, root.place) else openInShortList(open, folderKeys(had, root.place), nodes, root.place)) + topsOpen(open, places, had.isNotEmpty())
      }
    }
    return true
  }

  /**
   * Builds the tree anew from [wanted]: the first rows of a folder, what the filter finds, another entry of the switch
   * ([other]), or a change too large for steps. What was open, the picked row and the first row on screen are put back.
   */
  private fun buildAnew(before: List<Pair<FilesRoot, List<FileNode>>>?, wanted: List<Pair<FilesRoot, List<FileNode>>>, show: FilesShow, query: String, other: Boolean) {
    val first = before == null
    val home = System.getProperty("user.home")
    val now = hand.place()
    // A list that the user comes back to is as it was left: of a folder, and of an entry of the switch. A short list is all open.
    val left = if ((first || other) && query.isEmpty()) kept.where(wholePlace(), show) else null
    val place = (left ?: if (other) now.copy(top = null) else now).let { it.copy(open = withRenames(it.open)) }
    // What was picked in the list that goes, in what the filter found for one, stays picked and in sight.
    val picked = now.picked?.takeIf { other && !it.folder }
    // The folders that this list had when the user was last in it: one of them that is not open was closed. Another list had none.
    val had = left?.folders ?: if (other || before == null) emptySet() else foldersOf(before)
    val open = HashSet(topsOpen(place.open, wanted.map { it.first.place }, had = if (left != null) had.isNotEmpty() else before.orEmpty().any { it.second.isNotEmpty() }))
    for ((root, nodes) in wanted) open += if (show == FilesShow.ALL) openAfter(place.open, nodes, root.place) else openInShortList(place.open, had, nodes, root.place)
    if (picked != null) open += withFoldersAbove(setOf(picked.path.substringBeforeLast('/', ""))).map { RowKey(picked.root, it, true) }
    treesBuilt++
    hand.rebuild(place.copy(picked = picked ?: place.picked), open) {
      treeRoot.removeAllChildren()
      treeRoot.userObject = null
      for ((root, nodes) in wanted) {
        val top = if (wanted.size == 1) treeRoot else DefaultMutableTreeNode().also { treeRoot.add(it) }
        top.userObject = TopRow(rootRow(root.name, root.folder, home), root.place)
        for (node in nodes) top.add(hand.nodeOf(node) { Entry(root.place, it) })
      }
    }
    if (first && left == null) tree.scrollRowToVisible(0)
    if (picked != null && picked != left?.picked) tree.selectionPath?.let { tree.scrollPathToVisible(it) }
    // The user comes back to the tree as it was left, with what was picked in it.
    if (first && left != null) newPlace = false
  }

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
    val x = tree.visibleRect.let { it.x + it.width } - JBUI.scale(KitSpace.s2)
    j3.ui.postPointerMoveForDev(tree, x, bounds.y + bounds.height / 2)
    return "row=$row labelEnd=${bounds.x + bounds.width} at=$x of ${tree.width}"
  }

  /**
   * For a dev run: Roll Back of the file at [path] of the one folder, as a yes to the question does, in a repository at
   * the folder's top. The line under the tree then says it, with Undo. Says what the roll back said.
   */
  internal suspend fun rollBackForDev(path: String): String {
    val at = root ?: return "no folder"
    val top = withContext(Dispatchers.IO) { Path.of(at.folder).toRealPath() }
    val real = top.resolve(path).toString()
    var copy: j3.git.RollBackCopy? = null
    val said = withContext(Dispatchers.IO) {
      val facts = j3.git.readRollBack(top.toString(), path) ?: return@withContext "no facts"
      j3.git.rollBack(facts) { copy = it }.also {
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(Path.of(real))?.let { file -> com.intellij.openapi.vfs.VfsUtil.markDirtyAndRefresh(false, false, false, file) }
        j3.changes.FolderAsks.getInstance().ask(at.folder, j3.changes.AskWhy.J3_WROTE)
      }
    }
    val kept = copy
    say(said ?: "Rolled back ${path.substringAfterLast('/')}.", undo = kept?.let { { undoRollBack(it, at, real) } })
    return "said=$said kept=${kept?.ref?.substringBeforeLast('/')}"
  }

  /** For a dev run: presses `Undo` beside the line. Says whether there was one. */
  internal fun undoForDev(): Boolean = undo?.let { it(); true } ?: false

  /** For a dev run: whether the tree has a row for the folder at [path], in an open folder or not. */
  internal fun hasFolderForDev(path: String): Boolean = root?.let { hand.find(RowKey(it.place, path, true)) } != null

  /** For a dev run: renames the folder at [path] to [name], as Enter in the field of Rename does. False when it has no row. */
  internal fun renameFolderForDev(path: String, name: String): Boolean {
    val at = root ?: return false
    val target = hand.find(RowKey(at.place, path, true))?.let { targetOf(it.userObject) } ?: return false
    renameTo(target, at, name, scope.async(Dispatchers.IO) { keyOf(target) })
    return true
  }

  /** For a dev run: does [act] on the row of the folder at [path], as its entry in the menu does (Copy, Paste). False when it has no row. */
  internal fun folderActForDev(act: FileAct, path: String): Boolean {
    val at = root ?: return false
    val target = hand.find(RowKey(at.place, path, true))?.let { targetOf(it.userObject) } ?: return false
    act(act, target)
    return true
  }

  /** For a dev run: whether the tree has a row for the file at [path], in an open folder or not. */
  internal fun hasRowForDev(path: String): Boolean = root?.let { hand.find(RowKey(it.place, path, false)) } != null

  /** For a dev run: whether the folder at [path] is open. */
  internal fun hasOpenForDev(path: String): Boolean = root?.let { hand.find(RowKey(it.place, path, true)) }?.let { tree.isExpanded(TreePath(it.path)) } == true

  /** For a dev run: opens and closes folders, picks a file as a press does, and scrolls so that the row of [top] begins 7 px above the view. */
  internal fun placeForDev(open: List<String>, closed: List<String> = emptyList(), picked: String?, top: String?) {
    val place = root?.place ?: return
    for (path in open) hand.find(RowKey(place, path, true))?.let { tree.expandPath(TreePath(it.path)) }
    for (path in closed) hand.find(RowKey(place, path, true))?.let { tree.collapsePath(TreePath(it.path)) }
    picked?.let { path -> hand.find(RowKey(place, path, false))?.let { tree.selectionPath = TreePath(it.path) } }
    top?.let { path -> hand.find(RowKey(place, path, false))?.let { treeScroll.viewport.viewPosition = java.awt.Point(0, tree.getPathBounds(TreePath(it.path))!!.y + 7) } }
  }

  /** For a dev run: where the user is in the tree, in words. */
  internal fun seenForDev(): String = hand.place().let { "picked=${it.picked?.path} top=${it.top?.path} hidden=${it.hidden} open=${it.open.map { key -> key.path }.sorted()}" }

  /**
   * For a dev run: opens the menu of the row of [path] (the top row for null) at the row, and with [sub] the submenu
   * of that entry too. Says the rows of each menu that opened; the menus stay open.
   */
  /** For a dev run: the menu that [menuForDev] showed last. */
  internal var lastMenuForDev: com.intellij.openapi.ui.popup.ListPopup? = null

  internal fun menuForDev(path: String?, folder: Boolean, sub: String?): String {
    val place = root?.place ?: return "no folder"
    val node = hand.find(RowKey(place, path ?: RowKey.TOP, path == null || folder)) ?: return "no row"
    val treePath = TreePath(node.path)
    tree.selectionPath = treePath
    tree.scrollPathToVisible(treePath)
    val bounds = tree.getPathBounds(treePath) ?: return "no bounds"
    val target = targetOf(node.userObject) ?: return "no target"
    val popup = acts.showMenu(target, bounds.x + JBUI.scale(nameLeft(0)), bounds.y + bounds.height)
    lastMenuForDev = popup
    val said = "menu=${j3.ui.popupRowsSaid(popup)}"
    if (sub == null) return said
    val list = (popup as? com.intellij.ui.popup.list.ListPopupImpl)?.list ?: return "$said no list"
    val at = j3.ui.popupRowsSaid(popup).indexOfFirst { it.trimStart('-', '*') == sub }
    if (at < 0) return "$said no $sub"
    list.selectedIndex = at
    popup.handleSelect(true)
    return said
  }

  /** For a dev run: does [act] on the row of the file at [path], as its entry in the menu does. Says whether there was a row. */
  /** For a dev run: the diff of the file at [path] against the ref [full], as a pick of it in the picker opens it. */
  internal fun compareDiffForDev(path: String, full: String) {
    val at = root ?: return
    val node = hand.find(RowKey(at.place, path, false)) ?: return
    val target = targetOf(node.userObject) ?: return
    val list = listed?.get(at.place)
    val repo = repositoryFor(path, list?.repos?.map { it.first }.orEmpty(), list?.topRepository == true) ?: return
    scope.launch {
      val top = withContext(Dispatchers.IO) { runCatching { Path.of(at.folder).toRealPath().resolve(repo).toString() }.getOrNull() } ?: return@launch
      val ref = withContext(Dispatchers.IO) { j3.git.readRefs(top) }?.firstOrNull { it.full == full } ?: return@launch say("$full is not among the refs.")
      showComparison(target, at, top, j3.git.insideRepository(path, repo), path.substringAfterLast('/'), j3.git.PickerRow(ref, null, null))
    }
  }

  internal fun actForDev(act: FileAct, path: String): Boolean {
    val place = root?.place ?: return false
    val node = hand.find(RowKey(place, path, false)) ?: return false
    val target = targetOf(node.userObject) ?: return false
    act(act, target)
    return true
  }

  /**
   * For a dev run: the question before [act] (the Trash or Roll Back) on the row at [path], with the facts read as
   * the act reads them, shown without a wait so a frame can draw it. Nothing acts on its answer: close it. Null when
   * there is no row or the facts could not be read.
   */
  internal suspend fun questionForDev(act: FileAct, path: String, folder: Boolean): com.intellij.openapi.ui.DialogWrapper? {
    val at = root ?: return null
    val node = hand.find(RowKey(at.place, path, folder)) ?: return null
    val target = targetOf(node.userObject) ?: return null
    val busy = works(at.folder)
    val repos = listed?.get(at.place)?.repos?.map { it.first }.orEmpty()
    val question = withContext(Dispatchers.IO) {
      val look = lookAgain(target) as? Look.Found ?: return@withContext null
      val repo = repositoryFor(target.path, repos, java.nio.file.Files.exists(look.at.root.resolve(".git"), java.nio.file.LinkOption.NOFOLLOW_LINKS))
      when (act) {
        FileAct.TRASH -> trashQuestion(readTrashFacts(look.at, repo?.let { look.at.root.resolve(it).toString() }, busy))
        FileAct.ROLL_BACK -> repo?.let { j3.git.readRollBack(look.at.root.resolve(it).toString(), if (it.isEmpty()) path else path.removePrefix("$it/")) }
          ?.takeIf { it.inCommit && it.differs }?.let { rollBackQuestion(path.substringAfterLast('/'), busy) }
        else -> null
      }
    } ?: return null
    return questionDialog(question, modal = false).also { it.show() }
  }

  /**
   * For a dev run: the row of the file at [path] is pale as a cut one, or no row is for null. The system's clipboard
   * is not touched: it is the user's too.
   */
  internal fun cutForDev(path: String?) {
    if (path == null) return endCut()
    val at = root ?: return
    val target = hand.find(RowKey(at.place, path, false))?.let { targetOf(it.userObject) } ?: return
    standingCut = CutMark(++cuts, target)
    tree.repaint()
  }

  /** For a dev run: opens the field of Rename on the row of the file at [path], and types [typed] into it. Says its text, what is picked and its refusal. */
  internal fun renameForDev(path: String, typed: String?): String {
    val at = root ?: return "no folder"
    val target = hand.find(RowKey(at.place, path, false))?.let { targetOf(it.userObject) } ?: return "no row"
    if (renaming?.target != target) startRename(target, at)
    val field = renaming ?: return "no field"
    typed?.let { field.field.text = it }
    return "text=${field.field.text} picked=${field.field.selectedText} refusal=${field.refusal()} shown=${field.said.isVisible}"
  }

  /** For a dev run: closes the field of Rename with no rename. */
  internal fun endRenameForDev() = closeRename()

  /** For a dev run: the tree takes the focus, or gives it to the tab in front. */
  internal fun focusForDev(inTree: Boolean) {
    if (inTree) tree.requestFocusInWindow()
    else com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).selectedEditor?.preferredFocusedComponent?.requestFocusInWindow()
  }

  /** For a dev run: the row the tree has as hovered. */
  internal fun hoveredForDev(): Int = tree.hovered

  /**
   * The row of the file tree under [point], along the whole row's width, as its folder's place and its path (null for
   * a project's own row); null beside the rows and on a folder's handle.
   */
  private fun rowKeyAt(point: java.awt.Point): Pair<String, String?>? {
    val row = tree.getClosestRowForLocation(point.x, point.y).takeIf { it >= 0 } ?: return null
    val bounds = tree.getRowBounds(row) ?: return null
    if (point.y < bounds.y || point.y >= bounds.y + bounds.height) return null
    // The mark of a folder is the platform's: it opens and closes the folder there itself.
    fun onMark() = onFolderMark(point.x, point.y, bounds.x, bounds.y, bounds.height) { JBUI.scale(it) }
    return when (val shown = (tree.getPathForRow(row)?.lastPathComponent as? DefaultMutableTreeNode)?.userObject) {
      is Entry -> (shown.place to shown.node.path).takeIf { !shown.node.folder || !onMark() }
      is TopRow -> (shown.place to null).takeIf { !onMark() }
      else -> null
    }
  }

  private fun topNode(place: String): DefaultMutableTreeNode? = treeRoot.depthFirstEnumeration().asSequence().filterIsInstance<DefaultMutableTreeNode>()
    .firstOrNull { (it.userObject as? TopRow)?.place == place }

  /** The folder at [place] as it is shown now, with the thread that is in front; null when the window has left it. */
  private fun rootOf(place: String): FilesRoot? = roots.firstOrNull { it.place == place }

  /** The entry of the tree as it is now with the folder at [place] and [path]. */
  private fun entryOf(place: String, path: String): Entry? = treeRoot.depthFirstEnumeration().asSequence().filterIsInstance<DefaultMutableTreeNode>()
    .mapNotNull { it.userObject as? Entry }.firstOrNull { it.place == place && it.node.path == path }

  private fun nodeOf(entry: Entry): DefaultMutableTreeNode? = treeRoot.depthFirstEnumeration().asSequence().filterIsInstance<DefaultMutableTreeNode>().firstOrNull { it.userObject === entry }

  private fun selectEntry(entry: Entry) {
    val node = nodeOf(entry) ?: return
    tree.selectionPath = TreePath(node.path)
  }

  private fun toggleFolder(entry: Entry) {
    val path = TreePath((nodeOf(entry) ?: return).path)
    if (tree.isExpanded(path)) tree.collapsePath(path) else tree.expandPath(path)
  }

  /** Picks the file that was opened last and brings it in sight, once ([Reveal]): with the next pass the tree is the user's. */
  private fun reveal() {
    val target = reveals.target(roots) ?: return
    val first = newPlace
    newPlace = false
    val wanted = reveals.wanted(target.key, choices.fileOf(target.key), first) ?: return
    val node = hand.find(RowKey(target.place, wanted, false)) ?: return
    reveals.done(wanted)
    val path = TreePath(node.path)
    filling = true
    try {
      tree.selectionPath = path
      tree.scrollPathToVisible(path)
    }
    finally {
      filling = false
    }
  }

  /** Whether a press has a key that picks rows beside those that are picked: the tree does that itself. */
  private fun picksMore(e: java.awt.event.MouseEvent): Boolean = e.isShiftDown || if (com.intellij.openapi.util.SystemInfo.isMac) e.isMetaDown else e.isControlDown

  /** The rows that are being dragged out of this tree; empty for none. */
  private var dragged: List<FileTarget> = emptyList()

  /** The row that a drop at [point] is on, over its whole width; the folder itself below the rows. Null for no place. */
  private fun dropTargetAt(point: java.awt.Point): FileTarget? {
    val row = tree.getClosestRowForLocation(point.x, point.y)
    val bounds = tree.getRowBounds(row)
    if (bounds == null || point.y >= bounds.y + bounds.height) return root?.let { FileTarget(it, "", RowKind.TOP, ignored = false) }
    return targetOf((tree.getPathForRow(row)?.lastPathComponent as? DefaultMutableTreeNode)?.userObject)
  }

  /** What the line says of the folder that takes a drop now; null while nothing is dragged over the tree. */
  private var dropSaid: String? = null

  /** Rings the folder that takes a drop at [point], and names it in the line; null when no drop would land here. */
  private fun showDropPlace(point: java.awt.Point?) {
    val into = point?.let(::dropTargetAt)
    val base = into?.let(::pasteBase)
    val key = into?.let { if (base!!.isEmpty()) RowKey(it.root.place, RowKey.TOP, true) else RowKey(it.root.place, base, true) }
    tree.dropRow = key?.let { hand.find(it) }?.let { tree.getRowForPath(TreePath(it.path)) } ?: -1
    val said = into?.let { j3.ui.dropWord("folder", base!!.ifEmpty { it.root.name }) }
    if (said == dropSaid) return
    dropSaid = said
    showLine()
  }

  /** Drags the picked rows out as copies, and copies what is dropped into the folder under the pointer, as Paste does. */
  private inner class FilesDrag : javax.swing.TransferHandler() {
    override fun getSourceActions(c: JComponent): Int = COPY

    public override fun createTransferable(c: JComponent): java.awt.datatransfer.Transferable? {
      val rows = tree.selectionPaths.orEmpty().mapNotNull { targetOf((it.lastPathComponent as? DefaultMutableTreeNode)?.userObject) }
      if (rows.isEmpty() || rows.any { it.kind == RowKind.TOP || touchesGit(it.path) }) return null
      val files = rows.map { Path.of(it.root.folder, it.path) }
      // Another app takes the files as the disk has them.
      if (!savedBelow(files)) {
        say("A file has changes that could not be saved: it cannot be dragged.")
        return null
      }
      dragged = rows
      return FilesTransferable(files, null, rows.singleOrNull(), dragged = true)
    }

    override fun exportDone(source: JComponent?, data: java.awt.datatransfer.Transferable?, action: Int) {
      dragged = emptyList()
    }

    override fun canImport(support: TransferSupport): Boolean {
      if (!support.isDrop || support.sourceDropActions and COPY == 0) return false
      if (!com.intellij.ide.dnd.FileCopyPasteUtil.isFileListFlavorAvailable(support.dataFlavors)) return false
      val into = dropTargetAt(support.dropLocation.dropPoint) ?: return false
      if (dropRefusal(dragged, into) != null) return false
      support.dropAction = COPY
      return true
    }

    override fun importData(support: TransferSupport): Boolean {
      if (!canImport(support)) return false
      val into = dropTargetAt(support.dropLocation.dropPoint) ?: return false
      paste(into, into.root, support.transferable)
      return true
    }
  }

  /** For a dev run: what a drag of the rows of [paths] carries, built as the drag builds it. */
  internal fun dragForDev(paths: List<String>): java.awt.datatransfer.Transferable? {
    val place = root?.place ?: return null
    tree.selectionPaths = paths.mapNotNull { path -> (hand.find(RowKey(place, path, false)) ?: hand.find(RowKey(place, path, true)))?.let { TreePath(it.path) } }.toTypedArray()
    return FilesDrag().createTransferable(tree)
  }

  /** For a dev run: marks the row of the folder [path] as while files are dragged over it, or no row; with [drop], drops that there. */
  internal fun dropForDev(path: String?, drop: java.awt.datatransfer.Transferable? = null): String {
    val at = path?.let { hand.find(RowKey(root?.place ?: return "no folder", it, true)) }?.let { tree.getPathBounds(TreePath(it.path)) }
    showDropPlace(at?.let { java.awt.Point(it.x + 1, it.y + 1) })
    val into = at?.let { dropTargetAt(java.awt.Point(it.x + 1, it.y + 1)) } ?: return "no row"
    val refused = dropRefusal(dragged, into)
    if (drop != null && refused == null) paste(into, into.root, drop)
    dragged = emptyList()
    return refused ?: "takes"
  }

  /** What an act on the row of [shown] is about, as the row is now; null for no row of a folder that is shown. */
  private fun targetOf(shown: Any?): FileTarget? = when (shown) {
    is Entry -> rootOf(shown.place)?.let { root ->
      FileTarget(root, shown.node.path, if (shown.node.link != null) RowKind.LINK else if (shown.node.folder) RowKind.FOLDER else RowKind.FILE, shown.node.status == FileStatus.IGNORED)
    }
    is TopRow -> rootOf(shown.place)?.let { FileTarget(it, "", RowKind.TOP, ignored = false) }
    else -> null
  }

  /** The folder of [target] that a new file, a new folder or a terminal goes into: the row's own, or the folder of a file. */
  private fun baseOf(target: FileTarget): String =
    if (target.kind == RowKind.FOLDER || target.kind == RowKind.TOP) target.path else target.path.substringBeforeLast('/', "")

  /**
   * Shows the row of [target] in the file manager, or opens it with the app the system gives it. The path is looked
   * at off the UI thread first: one that leads out of the folder, or is gone, is refused.
   */
  private fun openOutside(act: FileAct, target: FileTarget, at: FilesRoot) {
    scope.launch {
      val name = target.path.ifEmpty { at.name }
      val refusal = withContext(Dispatchers.IO) {
        lookAgain(Path.of(at.folder), target.path, target.kind)?.let { return@withContext it }
        val top = Path.of(at.folder).toRealPath()
        val file = if (target.path.isEmpty()) top else top.resolve(target.path)
        val nofollow = java.nio.file.LinkOption.NOFOLLOW_LINKS
        if (act == FileAct.FINDER) {
          if (java.nio.file.Files.isDirectory(file, nofollow)) com.intellij.ide.actions.RevealFileAction.openDirectory(file) else com.intellij.ide.actions.RevealFileAction.openFile(file)
          null
        }
        else runCatching { java.awt.Desktop.getDesktop().open(file.toFile()); null }.getOrElse { "The system has no app to open $name." }
      }
      if (refusal != null && at in roots) say(refusal)
    }
  }

  /** Opens a terminal in the folder [base] of [at], for its thread or its project, and shows the Terminal window. */
  private fun openTerminal(base: String, at: FilesRoot) {
    val folder = if (base.isEmpty()) at.folder else Path.of(at.folder, base).toString()
    val owner = at.threadId ?: j3.ui.windows.projectOwner(at.project)
    val terminals = project.getService(j3.ui.panel.ThreadTerminals::class.java)
    com.intellij.openapi.wm.ToolWindowManager.getInstance(project).getToolWindow(j3.ui.windows.J3Window.TERMINAL.id)?.show()
    terminals.openIn(owner, folder, j3.ui.windows.terminalTabName(terminals.shell(), at.threadId?.let { j3.sessions.ThreadSessions.getInstance().store.get(it)?.title }, at.project)) { entry ->
      if (entry == null && at in roots) say("The terminal could not be started in ${base.ifEmpty { at.name }}.")
    }
  }

  /** Whether Git has read the folder of [target], so that its history can be shown. It reads the roots in memory, as the platform asks it on the UI thread. */
  private fun historyKnown(target: FileTarget): Boolean = runCatching {
    project.getService(com.intellij.vcs.log.VcsLogFileHistoryProvider::class.java)
      ?.canShowFileHistory(listOf(com.intellij.vcsUtil.VcsUtil.getFilePath(Path.of(target.root.folder, target.path).toString(), target.kind == RowKind.FOLDER || target.kind == RowKind.TOP)), null) == true
  }.getOrDefault(false)

  /** Opens the Git log of the file of [target] in the window Version Control. Its real path is looked at off the UI thread first. */
  private fun showHistory(target: FileTarget, at: FilesRoot) {
    scope.launch {
      val real = withContext(Dispatchers.IO) {
        // The top row: the folder itself, by its real path.
        if (target.path.isEmpty()) runCatching { Path.of(at.folder).toRealPath().toString() }.getOrNull()
        else insideFolder(Path.of(at.folder), target.path)?.takeIf { it.relative == target.path }?.file?.toString()
      }
      if (at !in roots) return@launch
      if (real == null) return@launch say("${target.path} is gone, or it is not inside the folder.")
      val provider = project.getService(com.intellij.vcs.log.VcsLogFileHistoryProvider::class.java)
      val paths = listOf(com.intellij.vcsUtil.VcsUtil.getFilePath(real, target.kind == RowKind.FOLDER || target.kind == RowKind.TOP))
      if (provider == null || !provider.canShowFileHistory(paths, null)) return@launch say(WHY_GIT_NOT_READ)
      provider.showFileHistory(paths, null)
    }
  }

  /** Runs [then] on the UI thread once the row of [target] was looked at again off it ([lookAgain]) and is what the menu saw. */
  private fun afterLook(target: FileTarget, at: FilesRoot, then: () -> Unit) {
    scope.launch {
      val refusal = withContext(Dispatchers.IO) { lookAgain(Path.of(at.folder), target.path, target.kind) }
      if (at !in roots) return@launch
      if (refusal != null) say(refusal) else then()
    }
  }

  /** The cut of this window that stands: its row is pale, and a paste moves it. Null for none. */
  private var standingCut: CutMark? = null
  private var cutKey: kotlinx.coroutines.Deferred<Any?>? = null
  private var cuts = 0L

  /** Whether an act that changes files runs: one at a time in the panel. */
  private var acting = false

  private fun endCut() {
    if (standingCut == null) return
    standingCut = null
    tree.repaint()
  }

  /** Puts the file of [target] on the system's clipboard, as a copy or, with [cut], as a cut that a paste in j3 moves. */
  private fun copyFiles(target: FileTarget, at: FilesRoot, cut: Boolean) {
    val file = if (target.path.isEmpty()) Path.of(at.folder) else Path.of(at.folder, target.path)
    val name = target.path.ifEmpty { at.name }.substringAfterLast('/')
    // Finder takes the file as the disk has it: changes in an open tab are saved first, and a save that fails stops it.
    if (!savedBelow(listOf(file))) return say("$name has changes that could not be saved: nothing was put on the clipboard.")
    if (cut) {
      cutRefusal(target, listed?.get(at.place)?.repos?.map { it.first }.orEmpty())?.let { return say(it) }
      val mark = CutMark(++cuts, target)
      standingCut = mark
      // What the row is now on the disk: a paste moves it only while it is still that file.
      cutKey = scope.async(Dispatchers.IO) { keyOf(target) }
      CopyPasteManager.getInstance().setContents(FilesTransferable(listOf(file), mark))
      tree.repaint()
      say("Cut $name: paste it where it goes.")
    }
    else {
      endCut()
      CopyPasteManager.getInstance().setContents(FilesTransferable(listOf(file), null, target))
      say("Copied $name.")
    }
  }

  /**
   * Pastes the files of the clipboard into the folder of the row of [into]. A cut of this window moves its row;
   * other files are copied, with a number where the name is taken. Nothing is written over. The clipboard is read
   * here, and its files are touched off the UI thread. A [drop] is copied the same way, and what is in the folder
   * already is left alone: a drop beside a file is easily made by accident.
   */
  private fun paste(into: FileTarget, at: FilesRoot, drop: java.awt.datatransfer.Transferable? = null) {
    if (acting) return say("Another act on files is under way.")
    val contents = drop ?: CopyPasteManager.getInstance().contents
    val files = contents?.let { com.intellij.ide.dnd.FileCopyPasteUtil.getFiles(it) }
    val cut = if (drop != null) null else runCatching { contents?.takeIf { it.isDataFlavorSupported(CUT_FLAVOR) }?.getTransferData(CUT_FLAVOR) as? CutMark }.getOrNull()
    val plan = pastePlan(files, cut, standingCut, into)
    // A paste ends the cut, also one that does nothing.
    if (cut != null && cut == standingCut) endCut()
    val base = pasteBase(into)
    when (plan) {
      is PastePlan.Not -> say(plan.reason)
      is PastePlan.Copy -> {
        // A file with changes in an open tab that are not on the disk is saved before it is copied; a save that fails stops it.
        if (!savedBelow(plan.files)) return say("A file has changes that could not be saved: nothing was pasted.")
        // A copy made in j3 is of the row it was: one that is gone, is another kind now or lies behind a link now is not copied.
        val source = runCatching { contents?.takeIf { it.isDataFlavorSupported(SOURCE_FLAVOR) }?.getTransferData(SOURCE_FLAVOR) as? FileTarget }.getOrNull()
          ?.takeIf { plan.files.size == 1 }
        runAct(at, plan.files.firstOrNull()?.fileName?.toString() ?: "", "Copying", FileAct.COPY, emptyList()) {
        val place = when (val look = intoAgain(Path.of(at.folder), base)) {
          is IntoLook.Refused -> return@runAct ActEnd(emptyList(), plan.files.map { it.fileName.toString() }, look.reason)
          is IntoLook.Found -> look.into
        }
        val acts = FileActs(trash = ::systemTrash)
        if (source != null && source.kind != RowKind.TOP) {
          val end = when (val look = lookAgain(source)) {
            is Look.Refused -> ActEnd(emptyList(), listOf(source.path), look.reason)
            is Look.Found -> acts.copy(look.at.file, look.at.kind, place, namesToTry(look.at.name, look.at.kind == RowKind.FOLDER))
          }
          return@runAct end
        }
        val ends = plan.files.map { file ->
          if (drop != null && inFolder(file, place.folder)) return@map ActEnd(emptyList(), listOf(file.fileName.toString()), PASTE_SAME_FOLDER)
          val kind = runCatching { java.nio.file.Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS) }.getOrNull()
            ?.let { if (it.isSymbolicLink) RowKind.LINK else if (it.isDirectory) RowKind.FOLDER else RowKind.FILE }
          if (kind == null) ActEnd(emptyList(), listOf(file.fileName.toString()), "${file.fileName} is gone.")
          else acts.copy(file, kind, place, namesToTry(file.fileName.toString(), kind == RowKind.FOLDER))
        }
        ActEnd(ends.flatMap { it.done }, ends.flatMap { it.left }, ends.firstNotNullOfOrNull { it.reason }, ends.lastOrNull { it.made != null }?.made)
      }
      }
      is PastePlan.Move -> {
        val from = plan.target
        val oldPath = Path.of(from.root.folder, from.path).toString()
        val seen = cutKey
        // The row must be the file that was cut before its tabs are saved: a save into a file that took its place would write over it.
        val check = {
          val seenKey = seen?.let { kotlinx.coroutines.runBlocking { it.await() } }
          when (val look = lookAgain(from)) {
            is Look.Refused -> look.reason
            is Look.Found -> changedSince(seenKey, look.at, "moved")
          }
        }
        runAct(at, from.path.substringAfterLast('/'), "Moving", FileAct.CUT, listOf(from.root.folder), tabsOf = oldPath, check = check) {
          val look = lookAgain(from)
          val place = intoAgain(Path.of(at.folder), base)
          when {
            look is Look.Refused -> ActEnd(emptyList(), listOf(from.path), look.reason)
            place is IntoLook.Refused -> ActEnd(emptyList(), listOf(from.path), place.reason)
            // The save can give the file a new key: the key after it is the one the move holds to.
            else -> FileActs(trash = ::systemTrash).move((look as Look.Found).at, (place as IntoLook.Found).into, look.at.name, keyOf(from))
          }
        }
      }
    }
  }

  /**
   * Runs [work] off the UI thread as the one act on files of the panel, and says how it ended ([actLine]). The text of
   * open tabs at [tabsOf] is saved first, and they follow a move. After 500 ms the line says that it runs. The
   * folder of [at] and the folders [others] are listed again.
   */
  private fun runAct(at: FilesRoot, name: String, doing: String, act: FileAct, others: List<String>, tabsOf: String? = null, check: (() -> String?)? = null, work: () -> ActEnd) {
    if (acting) return say("Another act on files is under way.")
    acting = true
    scope.launch {
      val slow = launch {
        kotlinx.coroutines.delay(500)
        if (at in roots) say("$doing $name…")
      }
      try {
        check?.let { withContext(Dispatchers.IO) { it() } }?.let { return@launch say(it) }
        val real = tabsOf?.let { path -> withContext(Dispatchers.IO) { runCatching { com.intellij.openapi.util.io.FileUtil.toSystemIndependentName(Path.of(path).parent.toRealPath().resolve(Path.of(path).fileName).toString()) }.getOrNull() } }
        val tabs = if (real != null) j3.ui.files.MovedTabs.take(project, real) ?: return@launch say("$name has changes that could not be saved: nothing was done.") else null
        val (end, found) = withContext(Dispatchers.IO) {
          try {
            val end = work()
            val local = LocalFileSystem.getInstance()
            val made = end.made?.let { Path.of(at.folder).toRealPath().resolve(it) }
            val found = if (tabs == null || real == null || made == null || end.left.isNotEmpty()) emptyMap() else tabs.paths.mapNotNull { open ->
              j3.ui.files.movedPath(open, real, com.intellij.openapi.util.io.FileUtil.toSystemIndependentName(made.toString()))?.let { moved -> local.refreshAndFindFileByNioFile(Path.of(moved))?.let { open to it } }
            }.toMap()
            if (real != null) Path.of(real).parent?.let { local.refreshAndFindFileByNioFile(it) }?.let { com.intellij.openapi.vfs.VfsUtil.markDirtyAndRefresh(false, true, true, it) }
            end to found
          }
          finally {
            for (folder in (others + at.folder).distinct()) j3.changes.FolderAsks.getInstance().ask(folder, j3.changes.AskWhy.J3_WROTE)
          }
        }
        if (end.made != null && end.left.isEmpty()) tabs?.reopen(found) else tabs?.putBack()
        slow.cancel()
        if (at in roots) say(actLine(act, end))
      }
      finally {
        slow.cancel()
        acting = false
      }
    }
  }

  /**
   * Asks before the row of [target] goes to the Trash (board frame 3), and moves it there after a yes. The text of
   * its open tabs is saved first, so the question is about what is on the disk. The question comes when its facts
   * are read, or after 2 s with what is not known said. The row is looked at again after the answer.
   */
  private fun askTrash(target: FileTarget, at: FilesRoot) {
    if (acting) return say("Another act on files is under way.")
    acting = true
    val name = target.path.substringAfterLast('/')
    val busy = works(at.folder)
    val repos = listed?.get(at.place)?.repos?.map { it.first }.orEmpty()
    scope.launch {
      try {
        // A system with no Trash is told before the question: a yes could do nothing.
        withContext(Dispatchers.IO) { trashRefusal(com.intellij.util.io.TrashBin.isSupported()) }?.let { return@launch say(it) }
        val real = withContext(Dispatchers.IO) { runCatching { com.intellij.openapi.util.io.FileUtil.toSystemIndependentName(Path.of(at.folder).toRealPath().resolve(target.path).toString()) }.getOrNull() }
          ?: return@launch say("The folder is gone.")
        // A text is saved only into the row that the menu saw: a row that is gone, a link or another kind now is not written to.
        (withContext(Dispatchers.IO) { lookAgain(target) } as? Look.Refused)?.let { return@launch say(it.reason) }
        if (at !in roots) return@launch
        val tabs = j3.ui.files.MovedTabs.take(project, real) ?: return@launch say("$name has changes that could not be saved: nothing was done.")
        var done = false
        try {
          val repository = { repositoryFor(target.path, repos, java.nio.file.Files.exists(Path.of(at.folder, ".git"), java.nio.file.LinkOption.NOFOLLOW_LINKS))?.let { Path.of(at.folder, it).toString() } }
          // What the row is now, by its key: the yes is for this file, not for one that takes its place.
          val seen = scope.async(Dispatchers.IO) { keyOf(target) }
          val read = scope.async(Dispatchers.IO) {
            when (val look = lookAgain(target)) {
              is Look.Refused -> look.reason
              is Look.Found -> readTrashFacts(look.at, repository(), busy)
            }
          }
          val facts = kotlinx.coroutines.withTimeoutOrNull(2_000) { read.await() } ?: unknownFacts(name, target.kind, busy)
          if (facts is String) return@launch say(facts)
          if (at !in roots) return@launch
          if (!askQuestion(trashQuestion(facts as TrashFacts))) return@launch
          if (at !in roots) return@launch
          val seenKey = seen.await()
          val refusal = withContext(Dispatchers.IO) {
            try {
              // What goes must be what the question said: a file that came or went meanwhile asks again.
              val now = (lookAgain(target) as? Look.Found)?.let { readTrashFacts(it.at, repository(), busy) }
              if (now != null && !sameFacts(facts, now)) "$name changed while the question was open. Nothing was done: ask again."
              else moveToTrash(target, ::systemTrash, seenKey)
            }
            finally {
              Path.of(real).parent?.let { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(it) }?.let { com.intellij.openapi.vfs.VfsUtil.markDirtyAndRefresh(false, true, true, it) }
              j3.changes.FolderAsks.getInstance().ask(at.folder, j3.changes.AskWhy.J3_WROTE)
            }
          }
          done = refusal == null
          if (at in roots) say(refusal ?: "Moved $name to the Trash.")
        }
        finally {
          if (!done) tabs.putBack()
        }
      }
      finally {
        acting = false
      }
    }
  }

  /**
   * Asks before the file of [target] goes back to the last commit, and puts it back after a yes. Its open tabs are
   * saved first, so the question is about what is on the disk, and they are only read until it ended. The facts
   * are read in the deepest repository that holds the file; the file must still be what they saw when it acts.
   */
  private fun askRollBack(target: FileTarget, at: FilesRoot) {
    if (acting) return say("Another act on files is under way.")
    acting = true
    val name = target.path.substringAfterLast('/')
    val busy = works(at.folder)
    val repos = listed?.get(at.place)?.repos?.map { it.first }.orEmpty()
    scope.launch {
      try {
        val real = withContext(Dispatchers.IO) { runCatching { com.intellij.openapi.util.io.FileUtil.toSystemIndependentName(Path.of(at.folder).toRealPath().resolve(target.path).toString()) }.getOrNull() }
          ?: return@launch say("The folder is gone.")
        // A text is saved only into the file that the menu saw: a row that is gone, a link or another kind now is not written to.
        (withContext(Dispatchers.IO) { lookAgain(target) } as? Look.Refused)?.let { return@launch say(it.reason) }
        if (at !in roots) return@launch
        val tabs = j3.ui.files.MovedTabs.take(project, real) ?: return@launch say("$name has changes that could not be saved: nothing was done.")
        try {
          val read: Any = withContext(Dispatchers.IO) {
            when (val look = lookAgain(target)) {
              is Look.Refused -> look.reason
              is Look.Found -> {
                // The real top that the look found, so the repository is named with no link.
                val repo = repositoryFor(target.path, repos, java.nio.file.Files.exists(look.at.root.resolve(".git"), java.nio.file.LinkOption.NOFOLLOW_LINKS))
                if (repo == null) "$name is not in a repository."
                else j3.git.readRollBack(look.at.root.resolve(repo).toString(), j3.git.insideRepository(target.path, repo)) ?: "j3 could not read $name in Git."
              }
            }
          }
          if (at !in roots) return@launch
          val facts = read as? j3.git.RollBackFacts ?: return@launch say(read as String)
          if (!facts.inCommit) return@launch say(j3.git.ROLL_BACK_NOT_IN_GIT)
          if (!facts.differs) return@launch say(j3.git.ROLL_BACK_SAME)
          if (!askQuestion(rollBackQuestion(name, busy))) return@launch
          // The panel shows another folder now: the yes was for a view that is gone.
          if (at !in roots) return@launch say("The folder changed while the question was open: nothing was done.")
          var copy: j3.git.RollBackCopy? = null
          val refusal = withContext(Dispatchers.IO) {
            try {
              j3.git.rollBack(facts) { copy = it }
            }
            finally {
              LocalFileSystem.getInstance().refreshAndFindFileByNioFile(Path.of(real))?.let { com.intellij.openapi.vfs.VfsUtil.markDirtyAndRefresh(false, false, false, it) }
              j3.changes.FolderAsks.getInstance().ask(at.folder, j3.changes.AskWhy.J3_WROTE)
            }
          }
          val kept = copy
          if (at in roots) say(refusal ?: "Rolled back $name.", undo = kept?.takeIf { refusal == null }?.let { { undoRollBack(it, at, real) } })
        }
        finally {
          // The file stays where it is: what was unlocked for editing is so again.
          tabs.putBack()
        }
      }
      finally {
        acting = false
      }
    }
  }

  /**
   * A folder's Roll Back… (issue #46): the open tabs below it are saved first; the files below it that differ from
   * the last commit are read, each as it is ([j3.git.readFolderRollBack]); the question names them; after a yes each
   * goes back as it was seen, and one that changed meanwhile is left and named. Undo puts back each copy.
   */
  private fun askFolderRollBack(target: FileTarget, at: FilesRoot) {
    if (acting) return say("Another act on files is under way.")
    acting = true
    val name = target.path.substringAfterLast('/')
    val busy = works(at.folder)
    val list = listed?.get(at.place)
    val repos = list?.repos?.map { it.first }.orEmpty()
    val topRepository = list?.topRepository == true
    scope.launch {
      try {
        val real = withContext(Dispatchers.IO) { runCatching { com.intellij.openapi.util.io.FileUtil.toSystemIndependentName(Path.of(at.folder).toRealPath().resolve(target.path).toString()) }.getOrNull() }
          ?: return@launch say("The folder is gone.")
        (withContext(Dispatchers.IO) { lookAgain(target) } as? Look.Refused)?.let { return@launch say(it.reason) }
        if (at !in roots) return@launch
        val tabs = j3.ui.files.MovedTabs.take(project, real) ?: return@launch say("$name has changes that could not be saved: nothing was done.")
        try {
          val read: Any = withContext(Dispatchers.IO) {
            when (val look = lookAgain(target)) {
              is Look.Refused -> look.reason
              is Look.Found -> {
                val repo = repositoryFor(target.path, repos, topRepository)
                if (repo == null) "$name is not in a repository."
                // The top of a repository below: one question over a whole repository is too large a step (ruling 1).
                else if (j3.git.insideRepository(target.path, repo).isEmpty()) "$name is a repository of its own: roll back its files in Changes, one by one."
                else j3.git.readFolderRollBack(look.at.root.resolve(repo).toString(), j3.git.insideRepository(target.path, repo))
              }
            }
          }
          if (at !in roots) return@launch
          val ready = when (read) {
            is j3.git.FolderRollBackRead.Ready -> read
            is j3.git.FolderRollBackRead.Refused -> return@launch say(read.reason)
            else -> return@launch say(read as String)
          }
          if (!askQuestion(folderRollBackQuestion(name, ready.files.map { it.path }, ready.newStay, busy))) return@launch
          if (at !in roots) return@launch say("The folder changed while the question was open: nothing was done.")
          val copies = ArrayList<j3.git.RollBackCopy>()
          val end = withContext(Dispatchers.IO) {
            try {
              j3.git.rollBackFolder(ready.files, folder = ready.folder) { copies += it }
            }
            finally {
              LocalFileSystem.getInstance().refreshAndFindFileByNioFile(Path.of(real))?.let { com.intellij.openapi.vfs.VfsUtil.markDirtyAndRefresh(false, true, true, it) }
              j3.changes.FolderAsks.getInstance().ask(at.folder, j3.changes.AskWhy.J3_WROTE)
            }
          }
          val line = if (end.stopped != null && end.done == 0 && end.left.isEmpty()) end.stopped
                     else folderRolledLine(name, end.done, end.left, end.stopped, ready.files.size)
          if (at in roots) say(line, undo = copies.toList().takeIf { it.isNotEmpty() }?.let { kept -> { undoFolderRollBack(kept, at, real, name) } })
        }
        finally {
          tabs.putBack()
        }
      }
      finally {
        acting = false
      }
    }
  }

  /** `Undo` after a folder's roll back: puts back each copy that is still as the roll back left it, in reverse order. */
  private fun undoFolderRollBack(copies: List<j3.git.RollBackCopy>, at: FilesRoot, real: String, name: String) {
    if (acting) return say("Another act on files is under way.")
    acting = true
    scope.launch {
      try {
        val tabs = j3.ui.files.MovedTabs.take(project, real) ?: return@launch say("$name has changes that could not be saved: Undo did nothing.")
        try {
          val left = withContext(Dispatchers.IO) {
            try {
              j3.git.undoFolderRollBack(copies)
            }
            finally {
              LocalFileSystem.getInstance().refreshAndFindFileByNioFile(Path.of(real))?.let { com.intellij.openapi.vfs.VfsUtil.markDirtyAndRefresh(false, true, true, it) }
              j3.changes.FolderAsks.getInstance().ask(at.folder, j3.changes.AskWhy.J3_WROTE)
            }
          }
          if (at in roots) say(undoneLine(name, copies.size, left))
        }
        finally {
          tabs.putBack()
        }
      }
      finally {
        acting = false
      }
    }
  }

  /**
   * `Undo` after a roll back: puts the index entries and the file of [copy] back, when they are still as the roll back
   * left them ([j3.git.undoRollBack]). The text of open tabs of [real] is saved first, as for the roll back.
   */
  private fun undoRollBack(copy: j3.git.RollBackCopy, at: FilesRoot, real: String) {
    if (acting) return say("Another act on files is under way.")
    acting = true
    val name = copy.path.substringAfterLast('/')
    scope.launch {
      try {
        val tabs = j3.ui.files.MovedTabs.take(project, real) ?: return@launch say("$name has changes that could not be saved: Undo did nothing.")
        try {
          val refusal = withContext(Dispatchers.IO) {
            try {
              j3.git.undoRollBack(copy)
            }
            finally {
              Path.of(real).parent?.let { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(it) }?.let { com.intellij.openapi.vfs.VfsUtil.markDirtyAndRefresh(false, true, true, it) }
              j3.changes.FolderAsks.getInstance().ask(at.folder, j3.changes.AskWhy.J3_WROTE)
            }
          }
          if (at in roots) say(refusal ?: "Put back the changes of $name.")
        }
        finally {
          tabs.putBack()
        }
      }
      finally {
        acting = false
      }
    }
  }

  /**
   * Shows [question] as j3's other questions do ([j3.ui.chat.askRewind] is the model). Cancel has the focus first and
   * is the default: Backspace and then Enter lose nothing. True for the button that acts.
   */
  private fun askQuestion(question: Question): Boolean = questionDialog(question, modal = true).showAndGet()

  /** The dialog of [question]; a dev run shows it with no [modal] wait, to draw it. */
  private fun questionDialog(question: Question, modal: Boolean): com.intellij.openapi.ui.DialogWrapper =
    object : com.intellij.openapi.ui.DialogWrapper(project, true, if (modal) com.intellij.openapi.ui.DialogWrapper.IdeModalityType.IDE else com.intellij.openapi.ui.DialogWrapper.IdeModalityType.MODELESS) {
      init {
        title = question.title
        setOKButtonText(question.button)
        init()
      }

      override fun createActions(): Array<javax.swing.Action> {
        okAction.putValue(DEFAULT_ACTION, null)
        cancelAction.putValue(DEFAULT_ACTION, true)
        return arrayOf(cancelAction, okAction)
      }

      override fun getPreferredFocusedComponent(): JComponent? = getButton(cancelAction)

      override fun createCenterPanel(): JComponent = com.intellij.ui.components.JBLabel(
        "<html><body style='width: 300px'><b>${com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(question.title)}</b><br><br>" +
        "${com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(question.body)}</body></html>",
      )
    }

  /**
   * Saves each document of a file at or below [paths] with changes that are not on the disk. False when one of them
   * is still not saved then. On the UI thread.
   */
  private fun savedBelow(paths: List<Path>): Boolean {
    val documents = com.intellij.openapi.fileEditor.FileDocumentManager.getInstance()
    val sources = paths.map { com.intellij.openapi.util.io.FileUtil.toSystemIndependentName(it.toString()) }
    for (document in documents.unsavedDocuments) {
      val file = documents.getFile(document) ?: continue
      if (sources.none { j3.ui.files.movedPath(file.path, it, it) != null }) continue
      documents.saveDocument(document)
      if (documents.isDocumentUnsaved(document)) return false
    }
    return true
  }

  /** [followRename] once the tree has its new rows. */
  private fun followLater() {
    if (renaming != null) com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater { followRename() }
  }

  /** The field of Rename in place that is open; null for none. */
  private var renaming: RenameField? = null

  /** The names in the folder of [path] of [at], as the list has them: the files and the folders. */
  private fun namesBeside(path: String, at: FilesRoot): Set<String> {
    val above = path.substringBeforeLast('/', "")
    val start = if (above.isEmpty()) "" else "$above/"
    val listed = listed?.get(at.place)?.paths.orEmpty() + kept.madeIn(at.place)
    return listed.filter { it.startsWith(start) }.mapTo(HashSet()) { it.removePrefix(start).substringBefore('/') }
  }

  /** Where the field of Rename stands over the row at [path] of the tree: over the name, 20 high, to the right edge less the side. */
  private fun fieldBounds(path: TreePath): java.awt.Rectangle? {
    val row = tree.getPathBounds(path) ?: return null
    // The text of the field stands where the name was: its border and its inner space are to the left of it.
    val x = row.x + JBUI.scale(FilesLook.PICTURE + FilesLook.GAP) - JBUI.scale(FilesLook.GAP)
    val right = tree.visibleRect.let { it.x + it.width } - JBUI.scale(FilesLook.SIDE + KitSpace.s0_5)
    val high = row.height - JBUI.scale(KitSpace.s1)
    return java.awt.Rectangle(x, row.y + (row.height - high) / 2, (right - x).coerceAtLeast(tree.getFontMetrics(tree.font).stringWidth("MMMMMM")), high)
  }

  /** Opens the field of Rename in the row of [target] (board frame 4). */
  private fun startRename(target: FileTarget, at: FilesRoot) {
    closeRename()
    val node = hand.find(RowKey(at.place, target.path, target.kind == RowKind.FOLDER)) ?: return say("${target.path} is not in the tree now.")
    val path = TreePath(node.path)
    tree.scrollPathToVisible(path)
    val bounds = fieldBounds(path) ?: return
    // Whether a disk takes a name in another case as the same is not asked here: the rename refuses a taken name on the disk.
    // What the row is now on the disk, to tell it at the rename from a file that took its place meanwhile.
    val seen = scope.async(Dispatchers.IO) { keyOf(target) }
    val field = RenameField(tree, target, namesBeside(target.path, at), ignoresCase = false, keep = { name -> closeRename(); renameTo(target, at, name, seen) }, leave = { byKey ->
      closeRename()
      if (byKey) tree.requestFocusInWindow()
    })
    renaming = field
    field.open(bounds)
  }

  private fun closeRename() {
    val field = renaming ?: return
    renaming = null
    field.remove()
  }

  /** The field follows its row when the tree changes; a row that is gone or out of sight closes it, and the line says so. */
  private fun followRename() {
    val field = renaming ?: return
    val target = field.target
    val node = hand.find(RowKey(target.root.place, target.path, target.kind == RowKind.FOLDER))
    val path = node?.let { TreePath(it.path) }
    val bounds = path?.takeIf { target.root in roots && tree.isVisible(it) }?.let { fieldBounds(it) }
    if (bounds == null) {
      closeRename()
      say("${target.path} is not in the tree any more: it is not renamed.")
      return
    }
    if (bounds != field.field.bounds) field.place(bounds)
  }

  /**
   * Renames the row of [target] to [name] on the disk, in its own folder. The text of its open tabs is saved first,
   * and a text that cannot be saved ends it. The row is looked at again, the rename refuses a taken name in one
   * step, and the tabs open again at the new path. The panel lists the folder again.
   */
  private fun renameTo(target: FileTarget, at: FilesRoot, name: String, seen: kotlinx.coroutines.Deferred<Any?>) {
    if (acting) return say("Another act on files is under way.")
    acting = true
    scope.launch {
      try {
        renameNow(target, at, name, seen)
      }
      finally {
        acting = false
      }
    }
  }

  private suspend fun renameNow(target: FileTarget, at: FilesRoot, name: String, seen: kotlinx.coroutines.Deferred<Any?>) {
    run {
      val top = withContext(Dispatchers.IO) { runCatching { Path.of(at.folder).toRealPath() }.getOrNull() } ?: return say("The folder is gone.")
      if (at !in roots) return
      // The paths of the platform's files have / on every system.
      val oldPath = com.intellij.openapi.util.io.FileUtil.toSystemIndependentName(top.resolve(target.path).toString())
      val seenKey = seen.await()
      // The row must be the file the field opened on before its tabs are saved: a save into a file that took its place would write over it.
      withContext(Dispatchers.IO) {
        when (val look = lookAgain(target)) {
          is Look.Refused -> look.reason
          is Look.Found -> changedSince(seenKey, look.at)
        }
      }?.let { return say(it) }
      val tabs = j3.ui.files.MovedTabs.take(project, oldPath) ?: return say("${target.path} has changes that could not be saved: it is not renamed.")
      val newPath = renamedPath(target.path, name)
      // The tree keeps open folders by their paths: what was open of the folder is open under its new name. Held from
      // before the rename, as the list that follows it can come first; let go when the rename failed.
      val renamed = Triple(at.place, newPath, movedOpen(hand.place().open, at.place, target.path, newPath)).takeIf { target.kind == RowKind.FOLDER }?.also { renamedFolders += it }
      val (end, found) = withContext(Dispatchers.IO) {
        try {
          val end = when (val look = lookAgain(target)) {
            is Look.Refused -> ActEnd(emptyList(), listOf(target.path), look.reason)
            // The save can give the file a new key: the key after it is the one the rename holds to.
            is Look.Found -> FileActs(trash = { throw java.io.IOException("a rename does not use the Trash") }).rename(look.at, name, keyOf(target))
          }
          // The platform is told of the old path and the new one, and the moved files of the tabs are found at their new place.
          val local = LocalFileSystem.getInstance()
          local.refreshAndFindFileByNioFile(top.resolve(target.path).parent ?: top)?.let { com.intellij.openapi.vfs.VfsUtil.markDirtyAndRefresh(false, true, true, it) }
          val found = if (end.reason != null) emptyMap() else tabs.paths.mapNotNull { open ->
            j3.ui.files.movedPath(open, oldPath, com.intellij.openapi.util.io.FileUtil.toSystemIndependentName(top.resolve(newPath).toString()))?.let { moved -> local.refreshAndFindFileByNioFile(Path.of(moved))?.let { open to it } }
          }.toMap()
          end to found
        }
        finally {
          j3.changes.FolderAsks.getInstance().ask(at.folder, j3.changes.AskWhy.J3_WROTE)
        }
      }
      if (end.reason == null) tabs.reopen(found) else tabs.putBack()
      if (end.reason != null) renamed?.let { renamedFolders.remove(it) }
      if (at !in roots) return
      if (end.reason != null) return say(end.reason)
      if (target.kind != RowKind.FOLDER) {
        choices.pickFile(at.key, newPath)
        reveals.opened(at.key, newPath)
      }
      say("Renamed to $name.")
    }
  }

  /** Does [act] on [target], when its folder is still shown. */
  private fun act(act: FileAct, target: FileTarget) {
    val at = target.root.takeIf { it in roots } ?: return say("The folder of that row is not shown any more.")
    // What Git keeps for itself takes no act.
    if (touchesGit(target.path)) return say(WHY_GIT)
    val folderRow = target.kind == RowKind.FOLDER || target.kind == RowKind.TOP
    when (act) {
      FileAct.OPEN -> if (!folderRow) afterLook(target, at) { open(target.path, preview = false, at) }
      FileAct.EDIT -> if (!folderRow) afterLook(target, at) { edit(target.path, at) }
      FileAct.OPEN_RIGHT -> if (!folderRow) afterLook(target, at) { open(target.path, preview = false, at, beside = true) }
      FileAct.ADD -> addToMessage(target.path, at, folder = folderRow)
      FileAct.NEW_FILE -> askNewFile(baseOf(target), at)
      FileAct.NEW_FOLDER -> askNewFolder(baseOf(target), at)
      FileAct.PATH_WHOLE, FileAct.PATH_INSIDE, FileAct.PATH_NAME -> copyPath(act, target.path, at)
      FileAct.FINDER, FileAct.DEFAULT_APP -> openOutside(act, target, at)
      FileAct.TERMINAL -> afterLook(target.copy(path = baseOf(target), kind = if (baseOf(target).isEmpty()) RowKind.TOP else RowKind.FOLDER), at) { openTerminal(baseOf(target), at) }
      FileAct.EXPAND_BELOW -> hand.find(RowKey(at.place, if (target.kind == RowKind.TOP) RowKey.TOP else target.path, true))?.let { expandBelow(it) }
      FileAct.RELOAD -> reload()
      FileAct.COMMIT -> openChanges(act, target, at)
      FileAct.COMPARE_BRANCH -> if (target.kind == RowKind.FILE) compareWithBranch(target, at)
      FileAct.GIT_ADD, FileAct.GIT_IGNORE -> if (target.kind != RowKind.TOP) gitAct(act, target, at)
      FileAct.CHANGES -> if (folderRow) openChanges(act, target, at) else {
        val threadId = at.threadId ?: return say(WHY_NO_THREAD_CHANGES)
        val change = changeOf(target.path, changes(at)) ?: return say(WHY_NO_CHANGES)
        project.getService(j3.ui.panel.ThreadPanelController::class.java)?.showChangeOfFile(threadId, at.folder, target.path, change)
      }
      FileAct.HISTORY -> showHistory(target, at)
      FileAct.RENAME -> if (target.kind != RowKind.TOP) startRename(target, at)
      FileAct.COPY -> copyFiles(target, at, cut = false)
      FileAct.CUT -> copyFiles(target, at, cut = true)
      FileAct.PASTE -> paste(target, at)
      FileAct.TRASH -> if (target.kind != RowKind.TOP) askTrash(target, at)
      // The project the menu showed, not the one in front when the press comes.
      FileAct.REMOVE_PROJECT -> if (target.kind == RowKind.TOP) project.getService(j3.ui.ThreadsController::class.java)?.askRemoveFromJ3(target.root.project)
      FileAct.ROLL_BACK -> if (target.kind == RowKind.FOLDER) askFolderRollBack(target, at) else if (!folderRow) askRollBack(target, at)
      else -> {}
    }
  }

  /**
   * Add to Git and Add to .gitignore (issue #46): the text of the row's open tabs is saved first, so git takes what
   * the user sees; the row is looked at again off the UI thread, and the act runs in the deepest repository that
   * holds it, at its real top. One act on files at a time. The folder is read again after it.
   */
  private fun gitAct(act: FileAct, target: FileTarget, at: FilesRoot) {
    if (acting) return say("Another act on files is under way.")
    val folder = target.kind == RowKind.FOLDER
    val name = target.path.substringAfterLast('/')
    val list = listed?.get(at.place)
    val repos = list?.repos?.map { it.first }.orEmpty()
    val topRepository = list?.topRepository == true
    acting = true
    scope.launch {
      try {
        // A text is saved only into the row that the menu saw: a row that is a link now, or behind one, is not written to.
        (withContext(Dispatchers.IO) { lookAgain(target) } as? Look.Refused)?.let { return@launch say(it.reason) }
        if (at !in roots) return@launch
        if (!savedBelow(listOf(Path.of(at.folder, target.path)))) return@launch say("$name has changes that could not be saved: nothing was done.")
        val line = withContext(Dispatchers.IO) {
          try {
            when (val look = lookAgain(target)) {
              is Look.Refused -> look.reason
              is Look.Found -> {
                val repo = repositoryFor(target.path, repos, topRepository)
                if (repo == null) "$name is not in a repository."
                // The top of a repository below is that repository's own: nothing of it goes into the repository around it.
                else if (j3.git.insideRepository(target.path, repo).isEmpty()) "$name is a repository of its own: use its Changes."
                else gitActIn(act, look.at.root.resolve(repo).toString(), j3.git.insideRepository(target.path, repo), name, folder)
              }
            }
          }
          finally {
            j3.changes.FolderAsks.getInstance().ask(at.folder, j3.changes.AskWhy.J3_WROTE)
          }
        }
        if (at in roots) say(line)
      }
      finally {
        acting = false
      }
    }
  }

  /** Runs [act] for the row at [inside] of the repository at its real top [top]; gives the Files line. Off the UI thread. */
  private fun gitActIn(act: FileAct, top: String, inside: String, name: String, folder: Boolean): String = when (act) {
    FileAct.GIT_ADD -> when (val end = j3.git.addToGit(top, inside, folder)) {
      is j3.git.AddEnd.Added -> j3.git.addedLine(name, folder, end.count)
      is j3.git.AddEnd.Refused -> end.reason
    }
    FileAct.GIT_IGNORE -> j3.git.addToIgnore(top, inside, folder)
    else -> ""
  }

  /** The picker of Compare with Branch… that is open; a second press opens no other. */
  private var openPicker: com.intellij.openapi.ui.popup.ListPopup? = null

  /** Whether the refs for a picker are being read. */
  private var comparing = false

  /**
   * Compare with Branch… (board frame 4): the refs of the repository that holds the file are read off the UI thread,
   * 2 s at most, and then the picker shows. A pick reads the file on that ref again, by the commit the ref names then.
   */
  private fun compareWithBranch(target: FileTarget, at: FilesRoot) {
    if (comparing || openPicker?.isVisible == true) return
    comparing = true
    val name = target.path.substringAfterLast('/')
    val list = listed?.get(at.place)
    val repos = list?.repos?.map { it.first }.orEmpty()
    val topRepository = list?.topRepository == true
    scope.launch {
      try {
        val found: Any = withContext(Dispatchers.IO) {
          when (val look = lookAgain(target)) {
            is Look.Refused -> look.reason
            is Look.Found -> repositoryFor(target.path, repos, topRepository)?.let { repo ->
              look.at.root.resolve(repo).toString() to (j3.git.insideRepository(target.path, repo))
            } ?: "$name is not in a repository."
          }
        }
        @Suppress("UNCHECKED_CAST") val (top, inside) = found as? Pair<String, String> ?: return@launch say(found as String)
        // At the limit the read is interrupted, and git with it: nothing keeps the repository's turn.
        val refs = kotlinx.coroutines.withTimeoutOrNull(2_000) {
          kotlinx.coroutines.runInterruptible(Dispatchers.IO) { j3.git.readRefs(top)?.let { it to j3.git.readCurrentBranch(top) } }
        } ?: return@launch say(REFS_NOT_READ)
        if (refs.first.isEmpty()) return@launch say(NO_REFS)
        if (at !in roots) return@launch
        val context = com.intellij.ide.DataManager.getInstance().getDataContext(tree)
        val popup = comparePicker(name, j3.git.pickerRows(refs.first, refs.second), context) { row -> showComparison(target, at, top, inside, name, row) }
        openPicker = popup
        popup.showInBestPositionFor(context)
      }
      finally {
        comparing = false
      }
    }
  }

  /** Reads the file of [target] on the ref of [row] and shows it against the live file, in a diff tab of its own. */
  private fun showComparison(target: FileTarget, at: FilesRoot, top: String, inside: String, name: String, row: j3.git.PickerRow) {
    scope.launch {
      val left = withContext(Dispatchers.IO) { j3.git.readLeft(top, row.ref.full, inside, row.ref.name) }
      if (left is j3.git.LeftSide.Refused) return@launch say(left.reason)
      // The right side is the file the menu saw, no link, in the repository that was read: found again off the UI
      // thread, and its text loaded there too.
      val found = withContext(Dispatchers.IO) {
        (lookAgain(target) as? Look.Found)?.at?.file
          ?.takeIf { !java.nio.file.Files.isSymbolicLink(it) && it == Path.of(top).resolve(inside) }
          ?.let { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(it) }
          ?.let { file -> com.intellij.openapi.application.readAction { com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().getDocument(file) }?.let { file to it } }
      } ?: return@launch say("$name is gone, a link, or in another repository now: no diff is shown.")
      if (at !in roots) return@launch
      showCompare(project, name, row.ref.name, left as j3.git.LeftSide.Text, found.first, found.second)
    }
  }

  /**
   * Commit File…, Commit Folder… and a folder's Show Changes (issue #46): Changes with the row alone, after the
   * controller checked the thread's folder and the path off the UI thread. The thread and folder are those of the row
   * at the press.
   */
  private fun openChanges(act: FileAct, target: FileTarget, at: FilesRoot) {
    when (val ask = changesAsk(act, target)) {
      null -> {}
      is ChangesAsk.Say -> say(ask.text)
      is ChangesAsk.Open -> {
        val name = target.path.ifEmpty { at.name }.substringAfterLast('/')
        project.getService(j3.ui.panel.ThreadPanelController::class.java)?.commitInChanges(ask.filter, at.folder, name, ask.commit) { text -> if (at in roots) say(text) }
      }
    }
  }

  /**
   * Opens the file at [path] of [at], the one folder when none is named, as a tab that is read. A file that is
   * binary or too large is not opened: the line under the tree says why. A picture and a PDF open in their own tab.
   */
  internal fun open(path: String, preview: Boolean, at: FilesRoot? = root, beside: Boolean = false) {
    val now = at ?: return
    // The row can have been picked while another thread was in front in this folder: it is the last opened file of this one too.
    choices.pickFile(now.key, path)
    scope.launch {
      val refusal = withContext(Dispatchers.IO) { notShown(now.folder, path) }
      if (now !in roots) return@launch
      if (refusal != null) {
        say(refusal)
        return@launch
      }
      val opened = openInEditor(project, now.folder, path, preview, owner = owner(now), html = true, column = if (beside) ({ columnBeside(project) }) else null) { now in roots }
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

  /** [notShownReason] for the file at [path] of [folder]. Off the UI thread. */
  private fun notShown(folder: String, path: String): String? = notShownReason(Path.of(folder), path)

  /** Whom a tab opened from this window belongs to: the thread of the folder, or its project when no thread is in front. */
  private fun owner(now: FilesRoot) = j3.ui.files.Owner(now.threadId, now.project, now.folder)

  private fun cannotOpen(path: String, at: FilesRoot) =
    "$path cannot be opened: it is gone, or it is not inside ${if (at.threadId != null) "the thread's folder" else "the project's folder"}."

  /**
   * Puts a mention of the file into the draft of the thread's message. A conversation that is not in front, as
   * behind the tab of a file, is brought to the front with the caret in its box. Nothing is sent. A project with
   * no thread in front has no message to add to.
   */
  internal fun addToMessage(path: String, at: FilesRoot? = root, folder: Boolean = false) {
    val threadId = at?.threadId
    if (threadId == null) {
      say("Open a thread to add a file to its message.")
      return
    }
    if (folder && path.isEmpty()) return say("The project's own folder is the thread's: there is nothing to add.")
    if (visibleThread() == threadId) ComposerRequests.insert(threadId, if (folder) folderMention(path) else mention(path))
    else j3.ui.files.addToThread(project, threadId, if (folder) path.trimEnd('/') + "/" else path)
    say("Added to the message.")
  }

  private fun copyPath(act: FileAct, path: String, at: FilesRoot) {
    CopyPasteManager.getInstance().setContents(StringSelection(copiedPath(act, at.folder, path)))
    say("Copied.")
  }

  /** The folder a new file goes into: that of the selected row, and the top with nothing selected. */
  fun newFileBase(): String = selectedEntry()?.node?.takeIf { it.status != FileStatus.IGNORED }?.let { if (it.folder) it.path else it.path.substringBeforeLast('/', "") }.orEmpty()

  /** The press of New File over the tree: in the folder of the picked row. With several rows picked the folder is not known. */
  fun newFile() = if (tree.selectionCount > 1) say(j3.ui.dropWord("several")) else askNewFile()

  /** Asks for the name of a new file in the folder [base] of [at], and makes it. With several folders shown, the folder of the selected row. */
  fun askNewFile(base: String = newFileBase(), at: FilesRoot? = ((tree.lastSelectedPathComponent as? DefaultMutableTreeNode)?.userObject as? TreeRow)?.let { rootOf(it.key.root) } ?: root) {
    if (at == null) {
      say("Select a project to make a file in it.")
      return
    }
    val existing = listed?.get(at.place)?.paths?.toSet().orEmpty()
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

  /** Asks for the name of a new folder in the folder [base] of [at], and makes it. */
  fun askNewFolder(base: String, at: FilesRoot) {
    val existing = listed?.get(at.place)?.paths?.toSet().orEmpty()
    val asked = Messages.showInputDialog(
      project, if (base.isEmpty()) "Name of the new folder in ${at.name}:" else "Name of the new folder in $base:", "New Folder", null, "",
      object : InputValidatorEx {
        override fun getErrorText(input: String): String? = (newFolderTarget(base, input, existing) as? NewFileTarget.Refused)?.reason
        override fun checkInput(input: String): Boolean = getErrorText(input) == null
        override fun canClose(input: String): Boolean = checkInput(input)
      },
    ) ?: return
    // The question was open a while: the window may have left the folder.
    if (at !in roots) return say("The folder of that row is not shown any more.")
    val target = newFolderTarget(base, asked, listed?.get(at.place)?.paths?.toSet().orEmpty())
    if (target !is NewFileTarget.Ok) return say((target as NewFileTarget.Refused).reason)
    scope.launch {
      val refusal = withContext(Dispatchers.IO) {
        try { createNewFolder(Path.of(at.folder), target.relative, base = base) } finally { j3.changes.FolderAsks.getInstance().ask(at.folder, j3.changes.AskWhy.J3_WROTE) }
      }
      // Git lists no empty folder: j3 keeps the row of the one it made while it is empty, also when another thread of the folder came to the front.
      if (refusal == null) kept.made(at.place, target.relative)
      if (at !in roots) return@launch
      if (refusal != null) return@launch say(refusal)
      showRows()
      say("Made ${target.relative}.")
    }
  }

  /** Makes the empty file that [typed] names below [base], never over a file that is there, and opens it for editing. What happened is said under the tree. */
  internal fun newFile(base: String, typed: String, at: FilesRoot? = root) {
    val now = at ?: return
    val target = newFileTarget(base, typed, listed?.get(now.place)?.paths?.toSet().orEmpty())
    if (target !is NewFileTarget.Ok) {
      say((target as NewFileTarget.Refused).reason)
      return
    }
    scope.launch {
      // Asked where it is written: the window can have left the folder when the write ends.
      val refusal = withContext(Dispatchers.IO) {
        try { createNewFile(Path.of(now.folder), target.relative) } finally { j3.changes.FolderAsks.getInstance().ask(now.folder, j3.changes.AskWhy.J3_WROTE) }
      }
      if (now !in roots) return@launch
      if (refusal != null) {
        say(refusal)
        return@launch
      }
      choices.pickFile(now.key, target.relative)
      reveals.opened(now.key, target.relative)
      edit(target.relative, now)
    }
  }

  private companion object {
    /** The acts that exist: an act that a later task builds has no entry and no key before it. */
    val BUILT_ACTS = setOf(
      FileAct.OPEN, FileAct.OPEN_RIGHT, FileAct.EDIT, FileAct.ADD, FileAct.NEW, FileAct.NEW_FILE, FileAct.NEW_FOLDER, FileAct.COPY_PATH, FileAct.PATH_WHOLE,
      FileAct.PATH_INSIDE, FileAct.PATH_NAME, FileAct.OPEN_IN, FileAct.FINDER, FileAct.TERMINAL, FileAct.DEFAULT_APP, FileAct.EXPAND_BELOW, FileAct.RELOAD,
      FileAct.CHANGES, FileAct.HISTORY, FileAct.RENAME, FileAct.CUT, FileAct.COPY, FileAct.PASTE, FileAct.TRASH, FileAct.ROLL_BACK, FileAct.REMOVE_PROJECT,
      FileAct.COMMIT, FileAct.GIT_ADD, FileAct.GIT_IGNORE, FileAct.COMPARE_BRANCH,
    )

    /** Expand all opens this many rows at most. */
    const val EXPAND_ALL_ROWS = 5_000

    /** How long the line under the tree keeps what was just said. */
    const val SAID_MS = 8_000

    /** How long a line with `Undo` stays. */
    const val UNDO_SHOWN_MS = 60_000

    /** How often the folders are listed while an agent or a command of j3 works in them, whatever it says. */
    const val SLOW_LOOK_MS = 30_000L

    /** How often the files that the thread touched are read at most. */
    const val TOUCHED_EVERY_MS = 2_000L
  }
}
