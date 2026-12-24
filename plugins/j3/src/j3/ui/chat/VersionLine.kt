package j3.ui.chat

import androidx.compose.runtime.Composable
import j3.agents.AGENT_GATE
import j3.agents.AgentGate
import j3.agents.Changing
import j3.agents.GateHeld
import j3.agents.ProgramChange
import j3.agents.Readiness
import j3.agents.UPDATE_LABEL
import j3.agents.UpdatePhase
import j3.agents.updatingNotice
import j3.agents.versionWord
import j3.sessions.RefusedModel
import j3.settings.AgentNotices
import j3.settings.AgentNoticesService
import j3.settings.AgentStatesService
import j3.settings.AgentUpdatesService
import j3.settings.InstallAction
import j3.settings.UpdateEnd
import j3.settings.UpdateOffer
import j3.settings.UpdateRun
import j3.settings.UpdateStart
import j3.settings.VersionNotice
import j3.settings.installPage
import j3.settings.pressInThread
import j3.settings.updateOf
import j3.ui.details.Comes
import j3.ui.details.WhenItComes
import j3.ui.kit.AgentBadge
import j3.ui.kit.BadgeSize
import j3.ui.kit.Kit
import j3.ui.kit.KitRing
import j3.ui.kit.RING_STEP
import j3.ui.kit.RingKind
import kotlinx.coroutines.flow.StateFlow

/*
 * The line over the box about the version of a thread's agent (board AgentVersions, V1, V2, V3, V7, V8): how an update stands that was
 * pressed in the thread, and that a new version is out. It gives way to the lines of a change of agent, of a failed start and of an install.
 */

/** What the user can press in the line. */
enum class VersionLink(val label: String, val tip: String? = null) {
  UPDATE(UPDATE_LABEL), HOW_TO_UPDATE(j3.agents.RowControl.UPDATE.label), OPEN_TERMINAL(InstallAction.OPEN_TERMINAL.label), TRY_AGAIN(InstallAction.TRY_AGAIN.label),
  HAS_ENDED(InstallAction.HAS_ENDED.label, versionWord("gate.hasEndedTip")),
}

/** What the × of the line hides: the new version, in all threads, or the end of the update in this one. */
enum class VersionHide(val tip: String) { NOTICE(versionWord("line.hideVersion")), END(versionWord("line.hide")) }

/** The line. [update]: what `Update` and `Try again` are for, as it was drawn, and [press] whether they can be pressed. [version]: the new one that it names. */
data class VersionLine(
  val agentId: String, val agentName: String, val mark: InstallMark, val text: String, val links: List<VersionLink>, val hide: VersionHide? = null,
  val update: UpdateOffer? = null, val press: UpdatePress = UpdatePress(null, true), val version: String? = null,
)

/** What the line is made of. All agents go by [j3.agents.gateId]. */
data class VersionLineFacts(
  val agentId: String, val agentName: String, val threadId: String,
  /** The notice of the agent, in whichever thread it stands. */
  val notice: VersionNotice? = null,
  /** The update that was pressed in this thread. */
  val end: UpdateEnd? = null,
  val run: UpdateRun? = null, val changing: Changing? = null,
  /** A message of the thread waits for the change of the program. */
  val waits: Boolean = false,
  /** A turn runs. [seen]: the new version that the line named before it began: that line stays. */
  val running: Boolean = false, val seen: String? = null,
  val held: GateHeld = GateHeld(), val refused: UpdateStart? = null, val ready: Readiness? = null,
  /** The model that the user typed and the agent did not take. */
  val refusedModel: RefusedModel? = null,
  /** The version that the thread's agent runs now; null when it has none. */
  val runs: String? = null,
  /** When the thread runs what was installed. */
  val comes: WhenItComes = WhenItComes(Comes.NEXT),
)

