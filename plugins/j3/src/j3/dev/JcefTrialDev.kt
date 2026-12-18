package j3.dev

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.wm.WindowManager
import com.sun.net.httpserver.HttpServer
import j3.J3Paths
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.awt.image.BufferedImage
import java.lang.reflect.Proxy
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.Base64
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.swing.JComponent
import javax.swing.JDialog

private val PLUGIN = PluginId.getId("com.intellij.modules.jcef")
private const val TITLE = "j3-trial-ready"
private const val CLICKED = "j3-trial-clicked"

/** The trial uses five separate folders. A link must not lead to the installed app. */
internal fun trialFolders(user: Path, paths: List<Path>): Boolean {
  val root = user.resolve(".j3-dev-jcef")
  if (!root.isAbsolute || paths.size != 5 || paths.toSet().size != 5 || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return false
  val real = user.toRealPath().resolve(".j3-dev-jcef")
  return paths.all { it.parent == root && it.normalize() == it && Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) &&
                     it.toRealPath() == real.resolve(it.fileName) }
}

internal data class TrialHelper(val tag: String, val disabled: Boolean)

/** Keep only a known Chromium role, its process id and the sandbox flag. */
internal fun trialHelper(pid: Long, args: List<String>): TrialHelper? {
  val type = args.firstOrNull { it.startsWith("--type=") }?.substringAfter('=') ?: return null
  if (type !in setOf("renderer", "gpu-process", "utility", "zygote", "broker")) return null
  return TrialHelper("$pid:$type", args.any { it == "--no-sandbox" || it.startsWith("--no-sandbox=") })
}

internal fun trialSandbox(disabled: Boolean?, helpers: List<TrialHelper>): String = when {
  disabled == true || helpers.any { it.disabled } -> "off"
  disabled == false && helpers.any { it.tag.endsWith(":renderer") } -> "on"
  else -> "unknown"
}

private fun resultObject(data: String): JsonObject? = try {
  Json.parseToJsonElement(data) as? JsonObject
}
catch (_: IllegalArgumentException) {
  null
}

internal fun trialButton(data: String): Boolean {
  val nodes = resultObject(data)?.get("nodes") as? JsonArray ?: return false
  return nodes.any { item ->
    val node = item as? JsonObject ?: return@any false
    node["ignored"] != JsonPrimitive(true) && (node["role"] as? JsonObject)?.get("value") == JsonPrimitive("button") &&
    (node["name"] as? JsonObject)?.get("value") == JsonPrimitive("Trial button")
  }
}

private val page = """
  <!doctype html><meta charset="utf-8"><title>Loading</title>
  <style>body{font:18px system-ui;padding:80px 20px}button{position:absolute;left:20px;top:20px;width:160px;height:48px}</style>
  <button onclick="document.title='$CLICKED'">Trial button</button><main></main>
  <script>window.onload=()=>{document.querySelector('main').textContent='j3 rendered this local page.';document.title='$TITLE'}</script>
""".trimIndent().toByteArray()

private class TrialResult {
  var installed = false
  var loaded = false
  var version = "unknown"
  var supported = false
  var rendered = "not-installed"
  var sandboxDisabled: Boolean? = null
  var helpers = emptyList<TrialHelper>()
  var port: Int? = null
  var random: Boolean? = null
  var firstPageMs: Long? = null
  var client = false
  var button = false
  var picture = false
  var clicked = false
  var saved = false
  var contexts = "unknown"

  fun words(): String {
    val roles = helpers.joinToString(",") { it.tag }
    val sandbox = trialSandbox(sandboxDisabled, helpers)
    val disabled = helpers.any { it.disabled }
    val count = helpers.size
    return "plugin=$PLUGIN installed=$installed version=$version loaded=$loaded supported=$supported rendered=$rendered " +
           "sandbox=$sandbox debugPort=$port random=$random helpers=$count noSandboxArg=$disabled pids=[$roles] firstPageMs=$firstPageMs " +
           "devToolsClient=$client axButton=$button captureScreenshot=$picture click=$clicked saved=$saved createContext=$contexts"
  }
}

/** A failed reflection call must not put a native error, a path or page data in the log. */
private inline fun <T> probe(read: () -> T): T? = try {
  read()
}
catch (e: Exception) {
  rethrowControlFlowException(e)
  null
}
catch (_: LinkageError) {
  null
}

