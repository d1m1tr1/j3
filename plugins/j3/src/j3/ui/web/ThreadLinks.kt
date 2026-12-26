package j3.ui.web

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.vfs.VirtualFile
import j3.settings.LinkOpen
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

private const val LOCAL_CACHE_MAX = 256
private val localHostCache = ConcurrentHashMap<String, Boolean>()

private fun linkHost(url: String): String? {
  val safe = browserUrl(url) ?: return null
  return runCatching { URI(safe).host?.removeSuffix(".")?.lowercase() }.getOrNull()?.takeIf { it.isNotEmpty() }
}

/**
 * Returns whether [url] is already known to resolve to a local preview (`true`/`false`), or `null` when DNS has not
 * answered yet. Loopback spellings answer `true` immediately without network I/O.
 */
internal fun knownLocalPreview(url: String): Boolean? {
  if (isLoopbackUrl(url)) return true
  val host = linkHost(url) ?: return false
  return localHostCache[host]
}

/** Resolves whether [url] leads to this computer using the single [localPreview] decision, caching the host result. */
internal suspend fun resolveLocalPreview(url: String): Boolean {
  knownLocalPreview(url)?.let { return it }
  val host = linkHost(url) ?: return false
  val result = localPreview(url)
  if (localHostCache.size >= LOCAL_CACHE_MAX) localHostCache.clear()
  localHostCache[host] = result
  return result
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
): List<LinkMenuEntry> {
  if (!browser) {
    return listOf(
      LinkMenuEntry(LinkMenuAct.SYSTEM, "Open in system browser", "Click"),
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

/** Builds the context menu of a link in a thread (board LinksAndSize L1). */
internal fun threadLinkMenu(
  entries: List<LinkMenuEntry>,
  onAct: (LinkMenuAct) -> Unit,
): JPopupMenu {
  val menu = JPopupMenu().apply {
    background = j3.ui.kit.KitSwing.color(j3.ui.kit.KitColor.SurfaceIsland)
    border = javax.swing.BorderFactory.createCompoundBorder(
      javax.swing.BorderFactory.createLineBorder(j3.ui.kit.KitSwing.color(j3.ui.kit.KitColor.Border)),
      com.intellij.util.ui.JBUI.Borders.empty(j3.ui.kit.KitSpace.s1),
    )
  }
  val copyIdx = entries.indexOfFirst { it.act == LinkMenuAct.COPY }
  for ((index, entry) in entries.withIndex()) {
    if (index == copyIdx && index > 0) menu.addSeparator()
    menu.add(menuRow(entry.words, linkMenuIcon(entry.act), entry.shortcut) { onAct(entry.act) })
  }
  return menu
}

/** Shows the context menu of a link in a thread at the current pointer location (board LinksAndSize L1). */
internal fun showThreadLinkMenu(
  entries: List<LinkMenuEntry>,
  onAct: (LinkMenuAct) -> Unit,
) {
  val menu = threadLinkMenu(entries, onAct)
  val pointer = MouseInfo.getPointerInfo()?.location ?: return
  val frame = com.intellij.openapi.wm.IdeFocusManager.getGlobalInstance().lastFocusedFrame?.component ?: return
  val point = java.awt.Point(pointer)
  SwingUtilities.convertPointFromScreen(point, frame)
  menu.show(frame, point.x, point.y)
}