fun versionLine(facts: VersionLineFacts): VersionLine? {
  val end = facts.end?.takeIf { it.agentId == facts.agentId }
  return when (end?.kind) {
    // A message that waited for the update went with it: there is nothing to say any more.
    UpdateEnd.Kind.CHANGED -> if ((facts.runs != null && facts.runs == end.after) || facts.isAnother(end)) noticeLine(facts) else endLine(facts, end)
    UpdateEnd.Kind.RUNS -> if (facts.unseen()) unseenLine(facts) else runsLine(facts)
    null -> if (facts.waits && facts.unseen()) unseenLine(facts) else noticeLine(facts)
    else -> endLine(facts, end)
  }
}

private fun VersionLineFacts.unseen() = changing == Changing(ProgramChange.UPDATE, UpdatePhase.UNSEEN)

/** `Open terminal` while its window is closed. */
private fun VersionLineFacts.terminal() = VersionLink.OPEN_TERMINAL.takeIf { (run as? UpdateRun.Running)?.terminalShown == false }

private fun runsLine(facts: VersionLineFacts) = VersionLine(facts.agentId, facts.agentName, InstallMark.RING, updatingNotice(facts.agentName), listOfNotNull(facts.terminal()))

private fun unseenLine(facts: VersionLineFacts) =
  VersionLine(facts.agentId, facts.agentName, InstallMark.WARN, versionWord("gate.updateUnseen", facts.agentName), listOfNotNull(facts.terminal(), VersionLink.HAS_ENDED))

/** What an `Update` of the installed program would be for, over the version that is known to be there. */
private fun VersionLineFacts.offer(wanted: String?): UpdateOffer? = updateOf(agentId, agentName, ready)?.copy(wanted = wanted)

/** The same file under the same path. */
private fun j3.agents.InstalledProgram.isSame(other: j3.agents.InstalledProgram?): Boolean = other != null && path == other.path && mark.realPath == other.mark.realPath

/**
 * Another program than the one that [end] updated is the installed one by now: it is in another place, or has a version that is neither the old nor
 * the new one. The old one is still named for a moment after the update, and the file behind a maker's link is another one after it.
 */
private fun VersionLineFacts.isAnother(end: UpdateEnd): Boolean {
  val there = (ready?.found as? j3.agents.ProgramFound.There)?.program ?: return false
  return (end.program != null && end.program.path != there.path) || (ready.version != null && ready.version != end.after && ready.version != end.before)
}

private fun VersionLineFacts.press(offer: UpdateOffer?): UpdatePress = updatePress(offer?.program, agentName, held, refused)

private fun endLine(facts: VersionLineFacts, end: UpdateEnd): VersionLine {
  val name = facts.agentName
  if (end.kind == UpdateEnd.Kind.CHANGED) {
    val whenUsed = when (facts.comes.at) {
      Comes.NEXT -> versionWord("line.usedNext")
      Comes.COMMAND -> versionWord("line.usedCommand", facts.comes.command.orEmpty())
      Comes.WORK -> versionWord("line.usedWork")
      Comes.AGENT -> versionWord("line.usedAgent")
    }
    return VersionLine(facts.agentId, name, InstallMark.BADGE, versionWord("line.now", name, end.after.orEmpty()) + " " + whenUsed, emptyList(), VersionHide.END)
  }
  // Another program that was located since is not the one that failed.
  val again = if (end.kind == UpdateEnd.Kind.FAILED) facts.offer(end.wanted)?.takeIf { it.program.isSame(end.program) && it.version == end.before } else null
  val text = when (end.kind) {
    UpdateEnd.Kind.FAILED -> (end.exit?.let { versionWord("update.failed", "$it") } ?: versionWord("update.failedNoCode")) + " " + versionWord("line.terminalSays")
    UpdateEnd.Kind.SAME -> end.wanted?.let { versionWord("update.same", name, end.after.orEmpty(), it) } ?: versionWord("update.sameOnly", name, end.after.orEmpty())
    else -> versionWord("update.notRead", name)
  }
  return VersionLine(facts.agentId, name, InstallMark.WARN, text, listOfNotNull(VersionLink.OPEN_TERMINAL, VersionLink.TRY_AGAIN.takeIf { again != null }), VersionHide.END, again, facts.press(again))
}

