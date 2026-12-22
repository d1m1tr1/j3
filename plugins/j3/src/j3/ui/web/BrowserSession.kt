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
import j3.talk.BrowserGate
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

internal fun htmlBrowserEnabled(): Boolean = browserEnabled() && engines.extensionList.firstOrNull()?.supportsLocalHtml == true

private fun webAddress(url: String) = url.length <= 8192 && browserUrl(url) != null

/** One version per change of control. A queued action must keep its original version. */
internal class BrowserAccess(
  private val owner: String, takenOver: Boolean = false,
  /** The segment of the thread whose agent the tab was made for, or was given to with Resume. */
  segment: Int = 0, private val segmentNow: () -> Int = { segment },
) {
  @Volatile var segment = segment
    private set
  @Volatile var version = 0L
    private set
  @Volatile private var paused = takenOver
  @Volatile private var closed = false

  fun allows(thread: String, stamp: Long) = thread == owner && !closed && !paused && stamp == version && segment == segmentNow()

  /** What a request of the page that begins now began under: the segment of the tab when an agent drives the page, null when the user does. */
  fun began(agentDrives: Boolean): Int? = if (agentDrives) segment else null
  /** Whether a request that [began] is still answered: one of an agent ends when the thread changes its agent. */
  fun stands(began: Int?): Boolean = began == null || began == segmentNow()

  /** The thread has another agent. Nothing, when the user gave the tab to that one already. */
  @Synchronized fun agentGone() {
    if (segment != segmentNow()) takeOver()
  }

  @Synchronized fun takeOver() {
    paused = true
    version++
  }
  @Synchronized fun resume() {
    segment = segmentNow()
    version++
    paused = false
  }
  @Synchronized fun close() {
    closed = true
    version++
  }
}

/**
 * What a tab shows: the document and its address as the engine gave them, in one value. [agentIn] is the segment whose
 * agent brought the tab to this origin; null when the user did. [actor] is the segment whose agent acted here since the
 * user last went to an address: what it started can arrive at any time.
 */
internal data class Shown(val document: Long = 0, val address: String = "", val agentIn: Int? = null, val actor: Int? = agentIn) {
  fun goesTo(document: Long, address: String): Shown =
    copy(document = document, address = address, agentIn = if (this.address.isNotBlank() && browserOrigin(address) == browserOrigin(this.address)) agentIn else actor)

  /** An agent of the segment [segment] acts in the page. */
  fun actedBy(segment: Int): Shown = copy(actor = segment)

  /** The user goes to [address] by themselves. */
  fun byUser(address: String): Shown = copy(agentIn = if (browserOrigin(address) == browserOrigin(this.address)) null else agentIn, actor = null)

  /** Whether it counts as opened by the user, for the agent of the segment [now]: not when an agent before brought the tab there. */
  fun isUsers(now: Int): Boolean = agentIn == null || agentIn == now
}

/** What the file of a tab keeps, so that the tab opens again as it was. */
internal data class BrowserKept(val takenOver: Boolean, val segment: Int, val agentIn: Int?)

/** Whether a tab opens in the user's hands: it was so before, or it is of an agent that the thread has no more. */
internal fun startsTakenOver(takenOver: Boolean, segment: Int, now: Int): Boolean = takenOver || segment != now

/** Keep observations tied to one document. An action can itself navigate the tab. */
internal fun WebCommand.acceptsDocument(before: Long, after: Long): Boolean = when (this) {
  WebCommand.Read, WebCommand.Diagnostics, WebCommand.Screenshot -> before == after
  is WebCommand.Click, is WebCommand.Type, is WebCommand.Press, is WebCommand.Scroll, is WebCommand.Navigate -> true
}

private val tabs = ConcurrentHashMap<String, LiveTab>()

/** The ids of the tabs that browser_open made. Only live ones count against [AGENT_TABS_PER_THREAD]. A new editor keeps the id. */
private val toolTabs = ConcurrentHashMap.newKeySet<String>()

/** The most tabs that an agent can open with browser_open in one thread. */
internal const val AGENT_TABS_PER_THREAD = 8

/** The most tabs of one thread that a page can add with popups. */
internal const val TABS_PER_THREAD = 16

