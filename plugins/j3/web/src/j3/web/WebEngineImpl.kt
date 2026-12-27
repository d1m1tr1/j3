package j3.web

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.util.registry.Registry
import com.intellij.ui.JBColor
import com.intellij.ui.jcef.JBCefApp
import com.intellij.ui.jcef.JBCefAppRequiredArgumentsProvider
import com.intellij.ui.jcef.JBCefBrowser
import com.intellij.ui.jcef.JBCefClient
import com.intellij.ui.jcef.JBCefOSRHandlerFactory
import com.intellij.util.system.CpuArch
import com.jetbrains.cef.JCefAppConfig
import j3.browser.BrowserDiagnostics
import j3.browser.MainLoad
import j3.browser.PagePoint
import j3.browser.PageSize
import j3.browser.ScaledMouseDispatch
import j3.browser.ScaledMouseKind
import j3.browser.ScaledPointerTracker
import j3.browser.ViewportFit
import j3.browser.WebCommand
import j3.browser.WebEdit
import j3.browser.WebEngine
import j3.browser.WebEvents
import j3.browser.WebPage
import j3.browser.WebReply
import j3.browser.WebSpot
import j3.browser.fitViewport
import j3.browser.pageToTab
import j3.browser.tabToPage
import j3.browser.tabToPageClamped
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import java.awt.event.MouseWheelEvent
import javax.swing.JComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.cef.CefApp
import org.cef.CefClient
import org.cef.browser.CefBrowser
import org.cef.browser.CefBrowserOsrWithHandler
import org.cef.browser.CefFrame
import org.cef.browser.CefRequestContext
import org.cef.handler.CefRequestContextHandlerAdapter
import org.cef.network.CefCookieManager
import java.awt.BorderLayout
import java.awt.event.HierarchyEvent
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong
import javax.swing.JPanel
import javax.swing.SwingUtilities

internal fun webUri(address: String): URI? {
  if (address.length !in 1..8192 || address.any { it.isISOControl() || it == '\\' }) return null
  val uri = try { URI(address) } catch (_: java.net.URISyntaxException) { return null }
  return uri.takeIf { (it.scheme.equals("http", true) || it.scheme.equals("https", true)) &&
                      !it.host.isNullOrBlank() && it.rawUserInfo == null && (it.port == -1 || it.port in 1..65535) }
}

private fun safeSettings(): Boolean =
  Registry.intValue("ide.browser.jcef.debug.port", -1) == -1 &&
  Registry.intValue("ide.browser.jcef.jsQueryPoolSize", 0) == 0 &&
  Registry.`is`("ide.browser.jcef.osr.enabled", false) &&
  !Registry.`is`("ide.browser.jcef.debug.port.random.enabled", false) &&
  Registry.`is`("ide.browser.jcef.sandbox.enable", false) &&
  !Registry.`is`("ide.browser.jcef.run-under-superuser.allowed", false) &&
  !Registry.`is`("ide.browser.jcef.osr.siteIsolation.disable", true) &&
  System.getProperty("jcef.remote.enabled") == "false" &&
  System.getProperty("ide.browser.jcef.extra.args", "").isEmpty() &&
  (java.lang.Boolean.getBoolean("jcef_skip_chromium_special_args") ||
   PropertiesComponent.getInstance().getList("cef_chromium_special_args").isNullOrEmpty())

private fun runtimeSafe(): Boolean {
  if (!safeSettings() || CefApp.isRemoteEnabled()) return false
  val settings = JBCefApp.getInstance().cefSettings ?: return false
  return !settings.no_sandbox && settings.remote_debugging_port <= 0
}

