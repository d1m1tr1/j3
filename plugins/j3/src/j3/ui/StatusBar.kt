package j3.ui

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.CustomStatusBarWidget
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.openapi.wm.impl.status.IdeStatusBarImpl
import com.intellij.openapi.wm.impl.status.widget.StatusBarWidgetSettings
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import j3.ui.chat.ThreadVirtualFile
import j3.ui.panel.ThreadPanelController
import j3.ui.panel.ThreadPanelState
import j3.workspace.J3Workspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.awt.Cursor
import java.awt.FlowLayout
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * The bottom bar of the j3 window, as the boards draw it. At the left, where the user is. At the right, how many
 * threads need the user, how many work, and how full the context of the thread in front is; the agents' limits
 * follow in a widget of their own.
 */
internal class J3StatusWidgetFactory : StatusBarWidgetFactory {
  override fun getId(): String = ID
  override fun getDisplayName(): String = "Threads and Context"
  override fun isAvailable(project: Project): Boolean = J3Workspace.isWorkspace(project)
  override fun createWidget(project: Project, scope: CoroutineScope): StatusBarWidget = J3StatusWidget(project, scope)
  override fun canBeEnabledOn(statusBar: StatusBar): Boolean = true

  companion object {
    const val ID = "j3.Status"

    /** The words at the left of the bar, for the dev command that checks them. */
    fun describe(project: Project): String? = project.getUserData(SHOWN)
  }
}

private val SHOWN = com.intellij.openapi.util.Key.create<String>("j3.status.shown")

/** How often, and how far apart, the bar asks again for the commit of a Git log diff that is still being read: for half a minute. */
private const val LOG_DIFF_LOOKS = 60
private const val LOG_DIFF_LOOK_MS = 500L

/** What is in front, from the tab in front and what the windows know about their thread. Reads only what is kept in memory. */
internal fun frontOf(file: VirtualFile?, state: ThreadPanelState?, owner: j3.ui.files.Owner? = null, /** What the tab of a page that is no file is called in j3's words, when it has such words. */ tabTitle: String? = null): Front? = when {
  file == null -> null
  // The windows follow the tab by a moment: nothing of the thread before is said for this one.
  file is ThreadVirtualFile -> state?.takeIf { it.threadId == file.threadId }?.let { Front.Thread(it.project, it.title, it.turns, it.planning) }
  // A file says the project and the folder of whom its tab belongs to, not of whatever thread came to the front later.
  file.isInLocalFileSystem && owner != null && owner.threadId != state?.threadId ->
    Front.File(owner.project.trimEnd('/').substringAfterLast('/').ifEmpty { owner.project }, owner.folder, file.path, type = typeOf(file))
  file.isInLocalFileSystem -> Front.File(state?.project, state?.folder, file.path, type = typeOf(file))
  // The diff tab of a thread: the file it shows, under the thread's project. Nothing of another thread is said for it.
  file is j3.ui.diff.DiffTabFile -> state?.takeIf { it.threadId == file.threadId }?.let { thread ->
    file.shownPath?.let { Front.File(thread.project, thread.folder, thread.folder.trimEnd('/') + "/" + it) }
  }
  // A diff, or another page that is no file on disk: its name, under the project of the thread it came from.
  state != null -> Front.File(state.project, state.folder, state.folder.trimEnd('/') + "/" + pageName(file.name, tabTitle))
  else -> Front.File(null, null, "/" + pageName(file.name, tabTitle))
}

/** The name of a page that is no file, as the bar says it: the [title] of its tab when j3 has words for it, one part of the path whatever it holds. */
internal fun pageName(name: String, title: String?): String = (title?.takeIf { it.isNotBlank() } ?: name).replace('/', '∕')

/**
 * The kind of [file], from its name alone. The file's own type is not asked: for a name that says nothing the
 * platform reads the file to find it out, and this runs on the UI thread.
 */
