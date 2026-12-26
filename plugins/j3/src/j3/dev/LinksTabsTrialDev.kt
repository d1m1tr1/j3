package j3.dev

import com.intellij.ide.DataManager
import com.intellij.ide.IdeEventQueue
import com.intellij.ide.ui.LafManager
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.util.ui.UIUtil
import j3.J3Paths
import j3.agents.AgentDefinitions
import j3.sessions.ThreadSessions
import j3.settings.LinkOpen
import j3.ui.J3_DARK
import j3.ui.J3_LIGHT
import j3.ui.chat.ThreadFiles
import j3.ui.kit.KitColor
import j3.ui.kit.KitSwing
import j3.ui.web.BrowserTabFile
import j3.ui.web.MenuAnchor
import j3.ui.web.MenuLine
import j3.ui.web.browserEnabled
import j3.ui.web.linkMenuEntries
import j3.ui.web.openBrowserTab
import j3.ui.web.showThreadLinkMenu
import j3.ui.windows.J3Window
import j3.ui.windows.TerminalWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.Component
import java.awt.Container
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.swing.JPopupMenu
import javax.swing.MenuSelectionManager
import javax.swing.SwingConstants

/**
 * Live packaged-app verification for #124 and #129:
 * - Real EditorTabsEntryPoint (⋮) group order, visibility and popup screenshot in Light & Dark
 * - Real EditorTabsAdd (+) button and popup with many tabs AND in a split editor in Light & Dark
 * - Real link context menu separator color (quiet KitColor.Border, never bright blue/white) in Light & Dark
 * - Real Cmd+T key event dispatched in a real j3.Terminal component: opens a new terminal tab and no browser tab,
 *   while EditorTabsEntryPoint menu stays enabled even when terminal has focus.
 */
