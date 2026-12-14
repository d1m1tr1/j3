package j3.dev

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.util.ui.UIUtil
import j3.J3Paths
import j3.projects.J3Projects
import j3.projects.RemovalResult
import j3.projects.RemovedProjects
import j3.sessions.ThreadSessions
import j3.threads.ThreadState
import j3.workspaces.DEFAULT_ID
import j3.workspaces.WorkspacesService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/*
 * The dev command of part 45 (issue #10), `p45 remove-project`: dev home only, Replay threads only, one line at its end.
 */

/** The folders of the run: outside the j3 home, as a project of a workspace must be. */
private val P45_ROOT: Path = Path.of("/tmp", "j3-p45")

/** Draws the dialog [dialog], not shown, to `p45-<name>.png` in the dev home, and closes it. Says its size and buttons. */
private fun drawDialog(dialog: DialogWrapper, name: String): String {
  val root = dialog.rootPane
  dialog.window.pack()
  UIUtil.uiTraverser(root).forEach { it.doLayout() }
  val image = BufferedImage(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), BufferedImage.TYPE_INT_RGB)
  image.createGraphics().also { root.paint(it) }.dispose()
  ImageIO.write(image, "png", J3Paths.home().resolve("p45-$name.png").toFile())
  val focus = dialog.preferredFocusedComponent as? javax.swing.JButton
  val buttons = UIUtil.uiTraverser(root).filter(javax.swing.JButton::class.java).map { it.text + (if (it.isDefaultButton) "*" else "") }.toList()
  dialog.close(DialogWrapper.CANCEL_EXIT_CODE)
  return "$name=${image.width}x${image.height} buttons=$buttons focus=${focus?.text}"
}

/**
 * `p45 remove-project` (issue #10, drawing `RemoveProject.png`): in the dev home only, makes the projects `shop` (12
 * Replay threads, two of them with a worktree folder of their own) and `web` in Default and in a workspace of its own,
 * then in J3 Light and J3 Dark draws the project menu on `Remove from j3`, the menu of the Files top row, the question
 * (clean-up off and on), the refusal (a thread at work, a command), the line with Undo and the bar of a link
 * (`p45-<frame>-<light|dark>.png`). In J3 Light it also removes `shop` and checks the lists, the files and the roots,
 * presses Undo and checks again, removes it once more and adds the folder again. No agent is started; what it made is
 * taken back at its end, the threads by `dev-clean`.
 */
