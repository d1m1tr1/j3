package j3.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import com.intellij.ide.IdeTooltipManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationActivationListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.util.PopupUtil
import com.intellij.openapi.wm.IdeFrame
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.awt.AWTEvent
import java.awt.Dialog
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.AWTEventListener
import java.awt.event.WindowEvent
import javax.swing.JComboBox
import javax.swing.JPopupMenu
import javax.swing.MenuSelectionManager
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.ToolTipManager

private val LOG = logger<LeaveApp>()

/** The kinds of window j3 shows. */
enum class PopupKind { FRAME, DIALOG, PLATFORM_POPUP, SWING_MENU, COMBO_LIST, COMPOSE_POPUP, TOOLTIP, OTHER_POPUP }

/** What a window of a kind does when the user goes to another app. */
enum class OnLeave { KEEP, CLOSE }

/** A window as it is seen after j3 was left. */
data class SeenWindow(val kind: PopupKind, val showing: Boolean, val onTop: Boolean)

/**
 * Whether a window event says the user went to another app: one of j3's windows gave up being active and no window
 * of j3 took it. All windows of this process are j3's, so "no window took it" is an empty opposite.
 */
fun leavesApp(id: Int, oppositeIsOurs: Boolean): Boolean = id == WindowEvent.WINDOW_DEACTIVATED && !oppositeIsOurs

/**
 * Menus, selects, hovers and popups close when j3 is left, the palette among them: nothing of j3 floats over another
 * app. Windows and dialogs stay where they are, behind the app in front, as every window does.
 */
fun onLeave(kind: PopupKind): OnLeave = if (kind == PopupKind.FRAME || kind == PopupKind.DIALOG) OnLeave.KEEP else OnLeave.CLOSE

/**
 * Whether a component event [id] asks for a look as at a window that opened ([closesWhenOpened]): a window of j3
 * shown again while j3 is left. A window made earlier, a tooltip's or a menu's, opens only once.
 */
fun looksAtShown(id: Int, isWindow: Boolean, away: Boolean): Boolean = id == java.awt.event.ComponentEvent.COMPONENT_SHOWN && isWindow && away

/** What is wrong once j3 was left: a popup still showing, a window kept on top (even hidden: it comes back so). */
fun stayingAfterLeave(windows: List<SeenWindow>): List<String> = windows.mapNotNull {
  when {
    it.onTop -> "${it.kind} on top"
    it.showing && onLeave(it.kind) == OnLeave.CLOSE -> "${it.kind} showing"
    else -> null
  }
}

/**
 * Whether a window's deactivation with no window of j3 taking it was the user going to another app: only when no
 * window of j3 is active a moment later. A popup or window that was opening may take the focus in between.
 */
fun leaveConfirmed(activeWindowNow: Boolean): Boolean = !activeWindowNow

/**
 * Whether a window of [kind] that opened a moment ago closes at once: j3 was left before it opened, so no new leave
 * comes for it.
 */
fun closesWhenOpened(kind: PopupKind, away: Boolean, activeWindowNow: Boolean): Boolean =
  away && !activeWindowNow && onLeave(kind) == OnLeave.CLOSE

/**
 * The times j3 was left and came back. [left] says the generation of a leave, or null when j3 is already left (the
 * window's event and the platform's word on one switch close things once); [back] ends it; a sweep belongs to its
 * leave and runs only while that leave lasts ([sweepNow]).
 */
class LeaveState {
  private var generation = 0
  private var isAway = false

  /** Whether j3 is left now. */
  val away: Boolean get() = isAway

  fun left(): Int? {
    if (isAway) return null
    isAway = true
    return ++generation
  }

  fun back() {
    if (!isAway) return
    isAway = false
    generation++
  }

  fun sweepNow(of: Int): Boolean = isAway && generation == of
}

/**
 * Closes j3's popups when the user goes to another app, and keeps every window of j3 off "always on top". Started once
 * at app start. Compose popups close themselves on [left] through [CloseWhenAppLeft].
 */
@Service(Service.Level.APP)
class LeaveApp : Disposable {
  private val _left = MutableSharedFlow<Unit>(extraBufferCapacity = 8)

  /** Says each time j3 was left. */
  val left: SharedFlow<Unit> = _left