private fun typeOf(file: VirtualFile): String? {
  // The platform knows Markdown only as text here; the tab of such a file is j3's own, and the bar names it.
  if (j3.ui.files.isMarkdown(file.name)) return "Markdown"
  val type = com.intellij.openapi.fileTypes.FileTypeManager.getInstance().getFileTypeByFileName(file.name)
  return typeWord(type.displayName, known = type !is com.intellij.openapi.fileTypes.UnknownFileType)
}

/**
 * True when the bar keeps [own] for a place of it. The parent of [own] does not say this: the bar takes a component
 * out of the window while its place is hidden, and puts it back when the place is shown again.
 */
internal fun holdsPlace(inPlace: JComponent?, own: JComponent): Boolean = inPlace === own

private class J3StatusWidget(private val project: Project, private val scope: CoroutineScope) : CustomStatusBarWidget {
  private val crumbs = JBLabel().apply {
    foreground = J3Colors.dim
    font = JBUI.Fonts.label(12f)
    border = JBUI.Borders.emptyLeft(6)
  }
  private val needsYou = part().apply {
    foreground = J3Colors.amber
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    toolTipText = "Open the first thread that needs you"
    addMouseListener(object : MouseAdapter() {
      override fun mousePressed(e: MouseEvent) {
        val controller = project.service<ThreadsController>()
        controller.state.value.needsYouId?.let(controller.actions.open)
      }
    })
  }
  private val working = part()
  private val context = part()
  private val fileType = part()

  /** `read-only` for a file that is only read. Words, not a button. */
  private val readOnly = part()

  /** `12–20 → Fix paste`: the lines selected in the tab in front and the thread whose next message they go with. */
  private val selection = part().apply {
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    addMouseListener(object : MouseAdapter() {
      override fun mouseClicked(e: MouseEvent) {
        // The tab of the thread the lines go to.
        selectionThread?.let { project.service<ThreadsController>().actions.open(it) }
      }
    })
  }

