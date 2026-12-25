package j3.dev

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.IdeEventQueue
import com.intellij.ide.ui.LafManager
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.ui.mac.foundation.Foundation
import com.intellij.util.ui.UIUtil
import com.sun.net.httpserver.HttpServer
import j3.J3Paths
import j3.agents.AgentDefinitions
import j3.sessions.ThreadSessions
import j3.ui.J3_DARK
import j3.ui.J3_LIGHT
import j3.ui.ThreadsController
import j3.ui.chat.Drafts
import j3.ui.chat.ThreadFiles
import j3.ui.chat.ThreadTabLines
import j3.ui.web.BrowserTabFile
import j3.ui.web.ThreadButton
import j3.ui.web.browserEnabled
import j3.ui.web.browserViewOf
import j3.ui.web.browserWord
import j3.ui.web.openBrowserTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Component
import java.awt.Container
import java.awt.KeyboardFocusManager
import java.awt.Point
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import javax.swing.AbstractButton
import javax.swing.JDialog
import javax.swing.JFrame
import javax.swing.JMenuItem
import javax.swing.JPopupMenu
import javax.swing.MenuSelectionManager
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.text.JTextComponent

/** A page with a link, a field, a password, words and a picture, each at a place of its own. Its title says what was typed. On loopback only. */
private class HandPages : AutoCloseable {
  private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
  val base = "http://127.0.0.1:${server.address.port}/"
  val asked = ConcurrentLinkedQueue<String>()

  fun start() {
    server.createContext("/") { request ->
      request.use {
        val path = it.requestURI.path.removePrefix("/")
        asked += path
        val picture = path == "four-colours.png"
        val body = if (picture) picture() else page(path).toByteArray()
        it.responseHeaders.set("Content-Type", if (picture) "image/png" else "text/html; charset=utf-8")
        it.responseHeaders.set("Cache-Control", "no-store")
        it.sendResponseHeaders(200, body.size.toLong())
        it.responseBody.write(body)
      }
    }
    server.start()
  }

  override fun close() = server.stop(0)

  private fun picture(): ByteArray {
    val image = BufferedImage(120, 60, BufferedImage.TYPE_INT_RGB)
    for (x in 0 until 120) for (y in 0 until 60) image.setRGB(x, y, PICTURE[x / 60 + y / 30 * 2])
    return java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(image, "png", it) }.toByteArray()
  }

  private fun page(name: String) = """<!doctype html><meta charset="utf-8"><title>$name</title>
    <style>body{height:4000px;font:16px sans-serif;background:#fff;color:#111}.at{position:absolute;left:20px;margin:0;box-sizing:border-box;height:24px;width:220px}</style>
    <h1>Page $name</h1>
    <a class="at" style="top:120px" href="linked">A link of the page</a>
    <input class="at" style="top:160px" aria-label="Field" value="" oninput="document.title='F:'+this.value">
    <input class="at" style="top:200px" aria-label="Password" type="password" value="hand-password" oninput="document.title='P:'+this.value.length">
    <p class="at" style="top:240px">Wonderful words of it</p>
    <img class="at" style="top:280px;height:60px;width:120px" src="four-colours.png" alt="Four colours">"""

  companion object {
    val PICTURE = listOf(0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00)
  }
}

private enum class Place(val y: Int) { PAGE(420), LINK(130), FIELD(172), PASSWORD(212), WORDS(250), PICTURE(300) }

private val SIDES = listOf("Threads", "Files", "Changes")

/** What the clipboard held, kept whole: after a change its owner gives nothing more. */
private class KeptClip(from: Transferable?) : Transferable {
  private val data = listOf(DataFlavor.stringFlavor, DataFlavor.imageFlavor, DataFlavor.javaFileListFlavor)
    .mapNotNull { flavor -> runCatching { from?.takeIf { it.isDataFlavorSupported(flavor) }?.getTransferData(flavor) }.getOrNull()?.let { flavor to it } }.toMap()
  override fun getTransferDataFlavors() = data.keys.toTypedArray()
  override fun isDataFlavorSupported(flavor: DataFlavor) = flavor in data
  override fun getTransferData(flavor: DataFlavor): Any = data[flavor] ?: throw UnsupportedFlavorException(flavor)
}

/**
 * `browser-hand [part…]`: what the plan of the browser bar leaves to a hand, as far as a program can do it: the menus of a page, the clipboard, a saved
 * picture, the message box, two editors side by side, the least window, the keys, and the name of a thread. All of it by events of mouse and keys in the
 * packaged app with the real engine. A part that fails says so, and the next one goes on. The clipboard is put back. [frame] draws the window.
 */
