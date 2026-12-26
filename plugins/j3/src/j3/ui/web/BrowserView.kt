package j3.ui.web

import com.intellij.openapi.Disposable
import j3.browser.PageSize
import j3.browser.WebEdit
import j3.browser.WebSpot
import kotlinx.coroutines.flow.StateFlow
import javax.swing.JComponent

internal enum class BrowserControl { NONE, AGENT, USER }

internal data class BrowserState(
  val address: String = "",
  val title: String = "",
  val back: Boolean = false,
  val forward: Boolean = false,
  val loading: Boolean = false,
  /** The page at [address] could not be loaded. */
  val unavailable: Boolean = false,
  /** It could not, because the engine refused its certificate. */
  val certificate: Boolean = false,
  /** False while [address] is only where the tab wants to go, and nothing of it was loaded. */
  val loaded: Boolean = true,
  /** The user stopped the way to the last address. */
  val stopped: Boolean = false,
  /** The tab is on its way to another page, and that is not there yet. */
  val moving: Boolean = false,
  val notice: String? = null,
  /** In percent, one of [ZOOM_STEPS]. */
  val zoom: Int = 100,
  val control: BrowserControl = BrowserControl.NONE,
  /** True while this tab was opened by the user and has never been shared with an agent (#124). */
  val userOnly: Boolean = false,
  /** The start of the turn in which the agent used the tab last; null when it did not, or since the user took the tab over. */
  val actedIn: Long? = null,
  /** Active fixed page size override independent of the tab size; null means "As the tab" (#130). */
  val pageSize: PageSize? = null,
)

/** What a tab shows whose engine has no address yet: the one that it wants ([address]), as a page on its way. */
internal fun wanted(state: BrowserState, address: String): BrowserState =
  if (state.address.isNotBlank() || address.isBlank()) state
  else state.copy(address = address, loading = !state.unavailable && !state.stopped && state.notice == null, loaded = false)

/** One view per editor. Call all actions on the event thread. An empty find text clears the highlights. */
internal interface BrowserView : Disposable {
  val component: JComponent
  val state: StateFlow<BrowserState>
  fun navigate(url: String)
  fun back()
  fun forward()
  fun reload()
  fun stop()
  fun find(text: String, forward: Boolean = true)
  /** One step up or down by the sign of [delta]; 0 is 100 %. */
  fun zoom(delta: Int)
  /** Sets or clears a fixed page size independent of the tab size (#130). */
  fun setPageSize(size: PageSize?) {}
  /** A new tab of the user in the same thread. */
  fun newTab()
  /** Called for a right click in the page. */
  var onMenu: ((WebSpot) -> Unit)?
  /** Called when Tab, or ⇧Tab with false, goes out of the page. */
  var onLeave: ((next: Boolean) -> Unit)?
  /** Whether the page of [spot] is still there; says so when it is not. What follows does nothing then, and gives false. */
  fun still(spot: WebSpot): Boolean
  /** Opens [url], which was under [spot], beside this tab. */
  fun openInTab(url: String, spot: WebSpot): Boolean
  fun edit(edit: WebEdit, spot: WebSpot): Boolean
  /** The number of the page that is there: another one after each navigation. */
  val document: Long
  /** What is in sight of the page [document], as a PNG; null when it cannot be taken, or when another page is there. */
  suspend fun screenshot(document: Long): ByteArray?
  suspend fun picture(spot: WebSpot): ByteArray?
  fun savePicture(spot: WebSpot): Boolean
  /** Closes this tab. */
  fun close()
  fun developerTools()
  fun takeOver()
  /** Gives the tab back to the agent. Asks first where the page went to a private address by itself. */
  suspend fun resume()
}
