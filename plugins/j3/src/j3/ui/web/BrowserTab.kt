package j3.ui.web

import com.intellij.diff.util.FileEditorBase
import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.service
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.impl.EditorTabTitleProvider
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.ui.components.JBLabel
import j3.workspace.J3Workspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.nio.file.Path
import java.util.UUID
import kotlin.coroutines.resume
import javax.swing.Icon
import javax.swing.JComponent

private object BrowserFileType : FileType {
  override fun getName() = "J3Browser"
  override fun getDescription() = "j3 browser"
  override fun getDefaultExtension() = ""
  override fun getIcon(): Icon = AllIcons.General.Web
  override fun isBinary() = true
  override fun isReadOnly() = true
}

/** The file name never contains a URL. Moving an editor keeps its identity and its last address. */
internal class BrowserTabFile(
  val threadId: String,
  val agentCreated: Boolean,
  address: String,
  val tabId: String = UUID.randomUUID().toString(),
  val local: LocalHtml? = null,
  /** True while the user controls the tab. A popup of such a tab, and a new editor of this tab, start taken over. */
  @Volatile var takenOver: Boolean = false,
  /** The segment of the thread whose agent this tab is for: the user's Resume gives it to the agent of that moment. */
  @Volatile var segment: Int = 0,
  /** The origin that the user typed or pressed in this tab, while the tab stays there: see [Shown]. */
  @Volatile var offered: String? = null,
  /** True while the tab was opened by the user and has never been shared with an agent (#124). */
  @Volatile var userOnly: Boolean = false,
  /** Optional one-shot callback when the browser engine fails during startup before any page loads (#129). */
  @Volatile var onStartupFailure: (() -> Unit)? = null,
) : LightVirtualFile("browser-$tabId", BrowserFileType, "") {
  /** The title of the page, or its site: what the tab says, and the bottom bar. */
  val captions = MutableStateFlow(browserTitle(local?.file?.fileName?.toString().orEmpty(), address))
  var caption: String by captions::value
  var currentAddress = address
  /** What the tab shows and says; null before its editor is there. */
  @Volatile var seen: TabSeen? = null

  init {
    isWritable = false
    putUserData(FileEditorManagerKeys.FORBID_TAB_SPLIT, true)
    if (local == null) putUserData(FileEditorManagerKeys.FORBID_PREVIEW_TAB, true)
  }
}

internal class BrowserTabTitleProvider : EditorTabTitleProvider {
  override fun getEditorTabTitle(project: Project, file: VirtualFile): String? =
    (file as? BrowserTabFile)?.let { j3.ui.chat.cutTabTitle(it.caption) + "  BETA" }

  override fun getEditorTabTooltipHtml(project: Project, virtualFile: VirtualFile): com.intellij.openapi.util.text.HtmlChunk? =
    (virtualFile as? BrowserTabFile)?.let { browserTabTip(it.seen ?: firstSeen(it), j3.ui.darkTheme()) }
}

/** What a tab says before its editor is there: the platform asks for the tooltip while it opens the tab, and not again until something changes. */
private fun firstSeen(tab: BrowserTabFile): TabSeen {
  val noThread = !hasThread(tab.threadId)
  val thread = if (noThread) null else threadThere(tab.threadId)
  return seenOf(tab, threadMark(thread, tab.threadId, works = false), agentNameOf(thread), tab.takenOver, tab.userOnly, noThread)
}

private fun seenOf(tab: BrowserTabFile, mark: ThreadMark?, agent: String, user: Boolean, userOnly: Boolean = false, noThread: Boolean = !hasThread(tab.threadId)) =
  TabSeen(tab.caption, tab.currentAddress, localPagePath(tab.currentAddress, tab.local != null), mark?.copy(other = false), agent, user, userOnly, noThread)

private fun agentNameOf(thread: j3.threads.J3Thread?): String = thread?.agentId?.let(j3.agents.AgentDefinitions::byId)?.name ?: "Agent"

