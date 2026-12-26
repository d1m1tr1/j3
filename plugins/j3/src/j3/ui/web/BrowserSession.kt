package j3.ui.web

import com.intellij.openapi.application.EDT
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.Disposer
import j3.browser.PageSize
import j3.browser.SizeOwner
import j3.browser.WebCommand
import j3.browser.WebEdit
import j3.browser.WebEngine
import j3.browser.WebEvents
import j3.browser.WebPage
import j3.browser.WebReply
import j3.browser.WebSpot
import j3.browser.pageSizeError
import j3.browser.validPageSize
import j3.talk.AtResume
import j3.talk.BrowserGate
import j3.ui.chat.ThreadVirtualFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import javax.swing.JComponent
import javax.swing.JLabel

private val engines = ExtensionPointName.create<WebEngine>("j3.webEngine")

/** Whether j3 has an engine at all, also where this system keeps it shut. */
internal fun browserEngineThere(): Boolean =
  com.intellij.openapi.application.ApplicationManager.getApplication() != null && engines.hasAnyExtensions()

internal fun browserEnabled(): Boolean = browserEngineThere() && sandboxCanWork()

internal fun htmlBrowserEnabled(): Boolean = browserEnabled() && engines.extensionList.firstOrNull()?.supportsLocalHtml == true

private fun webAddress(url: String) = url.length <= 8192 && browserUrl(url) != null

/** Fixed owner id for a browser tab opened with no thread in front (#124). No real thread can carry this id. */
internal const val NO_THREAD_OWNER: String = "j3:no-thread"

/** Whether [threadId] belongs to a real thread rather than a no-thread browser tab. */
internal fun hasThread(threadId: String): Boolean = threadId.isNotBlank() && threadId != NO_THREAD_OWNER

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

  fun allows(thread: String, stamp: Long) = hasThread(owner) && thread == owner && !closed && !paused && stamp == version && segment == segmentNow()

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

/** What the file of a tab keeps, so that the tab opens again as it was. */
internal data class BrowserKept(val takenOver: Boolean, val segment: Int, val offered: String?, val userOnly: Boolean = false)

/** Whether a tab opens in the user's hands: it was so before, or it is of an agent that the thread has no more. */
internal fun startsTakenOver(takenOver: Boolean, segment: Int, now: Int): Boolean = takenOver || segment != now

