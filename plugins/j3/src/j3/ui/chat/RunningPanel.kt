package j3.ui.chat

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import j3.ui.kit.DotState
import j3.ui.kit.FoldChevron
import j3.ui.kit.IconButton
import j3.ui.kit.IconButtonSize
import j3.ui.kit.JUMP_ICON
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitRing
import j3.ui.kit.KitSpace
import j3.ui.kit.LocalPanelShowing
import j3.ui.kit.PANEL_ICON
import j3.ui.kit.RingKind
import j3.ui.kit.StatusDot
import j3.ui.kit.TRIGGER_CHEVRON
import j3.ui.kit.kitFocusRing
import j3.ui.kit.kitRowBehaviour
import j3.ui.kit.liveSince
import j3.ui.kit.rememberRowShown
import j3.ui.kit.rowStopGlyph
import j3.ui.kit.shown
import kotlinx.coroutines.delay

private val panelWords by lazy { java.util.ResourceBundle.getBundle("messages.J3Chat") }

/** What the buttons of Running now do: show the call of a command in the chat, open Details, stop the turn, stop live entries by their keys (#79). */
internal class RunningActions(
  val show: (String) -> Unit = {}, val details: () -> Unit = {}, val stopTurn: () -> Unit = {}, val stopBackground: (List<String>) -> Unit = {},
)

/** The most lines of commands that the block shows; more scroll inside it. */
private const val COMMAND_LINES = 3

/**
 * Says something to a screen reader without a node of its own. The Compose of the desktop has no live region in its
 * accessibility bridge, so the platform's announcer says it. Nothing is said in unit tests.
 */
internal val LocalAnnounce: ProvidableCompositionLocal<(String) -> Unit> = staticCompositionLocalOf {
  { text ->
    if (com.intellij.openapi.application.ApplicationManager.getApplication()?.isUnitTestMode == false) {
      com.intellij.util.ui.accessibility.AccessibleAnnouncerUtil.announce(null, text, false)
    }
  }
}

/** The keys of the calls that Running now shows: the commands of the turn, and the calls that started the commands in the background. */
internal fun shownInRunningNow(foreground: List<ForegroundProcess>, live: List<j3.sessions.LiveEntry>): Set<String> = buildSet {
  foreground.forEach { add(it.key) }
  live.filter { it.kind == j3.sessions.LiveKind.COMMAND }.forEach { add(it.toolKey) }
}

/**
 * Running now of the thread of [model]: its lines from [foreground] and from the thread's live work (#79), and what their
 * buttons do. Details opens the Background group of the Details window (#79 Ruling 7). Stop of a command is the composer's:
 * it stops the turn. [show] shows a call in the chat.
 */
@Composable
internal fun RunningNow(model: ChatViewModel, state: ChatState, foreground: List<ForegroundProcess>, showBackground: () -> Unit, show: (String) -> Unit) {
  val queued = state.queued.isNotEmpty()
  val lines = remember(foreground, state.live, state.running, queued) { runningLines(foreground, state.live.live, state.running, queued) }
  RunningPanel(lines, RunningActions(show, showBackground, model::stop) { model.stopBackground(it) })
}

/** What a line draws, for tests. A screen reader has no such word: the line's name says all of it ([lineSaid]), once. */
internal val DrawnWords = SemanticsPropertyKey<String>("DrawnWords")

/** On the buttons of a line at rest, for tests: they are out of sight. */
internal val ButtonsAtRest = SemanticsPropertyKey<Unit>("ButtonsAtRest")

private fun Modifier.drawn(words: String): Modifier = clearAndSetSemantics { this[DrawnWords] = words }

/** The one second clock of the times that are drawn. It runs while a line holds it, and not else. */
private class SecondClock(private val wallMs: () -> Long) {
  var holds by mutableIntStateOf(0)
  var now by mutableLongStateOf(wallMs())

  fun read() {
    now = wallMs()
  }

  /** The time at this moment, for a line that is not timed by the clock now. */
  fun at(): Long = wallMs()
}

/** Where the focus is among the lines: kept outside the snapshot, and read when a line goes. */
private class LineFocus {
  var key: String? = null
}

/**
 * Running now, over the message box (board #74 M6): a heading that folds the block, a line for each command of the turn, then the
 * line of the background work. Nothing is drawn while nothing runs. The heading's dot pulses, and it is all that moves
 * while the block is folded. At most [COMMAND_LINES] commands show; more scroll. [wallMs] is the system's clock,
 * and [open] says whether the block is open at first; pictures and tests give their own.
 */
