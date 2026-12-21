package j3.ui

import androidx.compose.runtime.Composable
import com.intellij.openapi.wm.ToolWindow
import org.jetbrains.jewel.bridge.JewelComposePanel
import org.jetbrains.jewel.bridge.ToolWindowScope
import org.jetbrains.jewel.bridge.addComposeTab
import javax.swing.JComponent

/**
 * Whether a turn of the wheel that began over a Compose surface of j3 may go on to what the surface stands in:
 * never. Whether something inside took it ([consumedInside]) and which way it went ([horizontal]) change nothing.
 * A turn that nothing inside takes, as at the end of a list, would otherwise reach the first part above that
 * listens for the wheel: the row of editor tabs, which then scrolls.
 */
@Suppress("UNUSED_PARAMETER")
fun wheelLeavesJ3(consumedInside: Boolean, horizontal: Boolean): Boolean = false

/**
 * Makes [surface] the end of every turn of the wheel that comes up to it from inside: the turn is taken there and
 * nothing is done with it. What scrolls inside the surface has had the turn before.
 */
fun <C : JComponent> keepWheel(surface: C): C {
  surface.addMouseWheelListener { turn -> if (!wheelLeavesJ3(turn.isConsumed, turn.isShiftDown)) turn.consume() }
  return surface
}

/** The Swing panel that holds the Compose content around it. A popup that must open under a part of the content uses it. It is null before the panel exists. */
val LocalHostPanel = androidx.compose.runtime.staticCompositionLocalOf<() -> JComponent?> { { null } }

/**
 * A Compose surface of j3 as a Swing component: Jewel's own panel, whose wheel turns stay in it ([keepWheel]), with
 * the kit of the theme that is on ([j3.ui.kit.ProvideKit]). Every Compose surface of j3 is made here.
 */
fun j3ComposePanel(content: @Composable () -> Unit): JComponent {
  var panel: JComponent? = null
  panel = JewelComposePanel(content = { androidx.compose.runtime.CompositionLocalProvider(LocalHostPanel provides { panel }) { j3.ui.kit.ProvideKit { content() } } })
  return j3Surface(panel)
}

/**
 * What [j3ComposePanel] makes of the panel that holds the Compose content: its wheel turns stay in it ([keepWheel]),
 * and it asks for no room of its own. A Compose panel has no layout, so out of its window (a tab that is not shown)
 * it would give the size it last had as its least size. The tabs of an editor window take the largest least size of
 * their tabs, and a split gives its halves by those sizes: the new half would get a sliver and its divider would not
 * move. On screen the least size of such a panel is one pixel anyway; this keeps it so off screen too.
 */
internal fun <C : JComponent> j3Surface(panel: C): C {
  panel.minimumSize = java.awt.Dimension(0, 0)
  return keepWheel(panel)
}

/**
 * A tab of a tool window that is a Compose surface of j3: Jewel's own, whose wheel turns stay in it ([keepWheel]).
 * The content has [LocalHostPanel]: the panel of the tab, which a popup under a part of the content needs, and the
 * kit of the theme that is on ([j3.ui.kit.ProvideKit]).
 */
fun ToolWindow.addJ3ComposeTab(name: String, content: @Composable ToolWindowScope.() -> Unit) {
  val before = contentManager.contents.toSet()
  var host: JComponent? = null
  addComposeTab(name) {
    androidx.compose.runtime.CompositionLocalProvider(LocalHostPanel provides { host }) { j3.ui.kit.ProvideKit { content() } }
  }
  for (added in contentManager.contents) {
    if (added !in before) {
      host = added.component
      keepWheel(added.component)
    }
  }
}

/** For dev runs: where the conversation of each thread that is on screen stands, as the first row in sight and how far it is scrolled. */
internal object ChatScrollSeen {
  val at = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Int>>()
}
