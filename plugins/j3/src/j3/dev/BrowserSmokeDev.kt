package j3.dev

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.ui.mac.foundation.Foundation
import com.intellij.ui.mac.foundation.ID
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import j3.J3Paths
import j3.browser.WebCommand
import j3.browser.WebReply
import j3.talk.BrowserGate
import j3.ui.web.BrowserTabFile
import j3.ui.web.browserCall
import j3.ui.web.openBrowserTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/** The trial acts as the user: it allows each site before the agent acts on it. */
private fun trial(thread: String) = BrowserGate { address, _ ->
  j3.sessions.ThreadSessions.getInstance().talk.allowBrowserSite(thread, address)
  true
}

private const val DIAGNOSTIC_FIXTURE = """
  <link rel="stylesheet" href="shared/missing.css?token=j3-smoke-query#j3-smoke-fragment">
  <script>console.error("TypeError: j3-smoke-console")</script>
"""

private fun smokeHome(): Boolean {
  if (!ApplicationManager.getApplication().isInternal) return false
  val user = Path.of(System.getProperty("user.home"))
  val root = user.resolve(".j3-dev-jcef")
  val paths = listOf(J3Paths.home(), PathManager.getConfigDir(), PathManager.getSystemDir(), PathManager.getPluginsDir(), PathManager.getLogDir())
  if (!trialFolders(user, paths) || paths != listOf("home", "config", "system", "plugins", "log").map(root::resolve)) return false
  val default = paths[2].resolve("jcef_cache")
  val cache = Path.of(System.getProperty("ide.browser.jcef.cache.path", default.toString()))
  return (cache == default || cache == root.resolve("jcef")) && !Files.isSymbolicLink(cache) &&
         !Files.isSymbolicLink(cache.resolveSibling("jcef_cache_temp")) &&
         Registry.intValue("ide.browser.jcef.debug.port", -1) == -1 && !Registry.`is`("ide.browser.jcef.debug.port.random.enabled", false) &&
         Registry.`is`("ide.browser.jcef.component.update.disable", false)
}

private val COLOURS = listOf(0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00)

private fun fourColours(): ByteArray {
  val image = java.awt.image.BufferedImage(120, 60, java.awt.image.BufferedImage.TYPE_INT_RGB)
  for (x in 0 until 120) for (y in 0 until 60) image.setRGB(x, y, COLOURS[x / 60 + y / 30 * 2])
  return java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(image, "png", it) }.toByteArray()
}

/** Make no outgoing connection. A random path and a fresh cookie name isolate each check on loopback. */
internal class LocalPages(private val run: String) : AutoCloseable {
  private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
  private val host = "127.0.0.1:" + server.address.port
  private val prefix = "/" + UUID.randomUUID().toString() + "/"
  val base = "http://$host$prefix"
  @Volatile var escaped = false
    private set
  /** The pages of this server that were asked for. */
  val asked = java.util.concurrent.ConcurrentLinkedQueue<String>()

  fun start() {
    server.createContext("/") { request -> request.use { respond(it) } }
    server.start()
  }

  override fun close() = server.stop(0)

