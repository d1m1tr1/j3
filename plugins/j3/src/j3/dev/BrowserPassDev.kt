package j3.dev

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.project.Project
import com.intellij.ui.tabs.impl.JBTabsImpl
import com.intellij.ui.tabs.impl.TabLabel
import com.intellij.util.ui.UIUtil
import j3.J3Paths
import j3.browser.WebCommand
import j3.sessions.ThreadSessions
import j3.talk.BrowserGate
import j3.ui.chat.ThreadFiles
import j3.ui.chat.ThreadTabLines
import j3.ui.web.BrowserControl
import j3.ui.web.BrowserTabFile
import j3.ui.web.ThreadButton
import j3.ui.web.browserCall
import j3.ui.web.browserViewOf
import j3.ui.web.openBrowserTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.util.UUID
import javax.imageio.ImageIO

private suspend fun until(what: String, seconds: Int = 20, done: suspend () -> Boolean) {
  check(withTimeoutOrNull(seconds * 1000L) { while (!done()) delay(60); true } == true) { what }
}

/**
 * browser-pass: the thread of a browser tab on real tabs (#94, B6), and a click of the agent on a page that is scrolled (#105). A Replay thread
 * works, and "its agent" uses the tab by the calls that the tools use. The pages are of a server of the run on loopback. [picture] draws the window.
 */