internal fun agentTabRoom(agentTabs: Int) = agentTabs < AGENT_TABS_PER_THREAD
internal fun popupRoom(threadTabs: Int) = threadTabs < TABS_PER_THREAD

/**
 * A popup needs a page that the user drives: a user tab that the agent does not control, or a tab that the user took
 * over. An agent click is a real gesture in Chromium, so a gesture proves nothing on a page that the agent drives.
 * When the engine reports the gesture, the popup also needs one.
 */
internal fun popupAllowed(agentCreated: Boolean, control: BrowserControl, gesture: Boolean?): Boolean {
  val userDriven = control == BrowserControl.USER || !agentCreated && control == BrowserControl.NONE
  return userDriven && gesture != false
}

/** The segment of [thread] now: one agent's time in it. */
internal fun threadSegment(thread: String): Int = j3.sessions.ThreadSessions.getInstance().store.get(thread)?.segment ?: 0

/**
 * The user changed the agent of [thread]: each open tab of it is the user's until Resume. The pages stay as they are. The
 * control goes at once, from any thread; what the tab shows follows on the event thread.
 */
internal fun browserAgentChanged(thread: String) {
  val of = tabs.values.filter { it.owner == thread }
  for (tab in of) tab.agentGone()
  if (of.isNotEmpty()) com.intellij.openapi.application.ApplicationManager.getApplication()?.invokeLater { for (tab in of) tab.takeOverFromGone() }
}

internal fun createBrowserView(
  project: Project, threadId: String, tabId: String, address: String, agentCreated: Boolean, local: LocalHtml? = null,
  takenOver: Boolean = false, segment: Int = threadSegment(threadId), agentIn: Int? = null, keeps: (BrowserKept) -> Unit = {},
): BrowserView {
  val engine = engines.extensionList.firstOrNull()
  val tab = LiveTab(project, threadId, tabId, agentCreated, engine, local, startsTakenOver(takenOver, segment, threadSegment(threadId)), segment, agentIn, keeps)
  tab.start(address)
  return tab
}

