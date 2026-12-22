package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import j3.sessions.switchWord
import j3.threads.J3Thread
import j3.threads.SentHandover
import j3.threads.TranscriptItem
import j3.ui.kit.AgentBadge
import j3.ui.kit.BadgeSize
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S

/** The agent that did a turn, as the chat names it. */
data class TurnAgent(val id: String, val name: String)

/**
 * Who did the turn that an item starts, for the chat of [thread]. Null for a thread whose turns are all of the agent it
 * has: its chat names nobody. [items] is the whole transcript. [nameOf] names an agent of the settings; one that is gone
 * keeps the name it had in the thread.
 */
internal fun turnAgents(items: List<TranscriptItem>, thread: J3Thread, nameOf: (String) -> String?): ((TranscriptItem) -> TurnAgent?)? {
  if (!j3.threads.hadAgents(thread)) return null
  val ids = j3.threads.agentsOfTurns(items, thread)
  fun name(id: String) = nameOf(id) ?: thread.segments.lastOrNull { it.agent.id == id }?.agentName ?: thread.previous?.takeIf { it.agent.id == id }?.agentName
                       ?: j3.ui.nameAtHandover(items, id) ?: id
  return { item -> ids(item.key)?.let { TurnAgent(it, name(it)) } }
}

/** Whether the line that the agent took the thread over stands over the message of [handover]: when it went, or may have. [onItsWay]: the message is still being sent. */
internal fun showsSwitch(handover: SentHandover?, onItsWay: Boolean): Boolean =
  handover != null && handover.segment > 0 && (handover.state != j3.threads.HandoverState.OFFERED || !onItsWay)

/** The line over the first message that an agent took. */
internal fun continuesLine(handover: SentHandover): String = switchWord("line.continues", handover.agentName)

/** The head of the text that was sent: who got it, and how long it is. */
internal fun sentHead(handover: SentHandover): String =
  switchWord("line.sentTo", handover.to.ifBlank { handover.agentName }, "%,d".format(java.util.Locale.ROOT, handover.text.length), handover.text.length)

private const val MARK = 12
private const val COPY_BOX = 20

/**
 * The line over the message with which an agent took the thread over (board `SwitchAgent`, S4), and with [open] the very
 * text that went out in front of the message. The text is drawn as it is: no Markdown, no link.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SwitchLineView(handover: SentHandover, open: Boolean, onToggle: () -> Unit) {
  val style = Kit.type.secondary
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(S.s3)) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s2), itemVerticalAlignment = Alignment.CenterVertically) {
      Row(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
        SwapGlyph()
        BasicText(continuesLine(handover), style = style.copy(color = Kit.colors.inkMuted))
      }
      DisableSelection {
        val said = switchWord(if (open) "line.open" else "line.closed")
        BasicText(
          switchWord(if (open) "line.hide" else "line.show"),
          Modifier.semantics { stateDescription = said }.clickable(role = Role.Button, onClick = onToggle),
          style = style.copy(color = Kit.colors.link), maxLines = 1, softWrap = false,
        )
      }
    }
    if (open) {
      val shape = RoundedCornerShape(KitRadius.dp.card)
      Column(Modifier.fillMaxWidth().clip(shape).background(Kit.colors.surfaceSunken, shape).border(KitSpace.stroke, Kit.colors.border, shape)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = S.s3, vertical = S.s1_5), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
          BasicText(sentHead(handover), Modifier.weight(1f), style = style.copy(color = Kit.colors.inkMuted))
          DisableSelection { CopyButton({ handover.text }, iconOnly = true, size = COPY_BOX.dp) }
        }
        Box(Modifier.fillMaxWidth().height(KitSpace.stroke).background(Kit.colors.border))
        BasicText(handover.text, Modifier.fillMaxWidth().padding(horizontal = S.s3, vertical = S.s2), style = Kit.type.code.copy(color = Kit.colors.ink))
      }
    }
  }
}

/** The name over a turn that begins with words: no line under it, as nothing folds. */
@Composable
internal fun TurnHeadView(agent: TurnAgent, modifier: Modifier = Modifier) {
  // Said once: the badge and the word are the same name.
  Row(modifier.fillMaxWidth().padding(top = S.s1).clearAndSetSemantics { contentDescription = agent.name }, horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
    AgentBadge(agent.id, agent.name, size = BadgeSize.Inline)
    BasicText(agent.name, style = Kit.type.secondary.copy(color = Kit.colors.ink), maxLines = 1)
  }
}

/** Two arrows, one each way: the board's mark of a change of agent, on a grid of 16. */
@Composable
private fun SwapGlyph() {
  val path = remember { PathParser().parsePathString("M3 5.5h9M9.5 3L12 5.5 9.5 8M13 10.5H4M6.5 8L4 10.5 6.5 13").toPath() }
  val ink = Kit.colors.inkMuted
  Canvas(Modifier.size(MARK.dp)) {
    scale(size.width / 16f, androidx.compose.ui.geometry.Offset.Zero) { drawPath(path, ink, style = Stroke(1.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
  }
}