@Composable
internal fun RunningPanel(lines: List<RunningLine>, act: RunningActions, wallMs: () -> Long = System::currentTimeMillis, open: Boolean = true) {
  Announce(lines)
  // Kept while nothing runs: the next command does not open a block that the user folded.
  var expanded by remember { mutableStateOf(open) }
  if (lines.isEmpty()) return
  val colors = Kit.colors
  val shape = RoundedCornerShape(KitRadius.dp.card)
  val clock = remember { SecondClock(wallMs) }
  val showing = LocalPanelShowing.current?.value != false
  val ticks = clock.holds > 0 && showing
  LaunchedEffect(ticks) {
    while (ticks) {
      clock.read()
      delay(1_000)
    }
  }
  // The line that had the focus has ended, or the block was folded over it: the heading takes the focus.
  val focus = remember { LineFocus() }
  val head = remember { FocusRequester() }
  val lost = focus.key != null && (!expanded || lines.none { it.key == focus.key })
  LaunchedEffect(lost) {
    if (lost) {
      focus.key = null
      head.requestFocus()
    }
  }
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    // Measured at the block's outer width, as the board gives it.
    val narrow = !commandShown(maxWidth.value.toInt())
    Column(
      Modifier.fillMaxWidth().background(colors.surfaceSunken, shape).border(KitSpace.stroke, colors.border, shape).padding(KitSpace.dp.s1),
      verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s0_5),
    ) {
      Heading(lines.sumOf { it.tasks.size }, expanded, head) { expanded = !expanded }
      if (!expanded) return@Column
      val commands = lines.filter { !it.background }
      if (commands.isNotEmpty()) CommandLines(commands) { line -> Line(line, narrow, act, clock, focus) }
      lines.firstOrNull { it.background }?.let { line -> Line(line, narrow, act, clock, focus) }
    }
  }
}

/** Tells a screen reader what began, is being stopped or ended ([runningNews]). It stands over the block, so a fold or a scroll says nothing. */
@Composable
private fun Announce(lines: List<RunningLine>) {
  val announce by rememberUpdatedState(LocalAnnounce.current)
  val before = remember { arrayOf(emptyList<RunningLine>()) }
  LaunchedEffect(lines) {
    val news = runningNews(before[0], lines)
    before[0] = lines
    for (said in news) announce(said)
  }
}

/** The commands of the turn, [COMMAND_LINES] of them in sight and the others under a scroll of their own. */
@Composable
private fun CommandLines(commands: List<RunningLine>, line: @Composable (RunningLine) -> Unit) {
  val scroll = rememberLazyListState()
  val overflow = scroll.canScrollBackward || scroll.canScrollForward
  val most = Kit.size.row1 * COMMAND_LINES + KitSpace.s0_5 * (COMMAND_LINES - 1)
  Box(Modifier.fillMaxWidth()) {
    LazyColumn(
      // The focus ring of a button goes a little past its row, and a list cuts what goes past the list: the list is that much taller, with no more room taken.
      Modifier.fillMaxWidth().layout { measurable, limits ->
        val past = KitSpace.dp.s0_5.roundToPx()
        val list = measurable.measure(limits.copy(maxHeight = most.dp.roundToPx() + 2 * past))
        layout(list.width, list.height - 2 * past) { list.place(0, -past) }
      }.padding(end = if (overflow) KitSpace.dp.s3 else 0.dp).testTag("running-processes"), state = scroll, contentPadding = PaddingValues(vertical = KitSpace.dp.s0_5),
      verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s0_5),
    ) {
      items(commands, key = { it.key }) { line(it) }
    }
    if (overflow) Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterEnd) {
      VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.fillMaxHeight())
    }
  }
}

