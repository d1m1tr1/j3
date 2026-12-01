package j3.dev

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.wm.WindowManager
import com.intellij.ui.awt.RelativePoint
import j3.J3Paths
import j3.ui.LeaveApp
import j3.ui.OnLeave
import j3.ui.PopupKind
import j3.ui.onLeave
import j3.ui.stayingAfterLeave
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.Point
import java.awt.Window
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.swing.JLabel
import javax.swing.JLayeredPane
import javax.swing.JMenuItem
import javax.swing.JPopupMenu

/*
 * The dev commands of part 12a, `p12 <name>`: each runs in the dev home only and says one line, at its end. Counts
 * and fixture ids only.
 */

/** Popups of j3 showing now: windows that close when j3 is left. */
private fun popupsShowing(): List<Window> = Window.getWindows().filter { it.isShowing && onLeave(LeaveApp.kindOf(it)) == OnLeave.CLOSE }

/** The frame with every popup over it, as the screen would show them, at half size. */
private fun composite(frame: Window): BufferedImage {
  val image = BufferedImage(frame.width.coerceAtLeast(1), frame.height.coerceAtLeast(1), BufferedImage.TYPE_INT_RGB)
  val graphics = image.createGraphics()
  frame.paint(graphics)
  for (window in popupsShowing()) {
    val drawn = graphics.create(window.x - frame.x, window.y - frame.y, window.width, window.height)
    window.paint(drawn)
    drawn.dispose()
  }
  graphics.dispose()
  val half = BufferedImage(image.width / 2, image.height / 2, BufferedImage.TYPE_INT_RGB)
  half.createGraphics().apply { drawImage(image, 0, 0, half.width, half.height, null); dispose() }
  return half
}

/** Pictures side by side, in rows of [across]. */
private fun grid(pictures: List<BufferedImage>, across: Int): BufferedImage {
  val width = pictures.maxOf { it.width }
  val height = pictures.maxOf { it.height }
  val rows = (pictures.size + across - 1) / across
  val image = BufferedImage(width * minOf(across, pictures.size), height * rows, BufferedImage.TYPE_INT_RGB)
  val graphics = image.createGraphics()
  pictures.forEachIndexed { index, picture -> graphics.drawImage(picture, (index % across) * width, (index / across) * height, null) }
  graphics.dispose()
  return image
}

/**
 * `p12 popups-deactivate` (H.1): opens each kind of popup j3 makes, one at a time, sends the frame a deactivation
 * with no window of j3 taking it (as going to another app does), and counts what stays showing (expected 0) and any
 * window on top (expected 0). Pictures: each kind open, `p12-popups-open.png`, and after, `p12-popups-left.png`.
 */
