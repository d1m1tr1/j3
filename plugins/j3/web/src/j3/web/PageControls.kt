package j3.web

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.application.EDT
import com.intellij.openapi.diagnostic.logger
import j3.browser.Clip
import j3.browser.PageSize
import j3.browser.WebCommand
import j3.browser.WebReply
import j3.browser.clickPlace
import j3.browser.cutPicture
import j3.browser.pictureClip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import org.cef.browser.CefBrowser
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit

private const val STALE = "The tab or page changed, or access stopped. Read the page again."
private const val MAX_OUTLINE = 16_000
private const val MAX_REPLY = 4_000_000
/** The most bytes of a picture that an agent gets, and of one that the user makes. */
private const val AGENT_PICTURE = 3_000_000
private const val USER_PICTURE = 24_000_000
private val PNG = listOf<Byte>(-119, 80, 78, 71, 13, 10, 26, 10)
private val keys = mapOf(
  "Enter" to 13, "Backspace" to 8, "Tab" to 9, "Escape" to 27, "Space" to 32, "ArrowLeft" to 37, "ArrowUp" to 38,
  "ArrowRight" to 39, "ArrowDown" to 40, "Home" to 36, "End" to 35, "Delete" to 46, "PageUp" to 33, "PageDown" to 34,
)

private fun JsonObject.axText(key: String): String? =
  ((get(key) as? JsonObject)?.get("value") as? JsonPrimitive)?.content

internal data class Outline(val text: String, val ids: Map<String, Int>)

