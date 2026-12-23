package j3.ui.web

import com.intellij.diff.util.FileEditorBase
import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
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
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.ui.components.JBLabel
import j3.workspace.J3Workspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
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
) : LightVirtualFile("browser-$tabId", BrowserFileType, "") {
  @Volatile var caption = browserTitle(local?.file?.fileName?.toString().orEmpty(), address)
  var currentAddress = address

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
    (virtualFile as? BrowserTabFile)?.let { com.intellij.openapi.util.text.HtmlChunk.text(it.caption) }
}

internal class BrowserEditorProvider : FileEditorProvider, DumbAware {
  override fun accept(project: Project, file: VirtualFile) = file is BrowserTabFile && SystemInfo.isMac && J3Workspace.isWorkspace(project)
  override fun acceptRequiresReadAction() = false
  override fun createEditor(project: Project, file: VirtualFile): FileEditor = BrowserEditor(project, file as BrowserTabFile)
  override fun getEditorTypeId() = "J3BrowserEditor"
  override fun getPolicy() = FileEditorPolicy.HIDE_OTHER_EDITORS
}

private class BrowserEditor(private val project: Project, private val tab: BrowserTabFile) : FileEditorBase() {
  private val scope = CoroutineScope(Dispatchers.EDT)
  private val view = createBrowserView(project, tab.threadId, tab.tabId, tab.currentAddress, tab.agentCreated, tab.local, tab.takenOver, tab.segment, tab.offered) {
    tab.takenOver = it.takenOver
    tab.segment = it.segment
    tab.offered = it.offered
  }
  /** The agent that the thread has now: the user can change it while the tab is open. */
  private fun agentName(): String =
    j3.sessions.ThreadSessions.getInstance().store.get(tab.threadId)?.agentId?.let(j3.agents.AgentDefinitions::byId)?.name ?: "Agent"
  /** The file at [path], as the address says it, in the Files window. */
  private fun showInFiles(path: String) {
    val file = tab.local?.fileAt(path)?.toString() ?: return
    val window = com.intellij.openapi.wm.ToolWindowManager.getInstance(project).getToolWindow(j3.ui.windows.J3Window.FILES.id) ?: return
    window.activate {
      if (!project.isDisposed && !window.isDisposed) (window.contentManager.selectedContent?.component as? j3.ui.right.FilesTab)?.locate(file)
    }
  }
  private val panel = BrowserPanel(view, tab.agentCreated || tab.local != null, scope, project, ::agentName, ::showInFiles, ofFile = tab.local != null,
                                   messages = pageToMessage(project, tab.threadId))

  init {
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
        if (tab.caption != title) {
          tab.caption = title
          FileEditorManager.getInstance(project).updateFilePresentation(tab)
        }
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
  segment: Int = threadSegment(threadId), offered: Boolean = false,
): BrowserTabFile? {
  ApplicationManager.getApplication().assertIsDispatchThread()
  if (!SystemInfo.isMac || project.isDisposed || !J3Workspace.isWorkspace(project) || !browserEnabled()) return null
  val url = if (address.isEmpty()) "" else browserUrl(address) ?: return null
  val file = BrowserTabFile(threadId, agentCreated, url, takenOver = takenOver, segment = segment, offered = if (offered) browserOrigin(url) else null)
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
