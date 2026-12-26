package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.util.ui.JBUI
import j3.sessions.switchWord
import j3.ui.kit.AgentBadge
import j3.ui.kit.BadgeSize
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.KitRing
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.RING_STEP
import j3.ui.kit.RingKind
import j3.ui.kit.STEP_ROW_H
import j3.ui.kit.isRowPress
import j3.ui.kit.rememberRowShown
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent
import javax.swing.Action
import javax.swing.JComponent

/** The measures of the question (board `SwitchAgent`, S2 and S6). */
internal object SwitchDialogSize {
  const val width = 440
  const val narrow = 320
  const val names = 64

  /** A window that is not wider than this gets the [narrow] question. */
  const val narrowWindow = 520
}

/** The question before a change of agent. */
@Composable
internal fun SwitchQuestionView(question: SwitchQuestion, pressed: Boolean, narrow: Boolean = false, held: () -> Boolean = { false }, maxHeight: Int = Int.MAX_VALUE, onCancel: () -> Unit, onSwitch: (SwitchQuestion) -> Unit) =
  AgentQuestionView(question.agentId, question.agentName, question.title, switchWord("ask.cancel"), switchWord("ask.switch"), pressed, narrow, held, maxHeight, onCancel, { onSwitch(question) }) {
    question.stops?.let { stops ->
      QuestionRow(switchWord("ask.stops"), narrow, Kit.colors.warning, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { StopsWords(stops, narrow) }
    }
    question.keeps?.let { keeps ->
      QuestionRow(switchWord("ask.keeps"), narrow, Kit.colors.warning) { KeepsWords(keeps, question.keepsCommand, narrow) }
    }
    QuestionRow(switchWord("ask.sent"), narrow) { Said(question.sent) }
    QuestionRow(switchWord("ask.notTold"), narrow) { Said(question.notTold) }
    question.mode?.let { QuestionRow(switchWord("ask.mode"), narrow) { Said(it) } }
  }

/** The question before a thread goes on in the terminal program of the agent [agentName] (board `ContinueInTerminal`, C1). */
@Composable
internal fun VisitQuestionView(agentId: String, agentName: String, narrow: Boolean = false, maxHeight: Int = Int.MAX_VALUE, onCancel: () -> Unit, onOpen: () -> Unit) =
  AgentQuestionView(agentId, agentName, visitWord("ask.title", agentName), visitWord("ask.cancel"), visitWord("ask.open"), false, narrow, { false }, maxHeight, onCancel, onOpen) {
    QuestionRow(visitWord("ask.here"), narrow) { Said(visitWord("ask.here.text")) }
    QuestionRow(visitWord("ask.there"), narrow) { Said(visitWord("ask.there.text", agentName)) }
  }

/**
 * A question about the agent [agentName] with its [title] and [rows], a button that cancels and one that goes on. Cancel has the focus. Enter presses the button that has it, on its way up, and
 * Esc cancels. While [held] says that the key of the pick is still down, that key does nothing until it was let go.
 */
@Composable
private fun AgentQuestionView(
  agentId: String, agentName: String, title: String, cancelWord: String, goWord: String, pressed: Boolean, narrow: Boolean, held: () -> Boolean, maxHeight: Int,
  onCancel: () -> Unit, onGo: () -> Unit, rows: @Composable () -> Unit,
) = QuestionView(title, cancelWord, goWord, pressed, narrow, held, maxHeight, { AgentBadge(agentId, agentName, size = BadgeSize.Inline) }, onCancel, onGo, rows)

/** The same question about something else than an agent, with a [badge] before its title or none. */
@Composable
internal fun QuestionView(
  title: String, cancelWord: String, goWord: String, pressed: Boolean = false, narrow: Boolean = false, held: () -> Boolean = { false }, maxHeight: Int = Int.MAX_VALUE,
  badge: (@Composable () -> Unit)? = null, onCancel: () -> Unit, onGo: () -> Unit, rows: @Composable () -> Unit,
) {
  val cancel = remember { FocusRequester() }
  val switch = remember { FocusRequester() }
  val onIt = rememberRowShown()
  var armed by remember { mutableStateOf(!held()) }
  // The key that went down here, once: a repeat of it is no second press.
  var down by remember { mutableStateOf<Key?>(null) }
  val onCancelIt = rememberRowShown()
  // Again when the window gets the focus after it was drawn: a question with no focus would not hear its keys.
  val active = LocalWindowInfo.current.isWindowFocused
  LaunchedEffect(active) { if (!onIt.focused && !onCancelIt.focused) runCatching { cancel.requestFocus() } }
  fun keys(event: androidx.compose.ui.input.key.KeyEvent): Boolean {
    val key = event.key
    if (key == Key.Escape) {
      if (event.type == KeyEventType.KeyDown) onCancel()
      return true
    }
    if (key == Key.Tab || key == Key.DirectionLeft || key == Key.DirectionRight) {
      if (event.type == KeyEventType.KeyDown) runCatching { (if (onIt.focused) cancel else switch).requestFocus() }
      return true
    }
    if (!isRowPress(key)) return false
    // The release of that key comes here after [held] heard of it, and finds nothing that went down here.
    if (!armed && !held()) armed = true
    if (event.type == KeyEventType.KeyDown) {
      if (armed && down == null) down = key
    }
    else if (event.type == KeyEventType.KeyUp) {
      if (armed && down == key) { if (onIt.focused) onGo() else onCancel() }
      down = null
    }
    return true
  }
  Column(Modifier.fillMaxWidth().heightIn(max = if (maxHeight == Int.MAX_VALUE) Dp.Infinity else maxHeight.dp).background(Kit.colors.surfaceIsland).onPreviewKeyEvent(::keys)) {
    val side = if (narrow) S.s4 else S.s6
    Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(start = side, end = side, top = side, bottom = S.s4), verticalArrangement = Arrangement.spacedBy(S.s3)) {
      Row(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
        badge?.invoke()
        BasicText(title, Modifier.semantics { heading() }, style = Kit.type.title.copy(color = Kit.colors.ink))
      }
      rows()
    }
    Box(Modifier.fillMaxWidth().height(KitSpace.stroke).background(Kit.colors.border))
    Row(Modifier.fillMaxWidth().padding(horizontal = side, vertical = S.s3), horizontalArrangement = Arrangement.spacedBy(S.s2, Alignment.End)) {
      KitButton(cancelWord, onCancel, Modifier.focusRequester(cancel), state = onCancelIt)
      KitButton(goWord, { if (!pressed) onGo() }, Modifier.focusRequester(switch), state = onIt)
    }
  }
}