internal class BrowserEditorProvider : FileEditorProvider, DumbAware {
  override fun accept(project: Project, file: VirtualFile) = file is BrowserTabFile && J3Workspace.isWorkspace(project)
  override fun acceptRequiresReadAction() = false
  override fun createEditor(project: Project, file: VirtualFile): FileEditor = BrowserEditor(project, file as BrowserTabFile)
  override fun getEditorTypeId() = "J3BrowserEditor"
  override fun getPolicy() = FileEditorPolicy.HIDE_OTHER_EDITORS
}

private class BrowserEditor(private val project: Project, private val tab: BrowserTabFile) : FileEditorBase() {
  private val scope = CoroutineScope(Dispatchers.EDT)
  private val noThread = !hasThread(tab.threadId)
  private val view = createBrowserView(project, tab.threadId, tab.tabId, tab.currentAddress, tab.agentCreated, tab.local, tab.takenOver, tab.segment, tab.offered, userOnly = tab.userOnly, onStartupFailure = tab.onStartupFailure) {
    tab.takenOver = it.takenOver
    tab.segment = it.segment
    tab.offered = it.offered
    tab.userOnly = it.userOnly
  }
  /** The agent that the thread has now: the user can change it while the tab is open. */
  private fun agentName(): String = if (noThread) "Agent" else agentNameOf(j3.sessions.ThreadSessions.getInstance().store.get(tab.threadId))
  /** The file at [path], as the address says it, in the Files window. */
  private fun showInFiles(path: String) {
    val file = tab.local?.fileAt(path)?.toString() ?: return
    val window = com.intellij.openapi.wm.ToolWindowManager.getInstance(project).getToolWindow(j3.ui.windows.J3Window.FILES.id) ?: return
    window.activate {
      if (!project.isDisposed && !window.isDisposed) (window.contentManager.selectedContent?.component as? j3.ui.right.FilesTab)?.locate(file)
    }
  }
  private val panel = BrowserPanel(view, tab.agentCreated || tab.local != null, scope, project, ::agentName, ::showInFiles, ofFile = tab.local != null,
                                   messages = if (noThread) null else pageToMessage(project, tab.threadId), openThread = ::openThread, noThread = noThread)
  private fun openThread() {
    if (!noThread && !project.isDisposed) project.service<j3.ui.ThreadsController>().actions.open(tab.threadId)
  }

  private fun markOf(selected: String?, state: BrowserState): ThreadMark? =
    if (noThread) null else threadThere(tab.threadId).let { threadMark(it, selected, worksHere(state.control, state.actedIn, it)) }

  /** Draws the tab again when something that it shows or says is another one, and only then: a page tells of much more. */
  private fun showTab(mark: ThreadMark? = tab.seen?.mark) {
    val state = view.state.value
    val next = seenOf(tab, mark, agentName(), state.control == BrowserControl.USER, state.userOnly, noThread)
    if (next == tab.seen) return
    tab.seen = next
    FileEditorManager.getInstance(project).updateFilePresentation(tab)
    nameTab()
  }

  /** The platform names a tab for the screen reader by its title alone. */
  private fun nameTab() {
    val seen = tab.seen ?: return
    for (window in com.intellij.openapi.fileEditor.ex.FileEditorManagerEx.getInstanceEx(project).windows) {
      val tabs = window.tabbedPane.tabs as? com.intellij.ui.tabs.impl.JBTabsImpl ?: continue
      for (info in tabs.tabs) if (info.`object` === tab) tabs.getTabLabel(info)?.accessibleContext?.accessibleName = tabSaid(seen.title, seen.mark, noThread)
    }
  }

  /** The tab is in the row by now, also after it moved to another split. */
  override fun selectNotify() {
    super.selectNotify()
    nameTab()
  }