internal suspend fun p12PopupsDeactivate(project: Project, thread: String?, pictures: Path): String {
  val frame = withContext(Dispatchers.EDT) { WindowManager.getInstance().getFrame(project) } ?: return "no window"
  val controller = project.service<j3.ui.ThreadsController>()
  var composeClosed = false
  val opened = mutableListOf<String>()
  val staying = mutableListOf<String>()
  val before = mutableListOf<BufferedImage>()
  val after = mutableListOf<BufferedImage>()
  val kinds: List<Pair<String, () -> (() -> Unit)?>> = listOf(
    "projectMenu" to {
      val action = com.intellij.openapi.actionSystem.ActionManager.getInstance().getAction("j3.Project") as? com.intellij.openapi.wm.impl.ExpandableComboAction
      val combo = com.intellij.util.ui.UIUtil.uiTraverser(frame).filter(com.intellij.openapi.wm.impl.ToolbarComboButton::class.java).firstOrNull()
      val event = com.intellij.openapi.actionSystem.AnActionEvent.createFromDataContext("j3.dev", null, com.intellij.ide.DataManager.getInstance().getDataContext(combo ?: frame))
      action?.createPopup(event)?.let { popup -> if (combo != null) popup.showUnderneathOf(combo) else popup.showInCenterOf(frame); { popup.cancel() } }
    },
    "palette" to { j3.palette.PalettePopup.show(project, ""); null },
    "swatch" to { j3.ui.labelPopup("Purple") {}.let { it.showCenteredInCurrentWindow(project); { it.cancel() } } },
    "filter" to { controller.filterPopup().let { it.showCenteredInCurrentWindow(project); { it.cancel() } } },
    "rowMenu" to { thread?.let { controller.rowMenuPopup(it) }?.let { it.showCenteredInCurrentWindow(project); { it.cancel() } } },
    "hover" to {
      JBPopupFactory.getInstance().createComponentPopupBuilder(JLabel("hover"), null).setRequestFocus(false).setFocusable(false).createPopup()
        .let { it.show(RelativePoint(frame, Point(frame.width / 3, frame.height / 3))); { it.cancel() } }
    },
    "tooltip" to {
      val root = (frame as javax.swing.JFrame).rootPane
      com.intellij.ide.IdeTooltipManager.getInstance().show(com.intellij.ide.IdeTooltip(root, Point(root.width / 2, root.height / 2), JLabel("tooltip")), true)
      null
    },
    "swingMenu" to {
      val root = (frame as javax.swing.JFrame).rootPane
      JPopupMenu().apply { add(JMenuItem("Copy Path")); add(JMenuItem("Reveal")) }.let { it.show(root, root.width / 4, root.height / 4); { it.isVisible = false } }
    },
    "comboList" to {
      val layers = (frame as javax.swing.JFrame).layeredPane
      val combo = j3.ui.J3ComboBox<String>().apply { model = com.intellij.ui.CollectionComboBoxModel(listOf("Since start", "Last turn", "Uncommitted"), "Since start") }
      layers.add(combo, JLayeredPane.POPUP_LAYER)
      combo.setBounds(frame.width / 2, frame.height / 4, 200, 28)
      combo.showPopup();
      { combo.hidePopup(); layers.remove(combo); layers.repaint() }
    },
    "composeSelect" to {
      val layers = (frame as javax.swing.JFrame).layeredPane
      val look = j3.ui.selectLook(focused = false, open = true, enabled = true, placeholder = false, dark = true).list
      var panel: javax.swing.JComponent? = null
      panel = j3.ui.j3ComposePanel {
        val open = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(true) }
        if (open.value) j3.ui.SelectList(listOf("Since start", "Last turn", "Uncommitted"), 0, look, 200, onPick = {}, onClose = { open.value = false; composeClosed = true })
      }
      layers.add(panel, JLayeredPane.POPUP_LAYER)
      panel.setBounds(frame.width / 2, frame.height / 2, 220, 40);
      { layers.remove(panel); layers.repaint() }
    },
  )
  for ((name, open) in kinds) {
    // In j3, as the user who opens the popup is: a leave of the real app before this does not count for it.
    val undo = withContext(Dispatchers.EDT) { LeaveApp.getInstance().cameBack(); open() }
    delay(900)
    val shown = withContext(Dispatchers.EDT) { popupsShowing().size }
    val composeOpen = name == "composeSelect" && !composeClosed
    opened += "$name:${if (name == "composeSelect") (if (composeOpen) "open" else "closed") else shown}"
    withContext(Dispatchers.EDT) { before += composite(frame) }
    // The platform's word that the app was left, as it says it when the user goes to another app. (A window event
    // sent through the focus manager is dropped while the frame is not the active window, and is confirmed only
    // when no window of j3 is active, which a dev command cannot bring about without taking the user's focus.)
    val bus = com.intellij.openapi.application.ApplicationManager.getApplication().messageBus
    val ideFrame = frame as com.intellij.openapi.wm.IdeFrame
    withContext(Dispatchers.EDT) { bus.syncPublisher(com.intellij.openapi.application.ApplicationActivationListener.TOPIC).applicationDeactivated(ideFrame) }
    delay(1200)
    withContext(Dispatchers.EDT) {
      after += composite(frame)
      val left = stayingAfterLeave(LeaveApp.getInstance().seen())
      if (left.isNotEmpty()) staying += "$name:$left"
      if (!LeaveApp.getInstance().isLeft) staying += "$name:notLeft"
      if (name == "composeSelect" && !composeClosed) staying += "composeSelect:open"
      undo?.invoke()
      // Back in j3 before the next kind opens.
      bus.syncPublisher(com.intellij.openapi.application.ApplicationActivationListener.TOPIC).applicationActivated(ideFrame)
      // Whatever a kind left behind is closed before the next one opens.
      for (window in popupsShowing()) window.isVisible = false
    }
    delay(300)
  }
  withContext(Dispatchers.IO) {
    ImageIO.write(grid(before, 4), "png", pictures.resolve("p12-popups-open.png").toFile())
    ImageIO.write(grid(after, 4), "png", pictures.resolve("p12-popups-left.png").toFile())
  }
  val onTop = withContext(Dispatchers.EDT) { Window.getWindows().count { it.isAlwaysOnTop } }
  return "kinds=${kinds.size} opened=$opened staying=${staying.size}$staying onTop=$onTop leaves=${LeaveApp.getInstance().leaves} " +
         "pictures=p12-popups-open.png,p12-popups-left.png"
}

