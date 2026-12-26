package j3.browser

import com.intellij.openapi.Disposable
import java.nio.file.Path
import javax.swing.JComponent

/** The platform may load this interface without installing the optional Chromium plugin. */
interface WebEngine {
  val supportsLocalHtml: Boolean get() = false
  /** Call on the event thread. A null page means the reason was reported to [events]. */
  fun open(ownerThread: String, privateProfile: Boolean, events: WebEvents): WebPage?
  fun closeThread(ownerThread: String)
}

class WebResource(val bytes: ByteArray, val mime: String)

enum class WebEdit { CUT, COPY, PASTE, SELECT_ALL }

/**
 * What is under a right click at [x], [y] of the page's component. [link] and [picture] are addresses with http or https only,
 * else null. [hasPicture]: there is a picture that can be cut out of what the page shows. [can]: what the page lets do there.
 * All of it is of the page, so none of it is to be trusted. [id] names the spot for [WebPage].
 */
data class WebSpot(
  val x: Int, val y: Int, val link: String?, val picture: String?, val hasPicture: Boolean, val selection: String, val field: Boolean, val can: Set<WebEdit>, val document: Long, val id: Long,
)

interface WebEvents {
  val localHost: String? get() = null
  /** Only the local page of this tab can answer. Call on a worker thread. */
  fun localResource(url: String): WebResource? = null
  /**
   * The main page is at [address] now, or a new document of it begins there. Called on the thread where it happens, in order,
   * before the page loads more: what an agent may do follows this and not [state], which only draws.
   * [fresh]: a new page came, and not the old one that changed its address.
   */
  fun moved(address: String, document: Long, fresh: Boolean = false)
  /** Call on the event thread, with the values of the moment that is told. */
  fun state(address: String, title: String, loading: Boolean, back: Boolean, forward: Boolean, document: Long)
  /**
   * Called on an engine thread when the page asks for a new tab. [gesture] is null when the engine does not report it.
   * Null refuses the popup. Otherwise give the result to [popup].
   */
  fun popupTicket(gesture: Boolean?): Long? = null
  /** Call on the event thread with the ticket of [popupTicket]. A change of control since then refuses the popup. */
  fun popup(url: String, ticket: Long)
  /** Something was refused, with the [reason] for the user. [address]: the main page did not go there. */
  fun blocked(reason: String, address: String? = null)
  /** The browser engine itself could not start or verify its sandbox/profile. Separate from page/action [blocked] notices. */
  fun startupFailed(reason: String) { blocked(reason) }
  fun loadFailed(url: String)
  /** The certificate of the main page at [url] could not be verified, so it was not opened. Call on the event thread, before [loadFailed] of the same load. */
  fun certificateProblem(url: String) {}
  /**
   * Called on an engine thread before each request. [navigation] is true for a frame navigation and false for a resource of
   * the page; [mainPage] for a navigation of the main frame, [get] for a plain request without data. False blocks the request.
   */
  fun allowsAddress(url: String, navigation: Boolean, mainPage: Boolean, get: Boolean): Boolean = true
  /** The same for a redirect: the server of [from] leads the request to [to]. Called before [allowsAddress] of [to]. */
  fun allowsRedirect(from: String, to: String, navigation: Boolean, mainPage: Boolean, get: Boolean): Boolean = allowsAddress(to, navigation, mainPage, get)
  /** An agent goes somewhere: called right before the main page does. */
  fun agentGoes() {}
  /**
   * Called on an engine thread when a request, a download or a question of the page begins. What it gives goes to
   * [stands] later: false refuses the redirect or the answer, because the agent that the page ran under is gone.
   */
  fun began(): Int? = null
  fun stands(began: Int?): Boolean = true
  /** The user pressed Tab on the last part of the page, or with [next] false ⇧Tab on the first one: the focus goes out of the page. Call on the event thread. */
  fun leaves(next: Boolean) {}
  /** The user made a right click in the page. Call on the event thread. */
  fun menu(spot: WebSpot) {}
  /** Answer on the event thread with the file to save to, or null to deny. */
  fun download(address: String, name: String, answer: (Path?) -> Unit) = answer(null)
  /** Answer on the event thread. Discard the callback to deny. */
  fun permission(address: String, permission: String, answer: (Boolean) -> Unit) = answer(false)
}

interface WebPage : Disposable {
  val component: JComponent
  /** Wait for the engine and recheck access on the event thread before the first request. */
  suspend fun startAgentVisit(url: String, allowed: () -> Boolean): Boolean
  fun navigate(url: String)
  fun back()
  fun forward()
  fun reload()
  fun stop()
  fun find(text: String, forward: Boolean)
  fun zoomTo(percent: Int)
  fun developerTools()
  /** Whether the page and the frame of the right click [spot] are still there. */
  fun holds(spot: Long): Boolean
  /** Does [edit] in the frame of the right click [spot], whoever has the focus now. False when that frame, or the page, is another one. */
  fun edit(edit: WebEdit, spot: Long): Boolean
  /** For the user: the part of the page that is in sight, as a PNG. Null when it is not the page [document], or not possible now. */
  suspend fun screenshot(document: Long): ByteArray?
  /** The picture under the right click [spot] as the page shows it: what of it is in sight. Null as with [screenshot]. */
  suspend fun picture(spot: Long): ByteArray?
  /** Saves [url] as a download of the page [document]: the user is asked as for each one. */
  fun download(url: String, document: Long)
  /** Clear the page history on both sides of manual control. */
  fun diagnosticsEnabled(enabled: Boolean) {}
  /** Sets or clears a fixed page size independent of the tab size (#130). Call on the event thread. */
  fun pageSize(size: PageSize?) {}
  /** The caller must check the session, tab and control generation in [allowed], including after suspension. */
  suspend fun perform(command: WebCommand, document: Long, allowed: () -> Boolean): WebReply
}

sealed interface WebCommand {
  data object Read : WebCommand
  data object Diagnostics : WebCommand
  data object Screenshot : WebCommand
  data class Click(val ref: String) : WebCommand
  data class Type(val text: String) : WebCommand
  data class Press(val key: String) : WebCommand
  data class Scroll(val down: Int) : WebCommand
  data class Navigate(val url: String) : WebCommand
  /** Set a fixed page size, or null to reset to the tab size (#130). */
  data class Resize(val size: PageSize?) : WebCommand
}

data class WebReply(val text: String, val png: ByteArray? = null, val error: Boolean = false)