/** Run on an IO worker. Never initialize Chromium from a user-installed replacement or a foreign cache. */
private fun prepareProfile(): Path {
  val plugin = PluginManagerCore.getPluginSet().enabledPlugins.single { it.pluginId.idString == "com.intellij.modules.jcef" }
  check(plugin.isBundled && safeSettings())
  check(j3.ui.web.prepareBrowserData { JBCefApp.isStarted() })
  val root = PathManager.getHomeDir().toRealPath()
  val bundled = plugin.pluginPath.toRealPath()
  // On a Mac the launcher says where the engine lies; elsewhere it is in the folder of its plugin.
  val said = System.getProperty("jcef.native.bundle.path")
  val bundle = if (SystemInfoRt.isMac) Path.of(checkNotNull(said)).toRealPath() else bundled.resolve("jcef").also { check(said == null && Files.isDirectory(it, NOFOLLOW_LINKS)) }
  check(!j3.ui.web.isBrowserLink(bundle) && bundled.startsWith(root.resolve("plugins")) && (bundle == bundled.resolve("jcef") || bundle == root))
  val system = PathManager.getSystemDir()
  val default = system.resolve("jcef_cache")
  val profile = Path.of(System.getProperty("ide.browser.jcef.cache.path", default.toString()))
  val trial = Path.of(System.getProperty("user.home"), ".j3-dev-jcef")
  check(profile == default || (ApplicationManager.getApplication().isInternal && profile == trial.resolve("jcef") &&
                                system == trial.resolve("system") && trial.toRealPath() == trial))
  val temporary = profile.resolveSibling("jcef_cache_temp")
  check(!j3.ui.web.isBrowserLink(profile) && !j3.ui.web.isBrowserLink(temporary))
  val properties = PropertiesComponent.getInstance()
  val cleanup = properties.getValue("cef_cleanup_temporary_cache_folder")
  check(cleanup.isNullOrEmpty() || cleanup == temporary.toString())
  // JBCefApp assumes a previous CEF 137 install when this key is absent, and would redirect the profile to a disposable
  // directory for the entire session. It is absent for a new profile, and after a j3 that ended before it stored its settings.
  // Every j3 with this browser had the engine 150: a profile without the key is of it too. Look here again with a new engine.
  val major = JCefAppConfig.getVersionDetails().cefVersion.major
  check(major == 150)
  if (properties.getValue("cef_version_last_used") == null) properties.setValue("cef_version_last_used", major, 137)
  check(properties.getInt("cef_version_last_used", -1) == major)
  return profile
}

/**
 * The engine's library on Linux needs `libjawt.so` of the Java that j3 runs on, and the system does not look there. Once the
 * library is loaded, the system takes it for the one that is asked for.
 */
private fun loadAwtLibrary() {
  val library = Path.of(System.getProperty("java.home"), "lib", "libjawt.so")
  try {
    System.load(library.toString())
  }
  catch (e: UnsatisfiedLinkError) {
    // Java has loaded it for its own use: that serves as well. When it has not, the engine does not start and the log says why.
    logger<WebEngineImpl>().info("j3 browser: libjawt.so was not loaded here (${e.message})")
  }
}

/**
 * On Linux Chromium would ask the user for the password of a keyring, or to make one, before the first page. What it keeps
 * there is the key of its cookies. On a Mac the engine does not ask either: the folder of the profile is the user's own.
 */
internal class LinuxEngineWords : JBCefAppRequiredArgumentsProvider {
  override val options: List<String> get() = if (SystemInfoRt.isLinux) listOf("--password-store=basic") else emptyList()
}

class WebEngineImpl : WebEngine {
  override val supportsLocalHtml: Boolean get() = (!SystemInfoRt.isMac || CpuArch.isArm64()) && safeSettings()

  private val pages = mutableSetOf<ChromiumPage>()

  override fun open(ownerThread: String, privateProfile: Boolean, events: WebEvents): WebPage? {
    check(SwingUtilities.isEventDispatchThread())
    if (ownerThread.isBlank() || !supportsLocalHtml) {
      events.blocked("The browser needs the engine that comes with j3, with its sandbox on and remote debugging off.")
      return null
    }
    return ChromiumPage(ownerThread, privateProfile, events) { pages.remove(it) }.also {
      pages.add(it)
      it.start()
    }
  }

  override fun closeThread(ownerThread: String) {
    check(SwingUtilities.isEventDispatchThread())
    pages.filter { it.owner == ownerThread }.forEach { Disposer.dispose(it) }
  }
}

/** A page that has just come has no styles yet: it is asked for its ground this much later, and again when it is loaded. */
private const val GROUND_AFTER_MS = 200L

/** How long the menu of a picture waits for the place of the picture. */
private const val PICTURE_WAIT_MS = 600L