/**
 * `p12 import-hosts` (B.3): runs the platform's plugin part of the first-start settings migration on two made-up
 * plugins (one that fits this build, one that does not) in a folder of the dev home, and says which hosts the
 * process asked meanwhile (expected none with the marketplace off). The folder is removed at the end.
 */
internal suspend fun p12ImportHosts(): String = withContext(Dispatchers.IO) {
  val marketplace = j3.settings.J3SettingsService.getInstance().loadedValues().pluginMarketplace
  val root = J3Paths.home().resolve("p12-import")
  root.toFile().deleteRecursively()
  val oldPlugins = root.resolve("old/plugins")
  fun plugin(id: String, untilBuild: String?) {
    val jar = oldPlugins.resolve(id).resolve("lib").resolve("$id.jar")
    Files.createDirectories(jar.parent)
    java.util.zip.ZipOutputStream(Files.newOutputStream(jar)).use { zip ->
      zip.putNextEntry(java.util.zip.ZipEntry("META-INF/plugin.xml"))
      val until = untilBuild?.let { " until-build=\"$it\"" }.orEmpty()
      zip.write("<idea-plugin><id>$id</id><name>$id</name><version>1.0</version><vendor>j3 dev</vendor><idea-version since-build=\"1.0\"$until/></idea-plugin>".toByteArray())
      zip.closeEntry()
    }
  }
  plugin("j3.dev.fits", null)
  plugin("j3.dev.old", "2.0")
  val oldConfig = Files.createDirectories(root.resolve("old/config"))
  val newPlugins = Files.createDirectories(root.resolve("new/plugins"))
  val newConfig = Files.createDirectories(root.resolve("new/config"))
  val asked = HostsAsked.asked().toSet()
  val count = HostsAsked.count()
  val helper = Class.forName("com.intellij.openapi.application.ConfigImportHelper")
  val optionsClass = Class.forName("com.intellij.ide.ConfigImportOptions")
  val options = optionsClass.getConstructor(com.intellij.openapi.diagnostic.Logger::class.java).newInstance(com.intellij.openapi.diagnostic.Logger.getInstance("j3.dev.import"))
  optionsClass.getField("headless").setBoolean(options, true)
  val method = helper.getMethod("migratePlugins", Path::class.java, Path::class.java, Path::class.java, Path::class.java, optionsClass, Set::class.java)
  val started = System.currentTimeMillis()
  val failed = try {
    method.invoke(null, oldPlugins, oldConfig, newPlugins, newConfig, options, emptySet<Any>())
    null
  }
  catch (e: java.lang.reflect.InvocationTargetException) {
    e.targetException.javaClass.simpleName
  }
  val took = System.currentTimeMillis() - started
  delay(1500)
  val during = HostsAsked.asked().filter { it !in asked }
  val linesDuring = HostsAsked.count() - count
  val migrated = Files.list(newPlugins).use { it.count() }
  root.toFile().deleteRecursively()
  "recorder=${HostsAsked.installed} marketplace=$marketplace hostsDuringImport=${during.size}$during askedDuringImport=$linesDuring migrated=$migrated failed=$failed tookMs=$took"
}