internal suspend fun browserPass(project: Project, picture: suspend (String) -> Unit): String {
  val sessions = ThreadSessions.getInstance()
  val store = sessions.store
  val said = ArrayList<String>()
  var step = "threads"
  val made = ArrayList<String>()
  val tabs = ArrayList<BrowserTabFile>()
  val manager = FileEditorManager.getInstance(project)
  fun new(title: String) = store.create(J3Paths.workspace().toString(), j3.agents.AgentDefinitions.replay.id, j3.agents.replay.ReplayAgent.SLOW, title).id.also { made += it }
  suspend fun <T> ui(action: suspend () -> T): T = withContext(Dispatchers.EDT) { action() }
  fun row(): List<JBTabsImpl> = FileEditorManagerEx.getInstanceEx(project).windows.mapNotNull { it.tabbedPane.tabs as? JBTabsImpl }
  fun label(file: Any): TabLabel? = row().firstNotNullOfOrNull { all -> all.tabs.firstOrNull { it.`object` === file }?.let(all::getTabLabel) }
  fun mark(file: BrowserTabFile) = manager.getEditors(file).firstOrNull()?.component?.let { UIUtil.uiTraverser(it).filterIsInstance<ThreadButton>().firstOrNull() }
  try {
    val cart = new("Round the cart totals")
    val release = new("Plan the release")
    store.setLabel(cart, j3.ui.LABELS.first())
    ui { for (id in listOf(release, cart)) manager.openFile(project.service<ThreadFiles>().file(id), true) }
    return LocalPages("pass").use { pages ->
      pages.start()
      coroutineScope {
        step = "working"
        val work = launch(Dispatchers.Default) { sessions.get(cart).send("talk-long") }
        until("the turn runs") { store.get(cart)?.state == j3.threads.ThreadState.WORKING }
        step = "tabs"
        suspend fun tab(path: String, title: String) = ui { checkNotNull(openBrowserTab(project, cart, pages.base + path, offered = true)).also { tabs += it } }.also { until("the page $path") { it.caption == title } }
        val other = tab("other", "Separate")
        val far = tab("far", "Far")
        val gate = BrowserGate { _, _ -> true }
        suspend fun call(op: String, command: WebCommand) = browserCall(cart, op, far.tabId, command, gate) { true }
        step = "scrolled-click"
        val outline = call("read", WebCommand.Read).text
        fun ref(name: String) = outline.lineSequence().first { it.endsWith("] button $name") }.substringAfter('[').substringBefore(']')
        val covered = call("click", WebCommand.Click(ref("Under a cover")))
        check(covered.error && far.caption != "Unexpected") { "covered" }
        // The page is scrolled by now. The words of this button are an element of their own.
        check(!call("click", WebCommand.Click(ref("Far away"))).error) { "refused" }
        until("the click arrived") { far.caption == "FarClicked" }
        said += "scrolledClick=true coveredRefused=true"

        step = "works"
        until("the dot") { far.seen?.mark?.works == true }
        delay(600)
        ui {
          val tabLabel = checkNotNull(label(far))
          val icon = tabLabel.info.icon
          said += "icon=${icon?.javaClass?.simpleName} tip=${tabLabel.info.tooltipHtmlText.toString().let { "Round the cart totals" in it && "Replay works in this tab" in it }}"
          said += "name='${tabLabel.accessibleContext.accessibleName}'"
          val splitters = FileEditorManagerEx.getInstanceEx(project).splitters
          said += "markWidth=${mark(far)?.run { "$width of $preferredSize drawn=${drawn(getFontMetrics(font))}" }}"
          said += "lines=${project.service<ThreadTabLines>().lines(splitters).size}"
        }
        picture("browser-pass-works")

        step = "menu"
        ui {
          // On the tab that is not in front.
          val tabLabel = checkNotNull(label(other))
          val context = DataManager.getInstance().getDataContext(tabLabel)
          check(context.getData(CommonDataKeys.VIRTUAL_FILE) === other) { "the menu is about another tab" }
          val group = ActionManager.getInstance().getAction("EditorTabPopupMenu") as ActionGroup
          val popup = ActionManager.getInstance().createActionPopupMenu("EditorTabPopup", group)
          popup.setTargetComponent(tabLabel)
          popup.component.show(tabLabel, 8, tabLabel.height)
        }
        delay(900)
        ui {
          val menu = checkNotNull(javax.swing.MenuSelectionManager.defaultManager().selectedPath.firstOrNull()?.component as? javax.swing.JPopupMenu)
          said += "menu=" + menu.components.filterIsInstance<javax.swing.JMenuItem>().take(12).joinToString("|") { it.text.orEmpty() + if (it.isEnabled) "" else "(dim)" }
          val image = BufferedImage(menu.width * 2, menu.height * 2, BufferedImage.TYPE_INT_RGB)
          val g = image.createGraphics()
          g.scale(2.0, 2.0)
          menu.printAll(g)
          g.dispose()
          ImageIO.write(image, "png", J3Paths.home().resolve("dev-browser-pass-menu.png").toFile())
          javax.swing.MenuSelectionManager.defaultManager().clearSelectedPath()
        }
        ui {
          val action = ActionManager.getInstance().getAction("j3.BrowserTab.Reload")
          val event = AnActionEvent.createEvent(DataManager.getInstance().getDataContext(checkNotNull(label(other))), null, "EditorTabPopup", ActionUiKind.POPUP, null)
          val asked = pages.asked.count { it == "other" }
          action.update(event)
          check(event.presentation.isEnabledAndVisible) { "Reload is off" }
          action.actionPerformed(event)
          until("Reload loads the clicked tab") { pages.asked.count { it == "other" } > asked }
        }
        said += "reloadsClicked=true"

        step = "take-over"
        ui { checkNotNull(browserViewOf(far.tabId)).takeOver() }
        until("the dot goes") { far.seen.let { it?.mark?.works == false && it.user } }
        delay(400)
        picture("browser-pass-user")
        ui { checkNotNull(browserViewOf(far.tabId)).resume() }
        check(browserViewOf(far.tabId)?.state?.value?.control == BrowserControl.NONE) { "resume" }

        step = "other-thread"
        ui {
          manager.openFile(project.service<ThreadFiles>().file(release), true)
          delay(900)
          manager.openFile(far, true)
        }
        until("the mark says another thread") { ui { mark(far)?.tip.orEmpty().startsWith("Another thread.") } }
        delay(400)
        picture("browser-pass-other")
        ui { mark(far)?.doClick() }
        until("a press goes to the thread") { ui { manager.selectedFiles.firstOrNull() === project.service<ThreadFiles>().file(cart) } }
        said += "pressGoesToThread=true"

        step = "end-of-turn"
        ui { manager.openFile(far, true) }
        check(!call("read", WebCommand.Read).error)
        until("the dot again") { far.seen?.mark?.works == true }
        sessions.get(cart).stop()
        until("the dot goes with the turn") { far.seen?.mark?.works == false }
        work.join()
        said += "dotEndsWithTurn=true"

        step = "deleted"
        sessions.closeAndDelete(cart)?.join()
        until("no thread") { far.seen.let { it != null && it.mark == null } }
        delay(400)
        picture("browser-pass-deleted")
        said += "deleted='${ui { mark(far)?.tip }}' tabs=${ui { manager.openFiles.count { it is BrowserTabFile } }}"
        said.joinToString(" ")
      }
    }
  }
  catch (e: Exception) {
    rethrowControlFlowException(e)
    return "failed=$step ${e.message?.lineSequence()?.first()?.take(160)} after: ${said.joinToString(" ")}"
  }
  finally {
    withContext(NonCancellable) {
      ui { for (tab in tabs) manager.closeFile(tab) }
      for (id in made) if (store.get(id) != null) {
        ui { project.service<ThreadFiles>().close(id) }
        sessions.closeAndDelete(id)?.join()
      }
    }
  }
}

