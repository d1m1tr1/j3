package j3.ui.details

import j3.agents.InstalledProgram
import j3.agents.Offer
import j3.agents.Readiness
import j3.agents.ReadyState
import j3.agents.UPDATE_LABEL
import j3.agents.versionWord
import j3.sessions.LiveEntry
import j3.sessions.LiveKind
import j3.sessions.RanVersion
import j3.sessions.anotherVersion
import j3.settings.Newest
import j3.settings.UpdateOffer
import j3.settings.canUpdate
import j3.settings.cli
import j3.settings.offerOf
import j3.ui.chat.UpdatePress
import j3.ui.chat.plainLine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/*
 * The row Version of Details › Thread (board AgentVersions, V1 and V3): the version that the thread's agent was started with,
 * and what comes after it.
 */

/** A link after a fact. [update]: what `Update` is for, as it was drawn; null for a link that opens the agent's page. */
data class FactLink(val label: String, val agentId: String, val update: UpdateOffer? = null, val enabled: Boolean = true, val tip: String? = null,
                    /** The thread that the link opens; null for a link of another kind. */
                    val opens: String? = null,
                    /** Takes back "Don't ask again" for changes on GitHub. */
                    val asksAgain: Boolean = false)

/** What the row is made of. */
data class VersionFacts(
  val agentId: String, val agentName: String,
  /** What the thread's agent was started with last; null when none ran yet in this j3. */
  val ran: RanVersion?,
  /** That agent is there still. When it is not, the next message starts the installed one. */
  val connected: Boolean,
  /** The commands and subagents that live. */
  val live: List<LiveEntry>,
  /** What j3 knows of the installed program. */
  val ready: Readiness?,
  val offer: Offer?,
  /** Whether `Update` can be pressed, and what it says under the pointer. */
  val press: UpdatePress = UpdatePress(null, true),
  /** A start or an end of work is still to come, or a turn of the agent's own: a restart waits for it as for work that lives. */
  val unsettled: Boolean = false,
)

/** What has to happen before a thread runs the version that is installed: its next message, the end of one command ([WhenItComes.command]) or of other work, or another start of its agent. */
enum class Comes { NEXT, COMMAND, WORK, AGENT }

data class WhenItComes(val at: Comes, val command: String? = null)

/** When a thread whose agent was started as [ran] (null: none ran) runs what is installed now. The rest is as in [VersionFacts]. */
fun whenItComes(ran: RanVersion?, connected: Boolean, live: List<LiveEntry>, unsettled: Boolean): WhenItComes = when {
  !connected || ran == null -> WhenItComes(Comes.NEXT)
  !ran.canResume -> WhenItComes(Comes.AGENT)
  live.isEmpty() -> WhenItComes(if (unsettled) Comes.WORK else Comes.NEXT)
  live.size == 1 && live[0].kind == LiveKind.COMMAND && live[0].label.isNotBlank() -> WhenItComes(Comes.COMMAND, plainLine(live[0].label).take(LABEL_MAX))
  else -> WhenItComes(Comes.WORK)
}

/** The row for [facts]; null before an agent has run, and when its version is not known. */
fun versionRow(facts: VersionFacts): FactRow? {
  // A thread that changed its agent says nothing of the one before.
  val ran = facts.ran?.takeIf { it.agentId == facts.agentId } ?: return null
  val running = ran.version ?: return null
  val ready = facts.ready
  // One that j3 would not start does not come.
  val installed = ready?.version?.takeIf { ready.state == ReadyState.CHECKED }
  if (installed != null && anotherVersion(running, installed)) {
    val comes = whenItComes(ran, facts.connected, facts.live, facts.unsettled)
    val said = when (comes.at) {
      Comes.NEXT -> versionWord("details.next", installed)
      Comes.COMMAND -> versionWord("details.command", installed, comes.command.orEmpty())
      Comes.WORK -> versionWord("details.work", installed)
      Comes.AGENT -> versionWord("details.agent", installed)
    }
    return FactRow(VERSION_ROW, running, "· $said")
  }
  val newer = (facts.offer as? Offer.Newer)?.version ?: return FactRow(VERSION_ROW, running)
  val program: InstalledProgram? = (ready?.found as? j3.agents.ProgramFound.There)?.program
  val link = if (program != null && canUpdate(ready)) {
    FactLink(UPDATE_LABEL, facts.agentId, UpdateOffer(facts.agentId, facts.agentName, program, ready.version, newer), facts.press.enabled, facts.press.tip)
  }
  else FactLink(j3.agents.RowControl.UPDATE.label, facts.agentId).takeIf { j3.settings.installPage(facts.agentId) != null }
  return FactRow(VERSION_ROW, running, "· " + versionWord("details.out", newer), link = link)
}

/** What the app knows of the version of [thread]'s agent, whose [session] is null while it has none. */
internal fun versionFactsNow(thread: j3.threads.J3Thread, session: j3.sessions.ThreadSession?): VersionFacts {
  val id = j3.agents.gateId(thread.agentId)
  val name = j3.agents.AgentDefinitions.byId(id)?.name ?: id
  val ready = j3.settings.AgentStatesService.getInstance().book.all.value[id]
  val newest: Newest? = j3.settings.AgentVersionsService.getInstance().versions.newest.value[id]
  val program = (ready?.found as? j3.agents.ProgramFound.There)?.program
  return VersionFacts(
    id, name, session?.ranVersion?.value?.let { it.copy(agentId = j3.agents.gateId(it.agentId)) }, session?.agentConnected() == true, session?.liveWork?.value?.live.orEmpty(), ready,
    offerOf(ready?.cli, newest, j3.settings.J3SettingsService.getInstance().values.value.agentVersionLook),
    j3.ui.chat.updatePress(program, name, j3.agents.AGENT_GATE.held(id), j3.settings.AgentUpdatesService.getInstance().refused.value[id]),
    session?.waitsForWork() == true,
  )
}

/** Says something each time that [versionFactsNow] can have changed for a thread with this [session]. */
internal fun versionChanges(session: j3.sessions.ThreadSession?): Flow<Any?> = merge(
  j3.settings.AgentStatesService.getInstance().book.all, j3.settings.AgentVersionsService.getInstance().versions.newest, j3.agents.AGENT_GATE.holds, j3.settings.AgentUpdatesService.getInstance().refused,
  session?.ranVersion ?: emptyFlow(),
  session?.liveWork?.map { it.live.map(LiveEntry::key) }?.distinctUntilChanged() ?: emptyFlow(),
)

private const val VERSION_ROW = "Version"

/** The most of a command's words in the row. */
private const val LABEL_MAX = 60