internal class ChromiumPage(
  val owner: String,
  private val isolated: Boolean,
  val events: WebEvents,
  private val remove: (ChromiumPage) -> Unit,
) : WebPage {
  override val component = JPanel(BorderLayout())
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
  private var client: JBCefClient? = null
  private var browser: JBCefBrowser? = null
  private var scaledHost: ScaledPageHost? = null
  private var pending: String? = null
  private var lastFind = ""
  @Volatile private var controls: PageControls? = null
  @Volatile var activePageSize: PageSize? = null
    private set
  val diagnostics = BrowserDiagnostics()
  @Volatile var consoleReady = false
    private set
  private val generation = AtomicLong()
  val main = MainLoad()
  val document: Long get() = generation.get()
  @Volatile var closed = false
    private set
  @Volatile var ready = false
    private set
  @Volatile var loading = true
  @Volatile var address = ""
  @Volatile var title = ""
  @Volatile var canBack = false
  @Volatile var canForward = false

  fun start() {
    // Another tab with the same site can have changed the zoom of both.
    component.addHierarchyListener { event -> if (event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L && component.isShowing) keepZoom() }
    scope.launch {
      try {
        val profile = withContext(Dispatchers.IO) { prepareProfile() }
        // Chromium ends the whole program where it finds no sandbox on Linux.
        check(safeSettings() && j3.ui.web.sandboxCanWork() && JBCefApp.isSupported())
        if (SystemInfoRt.isLinux) withContext(Dispatchers.IO) { loadAwtLibrary() }
        val engine = JBCefApp.getInstance()
        check(runtimeSafe())
        val cache = Path.of(checkNotNull(engine.cefSettings).cache_path)
        check(cache == profile || (ApplicationManager.getApplication().isInternal &&
            profile.fileName.toString() == "jcef" && cache == profile.resolveSibling("jcef_cache_temp")))
        client = engine.createClient()
        val started = withTimeoutOrNull(15_000) {
          while (CefApp.getState() != CefApp.CefAppState.INITIALIZED) delay(50)
          true
        }
        check(started == true && runtimeSafe())
        show(checkNotNull(client))
        val verified = withTimeoutOrNull(12_000) {
          while (!CefClient.isNativeBrowserCreated(checkNotNull(browser).cefBrowser) ||
                 !withContext(Dispatchers.IO) { j3.ui.web.browserPagesAreSafe() }) delay(100)
          true
        }
        check(verified == true && runtimeSafe())
        ready = true
        pending?.let { navigate(it) }
        pending = null
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
        failed(e)
      }
      catch (e: LinkageError) {
        failed(e)
      }
    }
  }

  private fun failed(why: Throwable) {
    val state = try { CefApp.getState().toString() } catch (_: LinkageError) { "not there" }
    logger<WebEngineImpl>().warn("j3 browser: no page was opened, the engine is $state", why)
    events.startupFailed("The browser could not verify its engine, profile or sandbox. Open the address in your system browser.")
    Disposer.dispose(this)
  }

  private fun show(session: JBCefClient) {
    // CefBrowser_N releases its request context on every close. The public interface
    // has no retain or clone operation, so give each agent tab its own private context.
    val context = if (isolated) {
      checkNotNull(CefRequestContext.createContext(object : CefRequestContextHandlerAdapter() {})).also {
        check(!it.isGlobal && it.nativeRef != 0L && it.nativeRef != CefRequestContext.getGlobalContext().nativeRef)
      }
    }
    else null
    val view = view(session, context)
    browser = view
    val cef = view.cefBrowser
    check(!isolated || cef.requestContext === context)
    installHandlers(this, session, cef)
    controls = PageControls(this, cef)
    val host = ScaledPageHost(view.component, cef.uiComponent ?: view.component, cef)
    scaledHost = host
    activePageSize?.let { host.applyPageSize(it) }
    component.add(host, BorderLayout.CENTER)
    component.revalidate()
    component.repaint()
    if (!CefClient.isNativeBrowserCreationStarted(cef)) view.createImmediately()
  }

  override fun pageSize(size: PageSize?) {
    activePageSize = size
    onEdt {
      scaledHost?.applyPageSize(size)
      val ctrl = controls
      if (usable() && ctrl != null && ctrl.shouldReconcileEmulation(size)) {
        scope.launch { ctrl.applyEmulation(size) }
      }
    }
  }

  /** Applies [size] to both [activePageSize] and the Swing host on EDT only if [allowed] still holds right before mutation (#130). */
  internal suspend fun applyHostPageSize(size: PageSize?, allowed: () -> Boolean): Boolean = withContext(Dispatchers.EDT) {
    if (closed || !usable() || !allowed()) return@withContext false
    activePageSize = size
    scaledHost?.applyPageSize(size)
    true
  }

  /** The last right click, and the frame that it was in. */
  @Volatile private var spot: Pair<WebSpot, String>? = null
  private val spots = AtomicLong()

  /** The picture under the right click of that id, with what the engine knows it by. */
  @Volatile private var pictureNode: Pair<Long, PictureNode>? = null

  /** The user made a right click in the frame [frame]; [make] reads what is there, [source] is the address of a picture. On the engine's thread. */
  fun rightClick(frame: String, source: String, make: (id: Long, document: Long) -> WebSpot) {
    if (!usable()) return
    val raw = make(spots.incrementAndGet(), document)
    val mapped = scaledHost?.toTabPoint(raw.x, raw.y)
    val made = if (mapped != null) raw.copy(x = mapped.x, y = mapped.y) else raw
    spot = made to frame
    if (!made.hasPicture) return onEdt { events.menu(made) }
    // It can be cut out only when it is found by its place: not in a frame of another site, and not while the engine is busy.
    scope.launch {
      val found = async { controls?.pictureAt(made.document, raw.x, raw.y, source) }
      val node = withTimeoutOrNull(PICTURE_WAIT_MS) { found.await() }
      if (closed || spot?.first !== made) return@launch
      pictureNode = node?.let { made.id to it }
      events.menu(made.copy(hasPicture = node != null))
    }
  }

  /** The frame of the right click [id]; null when the page, or the last click, is another one. */
  private fun frameOf(id: Long): CefFrame? {
    val (made, frame) = spot ?: return null
    if (!usable() || made.id != id || made.document != document) return null
    return browser?.cefBrowser?.getFrameByIdentifier(frame)?.takeIf { it.isValid }
  }

  override fun holds(spot: Long): Boolean = frameOf(spot) != null

  override fun edit(edit: WebEdit, spot: Long): Boolean {
    val frame = frameOf(spot) ?: return false
    when (edit) {
      WebEdit.CUT -> frame.cut()
      WebEdit.COPY -> frame.copy()
      WebEdit.PASTE -> frame.paste()
      WebEdit.SELECT_ALL -> frame.selectAll()
    }
    return true
  }

  override suspend fun screenshot(document: Long): ByteArray? = controls?.screenshot(document)

  override suspend fun picture(spot: Long): ByteArray? {
    val (id, node) = pictureNode ?: return null
    if (id != spot || frameOf(spot) == null) return null
    return controls?.picture(document, node)
  }

  override fun download(url: String, document: Long) {
    if (usable() && document == this.document && webUri(url) != null) browser?.cefBrowser?.startDownload(url)
  }

  /** Supply a request context without installing the default IntelliJ URL and certificate handlers. */
  private fun view(session: JBCefClient, context: CefRequestContext?): JBCefBrowser {
    val factory = JBCefOSRHandlerFactory.getInstance()
    val panel = factory.createComponent(true)
    val baseHandler = factory.createCefRenderHandler(panel)
    val renderHandler = wrapRenderHandler(baseHandler, { scaledHost?.onCefFrame() }, { scaledHost?.onCefCursor(it) })
    val cef = CefBrowserOsrWithHandler(session.cefClient, "about:blank", context, renderHandler, panel, null, null)
    return JBCefBrowser.createBuilder().setClient(session).setOffScreenRendering(true).setCefBrowser(cef).build()
  }

  fun onEdt(action: () -> Unit) {
    SwingUtilities.invokeLater { if (!closed) action() }
  }

  fun changed() {
    // The empty page of the start says nothing of the address that waits for the engine.
    if (!ready) return
    val (address, title) = address to title
    val (loading, back, forward) = Triple(loading, canBack, canForward)
    val document = document
    onEdt { events.state(address, title, loading, back, forward, document) }
  }

  /** One step for the document, its address and who is told: they change on the event thread and on threads of the engine. */
  private val moving = Any()

  /** A new page was committed, and its address is not told yet. */
  private var arriving = false

  fun addressChanged(url: String) {
    synchronized(moving) {
      if (url != address) {
        generation.incrementAndGet()
        // A history change can replace the address without starting a new load.
        if (!loading) diagnostics.reset()
      }
      address = url
      events.moved(url, document, fresh = arriving)
      arriving = false
    }
    changed()
  }

  override fun diagnosticsEnabled(enabled: Boolean) {
    diagnostics.setEnabled(enabled)
  }

  fun newDocument(committed: Boolean = false) {
    synchronized(moving) {
      arriving = committed
      events.moved(address, generation.incrementAndGet())
    }
    // The main request can return an HTTP error before Chromium commits the document.
    consoleReady = committed
    if (!committed) diagnostics.reset()
    loading = true
    title = ""
    changed()
    if (committed) onEdt {
      keepZoom()
      // Reconcile CDP emulation on committed loads only when fixed touch emulation is active or cleanup is still pending (#130).
      val desired = activePageSize
      val ctrl = controls
      if (ctrl != null && ctrl.shouldReconcileEmulation(desired)) {
        scope.launch { ctrl.applyEmulation(desired) }
      }
      findGround(GROUND_AFTER_MS)
    }
  }

  /** What is behind the page: the engine draws a page without a colour of its own see-through. */
  @Volatile var ground: java.awt.Color = j3.browser.WHITE_GROUND
    private set
  private var groundAsked: Job? = null

  /** Asks the page, [afterMs] from now, whether it is dark, and puts what fits it behind it. On the event thread. */
  fun findGround(afterMs: Long) {
    val ctrl = controls ?: return
    if (!usable()) return
    scaledHost?.pageGround(ground)
    groundAsked?.cancel()
    groundAsked = scope.launch {
      delay(afterMs)
      ground = if (ctrl.saysDark()) j3.browser.DARK_GROUND else j3.browser.WHITE_GROUND
      scaledHost?.pageGround(ground)
    }
  }

  /** [address]: the main page was not let there. */
  fun blocked(reason: String, address: String? = null) = onEdt { events.blocked(reason, address) }

  fun usable(): Boolean = ready && !closed && runtimeSafe()

  fun flushSignIns() {
    if (ready && !closed && !isolated) CefCookieManager.getGlobalManager()?.flushStore {}
  }

  override suspend fun startAgentVisit(url: String, allowed: () -> Boolean): Boolean = withContext(Dispatchers.EDT) {
    while (!ready && !closed && allowed()) delay(50)
    if (!usable() || !allowed() || pending != null || address.isNotEmpty()) return@withContext false
    navigate(url)
    true
  }

  override fun navigate(url: String) {
    if (closed) return
    if (webUri(url) == null) return blocked("Only HTTP and HTTPS addresses can open here.", url)
    if (!ready) {
      pending = url
      return
    }
    if (!usable()) return blocked("The browser security settings changed. Restart j3.", url)
    main.asked()
    newDocument()
    browser?.cefBrowser?.loadURL(url)
  }

  override fun back() = moves(canBack) { it.goBack() }
  override fun forward() = moves(canForward) { it.goForward() }
  override fun reload() = moves(true) { it.reload() }

  private fun moves(can: Boolean, how: (CefBrowser) -> Unit) {
    if (!usable() || !can) return
    main.asked()
    browser?.cefBrowser?.let(how)
  }

  override fun stop() {
    pending = null
    main.stopped()
    if (!closed) browser?.cefBrowser?.stopLoad()
  }

  /** The zoom that this tab says it has. */
  private var zoom = 100

  override fun zoomTo(percent: Int) {
    zoom = percent
    keepZoom()
  }

  /** The engine keeps the zoom by the site, for all tabs and also after a restart: each page gets that of its tab. */
  private fun keepZoom() {
    if (usable()) browser?.zoomLevel = zoom / 100.0
  }

  override fun find(text: String, forward: Boolean) {
    if (!usable()) return
    val cef = browser?.cefBrowser ?: return
    if (text.isEmpty()) cef.stopFinding(true) else cef.find(text.take(1024), forward, false, text == lastFind)
    lastFind = text
  }

  override fun developerTools() {
    if (!usable()) return
    val parent = browser?.cefBrowser ?: return
    // With a parent, the bundled Mac JCEF opens Chromium's own inspector window.
    // Leave its component and context unset. The inspected page owns its profile.
    val inspector = CefBrowserOsrWithHandler(parent.client, "", null, parent.renderHandler, null, parent, null)
    inspector.createImmediately()
  }

  override suspend fun perform(command: WebCommand, document: Long, allowed: () -> Boolean): WebReply =
    controls?.perform(command, document, allowed) ?: WebReply("The browser is not ready.", error = true)

  override fun dispose() {
    if (closed) return
    flushSignIns()
    closed = true
    diagnostics.setEnabled(false)
    ready = false
    generation.incrementAndGet()
    scope.cancel()
    remove(this)
    browser?.cefBrowser?.closeDevTools()
    scaledHost?.dispose()
    scaledHost = null
    activePageSize = null
    controls = null
    client?.let { if (!it.isDisposed) Disposer.dispose(it) }
    component.removeAll()
  }
}