internal suspend fun browserHand(project: Project, only: List<String>, remember: (String) -> Unit, say: (String) -> Unit, frame: suspend (String) -> Unit): String {
  devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home"))?.let { return "not run: $it" }
  if (!browserEnabled()) return "not run: no engine"
  val clip = withContext(Dispatchers.EDT) { KeptClip(CopyPasteManager.getInstance().contents) }
  val laf = LafManager.getInstance()
  val theme = withContext(Dispatchers.EDT) { laf.currentUIThemeLookAndFeel }
  val window = withContext(Dispatchers.EDT) { (WindowManager.getInstance().getFrame(project) as JFrame) }
  val bounds = window.bounds
  val pages = HandPages().also { it.start() }
  val hand = Hand(project, pages, window, remember, frame)
  // As a person finds it first: the side windows shut. They are put back at the end, also what a part opens.
  val sides = withContext(Dispatchers.EDT) { ToolWindowManager.getInstance(project).let { all -> SIDES.mapNotNull(all::getToolWindow).filter { it.isVisible } } }
  withContext(Dispatchers.EDT) { hand.shutSides() }
  val failed = ArrayList<String>()
  val parts = listOf<Pair<String, suspend () -> String>>(
    "menus" to hand::menus, "edit" to hand::edit, "copy" to hand::copy, "zoom" to hand::zoom, "message" to hand::message, "keys" to hand::keys, "tab" to hand::tabKeys,
    "split" to hand::split, "narrow" to hand::narrow, "rename" to hand::rename,
    // Last: its dialogs take the focus with them.
    "save" to hand::save)
  try {
    withContext(Dispatchers.EDT) { window.toFront(); window.requestFocus() }
    for ((name, run) in parts) {
      if (only.isNotEmpty() && name !in only) continue
      val words = try {
        withTimeoutOrNull(100_000) { hand.fresh(); run() } ?: "failed: no end".also { failed += name }
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
        failed += name
        "failed: ${e.message} at ${e.stackTrace.firstOrNull { "BrowserHand" in it.fileName.orEmpty() }?.lineNumber}"
      }
      say("$name: $words")
    }
  }
  finally {
    withContext(NonCancellable + Dispatchers.EDT + ModalityState.any().asContextElement()) {
      MenuSelectionManager.defaultManager().clearSelectedPath()
      hand.close()
      hand.shutSides()
      for (side in sides) side.show()
      window.bounds = bounds
      if (theme != null) { laf.setCurrentLookAndFeel(theme, false); laf.updateUI() }
      CopyPasteManager.getInstance().setContents(if (clip.transferDataFlavors.isEmpty()) StringSelection("") else clip)
    }
    pages.close()
  }
  return if (failed.isEmpty()) "failed=0" else "failed=${failed.size} ${failed.joinToString()}"
}

/** Makes the app the one that is used, as it is under a hand: without that no key has a place to go. False when it did not come to the front. */
internal suspend fun comeToFront(project: Project): Boolean {
  fun active() = KeyboardFocusManager.getCurrentKeyboardFocusManager().let { it.activeWindow != null && it.focusOwner != null }
  if (withContext(Dispatchers.EDT) { active() }) return true
  Foundation.executeOnMainThread(true, false) { Foundation.invoke(Foundation.invoke("NSApplication", "sharedApplication"), "activateIgnoringOtherApps:", true) }
  return withTimeoutOrNull(5_000) {
    while (!withContext(Dispatchers.EDT) {
        WindowManager.getInstance().getFrame(project)?.let { it.toFront(); it.requestFocus() }
        active()
      }) delay(200)
    true
  } == true
}