/**
 * `p12 two-workspaces` (workspaces Task 3): two workspaces that share a git folder outside the dev home, a Replay
 * thread in that folder, and a window for each beside the window of this command. The line says, for each window,
 * its roots, its rows and whether the thread is among them; and whether the thread is one. The two windows are
 * closed, the two workspaces deleted and the folder removed at the end; Default is the current workspace again.
 */
internal suspend fun p12TwoWorkspaces(project: Project, remember: (String) -> Unit, pictures: Path): String {
  val workspaces = j3.workspaces.WorkspacesService.getInstance()
  val store = workspaces.store
  val shared = withContext(Dispatchers.IO) {
    // Left by a run that stopped part way.
    for (old in store.list().filter { it.name == "p12 Work" || it.name == "p12 Home" }) store.delete(old.id)
    val folder = Files.createTempDirectory("j3-p12-shared")
    ProcessBuilder("git", "init", "-q", "-b", "main").directory(folder.toFile()).redirectErrorStream(true).start().waitFor()
    folder.toRealPath()
  }
  val ids = mutableListOf<String>()
  try {
    val (work, home, thread) = withContext(Dispatchers.IO) {
      val work = store.create("p12 Work")
      val home = store.create("p12 Home")
      ids += work.id
      ids += home.id
      store.addProject(work.id, shared.toString())
      store.addProject(home.id, shared.toString())
      workspaces.reload()
      val thread = j3.sessions.ThreadSessions.getInstance().store.create(shared.toString(), j3.agents.AgentDefinitions.replay.id, null, "Shared")
      remember(thread.id)
      Triple(work, home, thread.id)
    }
    j3.workspace.J3Workspace.openWorkspace(work.id)
    j3.workspace.J3Workspace.openWorkspace(home.id)
    fun windowOf(id: String): Project? = com.intellij.openapi.project.ProjectManager.getInstance().openProjects.firstOrNull { !it.isDisposed && j3.workspace.J3Workspace.workspaceIdOf(it) == id }
    var waited = 0
    while ((windowOf(work.id) == null || windowOf(home.id) == null) && waited < 60) { delay(500); waited++ }
    // The windows build their lists and attach their roots.
    delay(6000)
    val windows = listOfNotNull(windowOf(j3.workspaces.DEFAULT_ID), windowOf(work.id), windowOf(home.id))
    val seen = windows.map { window ->
      val id = j3.workspace.J3Workspace.workspaceIdOf(window)
      val roots = withContext(Dispatchers.IO) { window.service<j3.projects.RootAttacher>().let { it.sync(); it.attached().size } }
      val state = window.service<j3.ui.ThreadsController>().state.value
      "$id[roots=$roots rows=${state.threadIds.size} thread=${if (thread in state.threadIds) "yes" else "no"}]"
    }
    windowOf(work.id)?.let { window ->
      withContext(Dispatchers.EDT) {
        WindowManager.getInstance().getFrame(window)?.let { frame ->
          val image = BufferedImage(frame.width.coerceAtLeast(1), frame.height.coerceAtLeast(1), BufferedImage.TYPE_INT_RGB)
          image.createGraphics().apply { frame.paint(this); dispose() }
          withContext(Dispatchers.IO) { ImageIO.write(image, "png", pictures.resolve("p12-two-workspaces.png").toFile()) }
        }
      }
    }
    val threads = j3.sessions.ThreadSessions.getInstance().store.list().count { it.id == thread }
    return "windows=${windows.size} ${seen.joinToString(" ")} threadsWithThatId=$threads picture=p12-two-workspaces.png"
  }
  finally {
    withContext(Dispatchers.EDT) {
      for (window in com.intellij.openapi.project.ProjectManager.getInstance().openProjects) {
        if (j3.workspace.J3Workspace.workspaceIdOf(window) in ids) com.intellij.openapi.project.ProjectManager.getInstance().closeAndDispose(window)
      }
    }
    withContext(Dispatchers.IO) {
      for (id in ids) store.delete(id)
      store.setCurrent(j3.workspaces.DEFAULT_ID)
      workspaces.reload()
      shared.toFile().deleteRecursively()
    }
  }
}

