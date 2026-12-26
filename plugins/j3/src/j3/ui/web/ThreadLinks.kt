package j3.ui.web

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.vfs.VirtualFile
import j3.settings.LinkOpen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import java.awt.Component
import java.awt.MouseInfo
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JPopupMenu
import javax.swing.SwingUtilities

/** Mouse button pressed on a link in a thread (#129). */
internal enum class LinkButton { PRIMARY, MIDDLE, OTHER }

/** Where a click on a link in a thread goes (#129, board LinksAndSize L1-L2). */
internal enum class LinkTarget { J3_USER, J3_PREVIEW, SYSTEM, NOTHING }

/**
 * Single decision function for links in a thread: address, button, modifier (⌘ on Mac, Ctrl elsewhere), setting,
 * and whether j3's browser is available. Middle button counts as ⌘/Ctrl. Local addresses keep today's preview rule
 * regardless of [setting]. Only http and https reach a browser; other schemes return [LinkTarget.NOTHING].
 */
internal fun decideLink(
  url: String,
  local: Boolean,
  button: LinkButton,
  modifier: Boolean,
  setting: LinkOpen,
  browser: Boolean,
): LinkTarget {
  if (button == LinkButton.OTHER) return LinkTarget.NOTHING
  if (browserUrl(url) == null) return LinkTarget.NOTHING
  if (!browser) return LinkTarget.SYSTEM
  val other = button == LinkButton.MIDDLE || modifier
  if (local) return if (other) LinkTarget.SYSTEM else LinkTarget.J3_PREVIEW
  return when (setting) {
    LinkOpen.SYSTEM -> if (other) LinkTarget.J3_USER else LinkTarget.SYSTEM
    LinkOpen.J3 -> if (other) LinkTarget.SYSTEM else LinkTarget.J3_USER
  }
}

/** Fast synchronous check for loopback hostnames. */
internal fun isLoopbackUrl(url: String): Boolean {
  val safe = browserUrl(url) ?: return false
  val host = runCatching { URI(safe).host?.removeSuffix(".") }.getOrNull().orEmpty()
  return loopbackName(host)
}

internal const val LOCAL_CACHE_TTL_MS = 60_000L
private const val LOCAL_CACHE_MAX = 256

private data class CachedLocal(val local: Boolean, val expiresAt: Long)

private val localHostCache = ConcurrentHashMap<String, CachedLocal>()
private val localInFlight = ConcurrentHashMap<String, CompletableDeferred<LocalLookupState>>()

internal fun clearLocalPreviewCache() {
  localHostCache.clear()
  localInFlight.clear()
}

private fun linkHost(url: String): String? {
  val safe = browserUrl(url) ?: return null
  return runCatching { URI(safe).host?.removeSuffix(".")?.lowercase() }.getOrNull()?.takeIf { it.isNotEmpty() }
}

/**
 * Returns whether [url] is currently remembered for the tooltip (`true`/`false`), or `null` when unknown or expired.
 * Loopback spellings answer `true` immediately without network I/O. Never used directly to authorize a shared preview.
 */
internal fun knownLocalPreview(url: String, nowMs: Long = System.currentTimeMillis()): Boolean? {
  if (isLoopbackUrl(url)) return true
  val host = linkHost(url) ?: return false
  val entry = localHostCache[host] ?: return null
  if (entry.expiresAt <= nowMs) {
    localHostCache.remove(host, entry)
    return null
  }
  return entry.local
}

/**
 * Runs at most one concurrent DNS lookup per host; callers awaiting the same host share the running lookup.
 * Only settled [LocalLookupState.LOCAL] / [LocalLookupState.REMOTE] answers are cached for the tooltip TTL.
 * Lookup failures/timeouts are never cached and evict any stale cached entry for [host].
 */
private suspend fun runSharedLocalLookup(
  host: String,
  url: String,
  nowMs: () -> Long,
  check: suspend (String) -> LocalLookupState,
): LocalLookupState {
  while (true) {
    val existing = localInFlight[host]
    if (existing != null) {
      try {
        return existing.await()
      }
      catch (e: CancellationException) {
        if (!currentCoroutineContext().isActive) throw e
        continue
      }
    }
    val created = CompletableDeferred<LocalLookupState>()
    if (localInFlight.putIfAbsent(host, created) != null) continue
    return try {
      val state = check(url)
      if (state == LocalLookupState.FAILED) {
        localHostCache.remove(host)
      }
      else {
        if (localHostCache.size >= LOCAL_CACHE_MAX) localHostCache.clear()
        localHostCache[host] = CachedLocal(state == LocalLookupState.LOCAL, nowMs() + LOCAL_CACHE_TTL_MS)
      }
      created.complete(state)
      state
    }
    catch (e: Throwable) {
      created.completeExceptionally(e)
      throw e
    }
    finally {
      localInFlight.remove(host, created)
    }
  }
}

