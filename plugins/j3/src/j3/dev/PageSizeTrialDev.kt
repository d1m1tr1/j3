package j3.dev

import com.intellij.ide.IdeEventQueue
import com.intellij.ide.ui.LafManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.util.ui.UIUtil
import com.sun.net.httpserver.HttpServer
import j3.J3Paths
import j3.agents.AgentDefinitions
import j3.browser.PageSize
import j3.browser.SizeOwner
import j3.browser.SizePreset
import j3.browser.fitViewport
import j3.browser.pageToTab
import j3.sessions.ThreadSessions
import j3.ui.J3_DARK
import j3.ui.J3_LIGHT
import j3.ui.chat.ThreadFiles
import j3.ui.web.BrowserTabFile
import j3.ui.web.browserViewOf
import j3.ui.web.openBrowserTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Component
import java.awt.Cursor
import java.awt.Point
import java.awt.Rectangle
import java.awt.Robot
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.image.BufferedImage
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import javax.swing.JPopupMenu
import javax.swing.MenuSelectionManager
import javax.swing.SwingUtilities

/**
 * Real-engine trial for #130 (Finding 11): verifies click, drag-out selection release, scroll, cursor shape,
 * right click, select list, typing, find, live moving-content repaint (via screen capture outside the unscaled
 * browser area), reload during Reset, and Light/Dark captures on a centered fixed-size page using the real JCEF engine.
 */
