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
  val host = androidx.compose.runtime.mutableStateOf<JComponent?>(null)
  val panel = JewelComposePanel(content = {
    androidx.compose.runtime.CompositionLocalProvider(LocalHostPanel provides { host.value }) { J3Surface(host) { content() } }
  })
  host.value = panel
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
  val host = androidx.compose.runtime.mutableStateOf<JComponent?>(null)
  addComposeTab(name) {
    androidx.compose.runtime.CompositionLocalProvider(LocalHostPanel provides { host.value }) { J3Surface(host) { content() } }
  }
  for (added in contentManager.contents) {
    if (added !in before) {
      host.value = added.component
      keepWheel(added.component)
    }
  }
}

/**
 * What every Compose surface of j3 has around its content: the app's motion ([rememberAppMotion]), whether its
 * [host] panel is showing ([ProvideHostShowing]), and the kit ([j3.ui.kit.ProvideKit]).
 */
@Composable
private fun J3Surface(host: androidx.compose.runtime.State<JComponent?>, content: @Composable () -> Unit) {
  androidx.compose.runtime.CompositionLocalProvider(j3.ui.kit.LocalMotion provides rememberAppMotion()) {
    ProvideHostShowing(host) { j3.ui.kit.ProvideKit { content() } }
  }
}

/**
 * The app's motion: its one ticker and its policy ([MotionService]). In unit tests, and with no app, motion is still
 * ([j3.ui.kit.MotionEnv.Still]): the settings of the app are not read.
 */
@Composable
private fun rememberAppMotion(): j3.ui.kit.MotionEnv {
  val service = androidx.compose.runtime.remember {
    com.intellij.openapi.application.ApplicationManager.getApplication()?.takeUnless { it.isUnitTestMode }?.let { MotionService.getInstance() }
  } ?: return j3.ui.kit.MotionEnv.Still
  val allowed = androidx.compose.runtime.produceState(service.system.allowed.value, service) { service.system.allowed.collect { value = it } }
  return androidx.compose.runtime.remember(service) { j3.ui.kit.MotionEnv(service.motion, allowed) }
}


/** For dev runs: where the conversation of each thread that is on screen stands, as the first row in sight and how far it is scrolled. */
internal object ChatScrollSeen {
  val at = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Int>>()
}

/**
 * Provides [j3.ui.kit.LocalPanelShowing] and [j3.ui.kit.LocalHostViewport] from [host]: whether the Swing panel
 * that holds the content is showing, and the part of it its parents leave in sight ([JComponent.getVisibleRect], in
 * the content's px). They are heard with a hierarchy listener and a hierarchy bounds listener, which go when the host
 * changes or the content leaves. While the host is not known the panel is not showing (fail closed): no live mark
 * moves in a panel that may not be on screen.
 */
@Composable
internal fun ProvideHostShowing(host: androidx.compose.runtime.State<JComponent?>, content: @Composable () -> Unit) {
  val showing = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
  val viewport = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
  val scale = androidx.compose.ui.platform.LocalDensity.current.density
  val component = host.value
  androidx.compose.runtime.DisposableEffect(component, scale) {
    if (component == null) {
      showing.value = false
      viewport.value = null
      onDispose {}
    }
    else {
      fun read() {
        showing.value = component.isShowing
        val seen = component.visibleRect
        viewport.value = androidx.compose.ui.geometry.Rect(seen.x * scale, seen.y * scale, (seen.x + seen.width) * scale, (seen.y + seen.height) * scale)
      }
      val listener = java.awt.event.HierarchyListener { event ->
        if (event.changeFlags and java.awt.event.HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) read()
      }
      val bounds = object : java.awt.event.HierarchyBoundsListener {
        override fun ancestorMoved(e: java.awt.event.HierarchyEvent) = read()
        override fun ancestorResized(e: java.awt.event.HierarchyEvent) = read()
      }
      val size = object : java.awt.event.ComponentAdapter() {
        override fun componentResized(e: java.awt.event.ComponentEvent) = read()
        override fun componentMoved(e: java.awt.event.ComponentEvent) = read()
      }
      component.addHierarchyListener(listener)
      component.addHierarchyBoundsListener(bounds)
      component.addComponentListener(size)
      read()
      onDispose {
        component.removeHierarchyListener(listener)
        component.removeHierarchyBoundsListener(bounds)
        component.removeComponentListener(size)
      }
    }
  }
  androidx.compose.runtime.CompositionLocalProvider(j3.ui.kit.LocalPanelShowing provides showing, j3.ui.kit.LocalHostViewport provides viewport) { content() }
}
