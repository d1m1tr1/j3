package j3.ui.chat

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import j3.agents.RowControl
import j3.agents.versionWord
import j3.sessions.SwitchProblem
import j3.settings.installPage
import j3.sessions.switchWord
import j3.threads.J3Thread
import j3.ui.kit.AgentBadge
import j3.ui.kit.BadgeSize
import j3.ui.kit.IconButton
import j3.ui.kit.IconButtonSize
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitTooltip

/** What the user can press in the line over the box after a change of agent. */
enum class SwitchLink { SIGN_IN, TRY_AGAIN, BACK, INSTALL, SETTINGS, UPDATE, HOW_TO_UPDATE, INSTALL_AGENT }

/**
 * The line over the box after a change to the agent [agentName] (board `SwitchAgent`, S3 and S5): its badge, or an amber
 * dot when it [warns] of a failure, the [text] and the [links]. [backTo] is the agent that `Back to …` names.
 */
data class SwitchLine(val agentId: String, val agentName: String, val warns: Boolean, val text: String, val links: List<SwitchLink>, val backTo: String? = null, val tip: String? = null, val queued: String? = null,
                      /** The program and the version that the line names: `Update` is for these. */
                      val update: j3.settings.UpdateOffer? = null)

/**
 * The line of a [thread] whose agent did not start: its program is missing or too old, or it failed. [replies] says
 * whether an agent has answered in it.
 */
private fun notStartedLine(thread: J3Thread, agentName: String, problem: SwitchProblem, replies: Boolean): SwitchLine {
  // Threads of these two ran a copy of the agent until now: the user can have none installed, and did nothing wrong.
  val hadCopy = thread.agentId == "claude" || thread.agentId == "codex"
  val again = listOf(SwitchLink.TRY_AGAIN)
  val settings = listOf(SwitchLink.SETTINGS)
  val (what, links) = when (problem.kind) {
    SwitchProblem.Kind.NOT_INSTALLED -> versionWord(if (replies && hadCopy) "start.notInstalledNow" else "start.notInstalled", agentName) to
      listOfNotNull(SwitchLink.INSTALL.takeIf { installPage(thread.agentId) != null }) + settings
    SwitchProblem.Kind.TOO_OLD ->
      if (problem.updatesOff) problem.detail.orEmpty() + " " + versionWord("start.updatesOff", agentName) to listOf(SwitchLink.HOW_TO_UPDATE)
      else problem.detail.orEmpty() to listOf(if (problem.updates != null) SwitchLink.UPDATE else SwitchLink.HOW_TO_UPDATE)
    SwitchProblem.Kind.TIME -> switchWord("start.time", agentName, problem.detail.orEmpty()) to if (thread.opening) again else again + settings
    SwitchProblem.Kind.START -> (problem.version?.let { versionWord("start.didNotStart", agentName, it) } ?: switchWord("start.failed", agentName)) to if (thread.opening) again else again + settings
    SwitchProblem.Kind.OLD_AGENT -> switchWord("start.old", problem.detail.orEmpty()) to again
    SwitchProblem.Kind.IN_USE -> switchWord("start.inUse", agentName) to again
    else -> problem.detail.orEmpty() to settings
  }
  val kept = thread.opening || (replies && problem.kind == SwitchProblem.Kind.NOT_INSTALLED)
  val where = if (kept) switchWord(if (problem.inQueue) "strip.queued" else "strip.kept") else versionWord(if (problem.inQueue) "strip.queue" else "strip.box")
  val back = thread.previous?.takeIf { thread.opening }
  return SwitchLine(thread.agentId, agentName, true, "$what $where", links + listOfNotNull(back?.let { SwitchLink.BACK }), back?.agentName,
                    problem.detail.takeIf { problem.kind == SwitchProblem.Kind.START }, queued = problem.messageId, update = problem.updates?.let { j3.settings.UpdateOffer(j3.agents.gateId(thread.agentId), agentName, it, problem.version) })
}

/**
 * What stands over the box of [thread], whose agent is [agentName]; null for nothing. [problem] is why the agent took no
 * message, [waiting] how many messages of the user wait, [signsIn] whether j3 can open the agent's sign-in, [idle] whether
 * no message is on its way, and [cut] whether a rewind is on show. [replies]: the agent has answered in it. [queued]: the ids of the messages that wait.
 *
 * It says that nothing was sent only while that is certain: no message went, and none is on its way.
 */