/** Lays [component] out at [width] × [height] with all it holds, as a window would, and draws it at twice the size. */
private fun drawn(component: java.awt.Component, width: Int, height: Int): BufferedImage {
  component.setSize(width, height)
  fun lay(c: java.awt.Component) {
    c.doLayout()
    if (c is java.awt.Container) c.components.forEach(::lay)
  }
  lay(component)
  val image = BufferedImage(width * 2, height * 2, BufferedImage.TYPE_INT_RGB)
  val graphics = image.createGraphics()
  graphics.scale(2.0, 2.0)
  component.paint(graphics)
  graphics.dispose()
  return image
}

/** Two projects outside the dev home, each a git folder, for the workspaces of the pictures; removed by the caller. */
private fun picturedProjects(): Pair<Path, List<String>> {
  val root = Files.createTempDirectory("j3-p12-ws")
  val projects = listOf("alpha", "beta").map { name ->
    val folder = Files.createDirectories(root.resolve(name))
    ProcessBuilder("git", "init", "-q", "-b", "main").directory(folder.toFile()).redirectErrorStream(true).start().waitFor()
    folder.toRealPath().toString()
  }
  return root to projects
}

/**
 * `p12 workspaces` (workspaces Task 4, board `Workspaces`, 1): two workspaces `p12 Work` (two projects, a Replay
 * thread) and `p12 Home` (none), and the Workspaces window's content drawn to `p12-workspaces.png` at the board's
 * size. The line says the rows as the window has them. The workspaces and the folders are removed at the end.
 */
internal suspend fun p12Workspaces(remember: (String) -> Unit, pictures: Path): String {
  val workspaces = j3.workspaces.WorkspacesService.getInstance()
  val store = workspaces.store
  val (root, projects) = withContext(Dispatchers.IO) {
    for (old in store.list().filter { it.name.startsWith("p12 ") }) store.delete(old.id)
    picturedProjects()
  }
  val ids = mutableListOf<String>()
  try {
    withContext(Dispatchers.IO) {
      val work = store.create("p12 Work").also { ids += it.id }
      ids += store.create("p12 Home").id
      for (project in projects) store.addProject(work.id, project)
      store.touch(ids[1], System.currentTimeMillis() - 86_400_000L)
      remember(j3.sessions.ThreadSessions.getInstance().store.create(projects[0], j3.agents.AgentDefinitions.replay.id, null, "Pictured").id)
      workspaces.reload()
    }
    val panel = withContext(Dispatchers.EDT) { j3.workspaces.ui.WorkspacesPanel() }
    delay(2500)
    val rows = withContext(Dispatchers.EDT) {
      val image = drawn(panel, 760, 520)
      panel.stop()
      withContext(Dispatchers.IO) { ImageIO.write(image, "png", pictures.resolve("p12-workspaces.png").toFile()) }
      panel.shown
    }
    return "rows=${rows.map { "${it.name}[${it.projects}|${if (it.working > 0) "${it.working} working · " else ""}${it.rest}|${it.button}]" }} picture=p12-workspaces.png"
  }
  finally {
    withContext(Dispatchers.IO) {
      for (id in ids) store.delete(id)
      workspaces.reload()
      root.toFile().deleteRecursively()
    }
  }
}