@OptIn(ExperimentalPathApi::class)
internal suspend fun p45RemoveProject(project: Project, remember: (String) -> Unit, filesTab: suspend () -> j3.ui.right.FilesTab?, frame: suspend (String) -> Unit): String {
  val store = ThreadSessions.getInstance().store
  val service = WorkspacesService.getInstance()
  val controller = project.service<j3.ui.ThreadsController>()
  val shop = P45_ROOT.resolve("shop").toString()
  val web = P45_ROOT.resolve("web").toString()
  val said = ArrayList<String>()
  var work: String? = null
  suspend fun <T> ui(block: suspend () -> T): T = withContext(Dispatchers.EDT) { block() }
  suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
  fun shopThreads() = store.list().filter { it.projectPath == shop }
  try {
    val made = io {
      Files.createDirectories(Path.of(shop))
      Files.createDirectories(Path.of(web))
      J3Projects().add(shop)
      J3Projects().add(web)
      service.addProject(DEFAULT_ID, shop)
      service.addProject(DEFAULT_ID, web)
      work = service.store.create("P45 Work").id
      service.addProject(work!!, shop)
      service.reload()
      val titles = listOf("Fix the price feed") + (2..12).map { "Shop task $it" }
      titles.mapIndexed { index, title ->
        val thread = store.create(shop, "replay", null, title)
        remember(thread.id)
        if (index in 1..2) {
          val tree = P45_ROOT.resolve("wt-$index")
          Files.createDirectories(tree)
          store.update(thread.id) { it.copy(worktreePath = tree.toString(), branch = "j3/p45-$index") }
        }
        thread.id
      }
    }
    store.create(web, "replay", null, "Web task").also { remember(it.id) }
    ui { controller.showProject(shop) }
    delay(2500)
    val countBefore = ui { controller.projectChoices().firstOrNull { it.path == null }?.threads }
    inBothThemes { theme ->
      ui { controller.showProject(shop) }
      delay(1200)
      // Frame 1: the project menu, with the submenu of Remove from j3 open.
      said += "menu-$theme=" + ui { projectMenuOn(project, "Remove from j3", "p45-menu-$theme") }
      delay(300)
      // Frame 1: the menu of the Files top row of shop.
      ui { com.intellij.openapi.wm.ToolWindowManager.getInstance(project).getToolWindow("Files")?.show() }
      delay(2500)
      val tab = filesTab()
      val rows = tab?.let { ui { it.menuForDev(null, folder = true, sub = null) } } ?: "no Files"
      delay(900)
      said += "files-$theme=" + ui { tab?.lastMenuForDev?.let { paintPopup(it, null, "p45-files-$theme") } ?: "no menu" }
      ui { repeat(3) { com.intellij.openapi.ui.popup.StackingPopupDispatcher.getInstance().closeActivePopup() } }
      if (theme == "light") said += "files=$rows"
      // Frame 2: the question with the clean-up off, as the drawing has it (Claude Code), and on (Claude Code and Codex).
      for ((name, clean, agents) in listOf(Triple("question", false, listOf("Claude Code")), Triple("question-cleanup", true, listOf("Claude Code", "Codex")), Triple("question-replay", null, null))) {
        said += ui {
          val (question, _) = controller.removalDialogsForDev(shop, clean, agents, emptySet())
          drawDialog(j3.projects.RemoveProjectDialog(project, question, modal = false), "$name-$theme") + if (theme == "light") " lines=${question.lines.size}" else ""
        }
      }
      // Frame 3: a thread at work, then a command of j3 in a sub-folder.
      val first = made.first()
      io { store.update(first) { it.copy(state = ThreadState.WORKING) } }
      delay(300)
      said += ui {
        val (_, busy) = controller.removalDialogsForDev(shop, null, null, emptySet())
        busy?.let { drawDialog(j3.projects.ProjectBusyDialog(project, it, "Fix the price feed", modal = false), "busy-thread-$theme") + " words=[${it.second}]" } ?: "busy-thread=none"
      }
      val refused = ui { controller.removeForDev(shop) }
      if (theme == "light") said += "removeWhileWorking=${refused.javaClass.simpleName}"
      io { store.update(first) { it.copy(state = ThreadState.IDLE) } }
      said += ui {
        val (_, busy) = controller.removalDialogsForDev(shop, null, null, setOf("$shop/server"))
        busy?.let { drawDialog(j3.projects.ProjectBusyDialog(project, it, null, modal = false), "busy-command-$theme") + " words=[${it.second}]" } ?: "busy-command=none"
      }
      // Frame 4: the removal, the line with Undo, in the threads window.
      ui { com.intellij.openapi.wm.ToolWindowManager.getInstance(project).getToolWindow("Threads")?.show() }
      val removed = ui { controller.removeForDev(shop) }
      delay(2500)
      frame("p45-undo-$theme")
      if (theme == "light") said += "removed=${removed.javaClass.simpleName} bar=[${ui { controller.barForDev()?.text }}] " + io { state(shop, store, service) } +
                                    " countBefore=$countBefore countAfter=${ui { controller.projectChoices().firstOrNull { it.path == null }?.threads }}"
      // Frame 5: a link to a thread of the removed project.
      ui { controller.openForDev(made[3]) }
      delay(1500)
      frame("p45-link-$theme")
      if (theme == "light") said += "link=[${ui { controller.barForDev()?.text }} ${ui { controller.barForDev()?.act?.words }}]"
      // Undo, from the line of the removal: put back on show, as the link's bar took its place.
      ui { controller.undoForDev(removed) }
      delay(2500)
      if (theme == "light") said += "undo=" + io { state(shop, store, service) } + " countAfterUndo=${ui { controller.projectChoices().firstOrNull { it.path == null }?.threads }}"
    }
    // Removed once more, and the folder added again: the threads are back.
    ui { controller.removeForDev(shop) }
    delay(1500)
    ui { controller.addFolder(shop) }
    delay(3000)
    said += "addedAgain=" + io { state(shop, store, service) } + " shopThreads=${shopThreads().size}"
    return said.joinToString(" ")
  }
  finally {
    withContext(NonCancellable + Dispatchers.IO) {
      // Threads made on the way (a new-thread tab of the project) and of earlier runs: dev-clean removes them too.
      runCatching { for (thread in store.list()) if ("/j3-p45/" in thread.projectPath) remember(thread.id) }
      runCatching {
        for (path in listOf(shop, web)) {
          RemovedProjects().drop(path)
          J3Projects().remove(path)
          service.store.removeProject(DEFAULT_ID, path)
        }
        work?.let { service.store.delete(it) }
        service.reload()
        P45_ROOT.deleteRecursively()
      }
    }
    withContext(NonCancellable + Dispatchers.IO) { project.service<j3.projects.RootAttacher>().sync() }
  }
}

/** Where [folder] is now: in the removed list, in `projects.json`, in which records, and how many of its threads the window can see. */
private fun state(folder: String, store: j3.threads.ThreadStore, service: WorkspacesService): String {
  val records = service.store.list().filter { workspace -> workspace.projects.any { it.trimEnd('/') == folder } }.map { it.id }
  val shown = service.threadsOf(DEFAULT_ID, store.list()).count { it.projectPath == folder }
  return "[listed=${folder in RemovedProjects().list()} projectsJson=${J3Projects().list().contains(folder)} records=$records shownInDefault=$shown]"
}

/**
 * Opens the project menu, makes the submenu of the row [row] as a press makes it, paints both, the submenu beside that
 * row, to `p45-<name>.png` in the dev home, whether the app is in front or not, and closes them. Says the words each row
 * of the submenu draws.
 */