/**
 * Wraps JCEF's render handler so every painted frame (local or remote shared-memory) repaints [ScaledPageHost]
 * and every Chromium cursor change updates the scaled overlay's cursor directly (AWT's `setCursor` does not fire a
 * `PropertyChangeEvent`).
 */
private fun wrapRenderHandler(
  base: org.cef.handler.CefRenderHandler,
  onFrame: () -> Unit,
  onCursor: (Int) -> Unit,
): org.cef.handler.CefRenderHandler =
  if (base is org.cef.handler.CefNativeRenderHandler) {
    object : org.cef.handler.CefNativeRenderHandler by base {
      override fun onPaint(browser: CefBrowser, popup: Boolean, dirtyRects: Array<java.awt.Rectangle>, buffer: java.nio.ByteBuffer, width: Int, height: Int) {
        base.onPaint(browser, popup, dirtyRects, buffer, width, height)
        onFrame()
      }

      override fun onPaintWithSharedMem(browser: CefBrowser, popup: Boolean, dirtyRectsCount: Int, sharedMemName: String, sharedMemHandle: Long, width: Int, height: Int) {
        base.onPaintWithSharedMem(browser, popup, dirtyRectsCount, sharedMemName, sharedMemHandle, width, height)
        onFrame()
      }

      override fun onCursorChange(browser: CefBrowser, cursorType: Int): Boolean {
        val handled = base.onCursorChange(browser, cursorType)
        onCursor(cursorType)
        return handled
      }
    }
  }
  else {
    object : org.cef.handler.CefRenderHandler by base {
      override fun onPaint(browser: CefBrowser, popup: Boolean, dirtyRects: Array<java.awt.Rectangle>, buffer: java.nio.ByteBuffer, width: Int, height: Int) {
        base.onPaint(browser, popup, dirtyRects, buffer, width, height)
        onFrame()
      }

      override fun onCursorChange(browser: CefBrowser, cursorType: Int): Boolean {
        val handled = base.onCursorChange(browser, cursorType)
        onCursor(cursorType)
        return handled
      }
    }
  }