  private fun respond(request: HttpExchange) {
    val path = request.requestURI.rawPath
    if (request.requestMethod != "GET" || request.requestHeaders.getFirst("Host") != host || !path.startsWith(prefix)) {
      request.sendResponseHeaders(404, -1)
      return
    }
    val cookie = "j3smoke$run"
    val marker = request.requestHeaders["Cookie"].orEmpty().flatMap { it.split(';') }.map { it.trim() }
      .firstOrNull { it.startsWith("$cookie=") }?.substringAfter('=')
    val step = path.removePrefix(prefix)
    asked += step
    if (step == "blocked") escaped = true
    val title = when (step) {
      "link" -> "Link"
      "far" -> "Far"
      "dark" -> "Dark"
      "loop" -> "Loop"
      "menu" -> "Menu"
      "start" -> if (marker == null) "Controls" else "Unexpected"
      "agent" -> if (marker == null) "Private" else "Unexpected"
      "agent-check" -> if (marker == "private") "AgentReady" else "Unexpected"
      "other" -> if (marker == null) "Separate" else "Unexpected"
      "user" -> if (marker == "user") "SignedIn" else "Unexpected"
      "restart" -> if (marker == "user") "Restored" else "Unexpected"
      else -> {
        request.sendResponseHeaders(404, -1)
        return
      }
    }
    val set = when (step) {
      "start" -> "user"
      "agent", "loop" -> "private"
      else -> null
    }
    if (set != null) {
      request.responseHeaders.set("Set-Cookie", "$cookie=$set; Max-Age=3600; Path=/; HttpOnly; SameSite=Lax")
    }
    request.responseHeaders.set("Content-Type", "text/html; charset=utf-8")
    request.responseHeaders.set("Cache-Control", "no-store")
    // Each at a place of its own, for a right click there.
    val places = if (step != "menu") "" else """<style>.at{position:absolute;left:20px;margin:0;padding:4px;height:16px;width:160px;background:#fff}</style>
      <a class="at" style="top:300px" href="other">link</a><input class="at" style="top:340px" value="words" onselect="document.title='Selected'">
      <input class="at" style="top:380px" type="password" value="j3-smoke-password">
      <img class="at" style="top:440px;padding:0;height:60px;width:120px" src="data:image/png;base64,${java.util.Base64.getEncoder().encodeToString(fourColours())}">"""
    // For a click of an agent on a page that is scrolled: a button whose words are an element of their own, and one that is covered.
    val far = if (step != "far") "" else """<button style="position:absolute;top:2000px;left:40px" onclick="document.title='FarClicked'"><span>Far away</span></button>
      <button style="position:absolute;top:2200px;left:40px;width:160px" onclick="document.title='Unexpected'">Under a cover</button>
      <div style="position:absolute;top:2180px;left:0;width:400px;height:120px;background:#ccd">cover</div>"""
    // The loop asks the other server all the time, in a frame. A script of a private page that was allowed can ask it, as before.
    val target = request.requestURI.rawQuery?.takeIf { it.startsWith("http://127.0.0.1:") && '\'' !in it }.orEmpty()
    val loop = if (step != "loop") "" else """<iframe id="f"></iframe><script>setInterval(() => {
      document.getElementById('f').src = '$target?' + Math.random() }, 25)</script>"""
    request.responseHeaders.set("Content-Security-Policy",
                                (if (step == "loop") "frame-src *; " else if (step == "menu") "img-src data:; " else "") + "default-src 'none'; style-src 'self' 'unsafe-inline'; script-src 'unsafe-inline'; base-uri 'none'; form-action 'none'")
    val body = """
      <!doctype html><meta charset="utf-8"><title>$title</title>
      ${if (step == "dark") "<meta name=\"color-scheme\" content=\"dark\"><p>Words on dark</p>" else ""}
      ${if (step == "start") DIAGNOSTIC_FIXTURE else ""}
      <style>body{height:4000px}button,input{margin:12px;padding:12px;display:block}</style>
      <button onclick="${if (step == "link") "location.href='$target'" else "document.title='Clicked'"}">Activate</button>
      <input aria-label="Trial field" oninput="if(this.value==='hello')document.title='Typed'"
        onkeydown="if(event.key==='Enter')document.title='Pressed'">
      <input type="password" value="j3-smoke-password" aria-label="Password">
      $loop
      $places
      $far
      <script>window.onscroll=()=>{if(scrollY>0)document.title='Scrolled'}</script>
    """.trimIndent().toByteArray()
    request.sendResponseHeaders(200, body.size.toLong())
    request.responseBody.write(body)
  }
}

/** A press of the mouse in the middle of this part, by the events that the window gets for one. */
internal fun java.awt.Component.press() {
  for (id in listOf(java.awt.event.MouseEvent.MOUSE_ENTERED, java.awt.event.MouseEvent.MOUSE_PRESSED, java.awt.event.MouseEvent.MOUSE_RELEASED)) {
    val held = if (id == java.awt.event.MouseEvent.MOUSE_PRESSED) java.awt.event.InputEvent.BUTTON1_DOWN_MASK else 0
    dispatchEvent(java.awt.event.MouseEvent(this, id, System.currentTimeMillis(), held, width / 2, height / 2, 1, false, java.awt.event.MouseEvent.BUTTON1))
  }
}

private class SmokeRun(private val project: Project, private val fixture: LocalPages, private val run: String) {
  private val tabs = mutableListOf<BrowserTabFile>()
  // Threads that are there: of a deleted one the bar hides who has the tab, with its buttons.
  private val first = thread("Browser trial")
  private val second = thread("Another trial")
  var step = "start"
    private set