/** Call the browser's own client. No debugging port or JavaScript bridge is needed. */
private suspend fun TrialResult.controls(loader: ClassLoader, browser: Any, click: CompletableDeferred<Unit>): BufferedImage? {
  val tools = loader.loadClass("org.cef.browser.CefBrowser").getMethod("getDevToolsClient").invoke(browser) ?: return null
  client = true
  val method = loader.loadClass("org.cef.browser.CefDevToolsClient")
    .getMethod("executeDevToolsMethod", String::class.java, String::class.java)
  fun ask(name: String, params: String = "{}") = probe {
    val future = method.invoke(tools, name, params) as Future<*>
    (future.get(2, TimeUnit.SECONDS) as String).takeIf { it.length <= 4_000_000 }
  }
  try {
    button = ask("Accessibility.getFullAXTree")?.let(::trialButton) == true
    val image = probe {
      val result = ask("Page.captureScreenshot", """{"format":"png"}""") ?: return@probe null
      val data = (resultObject(result)?.get("data") as? JsonPrimitive)?.content ?: return@probe null
      ImageIO.read(Base64.getDecoder().decode(data).inputStream())
    }
    picture = image != null
    for (type in listOf("mousePressed", "mouseReleased")) {
      ask("Input.dispatchMouseEvent", """{"type":"$type","x":60,"y":40,"button":"left","clickCount":1}""")
    }
    clicked = withTimeoutOrNull(2_000) { click.await() } != null
    return image
  }
  finally {
    if (tools is AutoCloseable) probe { tools.close() }
  }
}

private class TrialWindow(private val loader: ClassLoader) {
  val title = CompletableDeferred<Unit>()
  val click = CompletableDeferred<Unit>()
  private var browser: Disposable? = null
  private var dialog: JDialog? = null

  fun show(project: Project, url: String): Any {
    val type = loader.loadClass("com.intellij.ui.jcef.JBCefBrowser")
    val view = type.getConstructor().newInstance() as Disposable
    browser = view
    val cef = type.getMethod("getCefBrowser").invoke(view)
    val client = type.getMethod("getJBCefClient").invoke(view)
    val display = loader.loadClass("org.cef.handler.CefDisplayHandler")
    val handler = Proxy.newProxyInstance(loader, arrayOf(display)) { proxy, method, args ->
      when (method.name) {
        "hashCode" -> System.identityHashCode(proxy)
        "equals" -> proxy === args?.firstOrNull()
        "toString" -> "Trial title"
        "onTitleChange" -> {
          when (args?.getOrNull(1)) {
            TITLE -> title.complete(Unit)
            CLICKED -> click.complete(Unit)
          }
          null
        }
        else -> if (method.returnType == Boolean::class.javaPrimitiveType) false else null
      }
    }
    client.javaClass.getMethod("addDisplayHandler", display, loader.loadClass("org.cef.browser.CefBrowser")).invoke(client, handler, cef)
    val window = JDialog(WindowManager.getInstance().getFrame(project), "j3 Web Preview")
    dialog = window
    window.contentPane = type.getMethod("getComponent").invoke(view) as JComponent
    window.setSize(640, 360)
    window.setLocationRelativeTo(window.owner)
    window.isVisible = true
    type.getMethod("loadURL", String::class.java).invoke(view, url)
    return cef
  }

  /** Swing cannot paint a native child. Use the browser's own picture for that area. */
  fun snapshot(pageImage: BufferedImage?): BufferedImage {
    val window = checkNotNull(dialog)
    val image = BufferedImage(window.width, window.height, BufferedImage.TYPE_INT_RGB)
    val graphics = image.createGraphics()
    try {
      window.printAll(graphics)
      if (pageImage != null) {
        val area = window.contentPane
        val origin = javax.swing.SwingUtilities.convertPoint(area, 0, 0, window)
        graphics.drawImage(pageImage, origin.x, origin.y, area.width, area.height, null)
      }
    }
    finally {
      graphics.dispose()
    }
    return image
  }

  fun close() {
    try {
      dialog?.dispose()
    }
    finally {
      browser?.let { Disposer.dispose(it) }
    }
  }
}

