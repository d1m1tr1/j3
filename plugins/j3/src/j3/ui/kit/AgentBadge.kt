package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import j3.ui.chat.LineIcon
import j3.agents.AGENT_CATALOG

/** The two sizes of an agent badge: Large in settings and pickers, Inline in rows and the composer's bar. */
enum class BadgeSize(val px: Int) { Large(20), Inline(16) }

/** The id of the Replay agent, j3's own: its badge is the neutral one. */
const val REPLAY_AGENT = "replay"

/** The badge colour of each agent that has a token, by its id. */
fun agentGround(agentId: String, colors: KitColors): androidx.compose.ui.graphics.Color? = when (agentId) {
  "claude" -> colors.agentClaude
  "codex" -> colors.agentCodex
  "opencode" -> colors.agentOpencode
  "gemini" -> colors.agentGemini
  "copilot" -> colors.agentCopilot
  "grok" -> colors.agentGrok
  "antigravity" -> colors.agentAntigravity
  else -> null
}

/**
 * The look of an agent's badge: its own colour with the letter in `inkOnAgent`; Replay, and any agent without a
 * colour of its own, in `agentReplay` with the letter in `ink` (bundle.css).
 */
fun badgeLook(agentId: String, colors: KitColors): PartLook {
  val ground = agentGround(agentId, colors)
  return if (ground != null) PartLook(ground, null, colors.inkOnAgent) else PartLook(colors.agentReplay, null, colors.ink)
}

/** The letter of an agent's badge: its letter in the catalog, `R` for Replay, else the first letter of [name]. */
fun badgeLetter(agentId: String, name: String): String =
  AGENT_CATALOG.firstOrNull { it.id == agentId }?.mark
    ?: if (agentId == REPLAY_AGENT) "R" else name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?"

/** What a badge's letter needs round its line: 3 over and under at Large (20 at 13), 1 at Inline (16 at 13). */
private const val BADGE_ROOM_LARGE = 6
private const val BADGE_ROOM_INLINE = 2

/** The side of a badge of [size] for the `badge` line [line]: the user's 20 and 16 at 13, more when the font grows. */
fun badgeSide(size: BadgeSize, line: Int): Int = maxOf(size.px, line + if (size == BadgeSize.Large) BADGE_ROOM_LARGE else BADGE_ROOM_INLINE)

/**
 * An agent's badge: a square of [size] in its colour, corner `radius-control`, its letter in `badge`. The only form
 * the colour of an agent takes. It says the agent's [name]. With an empty [agentId] there is no agent yet: the quiet
 * icon of a conversation stands in the same room, as on the tab of such a thread.
 */
@Composable
fun AgentBadge(agentId: String, name: String, modifier: Modifier = Modifier, size: BadgeSize = BadgeSize.Large) {
  if (agentId.isEmpty()) {
    val side = badgeSide(size, Kit.px.badge.line).dp
    return Box(modifier.size(side).clearAndSetSemantics { contentDescription = name }, contentAlignment = Alignment.Center) { LineIcon(TALK_ICON, Kit.colors.inkMuted) }
  }
  val look = badgeLook(agentId, Kit.colors)
  val shape = RoundedCornerShape(KitRadius.dp.control)
  Box(
    modifier.size(badgeSide(size, Kit.px.badge.line).dp).clip(shape).background(look.ground, shape).clearAndSetSemantics { contentDescription = name },
    contentAlignment = Alignment.Center,
  ) { BasicText(badgeLetter(agentId, name), style = Kit.type.badge.copy(color = look.ink), maxLines = 1) }
}