private class LiveTab(
  val project: Project, val owner: String, val id: String, val agentCreated: Boolean, val engine: WebEngine?, private val local: LocalHtml?,
  takenOver: Boolean, segment: Int, agentIn: Int?, private val keeps: (BrowserKept) -> Unit,
) : BrowserView, WebEvents {
  override val state = MutableStateFlow(BrowserState(control = if (takenOver) BrowserControl.USER else BrowserControl.NONE))
  private var page: WebPage? = null
  private val access = BrowserAccess(owner, takenOver, segment) { threadSegment(owner) }
  private val serial = Mutex()
  @Volatile private var document = 0L
  @Volatile var shown = Shown(agentIn = agentIn)
    private set

  /** Changes [shown] in one step: the engine, the agent and the user do. */
  private fun show(change: (Shown) -> Shown) {
    val kept = synchronized(access) {
      val before = shown
      shown = change(before)
      shown.agentIn != before.agentIn
    }
    if (kept) keep()
  }

  /** Whether the page runs under an agent: one drives the tab, or made it and the user did not take it over. */
  private fun agentDrives() = state.value.control.let { it == BrowserControl.AGENT || (agentCreated && it != BrowserControl.USER) }
  private fun keep(takenOver: Boolean = state.value.control == BrowserControl.USER) = keeps(BrowserKept(takenOver, access.segment, shown.agentIn))
  @Volatile private var closed = false
  override val component: JComponent get() = page?.component ?: JLabel(state.value.notice ?: "Browser unavailable", JLabel.CENTER)

  override val localHost = local?.host
  val isWebTab: Boolean get() = local == null
  private fun currentFolder() = local == null || (!project.isDisposed &&
    j3.sessions.ThreadSessions.getInstance().store.get(owner)?.workDir == local.folder)

  override fun localResource(url: String) = if (closed || !currentFolder()) null else local?.read(url)?.takeIf { !closed && currentFolder() }

  fun start(address: String) {
    page = engine?.open(owner, agentCreated || local != null, this)
    if (page == null) {
      state.update { it.copy(unavailable = true) }
      return
    }
    check(tabs.putIfAbsent(id, this) == null)
    if (state.value.control == BrowserControl.USER) page?.diagnosticsEnabled(false)
    if (webAddress(address)) page?.navigate(address)
    else if (address.isNotBlank()) navigate(address)
    // The agent changed while this tab was being made: nobody told a tab that was not there yet.
    if (access.segment != threadSegment(owner) && state.value.control != BrowserControl.USER) takeOver()
  }

  /** The agent of this tab has the thread no more: it acts here no longer, from this moment. */
  fun agentGone() = access.agentGone()

  /** What the user sees of [agentGone]. Not for a tab that the user gave to the new agent since. */
  fun takeOverFromGone() {
    if (!closed && access.segment != threadSegment(owner)) takeOver()
  }

  override fun state(address: String, title: String, loading: Boolean, back: Boolean, forward: Boolean, document: Long) {
    if (closed) return
    this.document = document
    show { it.goesTo(document, address) }
    state.update {
      if (it.unavailable && !loading) it.copy(back = back, forward = forward)
      else it.copy(address = address, title = title, loading = loading, back = back, forward = forward, unavailable = false)
    }
  }

  override fun loadFailed(url: String) {
    if (!closed && webAddress(url)) state.update { it.copy(address = url, loading = false, unavailable = true) }
  }

  /**
   * A user tab or a local page loads anything that [accepts] passes. An agent tab needs the user's permission for a
   * private address. A page on a private address that the user allowed can load resources from other private addresses.
   */
  override fun allowsAddress(url: String, navigation: Boolean): Boolean {
    if (!agentCreated || local != null) return true
    val talk = j3.sessions.ThreadSessions.getInstance().talk
    if (talk.browserMayLoad(owner, url, userPreview(owner, url), access.segment)) return true
    if (navigation) return false
    val page = shown.address
    return privateAddress(page) && talk.browserMayLoad(owner, page, userPreview(owner, page), access.segment)
  }

  override fun began(): Int? = access.began(agentDrives())
  override fun stands(began: Int?): Boolean = access.stands(began)

  override fun popupTicket(gesture: Boolean?): Long? =
    access.version.takeIf { !closed && popupAllowed(agentCreated, state.value.control, gesture) }

  override fun popup(url: String, ticket: Long) {
    if (closed || project.isDisposed || !webAddress(url)) return
    if (ticket != access.version) return blocked("The tab changed control. Open the link again.")
    val control = state.value.control
    if (local != null) {
      if (url.startsWith("https://${local.host}/")) navigate(url)
      return
    }
    if (!popupRoom(tabs.values.count { it.owner == owner })) return blocked("This thread has too many tabs. Close one first.")
    openBrowserTab(project, owner, url, agentCreated, takenOver = control == BrowserControl.USER, segment = access.segment)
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
    if (!webAddress(url)) return blocked("Enter a valid HTTP or HTTPS address.")
    show { it.byUser(url) }
    page?.navigate(url)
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
    keep(takenOver = true)
    page?.diagnosticsEnabled(false)
    state.update { it.copy(control = BrowserControl.USER) }
  }
  override fun resume() {
    page?.diagnosticsEnabled(true)
    access.resume()
    keep(takenOver = false)
    state.update { it.copy(control = BrowserControl.NONE) }
  }

  fun available(thread: String): Boolean = access.allows(thread, access.version) &&
    tabs[id] === this && !project.isDisposed && currentFolder()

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

  suspend fun act(thread: String, command: WebCommand, gate: BrowserGate, valid: () -> Boolean): WebReply {
    val stamp = access.version
    if (local != null && command is WebCommand.Navigate && !command.url.startsWith("https://${local.host}/")) return refused()
    val (revision, address) = shown
    val target = (command as? WebCommand.Navigate)?.url ?: address
    val preview = local == null && command.acts() && userPreview(thread, target)
    if (local == null && command.acts() && !gate.allows(target, preview)) return siteRefused()
    // A question can take seconds. The preview that saved it must still be there.
    fun allowed() = access.allows(thread, stamp) && available(thread) && valid() && (!preview || userPreview(thread, target))
    return serial.withLock {
      if (!allowed() || revision != document) return@withLock refused()
      val target = withContext(Dispatchers.EDT) {
        if (!allowed()) return@withContext null
        state.update { it.copy(control = BrowserControl.AGENT) }
        if (command.acts()) show { it.actedBy(access.segment) }
        page
      } ?: return@withLock refused()
      val result = target.perform(command, revision, ::allowed)
      if (allowed() && command.acceptsDocument(revision, document)) result else refused()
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
private fun siteRefused() = WebReply("The user did not allow agent actions on this site.", error = true)

/** An action changes the page or opens one. A read only looks at it. */
private fun WebCommand.acts() = this !is WebCommand.Read && this !is WebCommand.Diagnostics && this !is WebCommand.Screenshot

/** True when a tab that the user opened in [thread] shows the loopback origin of [address], and no agent before brought it there. */
private fun userPreview(thread: String, address: String): Boolean {
  val origin = browserOrigin(address) ?: return false
  return loopbackAddress(address) && tabs.values.any {
    it.owner == thread && !it.agentCreated && it.isWebTab && !it.state.value.unavailable && it.shown.isUsers(threadSegment(thread)) && browserOrigin(it.shown.address) == origin
  }
}

/** The open project that shows [thread] or one of its tabs. Call on the event thread. */
private fun threadProject(thread: String): Project? =
  ProjectManager.getInstance().openProjects.firstOrNull { project ->
    !project.isDisposed && FileEditorManager.getInstance(project).openFiles.any { it is ThreadVirtualFile && it.threadId == thread }
  } ?: tabs.values.firstOrNull { it.owner == thread && !it.project.isDisposed }?.project

/** Asks the user in the project of [thread]. A cancel of the caller closes the question, and the answer is then no. */
internal suspend fun confirmAgentSite(thread: String, origin: String, private: Boolean): Boolean = withContext(Dispatchers.EDT) {
  val project = threadProject(thread) ?: return@withContext false
  val title = j3.sessions.ThreadSessions.getInstance().store.get(thread)?.title.orEmpty()
  confirmAgentAccess(project, origin, private, title)
}

internal suspend fun browserCall(
  thread: String, operation: String, tabId: String?, command: WebCommand?, gate: BrowserGate, valid: () -> Boolean,
): WebReply {
  if (!valid() || !browserEnabled()) return refused()
  if (operation == "list") {
    val visible = tabs.values.filter { it.available(thread) }
    val lines = visible.map { it.id + " " + it.state.value.title.take(140).replace('\n', ' ') }
    if (!valid() || visible.any { !it.available(thread) }) return refused()
    return WebReply(lines.joinToString("\n").ifEmpty { "No browser tabs." })
  }
  if (command is WebCommand.Navigate && !webAddress(command.url)) return WebReply("Invalid web address.", error = true)
  if (operation == "open" && command is WebCommand.Navigate) {
    // The tab is for the agent that asked, also when it is made after a change of agent.
    val segment = threadSegment(thread)
    if (!gate.allows(command.url, userPreview(thread, command.url))) return siteRefused()
    return withContext(Dispatchers.EDT) {
      val project = ProjectManager.getInstance().openProjects.firstOrNull { project ->
        !project.isDisposed && FileEditorManager.getInstance(project).openFiles.any { it is ThreadVirtualFile && it.threadId == thread }
      } ?: tabs.values.firstOrNull { it.available(thread) }?.project ?: return@withContext WebReply("Open this thread in j3 first.", error = true)
      if (!valid()) return@withContext refused()
      if (!agentTabRoom(tabs.values.count { it.owner == thread && it.id in toolTabs })) {
        return@withContext WebReply("This thread has $AGENT_TABS_PER_THREAD agent tabs. Use browser_navigate in one of them.", error = true)
      }
      val file = openBrowserTab(project, thread, "", true, segment = segment) ?: return@withContext refused()
      // An engine that gives no page leaves no live tab. Close its editor, so a refused call leaves nothing behind.
      if (tabs[file.tabId] == null) {
        FileEditorManager.getInstance(project).closeFile(file)
        return@withContext refused()
      }
      toolTabs += file.tabId
      tabs[file.tabId]?.firstVisit(thread, command.url, valid) ?: refused()
    }
  }
  val tab = tabId?.let { tabs[it] }?.takeIf { it.available(thread) } ?: return refused()
  return tab.act(thread, command ?: return refused(), gate, valid)
}
