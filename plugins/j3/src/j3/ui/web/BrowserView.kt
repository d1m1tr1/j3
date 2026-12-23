package j3.ui.web

import com.intellij.openapi.Disposable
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
  val notice: String? = null,
  val control: BrowserControl = BrowserControl.NONE,
)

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
  fun zoom(delta: Int)
  fun developerTools()
  fun takeOver()
  fun resume()
}