/** `p12 new-workspace` (board `WorkspaceNew`, 1): `New Workspace…` with `Home` written, drawn to `p12-new-workspace.png`; nothing is made. */
internal suspend fun p12NewWorkspace(project: Project, pictures: Path): String = withContext(Dispatchers.EDT) {
  val dialog = j3.workspaces.ui.NewWorkspaceDialog(project)
  try {
    val field = com.intellij.util.ui.UIUtil.uiTraverser(dialog.contentPane).filter(com.intellij.ui.components.JBTextField::class.java).first()
    field?.text = "Home"
    val pane = dialog.rootPane
    val size = pane.preferredSize
    val image = drawn(pane, maxOf(size.width, 400), size.height)
    withContext(Dispatchers.IO) { ImageIO.write(image, "png", pictures.resolve("p12-new-workspace.png").toFile()) }
    val buttons = com.intellij.util.ui.UIUtil.uiTraverser(pane).filter(javax.swing.JButton::class.java).map { it.text }.toList()
    "title=${dialog.title} buttons=$buttons field=${field?.text} picture=p12-new-workspace.png"
  }
  finally {
    dialog.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE)
  }
}

/**
 * `p12 project-menu` (board `ProjectMenuIcons`, 1 and 2): with `p12 Home` there too, the project menu and its
 * workspace submenu, drawn with the window to `p12-project-menu.png`. The line says the rows of both and whether
 * each row has an icon. First, with `p12 Home` not made yet, the title bar is drawn to `p12-title-bar.png`, and the
 * line says what its project button says then (W.1: the workspace's name with one workspace too).
 */
internal suspend fun p12ProjectMenu(project: Project, pictures: Path): String {
  val workspaces = j3.workspaces.WorkspacesService.getInstance()
  val store = workspaces.store
  val frame = withContext(Dispatchers.EDT) { WindowManager.getInstance().getFrame(project) } ?: return "no window"
  // W.1: the title bar names the workspace with one workspace too. Drawn before `p12 Home` is made.
  val alone = withContext(Dispatchers.IO) {
    for (old in store.list().filter { it.name.startsWith("p12 ") }) store.delete(old.id)
    workspaces.reload()
    store.list().size
  }
  delay(1200)
  val bar = withContext(Dispatchers.EDT) {
    val combo = com.intellij.util.ui.UIUtil.uiTraverser(frame).filter(com.intellij.openapi.wm.impl.ToolbarComboButton::class.java).firstOrNull()
    val image = BufferedImage(frame.width.coerceAtLeast(1), 60, BufferedImage.TYPE_INT_RGB)
    val graphics = image.createGraphics()
    frame.paint(graphics)
    graphics.dispose()
    ImageIO.write(image, "png", pictures.resolve("p12-title-bar.png").toFile())
    combo?.text
  }
  val home = withContext(Dispatchers.IO) { store.create("p12 Home").also { workspaces.reload() } }
  try {
    delay(500)
    val said = withContext(Dispatchers.EDT) {
      val action = com.intellij.openapi.actionSystem.ActionManager.getInstance().getAction("j3.Project") as com.intellij.openapi.wm.impl.ExpandableComboAction
      val combo = com.intellij.util.ui.UIUtil.uiTraverser(frame).filter(com.intellij.openapi.wm.impl.ToolbarComboButton::class.java).firstOrNull()
      val event = com.intellij.openapi.actionSystem.AnActionEvent.createFromDataContext("j3.dev", null, com.intellij.ide.DataManager.getInstance().getDataContext(combo ?: frame))
      val popup = action.createPopup(event) as com.intellij.openapi.ui.popup.ListPopup
      if (combo != null) popup.showUnderneathOf(combo) else popup.showInCenterOf(frame)
      popup
    }
    delay(700)
    val main = withContext(Dispatchers.EDT) { j3.ui.popupRowsSaid(said) }
    // The workspace's row opens its submenu.
    withContext(Dispatchers.EDT) {
      val list = (said as com.intellij.ui.popup.list.ListPopupImpl).list
      list.selectedIndex = 0
      said.handleSelect(true)
    }
    delay(900)
    withContext(Dispatchers.EDT) {
      ImageIO.write(composite(frame), "png", pictures.resolve("p12-project-menu.png").toFile())
      said.cancel()
    }
    return "bar='$bar' workspaces=$alone rows=$main picture=p12-project-menu.png bar-picture=p12-title-bar.png"
  }
  finally {
    withContext(Dispatchers.IO) {
      store.delete(home.id)
      workspaces.reload()
    }
  }
}