/** Tooltip-only resolution: uses the 1-minute cache when valid, else joins/starts one shared lookup. Returns null on failure. */
internal suspend fun resolveLocalPreviewForTooltip(
  url: String,
  nowMs: () -> Long = System::currentTimeMillis,
  check: suspend (String) -> LocalLookupState = ::checkLocalPreview,
): Boolean? {
  knownLocalPreview(url, nowMs())?.let { return it }
  val host = linkHost(url) ?: return false
  return when (runSharedLocalLookup(host, url, nowMs, check)) {
    LocalLookupState.LOCAL -> true
    LocalLookupState.REMOTE -> false
    LocalLookupState.FAILED -> null
  }
}

/**
 * Click/menu resolution: always asks afresh whether [url] resolves to loopback (never returns a cached answer),
 * sharing an in-flight lookup for the same host if one is already running.
 */
internal suspend fun resolveLocalPreviewFresh(
  url: String,
  nowMs: () -> Long = System::currentTimeMillis,
  check: suspend (String) -> LocalLookupState = ::checkLocalPreview,
): LocalLookupState {
  if (isLoopbackUrl(url)) return LocalLookupState.LOCAL
  val host = linkHost(url) ?: return LocalLookupState.REMOTE
  return runSharedLocalLookup(host, url, nowMs, check)
}

/**
 * Decides where a click goes after a fresh DNS check. If the fresh answer disagrees with what the tooltip showed
 * (or the lookup failed), takes the safe way and never opens an agent-accessible shared preview.
 */
internal fun decideLinkAfterFreshCheck(
  url: String,
  tooltipSawLocal: Boolean?,
  fresh: LocalLookupState,
  button: LinkButton,
  modifier: Boolean,
  setting: LinkOpen,
  browser: Boolean,
): LinkTarget {
  if (button == LinkButton.OTHER) return LinkTarget.NOTHING
  if (browserUrl(url) == null) return LinkTarget.NOTHING
  if (!browser) return LinkTarget.SYSTEM
  val freshLocal = fresh == LocalLookupState.LOCAL
  if (tooltipSawLocal == true && !freshLocal) return LinkTarget.SYSTEM
  val effectiveLocal = freshLocal && tooltipSawLocal != false
  return decideLink(url, effectiveLocal, button, modifier, setting, browser)
}

/** Two-line tooltip for a link under the pointer (board LinksAndSize L1). [ways] is empty while local status is not known yet. */
internal data class LinkTooltip(val address: String, val ways: String)

/**
 * Shows the complete validated address for tooltips: keeps `www.`, keeps `http://` when not https, and omits only
 * leading `https://`, without cutting long addresses (board LinksAndSize L1).
 */
internal fun linkDisplayAddress(url: String): String {
  val safe = browserUrl(url) ?: url
  return if (safe.startsWith("https://", ignoreCase = true)) safe.substring(8) else safe
}

internal fun linkTooltip(
  url: String,
  local: Boolean?,
  setting: LinkOpen,
  browser: Boolean,
  mac: Boolean = SystemInfoRt.isMac,
  agentName: String = "the agent",
): LinkTooltip {
  val address = linkDisplayAddress(url)
  if (!browser) return LinkTooltip(address, "Click: system browser")
  if (local == null) return LinkTooltip(address, "")
  val mod = if (mac) "⌘ click" else "Ctrl+click"
  val ways = when {
    local -> "Click: a preview that $agentName can use · $mod: system browser"
    setting == LinkOpen.J3 -> "Click: a tab of j3 · $mod: system browser"
    else -> "Click: system browser · $mod: a tab of j3"
  }
  return LinkTooltip(address, ways)
}

internal enum class LinkMenuAct { SYSTEM, J3, COPY }

internal data class LinkMenuEntry(val act: LinkMenuAct, val words: String, val shortcut: String)

/** Icon name in `icons/j3/browser` for each thread link context menu action (board L1: globe for Open in j3). */
internal fun linkMenuIcon(act: LinkMenuAct): String = when (act) {
  LinkMenuAct.SYSTEM -> "system"
  LinkMenuAct.J3 -> "globe"
  LinkMenuAct.COPY -> "copy"
}

internal fun linkMenuEntries(
  local: Boolean,
  setting: LinkOpen,
  browser: Boolean,
  mac: Boolean = SystemInfoRt.isMac,
  agentName: String = "the agent",
  /** The browser is there, and this Linux wants the user to allow it first: only the menu offers it. */
  asks: Boolean = false,
): List<LinkMenuEntry> {
  if (!browser) {
    return listOfNotNull(
      LinkMenuEntry(LinkMenuAct.SYSTEM, "Open in system browser", "Click"),
      if (asks) LinkMenuEntry(LinkMenuAct.J3, "Open in j3", "") else null,
      LinkMenuEntry(LinkMenuAct.COPY, "Copy address", ""),
    )
  }
  val mod = if (mac) "⌘ click" else "Ctrl+click"
  val j3Words = if (local) "Open preview ($agentName can use)" else "Open in j3"
  val j3First = local || setting == LinkOpen.J3
  return if (j3First) listOf(
    LinkMenuEntry(LinkMenuAct.J3, j3Words, "Click"),
    LinkMenuEntry(LinkMenuAct.SYSTEM, "Open in system browser", mod),
    LinkMenuEntry(LinkMenuAct.COPY, "Copy address", ""),
  )
  else listOf(
    LinkMenuEntry(LinkMenuAct.SYSTEM, "Open in system browser", "Click"),
    LinkMenuEntry(LinkMenuAct.J3, j3Words, mod),
    LinkMenuEntry(LinkMenuAct.COPY, "Copy address", ""),
  )
}