internal suspend fun pageSizeTrial(project: Project, remember: (String) -> Unit): String {
  if (!j3.ui.web.browserEnabled()) return "not run: no engine"
  val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
  val base = "http://127.0.0.1:${server.address.port}/"
  val loads = AtomicInteger(0)
  fun renderHtml(docId: Int): ByteArray = """<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>INIT</title>
<style>
  html,body{margin:0;padding:0;height:3000px;font:16px system-ui;background:#fff;color:#111}
  #btn{position:absolute;left:20px;top:30px;width:160px;height:36px;cursor:pointer}
  #lnk{position:absolute;left:20px;top:84px;width:160px;height:28px;display:block;color:#0969da}
  #txt{position:absolute;left:20px;top:126px;width:280px;height:28px;margin:0;user-select:text;cursor:text}
  #inp{position:absolute;left:20px;top:170px;width:180px;height:28px}
  #sel{position:absolute;left:20px;top:216px;width:180px;height:28px}
  #ndl{position:absolute;left:20px;top:262px}
  #anim{position:absolute;left:180px;top:300px;width:190px;height:60px;color:#fff;font-weight:600;display:flex;align-items:center;justify-content:center;background:#0a66c2}
</style>
<button id="btn" onclick="document.title='CLICKED'">Press me</button>
<a id="lnk" href="#hash">Hover link</a>
<p id="txt">Selectable sample words here</p>
<input id="inp" type="text" value="" oninput="document.title='TYPE:'+this.value">
<select id="sel" onchange="document.title='OPT:'+this.value"><option value="a">Alpha</option><option value="b">Beta</option></select>
<div id="ndl">Findable needle token</div>
<div id="anim">frame 0</div>
<script>
  const DOC_ID = $docId;
  let f = 0;
  function tick(){
    f++;
    const el = document.getElementById('anim');
    el.style.background = (Math.floor(f / 10) % 2 === 0) ? '#0a66c2' : '#d93025';
    el.textContent = 'frame ' + f;
    requestAnimationFrame(tick);
  }
  requestAnimationFrame(tick);
  const mq = window.matchMedia('(pointer: coarse)');
  function reportMedia() {
    document.title = 'MEDIA:' + DOC_ID + ':' + mq.matches + ':' + window.innerWidth + 'x' + window.innerHeight;
  }
  mq.addEventListener('change', reportMedia);
  window.addEventListener('resize', reportMedia);
  document.addEventListener('selectionchange', () => {
    const s = String(window.getSelection() || '').trim();
    if (s.toLowerCase().includes('needle')) document.title = 'FIND:' + s;
  });
  window.addEventListener('mouseup', () => {
    const s = String(window.getSelection() || '').trim();
    if (s.length > 0 && !s.toLowerCase().includes('needle')) document.title = 'SEL:' + s.length;
  });
  window.addEventListener('scroll', () => {
    if (window.scrollY > 0) document.title = 'SCROLL:' + Math.round(window.scrollY);
  });
  window.addEventListener('load', reportMedia);
</script>""".toByteArray()
  server.createContext("/") { ex ->
    ex.use {
      val body = renderHtml(loads.incrementAndGet())
      it.responseHeaders.set("Content-Type", "text/html; charset=utf-8")
      it.responseHeaders.set("Cache-Control", "no-store")
      it.sendResponseHeaders(200, body.size.toLong())
      it.responseBody.write(body)
    }
  }
  server.start()

  try {
    val store = ThreadSessions.getInstance().store
    val manager = FileEditorManagerEx.getInstanceEx(project)
    val files = project.service<ThreadFiles>()
    val laf = LafManager.getInstance()
    val prevTheme = withContext(Dispatchers.EDT) { laf.currentUIThemeLookAndFeel?.id }
    val threadId = store.create(J3Paths.workspace().toString(), AgentDefinitions.replay.id, null, "Page size trial").id.also(remember)
    var tab: BrowserTabFile? = null
    val results = LinkedHashMap<String, String>()

    suspend fun <T> ui(act: () -> T): T = withContext(Dispatchers.EDT) { act() }
    suspend fun <T> over(act: () -> T): T = withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) { act() }
    suspend fun until(what: String, seconds: Int = 8, done: () -> Boolean): Boolean {
      return withTimeoutOrNull(seconds * 1000L) {
        while (!over(done)) delay(60)
        true
      } == true
    }

    try {
      // Collapse side tool windows so the browser tab is wide (>800px) and Phone's animated region lies strictly right of x=390.
      ui {
        for (id in listOf("Threads", "Files", "Changes", "Details")) ToolWindowManager.getInstance(project).getToolWindow(id)?.hide()
        manager.openFile(files.file(threadId), true)
      }
      val opened = ui { checkNotNull(openBrowserTab(project, threadId, base, offered = true)) { "could not open browser tab" } }
      tab = opened
      val loaded = until("initial load", 25) { opened.caption.startsWith("MEDIA:") }
      results["loaded"] = if (loaded) opened.caption else "TIMEOUT(${opened.caption})"
      if (!loaded) return results.entries.joinToString(" ") { "${it.key}=${it.value}" }

      val view = ui { checkNotNull(browserViewOf(opened.tabId)) { "missing browser view" } }
      var currentSize = PageSize(1280, 800, SizePreset.DESKTOP, SizeOwner.USER)
      fun tabPoint(pageX: Int, pageY: Int): Point {
        val host = view.component
        val fit = fitViewport(host.width, host.height, currentSize.width, currentSize.height)
        val pt = pageToTab(pageX, pageY, fit)
        return Point(pt.x, pt.y)
      }

      fun dispatchMouse(at: Point, id: Int, button: Int = MouseEvent.BUTTON1, mask: Int = 0, clicks: Int = 1, popup: Boolean = false): Component {
        val host = view.component
        val target = SwingUtilities.getDeepestComponentAt(host, at.x, at.y) ?: host
        val there = SwingUtilities.convertPoint(host, at, target)
        val loc = runCatching { target.locationOnScreen }.getOrDefault(Point(0, 0))
        target.dispatchEvent(
          MouseEvent(target, id, System.currentTimeMillis(), mask, there.x, there.y, loc.x + there.x, loc.y + there.y, clicks, popup, button)
        )
        return target
      }

      fun focusedBrowserTarget(): Pair<Component?, String> {
        val owner = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
        if (owner != null && SwingUtilities.isDescendingFrom(owner, view.component)) return owner to owner.javaClass.simpleName
        return null to (owner?.javaClass?.simpleName ?: "null")
      }

      // Desktop (1280x800, non-touch) first: verify cursors, mouse-drag selection out into margin, and wheel scroll!
      ui { view.setPageSize(currentSize) }
      delay(800)
      val glassComp = ui { dispatchMouse(tabPoint(80, 96), MouseEvent.MOUSE_MOVED) }
      val linkHand = until("handCursor", 3) { glassComp.cursor.type == Cursor.HAND_CURSOR }
      val linkCursorType = ui { glassComp.cursor.type }
      ui { dispatchMouse(tabPoint(80, 138), MouseEvent.MOUSE_MOVED) }
      val textIbeam = until("textCursor", 3) { glassComp.cursor.type == Cursor.TEXT_CURSOR }
      val textCursorType = ui { glassComp.cursor.type }
      ui { dispatchMouse(Point(4, 138), MouseEvent.MOUSE_MOVED) }
      val marginDef = until("marginCursor", 3) { glassComp.cursor.type == Cursor.DEFAULT_CURSOR }
      val marginCursorType = ui { glassComp.cursor.type }
      results["cursors"] = "link=$linkHand($linkCursorType),text=$textIbeam($textCursorType),margin=$marginDef($marginCursorType)"

      // Drag selection from inside scaled Desktop text OUT into surrounding margin and release (Finding 8)!
      ui {
        val start = tabPoint(24, 138)
        val outsideRight = Point((view.component.width - 4).coerceAtLeast(start.x + 20), start.y)
        dispatchMouse(start, MouseEvent.MOUSE_PRESSED, MouseEvent.BUTTON1, InputEvent.BUTTON1_DOWN_MASK, 1)
        dispatchMouse(tabPoint(160, 138), MouseEvent.MOUSE_DRAGGED, MouseEvent.BUTTON1, InputEvent.BUTTON1_DOWN_MASK, 0)
        dispatchMouse(outsideRight, MouseEvent.MOUSE_DRAGGED, MouseEvent.BUTTON1, InputEvent.BUTTON1_DOWN_MASK, 0)
        dispatchMouse(outsideRight, MouseEvent.MOUSE_RELEASED, MouseEvent.BUTTON1, 0, 1)
      }
      val draggedOut = until("dragOut", 5) { opened.caption.startsWith("SEL:") }
      results["dragOutSelect"] = if (draggedOut) opened.caption else "FAIL(${opened.caption})"

      // Wheel scroll inside scaled Desktop page (Finding 1)!
      ui {
        val host = view.component
        val p = tabPoint(100, 260)
        val target = SwingUtilities.getDeepestComponentAt(host, p.x, p.y) ?: host
        val there = SwingUtilities.convertPoint(host, p, target)
        val loc = runCatching { target.locationOnScreen }.getOrDefault(Point(0, 0))
        repeat(4) {
          target.dispatchEvent(
            MouseWheelEvent(target, MouseEvent.MOUSE_WHEEL, System.currentTimeMillis(), 0, there.x, there.y, loc.x + there.x, loc.y + there.y, 0, false, MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, 5, 5.0)
          )
        }
      }
      val scrolled = until("scroll", 5) { opened.caption.startsWith("SCROLL:") }
      results["scroll"] = if (scrolled) opened.caption else "FAIL(${opened.caption})"
      // Scroll back to top before switching to Phone.
      ui {
        val host = view.component
        val p = tabPoint(100, 260)
        val target = SwingUtilities.getDeepestComponentAt(host, p.x, p.y) ?: host
        val there = SwingUtilities.convertPoint(host, p, target)
        val loc = runCatching { target.locationOnScreen }.getOrDefault(Point(0, 0))
        repeat(8) {
          target.dispatchEvent(
            MouseWheelEvent(target, MouseEvent.MOUSE_WHEEL, System.currentTimeMillis(), 0, there.x, there.y, loc.x + there.x, loc.y + there.y, 0, false, MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, -5, -5.0)
          )
        }
      }
      delay(300)

      // Switch to Phone (390x844, touch + mobile emulation) and require mobile state (MEDIA:<id>:true:390x844) BEFORE Reset!
      currentSize = PageSize(390, 844, SizePreset.PHONE, SizeOwner.USER)
      ui { view.setPageSize(currentSize) }
      val phoneMedia = until("phoneMedia", 8) {
        val parts = opened.caption.split(':')
        parts.size == 4 && parts[0] == "MEDIA" && parts[2] == "true" && parts[3] == "390x844"
      }
      results["phoneMedia"] = if (phoneMedia) opened.caption else "FAIL(${opened.caption})"
      delay(400)

      val hostDims = ui { "${view.component.width}x${view.component.height}" }
      results["host"] = hostDims

      // Live moving-content repaint check via Robot screen capture (NEVER calling host.paint), strictly outside unscaled [0..390) area!
      val animInfo = ui {
        val p = tabPoint(275, 330)
        val outsideUnscaled = p.x >= currentSize.width || p.y >= currentSize.height
        val screenLoc = runCatching { view.component.locationOnScreen }.getOrNull()
        Triple(p, outsideUnscaled, screenLoc?.let { Point(it.x + p.x, it.y + p.y) })
      }
      val (animTabPt, outsideUnscaled, animScreenPt) = animInfo
      if (!outsideUnscaled || animScreenPt == null) {
        results["movingRepaint"] = "FAIL(pt=${animTabPt.x},${animTabPt.y},outside=$outsideUnscaled,screen=$animScreenPt)"
      }
      else {
        val robot = runCatching { Robot() }.getOrNull()
        if (robot == null) {
          results["movingRepaint"] = "FAIL(no-robot)"
        }
        else {
          fun sampleScreenRgb(): Int = robot.createScreenCapture(Rectangle(animScreenPt.x, animScreenPt.y, 1, 1)).getRGB(0, 0)
          val rgb1 = sampleScreenRgb()
          var repaintChanged = false
          for (i in 0 until 15) {
            delay(120)
            val rgbNow = sampleScreenRgb()
            if (rgbNow != rgb1) { repaintChanged = true; break }
          }
          results["movingRepaint"] = if (repaintChanged) "true(x=${animTabPt.x}>390)" else "FAIL(static-screen-rgb=$rgb1,x=${animTabPt.x})"
        }
      }

      // Click button on scaled Phone page (Finding 1)!
      ui {
        val p = tabPoint(90, 48)
        dispatchMouse(p, MouseEvent.MOUSE_PRESSED, MouseEvent.BUTTON1, InputEvent.BUTTON1_DOWN_MASK, 1)
        dispatchMouse(p, MouseEvent.MOUSE_RELEASED, MouseEvent.BUTTON1, 0, 1)
        dispatchMouse(p, MouseEvent.MOUSE_CLICKED, MouseEvent.BUTTON1, 0, 1)
      }
      val clicked = until("click", 5) { opened.caption == "CLICKED" }
      results["click"] = clicked.toString()

      // 6. Click input & require focus inside browser before typing!
      ui {
        val p = tabPoint(80, 184)
        dispatchMouse(p, MouseEvent.MOUSE_PRESSED, MouseEvent.BUTTON1, InputEvent.BUTTON1_DOWN_MASK, 1)
        dispatchMouse(p, MouseEvent.MOUSE_RELEASED, MouseEvent.BUTTON1, 0, 1)
        dispatchMouse(p, MouseEvent.MOUSE_CLICKED, MouseEvent.BUTTON1, 0, 1)
      }
      delay(300)
      val (inpTarget, inpFocusName) = ui { focusedBrowserTarget() }
      if (inpTarget == null) {
        results["type"] = "FAIL(focus=$inpFocusName)"
      }
      else {
        over {
          for (c in "hi") {
            inpTarget.dispatchEvent(KeyEvent(inpTarget, KeyEvent.KEY_TYPED, System.currentTimeMillis(), 0, KeyEvent.VK_UNDEFINED, c))
          }
        }
        val typed = until("type", 5) { opened.caption == "TYPE:hi" }
        results["type"] = if (typed) opened.caption else "FAIL(${opened.caption})"
      }

      // 7. Select list (<select>): click, re-verify focus inside browser, press Down + Enter, require exact OPT:b!
      ui {
        val p = tabPoint(80, 230)
        dispatchMouse(p, MouseEvent.MOUSE_PRESSED, MouseEvent.BUTTON1, InputEvent.BUTTON1_DOWN_MASK, 1)
        dispatchMouse(p, MouseEvent.MOUSE_RELEASED, MouseEvent.BUTTON1, 0, 1)
        dispatchMouse(p, MouseEvent.MOUSE_CLICKED, MouseEvent.BUTTON1, 0, 1)
      }
      delay(300)
      val (selTarget, selFocusName) = ui { focusedBrowserTarget() }
      if (selTarget == null) {
        results["selectList"] = "FAIL(focus=$selFocusName)"
      }
      else {
        over {
          for (code in listOf(KeyEvent.VK_DOWN, KeyEvent.VK_ENTER)) {
            selTarget.dispatchEvent(KeyEvent(selTarget, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), 0, code, KeyEvent.CHAR_UNDEFINED))
            selTarget.dispatchEvent(KeyEvent(selTarget, KeyEvent.KEY_RELEASED, System.currentTimeMillis(), 0, code, KeyEvent.CHAR_UNDEFINED))
          }
        }
        val selected = until("selectList", 4) { opened.caption == "OPT:b" }
        results["selectList"] = if (selected) opened.caption else "FAIL(${opened.caption})"
      }

      // 8. Right-click inside scaled page opens j3 context menu!
      ui {
        val p = tabPoint(80, 138)
        dispatchMouse(p, MouseEvent.MOUSE_PRESSED, MouseEvent.BUTTON3, InputEvent.BUTTON3_DOWN_MASK, 1, popup = true)
        dispatchMouse(p, MouseEvent.MOUSE_RELEASED, MouseEvent.BUTTON3, 0, 1, popup = false)
      }
      val menuShown = until("rightClickMenu", 5) {
        val m = MenuSelectionManager.defaultManager().selectedPath.firstOrNull()?.component as? JPopupMenu
        m != null && m.isShowing
      }
      results["rightClick"] = menuShown.toString()
      if (menuShown) {
        ui { MenuSelectionManager.defaultManager().clearSelectedPath() }
        delay(150)
      }

      // 9. Find inside scaled page: require actual needle selection match!
      ui { view.find("needle", forward = true) }
      val foundMatch = until("findMatch", 5) { opened.caption.startsWith("FIND:") }
      results["find"] = if (foundMatch) opened.caption else "FAIL(${opened.caption})"

      // 10. Capture Light & Dark real-engine screenshots of the browser editor with Phone scaled page + size bar!
      val outDir = Path.of("/tmp/j3-size-dev-shots")
      Files.createDirectories(outDir)
      val editorComp = ui { manager.getEditors(opened).first().component }
      for ((themeId, label) in listOf(J3_LIGHT to "light", J3_DARK to "dark")) {
        ui { laf.setCurrentLookAndFeel(laf.installedThemes.first { it.id == themeId }, false); laf.updateUI() }
        delay(1200)
        ui {
          val w = editorComp.width.coerceAtLeast(1)
          val h = editorComp.height.coerceAtLeast(1)
          val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
          val g = img.createGraphics()
          editorComp.paint(g)
          g.dispose()
          ImageIO.write(img, "png", outDir.resolve("real-page-size-$label.png").toFile())
        }
      }
      results["shots"] = outDir.toString()

      // 11. Reload during Reset (Finding 5): require a fresh document id (> beforeDoc), coarse=false, and normal host width (>390)!
      val beforeDoc = loads.get()
      ui {
        view.reload()
        view.setPageSize(null)
      }
      val resetDone = until("reloadDuringReset", 10) {
        val parts = opened.caption.split(':')
        val docId = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val dims = parts.getOrNull(3)?.split('x')
        val w = dims?.getOrNull(0)?.toIntOrNull() ?: 0
        parts.size == 4 && parts[0] == "MEDIA" && docId > beforeDoc && parts[2] == "false" && w > 390
      }
      results["reloadDuringReset"] = if (resetDone) opened.caption else "FAIL(${opened.caption},beforeDoc=$beforeDoc)"

      return results.entries.joinToString(" ") { "${it.key}=${it.value}" }
    }
    finally {
      withContext(NonCancellable + Dispatchers.EDT) {
        runCatching { tab?.let { manager.closeFile(it) } }
        runCatching {
          if (prevTheme != null) {
            laf.installedThemes.firstOrNull { it.id == prevTheme }?.let {
              laf.setCurrentLookAndFeel(it, false)
              laf.updateUI()
            }
          }
        }
      }
    }
  }
  finally {
    server.stop(0)
  }
}