/** The heading: its chevron, the pulsing dot and `Running now · 4`. The whole row folds the block: a click, Enter or Space. */
@Composable
private fun Heading(count: Int, expanded: Boolean, focus: FocusRequester, onFold: () -> Unit) {
  val colors = Kit.colors
  val state = rememberRowShown()
  val shown = state.shown()
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val title = java.text.MessageFormat.format(panelWords.getString("process.now"), count)
  Row(
    Modifier.fillMaxWidth().height(Kit.size.row1.dp).clip(shape).background(rowGround(shown.over), shape).kitFocusRing(shown.ring, shape)
      .focusRequester(focus)
      .kitRowBehaviour(state, j3.ui.quietRowSaid(title, "", "", expanded), null, onFold)
      .semantics { heading() }
      .padding(horizontal = KitSpace.dp.s2),
    horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically,
  ) {
    FoldChevron(expanded, colors.inkMuted)
    StatusDot(DotState.Working, pulse = true, frozen = shown.over || shown.ring || shown.inside)
    BasicText(title, style = Kit.type.bodyStrong.copy(color = colors.ink), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
  }
}

/** The ground of a row of the block: `surfaceControl` under the pointer. High Contrast has no such ground. */
@Composable
private fun rowGround(over: Boolean): Color = if (over && Kit.colors.hoverOutline == null) Kit.colors.surfaceControl else Color.Transparent

/**
 * A line of the block: its turning mark, its words and what runs, and at its end the time of a single task, or `Stopping…`.
 * Under the pointer, or with the focus on the line or in it, its two buttons stand there: Show in chat and Stop, or Details
 * and Stop. The line is a Tab stop, and Enter on it presses the first button; a click and Space do nothing. It says all of its
 * words, also a command that a [narrow] block does not draw.
 */
@Composable
private fun Line(line: RunningLine, narrow: Boolean, act: RunningActions, clock: SecondClock, focus: LineFocus) {
  val colors = Kit.colors
  val state = rememberRowShown()
  val shown = state.shown()
  val buttons = shown.over || shown.ring || shown.inside
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val first = { if (line.background) act.details() else act.show(line.key) }
  val press by rememberUpdatedState(first)
  val timed = line.since != null && !line.stopping
  val drawn = timed && !buttons
  DisposableEffect(clock, drawn) {
    if (drawn) clock.holds++
    onDispose { if (drawn) clock.holds-- }
  }
  // Read once a second only while it is drawn. With the buttons in its place it is the time at which they, or the focus, came.
  val came = remember(drawn, state.focused, line.oldest, line.since) { clock.at() }
  val time = line.since?.takeIf { timed }?.let { since -> turnTime(((if (drawn && clock.holds > 0) maxOf(clock.now, came) else came) - since).coerceAtLeast(0) / 1000) }
  var armed by remember { mutableStateOf(false) }
  Row(
    Modifier.fillMaxWidth().height(Kit.size.row1.dp).background(rowGround(shown.over), shape).kitFocusRing(shown.ring, shape)
      .onFocusChanged {
        state.focused = it.isFocused
        state.inside = it.hasFocus
        if (!it.isFocused) armed = false
        if (it.hasFocus) focus.key = line.key else if (focus.key == line.key) focus.key = null
      }
      .hoverable(state.source)
      .onKeyEvent { event ->
        // The line's own Enter only: a key of a button inside it is the button's, and Space is nobody's.
        if (!state.focused || event.key != Key.Enter && event.key != Key.NumPadEnter) return@onKeyEvent false
        if (event.type == KeyEventType.KeyDown) armed = true
        else if (armed) {
          armed = false
          press()
        }
        true
      }
      .focusable(interactionSource = state.source)
      .semantics(mergeDescendants = true) { contentDescription = lineSaid(line, time) }
      .padding(start = (TRIGGER_CHEVRON + KitSpace.s2).dp, end = KitSpace.dp.s1),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    KitRing(
      if (line.mark == LineMark.Dashed) RingKind.Dashed else RingKind.Live, colors.inkMuted, Kit.size.icon,
      turning = true, frozen = buttons, liveSinceMs = liveSince(line.began), identity = line.oldest,
    )
    val body = Kit.type.body.copy(color = colors.inkMuted)
    Row(Modifier.weight(1f).padding(start = KitSpace.dp.s2), horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically) {
      BasicText(line.words, Modifier.drawn(line.words), style = body, maxLines = 1, softWrap = false)
      line.what?.takeIf { line.background || !narrow }?.let { what ->
        BasicText("·", Modifier.clearAndSetSemantics {}, style = body, maxLines = 1, softWrap = false)
        BasicText(what, Modifier.weight(1f, fill = false).drawn(what), style = if (line.code) Kit.type.code.copy(color = colors.inkMuted) else body, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
      }
    }
    val end = if (line.stopping) line.stop.text else time
    if (!buttons && end != null) BasicText(
      end, Modifier.padding(start = KitSpace.dp.s2, end = KitSpace.dp.s1).drawn(end),
      style = (if (line.stopping) Kit.type.secondary else Kit.type.secondaryTnum).copy(color = colors.inkMuted), maxLines = 1, softWrap = false,
    )
    LineButtons(line, buttons, shown.over, first, act)
  }
}

/**
 * The two buttons of a line, each with its tooltip under the pointer and with the keyboard on it. While the line is at rest
 * they are not [inSight] and take no room, but they are there: Shift+Tab goes to them from the line below, and then they show.
 */
@Composable
private fun LineButtons(line: RunningLine, inSight: Boolean, over: Boolean, first: () -> Unit, act: RunningActions) {
  val place = if (inSight) Modifier.padding(start = KitSpace.dp.s2)
  else Modifier.semantics { this[ButtonsAtRest] = Unit }.graphicsLayer { alpha = 0f }.layout { measurable, limits ->
    val buttons = measurable.measure(limits.copy(minWidth = 0, maxWidth = Constraints.Infinity))
    layout(0, buttons.height) { buttons.place(-buttons.width, 0) }
  }
  Row(place, horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s0_5), verticalAlignment = Alignment.CenterVertically) {
    val name = firstButton(line)
    IconButton(if (line.background) PANEL_ICON else JUMP_ICON, name, first, size = IconButtonSize.Row, said = buttonName(name, line), onHoverGround = over, tipOnFocus = true)
    val stop = panelWords.getString("process.stop")
    IconButton(
      rowStopGlyph, line.stop.tip ?: line.stop.text, { if (line.background) act.stopBackground(line.tasks.map { it.key }) else act.stopTurn() },
      size = IconButtonSize.Row, enabled = line.stop.enabled, said = buttonName(stop, line), focusableWhenDisabled = true, danger = true, onHoverGround = over,
    )
  }
}