/** Keep observations tied to one document. An action can itself navigate the tab. */
internal fun WebCommand.acceptsDocument(before: Long, after: Long): Boolean = when (this) {
  WebCommand.Read, WebCommand.Diagnostics, WebCommand.Screenshot -> before == after
  is WebCommand.Click, is WebCommand.Type, is WebCommand.Press, is WebCommand.Scroll, is WebCommand.Navigate, is WebCommand.Resize -> true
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

/**
 * Control and privacy flags for a child tab opened by a link or popup from an existing tab (#124):
 * - A user-created tab not actively controlled by an agent (`!agentCreated && control != AGENT`) always opens private (`takenOver = true, userOnly = true`).
 * - A tab under user control preserves `userOnly`.
 * - A tab actively controlled by an agent stays shared as before.
 */
internal fun childTabFlags(agentCreated: Boolean, control: BrowserControl, userOnly: Boolean): Pair<Boolean, Boolean> = when {
  !agentCreated && control != BrowserControl.AGENT -> true to true
  control == BrowserControl.USER -> true to userOnly
  else -> false to false
}

/** The segment of [thread] now: one agent's time in it. */
internal fun threadSegment(thread: String): Int = if (!hasThread(thread)) 0 else j3.sessions.ThreadSessions.getInstance().store.get(thread)?.segment ?: 0

/**
 * The user changed the agent of [thread]: each open tab of it is the user's until Resume. The pages stay as they are. The
 * control goes at once, from any thread; what the tab shows follows on the event thread.
 */
internal fun browserAgentChanged(thread: String) {
  val of = tabs.values.filter { it.owner == thread }
  for (tab in of) tab.agentGone()
  if (of.isNotEmpty()) com.intellij.openapi.application.ApplicationManager.getApplication()?.invokeLater { for (tab in of) tab.takeOverFromGone() }
}

/** An agent turn ended: clear any agent-set page size belonging to [turnStartedAt] (or any when null), keeping user-set page sizes (#130). */
internal fun browserTurnEnded(thread: String, turnStartedAt: Long? = null) {
  val of = tabs.values.filter { it.owner == thread }
  if (of.isEmpty()) return
  val app = com.intellij.openapi.application.ApplicationManager.getApplication()
  if (app != null) app.invokeLater { for (tab in of) tab.clearAgentPageSize(turnStartedAt) }
  else for (tab in of) tab.clearAgentPageSize(turnStartedAt)
}

/** A tab that is to be opened beside another one, as [openBrowserTab] takes it. */
internal data class NewTab(val address: String, val agentCreated: Boolean, val takenOver: Boolean, val segment: Int, val offered: Boolean, val userOnly: Boolean = false)

/** What a tab asks of the app around it. A seam for tests. */
internal class TabHost(
  val talk: () -> j3.talk.TalkService, val open: (NewTab) -> Boolean, val ui: () -> kotlin.coroutines.CoroutineContext, val close: (tabId: String) -> Unit = {},
  /** The start of the turn that the thread is in; null when none runs. */
  val turn: () -> Long? = { null },
  /** The folder of the thread now; used to check local pages without requiring ApplicationManager in tests. */
  val workDir: () -> String? = { null },
)

private fun appHost(project: Project, thread: String) = TabHost(
  { j3.sessions.ThreadSessions.getInstance().talk },
  { openBrowserTab(project, thread, it.address, it.agentCreated, it.takenOver, it.segment, it.offered, it.userOnly) != null }, { Dispatchers.EDT },
  { id ->
    if (!project.isDisposed) FileEditorManager.getInstance(project).run { openFiles.firstOrNull { it is BrowserTabFile && it.tabId == id }?.let(::closeFile) }
  },
  turn = { j3.sessions.ThreadSessions.getInstance().store.get(thread)?.turnStartedAt },
  workDir = { j3.sessions.ThreadSessions.getInstance().store.get(thread)?.workDir },
)

internal fun createBrowserView(
  project: Project, threadId: String, tabId: String, address: String, agentCreated: Boolean, local: LocalHtml? = null,
  takenOver: Boolean = false, segment: Int = threadSegment(threadId), offered: String? = null,
  engine: WebEngine? = engines.extensionList.firstOrNull(), segmentNow: () -> Int = { threadSegment(threadId) }, host: TabHost = appHost(project, threadId),
  userOnly: Boolean = false, onStartupFailure: (() -> Unit)? = null,
  keeps: (BrowserKept) -> Unit = {},
): LiveTab {
  val locked = !hasThread(threadId) || startsTakenOver(takenOver, segment, segmentNow())
  val tab = LiveTab(project, threadId, tabId, agentCreated, engine, local, locked, segment, segmentNow, offered, host, locked && (userOnly || !hasThread(threadId)), onStartupFailure, keeps)
  tab.start(address)
  return tab
}

/** One tab with its page of the engine. Made by [createBrowserView]. */
internal class LiveTab(
  val project: Project, val owner: String, val id: String, val agentCreated: Boolean, val engine: WebEngine?, private val local: LocalHtml?,
  takenOver: Boolean, segment: Int, private val segmentNow: () -> Int, private val offered: String?, private val host: TabHost,
  userOnly: Boolean = false, private val onStartupFailure: (() -> Unit)? = null, private val keeps: (BrowserKept) -> Unit,
) : BrowserView, WebEvents {
  override val state = MutableStateFlow(BrowserState(control = if (takenOver) BrowserControl.USER else BrowserControl.NONE, userOnly = takenOver && userOnly))
  private var page: WebPage? = null
  private val access = BrowserAccess(owner, takenOver, segment, segmentNow)
  private val serial = Mutex()
  @Volatile var shown = Shown()
    private set
  override val document: Long get() = shown.document

  /** Changes [shown] in one step, and what the file keeps of it with it: the engine and the user do. */
  private fun show(change: (Shown) -> Shown) = synchronized(access) {
    val before = shown
    shown = change(before)
    if (shown.offered != before.offered || shown.asked != before.asked) keep()
    if (shown.moving != before.moving) state.update { it.copy(moving = shown.moving) }
  }

  /** Whether the page runs under an agent: one drives the tab, or made it and the user did not take it over. */
  private fun agentDrives() = state.value.control.let { it == BrowserControl.AGENT || (agentCreated && it != BrowserControl.USER) }
  private fun keep(takenOver: Boolean = state.value.control == BrowserControl.USER, userOnly: Boolean = state.value.userOnly) =
    synchronized(access) { keeps(BrowserKept(takenOver, access.segment, shown.offered ?: shown.asked?.let(::browserOrigin), takenOver && userOnly)) }

  /** Whether this tab lets the agents of its thread use [address] without the question for a private address. */
  fun isPreview(address: String): Boolean = !closed && hasThread(owner) && shown.let { isPreviewOf(address, it, isWebTab, it.failed) }

  /** The user pressed the offer of [address], which this tab shows or could not load. */
  fun offer(address: String) {
    val failed = state.value.let { it.unavailable && browserOrigin(it.address) == browserOrigin(address) }
    show { if (failed) it.copy(offered = browserOrigin(address)) else it.offeredAt(address) }
  }
  @Volatile private var closed = false
  val isLive: Boolean get() = !closed
  override val component: JComponent get() = page?.component ?: JLabel(state.value.notice ?: "Browser unavailable", JLabel.CENTER)

  override val localHost = local?.host
  val isWebTab: Boolean get() = local == null
  private fun currentFolder() = local == null || (!project.isDisposed && host.workDir() == local.folder)

  override fun localResource(url: String) = if (closed || !currentFolder()) null else local?.read(url)?.takeIf { !closed && currentFolder() }

  /** One-shot fallback for initial engine startup failure only; cleared once a page loads, fails, stops, or navigates elsewhere. */
  @Volatile private var startupFallback: (() -> Unit)? = onStartupFailure

  fun start(address: String) {
    page = engine?.open(owner, agentCreated || local != null, this)
    if (page == null) {
      state.update { it.copy(unavailable = true) }
      return
    }
    check(tabs.putIfAbsent(id, this) == null)
    if (state.value.control == BrowserControl.USER) page?.diagnosticsEnabled(false)
    // What the user opened counts when the tab is there, as with an address that they type.
    if (offered != null && browserOrigin(address) == offered) navigate(address) else if (address.isNotBlank()) load(address)
    // The agent changed while this tab was being made: nobody told a tab that was not there yet.
    if (access.segment != segmentNow() && state.value.control != BrowserControl.USER) takeOver()
  }

  /** The agent of this tab has the thread no more: it acts here no longer, from this moment. */
  fun agentGone() = access.agentGone()

  /** What the user sees of [agentGone]. Not for a tab that the user gave to the new agent since. */
  fun takeOverFromGone() {
    if (!closed && access.segment != segmentNow()) takeOver()
  }

  override fun moved(address: String, document: Long, fresh: Boolean) {
    if (!closed) show { it.goesTo(document, address, fresh) }
  }

  override fun state(address: String, title: String, loading: Boolean, back: Boolean, forward: Boolean, document: Long) {
    if (closed) return
    // Once a real page exists/reports state, initial startup succeeded; the startup fallback no longer applies.
    startupFallback = null
    // The page is there, and it is not where the user went: a redirect to another origin, or a load that was cancelled.
    // What is told of an earlier document says nothing of the one that is on its way.
    if (!loading) show { if (document >= it.document) it.ended() else it }
    state.update {
      if (it.unavailable && !loading) it.copy(back = back, forward = forward)
      else it.copy(address = address, title = title, loading = loading, back = back, forward = forward, unavailable = false, certificate = false, loaded = true,
                   // The first way of an empty tab ended without a page, as with a download.
                   stopped = it.stopped || !loading && address.isBlank())
    }
  }

  override fun loadFailed(url: String) {
    if (closed || !webAddress(url)) return
    startupFallback = null
    show { it.failsAt(url) }
    // The same load ends with an error of its own: the certificate says more.
    state.update { it.copy(address = url, loading = false, unavailable = true, certificate = it.certificate && it.address == url) }
  }

  override fun certificateProblem(url: String) {
    if (closed || !webAddress(url)) return
    startupFallback = null
    show { it.copy(moving = false) }
    state.update { it.copy(address = url, loading = false, unavailable = true, certificate = true) }
  }

  /**
   * A user tab or a local page loads anything that [accepts] passes. An agent tab needs the user's permission for a
   * private address, but for the one that the user asked for and that is on its way ([onItsWay]). A page on a private address
   * that the user allowed can load resources from other private addresses.
   */
  override fun allowsAddress(url: String, navigation: Boolean, mainPage: Boolean, get: Boolean): Boolean {
    if (!agentCreated || local != null || onItsWay(url, mainPage, get, shown)) return true
    val talk = host.talk()
    if (talk.browserMayLoad(owner, url, userPreview(owner, url), access.segment)) return true
    if (navigation) return false
    val (page, asked) = shown.let { it.address to it.asked }
    // The old page gets nothing of the address that the user asked for before it is there.
    if (asked != null && browserOrigin(asked) == browserOrigin(url)) return false
    return privateAddress(page) && talk.browserMayLoad(owner, page, userPreview(owner, page), access.segment)
  }

  override fun allowsRedirect(from: String, to: String, navigation: Boolean, mainPage: Boolean, get: Boolean): Boolean {
    if (onItsWay(from, mainPage, get, shown)) show { it.ledTo(from, to) }
    return allowsAddress(to, navigation, mainPage, get)
  }

  /** The last one wins: the user's address does not count later, when a page goes there. */
  override fun agentGoes() = show { it.arrived() }

  override fun began(): Int? = access.began(agentDrives())
  override fun stands(began: Int?): Boolean = access.stands(began)

  override fun popupTicket(gesture: Boolean?): Long? =
    access.version.takeIf { !closed && popupAllowed(agentCreated, state.value.control, gesture) }

  override fun popup(url: String, ticket: Long) {
    if (closed || project.isDisposed || !webAddress(url)) return
    if (ticket != access.version) return blocked("The tab changed control. Open the link again.")
    val control = state.value.control
    if (local != null) {
      if (url.startsWith("https://${local.host}/")) load(url)
      return
    }
    val (takenOver, keepUserOnly) = childTabFlags(agentCreated, control, state.value.userOnly)
    openBeside(NewTab(url, agentCreated, takenOver = takenOver, access.segment, offered = false, userOnly = keepUserOnly))
  }

  override fun blocked(reason: String, address: String?) {
    if (closed) return
    if (address != null) show { it.refusedAt(address) }
    state.update { it.copy(notice = reason) }
  }

  override fun startupFailed(reason: String) {
    if (closed) return
    val fallback = startupFallback
    startupFallback = null
    if (fallback != null && !state.value.loaded) {
      fallback()
      return
    }
    show { it.arrived() }
    val asked = goal.takeIf { it.isNotEmpty() }
    state.update {
      it.copy(
        address = if (!it.loaded && asked != null) asked else it.address,
        loading = false,
        unavailable = !it.loaded,
        notice = reason,
      )
    }
  }

  override fun download(address: String, name: String, answer: (Path?) -> Unit) {
    val before = document
    answer(placeOfDownload({ !closed && webAddress(address) && document == before }, { confirmBrowserDownload(project, address, name) }, { chooseDownloadPlace(project, name) }))
  }

  override fun permission(address: String, permission: String, answer: (Boolean) -> Unit) {
    val before = document
    answer(!closed && webAddress(address) && confirmBrowserPermission(project, address, permission) && !closed && document == before)
  }

  /** The user goes to [url]: by the address, a bookmark or the history. */
  override fun navigate(url: String) {
    if (!webAddress(url)) return blocked("Enter a valid HTTP or HTTPS address.")
    // Navigating to a user-typed address cancels any fallback bound to the initial link.
    startupFallback = null
    if (local != null) return beside(url)
    show { it.goesBy(url) }
    load(url)
  }

  /** A page from a file cannot leave its file: [url] gets a tab of its own, of the user and with their sign-ins (#124). */
  private fun beside(url: String) = openBeside(NewTab(url, agentCreated = false, takenOver = true, access.segment, offered = true, userOnly = true))

  private fun openBeside(tab: NewTab) {
    if (!popupRoom(tabs.values.count { it.owner == owner })) return blocked("This thread has too many tabs. Close one first.")
    host.open(tab)
  }

  /** Where the tab went last. On the event thread. */
  private var goal = ""

  /** Goes to [url] without the user having asked for it: the address of the page itself. */
  private fun load(url: String) {
    if (!webAddress(url)) return blocked("Enter a valid HTTP or HTTPS address.")
    // An empty tab says where it goes: the engine has no address before the page is there.
    state.update { if (it.address.isBlank() && page != null) it.copy(address = url, loading = true, loaded = false, stopped = false) else it.copy(stopped = false) }
    goal = url
    show { it.copy(moving = page != null) }
    page?.navigate(url)
  }
  override fun back() { page?.back() }
  override fun forward() { page?.forward() }
  override fun reload() {
    val current = state.value
    when {
      current.unavailable && webAddress(current.address) -> load(current.address)
      // Stopped before its first page: the engine has nothing to load again.
      shown.address.isBlank() && goal.isNotEmpty() -> load(goal)
      else -> page?.reload()
    }
  }
  override fun stop() {
    startupFallback = null
    show { it.arrived() }
    // Before the first page the engine may say nothing of it.
    state.update { it.copy(stopped = true, loading = it.loading && it.loaded) }
    page?.stop()
  }
  override fun find(text: String, forward: Boolean) { page?.find(text, forward) }
  override fun zoom(delta: Int) {
    val next = zoomAfter(state.value.zoom, delta)
    state.update { it.copy(zoom = next) }
    page?.zoomTo(next)
  }

  /** Monotonic revision for every page size change so concurrent agent resizes never overwrite user picks or survive Take over/Stop (#130). */
  private val sizeRevision = java.util.concurrent.atomic.AtomicLong(0L)
  /** Turn start timestamp of an in-flight agent resize/reset so turn cleanup also invalidates pending agent Resets (#130). */
  @Volatile private var pendingAgentResizeTurn: Long? = null

  override fun setPageSize(size: PageSize?) {
    if (size != null && !validPageSize(size.width, size.height)) return
    sizeRevision.incrementAndGet()
    pendingAgentResizeTurn = null
    state.update { it.copy(pageSize = size) }
    page?.pageSize(size)
  }

  /** Resets an agent-set page size (and invalidates any pending agent Reset) for [turnStartedAt] while leaving user-set or newer-turn sizes intact (#130). */
  internal fun clearAgentPageSize(turnStartedAt: Long? = null) {
    if (closed) return
    val current = state.value.pageSize
    if (current != null) {
      if (!current.byAgent) return
      if (turnStartedAt != null && current.turnStartedAt != null && current.turnStartedAt != turnStartedAt) return
      setPageSize(null)
      return
    }
    // No visible agent size right now (e.g. an agent Reset is provisionally in flight): invalidate it so rollback never restores an old agent size.
    val pendingTurn = pendingAgentResizeTurn ?: return
    if (turnStartedAt == null || pendingTurn == turnStartedAt) {
      sizeRevision.incrementAndGet()
      pendingAgentResizeTurn = null
    }
  }
  override var onMenu: ((WebSpot) -> Unit)? = null
  override var onLeave: ((next: Boolean) -> Unit)? = null
  override fun leaves(next: Boolean) {
    if (!closed) onLeave?.invoke(next)
  }
  override fun menu(spot: WebSpot) {
    if (closed || spot.document != document) return
    // The host of a page from a file is j3's own, and leads nowhere outside of its tab.
    fun outside(url: String?) = url?.takeIf { webAddress(it) && (local == null || !it.startsWith("https://${local.host}/")) }
    onMenu?.invoke(spot.copy(link = outside(spot.link), picture = outside(spot.picture)))
  }

  override fun still(spot: WebSpot): Boolean = (!closed && spot.document == document && page?.holds(spot.id) == true).also { if (!it) pageChanged() }
  private fun pageChanged() = blocked(browserWord("page.changed"))

  override fun openInTab(url: String, spot: WebSpot): Boolean {
    if (!still(spot) || !webAddress(url)) return false
    // The profile of the tab: a page from a file has a private one, and its links are not followed with the user's sign-ins.
    val (takenOver, keepUserOnly) = childTabFlags(agentCreated, state.value.control, state.value.userOnly)
    openBeside(NewTab(url, agentCreated || local != null, takenOver = takenOver, access.segment, offered = false, userOnly = keepUserOnly))
    return true
  }

  override fun edit(edit: WebEdit, spot: WebSpot): Boolean =
    still(spot) && (page?.edit(edit, spot.id) == true).also { if (!it) pageChanged() }

  /** The user's own press: it asks no right of the agent, and passes none. */
  override suspend fun screenshot(document: Long): ByteArray? =
    if (closed || document != this.document) null else page?.screenshot(document)?.takeIf { !closed && document == this.document }

  override suspend fun picture(spot: WebSpot): ByteArray? =
    if (closed || spot.document != document) null else page?.picture(spot.id)?.takeIf { !closed && document == spot.document }

  override fun savePicture(spot: WebSpot): Boolean {
    val url = spot.picture ?: return false
    if (!still(spot)) return false
    page?.download(url, spot.document)
    return true
  }
  override fun newTab() = openBeside(NewTab("", agentCreated = false, takenOver = true, segmentNow(), offered = false, userOnly = true))
  override fun close() = host.close(id)
  override fun developerTools() { page?.developerTools() }
  override fun takeOver() {
    access.takeOver()
    val keepUserOnly = state.value.userOnly
    keep(takenOver = true, userOnly = keepUserOnly)
    page?.diagnosticsEnabled(false)
    // Always advance sizeRevision so an in-flight agent Reset (where provisional pageSize is already null) never rolls back to the old agent size.
    sizeRevision.incrementAndGet()
    pendingAgentResizeTurn = null
    val clearAgentSize = state.value.pageSize?.byAgent == true
    state.update { it.copy(control = BrowserControl.USER, userOnly = keepUserOnly, actedIn = null, pageSize = if (clearAgentSize) null else it.pageSize) }
    if (clearAgentSize) page?.pageSize(null)
  }

  /** Where the tab is, or where it failed to go: what Resume gives. */
  private fun stands(): Pair<String, ResumeMark> = synchronized(access) {
    val address = state.value.let { if (it.unavailable) it.address else shown.address }
    address to ResumeMark(shown.document, browserOrigin(address), access.version, segmentNow())
  }

  /** Whether the agent of [segment] may use [address] without a question: the user typed, pressed or allowed it. */
  private fun mayUse(address: String, segment: Int) =
    shown.offered != null && shown.offered == browserOrigin(address) || userPreview(owner, address) || host.talk().browserMayLoad(owner, address, false, segment)

  private var resuming = false

  override suspend fun resume() {
    if (resuming || closed || !hasThread(owner)) return
    resuming = true
    try {
      if (state.value.notice == browserWord("resume.changed")) state.update { it.copy(notice = null) }
      // What counts is where the page arrives.
      state.first { !it.moving || closed }
      if (closed || state.value.control != BrowserControl.USER) return
      val (address, before) = stands()
      // One step with the look: the page cannot leave between the two.
      fun give(): Boolean = synchronized(access) {
        if (closed || shown.moving || stands().second != before) return@synchronized false
        access.resume()
        state.update { it.copy(control = BrowserControl.NONE, userOnly = false) }
        keep(takenOver = false, userOnly = false)
        true
      }
      val asks = resumeAsks(address, isWebTab, mayUse(address, before.segment))
      val outcome = when {
        asks -> host.talk().allowAtResume(owner, address, before.segment, ::give)
        give() -> AtResume.GIVEN
        else -> AtResume.CHANGED
      }
      when (outcome) {
        AtResume.GIVEN -> page?.diagnosticsEnabled(true)
        AtResume.CHANGED -> if (!closed) state.update { it.copy(notice = browserWord("resume.changed")) }
        AtResume.DENIED -> Unit
      }
    }
    finally {
      resuming = false
    }
  }

  fun available(thread: String): Boolean = access.allows(thread, access.version) &&
    tabs[id] === this && !project.isDisposed && currentFolder()

  /** Opens the first page of a tab that an agent asked for. [preview]: nobody was asked, because of a preview: it must still be there. */
  suspend fun firstVisit(thread: String, url: String, preview: Boolean, valid: () -> Boolean): WebReply {
    val stamp = access.version
    val target = page ?: return refused()
    fun allowed() = access.allows(thread, stamp) && available(thread) && valid() && (!preview || userPreview(thread, url))
    if (!allowed()) return refused()
    state.update { it.copy(control = BrowserControl.AGENT, actedIn = host.turn()) }
    return serial.withLock {
      show { it.copy(moving = true) }
      val began = target.startAgentVisit(url, ::allowed)
      // Not begun, and the user did not go somewhere meanwhile.
      if (!began) show { it.copy(moving = it.asked != null) }
      if (began && allowed()) WebReply(id) else refused()
    }
  }

  suspend fun act(thread: String, command: WebCommand, gate: BrowserGate, valid: () -> Boolean): WebReply {
    val stamp = access.version
    if (local != null && command.acts()) return localReadOnly()
    if (command is WebCommand.Resize) {
      val current = state.value.pageSize
      if (current != null && current.owner == SizeOwner.USER) {
        return WebReply("The user set this tab's page size (${current.width} × ${current.height}). It holds until Reset.", error = true)
      }
      command.size?.let { ps -> pageSizeError(ps.width, ps.height)?.let { return WebReply(it, error = true) } }
    }
    val (revision, address) = shown
    val target = (command as? WebCommand.Navigate)?.url ?: address
    val preview = local == null && command.acts() && userPreview(thread, target)
    if (local == null && command.acts() && !gate.allows(target, preview)) return siteRefused()
    // A question can take seconds. The preview that saved it must still be there.
    fun allowed() = access.allows(thread, stamp) && available(thread) && valid() && (!preview || userPreview(thread, target))
    return serial.withLock {
      if (!allowed() || revision != document) return@withLock refused()
      if (command is WebCommand.Resize) {
        val turnAt = host.turn()
        val requested = command.size?.copy(owner = SizeOwner.AGENT, turnStartedAt = turnAt)
        var recordedRev: Long? = null
        var previousSize: PageSize? = null
        var committed = false
        try {
          // Check ownership and record provisional ownership inside the protected region so cancellation during prep always rolls back (#130).
          val prep = withContext(host.ui()) {
            if (!allowed()) return@withContext null
            val current = state.value.pageSize
            if (current != null && current.owner == SizeOwner.USER) {
              previousSize = current
              return@withContext Pair<WebPage?, Long>(null, -1L)
            }
            val rev = sizeRevision.incrementAndGet()
            previousSize = current
            recordedRev = rev
            pendingAgentResizeTurn = turnAt
            state.update { it.copy(control = BrowserControl.AGENT, actedIn = turnAt, pageSize = requested) }
            Pair(page, rev)
          } ?: return@withLock refused()
          currentCoroutineContext().ensureActive()
          val (target, rev) = prep
          if (rev == -1L) {
            val u = previousSize!!
            return@withLock WebReply("The user set this tab's page size (${u.width} × ${u.height}). It holds until Reset.", error = true)
          }
          if (target == null) return@withLock refused()
          // Include sizeRevision in the resize permission check so Take over or a user size pick stops host/emulation immediately.
          fun resizeAllowed() = allowed() && sizeRevision.get() == rev
          val result = target.perform(WebCommand.Resize(requested), revision, ::resizeAllowed)
          val outcome = withContext(host.ui() + kotlinx.coroutines.NonCancellable) {
            if (pendingAgentResizeTurn == turnAt) pendingAgentResizeTurn = null
            if (sizeRevision.get() != rev) {
              // User changed size or Take over/Stop cleared it while Chromium processed: re-sync host to authoritative state!
              val current = state.value.pageSize
              page?.pageSize(current)
              if (current != null && current.owner == SizeOwner.USER) {
                WebReply("The user set this tab's page size (${current.width} × ${current.height}). It holds until Reset.", error = true)
              }
              else refused()
            }
            else if (allowed() && command.acceptsDocument(revision, document) && !result.error) {
              committed = true
              result
            }
            else {
              // Failure or revocation: restore a previous agent size only while its access and turn remain valid.
              sizeRevision.incrementAndGet()
              val restore = if (previousSize?.byAgent == true && !allowed()) null else previousSize
              state.update { it.copy(pageSize = restore) }
              page?.pageSize(restore)
              if (allowed() && command.acceptsDocument(revision, document)) result else refused()
            }
          }
          return@withLock outcome
        }
        finally {
          val rev = recordedRev
          if (rev != null && !committed) {
            withContext(host.ui() + kotlinx.coroutines.NonCancellable) {
              if (pendingAgentResizeTurn == turnAt) pendingAgentResizeTurn = null
              if (sizeRevision.get() == rev) {
                sizeRevision.incrementAndGet()
                val restore = if (previousSize?.byAgent == true && !allowed()) null else previousSize
                state.update { it.copy(pageSize = restore) }
                page?.pageSize(restore)
              }
              else {
                page?.pageSize(state.value.pageSize)
              }
            }
          }
        }
      }
      val target = withContext(host.ui()) {
        if (!allowed()) return@withContext null
        state.update { it.copy(control = BrowserControl.AGENT, actedIn = host.turn()) }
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
private fun localReadOnly() = WebReply("Local pages are read-only for agents. You can list, read, take a screenshot or check diagnostics.", error = true)
private fun siteRefused() = WebReply("The user did not allow agent actions on this site.", error = true)

/** An action changes the page or opens one. A read only looks at it. */
private fun WebCommand.acts() = this !is WebCommand.Read && this !is WebCommand.Diagnostics && this !is WebCommand.Screenshot

/** True when a tab of [thread] shows the private origin of [address] because the user typed or pressed it ([isPreviewOf]). */
private fun userPreview(thread: String, address: String): Boolean = tabs.values.any { it.owner == thread && it.isPreview(address) }

/** The view of the open tab [tabId]. */
internal fun browserViewOf(tabId: String): BrowserView? = tabs[tabId]

/** The user pressed the offer of [address], which the tab [tabId] shows already. False when no such tab is live. */
internal fun offerPreview(tabId: String, address: String): Boolean {
  val tab = tabs[tabId] ?: return false
  tab.offer(address)
  return true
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
  if (!valid() || !browserEnabled() || !hasThread(thread)) return refused()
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
    val preview = userPreview(thread, command.url)
    if (!gate.allows(command.url, preview)) return siteRefused()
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
      tabs[file.tabId]?.firstVisit(thread, command.url, preview, valid) ?: refused()
    }
  }
  val tab = tabId?.let { tabs[it] }?.takeIf { it.available(thread) } ?: return refused()
  return tab.act(thread, command ?: return refused(), gate, valid)
}