/** One row of the question: its [name], and beside it, or under it when [narrow], what it says. */
@Composable
internal fun QuestionRow(name: String, narrow: Boolean, ink: Color = Kit.colors.inkMuted, modifier: Modifier = Modifier, words: @Composable () -> Unit) {
  val label: @Composable (Modifier) -> Unit = { BasicText(name, it, style = Kit.type.body.copy(color = ink)) }
  if (narrow) Column(modifier.fillMaxWidth()) {
    label(Modifier)
    words()
  }
  else Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s3)) {
    label(Modifier.width(SwitchDialogSize.names.dp))
    Box(Modifier.weight(1f)) { words() }
  }
}

@Composable
private fun Said(text: String) = BasicText(text, style = Kit.type.body.copy(color = Kit.colors.ink))

/** What stops: a line for each kind of work with its ring, or one sentence. The rings stand still: the question asks, and shows no work. */
@Composable
private fun StopsWords(stops: SwitchStops, narrow: Boolean) {
  if (narrow || stops.ended != null) return Said(stops.sentence)
  Column(Modifier.fillMaxWidth()) {
    if (stops.reply) StopLine(RingKind.Live, AnnotatedString(switchWord("stops.reply")))
    if (stops.subagents > 0) StopLine(RingKind.Dashed, AnnotatedString(switchWord("stops.subagents", stops.subagents)))
    val only = stops.commands.singleOrNull()
    if (only != null) StopLine(RingKind.Live, buildAnnotatedString {
      append(switchWord("stops.command"))
      append(" ")
      withStyle(commandStyle()) { append(only) }
    })
    else if (stops.commands.isNotEmpty()) StopLine(RingKind.Live, AnnotatedString(switchWord("stops.commands", stops.commands.size)))
  }
}

/** What j3 cannot stop, drawn as what stops is. The [words] are whole: that j3 cannot stop it stands at their end. */
@Composable
private fun KeepsWords(words: String, command: String?, narrow: Boolean) {
  val at = command?.let { words.indexOf(it) } ?: -1
  val text = if (at < 0) AnnotatedString(words) else buildAnnotatedString {
    append(words.take(at))
    withStyle(commandStyle()) { append(command) }
    append(words.drop(at + command!!.length))
  }
  if (narrow) BasicText(text, style = Kit.type.body.copy(color = Kit.colors.ink)) else StopLine(RingKind.Live, text, lines = Int.MAX_VALUE)
}

@Composable
private fun commandStyle() = SpanStyle(fontFamily = Kit.type.code.fontFamily, fontSize = Kit.type.code.fontSize)

@Composable
private fun StopLine(ring: RingKind, words: AnnotatedString, lines: Int = 1) {
  Row(Modifier.fillMaxWidth().heightIn(min = STEP_ROW_H.dp), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = if (lines == 1) Alignment.CenterVertically else Alignment.Top) {
    KitRing(ring, Kit.colors.inkMuted, RING_STEP, if (lines == 1) Modifier else Modifier.padding(top = S.s1))
    BasicText(words, style = Kit.type.body.copy(color = Kit.colors.ink), maxLines = lines, overflow = TextOverflow.Ellipsis)
  }
}

/** Follows whether the key [code], which was down when the user picked, is down still: it can be let go before the question has a window. */
internal class PickKey private constructor(private val code: Int) : AutoCloseable, KeyEventDispatcher {
  @Volatile var held: Boolean = true
    private set

  init {
    KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(this)
  }

  override fun dispatchKeyEvent(e: KeyEvent): Boolean {
    if (e.id == KeyEvent.KEY_RELEASED && e.keyCode == code) held = false
    return false
  }