  /** How many times j3 was left since it started, and what the last sweep closed. For dev commands. */
  @Volatile
  var leaves = 0
    private set

  /** Whether j3 is left now, and the generation of each leave. On the UI thread. */
  private val state = LeaveState()

  private val listener = AWTEventListener { event ->
    if (event is WindowEvent) windowEvent(event)
    // A window made earlier, shown again: a tooltip's or a menu's. Opened only once, it is looked at the same way.
    else if (event is java.awt.event.ComponentEvent && looksAtShown(event.id, event.component is Window, state.away)) {
      val window = event.component as Window
      Timer(CONFIRM_MS) { closeIfLeft(window) }.apply { isRepeats = false }.start()
    }
  }

  /** What a window event does: a window that opens is taken off "on top"; going to another app closes the popups. On the UI thread. */
  fun windowEvent(event: WindowEvent) {
    when {
      event.id == WindowEvent.WINDOW_OPENED -> {
        offTop(event.window)
        // j3 was left before this window opened: no leave comes for it. Looked at a moment later, once what it
        // shows is in it and its kind can be told.
        val window = event.window
        if (state.away) Timer(CONFIRM_MS) { closeIfLeft(window) }.apply { isRepeats = false }.start()
      }
      event.id == WindowEvent.WINDOW_ACTIVATED -> state.back()
      // Confirmed a moment later: a window of j3 that was opening may have taken the focus.
      leavesApp(event.id, event.oppositeWindow != null) -> Timer(CONFIRM_MS) {
        if (leaveConfirmed(KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow != null)) leave()
      }.apply { isRepeats = false }.start()
    }
  }

  init {
    Toolkit.getDefaultToolkit().addAWTEventListener(listener, AWTEvent.WINDOW_EVENT_MASK or AWTEvent.COMPONENT_EVENT_MASK)
    // The platform's own word that the app is no longer active, for a switch whose window events went elsewhere.
    ApplicationManager.getApplication().messageBus.connect(this).subscribe(ApplicationActivationListener.TOPIC, object : ApplicationActivationListener {
      override fun applicationActivated(ideFrame: IdeFrame) = state.back()

      override fun applicationDeactivated(ideFrame: IdeFrame) = leave()
    })
    // Windows made before this service started.
    for (window in Window.getWindows()) offTop(window)
  }

  override fun dispose() {
    Toolkit.getDefaultToolkit().removeAWTEventListener(listener)
  }

  /** Closes everything that [onLeave] says closes. On the UI thread. */
  fun leave() {
    val generation = state.left() ?: return
    leaves++
    _left.tryEmit(Unit)
    MenuSelectionManager.defaultManager().clearSelectedPath()
    var popups = 0
    var combos = 0
    for (window in Window.getWindows().filter { it.isShowing }) {
      for (popup in JBPopupFactory.getInstance().getChildPopups(window)) if (popup.isVisible) { popup.cancel(); popups++ }
      for (combo in UIUtil.uiTraverser(window).filter(JComboBox::class.java)) if (combo.isPopupVisible) { combo.hidePopup(); combos++ }
    }
    LOG.info("j3 leave: closed $popups popups and $combos lists")
    try {
      IdeTooltipManager.getInstance().hideCurrentNow(false)
    }
    catch (e: Exception) {
      LOG.debug(e)
    }
    // Turning the shared tooltips off and on again hides the one shown.
    ToolTipManager.sharedInstance().let { it.isEnabled = false; it.isEnabled = true }
    // Compose closes its popups on its next frame; what is still up after that is hidden here.
    Timer(SWEEP_MS) { if (state.sweepNow(generation)) sweep() }.apply { isRepeats = false }.start()
  }

  /** Closes [window] when it is a popup and j3 is still left with no window of it active ([closesWhenOpened]). On the UI thread. */
  private fun closeIfLeft(window: Window) {
    if (!window.isShowing) return
    val active = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow != null
    if (!closesWhenOpened(kindOf(window), state.away, active)) return
    popupOf(window)?.cancel()
    if (window.isShowing) window.isVisible = false
    LOG.info("j3 leave: closed a ${kindOf(window)} that opened while j3 was left")
  }