/** Accessible names and roles only. Never return input values, HTML, page storage, URLs of child frames or raw CDP data. */
internal fun outline(tree: JsonObject, token: String): Outline {
  val ids = mutableMapOf<String, Int>()
  val result = StringBuilder()
  for (value in (tree["nodes"] as? JsonArray).orEmpty()) {
    val node = value as? JsonObject ?: continue
    if (node["ignored"] == JsonPrimitive(true)) continue
    val role = node.axText("role")?.takeIf { it.length in 1..48 && it.all(Char::isLetterOrDigit) } ?: continue
    if (role in setOf("none", "generic", "InlineTextBox", "LineBreak")) continue
    val name = node.axText("name").orEmpty().take(240).map { if (it.isISOControl()) ' ' else it }.joinToString("").trim()
    val backend = (node["backendDOMNodeId"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
    if (name.isBlank() && backend == null) continue
    val ref = if (backend != null) "$token-${ids.size + 1}" else ""
    val line = (if (ref.isEmpty()) "" else "[$ref] ") + role + " " + name + "\n"
    if (result.length + line.length > MAX_OUTLINE || ids.size >= 250) break
    if (backend != null) ids[ref] = backend
    result.append(line)
  }
  return Outline(result.toString().ifBlank { "No accessible elements were found." }, ids)
}

private class Revoked : Exception()
private class PictureTooLarge(val bytes: Int) : Exception()

/** A picture of a page: its number as the engine counts the parts of the page, and the address of what it showed when it was clicked. */
internal class PictureNode(val node: Int, val source: String)

/** One serialized command stream per page. No user-provided method, script or protocol argument is accepted. */
internal class PageControls(private val page: ChromiumPage, private val browser: CefBrowser) {
  private val lock = Mutex()
  private val emulation = j3.browser.EmulationTracker()
  private var refs: Map<String, Int> = emptyMap()
  private var refDocument = -1L

  /** Whether [size] requires CDP emulation updates or cleanup (false for untouched normal pages, #130). */
  fun shouldReconcileEmulation(size: PageSize?): Boolean = emulation.shouldReconcile(size)

  suspend fun perform(command: WebCommand, document: Long, allowed: () -> Boolean): WebReply = lock.withLock {
    try {
      withContext(Dispatchers.IO) {
        val operation = Operation(document, allowed)
        operation.execute(command)
      }
    }
    catch (_: Revoked) {
      WebReply(STALE, error = true)
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      // The kind of the error only: its words can be of the page.
      logger<PageControls>().info("j3 browser: ${command.javaClass.simpleName} failed: ${e.javaClass.simpleName}")
      WebReply("The browser could not complete that request. Read the page again.", error = true)
    }
  }

  /** For the user: what is in sight of the page [document], also while parts of it load. Null when that is not possible now. */
  suspend fun screenshot(document: Long): ByteArray? = forUser(document) { shot(USER_PICTURE) }

  /** The picture at [x], [y] of the view that shows [source]; null when there is none any more, or when it is in a frame of another site. */
  suspend fun pictureAt(document: Long, x: Int, y: Int, source: String): PictureNode? = forUser(document) { pictureAt(x, y, source) }

  /** What is in sight of [picture], as the page shows it. */
  suspend fun picture(document: Long, picture: PictureNode): ByteArray? = forUser(document) { picture(picture) }

  /**
   * Applies or clears all three CDP mobile/touch emulation settings without altering User-Agent (#130).
   * Emulation is tab-level (not tied to one DOM snapshot), so document commits during reload/navigation must never
   * abort cleanup mid-flight; instead we guard strictly on [page.usable] and [page.activePageSize] == [size].
   */
  suspend fun applyEmulation(size: PageSize?) = lock.withLock {
    if (!emulation.shouldReconcile(size)) return@withLock
    try {
      withContext(Dispatchers.IO) {
        suspend fun sendTab(name: String, params: JsonObject = JsonObject(emptyMap())) {
          val result = withContext(Dispatchers.EDT) {
            currentCoroutineContext().ensureActive()
            if (!page.usable() || page.activePageSize != size) throw Revoked()
            checkNotNull(browser.devToolsClient).executeDevToolsMethod(name, params.toString())
          }
          result.get(3, TimeUnit.SECONDS)
        }
        if (size != null && size.touch) {
          emulation.beginApply(size)
          sendTab("Emulation.setDeviceMetricsOverride", buildJsonObject {
            put("width", size.width)
            put("height", size.height)
            put("deviceScaleFactor", 0)
            put("mobile", true)
          })
          sendTab("Emulation.setTouchEmulationEnabled", buildJsonObject { put("enabled", true); put("maxTouchPoints", 5) })
          sendTab("Emulation.setEmitTouchEventsForMouse", buildJsonObject { put("enabled", true) })
        }
        else {
          sendTab("Emulation.clearDeviceMetricsOverride")
          sendTab("Emulation.setTouchEmulationEnabled", buildJsonObject { put("enabled", false) })
          sendTab("Emulation.setEmitTouchEventsForMouse", buildJsonObject { put("enabled", false) })
          emulation.finishClear()
        }
      }
    }
    catch (_: Revoked) {
      Unit
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      logger<PageControls>().info("j3 browser: applyEmulation failed: ${e.javaClass.simpleName}")
    }
  }

  /** Whether the page says that it is dark. False when it cannot be asked: then it is seen on white, as in every browser. */
  suspend fun saysDark(): Boolean = lock.withLock {
    try {
      val answer = withContext(Dispatchers.EDT) {
        if (!page.usable()) return@withContext null
        browser.devToolsClient?.executeDevToolsMethod("Runtime.evaluate", buildJsonObject {
          put("expression", j3.browser.PAGE_SAYS_DARK)
          put("returnByValue", true)
        }.toString())
      }
      val said = withContext(Dispatchers.IO) { answer?.get(3, TimeUnit.SECONDS) } ?: return@withLock false
      val result = (Json.parseToJsonElement(said) as? JsonObject)?.get("result") as? JsonObject
      (result?.get("value") as? JsonPrimitive)?.content == "true"
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      logger<PageControls>().info("j3 browser: the page was not asked for its ground: ${e.javaClass.simpleName}")
      false
    }
  }

  private suspend fun <T> forUser(document: Long, action: suspend Operation.() -> T?): T? = lock.withLock {
    try {
      withContext(Dispatchers.IO) { Operation(document, { true }, byUser = true).action() }
    }
    catch (_: Revoked) {
      null
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      null
    }
  }

  private inner class Operation(private val document: Long, private val allowed: () -> Boolean, private val byUser: Boolean = false) {
    /** Check inside the event callback, after any wait in the queue. */
    private suspend fun <T> guarded(action: () -> T): T = withContext(Dispatchers.EDT) {
      currentCoroutineContext().ensureActive()
      if (!allowed() || !page.usable() || document != page.document || page.loading && !byUser ||
          webUri(page.address) == null || page.address != browser.url) throw Revoked()
      action()
    }

    private suspend fun send(
      name: String,
      params: JsonObject = JsonObject(emptyMap()),
      most: Int = MAX_REPLY,
      onTooLarge: ((Int) -> Nothing)? = null,
    ): JsonObject {
      val result = guarded { checkNotNull(browser.devToolsClient).executeDevToolsMethod(name, params.toString()) }
      val data = result.get(3, TimeUnit.SECONDS)
      guarded { Unit }
      if (data.length > most) {
        if (onTooLarge != null) onTooLarge(data.length)
        check(false)
      }
      return Json.parseToJsonElement(data) as JsonObject
    }

    suspend fun shot(most: Int): ByteArray {
      // In the reply three bytes are four letters; map oversized responses to PictureTooLarge before generic checks (#130).
      val limit = maxOf(MAX_REPLY, most / 3 * 4 + 1024)
      val reply = send(
        "Page.captureScreenshot",
        buildJsonObject { put("format", "png"); put("captureBeyondViewport", false) },
        limit,
        onTooLarge = { len -> throw PictureTooLarge(len / 4 * 3) },
      )
      val data = Base64.getDecoder().decode((reply["data"] as JsonPrimitive).content)
      if (data.size > most) throw PictureTooLarge(data.size)
      check(data.size >= 8 && data.take(8) == PNG)
      // The engine leaves a page without a colour see-through. As seen, it can be larger than it was.
      return j3.browser.onGround(data, page.ground).also { if (it.size > most) throw PictureTooLarge(it.size) }
    }

    suspend fun emulate(size: PageSize?) {
      if (!emulation.shouldReconcile(size)) return
      if (size != null && size.touch) {
        emulation.beginApply(size)
        send("Emulation.setDeviceMetricsOverride", buildJsonObject {
          put("width", size.width)
          put("height", size.height)
          put("deviceScaleFactor", 0)
          put("mobile", true)
        })
        send("Emulation.setTouchEmulationEnabled", buildJsonObject { put("enabled", true); put("maxTouchPoints", 5) })
        send("Emulation.setEmitTouchEventsForMouse", buildJsonObject { put("enabled", true) })
      }
      else {
        send("Emulation.clearDeviceMetricsOverride")
        send("Emulation.setTouchEmulationEnabled", buildJsonObject { put("enabled", false) })
        send("Emulation.setEmitTouchEventsForMouse", buildJsonObject { put("enabled", false) })
        emulation.finishClear()
      }
    }

    /** What is in sight, in px of the page, with its place in the page and its zoom. */
    private suspend fun sight(): JsonObject = send("Page.getLayoutMetrics")["cssVisualViewport"] as? JsonObject ?: throw Revoked()
    private fun JsonObject.number(key: String): Double = (get(key) as? JsonPrimitive)?.doubleOrNull?.takeIf(Double::isFinite) ?: throw Revoked()

    /** The address of what the picture [node] shows now, of all that it can choose from. A constant question of j3's: nothing of a caller is in it. */
    private suspend fun sourceOf(node: Int): String? {
      val target = (send("DOM.resolveNode", buildJsonObject { put("backendNodeId", node) })["object"] as? JsonObject)?.get("objectId") as? JsonPrimitive ?: return null
      val answer = send("Runtime.callFunctionOn", buildJsonObject {
        put("objectId", target)
        put("returnByValue", true)
        put("functionDeclaration", "function() { return String(this.currentSrc || this.src || '') }")
      }, USER_PICTURE)
      send("Runtime.releaseObject", buildJsonObject { put("objectId", target) })
      return ((answer["result"] as? JsonObject)?.get("value") as? JsonPrimitive)?.content
    }

    suspend fun pictureAt(x: Int, y: Int, source: String): PictureNode? {
      val sight = sight()
      // The engine looks for a place of the page, and the click has one of the view.
      val hit = send("DOM.getNodeForLocation", buildJsonObject {
        put("x", (x / sight.number("zoom") + sight.number("pageX")).toInt())
        put("y", (y / sight.number("zoom") + sight.number("pageY")).toInt())
      })
      val node = (hit["backendNodeId"] as? JsonPrimitive)?.intOrNull ?: return null
      return if (sourceOf(node) == source) PictureNode(node, source) else null
    }

    private suspend fun corners(node: Int): List<Double>? {
      val quads = send("DOM.getContentQuads", buildJsonObject { put("backendNodeId", node) })["quads"] as? JsonArray
      return (quads?.firstOrNull() as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull ?: return null }
    }

    suspend fun picture(picture: PictureNode): ByteArray? {
      val node = picture.node
      val sight = sight()
      val view = Clip(0.0, 0.0, sight.number("clientWidth"), sight.number("clientHeight"))
      val corners = corners(node) ?: return null
      val clip = pictureClip(corners, view) ?: return null
      val shot = shot(USER_PICTURE)
      // It moved, or shows another picture by now: the cut would be of something else.
      return if (corners(node) == corners && sourceOf(node) == picture.source) cutPicture(shot, clip, view) else null
    }

    suspend fun execute(command: WebCommand): WebReply {
      guarded { Unit }
      val answer = when (command) {
        WebCommand.Read -> {
          refs = emptyMap()
          val outline = outline(send("Accessibility.getFullAXTree"), UUID.randomUUID().toString().take(12))
          guarded {
            refs = outline.ids
            refDocument = document
          }
          WebReply(outline.text)
        }
        WebCommand.Diagnostics -> {
          val generation = page.diagnostics.generation
          val metrics = send("Page.getLayoutMetrics")
          val viewport = metrics["cssLayoutViewport"] as? JsonObject ?: throw Revoked()
          val width = (viewport["clientWidth"] as? JsonPrimitive)?.intOrNull ?: throw Revoked()
          val height = (viewport["clientHeight"] as? JsonPrimitive)?.intOrNull ?: throw Revoked()
          val report = page.diagnostics.snapshot(generation, width, height, page.activePageSize) ?: throw Revoked()
          WebReply(report)
        }
        WebCommand.Screenshot -> try {
          WebReply("Current page", shot(AGENT_PICTURE))
        }
        catch (_: PictureTooLarge) {
          WebReply("The screenshot is larger than 3 MB. Try a smaller page size.", error = true)
        }
        is WebCommand.Resize -> {
          guarded { Unit }
          if (!page.applyHostPageSize(command.size, allowed)) throw Revoked()
          emulate(command.size)
          kotlinx.coroutines.delay(60)
          val metrics = send("Page.getLayoutMetrics")
          val viewport = metrics["cssLayoutViewport"] as? JsonObject ?: throw Revoked()
          val width = (viewport["clientWidth"] as? JsonPrimitive)?.intOrNull ?: throw Revoked()
          val height = (viewport["clientHeight"] as? JsonPrimitive)?.intOrNull ?: throw Revoked()
          val verb = if (command.size == null) "reset" else "set"
          WebReply("Page size $verb to $width × $height.")
        }
        is WebCommand.Click -> click(command.ref)
        is WebCommand.Type -> {
          if (command.text.length !in 1..8_192) return WebReply("Type between 1 and 8192 characters.", error = true)
          send("Input.insertText", buildJsonObject { put("text", command.text) })
          WebReply("Typed.")
        }
        is WebCommand.Press -> {
          val code = keys[command.key] ?: return WebReply("That key isn't supported.", error = true)
          for (type in listOf("keyDown", "keyUp")) {
            send("Input.dispatchKeyEvent", buildJsonObject {
              put("type", type)
              put("key", if (command.key == "Space") " " else command.key)
              put("code", command.key)
              put("windowsVirtualKeyCode", code)
              if (type == "keyDown" && command.key == "Enter") put("text", "\r")
              if (type == "keyDown" && command.key == "Space") put("text", " ")
            })
          }
          WebReply("Pressed the key.")
        }
        is WebCommand.Scroll -> {
          if (command.down !in -4096..4096) return WebReply("Scroll by at most 4096 pixels.", error = true)
          send("Input.dispatchMouseEvent", buildJsonObject {
            put("type", "mouseWheel")
            put("x", 40)
            put("y", 40)
            put("deltaX", 0)
            put("deltaY", command.down)
          })
          WebReply("Scrolled.")
        }
        is WebCommand.Navigate -> {
          if (webUri(command.url) == null) return WebReply("Only HTTP and HTTPS addresses can open here.", error = true)
          return guarded {
            page.events.agentGoes()
            page.navigate(command.url)
            WebReply("Navigation started.")
          }
        }
      }
      return guarded { answer }
    }

    private suspend fun click(ref: String): WebReply {
      val node = refs[ref]?.takeIf { document == refDocument } ?: throw Revoked()
      val place = clickPlace(node) { method, params -> send(method, params) }
        ?: return WebReply("The element is covered or moved. Read the page again.", error = true)
      for (type in listOf("mousePressed", "mouseReleased")) {
        send("Input.dispatchMouseEvent", buildJsonObject {
          put("type", type)
          put("x", place.x)
          put("y", place.y)
          put("button", "left")
          put("clickCount", 1)
        })
      }
      return WebReply("Clicked.")
    }
  }
}