private suspend fun projectMenuOn(project: Project, row: String, name: String): String {
  val action = com.intellij.openapi.actionSystem.ActionManager.getInstance().getAction("j3.Project") as? com.intellij.openapi.wm.impl.ExpandableComboAction ?: return "no such action"
  val root = com.intellij.openapi.wm.WindowManager.getInstance().getFrame(project)?.rootPane ?: return "no window"
  val combo = UIUtil.uiTraverser(root).filter(com.intellij.openapi.wm.impl.ToolbarComboButton::class.java).firstOrNull()
  val event = com.intellij.openapi.actionSystem.AnActionEvent.createFromDataContext("j3.dev", null, com.intellij.ide.DataManager.getInstance().getDataContext(combo ?: root))
  val popup = action.createPopup(event) as? com.intellij.ui.popup.list.ListPopupImpl ?: return "no list"
  if (combo != null) popup.showUnderneathOf(combo) else popup.showCenteredInCurrentWindow(project)
  delay(700)
  @Suppress("UNCHECKED_CAST") val step = popup.listStep as com.intellij.openapi.ui.popup.ListPopupStep<Any?>
  val texts = step.values.map { step.getTextFor(it) }
  val at = texts.indexOfFirst { it == row }
  if (at >= 0) popup.list.selectedIndex = at
  // The submenu as a press of the row makes it: j3's popup with j3's rows, not the platform's plain list.
  var child: com.intellij.ui.popup.list.ListPopupImpl? = null
  try {
    val sub = if (at >= 0 && step.hasSubstep(step.values[at])) step.onChosen(step.values[at], false) else null
    child = sub?.let { j3.ui.submenuForDev(popup, it, step.values[at]) }
    val subRows = child?.let { drawnRows(it.list) }
    val said = paintPopup(popup, child?.let { it to at }, name)
    return "rows=$texts sub=$subRows $said"
  }
  finally {
    child?.let { com.intellij.openapi.util.Disposer.dispose(it) }
    popup.cancel()
  }
}

/**
 * Paints the content of [popup], and of [beside] (a submenu and the index of its row) to the right of that row, to
 * `p45-<name>.png` in the dev home: laid out at their own size, not taken from the screen.
 */
private fun paintPopup(popup: com.intellij.openapi.ui.popup.JBPopup, beside: Pair<com.intellij.ui.popup.list.ListPopupImpl, Int>?, name: String): String {
  fun laid(component: javax.swing.JComponent): javax.swing.JComponent {
    component.size = component.preferredSize
    UIUtil.uiTraverser(component).forEach { it.doLayout() }
    component.validate()
    return component
  }
  val main = laid(popup.content)
  val list = (popup as? com.intellij.ui.popup.list.ListPopupImpl)?.list
  // The submenu: its own content, with its line and its rows. AWT lays out only what is displayable, and a row of a
  // list is laid out when it is drawn: a content that is in no window gets one, packed and never shown, else each row
  // draws its ground and none of its words.
  val offscreen = beside?.first?.content?.takeIf { !it.isDisplayable }?.let { content -> javax.swing.JWindow().apply { contentPane.add(content); pack() } }
  try {
    val subContent = beside?.first?.content?.let { laid(it) }
    val rowY = if (beside != null && list != null) (list.getCellBounds(beside.second, beside.second)?.y ?: 0) + javax.swing.SwingUtilities.convertPoint(list, 0, 0, main).y else 0
    val gap = 24
    val width = main.width + (subContent?.let { gap + it.width } ?: 0) + 2 * gap
    val height = maxOf(main.height, subContent?.let { rowY + it.height } ?: 0) + 2 * gap
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    val g = image.createGraphics()
    g.color = com.intellij.util.ui.UIUtil.getPanelBackground()
    g.fillRect(0, 0, width, height)
    g.translate(gap, gap)
    main.paint(g)
    if (subContent != null) {
      val at = g.create(main.width + gap, rowY, subContent.width, subContent.height)
      subContent.paint(at)
      at.dispose()
    }
    g.dispose()
    ImageIO.write(image, "png", J3Paths.home().resolve("$name.png").toFile())
    return "$name=${width}x$height"
  }
  finally {
    offscreen?.dispose()
  }
}

/** The words that each row of [list] draws, as its renderer makes them: an empty row says `''`. */
private fun drawnRows(list: javax.swing.JList<*>): List<String> {
  @Suppress("UNCHECKED_CAST") val renderer = list.cellRenderer as javax.swing.ListCellRenderer<Any?>
  return (0 until list.model.size).map { index ->
    val cell = renderer.getListCellRendererComponent(list as javax.swing.JList<Any?>, list.model.getElementAt(index), index, false, false)
    val words = if (cell is javax.swing.JComponent) UIUtil.uiTraverser(cell).filter(javax.swing.JLabel::class.java).mapNotNull { it.text?.takeIf(String::isNotBlank) }.toList() else emptyList()
    words.joinToString(" ").ifEmpty { "''" }
  }
}