private class Hand(
  private val project: Project, private val pages: HandPages, private val window: JFrame, private val remember: (String) -> Unit, private val frame: suspend (String) -> Unit,
) {
  private val store = ThreadSessions.getInstance().store
  private val manager = FileEditorManagerEx.getInstanceEx(project)
  private val files = project.service<ThreadFiles>()
  private val tabs = ArrayList<BrowserTabFile>()
  private lateinit var thread: String
  private lateinit var tab: BrowserTabFile
  /** Whether the app is in front. With the screen locked it cannot be, and only the mouse has a place to go. */
  private var front = false

  private suspend fun <T> ui(act: () -> T): T = withContext(Dispatchers.EDT) { act() }
  /** Also while a question of j3 is open. */
  private suspend fun <T> over(act: () -> T): T = withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) { act() }
  private suspend fun <T : Any> found(what: String, seconds: Int = 6, look: () -> T?): T {
    var it: T? = null
    withTimeoutOrNull(seconds * 1000L) { while (it == null) { it = over(look); if (it == null) delay(50) } }
    return checkNotNull(it) { what }
  }
  private suspend fun until(what: String, seconds: Int = 6, done: () -> Boolean) { found(what, seconds) { if (done()) true else null } }
  private fun new(title: String) = store.create(J3Paths.workspace().toString(), AgentDefinitions.replay.id, null, title).id.also(remember)
  private fun owner(): Component? = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
  private fun named(part: Component?): String = part?.accessibleContext?.accessibleName.orEmpty().ifEmpty { part?.javaClass?.simpleName ?: "nothing" }
  private fun panel(of: BrowserTabFile = tab): Component = manager.getEditors(of).first().component
  private fun page(of: BrowserTabFile = tab) = checkNotNull(browserViewOf(of.tabId))
  private fun address(of: BrowserTabFile = tab) = UIUtil.uiTraverser(panel(of)).filterIsInstance<JTextComponent>().first { it.accessibleContext.accessibleName == browserWord("address") }
  private fun button(name: String, of: BrowserTabFile = tab) = UIUtil.uiTraverser(panel(of)).filterIsInstance<AbstractButton>().firstOrNull { it.isShowing && it.accessibleContext.accessibleName == name }

  private suspend fun open(path: String, of: String): BrowserTabFile {
    val made = ui { checkNotNull(openBrowserTab(project, of, pages.base + path, offered = true)) }.also { tabs += it }
    until("the page $path", 25) { made.caption == path }
    delay(700)
    return made
  }

  /** A thread and a tab with the page, for one part. */
  suspend fun fresh() {
    ui { close() }
    front = comeToFront(project)
    thread = new("Round the cart totals")
    ui { manager.openFile(files.file(thread), true) }
    val before = pages.asked.count { it == "four-colours.png" }
    tab = open("hand", thread)
    until("the picture") { pages.asked.count { it == "four-colours.png" } > before }
    delay(300)
  }

  fun shutSides() {
    for (id in SIDES) ToolWindowManager.getInstance(project).getToolWindow(id)?.hide()
  }

  fun close() {
    for (each in tabs) manager.closeFile(each)
    tabs.clear()
  }

  private suspend fun theme(id: String) {
    val laf = LafManager.getInstance()
    ui { laf.setCurrentLookAndFeel(laf.installedThemes.first { it.id == id }, false); laf.updateUI() }
    delay(1500)
  }

  private fun mouse(over: Component, at: Point, button: Int = MouseEvent.BUTTON1, clicks: Int = 1) {
    val target = SwingUtilities.getDeepestComponentAt(over, at.x, at.y) ?: over
    val there = SwingUtilities.convertPoint(over, at, target)
    val held = if (button == MouseEvent.BUTTON3) InputEvent.BUTTON3_DOWN_MASK else InputEvent.BUTTON1_DOWN_MASK
    for ((id, mask) in listOf(MouseEvent.MOUSE_PRESSED to held, MouseEvent.MOUSE_RELEASED to 0, MouseEvent.MOUSE_CLICKED to 0))
      target.dispatchEvent(MouseEvent(target, id, System.currentTimeMillis(), mask, there.x, there.y, clicks, id == MouseEvent.MOUSE_PRESSED && button == MouseEvent.BUTTON3, button))
  }

  /** The key goes the way of a real one, through the queue: the shortcuts of the app hear it before the part with the focus. */
  private suspend fun key(code: Int, mask: Int = 0, char: Char = KeyEvent.CHAR_UNDEFINED) {
    over {
      val to = checkNotNull(owner()) { if (front) "nothing has the focus" else "not run: the app is not in front" }
      for (id in listOf(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED)) IdeEventQueue.getInstance().postEvent(KeyEvent(to, id, System.currentTimeMillis(), mask, code, char))
    }
    delay(250)
  }

  private suspend fun type(words: String) = over {
    for (c in words) owner()?.let { IdeEventQueue.getInstance().postEvent(KeyEvent(it, KeyEvent.KEY_TYPED, System.currentTimeMillis(), 0, KeyEvent.VK_UNDEFINED, c)) }
  }

  private fun menu(): JPopupMenu? = MenuSelectionManager.defaultManager().selectedPath.firstOrNull()?.component as? JPopupMenu
  private fun rows(menu: JPopupMenu) = menu.components.filterIsInstance<JMenuItem>()

  private suspend fun rightClick(place: Place): JPopupMenu {
    ui { mouse(page().component, Point(40, place.y), MouseEvent.BUTTON3) }
    return found("no menu on ${place.name}") { menu()?.takeIf { it.isShowing } }
  }

  private suspend fun pick(menu: JPopupMenu, name: String) {
    ui { checkNotNull(rows(menu).firstOrNull { it.text == name && it.isEnabled }) { "no row $name in ${rows(menu).map { it.text }}" }.press() }
    delay(350)
  }

  private suspend fun pick(place: Place, name: String) = pick(rightClick(place), browserWord(name))

  suspend fun menus(): String {
    val said = ArrayList<String>()
    for ((id, name) in listOf(J3_LIGHT to "light", J3_DARK to "dark")) {
      theme(id)
      for (place in Place.entries) {
        val menu = rightClick(place)
        delay(250)
        val rows = ui { rows(menu).joinToString("|") { it.text + if (it.isEnabled) "" else "(off)" } }
        val off = ui { menu.locationOnScreen.let { at -> page().component.locationOnScreen.let { Point(at.x - it.x - 40, at.y - it.y - place.y) } } }
        frame("hand-menu-${place.name.lowercase()}-$name")
        key(KeyEvent.VK_DOWN)
        key(KeyEvent.VK_DOWN)
        val chosen = ui { (MenuSelectionManager.defaultManager().selectedPath.lastOrNull()?.component as? JMenuItem)?.text }
        if (place == Place.PAGE) frame("hand-menu-arrow-$name")
        key(KeyEvent.VK_ESCAPE)
        val closed = ui { menu() == null && !menu.isShowing }
        said += "$name ${place.name.lowercase()}: at=${off.x},${off.y} down2='$chosen' esc=$closed" + if (name == "light") " [$rows]" else ""
        check(closed && chosen != null) { said.last() }
        delay(150)
      }
    }
    return said.joinToString("; ")
  }

  private fun text(): String? = runCatching { CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor) }.getOrNull()
  private fun put(words: String) = CopyPasteManager.getInstance().setContents(StringSelection(words))

  suspend fun edit(): String {
    val said = ArrayList<String>()
    ui { put("pasted by hand") }
    pick(Place.FIELD, "menu.paste")
    until("Paste did not reach the field: ${tab.caption}") { tab.caption == "F:pasted by hand" }
    said += "paste=true"
    pick(Place.FIELD, "menu.all")
    ui { put("other") }
    pick(Place.FIELD, "menu.copy")
    until("Copy") { text() == "pasted by hand" }
    ui { put("other") }
    pick(Place.FIELD, "menu.cut")
    until("Cut") { text() == "pasted by hand" && tab.caption != "F:pasted by hand" }
    said += "copy=true cut=true"
    ui { put("other") }
    pick(Place.PASSWORD, "menu.all")
    val menu = rightClick(Place.PASSWORD)
    said += "password: " + ui { rows(menu).joinToString("|") { it.text + if (it.isEnabled) "" else "(off)" } }
    check(ui { rows(menu).filter { it.text == browserWord("menu.cut") || it.text == browserWord("menu.copy") }.none { it.isEnabled } }) { said.last() }
    key(KeyEvent.VK_ESCAPE)
    // The keys as well give nothing of a password.
    key(KeyEvent.VK_C, InputEvent.META_DOWN_MASK, 'c')
    key(KeyEvent.VK_X, InputEvent.META_DOWN_MASK, 'x')
    check(ui { text() } == "other") { "the password left its field" }
    pick(Place.PASSWORD, "menu.paste")
    until("Paste into the password: ${tab.caption}") { tab.caption.startsWith("P:") }
    // The keys in the field, as most people do it.
    ui { mouse(page().component, Point(40, Place.FIELD.y)); put("by the keys") }
    delay(300)
    key(KeyEvent.VK_V, InputEvent.META_DOWN_MASK, 'v')
    until("⌘V in the field: ${tab.caption}") { "by the keys" in tab.caption }
    ui { put("other") }
    key(KeyEvent.VK_A, InputEvent.META_DOWN_MASK, 'a')
    key(KeyEvent.VK_C, InputEvent.META_DOWN_MASK, 'c')
    until("⌘C in the field") { text().orEmpty().endsWith("by the keys") }
    return (said + "keysInField=true passwordKept=true").joinToString(" ")
  }

  private fun picture(): BufferedImage? = runCatching {
    CopyPasteManager.getInstance().contents?.takeIf { it.isDataFlavorSupported(DataFlavor.imageFlavor) }?.getTransferData(DataFlavor.imageFlavor) as? java.awt.Image
  }.getOrNull()?.let { image -> BufferedImage(image.getWidth(null), image.getHeight(null), BufferedImage.TYPE_INT_RGB).also { val g = it.createGraphics(); g.drawImage(image, 0, 0, null); g.dispose() } }

  /** What another program finds on the clipboard. */
  private suspend fun outside(): String = withContext(Dispatchers.IO) {
    val run = ProcessBuilder("/usr/bin/osascript", "-e", "clipboard info").redirectErrorStream(true).start()
    run.inputStream.readAllBytes().decodeToString().trim().take(300)
  }

  suspend fun copy(): String {
    ui { put("other") }
    pick(Place.PICTURE, "menu.picture.copy")
    val cut = found("no picture on the clipboard") { picture() }
    val corners = listOf(4 to 4, cut.width - 5 to 4, 4 to cut.height - 5, cut.width - 5 to cut.height - 5).map { (x, y) -> cut.getRGB(x, y) and 0xFFFFFF }
    val seen = outside()
    check(corners == HandPages.PICTURE) { "colours $corners" }
    ui { put("other") }
    ui { checkNotNull(button("More browser actions")).press() }
    val menu = found("no menu of the three dots") { menu()?.takeIf { it.isShowing } }
    frame("hand-more")
    pick(menu, browserWord("menu.shot.copy"))
    val shot = found("no screenshot on the clipboard") { picture() }
    return "picture=${cut.width}x${cut.height} colours=true otherProgram='$seen' screenshot=${shot.width}x${shot.height} otherProgram='${outside()}'"
  }

  /** Whether the picture of the page stands where it stands at [percent]. */
  private suspend fun drawnAt(percent: Int): Boolean {
    ui { mouse(page().component, Point(40 * percent / 100, Place.PICTURE.y * percent / 100), MouseEvent.BUTTON3) }
    val menu = found("no menu") { menu()?.takeIf { it.isShowing } }
    return ui { rows(menu).any { it.text == browserWord("menu.picture.save") }.also { MenuSelectionManager.defaultManager().clearSelectedPath() } }.also { delay(300) }
  }

  /** Two tabs with one site: each is drawn at the zoom that it says. */
  suspend fun zoom(): String {
    val first = tab
    ui { repeat(3) { page().zoom(1) } }
    delay(600)
    val one = drawnAt(150)
    tab = open("hand", thread)
    val two = drawnAt(100)
    val says = page().state.value.zoom
    tab = first
    ui { manager.openFile(first, true) }
    delay(700)
    val again = drawnAt(150)
    ui { page().zoom(0) }
    delay(400)
    val words = "150=$one newTab=$two says=$says firstAgain=$again back=${drawnAt(100)}"
    check("false" !in words && says == 100) { words }
    return words
  }

  /** The question of j3 with this title, and its button [answer]. */
  private suspend fun answer(title: String, answer: String): String {
    val dialog = found("no question $title") { java.awt.Window.getWindows().filterIsInstance<JDialog>().firstOrNull { it.isShowing && it.title == title } }
    delay(400)
    val words = over { UIUtil.uiTraverser(dialog).filterIsInstance<JTextComponent>().firstOrNull { it.text.isNotBlank() }?.document?.let { it.getText(0, it.length).trim() }.orEmpty() }
    over { UIUtil.uiTraverser(dialog).filterIsInstance<AbstractButton>().first { it.text == answer }.doClick() }
    until("the question stays") { !dialog.isShowing }
    return words
  }

  /**
   * Picks [file] in the save dialog. No program may press Save in the panel of the system: macOS ends the one that tries. So the platform's own dialog
   * stands in for it here, and a person looks at the panel.
   */
  private suspend fun savesTo(file: Path) {
    val title = browserWord("download.title")
    val dialog = found("no save dialog") { java.awt.Window.getWindows().filterIsInstance<JDialog>().firstOrNull { it.isShowing && it.title == title } }
    delay(700)
    try {
      val button = over {
        val (names, places) = UIUtil.uiTraverser(dialog).filterIsInstance<JTextComponent>().filter { it.isShowing && it.isEditable }.partition { it.text == "four-colours.png" }
        // The folder, and Enter in its field; then the name.
        val place = places.single()
        place.text = file.parent.toString()
        for (listener in place.keyListeners) listener.keyPressed(KeyEvent(place, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), 0, KeyEvent.VK_ENTER, '\n'))
        names.single().text = file.fileName.toString()
        checkNotNull(dialog.rootPane.defaultButton) { "no default button" }
      }
      val fields = over { UIUtil.uiTraverser(dialog).filterIsInstance<JTextComponent>().map { "${it.javaClass.name.substringAfterLast('.')}(${it.isShowing},${it.text.takeLast(20)})" }.toList() }
      until("'${button.text}' stays off, fields=$fields") { button.isEnabled }
      over { button.doClick() }
      until("the save dialog stays") { !dialog.isShowing }
    }
    finally {
      // An open question would hold everything that comes after it.
      over { if (dialog.isShowing) dialog.dispose() }
    }
  }

  suspend fun save(): String {
    val native = "ide.ui.native.file.chooser"
    val was = com.intellij.openapi.options.advanced.AdvancedSettings.getBoolean(native)
    com.intellij.openapi.options.advanced.AdvancedSettings.setBoolean(native, false)
    try {
      return saved()
    }
    finally {
      com.intellij.openapi.options.advanced.AdvancedSettings.setBoolean(native, was)
    }
  }

  private suspend fun saved(): String {
    val folder = Files.createDirectories(J3Paths.home().resolve("hand-saved"))
    fun saved() = Files.list(folder).use { all -> all.map { it.fileName.toString() to Files.size(it) }.toList() }
    for (old in saved()) Files.delete(folder.resolve(old.first))
    pick(Place.PICTURE, "menu.picture.save")
    val question = answer("Download File", "Cancel")
    delay(1500)
    check(saved().isEmpty()) { "a file after Cancel" }
    pick(Place.PICTURE, "menu.picture.save")
    answer("Download File", "Download")
    savesTo(folder.resolve("picked by hand.png"))
    withTimeoutOrNull(5_000) { while (saved().none { it.second > 0 }) delay(100) }
    val after = saved()
    val same = after.size == 1 && after.single().first == "picked by hand.png" &&
               javax.imageio.ImageIO.read(folder.resolve(after.single().first).toFile())?.let { it.width == 120 && it.getRGB(3, 3) and 0xFFFFFF == HandPages.PICTURE.first() } == true
    val words = "asked='$question' cancel=nothing file=$after samePicture=$same notice=${page().state.value.notice}"
    check(same) { words }
    return words
  }

  suspend fun message(): String {
    suspend fun closed(place: Place, row: String) {
      ui { manager.closeFile(files.file(thread)); manager.openFile(tab, true) }
      delay(700)
      check(ui { manager.openFiles.none { it === files.file(thread) } }) { "the thread is open" }
      pick(place, row)
      until("the thread did not open") { manager.selectedFiles.firstOrNull() === files.file(thread) }
      delay(900)
    }
    closed(Place.PICTURE, "menu.picture.add")
    closed(Place.PAGE, "menu.shot.add")
    closed(Place.LINK, "menu.link.add")
    closed(Place.WORDS, "menu.text.add")
    delay(1500)
    frame("hand-message")
    val drafts = Drafts()
    var draft = drafts.readDraft(thread)
    withTimeoutOrNull(5_000) { while (draft.attachments.size < 2 || "linked" !in draft.text) { delay(200); draft = drafts.readDraft(thread) } }
    val words = "attachments=${draft.attachments.size} text='${draft.text.replace('\n', '¶').take(300)}' sent=${store.transcript(thread).size}"
    check(draft.attachments.size == 2 && "linked" in draft.text) { words }
    return words
  }

  suspend fun keys(): String {
    val said = ArrayList<String>()
    for (from in listOf("page", "address")) {
      suspend fun back() {
        ui { if (from == "page") mouse(page().component, Point(300, Place.PAGE.y)) else address().requestFocusInWindow() }
        delay(350)
      }
      back()
      val began = ui { named(owner()) }
      key(KeyEvent.VK_L, InputEvent.META_DOWN_MASK, 'l')
      val l = ui { owner() === address() && address().selectedText == address().text }
      back()
      val asked = pages.asked.count { it == "hand" }
      key(KeyEvent.VK_R, InputEvent.META_DOWN_MASK, 'r')
      val r = withTimeoutOrNull(4_000) { while (pages.asked.count { it == "hand" } == asked) delay(50); true } == true
      delay(600)
      back()
      key(KeyEvent.VK_F, InputEvent.META_DOWN_MASK, 'f')
      val f = ui { named(owner()) == "Find on page" }
      if (f) {
        type("words")
        delay(200)
        key(KeyEvent.VK_ENTER, 0, '\n')
        delay(400)
        if (from == "page") frame("hand-find")
        key(KeyEvent.VK_ESCAPE)
      }
      back()
      val zooms = ArrayList<Int>()
      // ⌘0 shows Changes everywhere in j3: 100 % is on the row of the menu and on ⌃0.
      for ((code, char) in listOf(KeyEvent.VK_EQUALS to '=', KeyEvent.VK_EQUALS to '=', KeyEvent.VK_MINUS to '-', KeyEvent.VK_0 to '0')) {
        key(code, if (code == KeyEvent.VK_0) InputEvent.CTRL_DOWN_MASK else InputEvent.META_DOWN_MASK, char)
        zooms += page().state.value.zoom
      }
      said += "from $from ($began): ⌘L=$l ⌘R=$r ⌘F=$f zoom=$zooms"
    }
    check(said.none { "=false" in it } && said.all { "[110, 125, 110, 100]" in it }) { said.joinToString("; ") }
    return said.joinToString("; ")
  }

  suspend fun tabKeys(): String {
    val trace = ArrayList<String>()
    val listen = java.awt.event.AWTEventListener { event ->
      if (event is java.awt.event.FocusEvent && event.id == java.awt.event.FocusEvent.FOCUS_GAINED) trace += named(event.component) + "/" + event.cause
    }
    java.awt.Toolkit.getDefaultToolkit().addAWTEventListener(listen, java.awt.AWTEvent.FOCUS_EVENT_MASK)
    try {
      return tabWalk(trace)
    }
    finally {
      java.awt.Toolkit.getDefaultToolkit().removeAWTEventListener(listen)
    }
  }

  private suspend fun tabWalk(trace: List<String>): String {
    ui { address().requestFocusInWindow() }
    delay(400)
    suspend fun walk(mask: Int, end: (Component?) -> Boolean): List<String> {
      val stops = arrayListOf(ui { named(owner()) })
      while (stops.size < 14) {
        key(KeyEvent.VK_TAB, mask, '\t')
        stops += ui { if (owner()?.let { SwingUtilities.isDescendingFrom(it, page().component) } == true) "page" else named(owner()) }
        if (ui { end(owner()) }) break
      }
      return stops
    }
    val there = walk(0) { it != null && SwingUtilities.isDescendingFrom(it, page().component) }
    // From the first part of the page back.
    val back = walk(InputEvent.SHIFT_DOWN_MASK) { it === address() }
    val words = "forth=${there.joinToString(" > ")} back=${back.joinToString(" > ")} focus=$trace"
    check(there.last() == "page" && back.last() == browserWord("address")) { words }
    return words
  }

  suspend fun split(): String {
    val said = ArrayList<String>()
    val other = new("Plan the release")
    store.setLabel(thread, j3.ui.LABELS.first())
    val second = open("second", other)
    fun loads() = "hand=${pages.asked.count { it == "hand" }} second=${pages.asked.count { it == "second" }}"
    fun seen() = listOf(tab, second).joinToString(" ") { each ->
      val mark = UIUtil.uiTraverser(panel(each)).filterIsInstance<ThreadButton>().firstOrNull()
      "${each.caption}[${address(each).text.substringAfterLast('/')}, mark=${mark?.accessibleContext?.accessibleName}, more=${button("More browser actions", each) != null}]"
    }
    // The row of the tab's menu: one tab never stands in two editors.
    ui {
      val action = ActionManager.getInstance().getAction("MoveTabRight")
      val context = com.intellij.ide.DataManager.getInstance().getDataContext(panel(second))
      com.intellij.openapi.actionSystem.ex.ActionUtil.invokeAction(action, context, "EditorTabPopup", null, null)
    }
    delay(2500)
    said += "windows=${ui { manager.windows.size }} ${ui { seen() }} lines=${ui { project.service<ThreadTabLines>().lines(manager.splitters).size }}"
    frame("hand-split")
    val before = loads()
    repeat(3) { ui { mouse(address(), Point(10, 10)) }; delay(200); ui { mouse(address(second), Point(10, 10)) }; delay(200) }
    check(loads() == before) { "a look loads: $before > ${loads()}" }
    said += "looks load nothing ($before)"
    val moved = drag(tab)
    said += "drag=$moved windows=${ui { manager.windows.map { w -> w.fileList.count { it is BrowserTabFile } } }} ${ui { seen() }} lines=${ui { project.service<ThreadTabLines>().lines(manager.splitters).size }}"
    frame("hand-split-after")
    check(moved) { said.last() + " " + dragged }
    val after = loads()
    ui { manager.openFile(second, true) }
    delay(500)
    ui { manager.openFile(tab, true) }
    delay(700)
    check(loads() == after) { "a look loads after the drag: $after > ${loads()}" }
    val menu = rightClick(Place.LINK)
    said += "menu after the drag=${ui { rows(menu).size }} rows"
    ui { MenuSelectionManager.defaultManager().clearSelectedPath() }
    ui { for (each in manager.windows.drop(1)) for (file in each.fileList) each.closeFile(file) }
    return said.joinToString("; ")
  }

  private var dragged = ""

  /** Drags the tab of [file] into the middle of the other editor window, by the events of a mouse. True when it is there after it. */
  private suspend fun drag(file: BrowserTabFile): Boolean {
    val label = ui {
      manager.windows.firstNotNullOf { w ->
        (w.tabbedPane.tabs as? com.intellij.ui.tabs.impl.JBTabsImpl)?.let { all -> all.tabs.firstOrNull { it.`object` === file }?.let(all::getTabLabel) }
      }
    }
    val from = ui { manager.windows.first { file in it.fileList } }
    val to = ui { manager.windows.first { it !== from } }
    // The middle of the other editor: at its edge a drop makes a third one.
    val goal = ui { to.tabbedPane.component.let { all -> SwingUtilities.convertPoint(all, all.width / 2, all.height / 2, label) } }
    fun send(id: Int, x: Int, y: Int, mask: Int) = IdeEventQueue.getInstance().postEvent(MouseEvent(label, id, System.currentTimeMillis(), mask, x, y, 1, false, MouseEvent.BUTTON1))
    val start = Point(label.width / 2, label.height / 2)
    ui { send(MouseEvent.MOUSE_PRESSED, start.x, start.y, InputEvent.BUTTON1_DOWN_MASK) }
    for (step in 1..20) {
      ui { send(MouseEvent.MOUSE_DRAGGED, start.x + (goal.x - start.x) * step / 20, start.y + (goal.y - start.y) * step / 20, InputEvent.BUTTON1_DOWN_MASK) }
      delay(40)
    }
    // The platform takes the tab out of its row a moment after the pointer left it.
    delay(400)
    dragged = ui { "from ${label.locationOnScreen} by $goal, label ${label.size}, showing ${label.isShowing}, front $front" }
    ui { send(MouseEvent.MOUSE_RELEASED, goal.x, goal.y, 0) }
    delay(2500)
    return ui { manager.windows.any { it !== from && file in it.fileList } && (file !in from.fileList) }
  }

  suspend fun narrow(): String {
    val windows = ToolWindowManager.getInstance(project)
    // One on each side.
    ui { for (id in listOf("Threads", "Changes")) checkNotNull(windows.getToolWindow(id)) { "no window $id" }.show() }
    delay(1200)
    val least = ui { window.minimumSize }
    val said = ArrayList<String>()
    for (wide in listOf(360, 300, 240)) {
      // The side windows give and take a part of each change: a few steps lead there.
      repeat(8) {
        ui { window.setSize(window.width + wide - panel().width, 700); window.validate() }
        delay(300)
      }
      delay(600)
      said += room()
      for ((id, name) in listOf(J3_LIGHT to "light", J3_DARK to "dark")) {
        theme(id)
        frame("hand-narrow-$wide-$name")
      }
    }
    check(said.all { "badge=true dots=true pageCovered=false" in it } && said.take(2).all { "hostWhole=true" in it }) { "least=${least.width} " + said.joinToString("; ") }
    val open = ui { listOf("Threads", "Changes").filter { windows.getToolWindow(it)?.isVisible == true } }
    return "least=${least.width} sides=$open " + said.joinToString("; ")
  }

  private suspend fun room(): String {
    val said = ui {
      val field = address()
      val bar = panel()
      val view = page().component
      val middle = SwingUtilities.getDeepestComponentAt(bar, view.x + view.width / 2, SwingUtilities.convertPoint(view, 0, view.height / 2, bar).y)
      val more = button("More browser actions")
      val mark = UIUtil.uiTraverser(bar).filterIsInstance<ThreadButton>().firstOrNull()
      fun whole(part: Component?) = part != null && part.isShowing && part.width >= part.preferredSize.width && SwingUtilities.convertRectangle(part.parent, part.bounds, bar).let { it.x >= 0 && it.x + it.width <= bar.width }
      val host = field.getFontMetrics(field.font).stringWidth(j3.ui.web.browserSite(field.text).orEmpty())
      "window=${window.width} tab=${bar.width} address=${field.width} host=$host hostWhole=${field.width >= host} badge=${whole(mark)} dots=${whole(more)} pageCovered=${!SwingUtilities.isDescendingFrom(middle, view)}"
    }
    return said
  }

  suspend fun rename(): String {
    val controller = project.service<ThreadsController>()
    val said = ArrayList<String>()
    val other = new("Plan the release")
    ui { manager.openFile(files.file(other), true); manager.openFile(files.file(thread), true) }
    delay(2000)
    for (place in listOf("tab", "row")) {
      if (place == "row") {
        ui { ToolWindowManager.getInstance(project).getToolWindow("Threads")?.activate(null, true) }
        delay(1200)
      }
      val began = ui { named(owner()) } + ui {
        val map = com.intellij.openapi.keymap.KeymapManager.getInstance().activeKeymap
        val context = com.intellij.ide.DataManager.getInstance().getDataContext(owner())
        map.getActionIds(javax.swing.KeyStroke.getKeyStroke(KeyEvent.VK_F6, InputEvent.SHIFT_DOWN_MASK)).joinToString(",", " (${map.name}: ", ")") { id ->
          val action = ActionManager.getInstance().getAction(id)
          val event = com.intellij.openapi.actionSystem.AnActionEvent.createEvent(action, context, null, "keyboard shortcut", com.intellij.openapi.actionSystem.ActionUiKind.NONE, null)
          com.intellij.openapi.actionSystem.ex.ActionUtil.updateAction(action, event)
          "$id=${event.presentation.isEnabled}"
        }
      }
      // In the list the key is for the row with the focus, which `rename-shots` has: here only the click counts.
      if (place == "tab") key(KeyEvent.VK_F6, InputEvent.SHIFT_DOWN_MASK) else ui { controller.renames.begin(thread, j3.ui.RenamePlace.ROW) }
      delay(900)
      val opened = ui { controller.renames.now.value?.place?.name }
      type("Not kept")
      delay(300)
      frame("hand-rename-$place")
      // A click into the chat, which is no part of the field.
      ui { panelOf(files.file(thread)).let { mouse(it, Point(it.width / 2, it.height / 3)) } }
      delay(900)
      said += "$place: from=$began field=$opened afterClick=${ui { controller.renames.now.value?.place?.name ?: "closed" }} title=${store.get(thread)?.title}"
      if (ui { controller.renames.now.value } != null) key(KeyEvent.VK_ESCAPE)
    }
    check(said.all { "closed title=Round the cart totals" in it && "field=null" !in it }) { said.joinToString("; ") }
    return said.joinToString("; ")
  }

  private fun panelOf(file: com.intellij.openapi.vfs.VirtualFile): Container = manager.getEditors(file).first().component
}
