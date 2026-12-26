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
import j3.threads.J3Thread
import java.awt.datatransfer.StringSelection

/** What the rows of a tab ask of the app around them. A seam for tests. The strings but [copy]'s are ids of a thread or of a tab. */
internal class BrowserTabHost(
  val thread: (String) -> J3Thread?, val live: (tab: String) -> Boolean, val reload: (tab: String) -> Unit, val newTab: (tab: String) -> Unit,
  val openThread: (String) -> Unit, val files: () -> List<VirtualFile>, val close: (VirtualFile) -> Unit, val copy: (String) -> Unit,
)

private fun appHost(project: Project) = BrowserTabHost(
  thread = ::threadThere,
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
    val noThread = !hasThread(tab.threadId)
    return when (this) {
      THREAD -> {
        val mark = if (noThread) null else threadMark(host.thread(tab.threadId), tab.threadId, works = false)
        TabRowLook(browserWord("tab.thread"), mark != null, threadMarkTip(mark, "", noThread))
      }
      NEW -> TabRowLook(browserWord("menu.new"), live)
      RELOAD -> TabRowLook(browserWord("menu.reload"), live && tab.currentAddress.isNotBlank())
      COPY -> TabRowLook(browserWord(if (tab.local != null) "menu.copy.path" else "menu.copy.address"), tab.currentAddress.isNotBlank())
      CLOSE_ALL -> TabRowLook(browserWord("tab.close.thread"), !noThread)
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

/** The owner id for a user-opened browser tab when [frontThreadId] is in front (or none). */
internal fun newTabOwner(frontThreadId: String?): String = frontThreadId?.takeIf(::hasThread) ?: NO_THREAD_OWNER

/** The entries shown by the `+` button at the end of editor tabs (#124, N1). */
internal enum class TabsAddKind { THREAD, BROWSER }

internal fun tabsAddEntries(browserEnabled: Boolean): List<TabsAddKind> =
  if (browserEnabled) listOf(TabsAddKind.THREAD, TabsAddKind.BROWSER) else listOf(TabsAddKind.THREAD)

/** Whether an invocation came from a keyboard shortcut or key-promotion probe rather than an explicit menu/toolbar click. */
internal fun isKeyboardInvocation(inputEvent: java.awt.event.InputEvent?, place: String): Boolean =
  inputEvent is java.awt.event.KeyEvent ||
    place == com.intellij.openapi.actionSystem.ActionPlaces.KEYBOARD_SHORTCUT ||
    place == "j3.keys"

/** Terminal exclusion applies only to keyboard shortcuts; menu invocations stay available with terminal focus (#124). */
internal fun allowsNewBrowserTabHere(
  context: com.intellij.openapi.actionSystem.DataContext,
  inputEvent: java.awt.event.InputEvent?,
  place: String,
): Boolean = !isKeyboardInvocation(inputEvent, place) || j3.ui.focusKind(context) != j3.ui.FocusKind.TERMINAL

/** An empty tab in the user's hands, or the question that this Linux wants first. */
private fun newBrowserTab(project: Project, controller: j3.ui.ThreadsController) {
  if (browserEnabled()) openBrowserTab(project, newTabOwner(controller.frontNow()?.threadId), address = "", agentCreated = false, takenOver = true, userOnly = true)
  else BrowserPermission.get().ask(project)
}

/** Opens an empty browser tab owned by the thread in front, or by no thread; starts in the user's hands (#124). */
internal class NewBrowserTabAction : j3.ui.J3WindowAction() {
  override fun shown(e: AnActionEvent): Boolean = browserEnabled() || browserAllow().offers
  override fun here(e: AnActionEvent): Boolean = allowsNewBrowserTabHere(e.dataContext, e.inputEvent, e.place)
  override fun enabled(controller: j3.ui.ThreadsController): Boolean = browserEnabled() || browserAllow().offers
  override fun look(e: AnActionEvent) {
    e.presentation.icon = WebTabIcon(works = false)
  }

  override fun perform(project: Project, controller: j3.ui.ThreadsController) {
    newBrowserTab(project, controller)
  }
}

/** The `+` button at the end of the editor tabs (#124, N1): opens New thread or New browser tab. */
internal class EditorTabsAddAction : DumbAwareAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    val visible = e.project?.takeUnless { it.isDisposed }?.let { j3.workspace.J3Workspace.isWorkspace(it) } == true
    e.presentation.isEnabledAndVisible = visible
    if (!visible) return
    e.presentation.setText("New Tab", false)
    e.presentation.icon = BrowserIcons.of("plus")
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project?.takeUnless { it.isDisposed } ?: return
    val controller = project.service<j3.ui.ThreadsController>()
    val entries = tabsAddEntries(browserEnabled() || browserAllow().offers)
    val group = com.intellij.openapi.actionSystem.DefaultActionGroup()
    val manager = com.intellij.openapi.actionSystem.ActionManager.getInstance()
    for (entry in entries) {
      val (text, icon, actionId) = when (entry) {
        TabsAddKind.THREAD -> Triple(browserWord("tabs.add.thread"), BrowserIcons.of("thread"), "j3.NewThread")
        TabsAddKind.BROWSER -> Triple(browserWord("tabs.add.browser"), WebTabIcon(works = false), "j3.NewBrowserTab")
      }
      group.add(object : DumbAwareAction(text, null, icon), j3.ui.RowIcon {
        override val rowIcon: javax.swing.Icon = icon

        init {
          manager.getAction(actionId)?.let { copyShortcutFrom(it) }
        }

        override fun actionPerformed(ev: AnActionEvent) {
          when (entry) {
            TabsAddKind.THREAD -> controller.actions.newThread()
            TabsAddKind.BROWSER -> newBrowserTab(project, controller)
          }
        }
      })
    }
    val popup = j3.ui.selectPopup(null, group, e.dataContext, icons = true)
    val input = e.inputEvent?.component
    if (input != null && input.isShowing) popup.showUnderneathOf(input)
    else popup.showCenteredInCurrentWindow(project)
  }
}
