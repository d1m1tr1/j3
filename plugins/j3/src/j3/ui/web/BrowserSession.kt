package j3.ui.web

import com.intellij.openapi.application.EDT
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.Disposer
import j3.browser.WebCommand
import j3.browser.WebEngine
import j3.browser.WebEvents
import j3.browser.WebPage
import j3.browser.WebReply
import j3.ui.chat.ThreadVirtualFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.swing.JComponent
import javax.swing.JLabel

private val engines = ExtensionPointName.create<WebEngine>("j3.webEngine")

internal fun browserEnabled(): Boolean = com.intellij.openapi.util.SystemInfoRt.isMac &&
  com.intellij.openapi.application.ApplicationManager.getApplication() != null && engines.hasAnyExtensions()

private fun webAddress(url: String) = url.length <= 8192 && browserUrl(url) != null

/** One version per change of control. A queued action must keep its original version. */
internal class BrowserAccess(private val owner: String) {
  @Volatile var version = 0L
    private set
  @Volatile private var paused = false
  @Volatile private var closed = false

  fun allows(thread: String, stamp: Long) = thread == owner && !closed && !paused && stamp == version
  fun takeOver() {
    paused = true
    version++
  }
  fun resume() {
    version++
    paused = false
  }
  fun close() {
    closed = true
    version++
  }
}

private val tabs = ConcurrentHashMap<String, LiveTab>()

internal fun createBrowserView(project: Project, threadId: String, tabId: String, address: String, agentCreated: Boolean): BrowserView {
  val engine = engines.extensionList.firstOrNull()
  val tab = LiveTab(project, threadId, tabId, agentCreated, engine)
  tab.start(address)
  return tab
}

private class LiveTab(
  val project: Project, val owner: String, val id: String, val agentCreated: Boolean, val engine: WebEngine?,
) : BrowserView, WebEvents {
  override val state = MutableStateFlow(BrowserState())
  private var page: WebPage? = null
  private val access = BrowserAccess(owner)
  private val serial = Mutex()
  @Volatile private var document = 0L
  @Volatile private var closed = false
  override val component: JComponent get() = page?.component ?: JLabel(state.value.notice ?: "Browser unavailable", JLabel.CENTER)

  fun start(address: String) {
    page = engine?.open(owner, agentCreated, this)
    if (page == null) {
      state.update { it.copy(unavailable = true) }
      return
    }
    check(tabs.putIfAbsent(id, this) == null)
    if (address.isNotBlank()) navigate(address)
  }

  override fun state(address: String, title: String, loading: Boolean, back: Boolean, forward: Boolean, document: Long) {
    if (closed) return
    this.document = document
    state.update {
      if (it.unavailable && !loading) it.copy(back = back, forward = forward)
      else it.copy(address = address, title = title, loading = loading, back = back, forward = forward, unavailable = false)
    }
  }

  override fun loadFailed(url: String) {
    if (!closed && webAddress(url)) state.update { it.copy(address = url, loading = false, unavailable = true) }
  }

  override fun popup(url: String) {
    if (!closed && !project.isDisposed && webAddress(url)) openBrowserTab(project, owner, url, agentCreated)
  }

  override fun blocked(reason: String) {
    if (!closed) state.update { it.copy(notice = reason) }
  }

  override fun download(address: String, name: String, answer: (Boolean) -> Unit) {
    val before = document
    answer(!closed && webAddress(address) && confirmBrowserDownload(project, address, name) && !closed && document == before)
  }

  override fun permission(address: String, permission: String, answer: (Boolean) -> Unit) {
    val before = document
    answer(!closed && webAddress(address) && confirmBrowserPermission(project, address, permission) && !closed && document == before)
  }

  override fun navigate(url: String) {
    if (webAddress(url)) page?.navigate(url) else blocked("Enter a valid HTTP or HTTPS address.")
  }
  override fun back() { page?.back() }
  override fun forward() { page?.forward() }
  override fun reload() {
    val current = state.value
    if (current.unavailable && webAddress(current.address)) navigate(current.address) else page?.reload()
  }
  override fun stop() { page?.stop() }
  override fun find(text: String, forward: Boolean) { page?.find(text, forward) }
  override fun zoom(delta: Int) { page?.zoom(delta) }
  override fun developerTools() { page?.developerTools() }
  override fun takeOver() {
    access.takeOver()
    state.update { it.copy(control = BrowserControl.USER) }
  }
  override fun resume() {
    access.resume()
    state.update { it.copy(control = BrowserControl.NONE) }
  }

  fun available(thread: String): Boolean = access.allows(thread, access.version) &&
    tabs[id] === this && !project.isDisposed

  suspend fun firstVisit(thread: String, url: String, valid: () -> Boolean): WebReply {
    val stamp = access.version
    val target = page ?: return refused()
    fun allowed() = access.allows(thread, stamp) && available(thread) && valid()
    if (!allowed()) return refused()
    state.update { it.copy(control = BrowserControl.AGENT) }
    return serial.withLock {
      if (target.startAgentVisit(url, ::allowed) && allowed()) WebReply(id) else refused()
    }
  }

  suspend fun act(thread: String, command: WebCommand, valid: () -> Boolean): WebReply {
    val stamp = access.version
    val revision = document
    fun allowed() = access.allows(thread, stamp) && available(thread) && valid()
    return serial.withLock {
      if (!allowed() || revision != document) return@withLock refused()
      val target = withContext(Dispatchers.EDT) {
        if (!allowed()) return@withContext null
        state.update { it.copy(control = BrowserControl.AGENT) }
        page
      } ?: return@withLock refused()
      val result = target.perform(command, revision, ::allowed)
      if (allowed() && (command !is WebCommand.Read && command !is WebCommand.Screenshot || revision == document)) result else refused()
    }
  }

  override fun dispose() {
    closed = true
    access.close()
    tabs.remove(id, this)
    page?.let { Disposer.dispose(it) }
    page = null
    if (tabs.values.none { it.owner == owner }) engine?.closeThread(owner)
  }
}

private fun refused() = WebReply("This browser tab is no longer available to the agent.", error = true)

internal suspend fun browserCall(thread: String, operation: String, tabId: String?, command: WebCommand?, valid: () -> Boolean): WebReply {
  if (!valid() || !browserEnabled()) return refused()
  if (operation == "list") {
    val visible = tabs.values.filter { it.available(thread) }
    val lines = visible.map { it.id + " " + it.state.value.title.take(140).replace('\n', ' ') }
    if (!valid() || visible.any { !it.available(thread) }) return refused()
    return WebReply(lines.joinToString("\n").ifEmpty { "No browser tabs." })
  }
  if (command is WebCommand.Navigate && !webAddress(command.url)) return WebReply("Invalid web address.", error = true)
  if (operation == "open" && command is WebCommand.Navigate) return withContext(Dispatchers.EDT) {
    val project = ProjectManager.getInstance().openProjects.firstOrNull { project ->
      !project.isDisposed && FileEditorManager.getInstance(project).openFiles.any { it is ThreadVirtualFile && it.threadId == thread }
    } ?: tabs.values.firstOrNull { it.available(thread) }?.project ?: return@withContext WebReply("Open this thread in j3 first.", error = true)
    if (!valid()) return@withContext refused()
    val file = openBrowserTab(project, thread, "", true) ?: return@withContext refused()
    tabs[file.tabId]?.firstVisit(thread, command.url, valid) ?: refused()
  }
  val tab = tabId?.let { tabs[it] }?.takeIf { it.available(thread) } ?: return refused()
  return tab.act(thread, command ?: return refused(), valid)
}