  private fun thread(title: String) = j3.sessions.ThreadSessions.getInstance().store.create(J3Paths.workspace().toString(), "replay", null, title).id

  private suspend fun open(path: String, expected: String, privateProfile: Boolean = false, owner: String = first): BrowserTabFile {
    step = "open-$path"
    if (privateProfile) j3.sessions.ThreadSessions.getInstance().talk.allowBrowserSite(owner, fixture.base + path)
    val tab = withContext(Dispatchers.EDT) {
      checkNotNull(openBrowserTab(project, owner, fixture.base + path, privateProfile)).also { tabs.add(it) }
    }
    waitTitle(tab, expected)
    return tab
  }

  private suspend fun waitTitle(tab: BrowserTabFile, expected: String) {
    check(withTimeoutOrNull(23_000) {
      while (tab.caption != expected) {
        check(tab.caption != "Unexpected")
        delay(65)
      }
      true
    } == true)
  }

  private suspend fun request(tab: BrowserTabFile, op: String, command: WebCommand): WebReply {
    step = op
    val result = browserCall(tab.threadId, op, tab.tabId, command, trial(tab.threadId)) { true }
    check(!result.error)
    return result
  }

  private suspend fun read(tab: BrowserTabFile): String {
    val before = step
    val place = "read-${tab.caption}"
    step = place
    return checkNotNull(withTimeoutOrNull(5_000) {
      var text: String? = null
      while (text == null) {
        val reply = browserCall(tab.threadId, "read", tab.tabId, WebCommand.Read, trial(tab.threadId)) { true }
        // The pages are of this check: what they say can stand in its line.
        step = "$place-error=${reply.error}-'${reply.text.take(160).replace('\n', '|')}'"
        if (!reply.error && "button Activate" in reply.text) text = reply.text else delay(100)
      }
      text
    }).also { step = before }
  }

  private fun ref(text: String, label: String): String {
    val line = text.lineSequence().first { it.endsWith("] $label") }
    return line.substringAfter('[').substringBefore(']')
  }

  /** The fixture reports one missing stylesheet and a script error. A new document must clear both. */
  private suspend fun diagnostics(tab: BrowserTabFile, broken: Boolean) {
    val source = if (tab.threadId == first) "loopback" else "local"
    step = "diagnostics-$source-read"
    check(withTimeoutOrNull(4_000) {
      while (true) {
        val reply = browserCall(tab.threadId, "diagnostics", tab.tabId, WebCommand.Diagnostics, trial(tab.threadId)) { true }
        if (!reply.error) {
          check(reply.png == null && "j3-smoke-" !in reply.text && "j3smoke" !in reply.text && "token=" !in reply.text)
          val data = Json.parseToJsonElement(reply.text).jsonObject
          val viewport = data.getValue("viewport").jsonObject
          check(viewport.getValue("width").jsonPrimitive.int > 0 && viewport.getValue("height").jsonPrimitive.int > 0)
          val missing = data.getValue("resources").jsonArray.any {
            val row = it.jsonObject
            row["path"]?.jsonPrimitive?.content?.endsWith("missing.css") == true && row["status"]?.jsonPrimitive?.intOrNull == 404
          }
          val error = data.getValue("console").jsonArray.any {
            val row = it.jsonObject
            row["category"]?.jsonPrimitive?.content == "type_error" && row.getValue("count").jsonPrimitive.int > 0
          }
          step = "diagnostics-$source-missing=$missing-error=$error"
          if (!broken) check(!missing && !error)
          if (!broken || missing && error) break
        }
        delay(100)
      }
      true
    } == true)
  }

