package j3.ui.web

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import j3.sessions.ThreadSessions
import j3.threads.J3Thread
import java.awt.datatransfer.StringSelection

/** What the rows of a tab ask of the app around them. A seam for tests. The strings but [copy]'s are ids of a thread or of a tab. */
internal class BrowserTabHost(
  val thread: (String) -> J3Thread?, val live: (tab: String) -> Boolean, val reload: (tab: String) -> Unit, val newTab: (tab: String) -> Unit,
  val openThread: (String) -> Unit, val files: () -> List<VirtualFile>, val close: (VirtualFile) -> Unit, val copy: (String) -> Unit,
)

private fun appHost(project: Project) = BrowserTabHost(
  thread = { ThreadSessions.getInstance().store.get(it) },
  live = { browserViewOf(it) != null },
  reload = { browserViewOf(it)?.reload() },
  newTab = { browserViewOf(it)?.newTab() },
  openThread = { project.service<j3.ui.ThreadsController>().actions.open(it) },
  files = { FileEditorManager.getInstance(project).openFiles.toList() },
  close = { FileEditorManager.getInstance(project).closeFile(it) },
  copy = { CopyPasteManager.getInstance().setContents(StringSelection(it)) },
)

/** How a row looks for the tab that was clicked. */
internal data class TabRowLook(val words: String, val enabled: Boolean, val tip: String? = null)

/** The rows of its own in the menu of a browser tab. [icon] is a name of `icons/j3/browser`. */
internal enum class TabRow(val icon: String?) {
  THREAD("thread"), NEW("plus"), RELOAD("reload"), COPY("copy"), CLOSE_ALL(null);

  /** Null for every other kind of tab: the row is hidden there. */
  fun look(file: VirtualFile?, host: BrowserTabHost): TabRowLook? {
    val tab = file as? BrowserTabFile ?: return null
    val live = host.live(tab.tabId)
    return when (this) {
      THREAD -> threadMark(host.thread(tab.threadId), tab.threadId, works = false).let { TabRowLook(browserWord("tab.thread"), it != null, threadMarkTip(it, "")) }
      NEW -> TabRowLook(browserWord("menu.new"), live)
      RELOAD -> TabRowLook(browserWord("menu.reload"), live && tab.currentAddress.isNotBlank())
      COPY -> TabRowLook(browserWord(if (tab.local != null) "menu.copy.path" else "menu.copy.address"), tab.currentAddress.isNotBlank())
      CLOSE_ALL -> TabRowLook(browserWord("tab.close.thread"), true)
    }
  }

  fun press(file: VirtualFile?, host: BrowserTabHost) {
    if (look(file, host)?.enabled != true) return
    val tab = file as BrowserTabFile
    when (this) {
      THREAD -> host.openThread(tab.threadId)
      NEW -> host.newTab(tab.tabId)
      RELOAD -> host.reload(tab.tabId)
      COPY -> host.copy(localPagePath(tab.currentAddress, tab.local != null) ?: tab.currentAddress)
      // In every split, and pages from files too.
      CLOSE_ALL -> host.files().filter { it is BrowserTabFile && it.threadId == tab.threadId }.forEach(host.close)
    }
  }
}

/** [row] is about the tab that was clicked, which the menu names as its file, never about the one in front. */
internal abstract class BrowserTabAction(private val row: TabRow) : DumbAwareAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    val look = e.project?.takeUnless { it.isDisposed }?.let { row.look(e.getData(CommonDataKeys.VIRTUAL_FILE), appHost(it)) }
    e.presentation.isVisible = look != null
    e.presentation.isEnabled = look?.enabled == true
    if (look == null) return
    e.presentation.setText(look.words, false)
    e.presentation.icon = row.icon?.let(BrowserIcons::of)
    e.presentation.description = look.tip
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project?.takeUnless { it.isDisposed } ?: return
    row.press(e.getData(CommonDataKeys.VIRTUAL_FILE), appHost(project))
  }
}

internal class GoToTabThreadAction : BrowserTabAction(TabRow.THREAD)
internal class NewTabAction : BrowserTabAction(TabRow.NEW)
internal class ReloadTabAction : BrowserTabAction(TabRow.RELOAD)
internal class CopyTabAddressAction : BrowserTabAction(TabRow.COPY)
internal class CloseThreadTabsAction : BrowserTabAction(TabRow.CLOSE_ALL)