/** Existing private (`takenOver && userOnly`) user web tab of [threadId] already showing [url], or null. */
internal fun findExistingUserTab(files: List<VirtualFile>, threadId: String, url: String): BrowserTabFile? =
  files.filterIsInstance<BrowserTabFile>().firstOrNull {
    it.threadId == threadId && !it.agentCreated && it.local == null && it.takenOver && it.userOnly && it.currentAddress == url
  }

/**
 * Testable core of [openUserLink]: reuses an existing private tab if present; otherwise opens a new user-only tab and,
 * if the engine fails to create a live page, closes the empty tab and opens [url] in the system browser once.
 */
internal fun openUserLinkWith(
  url: String,
  enabled: Boolean,
  existing: BrowserTabFile?,
  openExisting: (BrowserTabFile) -> Unit,
  openTab: (onStartupFailure: () -> Unit) -> BrowserTabFile?,
  isLive: (String) -> Boolean,
  closeTab: (BrowserTabFile) -> Unit,
  browse: (String) -> Unit,
) {
  if (!enabled) {
    browse(url)
    return
  }
  if (existing != null) {
    openExisting(existing)
    return
  }
  val fellBack = AtomicBoolean(false)
  var created: BrowserTabFile? = null
  fun fallbackOnce() {
    if (!fellBack.compareAndSet(false, true)) return
    created?.let(closeTab)
    browse(url)
  }
  val opened = openTab(::fallbackOnce)
  created = opened
  if (opened == null || !isLive(opened.tabId)) fallbackOnce()
}

/**
 * Opens [address] in j3's browser as a user-only tab of [threadId] (#129 L2): reuses an existing private user tab
 * with the same address, else opens a new one in front. Falls back to the system browser once if the tab cannot be made.
 */
internal fun openUserLink(project: Project, threadId: String, address: String) {
  val url = browserUrl(address) ?: return
  if (project.isDisposed) {
    BrowserUtil.browse(url)
    return
  }
  val manager = FileEditorManager.getInstance(project)
  val owner = newTabOwner(threadId)
  openUserLinkWith(
    url = url,
    enabled = browserEnabled(),
    existing = findExistingUserTab(manager.openFiles.toList(), owner, url),
    openExisting = { manager.openFile(it, true) },
    openTab = { onFail ->
      openBrowserTab(project, owner, url, agentCreated = false, takenOver = true, offered = false, userOnly = true, onStartupFailure = onFail)
    },
    isLive = { browserViewOf(it) != null },
    closeTab = { if (!project.isDisposed) manager.closeFile(it) },
    browse = { BrowserUtil.browse(it) },
  )
}

/** Component and local coordinates captured at the moment the user right-clicks a link (#129). */
internal data class MenuAnchor(val component: Component, val x: Int, val y: Int)

/** Captures the current pointer position relative to the active window right when the user right-clicks. */
internal fun captureMenuAnchor(): MenuAnchor? {
  val pointer = MouseInfo.getPointerInfo()?.location ?: return null
  val frame = com.intellij.openapi.wm.IdeFocusManager.getGlobalInstance().lastFocusedFrame?.component ?: return null
  val point = java.awt.Point(pointer)
  SwingUtilities.convertPointFromScreen(point, frame)
  return MenuAnchor(frame, point.x, point.y)
}

/** Builds the context menu of a link in a thread (board LinksAndSize L1) using j3's quiet Kit menu chrome and separator. */
internal fun threadLinkMenu(
  entries: List<LinkMenuEntry>,
  onAct: (LinkMenuAct) -> Unit,
): JPopupMenu {
  val menu = dressed(JPopupMenu())
  val copyIdx = entries.indexOfFirst { it.act == LinkMenuAct.COPY }
  for ((index, entry) in entries.withIndex()) {
    if (index == copyIdx && index > 0) menu.add(MenuLine())
    menu.add(menuRow(entry.words, linkMenuIcon(entry.act), entry.shortcut) { onAct(entry.act) })
  }
  return menu
}

/** Shows the context menu of a link in a thread at [anchor] (captured at right-click time, before any async DNS lookup). */
internal fun showThreadLinkMenu(
  entries: List<LinkMenuEntry>,
  anchor: MenuAnchor? = captureMenuAnchor(),
  onAct: (LinkMenuAct) -> Unit,
) {
  val at = anchor ?: return
  if (!at.component.isShowing) return
  val menu = threadLinkMenu(entries, onAct)
  menu.show(at.component, at.x, at.y)
}