  private suspend fun boardCheck() {
    val root = J3Paths.home().resolve("board-check")
    if (!Files.isDirectory(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
    step = "board-open"
    val store = j3.sessions.ThreadSessions.getInstance().store
    val thread = store.create(root.toString(), "replay", null, "Local board")
    try {
      val tab = withContext(Dispatchers.EDT) {
        val manager = FileEditorManager.getInstance(project)
        val owner = j3.ui.files.Owner(thread.id, thread.projectPath, thread.workDir)
        val path = "pages/index.html"
        check(j3.ui.right.openInEditor(project, thread.workDir, path, owner = owner, html = true))
        manager.openFiles.filterIsInstance<BrowserTabFile>().single { it.threadId == thread.id }.also { tabs.add(it) }
      }
      step = "board-styles"
      waitTitle(tab, "BoardStyled")
      delay(500)
      val png = checkNotNull(request(tab, "screenshot", WebCommand.Screenshot).png)
      Files.write(J3Paths.home().resolve("board-${UUID.randomUUID()}.png"), png, java.nio.file.StandardOpenOption.CREATE_NEW)
    }
    finally {
      store.delete(thread.id)
    }
  }

  private suspend fun localHtml() {
    step = "local-html"
    val root = Files.createTempDirectory(J3Paths.home(), "html-")
    val file = root.resolve("Local #1.html")
    val css = root.resolve("style.css")
    val script = root.resolve("check.js")
    val store = j3.sessions.ThreadSessions.getInstance().store
    val thread = store.create(root.toString(), "replay", null, "Local HTML")
    try {
      Files.writeString(css, "body { color: rgb(1, 2, 3) }")
      Files.writeString(script, "document.title = getComputedStyle(document.body).color === 'rgb(1, 2, 3)' ? 'Сторінка' : 'Unexpected'")
      Files.writeString(file, """<!doctype html><link rel="stylesheet" href="style.css"><button>Activate</button><script src="check.js"></script>
        $DIAGNOSTIC_FIXTURE
        <script>window.open('${fixture.base}blocked'); location.href='${fixture.base}blocked';</script>""")
      val tab = withContext(Dispatchers.EDT) {
        val manager = FileEditorManager.getInstance(project)
        val conversation = project.service<j3.ui.chat.ThreadFiles>().file(thread.id)
        manager.openFile(conversation, true)
        try {
          val window = checkNotNull(com.intellij.openapi.wm.ToolWindowManager.getInstance(project).getToolWindow("Files"))
          window.show()
          step = "files-row"
          val name = file.fileName.toString()
          val panel = checkNotNull(withTimeoutOrNull(8000) {
            var files: j3.ui.right.FilesTab? = null
            while (files == null || !files.hasRowForDev(name)) {
              delay(100)
              files = com.intellij.util.ui.UIUtil.findComponentOfType(window.component, j3.ui.right.FilesTab::class.java)
            }
            files
          })
          step = "files-click"
          check(panel.clickRightOfLabelForDev(name).startsWith("row="))
          val opened = checkNotNull(withTimeoutOrNull(8000) {
            while (manager.openFiles.none { it is BrowserTabFile && it.threadId == thread.id }) {
              check(manager.openFiles.none { it.path == file.toString() })
              delay(75)
            }
            manager.openFiles.filterIsInstance<BrowserTabFile>().single { it.threadId == thread.id }.also { tabs.add(it) }
          })
          step = "files-project-root"
          manager.openFile(conversation, true)
          val projectRoot = j3.ui.files.Owner(null, thread.projectPath, thread.workDir)
          check(j3.ui.right.openInEditor(project, thread.workDir, name, owner = projectRoot, html = true))
          check(manager.selectedFiles.firstOrNull() == opened)
          opened
        }
        finally {
          manager.closeFile(conversation)
        }
      }
      step = "local-assets"
      waitTitle(tab, "Сторінка")
      delay(350)
      check(!fixture.escaped)
      check(browserCall(thread.id, "navigate", tab.tabId, WebCommand.Navigate(fixture.base + "blocked"), trial(thread.id)) { true }.error)
      read(tab)
      diagnostics(tab, broken = true)
      check(browserCall(second, "read", tab.tabId, WebCommand.Read, trial(second)) { true }.error)
    }
    finally {
      store.delete(thread.id)
      check(browserCall(thread.id, "read", tabs.firstOrNull { it.threadId == thread.id }?.tabId, WebCommand.Read, trial(thread.id)) { true }.error)
      for (path in listOf(file, css, script, root)) Files.deleteIfExists(path)
    }
  }

  /** Only the isolated Mac trial. Chromium sets the window title when its frontend attaches to our loopback page. */
  private fun inspectors(close: Boolean = false): List<Long> {
    val ids = mutableListOf<Long>()
    val target = fixture.base.substringAfter("http://").substringBefore('/')
    Foundation.executeOnMainThread(true, true) {
      val app = Foundation.invoke("NSApplication", "sharedApplication")
      val windows = Foundation.NSArray(Foundation.invoke(app, "windows"))
      for (window in windows.list) {
        if (Foundation.invoke(window, "isVisible").toInt() == 0) continue
        val title = Foundation.toStringViaUTF8(Foundation.invoke(window, "title")).orEmpty()
        if (!title.startsWith("DevTools - $target/")) continue
        ids.add(Foundation.invoke(window, "windowNumber").toLong())
        if (close) Foundation.invoke(window, "performClose:", ID.NIL)
      }
    }
    return ids
  }

  /** Presses the button of [tab] that a screen reader calls [name]: its tooltip can say more. It must be there to press, as for the user. */
  private suspend fun clickToolbar(tab: BrowserTabFile, name: String) = withContext(Dispatchers.EDT) {
    fun find(c: java.awt.Component): javax.swing.AbstractButton? {
      if (c is javax.swing.AbstractButton && c.isShowing && c.isEnabled && c.accessibleContext.accessibleName == name) return c
      return (c as? java.awt.Container)?.components?.firstNotNullOfOrNull(::find)
    }
    val panel = FileEditorManager.getInstance(project).getEditors(tab).first().component
    // The control label follows the tab state on the next UI update.
    val button = withTimeoutOrNull(1_500) {
      var found = find(panel)
      while (found == null) {
        delay(30)
        found = find(panel)
      }
      found
    }
    checkNotNull(button).doClick()
  }

  /** Presses the row [name] behind the three dots of [tab]. */
  private suspend fun clickMenu(tab: BrowserTabFile, name: String) {
    // The window of the developer tools can be in front: a menu of j3 closes when the user is elsewhere.
    comeToFront(project)
    clickToolbar(tab, "More browser actions")
    withContext(Dispatchers.EDT) {
      val row = withTimeoutOrNull(3_000) {
        fun find() = (javax.swing.MenuSelectionManager.defaultManager().selectedPath.firstOrNull()?.component as? javax.swing.JPopupMenu)
          ?.components?.filterIsInstance<javax.swing.JMenuItem>()?.firstOrNull { it.isShowing && it.isEnabled && it.text == name }
        var found = find()
        while (found == null) {
          delay(30)
          found = find()
        }
        found
      }
      checkNotNull(row).press()
    }
  }

  /** Answers the question of Resume for a local page with yes. It is modal: what waits for it must run beside it. */
  private suspend fun allowResume() = withContext(Dispatchers.EDT + com.intellij.openapi.application.ModalityState.any().asContextElement()) {
    fun find(c: java.awt.Component): javax.swing.JButton? =
      (c as? javax.swing.JButton)?.takeIf { it.isShowing && it.text == "Allow" } ?: (c as? java.awt.Container)?.components?.firstNotNullOfOrNull(::find)
    val button = withTimeoutOrNull(5_000) {
      var found: javax.swing.JButton? = null
      while (found == null) {
        delay(30)
        found = java.awt.Window.getWindows().filterIsInstance<javax.swing.JDialog>().firstOrNull { it.isShowing && it.title == "Browser Access" }?.let(::find)
      }
      found
    }
    checkNotNull(button).doClick()
  }

  private suspend fun inspector(tab: BrowserTabFile) {
    step = "developer-tools"
    suspend fun click() {
      clickMenu(tab, j3.ui.web.browserWord("tools"))
      check(withContext(Dispatchers.EDT) { java.awt.Window.getWindows().none { it is javax.swing.JDialog && it.isShowing && it.title == "Developer Tools" } })
    }
    click()
    while (inspectors().isEmpty()) delay(100)
    val first = inspectors().single()
    click()
    delay(350)
    check(inspectors(close = true).single() == first)
    while (inspectors().isNotEmpty()) delay(100)
    delay(250)
    click()
    while (inspectors().isEmpty()) delay(100)
    check(inspectors(close = true).size == 1)
    while (inspectors().isNotEmpty()) delay(100)
  }

  /** Where the user goes by the address needs no question for the agent; where a page went by itself does, until the user types it again. */
  private suspend fun typed() = LocalPages("$run-2").use { other ->
    other.start()
    val tab = open("user", "SignedIn")
    suspend fun click(): Boolean {
      val button = ref(read(tab), "button Activate")
      var preview: Boolean? = null
      val reply = browserCall(first, "click", tab.tabId, WebCommand.Click(button), BrowserGate { _, user -> preview = user; true }) { true }
      // A press that leaves the page is answered as stale.
      check(!reply.error || tab.caption == "Link" || tab.caption == "Separate")
      return checkNotNull(preview)
    }
    step = "typed-address"
    type(tab, fixture.base + "link?" + other.base + "other")
    waitTitle(tab, "Link")
    check(click())
    step = "typed-link"
    // The press of the agent followed the link of the page to the second server.
    waitTitle(tab, "Separate")
    check(!click())
    waitTitle(tab, "Clicked")
    step = "typed-same"
    // Enter on the address of the page itself loads it again, and counts no more than Reload.
    type(tab, other.base + "other")
    waitTitle(tab, "Separate")
    check(!click())
    waitTitle(tab, "Clicked")
    step = "typed-again"
    type(tab, other.base + "other?typed")
    waitTitle(tab, "Separate")
    check(click())
  }

  /** The user goes to another local server in a tab of the agent, whose page asks that server all the time. */
  private suspend fun shared() = LocalPages("$run-3").use { other ->
    other.start()
    step = "shared-open"
    val opened = browserCall(first, "open", null, WebCommand.Navigate(fixture.base + "loop?" + other.base + "other"), trial(first)) { true }
    check(!opened.error)
    val tab = withContext(Dispatchers.EDT) {
      FileEditorManager.getInstance(project).openFiles.filterIsInstance<BrowserTabFile>().single { it.tabId == opened.text }.also { tabs.add(it) }
    }
    waitTitle(tab, "Loop")
    delay(400)
    check(other.asked.isEmpty())
    step = "shared-typed"
    type(tab, other.base + "agent")
    waitTitle(tab, "Private")
    check(other.asked.toList() == listOf("agent"))
    step = "shared-agent"
    val button = ref(read(tab), "button Activate")
    check(!browserCall(first, "click", tab.tabId, WebCommand.Click(button), BrowserGate { _, user -> user }) { true }.error)
    waitTitle(tab, "Clicked")
    step = "shared-back"
    clickToolbar(tab, "Back")
    waitTitle(tab, "Loop")
    type(tab, fixture.base + "agent-check")
    waitTitle(tab, "AgentReady")
  }

  /** A right click of the user on a link, a field and a password: what the menu is told, and an edit that reaches the field. No menu is opened, and nothing goes to the clipboard. */
  private suspend fun menus() {
    val tab = open("menu", "Menu")
    step = "menu-spots"
    delay(400)
    suspend fun click(y: Int): j3.browser.WebSpot = withContext(Dispatchers.EDT) {
      val view = checkNotNull(j3.ui.web.browserViewOf(tab.tabId))
      val shown = view.onMenu
      val spots = ArrayList<j3.browser.WebSpot>()
      view.onMenu = { spots += it }
      try {
        val target = checkNotNull(javax.swing.SwingUtilities.getDeepestComponentAt(view.component, 40, y))
        val at = javax.swing.SwingUtilities.convertPoint(view.component, 40, y, target)
        for (id in listOf(java.awt.event.MouseEvent.MOUSE_PRESSED, java.awt.event.MouseEvent.MOUSE_RELEASED)) {
          target.dispatchEvent(java.awt.event.MouseEvent(target, id, System.currentTimeMillis(), java.awt.event.InputEvent.BUTTON3_DOWN_MASK, at.x, at.y, 1,
                                                         id == java.awt.event.MouseEvent.MOUSE_PRESSED, java.awt.event.MouseEvent.BUTTON3))
        }
        withTimeoutOrNull(3_000) { while (spots.isEmpty()) delay(50) }
        delay(200)
        spots.single()
      }
      finally {
        view.onMenu = shown
      }
    }
    check(click(308).let { it.link == fixture.base + "other" && !it.field && it.picture == null })
    step = "menu-password"
    check(click(388).let { it.field && j3.browser.WebEdit.COPY !in it.can && j3.browser.WebEdit.CUT !in it.can })
    step = "menu-field"
    val field = click(348)
    check(field.field && j3.browser.WebEdit.COPY in field.can)
    check(withContext(Dispatchers.EDT) { checkNotNull(j3.ui.web.browserViewOf(tab.tabId)).edit(j3.browser.WebEdit.SELECT_ALL, field) })
    waitTitle(tab, "Selected")
    for (zoomed in listOf(false, true)) {
      step = "menu-picture-zoom=$zoomed"
      if (zoomed) {
        withContext(Dispatchers.EDT) { checkNotNull(j3.ui.web.browserViewOf(tab.tabId)).zoom(1) }
        delay(500)
      }
      val picture = click(if (zoomed) 506 else 460)
      check(picture.hasPicture && picture.picture == null)
      val png = checkNotNull(withContext(Dispatchers.EDT) { checkNotNull(j3.ui.web.browserViewOf(tab.tabId)).picture(picture) })
      val cut = javax.imageio.ImageIO.read(png.inputStream())
      val (right, down) = cut.width - 4 to cut.height - 4
      check(listOf(cut.getRGB(3, 3), cut.getRGB(right, 3), cut.getRGB(3, down), cut.getRGB(right, down)).map { it and 0xFFFFFF } == COLOURS)
    }
    step = "menu-screenshot"
    check((withContext(Dispatchers.EDT) { checkNotNull(j3.ui.web.browserViewOf(tab.tabId)).run { screenshot(document) } }?.size ?: 0) > 8)
  }

  /** Types [address] into the bar of [tab] and presses Enter. */
  private suspend fun type(tab: BrowserTabFile, address: String) = withContext(Dispatchers.EDT) {
    fun find(c: java.awt.Component): javax.swing.text.JTextComponent? =
      (c as? javax.swing.text.JTextComponent)?.takeIf { it.isShowing && it.isEditable } ?: (c as? java.awt.Container)?.components?.firstNotNullOfOrNull(::find)
    val field = checkNotNull(find(FileEditorManager.getInstance(project).getEditors(tab).first().component))
    field.text = address
    val enter = javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ENTER, 0)
    field.actionMap.get(field.getInputMap(javax.swing.JComponent.WHEN_FOCUSED).get(enter)).actionPerformed(java.awt.event.ActionEvent(field, 0, ""))
  }

  suspend fun run(restart: Boolean) {
    if (restart) {
      read(open("restart", "Restored"))
      open("other", "Separate", true)
      return
    }
    comeToFront(project)
    localHtml()
    boardCheck()
    val user = open("start", "Controls")
    diagnostics(user, broken = true)
    step = "diagnostics-owner"
    check(browserCall(second, "diagnostics", user.tabId, WebCommand.Diagnostics, trial(second)) { true }.error)
    step = "diagnostics-take-over"
    clickToolbar(user, "Take over")
    check(browserCall(first, "diagnostics", user.tabId, WebCommand.Diagnostics, trial(first)) { true }.error)
    step = "diagnostics-resume"
    clickToolbar(user, "Resume")
    // A local page that nobody typed: the agent gets it only after a yes.
    allowResume()
    diagnostics(user, broken = false)
    inspector(user)
    val text = read(user)
    delay(250)
    val image = withContext(Dispatchers.EDT) {
      val panel = FileEditorManager.getInstance(project).getEditors(user).first().component
      val image = java.awt.image.BufferedImage(panel.width, panel.height, java.awt.image.BufferedImage.TYPE_INT_RGB)
      val g = image.createGraphics()
      try { panel.printAll(g) } finally { g.dispose() }
      image
    }
    Files.newOutputStream(J3Paths.home().resolve("browser-${UUID.randomUUID()}.png"), java.nio.file.StandardOpenOption.CREATE_NEW).use {
      javax.imageio.ImageIO.write(image, "png", it)
    }
    check("j3-smoke-password" !in text)
    val button = ref(text, "button Activate")
    val input = ref(text, "textbox Trial field")
    step = "owner"
    check(browserCall(second, "read", user.tabId, WebCommand.Read, trial(second)) { true }.error)
    check(user.tabId !in browserCall(second, "list", null, null, trial(second)) { true }.text)
    step = "revoked"
    check(browserCall(first, "click", user.tabId, WebCommand.Click(button), trial(first)) { false }.error)
    check(user.caption == "Controls")
    val picture = request(user, "screenshot", WebCommand.Screenshot)
    check((picture.png?.size ?: 0) > 8)
    request(user, "click", WebCommand.Click(button))
    waitTitle(user, "Clicked")
    request(user, "click", WebCommand.Click(input))
    request(user, "type", WebCommand.Type("hello"))
    waitTitle(user, "Typed")
    request(user, "press", WebCommand.Press("Enter"))
    waitTitle(user, "Pressed")
    request(user, "scroll", WebCommand.Scroll(250))
    waitTitle(user, "Scrolled")
    request(user, "navigate", WebCommand.Navigate(fixture.base + "user"))
    waitTitle(user, "SignedIn")
    read(user)
    diagnostics(user, broken = false)
    step = "stale"
    check(browserCall(first, "click", user.tabId, WebCommand.Click(button), trial(first)) { true }.error)
    step = "open-agent"
    val opened = browserCall(first, "open", null, WebCommand.Navigate(fixture.base + "agent"), trial(first)) { true }
    check(!opened.error)
    val agent = withContext(Dispatchers.EDT) {
      FileEditorManager.getInstance(project).openFiles.filterIsInstance<BrowserTabFile>()
        .single { it.tabId == opened.text && it.threadId == first && it.agentCreated }.also { tabs.add(it) }
    }
    waitTitle(agent, "Private")
    inspector(agent)
    read(agent)
    request(agent, "navigate", WebCommand.Navigate(fixture.base + "agent-check"))
    waitTitle(agent, "AgentReady")
    open("other", "Separate", true, second)
    typed()
    shared()
    menus()
    // Give Chromium's cookie store time to write before requesting an ordinary app quit.
    delay(1_000)
  }

  suspend fun close() = withContext(NonCancellable + Dispatchers.EDT) {
    if (!project.isDisposed) {
      val manager = FileEditorManager.getInstance(project)
      tabs.asReversed().forEach { manager.closeFile(it) }
    }
    for (id in listOf(first, second)) j3.sessions.ThreadSessions.getInstance().store.delete(id)
  }
}

/**
 * `browser-quit`: ends the app of a trial as ⌘Q does, without its question. Once the engine is loaded, the first request of the system to end the
 * process does nothing, and the second one saves nothing. Only in a dev home, and never of j3 itself.
 */
internal suspend fun browserQuit(): String {
  val home = J3Paths.home()
  val dev = Path.of(System.getProperty("user.home"))
  val isolated = generateSequence(home) { it.parent }.any { it.parent == dev && it.fileName.toString().startsWith(".j3-dev-") }
  if (!isolated) return "not run: not a dev home"
  ApplicationManager.getApplication().invokeLater({ com.intellij.openapi.application.ex.ApplicationManagerEx.getApplicationEx().exit(false, true) },
                                                  com.intellij.openapi.application.ModalityState.nonModal())
  return "ends"
}

/** browser-smoke, then browser-smoke-restart <run> in a new process. Report only fixed labels and a synthetic run id. */
internal suspend fun browserSmoke(project: Project, prior: String? = null): String = withContext(Dispatchers.IO) {
  var step = "folders"
  try {
    if (!smokeHome()) return@withContext "not run: isolated trial folders and disabled component updates required"
    val pid = ProcessHandle.current().pid()
    if (prior != null && (!prior.matches(Regex("[0-9]{1,15}-[0-9a-f]{16}")) || prior.substringBefore('-') == pid.toString())) {
      return@withContext "not run: restart the trial first"
    }
    val run = prior ?: "$pid-" + UUID.randomUUID().toString().replace("-", "").take(16)
    step = "fixture"
    LocalPages(run).use { fixture ->
      fixture.start()
      val smoke = SmokeRun(project, fixture, run)
      try {
        val done = withTimeoutOrNull(120_000) {
          smoke.run(prior != null)
          true
        }
        if (done != true) return@withContext "failed=${smoke.step} timeout=true"
      }
      finally {
        step = smoke.step
        smoke.close()
      }
    }
    if (prior == null) "controls=true ownership=true isolation=true stale=true html=true inspector=true diagnostics=true typed=true shared=true menus=true run=$run"
    else "restored=true private=true"
  }
  catch (e: Exception) {
    rethrowControlFlowException(e)
    "failed=$step"
  }
  catch (_: LinkageError) {
    "failed=$step linkage=true"
  }
}