  /** The thread the selection of the tab in front goes to; null while the bar says none. On the UI thread. */
  private var selectionThread: String? = null
  private val panel = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(14), 0)).apply {
    isOpaque = false
    add(selection)
    add(fileType)
    add(readOnly)
    add(needsYou)
    add(working)
    add(context)
  }
  private val front = MutableStateFlow<VirtualFile?>(null)

  /** The index line after the words about where the user is (board `IndexStatus`): empty when there is nothing to say. */
  private val indexSlot = JPanel(java.awt.BorderLayout()).apply { isOpaque = false }

  /** What stands at the left of the bar: where the user is, and what is being read of the code there. */
  private val left = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(14), 0)).apply {
    isOpaque = false
    add(crumbs)
    add(indexSlot)
  }
  private val index = j3.nav.IndexLine(project, crumbs, indexSlot)

  private fun part() = JBLabel().apply {
    foreground = J3Colors.dim
    font = JBUI.Fonts.label(12f)
    isVisible = false
  }

  override fun ID(): String = J3StatusWidgetFactory.ID
  override fun getComponent(): JComponent = panel

  // The widget's own work ends when the widget is taken out of the bar, not only with the project.
  private val own = CoroutineScope(scope.coroutineContext + kotlinx.coroutines.SupervisorJob(scope.coroutineContext[kotlinx.coroutines.Job]))
  @Volatile
  private var bar: StatusBar? = null

  @Volatile
  private var disposed = false

  override fun install(statusBar: StatusBar) {
    // Taken out of the bar before it was put in: the platform does both from different places.
    if (disposed) return
    bar = statusBar
    val ui = Dispatchers.EDT + ModalityState.any().asContextElement()
    project.messageBus.connect(own).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun selectionChanged(event: FileEditorManagerEvent) {
        front.value = event.newFile
      }
    })
    // When the application ends, what [dispose] hands to the UI thread is not done any more. The closing of the
    // project is said on the UI thread before that: the place is given back there.
    com.intellij.openapi.application.ApplicationManager.getApplication().messageBus.connect(own)
      .subscribe(com.intellij.openapi.project.ProjectCloseListener.TOPIC, object : com.intellij.openapi.project.ProjectCloseListener {
        override fun projectClosing(project: Project) {
          if (project !== this@J3StatusWidget.project) return
          disposed = true
          val application = com.intellij.openapi.application.ApplicationManager.getApplication()
          onUi(application.isDispatchThread, later = { step -> application.invokeLater(step, ModalityState.any()) }) { giveBack(statusBar) }
        }
      })
    // The place is taken again when the platform puts its own path there, which it does when the window's settings change.
    left.addHierarchyListener { event ->
      if (!disposed && event.changeFlags and java.awt.event.HierarchyEvent.PARENT_CHANGED.toLong() != 0L && left.parent == null) {
        own.launch(ui) { if (!disposed && left.parent == null) claimLeft(statusBar) }
      }
    }
    // The index line follows the reading of the root of the file in front.
    index.start(own, ui) { front.value }
    own.launch(Dispatchers.IO) {
      // Off the UI thread: the first one to ask for these makes them, and they read the threads when they are made.
      val panels = project.service<ThreadPanelController>()
      val threads = project.service<ThreadsController>()
      kotlinx.coroutines.withContext(ui) {
        claimLeft(statusBar)
        front.value = FileEditorManager.getInstance(project).selectedFiles.firstOrNull()
        val unlocked = j3.ui.files.UnlockedFiles.of(project).unlocked.flow
        // The window follows what is selected in its files from here on.
        j3.ui.files.LiveSelectionWatcher.of(project).start()
        combine(front, panels.state, threads.state, unlocked, j3.ui.files.LiveSelections.shared.changes) { file, thread, all, _, _ -> Triple(file, thread, all) }.collect { (file, thread, all) -> show(file, thread, all) }
      }
    }
  }

  override fun dispose() {
    disposed = true
    // At once, on whatever thread this is: the bar's scope can end on a worker.
    own.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    val statusBar = bar
    bar = null
    // The bar is Swing's: looked at and changed on the UI thread only, and not through the scope that has just ended.
    val application = com.intellij.openapi.application.ApplicationManager.getApplication()
    onUi(application.isDispatchThread, later = { step -> application.invokeLater(step, ModalityState.any()) }) { giveBack(statusBar) }
  }

  /** Gives the place at the left back to the bar, if the bar keeps these words for it. On the UI thread. */
  private fun giveBack(statusBar: StatusBar?) {
    val impl = statusBar as? IdeStatusBarImpl ?: return
    if (holdsPlace(impl.getWidgetComponent(IdeStatusBarImpl.NAVBAR_WIDGET_KEY), left)) impl.setCentralWidget(IdeStatusBarImpl.NAVBAR_WIDGET_KEY, null)
  }

  /**
   * Puts the words about where the user is at the left of the bar. The bar has one place there, which it shows only
   * while the platform's path of the file in front is set to be at the bottom: j3 sets that, and takes the place.
   */
  private fun claimLeft(statusBar: StatusBar) {
    // Not after the place was given back: the first taking is handed to the UI thread, and can come late.
    if (disposed) return
    (statusBar as? IdeStatusBarImpl)?.setCentralWidget(IdeStatusBarImpl.NAVBAR_WIDGET_KEY, left)
  }

  /** The diff of the Git log that was last said, and how: so that it is asked again only when its words are new. On the UI thread. */
  private var lastLogDiff: Pair<VirtualFile, String>? = null
  private var logDiffLook: kotlinx.coroutines.Job? = null
  private var lastThread: ThreadPanelState? = null
  private var lastThreads: ThreadsPanelState? = null

  private fun show(file: VirtualFile?, thread: ThreadPanelState?, threads: ThreadsPanelState) {
    val local = file != null && file.isInLocalFileSystem && !file.isDirectory
    // What the bar was last told of the threads: a look that comes later by itself says these, not what it was started with.
    lastThread = thread
    lastThreads = threads
    // A diff the Git log opened is said as its tab says it. Its commit is known only when the diff was read: asked
    // again until then, for the tab and the words that were said, by one asker at a time.
    val logDiff = file?.takeIf { !local }?.let { j3.ui.diff.logDiffTitleOf(project, it) }
    if (file != null && logDiff != null && lastLogDiff != (file to logDiff)) {
      lastLogDiff = file to logDiff
      logDiffLook?.cancel()
      logDiffLook = own.launch(Dispatchers.EDT + ModalityState.any().asContextElement()) {
        repeat(LOG_DIFF_LOOKS) {
          kotlinx.coroutines.delay(LOG_DIFF_LOOK_MS)
          if (disposed) return@launch
          // Another tab came to the front: when this one comes back it is asked about anew.
          if (this@J3StatusWidget.front.value !== file) {
            if (lastLogDiff?.first === file) lastLogDiff = null
            return@launch
          }
          if (j3.ui.diff.logDiffTitleOf(project, file) != logDiff) {
            lastThreads?.let { show(file, lastThread, it) }
            return@launch
          }
        }
      }
    }
    val front = frontOf(file, thread, file?.takeIf { local }?.let { j3.ui.files.ownerNow(it) }, logDiff)
    // The notes of a thread lie in j3's own folders: the bar says whose they are, not where j3 keeps them.
    val notesOf = file?.takeIf { local }?.let { opened -> runCatching { j3.ui.files.notesThread(opened.path, j3.J3Paths.threads().toString()) }.getOrNull() }
    val where = if (notesOf != null) breadcrumbText(listOfNotNull(j3.sessions.ThreadSessions.getInstance().store.get(notesOf)?.title, "Notes")) else breadcrumbText(breadcrumb(front))
    // After it, for the thread in front, what it does at this moment, in the words of its row in the list.
    val does = doingShown((file as? ThreadVirtualFile)?.threadId, threads.doing)
    crumbs.text = if (does.isEmpty()) where
                  else "<html>${com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(where)}&nbsp;&nbsp;&nbsp;&nbsp;${com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(does)}</html>"
    set(fileType, fileTypeText(front))
    index.show(file?.takeIf { local })
    val lines = j3.ui.files.selectionOfTab(file)
    selectionThread = lines?.threadId
    selection.toolTipText = lines?.tip
    // The lines in the colour of text, where they go in the colour of the bar.
    set(selection, lines?.let { "<html><span style='color:${com.intellij.ui.ColorUtil.toHtmlColor(com.intellij.ui.JBColor(J3Palette.text.light, J3Palette.text.dark))}'>${it.lines}</span> ${com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(it.where)}</html>" }.orEmpty())
    set(readOnly, j3.ui.files.readOnlyText(local, file, j3.ui.files.UnlockedFiles.of(project).unlocked.files()))
    set(needsYou, needsYouText(threads.needsYouCount))
    set(working, workingText(threads.workingCount))
    set(context, contextText(contextShown((file as? ThreadVirtualFile)?.threadId, thread)))
    project.putUserData(SHOWN, "where='$where' does='${doingWord(does)}' right=${listOf(selection, fileType, readOnly, needsYou, working, context).filter { it.isVisible }.map { com.intellij.openapi.util.text.StringUtil.removeHtmlTags(it.text) }}")
    panel.revalidate()
    panel.repaint()
  }

  private fun set(label: JBLabel, text: String) {
    label.text = text
    label.isVisible = text.isNotEmpty()
  }
}

/**
 * Turns off the platform's widgets that the boards do not draw. Done before the window and its bar are built, so the
 * bar is built without them. What a user turns on again later in the bar's own menu is turned off again at the next
 * start: the bar of the j3 window is j3's.
 */
internal fun keepOnlyJ3Widgets() {
  val settings = StatusBarWidgetSettings.getInstance()
  for (factory in StatusBarWidgetFactory.EP_NAME.extensionList) {
    if (!keptWidget(factory.id) && settings.isEnabled(factory)) settings.setEnabled(factory, false)
  }
}