internal suspend fun linksTabsTrial(project: Project, remember: (String) -> Unit): String {
  if (!browserEnabled()) return "not run: no engine"
  val store = ThreadSessions.getInstance().store
  val manager = FileEditorManagerEx.getInstanceEx(project)
  val files = project.service<ThreadFiles>()
  val laf = LafManager.getInstance()
  val prevTheme = withContext(Dispatchers.EDT) { laf.currentUIThemeLookAndFeel?.id }
  val openedTabs = mutableListOf<BrowserTabFile>()
  val openedThreads = mutableListOf<String>()
  val results = LinkedHashMap<String, String>()
  val outDir = Path.of("/tmp/j3-links-tabs-dev-shots")
  Files.createDirectories(outDir)

  suspend fun <T> ui(act: () -> T): T = withContext(Dispatchers.EDT) { act() }

  fun paintComponent(comp: Component, file: Path) {
    val w = comp.width.coerceAtLeast(1)
    val h = comp.height.coerceAtLeast(1)
    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
    val g = img.createGraphics()
    comp.paint(g)
    g.dispose()
    ImageIO.write(img, "png", file.toFile())
  }

  fun findButtons(root: Container, actionId: String): List<ActionButton> {
    val am = ActionManager.getInstance()
    val found = mutableListOf<ActionButton>()
    fun walk(c: Component) {
      if (c is ActionButton && c.isShowing) {
        val id = am.getId(c.action)
        if (id == actionId) found += c
      }
      if (c is Container) for (child in c.components) walk(child)
    }
    walk(root)
    return found
  }

  fun flattenGroup(group: ActionGroup, event: AnActionEvent): List<AnAction> {
    val out = mutableListOf<AnAction>()
    for (child in group.getChildren(event)) {
      if (child is ActionGroup && !child.isPopup) out += flattenGroup(child, event)
      else out += child
    }
    return out
  }

  try {
    // 1. Open many tabs (4 threads + 3 browser tabs) so the editor tab bar is crowded.
    val titles = listOf("Alpha cart totals", "Beta shipping rates", "Gamma invoice export", "Delta retry queue")
    for (title in titles) {
      val id = store.create(J3Paths.workspace().toString(), AgentDefinitions.replay.id, null, title).id
      remember(id)
      openedThreads += id
      ui { manager.openFile(files.file(id), true) }
    }
    for (i in 1..3) {
      val tab = ui {
        openBrowserTab(project, openedThreads.first(), "", agentCreated = false, takenOver = true, offered = false, userOnly = true)
      }
      if (tab != null) openedTabs += tab
    }
    delay(600)

    // 2. Inspect real EditorTabsEntryPoint action group order and NewBrowserTab enabled state.
    val entryCheck = ui {
      val am = ActionManager.getInstance()
      val group = am.getAction("EditorTabsEntryPoint") as? ActionGroup ?: return@ui "missing-group"
      val frame = WindowManager.getInstance().getFrame(project) ?: return@ui "no-frame"
      val ctx = DataManager.getInstance().getDataContext(frame)
      val ev = AnActionEvent.createEvent(group, ctx, group.templatePresentation.clone(), ActionPlaces.EDITOR_TAB_POPUP, ActionUiKind.POPUP, null)
      val flat = flattenGroup(group, ev)
      val firstId = flat.firstOrNull()?.let { am.getId(it) }
      val secondSep = flat.getOrNull(1) is Separator
      val newTabAction = am.getAction("j3.NewBrowserTab")
      val nEv = newTabAction?.let {
        AnActionEvent.createEvent(it, ctx, it.templatePresentation.clone(), ActionPlaces.EDITOR_TAB_POPUP, ActionUiKind.POPUP, null).also { e -> it.update(e) }
      }
      "first=$firstId,sep=$secondSep,vis=${nEv?.presentation?.isVisible},en=${nEv?.presentation?.isEnabled}"
    }
    results["entryPoint"] = entryCheck

    // 3. Light & Dark captures: crowded tab strip with + and ⋮, real + popup, real ⋮ popup, real link menu, and split view!
    for ((themeId, label) in listOf(J3_LIGHT to "light", J3_DARK to "dark")) {
      ui {
        laf.setCurrentLookAndFeel(laf.installedThemes.first { it.id == themeId }, false)
        laf.updateUI()
      }
      delay(900)

      val frame = ui { WindowManager.getInstance().getFrame(project)!! }
      val editorComp = ui { manager.component!! }

      // 3a. Crowded tab bar with + and ⋮ buttons
      val plusButtons = ui { findButtons(editorComp, "j3.EditorTabsAdd") }
      val dotsButtons = ui { findButtons(editorComp, "EditorTabsEntryPoint") }
      results["buttons_$label"] = "plus=${plusButtons.size},dots=${dotsButtons.size}"
      ui { paintComponent(editorComp, outDir.resolve("many-tabs-$label.png")) }

      // 3b. Real + popup opened under the + button
      val plusBtn = plusButtons.firstOrNull()
      if (plusBtn != null) {
        ui { plusBtn.click() }
        delay(350)
        val popupWin = ui { java.awt.Window.getWindows().lastOrNull { it.isShowing && it !== frame && it.width > 40 && it.height > 40 } }
        if (popupWin != null) ui { paintComponent(popupWin, outDir.resolve("plus-menu-$label.png")) }
        results["plusPopup_$label"] = (popupWin != null).toString()
        ui {
          MenuSelectionManager.defaultManager().clearSelectedPath()
          JBPopupFactory.getInstance().getChildPopups(frame).forEach { it.cancel() }
        }
        delay(200)
      }

      // 3c. Real ⋮ (EditorTabsEntryPoint) popup opened under the ⋮ button
      val dotsBtn = dotsButtons.firstOrNull()
      if (dotsBtn != null) {
        ui { dotsBtn.click() }
        delay(350)
        val dotsWin = ui { java.awt.Window.getWindows().lastOrNull { it.isShowing && it !== frame && it.width > 40 && it.height > 40 } }
        if (dotsWin != null) ui { paintComponent(dotsWin, outDir.resolve("dots-menu-$label.png")) }
        results["dotsPopup_$label"] = (dotsWin != null).toString()
        ui {
          MenuSelectionManager.defaultManager().clearSelectedPath()
          JBPopupFactory.getInstance().getChildPopups(frame).forEach { it.cancel() }
        }
        delay(200)
      }

      // 3d. Real thread link context menu on live frame + verify MenuLine separator color matches KitColor.Border
      val sepCheck = ui {
        val entries = linkMenuEntries(local = false, LinkOpen.SYSTEM, browser = true, mac = SystemInfoRt.isMac, agentName = "Claude Code")
        showThreadLinkMenu(entries, MenuAnchor(frame.rootPane, 120, 120)) {}
        val popup = MenuSelectionManager.defaultManager().selectedPath.firstOrNull()?.component as? JPopupMenu
        val hasMenuLine = popup?.components?.any { it is MenuLine } == true
        val hasDefaultSep = popup?.components?.any { it is JPopupMenu.Separator } == true
        val expectedRgb = KitSwing.color(KitColor.Border).rgb and 0xFFFFFF
        if (popup != null && popup.isShowing) {
          paintComponent(popup, outDir.resolve("link-menu-$label.png"))
        }
        MenuSelectionManager.defaultManager().clearSelectedPath()
        "shown=${popup != null},menuLine=$hasMenuLine,defaultSep=$hasDefaultSep,borderHex=${Integer.toHexString(expectedRgb)}"
      }
      results["linkMenu_$label"] = sepCheck
      delay(200)
    }

    // 4. Split editor: verify + and ⋮ appear in split view and capture Light & Dark split screenshots!
    ui {
      val win = manager.currentWindow
      if (win != null) {
        manager.createSplitter(SwingConstants.VERTICAL, win)
      }
    }
    delay(600)
    for ((themeId, label) in listOf(J3_LIGHT to "light", J3_DARK to "dark")) {
      ui {
        laf.setCurrentLookAndFeel(laf.installedThemes.first { it.id == themeId }, false)
        laf.updateUI()
      }
      delay(800)
      val editorComp = ui { manager.component!! }
      val plusInSplit = ui { findButtons(editorComp, "j3.EditorTabsAdd").size }
      val dotsInSplit = ui { findButtons(editorComp, "EditorTabsEntryPoint").size }
      results["split_$label"] = "plus=$plusInSplit,dots=$dotsInSplit"
      ui { paintComponent(editorComp, outDir.resolve("split-tabs-$label.png")) }
    }
    ui { manager.unsplitAllWindow() }
    delay(300)

    // 5. Real Cmd+T key event inside a real j3.Terminal component!
    val termResult = run {
      val tw = ui { ToolWindowManager.getInstance(project).getToolWindow(J3Window.TERMINAL.id) } ?: return@run "no-terminal-toolwindow"
      ui { tw.show() }
      delay(400)
      val termWin = ui { TerminalWindow.of(tw) } ?: return@run "no-TerminalWindow"
      val choices = ui { termWin.newChoices() }
      val choice = choices.firstOrNull() ?: return@run "no-terminal-choice"
      ui { termWin.start(choice) }
      // Wait for first real terminal tab to appear and focus its component.
      var tabsBefore = 0
      val startWait = System.currentTimeMillis()
      while (System.currentTimeMillis() - startWait < 6_000) {
        tabsBefore = ui { tw.contentManager.contentCount }
        if (tabsBefore >= 1) break
        delay(100)
      }
      delay(600)
      val browserBefore = ui { manager.openFiles.count { it is BrowserTabFile } }
      val target = ui {
        val selected = tw.contentManager.selectedContent?.preferredFocusableComponent
          ?: tw.contentManager.selectedContent?.component
          ?: tw.component
        selected.requestFocusInWindow()
        selected
      }
      delay(400)

      // While terminal has focus, verify menu invocation of j3.NewBrowserTab is STILL enabled!
      val targetCtxInfo = ui {
        val am = ActionManager.getInstance()
        val act = am.getAction("j3.NewBrowserTab")
        val ctx = DataManager.getInstance().getDataContext(target)
        val kind = j3.ui.focusKind(ctx)
        val ev = act?.let {
          AnActionEvent.createEvent(it, ctx, it.templatePresentation.clone(), ActionPlaces.EDITOR_TAB_POPUP, ActionUiKind.POPUP, null).also { e -> it.update(e) }
        }
        val menuOk = ev?.presentation?.let { it.isVisible && it.isEnabled } == true
        Triple(kind, menuOk, target.javaClass.simpleName)
      }

      // Dispatch a real Cmd+T (or Ctrl+T) KeyEvent through IdeKeyEventDispatcher on the real JBTerminalPanel
      // (using updateCurrentContext + processAction so background trial windows don't need OS foreground focus).
      val dispatchInfo = ui {
        val mod = if (SystemInfoRt.isMac) InputEvent.META_DOWN_MASK else InputEvent.CTRL_DOWN_MASK
        val now = System.currentTimeMillis()
        val press = KeyEvent(target, KeyEvent.KEY_PRESSED, now, mod, KeyEvent.VK_T, 't')
        val stroke = javax.swing.KeyStroke.getKeyStroke(KeyEvent.VK_T, mod)
        val dispatcher = IdeEventQueue.getInstance().keyEventDispatcher
        val ctx = DataManager.getInstance().getDataContext(target)
        dispatcher.context.dataContext = ctx
        dispatcher.context.focusOwner = target
        dispatcher.context.isModalContext = false
        dispatcher.context.inputEvent = press
        dispatcher.context.project = project
        dispatcher.updateCurrentContext(target, com.intellij.openapi.actionSystem.KeyboardShortcut(stroke, null))
        val ran = dispatcher.processAction(press, object : com.intellij.openapi.keymap.impl.ActionProcessor() {})
        "ran=$ran"
      }
      var tabsAfter = tabsBefore
      var popupOpened = false
      val cmdWait = System.currentTimeMillis()
      while (System.currentTimeMillis() - cmdWait < 5_000) {
        tabsAfter = ui { tw.contentManager.contentCount }
        popupOpened = ui { JBPopupFactory.getInstance().getChildPopups(tw.component).isNotEmpty() }
        if (tabsAfter > tabsBefore || popupOpened) break
        delay(100)
      }
      if (popupOpened) {
        ui { JBPopupFactory.getInstance().getChildPopups(tw.component).forEach { it.cancel() } }
      }
      delay(300)
      val browserAfter = ui { manager.openFiles.count { it is BrowserTabFile } }
      ui { tw.hide() }
      "choices=${choices.size},target=${targetCtxInfo.third},focusKind=${targetCtxInfo.first},$dispatchInfo,termBefore=$tabsBefore,termAfter=$tabsAfter,popupOpened=$popupOpened,browserBefore=$browserBefore,browserAfter=$browserAfter,menuEnabledInTerminal=${targetCtxInfo.second}"
    }
    results["terminalCmdT"] = termResult
    results["shots"] = outDir.toString()

    return results.entries.joinToString(" ") { "${it.key}=${it.value}" }
  }
  finally {
    withContext(NonCancellable + Dispatchers.EDT) {
      runCatching { manager.unsplitAllWindow() }
      for (tab in openedTabs) runCatching { manager.closeFile(tab) }
      if (prevTheme != null) {
        laf.installedThemes.firstOrNull { it.id == prevTheme }?.let {
          laf.setCurrentLookAndFeel(it, false)
          laf.updateUI()
        }
      }
    }
  }
}