/**
 * tooltip-edge: a row at the lower edge of a low window with a long path, the pointer at rest on it (#106). The pointer is made of events: that of
 * the user stays where it is. It looks at the window for four seconds, and says how often the tooltip came or went.
 */
internal suspend fun tooltipEdge(): String = withContext(Dispatchers.EDT) {
  val path = "docs/superpowers/plans/" + "a-long-name-".repeat(3) + UUID.randomUUID().toString().take(4) + ".md"
  val panel = j3.ui.j3ComposePanel { j3.ui.kit.KitTooltip(path) { Box(Modifier.fillMaxSize()) } }
  val window = javax.swing.JDialog(null as java.awt.Frame?, "j3 dev tooltip").apply {
    focusableWindowState = false
    contentPane.add(panel)
    contentPane.preferredSize = java.awt.Dimension(460, 90)
    pack()
    setLocationRelativeTo(null)
    isVisible = true
  }
  try {
    delay(1200)
    fun shot() = BufferedImage(panel.width, panel.height, BufferedImage.TYPE_INT_RGB).also { val g = it.createGraphics(); panel.paint(g); g.dispose() }
    val empty = shot()
    val at = java.awt.Point(230, panel.height - 8)
    val target = javax.swing.SwingUtilities.getDeepestComponentAt(panel, at.x, at.y)
    val there = javax.swing.SwingUtilities.convertPoint(panel, at, target)
    for (id in listOf(MouseEvent.MOUSE_ENTERED, MouseEvent.MOUSE_MOVED)) target.dispatchEvent(MouseEvent(target, id, System.currentTimeMillis(), 0, there.x, there.y, 0, false))
    delay(1500)
    fun differs(image: BufferedImage) = (0 until image.width).sumOf { x -> (0 until image.height).count { y -> image.getRGB(x, y) != empty.getRGB(x, y) } }
    var shown = 0
    var changes = 0
    var before: Boolean? = null
    var last = empty
    repeat(40) {
      last = shot()
      val now = differs(last) > 500
      if (now) shown++
      if (before != null && before != now) changes++
      before = now
      delay(100)
    }
    ImageIO.write(last, "png", J3Paths.home().resolve("dev-tooltip-edge.png").toFile())
    "shown=$shown of 40 changes=$changes underPointer=${last.getRGB(at.x, at.y) != empty.getRGB(at.x, at.y)}"
  }
  finally {
    window.dispose()
  }
}