private suspend fun TrialResult.render(project: Project, loader: ClassLoader, paths: List<Path>, ready: (String) -> Unit) {
  val window = TrialWindow(loader)
  val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
  try {
    server.createContext("/") { exchange ->
      exchange.use {
        it.responseHeaders.set("Content-Type", "text/html; charset=utf-8")
        it.responseHeaders.set("Content-Security-Policy", "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'")
        it.sendResponseHeaders(200, page.size.toLong())
        it.responseBody.write(page)
      }
    }
    server.start()
    val url = "http://127.0.0.1:" + server.address.port + "/"
    val started = System.nanoTime()
    val cef = withContext(Dispatchers.EDT) { window.show(project, url) }
    val loadedPage = withTimeoutOrNull(15_000) { window.title.await() } != null
    if (loadedPage) firstPageMs = (System.nanoTime() - started) / 1_000_000
    rendered = if (loadedPage) TITLE else "timeout"
    sandboxDisabled = probe {
      val app = loader.loadClass("com.intellij.ui.jcef.JBCefApp")
      val settings = app.getMethod("getCefSettings").invoke(app.getMethod("getInstance").invoke(null))
      settings.javaClass.getField("no_sandbox").getBoolean(settings)
    }
    helpers = probe {
      ProcessHandle.current().descendants().use { processes ->
        processes.iterator().asSequence().mapNotNull { process ->
          trialHelper(process.pid(), process.info().arguments().orElse(emptyArray()).asList())
        }.take(64).toList()
      }
    }.orEmpty()
    ready("pid=" + ProcessHandle.current().pid() + " helpers=" + helpers.joinToString(",") { it.tag })
    fun localPage() = loadedPage && probe { loader.loadClass("org.cef.browser.CefBrowser").getMethod("getURL").invoke(cef) } == url
    val image = if (localPage()) probe { controls(loader, cef, window.click) } else null
    if (localPage()) saved = probe {
      val snapshot = withContext(Dispatchers.EDT) { window.snapshot(image) }
      if (!trialFolders(Path.of(System.getProperty("user.home")), paths)) return@probe false
      Files.newOutputStream(paths.first().resolve("jcef-trial.png"), StandardOpenOption.CREATE_NEW).use {
        ImageIO.write(snapshot, "png", it)
      }
    } == true
    delay(20_000)
  }
  finally {
    try {
      server.stop(0)
    }
    finally {
      withContext(NonCancellable + Dispatchers.EDT) { window.close() }
    }
  }
}

internal suspend fun jcefTrial(project: Project, ready: (String) -> Unit): String = withContext(Dispatchers.IO) {
  val result = TrialResult()
  val paths = listOf(
    J3Paths.home(), PathManager.getConfigDir(), PathManager.getSystemDir(), PathManager.getPluginsDir(), PathManager.getLogDir(),
  )
  if (probe { trialFolders(Path.of(System.getProperty("user.home")), paths) } != true) return@withContext "not run: outside trial home"
  probe {
    result.port = Registry.intValue("ide.browser.jcef.debug.port", -1)
    result.random = Registry.`is`("ide.browser.jcef.debug.port.random.enabled", false)
    val plugins = PluginManagerCore.getPluginSet()
    val plugin = plugins.findInstalledPlugin(PLUGIN) ?: return@probe
    result.installed = true
    result.version = plugin.version?.takeIf { it.matches(Regex("[A-Za-z0-9._+-]{1,100}")) } ?: "unknown"
    result.rendered = "not-loaded"
    val declared = plugin.contentModules.singleOrNull { it.moduleId.name == "intellij.platform.ui.jcef" } ?: return@probe
    val module = plugins.findEnabledModule(declared.moduleId)?.takeIf { it.parent.pluginId == PLUGIN } ?: return@probe
    val loader = module.pluginClassLoader ?: return@probe
    result.loaded = true
    result.rendered = "debug-enabled"
    if (result.port != -1 || result.random != false) return@probe
    result.contexts = probe {
      loader.loadClass("org.cef.browser.CefRequestContext").methods.filter { it.name == "createContext" }
        .joinToString("|") { method -> method.parameterTypes.joinToString(",", "(", ")") { it.simpleName } }
    } ?: "unknown"
    result.rendered = "unsupported"
    result.supported = loader.loadClass("com.intellij.ui.jcef.JBCefApp").getMethod("isSupported").invoke(null) == true
    if (!result.supported) return@probe
    result.rendered = "open-failed"
    result.render(project, loader, paths, ready)
  }
  result.words()
}
