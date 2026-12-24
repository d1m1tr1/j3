package j3.settings

import j3.agents.AGENT_GATE
import j3.agents.AgentGate
import j3.agents.AgentProbe
import j3.agents.AgentProgramFinder
import j3.agents.Begun
import j3.agents.InstalledProgram
import j3.agents.ProgramChange
import j3.agents.ProgramFound
import j3.agents.gateId
import j3.agents.versionWord

/*
 * The start of an update (spec 2026-12-23, "Update"): it belongs to the program and the version that the user saw. They
 * are looked at once more with the gate closed, and the command starts under the same hold.
 */

/** What the user saw when they pressed: the [program] at its [version] (null: not known), and the version that its place named ([wanted]; null: none known). */
data class UpdateOffer(val agentId: String, val agentName: String, val program: InstalledProgram, val version: String?, val wanted: String? = null)

/** What became of a press of `Update`. */
sealed interface UpdateStart {
  data object Started : UpdateStart

  /** A thread or a one-off request of the agent works, or another update or install of it runs. */
  data object Waits : UpdateStart

  /** A check of the agent did not end. */
  data object Busy : UpdateStart

  /** Another program, or another version of it, is there now. */
  data object Changed : UpdateStart

  /** The user's settings turn its updates off. */
  data object TurnedOff : UpdateStart

  /** Its help lists no update. */
  data object NoCommand : UpdateStart
}

/** What `Update` says under the pointer after a press that did not begin; null when the row or the line says it already. */
internal fun refusedTip(start: UpdateStart?, agentName: String): String? = if (start == UpdateStart.Busy) versionWord("gate.checkRuns", agentName) else null

/** The gate of the agent, closed for the update of an offer that still holds ([hold]), or why it did not begin ([refused]). */
internal class UpdateBegun(val hold: AgentGate.UpdateHold?, val refused: UpdateStart?)

/**
 * Closes the gate for the update of [offer] and looks at its program again with [finder], among the programs of a page
 * of the settings when the offer is of one ([page]; null: the stored ones). With anything but the program that was shown the gate
 * opens again. Whether updates are turned off is read last, right before the command.
 */
internal suspend fun beginUpdate(offer: UpdateOffer, finder: AgentProgramFinder, page: List<AgentProgram>? = null, gate: AgentGate = AGENT_GATE, working: () -> Int): UpdateBegun {
  val hold = when (val begun = gate.begin(ProgramChange.UPDATE, gateId(offer.agentId), working)) {
    Begun.Held -> return UpdateBegun(null, UpdateStart.Waits)
    Begun.Busy -> return UpdateBegun(null, UpdateStart.Busy)
    is Begun.Yes -> begun.hold
  }
  var begins = false
  try {
    val refused = hold.read {
      val now = finder.cli(offer.agentId, page)
      when {
        now?.program == null || now.gone || now.program.path != offer.program.path || now.program.mark.realPath != offer.program.mark.realPath || now.version != offer.version -> UpdateStart.Changed
        !now.updates -> UpdateStart.NoCommand
        // What the look itself started has ended too.
        !hold.isQuiet() -> UpdateStart.Busy
        // Last: the waits before it can be long.
        finder.updatesOff(offer.agentId) != null -> UpdateStart.TurnedOff
        else -> null
      }
    }
    begins = refused == null
    return UpdateBegun(hold.takeIf { begins }, refused)
  }
  finally {
    if (!begins) hold.end()
  }
}

/**
 * The version of the program of [offer] after its command, however that ended; null when it says none. What is
 * installed is noted for all of j3 on the way. To be called under the hold of the update.
 */
internal suspend fun versionAfter(offer: UpdateOffer, finder: AgentProgramFinder): String? {
  // Also after one that failed: a script's file does not change with what it starts.
  finder.versions.forget(offer.agentId)
  val (found, version) = finder.installed(offer.agentId)
  return if ((found as? ProgramFound.There)?.program?.path == offer.program.path) version
         else AgentProbe().version(offer.agentId, finder.environment(offer.program.path), offer.program.path)
}

/** A press of `Update` on [offer] in the thread [threadId], which says how it stands. The facts over the terminal say where the version came from. */
internal fun pressInThread(offer: UpdateOffer, threadId: String) {
  val known = AgentVersionsService.getInstance().versions.newest.value[offer.agentId]?.takeIf { it.program == offer.program.path && it.version != null && it.version == offer.wanted }
  AgentUpdatesService.getInstance().press(null, null, offer, newest = known, threadId = threadId)
}

/** The presses of `Update` in a thread. A test gives its own. */
class UpdatePresses(
  val press: (UpdateOffer, threadId: String) -> Unit = ::pressInThread,
  refused: kotlinx.coroutines.flow.StateFlow<Map<String, UpdateStart>>? = null,
) {
  /** By agent id: why the last press did not begin. */
  val refused: kotlinx.coroutines.flow.StateFlow<Map<String, UpdateStart>> by lazy {
    refused ?: if (com.intellij.openapi.application.ApplicationManager.getApplication() == null) kotlinx.coroutines.flow.MutableStateFlow(emptyMap()) else AgentUpdatesService.getInstance().refused
  }
}