  /** Whether j3 is left now. On the UI thread. */
  val isLeft: Boolean get() = state.away

  /** j3 is in front again, as the platform says when the user comes back. For a dev command that acts as the user in j3. On the UI thread. */
  fun cameBack() = state.back()

  /** Hides what no closer above reached; returns how many it hid. */
  fun sweep(): Int {
    var hidden = 0
    for (window in Window.getWindows()) {
      offTop(window)
      if (!window.isShowing) continue
      val kind = kindOf(window)
      if (onLeave(kind) != OnLeave.CLOSE) continue
      val popup = popupOf(window)
      popup?.cancel()
      // A popup that was let go of while its window stayed up: the window goes too.
      if (window.isShowing) window.isVisible = false
      hidden++
    }
    if (hidden > 0) LOG.info("j3 leave: hid $hidden windows the closers did not reach")
    return hidden
  }

  /** Every window of the process as it is now. */
  fun seen(): List<SeenWindow> = Window.getWindows().map { SeenWindow(kindOf(it), it.isShowing, it.isAlwaysOnTop) }

  companion object {
    private const val SWEEP_MS = 400
    private const val CONFIRM_MS = 150

    fun getInstance(): LeaveApp = ApplicationManager.getApplication().getService(LeaveApp::class.java)

    private fun offTop(window: Window?) {
      if (window != null && window.isAlwaysOnTop) {
        LOG.info("j3 leave: a ${kindOf(window)} window was on top; it is not any more")
        window.isAlwaysOnTop = false
      }
    }

    /** The platform's popup that [window] shows, if it shows one. */
    private fun popupOf(window: Window): JBPopup? = PopupUtil.getPopupFor(window)
      ?: (window as? javax.swing.RootPaneContainer)?.rootPane?.let { root ->
        UIUtil.uiTraverser(root).filter(javax.swing.JComponent::class.java).firstNotNullOfOrNull { it.getClientProperty(JBPopup.KEY) as? JBPopup }
      }

    /** Which kind of window this is. */
    fun kindOf(window: Window): PopupKind {
      if (window is Frame) return PopupKind.FRAME
      val root = (window as? javax.swing.RootPaneContainer)?.rootPane
      if (window is Dialog && root != null && DialogWrapper.findInstance(root.contentPane) != null) return PopupKind.DIALOG
      val content = root?.contentPane
      if (content != null) {
        if (UIUtil.uiTraverser(content).filter(JPopupMenu::class.java).first()?.let { menu -> menu.invoker is JComboBox<*> || SwingUtilities.getAncestorOfClass(JComboBox::class.java, menu) != null } == true) return PopupKind.COMBO_LIST
        if (UIUtil.uiTraverser(content).filter(JPopupMenu::class.java).isNotEmpty) return PopupKind.SWING_MENU
        if (popupOf(window) != null) return PopupKind.PLATFORM_POPUP
        if (UIUtil.uiTraverser(content).filter(javax.swing.JToolTip::class.java).isNotEmpty) return PopupKind.TOOLTIP
      }
      if (window.javaClass.name.contains("compose", ignoreCase = true) || content?.let { UIUtil.uiTraverser(it).any { c -> c.javaClass.name.contains("skiko", true) || c.javaClass.name.contains("compose", true) } } == true) return PopupKind.COMPOSE_POPUP
      // A dialog with a frame of its own stays; a window with none is a popup of some other making.
      return if (window is Dialog && !window.isUndecorated) PopupKind.DIALOG else PopupKind.OTHER_POPUP
    }
  }
}

/** Closes the Compose popup it is placed in when the user goes to another app. */
@Composable
fun CloseWhenAppLeft(onClose: () -> Unit) {
  val close = rememberUpdatedState(onClose)
  LaunchedEffect(Unit) {
    // Opened while j3 is left: no leave comes for it, so it closes at once.
    if (LeaveApp.getInstance().isLeft) close.value()
    LeaveApp.getInstance().left.collect { close.value() }
  }
}

/** Starts [LeaveApp] with the app, before any window shows. */
internal class LeaveAppStarter : com.intellij.ide.ApplicationInitializedListener {
  override suspend fun execute() {
    LeaveApp.getInstance()
  }
}
