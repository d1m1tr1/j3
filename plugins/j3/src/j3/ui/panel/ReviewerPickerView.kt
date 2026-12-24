package j3.ui.panel

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import j3.review.OpeningKey
import j3.review.PickerRow
import j3.review.ReviewerChoices
import j3.review.reviewerWord
import j3.ui.kit.AgentBadge
import j3.ui.kit.BadgeSize
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput

/** How wide the picker is (board `ThreadReviewer`, R1 and R2). */
internal const val PICKER_WIDTH = 300

/** How much of its colour the badge of an agent keeps that cannot be picked. */
private const val DIM_BADGE = 0.55f

/**
 * The list a reviewer is picked from: [choices], with `More agents…` at the end. The keys go over the rows that can be picked, Enter and Space
 * pick, and the key that opened it ([opened]) does not. [onHeight] is told how high it is.
 */
@Composable
internal fun ReviewerPickerView(choices: ReviewerChoices, opened: OpeningKey, keysSeen: Boolean, onPick: (PickerRow) -> Unit, onMore: () -> Unit, onHeight: (Int) -> Unit = {}) {
  val colors = Kit.colors
  val shape = RoundedCornerShape(KitRadius.dp.popup)
  // The rows, and after them `More agents…`.
  val more = choices.rows.size
  val picks = choices.rows.indices.filter { choices.rows[it].enabled } + listOfNotNull(more.takeIf { choices.more })
  var at by remember { mutableIntStateOf(choices.rows.indexOfFirst { it.chosen && it.enabled }.takeIf { it >= 0 } ?: picks.firstOrNull() ?: -1) }
  if (at !in picks) at = picks.firstOrNull() ?: -1
  var byKeys by remember { mutableStateOf(keysSeen) }
  var may by remember { mutableStateOf(false) }
  val pick by rememberUpdatedState(onPick)
  val leads by rememberUpdatedState(onMore)
  fun run(index: Int) {
    if (index == more) leads() else choices.rows.getOrNull(index)?.takeIf { it.enabled }?.let(pick)
  }
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { focus.requestFocus() }
  Column(
    Modifier.wrapContentHeight(Alignment.Top, unbounded = true).width(PICKER_WIDTH.dp).onSizeChanged { onHeight(it.height) }
      .background(colors.surfaceIsland, shape).border(KitSpace.stroke, colors.border, shape)
      .onPreviewKeyEvent { event ->
        val down = event.type == KeyEventType.KeyDown
        fun go(to: Int?) = true.also { if (down && to != null) { at = to; byKeys = true } }
        val place = picks.indexOf(at)
        when (event.key) {
          Key.DirectionDown -> go(picks.getOrNull((place + 1) % picks.size.coerceAtLeast(1)))
          Key.DirectionUp -> go(picks.getOrNull((place - 1 + picks.size) % picks.size.coerceAtLeast(1)))
          Key.MoveHome -> go(picks.firstOrNull())
          Key.MoveEnd -> go(picks.lastOrNull())
          Key.Enter, Key.NumPadEnter, Key.Spacebar -> {
            if (down) may = opened.down()
            else if (event.type == KeyEventType.KeyUp) {
              val counts = opened.up() && may
              may = false
              if (counts) run(at)
            }
            true
          }
          else -> false
        }
      }
      .focusRequester(focus).focusable()
      // The rows are no stops of their own: the list says which one the keys are on.
      .semantics {
        contentDescription = choices.title + ". " + choices.hint
        (if (at == more) j3.agents.MORE_AGENTS else choices.rows.getOrNull(at)?.let(::spoken))?.let { stateDescription = it }
      }
      .padding(S.s1),
  ) {
    Column(Modifier.padding(horizontal = S.s2, vertical = S.s1), verticalArrangement = Arrangement.spacedBy(S.s0_5)) {
      BasicText(choices.title, style = (if (choices.asks) Kit.type.bodyStrong else Kit.type.secondary).copy(color = if (choices.asks) colors.ink else colors.inkMuted))
      BasicText(choices.hint, style = Kit.type.secondary.copy(color = colors.inkMuted))
    }
    choices.rows.forEachIndexed { index, row -> ReviewerRow(row, ring = byKeys && at == index, onOver = { if (row.enabled) at = index }) { byKeys = false; run(index) } }
    if (choices.more) {
      Box(Modifier.fillMaxWidth().padding(vertical = S.s1).height(KitSpace.stroke).background(colors.border))
      Line(ring = byKeys && at == more, chosen = false, picks = true, said = listOfNotNull(j3.agents.MORE_AGENTS, choices.moreHint).joinToString(". "), onOver = { at = more }, onPick = { run(more) }) {
        Box(Modifier.size(S.s4))
        BasicText(j3.agents.MORE_AGENTS, Modifier.weight(1f), style = Kit.type.body.copy(color = colors.ink), maxLines = 1)
        choices.moreHint?.let { BasicText(it, style = Kit.type.secondary.copy(color = colors.inkMuted), maxLines = 1, softWrap = false) }
      }
    }
  }
}

/** What a screen reader says of [row]. */
private fun spoken(row: PickerRow): String = listOfNotNull(if (row.chosen) reviewerWord("pick.chosen", row.name) else row.name, row.note).joinToString(". ")

@Composable
private fun ReviewerRow(row: PickerRow, ring: Boolean, onOver: () -> Unit, onPick: () -> Unit) {
  val colors = Kit.colors
  Line(ring, row.chosen, row.enabled, spoken(row), onOver, onPick) {
    Box(Modifier.size(S.s4), contentAlignment = Alignment.Center) { if (row.chosen) j3.ui.Tick(if (row.enabled) colors.ink else colors.inkMuted) }
    row.id?.let { AgentBadge(it, row.name, if (row.enabled) Modifier else Modifier.alpha(DIM_BADGE), size = BadgeSize.Inline) }
    Column(Modifier.weight(1f)) {
      BasicText(row.name, style = Kit.type.body.copy(color = if (row.enabled) colors.ink else colors.inkMuted), maxLines = 1, overflow = TextOverflow.Ellipsis)
      row.note?.let { BasicText(it, style = Kit.type.secondary.copy(color = colors.inkMuted)) }
    }
  }
}

/** One line of the picker, high enough for a name, higher with a note under it. */
@Composable
private fun Line(ring: Boolean, chosen: Boolean, picks: Boolean, said: String, onOver: () -> Unit, onPick: () -> Unit, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
  val colors = Kit.colors
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val source = remember { MutableInteractionSource() }
  val over by source.collectIsHoveredAsState()
  val isOver by rememberUpdatedState(onOver)
  val press by rememberUpdatedState(onPick)
  LaunchedEffect(over) { if (over) isOver() }
  Row(
    Modifier.fillMaxWidth().clip(shape).background(if (chosen && picks) colors.selection else if ((over || ring) && picks) colors.surfaceControl else Color.Transparent)
      .then(if (ring) Modifier.border(S.s0_5, colors.focusRing, shape) else Modifier)
      .hoverable(source).pointerInput(picks) { if (picks) detectTapGestures { press() } }
      .semantics(mergeDescendants = true) {
        contentDescription = said
        role = Role.Button
        selected = chosen
        if (picks) onClick { press(); true } else disabled()
      }
      .heightIn(min = S.s6).padding(horizontal = S.s2, vertical = KitSpace.s0_5.dp),
    horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.Top, content = content,
  )
}