/**
 * Hosts the off-screen JCEF component at a fixed CSS page size (#130, Approach 1):
 * sizes [osrPanel] to the chosen page dimensions so `JBCefOsrHandler.getViewRect` and `Page.captureScreenshot`
 * render the full page at native DPR, paints it scaled to fit (never > 100%) centered on a sunken background,
 * forwards translated pointer/focus events directly to [inputTarget] (`cef.uiComponent`), clamps drags/releases
 * that began inside the page when dragged into the margin, and mirrors Chromium's cursor onto the overlay.
 */
private class ScaledPageHost(
  private val osrPanel: JComponent,
  private val inputTarget: java.awt.Component,
  private val cef: CefBrowser,
) : JPanel(null) {
  @Volatile private var pageSize: PageSize? = null
  @Volatile private var lastFit: ViewportFit? = null
  @Volatile private var lastPageCursor: java.awt.Cursor = java.awt.Cursor.getDefaultCursor()
  private val pointer = ScaledPointerTracker()
  private val ground = JBColor(0xF2F3F5, 0x1E1F22)
  private val edge = JBColor(0xD3D5DB, 0x393B40)

  private val glass = object : JComponent() {
    init {
      isOpaque = false
      isVisible = false
      addMouseListener(object : MouseAdapter() {
        override fun mousePressed(e: MouseEvent) { handlePressed(e) }
        override fun mouseReleased(e: MouseEvent) { handleReleased(e) }
        override fun mouseClicked(e: MouseEvent) { handleClicked(e) }
        override fun mouseEntered(e: MouseEvent) { handleMoved(e) }
        override fun mouseExited(e: MouseEvent) { handleHostExited(e) }
      })
      addMouseMotionListener(object : MouseMotionAdapter() {
        override fun mouseMoved(e: MouseEvent) { handleMoved(e) }
        override fun mouseDragged(e: MouseEvent) { handleDragged(e) }
      })
      addMouseWheelListener { e -> forwardWheel(e) }
    }
  }

  init {
    isOpaque = true
    background = ground
    add(glass)
    add(osrPanel)
  }

  fun dispose() {}

  /** The colour behind the page. Before the first page it is that of j3: an empty tab does not flash. */
  fun pageGround(colour: java.awt.Color) {
    if (inputTarget.background == colour) return
    inputTarget.background = colour
    repaint()
  }

  fun onCefFrame() {
    if (pageSize == null) return
    SwingUtilities.invokeLater {
      if (pageSize != null && isShowing) repaint()
    }
  }

  fun onCefCursor(cursorType: Int) {
    val next = runCatching { java.awt.Cursor(cursorType) }.getOrDefault(java.awt.Cursor.getDefaultCursor())
    lastPageCursor = next
    SwingUtilities.invokeLater {
      if (pageSize != null && (pointer.pointerInside || pointer.hasPressed)) glass.cursor = next
    }
  }

  fun applyPageSize(size: PageSize?) {
    pageSize = size
    if (size == null) {
      pointer.reset()
      lastPageCursor = java.awt.Cursor.getDefaultCursor()
      glass.cursor = java.awt.Cursor.getDefaultCursor()
    }
    revalidate()
    doLayout()
    cef.wasResized(0, 0)
    repaint()
  }

  fun toTabPoint(pageX: Int, pageY: Int): PagePoint? {
    val fit = lastFit ?: return null
    return if (pageSize != null) pageToTab(pageX, pageY, fit) else null
  }

  override fun doLayout() {
    val ps = pageSize
    if (ps == null) {
      lastFit = null
      glass.isVisible = false
      osrPanel.setBounds(0, 0, width.coerceAtLeast(1), height.coerceAtLeast(1))
    }
    else {
      lastFit = fitViewport(width, height, ps.width, ps.height)
      osrPanel.setBounds(0, 0, ps.width, ps.height)
      glass.setBounds(0, 0, width.coerceAtLeast(1), height.coerceAtLeast(1))
      glass.isVisible = true
    }
  }

  override fun paintComponent(g: Graphics) {
    if (pageSize != null) {
      g.color = ground
      g.fillRect(0, 0, width, height)
    }
    else {
      super.paintComponent(g)
    }
  }

  override fun paintChildren(g: Graphics) {
    val ps = pageSize
    if (ps == null) {
      super.paintChildren(g)
      return
    }
    val fit = fitViewport(width, height, ps.width, ps.height)
    lastFit = fit
    val copy = g.create() as Graphics2D
    try {
      copy.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
      copy.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
      copy.translate(fit.offsetX, fit.offsetY)
      copy.scale(fit.scale, fit.scale)
      copy.clipRect(0, 0, ps.width, ps.height)
      osrPanel.paint(copy)
    }
    finally {
      copy.dispose()
    }
    g.color = edge
    g.drawRect(fit.offsetX, fit.offsetY, (fit.drawnWidth - 1).coerceAtLeast(0), (fit.drawnHeight - 1).coerceAtLeast(0))
  }

  private fun syncCursor() {
    glass.cursor = if (pointer.pointerInside || pointer.hasPressed) lastPageCursor else java.awt.Cursor.getDefaultCursor()
  }

  private fun handlePressed(e: MouseEvent) {
    val ps = pageSize ?: return
    val fit = lastFit ?: fitViewport(width, height, ps.width, ps.height)
    val pt = tabToPage(e.x, e.y, fit, ps.width, ps.height)
    val events = pointer.onPress(pt, e.button)
    syncCursor()
    if (events.isNotEmpty()) inputTarget.requestFocusInWindow()
    for (ev in events) dispatchMapped(e, ev)
  }

  private fun handleDragged(e: MouseEvent) {
    val ps = pageSize ?: return
    val fit = lastFit ?: fitViewport(width, height, ps.width, ps.height)
    val clamped = tabToPageClamped(e.x, e.y, fit, ps.width, ps.height)
    for (ev in pointer.onDrag(clamped)) dispatchMapped(e, ev)
  }

  private fun handleReleased(e: MouseEvent) {
    val ps = pageSize ?: return
    val fit = lastFit ?: fitViewport(width, height, ps.width, ps.height)
    val inside = tabToPage(e.x, e.y, fit, ps.width, ps.height)
    val clamped = tabToPageClamped(e.x, e.y, fit, ps.width, ps.height)
    val events = pointer.onRelease(inside, clamped, e.button)
    syncCursor()
    for (ev in events) dispatchMapped(e, ev)
  }

  private fun handleClicked(e: MouseEvent) {
    val ps = pageSize ?: return
    val fit = lastFit ?: fitViewport(width, height, ps.width, ps.height)
    val inside = tabToPage(e.x, e.y, fit, ps.width, ps.height)
    for (ev in pointer.onClick(inside, e.button)) dispatchMapped(e, ev)
  }

  private fun handleMoved(e: MouseEvent) {
    val ps = pageSize ?: return
    val fit = lastFit ?: fitViewport(width, height, ps.width, ps.height)
    val inside = tabToPage(e.x, e.y, fit, ps.width, ps.height)
    val clamped = tabToPageClamped(e.x, e.y, fit, ps.width, ps.height)
    val events = pointer.onMove(inside, clamped)
    syncCursor()
    for (ev in events) dispatchMapped(e, ev)
  }

  private fun handleHostExited(e: MouseEvent) {
    val ps = pageSize ?: return
    val fit = lastFit ?: fitViewport(width, height, ps.width, ps.height)
    val clamped = tabToPageClamped(e.x, e.y, fit, ps.width, ps.height)
    val events = pointer.onHostExit(clamped)
    syncCursor()
    for (ev in events) dispatchMapped(e, ev)
  }

  private fun dispatchMapped(e: MouseEvent, ev: ScaledMouseDispatch) {
    val id = when (ev.kind) {
      ScaledMouseKind.ENTERED -> MouseEvent.MOUSE_ENTERED
      ScaledMouseKind.EXITED -> MouseEvent.MOUSE_EXITED
      ScaledMouseKind.MOVED -> MouseEvent.MOUSE_MOVED
      ScaledMouseKind.PRESSED -> MouseEvent.MOUSE_PRESSED
      ScaledMouseKind.DRAGGED -> MouseEvent.MOUSE_DRAGGED
      ScaledMouseKind.RELEASED -> MouseEvent.MOUSE_RELEASED
      ScaledMouseKind.CLICKED -> MouseEvent.MOUSE_CLICKED
    }
    val boundary = ev.kind == ScaledMouseKind.ENTERED || ev.kind == ScaledMouseKind.EXITED
    val button = if (boundary) MouseEvent.NOBUTTON else e.button
    val clicks = if (boundary) 0 else e.clickCount
    val popup = if (boundary) false else e.isPopupTrigger
    inputTarget.dispatchEvent(
      MouseEvent(inputTarget, id, e.`when`, e.modifiersEx, ev.point.x, ev.point.y, e.xOnScreen, e.yOnScreen, clicks, popup, button)
    )
  }

  private fun forwardWheel(e: MouseWheelEvent) {
    val ps = pageSize ?: return
    val fit = lastFit ?: fitViewport(width, height, ps.width, ps.height)
    val pt = tabToPage(e.x, e.y, fit, ps.width, ps.height) ?: return
    inputTarget.dispatchEvent(
      MouseWheelEvent(
        inputTarget, e.id, e.`when`, e.modifiersEx, pt.x, pt.y, e.xOnScreen, e.yOnScreen, e.clickCount,
        e.isPopupTrigger, e.scrollType, e.scrollAmount, e.wheelRotation, e.preciseWheelRotation,
      )
    )
  }
}