  override fun close() = KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(this)

  companion object {
    /** The key whose press is being handled now; null for a pick with the pointer, and for one that acts when its key is let go. On the UI thread. */
    fun now(): PickKey? = (java.awt.EventQueue.getCurrentEvent() as? KeyEvent)?.takeIf { it.id == KeyEvent.KEY_PRESSED }?.let { PickKey(it.keyCode) }
  }
}

/** The window of the question. It is modal: no message can go to the old agent while it asks. */
internal class SwitchDialog(project: Project?, private val asking: SwitchAsking, private val key: PickKey?, private val narrow: Boolean, modal: Boolean = true) :
  AgentQuestionDialog(project, switchWord("ask.window"), narrow, modal) {
  init { init() }

  @Composable
  override fun Question(maxHeight: Int) {
    LaunchedEffect(asking) {
      asking.over.await()
      close(OK_EXIT_CODE)
    }
    val question by asking.question.collectAsState()
    val pressed by asking.pressed.collectAsState()
    question?.let { SwitchQuestionView(it, pressed, narrow, { key?.held == true }, maxHeight = maxHeight, onCancel = asking::cancel, onSwitch = asking::press) }
  }

  override fun doCancelAction() = asking.cancel()
}

/** The window of the question before a thread goes on in the terminal: [showAndGet] says whether it does. */
internal class VisitDialog(project: Project?, private val agentId: String, private val agentName: String, private val narrow: Boolean, modal: Boolean = true) :
  AgentQuestionDialog(project, visitWord("ask.window"), narrow, modal) {
  init { init() }

  @Composable
  override fun Question(maxHeight: Int) = VisitQuestionView(agentId, agentName, narrow, maxHeight, onCancel = ::doCancelAction) { close(OK_EXIT_CODE) }
}

/** A window that is as high as its question. */
internal abstract class AgentQuestionDialog(project: Project?, words: String, private val narrow: Boolean, modal: Boolean) :
  DialogWrapper(project, true, if (modal) IdeModalityType.IDE else IdeModalityType.MODELESS) {
  private var panel: JComponent? = null

  init {
    title = words
    isResizable = false
  }

  @Composable
  protected abstract fun Question(maxHeight: Int)

  override fun createCenterPanel(): JComponent = j3.ui.j3ComposePanel {
    Box(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).onSizeChanged { fit(it.height) }) { Question(mostHigh()) }
  }.also {
    panel = it
    it.preferredSize = JBUI.size(if (narrow) SwitchDialogSize.narrow else SwitchDialogSize.width, FIRST_HEIGHT)
  }

  /** The most that the question can be high: the screen, without its bars and the title of the window. */
  private fun mostHigh(): Int = panel?.graphicsConfiguration?.let {
    com.intellij.ui.scale.JBUIScale.scale(1f).let { one -> (com.intellij.ui.ScreenUtil.getScreenRectangle(it).height / one).toInt() - TITLE_ROOM }
  } ?: Int.MAX_VALUE

  /**
   * The window is as high as the question, also when a row comes or goes. [px] is in the pixels of the surface. The size
   * is given to the window itself: a pack of a window that is on screen leaves it as it is.
   */
  private fun fit(px: Int) {
    val now = panel ?: return
    val height = kotlin.math.ceil(px / com.intellij.ui.scale.JBUIScale.sysScale(now)).toInt()
    if (height <= 0) return
    javax.swing.SwingUtilities.invokeLater {
      if (isDisposed || now.height == height) return@invokeLater
      now.preferredSize = java.awt.Dimension(now.preferredSize.width, height)
      val window = window ?: return@invokeLater
      val high = window.height + height - now.height
      // A window that grows does not leave the screen with its buttons.
      val screen = com.intellij.ui.ScreenUtil.getScreenRectangle(window)
      window.setBounds(window.x, window.y.coerceAtMost(screen.y + screen.height - high).coerceAtLeast(screen.y), window.width, high)
      window.validate()
    }
  }

  override fun createContentPaneBorder(): javax.swing.border.Border = JBUI.Borders.empty()
  override fun createActions(): Array<Action> = emptyArray()
  override fun createSouthPanel(): JComponent? = null
  override fun getPreferredFocusedComponent(): JComponent? = panel

  private companion object {
    const val FIRST_HEIGHT = 250
    const val TITLE_ROOM = 80
  }
}

/** How a thread's view asks the user before a change of agent: [ask] returns when the question is over. */
class SwitchAsker internal constructor(internal val ask: suspend (asking: SwitchAsking, key: PickKey?) -> Unit)

/** Asks [asking] in a window of [project]; returns when the question is over. [key] is the key that made the pick, if one did. */
internal suspend fun askSwitch(project: Project?, asking: SwitchAsking, key: PickKey?): Unit = withContext(Dispatchers.EDT) {
  val window = com.intellij.openapi.wm.WindowManager.getInstance().getFrame(project)
  SwitchDialog(project, asking, key, narrow = window != null && window.width <= JBUI.scale(SwitchDialogSize.narrowWindow)).show()
  // Closed by the platform (the project closes): nobody answered.
  asking.gone()
}