internal fun switchLine(thread: J3Thread, agentName: String, problem: SwitchProblem?, waiting: Int, signsIn: Boolean, idle: Boolean, cut: Boolean, replies: Boolean = false, queued: Set<String> = emptySet()): SwitchLine? {
  if (!idle) return null
  if (problem != null && problem.kind.ofStart && problem.agentId == thread.agentId && (problem.messageId == null || problem.messageId in queued)) return notStartedLine(thread, agentName, problem, replies)
  // Another program stands under the id of the agent: it is said for as long as the segment lasts.
  // So is a review whose agent cannot be kept to reading: nothing goes there until that is another one.
  if (!thread.opening && problem?.kind != SwitchProblem.Kind.CHANGED && !(thread.isReview && problem?.kind == SwitchProblem.Kind.MODE)) {
    // A rewind closed the session: the next one gets what is on show. A thread with one agent says it in the chat.
    if (!thread.handoffDue || !cut || thread.segments.isEmpty()) return null
    return SwitchLine(thread.agentId, agentName, false, switchWord("strip.rewound", agentName), emptyList())
  }
  val back = thread.previous
  val backLink = listOfNotNull(if (back != null) SwitchLink.BACK else null)
  if (problem != null && !problem.kind.ofStart) {
    val what = when (problem.kind) {
      SwitchProblem.Kind.SIGN_IN -> switchWord("start.signIn", agentName)
      SwitchProblem.Kind.MODE -> problem.detail ?: switchWord("start.failed", agentName)
      SwitchProblem.Kind.CHANGED -> switchWord("strip.changed", agentName)
      else -> error("A failed start has a line of its own")
    }
    val links = listOfNotNull(if (problem.kind == SwitchProblem.Kind.SIGN_IN && signsIn) SwitchLink.SIGN_IN else null, SwitchLink.TRY_AGAIN) + backLink
    return SwitchLine(thread.agentId, agentName, true, "$what ${switchWord(if (problem.inQueue) "strip.queued" else "strip.kept")}", links, back?.agentName)
  }
  val text = listOfNotNull(
    switchWord("strip.answers", agentName), if (waiting > 0) switchWord("strip.waiting", waiting) else null,
    if (back != null && !back.tried) switchWord("strip.nothing") else null,
  ).joinToString(" ")
  return SwitchLine(thread.agentId, agentName, false, text, backLink, back?.agentName)
}

/** The line of a new thread that has no agent, after the user pressed Send. */
internal fun noAgentLine(): SwitchLine = SwitchLine("", "", true, versionWord("strip.noAgent"), listOf(SwitchLink.INSTALL_AGENT))

/** `Update` in the line: what it says under the pointer, and whether it can be pressed. */
data class UpdatePress(val tip: String?, val enabled: Boolean)

/**
 * `Update` for the [program] of the agent [agentName], with what [held] holds its gate now: dim while a thread or a one-off
 * request of the agent runs. [refused] is why the last press did not begin.
 */
internal fun updatePress(program: j3.agents.InstalledProgram?, agentName: String, held: j3.agents.GateHeld, refused: j3.settings.UpdateStart?): UpdatePress = when {
  held.turns > 0 -> UpdatePress(j3.agents.updateWaitsTip(held.turns, agentName), false)
  held.oneOffs > 0 -> UpdatePress(j3.agents.updateWaitsForRequestTip(agentName), false)
  else -> UpdatePress(j3.settings.refusedTip(refused, agentName) ?: program?.let { j3.agents.updateTip(it.path.substringAfterLast('/')) }, true)
}

/** The least room of the words beside the links: with less, the links go under them. */
private const val STRIP_WORDS = 230

/** The size of the dot of a strip that warns. */
private const val STRIP_DOT = 8

/** A link of a line over the box: its [words], what it says under the pointer ([tip]), and what a press does. */
internal class StripLinkOf(val words: String, val enabled: Boolean = true, val tip: String? = null, val onClick: () -> Unit)

/** The dot of a line that warns. */
@Composable
internal fun StripWarnDot() {
  val ink = Kit.colors.warning
  androidx.compose.foundation.Canvas(Modifier.size(STRIP_DOT.dp)) { drawCircle(ink) }
}

/** The line [line] over the box. [canTry]: there is something in the box that `Try again` can send. */
@Composable
internal fun SwitchStrip(line: SwitchLine, canTry: Boolean, update: UpdatePress = UpdatePress(null, true), onLink: (SwitchLink) -> Unit) = BoxStrip(
  mark = { if (line.warns) StripWarnDot() else AgentBadge(line.agentId, line.agentName, size = BadgeSize.Inline) }, text = line.text, textTip = line.tip,
  links = line.links.map { link ->
    val enabled = when (link) {
      SwitchLink.TRY_AGAIN -> canTry
      SwitchLink.UPDATE -> update.enabled
      else -> true
    }
    StripLinkOf(linkWords(link, line), enabled, update.tip.takeIf { link == SwitchLink.UPDATE }) { onLink(link) }
  },
)