  init {
    val threads = project.service<j3.ui.panel.ThreadPanelController>()
    markOf(threads.selectedThreadId(), view.state.value).let {
      panel.showThread(it)
      tab.seen = null
      showTab(it)
    }
    scope.launch {
      // The store tells of each word of a reply: only what the mark is made of goes on.
      combine(view.state, j3.sessions.ThreadSessions.getInstance().store.revision, threads.selection) { state, _, selected ->
        val threadNow = if (noThread) null else threadThere(tab.threadId)
        val turnDone = threadNow != null && threadNow.state != j3.threads.ThreadState.WORKING && threadNow.state != j3.threads.ThreadState.WAITING
        val clearTurn = if (turnDone && state.pageSize?.byAgent == true) (state.pageSize.turnStartedAt ?: -1L) else null
        Triple(markOf(selected, state), agentName(), clearTurn)
      }
        .distinctUntilChanged().flowOn(Dispatchers.Default).collect { (mark, _, clearTurn) ->
          if (project.isDisposed || isDisposed) return@collect
          if (clearTurn != null) {
            val threadNow = if (noThread) null else threadThere(tab.threadId)
            val stillDone = threadNow != null && threadNow.state != j3.threads.ThreadState.WORKING && threadNow.state != j3.threads.ThreadState.WAITING
            if (stillDone) view.clearAgentPageSize(clearTurn.takeIf { it >= 0L })
          }
          panel.showThread(mark)
          showTab(mark)
        }
    }
    if (!tab.agentCreated && tab.local == null) scope.launch {
      val sessions = j3.sessions.ThreadSessions.getInstance()
      val scans = PreviewServers.get().found
      val retry = PreviewRetry(tab.threadId, tab.agentCreated)
      combine(view.state, scans) { state, scan -> state to scan }.collect { (state, scan) ->
        if (isDisposed || project.isDisposed || state != view.state.value || scan != scans.value) return@collect
        val reload = retry.observe(state, scan) { server ->
          sessions.store.get(tab.threadId) != null && browserEnabled() &&
          PreviewRoots.processes.values.any { it.threadId == tab.threadId && it.agent == server.agent } &&
          (!server.agent || sessions.hasPreviewWork(tab.threadId))
        }
        panel.showRetry(retry.waiting)
        if (reload && panel.canRetry()) view.reload()
      }
    }
    scope.launch {
      view.state.collect { state ->
        if (project.isDisposed || isDisposed) return@collect
        browserUrl(state.address)?.let { tab.currentAddress = it }
        val title = tabTitle(state.title, tab.currentAddress, tab.local)
        tab.caption = title
        showTab()
        panel.showState(wanted(state, tab.currentAddress))
      }
    }
  }

  override fun getComponent(): JComponent = panel
  override fun getPreferredFocusedComponent(): JComponent = panel.focusTarget()
  override fun getName() = "Browser"
  override fun getFile(): VirtualFile = tab
  override fun isValid() = tab.isValid
  override fun dispose() {
    scope.cancel()
    Disposer.dispose(view)
    super.dispose()
  }
}

/** The title of a tab: that of its page, or its site; for a page of [local] the name of its file, and never its private host. */
internal fun tabTitle(title: String, address: String, local: LocalHtml?): String {
  val file = local?.takeIf { title.isBlank() }?.fileAt(browserUrl(address)?.let { java.net.URI(it).path }.orEmpty().removePrefix("/"))
  return browserTitle(file?.fileName?.toString() ?: title, address)
}

/**
 * Every press creates a separate tab. Only the user can search from its address field. [offered]: the user
 * typed [address] or pressed something that offers it; a popup of a page is not theirs.
 */
internal fun openBrowserTab(
  project: Project, threadId: String, address: String = "", agentCreated: Boolean = false, takenOver: Boolean = false,
  segment: Int = threadSegment(threadId), offered: Boolean = false, userOnly: Boolean = false,
  onStartupFailure: (() -> Unit)? = null,
): BrowserTabFile? {
  ApplicationManager.getApplication().assertIsDispatchThread()
  if (project.isDisposed || !J3Workspace.isWorkspace(project) || !browserEnabled()) return null
  val url = if (address.isEmpty()) "" else browserUrl(address) ?: return null
  val locked = takenOver || !hasThread(threadId)
  val file = BrowserTabFile(
    threadId, agentCreated, url, takenOver = locked, segment = segment,
    offered = if (offered) browserOrigin(url) else null, userOnly = locked && (userOnly || !hasThread(threadId)),
    onStartupFailure = onStartupFailure,
  )
  val editors = FileEditorManager.getInstance(project).openFile(file, true)
  return file.takeIf { editors.any { it is BrowserEditor } }
}