private fun noticeLine(facts: VersionLineFacts): VersionLine? {
  val notice = facts.notice ?: return null
  if (notice.threadId != facts.threadId) return null
  // What is installed was read again before the notice was: it is of the program before, and is told anew in a moment.
  val there = (facts.ready?.found as? j3.agents.ProgramFound.There)?.program
  if (notice.program != null && (there == null || !there.isSame(notice.program) || facts.ready.version != notice.installed)) return null
  val refused = facts.refusedModel?.takeIf { it.agentId == facts.agentId }
  // Nothing new comes in the middle of a reply.
  if (facts.running && facts.seen != notice.version) return null
  val offer = facts.offer(notice.version)
  val model = refused?.let {
    versionWord("line.modelRefused", facts.agentName, plainLine(it.model).take(NAME_MAX)) + (it.runs?.let { runs -> " " + versionWord("line.modelGoesOn", plainLine(runs).take(NAME_MAX)) }.orEmpty()) + " "
  }.orEmpty()
  val waits = facts.held.turns.let { if (it == 0) "" else " " + if (it == 1) versionWord("line.waitsOne") else versionWord("line.waitsMore", "$it") }
  return VersionLine(
    facts.agentId, facts.agentName, if (refused == null) InstallMark.BADGE else InstallMark.WARN,
    model + versionWord(if (notice.stable) "line.stable" else "line.out", facts.agentName, notice.version, notice.installed) + waits,
    listOfNotNull(if (offer != null) VersionLink.UPDATE else VersionLink.HOW_TO_UPDATE.takeIf { installPage(facts.agentId) != null }),
    VersionHide.NOTICE, offer, facts.press(offer), notice.version,
  )
}

/** The most of a model's name in the line. */
private const val NAME_MAX = 80

/** What j3 knows of versions and updates, as a thread sees it. A test gives its own. */
class ThreadVersions(
  val notices: AgentNotices, val ready: StateFlow<Map<String, Readiness>>, val updates: StateFlow<Map<String, UpdateRun>>, val refused: StateFlow<Map<String, UpdateStart>>,
  val gate: AgentGate = AGENT_GATE,
  /** Does what a link says, on the UI thread. */
  val act: (link: VersionLink, line: VersionLine, threadId: String) -> Unit,
) {
  companion object {
    fun ofApp(): ThreadVersions {
      val updates = AgentUpdatesService.getInstance()
      return ThreadVersions(AgentNoticesService.getInstance().notices, AgentStatesService.getInstance().book.all, updates.updates, updates.refused) { link, line, threadId ->
        when (link) {
          VersionLink.UPDATE, VersionLink.TRY_AGAIN -> line.update?.let { pressInThread(it, threadId) }
          VersionLink.HOW_TO_UPDATE -> installPage(line.agentId)?.let { com.intellij.ide.BrowserUtil.browse(it) }
          VersionLink.OPEN_TERMINAL -> updates.open(null, line.agentId)
          VersionLink.HAS_ENDED -> updates.saidEnded(line.agentId)
        }
      }
    }
  }
}

/** [line] over the box. */
@Composable
internal fun VersionStrip(line: VersionLine, onLink: (VersionLink, VersionLine) -> Unit, onHide: (VersionLine) -> Unit) = BoxStrip(
  mark = {
    when (line.mark) {
      InstallMark.RING -> KitRing(RingKind.Live, Kit.colors.inkMuted, RING_STEP, turning = true, identity = line.agentId)
      InstallMark.BADGE -> AgentBadge(line.agentId, line.agentName, size = BadgeSize.Inline)
      InstallMark.WARN -> StripWarnDot()
    }
  },
  text = line.text,
  links = line.links.map { link ->
    val starts = link == VersionLink.UPDATE || link == VersionLink.TRY_AGAIN
    StripLinkOf(link.label, !starts || line.press.enabled, if (starts) line.press.tip else link.tip) { onLink(link, line) }
  },
  onHide = line.hide?.let { { onHide(line) } }, hideTip = (line.hide ?: VersionHide.END).tip,
)