/** The layout of each line over the box: a [mark], the [text], its [links] beside it or under it, and the × that hides it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BoxStrip(mark: @Composable () -> Unit, text: String, links: List<StripLinkOf>, textTip: String? = null, onHide: (() -> Unit)? = null, hideTip: String = versionWord("line.hide")) {
  val shape = RoundedCornerShape(KitRadius.dp.card)
  Layout(
    modifier = Modifier.fillMaxWidth().border(KitSpace.stroke, Kit.colors.border, shape).padding(horizontal = S.s3, vertical = S.s1_5),
    content = {
      Row(horizontalArrangement = Arrangement.spacedBy(S.s2)) {
        Box(Modifier.height(S.s4), contentAlignment = Alignment.Center) { mark() }
        KitTooltip(textTip.orEmpty(), enabled = textTip != null) {
          // The words alone are said when they change, and the node stays: a change is said once.
          BasicText(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = Kit.type.secondary.copy(color = Kit.colors.ink))
        }
      }
      FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s3), verticalArrangement = Arrangement.spacedBy(S.s1), itemVerticalAlignment = Alignment.CenterVertically) {
        for (link in links) KitTooltip(link.tip.orEmpty(), enabled = link.tip != null) { StripLink(link.words, link.enabled, link.tip, link.onClick) }
        if (onHide != null) IconButton(HIDE_ICON, hideTip, onHide, size = IconButtonSize.Row)
      }
    },
  ) { (words, side), constraints ->
    val gap = S.s3.roundToPx()
    val linksPlaced = side.measure(constraints.copy(minWidth = 0, minHeight = 0))
    val room = constraints.maxWidth - if (linksPlaced.width == 0) 0 else linksPlaced.width + gap
    val beside = linksPlaced.width == 0 || room >= STRIP_WORDS.dp.roundToPx()
    val wordsPlaced = words.measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = if (beside) room else constraints.maxWidth))
    if (beside) {
      val height = maxOf(wordsPlaced.height, linksPlaced.height)
      layout(constraints.maxWidth, height) {
        wordsPlaced.placeRelative(0, (height - wordsPlaced.height) / 2)
        linksPlaced.placeRelative(constraints.maxWidth - linksPlaced.width, (height - linksPlaced.height) / 2)
      }
    }
    else {
      val under = wordsPlaced.height + S.s1.roundToPx()
      layout(constraints.maxWidth, under + linksPlaced.height) {
        wordsPlaced.placeRelative(0, 0)
        linksPlaced.placeRelative(0, under)
      }
    }
  }
}

private val HIDE_ICON = listOf("M4 4L12 12M12 4L4 12")

internal fun linkWords(link: SwitchLink, line: SwitchLine): String = when (link) {
  SwitchLink.SIGN_IN -> j3.settings.SIGN_IN_BUTTON
  SwitchLink.TRY_AGAIN -> TRY_AGAIN
  SwitchLink.BACK -> switchWord("strip.back", line.backTo.orEmpty())
  SwitchLink.INSTALL -> if (j3.agents.canInstallHere(j3.agents.gateId(line.agentId))) versionWord("install.button") else RowControl.INSTALL.label
  SwitchLink.SETTINGS -> versionWord("strip.settings")
  SwitchLink.UPDATE -> j3.agents.UPDATE_LABEL
  SwitchLink.HOW_TO_UPDATE -> RowControl.UPDATE.label
  SwitchLink.INSTALL_AGENT -> versionWord("strip.installAgent")
}

@Composable
private fun StripLink(words: String, enabled: Boolean, tip: String?, onClick: () -> Unit) = BasicText(
  words, Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { if (tip != null) contentDescription = "$words. $tip" }, style = Kit.type.secondary.copy(color = if (enabled) Kit.colors.link else Kit.colors.inkMuted),
)

/** For whom a waiting message of another thread was approved, when that is not the agent [now], called [nowName]; null when it is. [nameOf] names an agent by its id. */
internal fun approvedForOther(meant: j3.threads.AgentIdentity?, now: j3.threads.AgentIdentity, nowName: String, nameOf: (String) -> String): String? = when {
  meant == null || meant == now -> null
  meant.id == now.id -> switchWord("queued.changed", nowName)
  else -> switchWord("queued.other", nameOf(meant.id), nowName)
}
