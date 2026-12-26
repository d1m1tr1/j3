package j3.ui.web

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.vfs.VirtualFile
import j3.settings.LinkOpen
import java.awt.MouseInfo
import java.net.URI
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

/** Fast synchronous check for loopback hostnames, used for tooltips and menus without DNS lookups. */
internal fun isLoopbackUrl(url: String): Boolean {
  val safe = browserUrl(url) ?: return false
  val host = runCatching { URI(safe).host?.removeSuffix(".") }.getOrNull().orEmpty()
  return loopbackName(host)
}

/** Two-line tooltip for a link under the pointer (board LinksAndSize L1). */
internal data class LinkTooltip(val address: String, val ways: String)

private const val LINK_TIP_MAX = 160

internal fun linkDisplayAddress(url: String): String {
  val text = addressText(url, null).let { it.before + it.strong + it.after }.ifBlank { url }
  return if (text.length <= LINK_TIP_MAX) text else text.take(LINK_TIP_MAX - 1) + "…"
}

internal fun linkTooltip(
  url: String,
  local: Boolean,
  setting: LinkOpen,
  browser: Boolean,
  mac: Boolean = SystemInfoRt.isMac,
): LinkTooltip {
  val address = linkDisplayAddress(url)
  if (!browser) return LinkTooltip(address, "Click: system browser")
  val mod = if (mac) "⌘ click" else "Ctrl+click"
  val j3First = local || setting == LinkOpen.J3
  val ways = if (j3First) "Click: a tab of j3 · $mod: system browser"
             else "Click: system browser · $mod: a tab of j3"
  return LinkTooltip(address, ways)
}

internal enum class LinkMenuAct { SYSTEM, J3, COPY }

internal data class LinkMenuEntry(val act: LinkMenuAct, val words: String, val shortcut: String)

internal fun linkMenuEntries(
  local: Boolean,
  setting: LinkOpen,
  browser: Boolean,
  mac: Boolean = SystemInfoRt.isMac,
): List<LinkMenuEntry> {
  if (!browser) {
    return listOf(
      LinkMenuEntry(LinkMenuAct.SYSTEM, "Open in system browser", "Click"),
      LinkMenuEntry(LinkMenuAct.COPY, "Copy address", ""),
    )
  }
  val mod = if (mac) "⌘ click" else "Ctrl+click"
  val j3First = local || setting == LinkOpen.J3
  return if (j3First) listOf(
    LinkMenuEntry(LinkMenuAct.J3, "Open in j3", "Click"),
    LinkMenuEntry(LinkMenuAct.SYSTEM, "Open in system browser", mod),
    LinkMenuEntry(LinkMenuAct.COPY, "Copy address", ""),
  )
  else listOf(
    LinkMenuEntry(LinkMenuAct.SYSTEM, "Open in system browser", "Click"),
    LinkMenuEntry(LinkMenuAct.J3, "Open in j3", mod),
    LinkMenuEntry(LinkMenuAct.COPY, "Copy address", ""),
  )
}

/** Existing user web tab of [threadId] already showing [url], or null. */
internal fun findExistingUserTab(files: List<VirtualFile>, threadId: String, url: String): BrowserTabFile? =
  files.filterIsInstance<BrowserTabFile>().firstOrNull {
    it.threadId == threadId && !it.agentCreated && it.local == null && it.currentAddress == url
  }

/**
 * Opens [address] in j3's browser as a user-only tab of [threadId] (#129 L2): reuses an existing user tab
 * with the same address, else opens a new one in front. Falls back to the system browser if the tab cannot be made.
 */
internal fun openUserLink(project: Project, threadId: String, address: String) {
  val url = browserUrl(address) ?: return
  if (project.isDisposed || !browserEnabled()) {
    BrowserUtil.browse(url)
    return
  }
  val manager = FileEditorManager.getInstance(project)
  val existing = findExistingUserTab(manager.openFiles.toList(), threadId, url)
  if (existing != null) {
    manager.openFile(existing, true)
    return
  }
  val owner = newTabOwner(threadId)
  val opened = openBrowserTab(project, owner, url, agentCreated = false, takenOver = true, offered = false, userOnly = true)
  if (opened == null) BrowserUtil.browse(url)
}

/** Shows the context menu of a link in a thread at the current pointer location (board LinksAndSize L1). */
internal fun showThreadLinkMenu(
  entries: List<LinkMenuEntry>,
  onAct: (LinkMenuAct) -> Unit,
) {
  val menu = JPopupMenu().apply {
    background = j3.ui.kit.KitSwing.color(j3.ui.kit.KitColor.SurfaceIsland)
    border = javax.swing.BorderFactory.createCompoundBorder(
      javax.swing.BorderFactory.createLineBorder(j3.ui.kit.KitSwing.color(j3.ui.kit.KitColor.Border)),
      com.intellij.util.ui.JBUI.Borders.empty(4),
    )
  }
  val copyIdx = entries.indexOfFirst { it.act == LinkMenuAct.COPY }
  for ((index, entry) in entries.withIndex()) {
    if (index == copyIdx && index > 0) menu.addSeparator()
    val icon = when (entry.act) {
      LinkMenuAct.SYSTEM -> "system"
      LinkMenuAct.J3 -> "plus"
      LinkMenuAct.COPY -> "copy"
    }
    menu.add(menuRow(entry.words, icon, entry.shortcut) { onAct(entry.act) })
  }
  val pointer = MouseInfo.getPointerInfo()?.location ?: return
  val frame = com.intellij.openapi.wm.IdeFocusManager.getGlobalInstance().lastFocusedFrame?.component ?: return
  val point = java.awt.Point(pointer)
  SwingUtilities.convertPointFromScreen(point, frame)
  menu.show(frame, point.x, point.y)
}
