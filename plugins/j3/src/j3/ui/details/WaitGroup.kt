package j3.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import j3.talk.waitWord
import j3.ui.chat.LineIcon
import j3.ui.kit.IconButton
import j3.ui.kit.IconButtonSize
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitRing
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.RingKind
import j3.ui.kit.kitFocusRing
import j3.ui.kit.kitRowBehaviour
import j3.ui.kit.rememberRowShown
import j3.ui.kit.shown
import kotlinx.coroutines.delay

private val GLOBE_ICON = listOf("M8 2a6 6 0 1 0 0 12A6 6 0 0 0 8 2Z", "M2 8h12", "M8 2c2 1.7 2.8 3.7 2.8 6S10 12.300 8 14C6 12.300 5.200 10.300 5.200 8S6 3.700 8 2Z")
private val OPEN_ICON = listOf("M9.5 3H13v3.500", "M13 3L7.500 8.500", "M11.500 9v3a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V5.500a1 1 0 0 1 1-1h3")
private val STOP_ICON = listOf("M4 4l8 8M12 4l-8 8")

/** `Waiting · 1` in Details › Now (#92; board FluentTools, F3): a row for each thing on GitHub that the thread waits for. Nothing for none. */
@Composable
internal fun WaitGroup(rows: List<WaitRow>, actions: DetailsActions) {
  if (rows.isEmpty()) return
  var folded by rememberSaveable { mutableStateOf(false) }
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(S.s0_5)) {
    LiveGroupHead(waitWord("now.group"), rows.size.toString(), folded, { folded = !folded })
    if (!folded) for (row in rows) androidx.compose.runtime.key(row.id) { WaitItemRow(row, actions) }
  }
}

/** One wait: the ring, what it is, and for how long. Under the pointer or with the focus in it: Open on GitHub and Stop waiting. A press opens it, too. */
@Composable
private fun WaitItemRow(row: WaitRow, actions: DetailsActions) {
  val state = rememberRowShown()
  val shown = state.shown()
  val colors = Kit.colors
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val now by produceState(System.currentTimeMillis(), row.id) {
    while (true) {
      value = System.currentTimeMillis()
      delay(1_000)
    }
  }
  val time = liveDuration(now - row.since)
  Row(
    Modifier.fillMaxWidth().height(Kit.size.row1.dp).clip(shape)
      .background(if (shown.over && colors.hoverOutline == null) colors.surfaceControl else Color.Transparent, shape)
      .kitFocusRing(shown.ring, shape)
      .kitRowBehaviour(state, "${row.what}, ${liveDurationSaid(now - row.since)}", null, if (row.url == null) null else ({ actions.openWait(row) }))
      .padding(horizontal = S.s1),
    horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalAlignment = Alignment.CenterVertically,
  ) {
    KitRing(RingKind.Live, if (row.offline) colors.warning else colors.inkMuted, Kit.size.icon, turning = !row.offline, frozen = shown.over || shown.ring || shown.inside, identity = row.id)
    LineIcon(GLOBE_ICON, colors.inkMuted, size = Kit.size.icon.toFloat())
    BasicText(row.what, Modifier.weight(1f), style = Kit.type.body.copy(color = colors.ink), maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (shown.over || shown.inside) Row(horizontalArrangement = Arrangement.spacedBy(S.s0_5)) {
      if (row.url != null) IconButton(OPEN_ICON, waitWord("link.open"), { actions.openWait(row) }, size = IconButtonSize.Row, onHoverGround = shown.over)
      IconButton(STOP_ICON, waitWord("link.stop"), { actions.stopWait(row) }, size = IconButtonSize.Row, onHoverGround = shown.over)
    }
    else BasicText(time, Modifier.padding(end = S.s1), style = Kit.type.secondaryTnum.copy(color = colors.inkMuted), maxLines = 1)
  }
}