private fun plainPrompt(value: String) = browserTitle(value, "")

internal fun confirmBrowserDownload(project: Project, address: String, name: String): Boolean {
  val origin = browserSite(address) ?: return false
  if (project.isDisposed || name.isBlank()) return false
  val file = plainPrompt(name.substringAfterLast('/').substringAfterLast('\\'))
  return Messages.showYesNoDialog(project, "Download “$file” from $origin?", "Download File", "Download", "Cancel", null) == Messages.YES
}

/** Where a download goes: the user is asked [whether], then [where], each only while the page is still [there]. Null saves nothing. */
internal fun placeOfDownload(there: () -> Boolean, whether: () -> Boolean, where: () -> Path?): Path? =
  if (there() && whether() && there()) where()?.takeIf { there() } else null

/** The panel of the system in which the user picks the folder and the name of a download. */
internal fun chooseDownloadPlace(project: Project, name: String): Path? =
  if (project.isDisposed) null
  else FileChooserFactory.getInstance().createSaveFileDialog(FileSaverDescriptor(browserWord("download.title"), ""), project)
    .save(downloadsFolder(Path.of(System.getProperty("user.home")), com.intellij.openapi.util.SystemInfoRt.isMac), name)?.file?.toPath()

/** Where that panel opens. A Mac goes to the folder of the last time by itself; elsewhere it would be the top of the drive, where nobody may write. */
internal fun downloadsFolder(home: Path, mac: Boolean): Path? =
  if (mac) null else home.resolve("Downloads").takeIf(java.nio.file.Files::isDirectory) ?: home

internal fun confirmBrowserPermission(project: Project, address: String, permission: String): Boolean {
  val origin = browserSite(address) ?: return false
  if (project.isDisposed || permission.isBlank()) return false
  val request = plainPrompt(permission)
  return Messages.showYesNoDialog(project, "Allow $origin to use $request?", "Page Permission", "Allow Once", "Deny", null) == Messages.YES
}

private class AgentSiteDialog(project: Project, private val text: String) : DialogWrapper(project, false) {
  init {
    title = "Browser Access"
    setOKButtonText("Allow")
    setCancelButtonText("Deny")
    init()
  }

  override fun createCenterPanel(): JComponent = JBLabel(text)
}

/**
 * The wording of the ask before an agent acts on [origin]. It names the thread and the whole origin, and a private
 * address gets its reason. The words never repeat page text.
 */
internal fun agentAccessText(origin: String, private: Boolean, thread: String): String? {
  val site = browserOrigin(origin) ?: return null
  fun escaped(text: String) = com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(j3.threads.plainLine(text))
  val reason = if (private) "This address is on your computer or local network."
               else "The agent can open pages, click, type and press keys there."
  val name = escaped(thread.take(200)).ifBlank { "this thread" }
  return "<html><body style='width: 360px'>Allow the agent in <b>$name</b> to use <b>${escaped(site)}</b>?<br>$reason</body></html>"
}

/** Call on the event thread. A cancel of the caller closes the dialog, and the answer is then no. */
internal suspend fun confirmAgentAccess(project: Project, origin: String, private: Boolean, thread: String): Boolean {
  val text = agentAccessText(origin, private, thread) ?: return false
  if (project.isDisposed) return false
  val application = ApplicationManager.getApplication()
  return suspendCancellableCoroutine { result ->
    val dialog = AgentSiteDialog(project, text)
    result.invokeOnCancellation {
      application.invokeLater({ dialog.close(DialogWrapper.CANCEL_EXIT_CODE) }, ModalityState.any())
    }
    application.invokeLater({
      val answer = result.isActive && !project.isDisposed && dialog.showAndGet()
      if (!dialog.isDisposed) dialog.close(DialogWrapper.CANCEL_EXIT_CODE)
      if (result.isActive) result.resume(answer)
    }, ModalityState.any())
  }
}
