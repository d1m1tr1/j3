package j3.sessions

import j3.agents.AgentDefinition
import j3.permissions.PermissionMode
import j3.permissions.label

/**
 * What one session of an agent the user added says about its modes. It belongs to that session: another thread of
 * the same agent has its own.
 */
data class ReportedModes(
  /** The agent's own mode for each j3 permission mode the session has an equivalent of. */
  val ids: Map<PermissionMode, String>,
  /** The agent's own name for each of its modes, by the mode's id. */
  val names: Map<String, String>,
  /** The mode the agent is in, as it last said or as j3 last put it; null when the agent has no modes. */
  val current: String?,
  /** While j3 switches the agent, and [current] is null: the mode that it is leaving. One value says both, so that nobody reads one without the other. */
  val leaving: String? = null,
)

/** Whether the mode [id] of an agent's own acts without asking: `accept-edits`, `auto` or `full`. */
internal fun isAutomaticMode(id: String?): Boolean =
  id?.let { j3.agents.customModeIds(listOf(it)).keys.singleOrNull() } in setOf(PermissionMode.AUTO_ACCEPT_EDITS, PermissionMode.AUTO, PermissionMode.FULL_ACCESS)

/** True when [mode] is Supervised and the agent is in an automatic mode by [reported], or is only leaving one: then no message goes to it. */
internal fun supervisedInAutomaticMode(mode: PermissionMode, reported: ReportedModes?): Boolean = mode == PermissionMode.SUPERVISED && isAutomaticMode(reported?.current ?: reported?.leaving)

/** One line of the mode menu. [mode] is null for the line that only says where the agent is: it cannot be picked. */
data class ModeEntry(
  val label: String, val mode: PermissionMode?,
  /** Why a line that cannot be picked is there: `Antigravity has not said it reviews its own actions`. */
  val note: String? = null,
)

/** The mode menu of a thread: its lines and the one that is in force. */
data class ShownModes(val entries: List<ModeEntry>, val selected: Int)

/** What the menu says for an agent that told j3 nothing about its modes. */
const val OWN_PERMISSIONS = "Agent's own permissions"

private const val NAME_LIMIT = 40

/** What the menu says for an agent that is in a mode of its own that j3 has no word for. */
const val OWN_MODE = "Agent's own mode"

/**
 * What j3 calls the mode [id] of an agent's own: the name the agent gave it, or the id when it is one of the ids
 * j3 knows. Null for any other mode. Its id is the agent's own word, which can be anything, a key too: it is
 * not shown and not written.
 */
fun ownModeName(id: String, names: Map<String, String>): String? {
  val name = (names[id]?.takeIf { it.isNotBlank() } ?: id.takeIf { j3.agents.acp.isKnownMode(it) })?.replace(Regex("\\s+"), " ")?.trim() ?: return null
  return if (name.length > NAME_LIMIT) name.take(NAME_LIMIT) + "…" else name
}

/** The mode [id] of an agent's own in a sentence: `its own mode "Full Auto"`, or `a mode j3 does not know`. */
fun ownModePhrase(id: String, names: Map<String, String>): String = ownModeName(id, names)?.let { "its own mode \"$it\"" } ?: "a mode j3 does not know"

/** What the menu says for an agent that is in the mode [id] of its own, which j3 did not put it in. */
fun ownModeLabel(id: String?, names: Map<String, String>): String {
  if (id == null) return OWN_PERMISSIONS
  return ownModeName(id, names)?.let { "Agent's mode: $it" } ?: OWN_MODE
}

/**
 * The mode menu of a thread of [agent] whose thread holds the mode [stored].
 *
 * An agent j3 knows ahead of a session has the modes of its definition. An agent the user added is shown in one of
 * j3's modes only while its session says it is in the matching mode of its own. In every other case the line in
 * force names the agent's own mode, or says that the agent goes by its own permissions, and cannot be picked.
 */
fun shownModes(
  agent: AgentDefinition?,
  fallback: List<PermissionMode>,
  reported: ReportedModes?,
  stored: PermissionMode,
  known: Set<PermissionMode>? = null,
): ShownModes {
  if (agent == null || !agent.learnsModes) {
    val modes = agent?.modes ?: fallback
    return ShownModes(modes.map { ModeEntry(it.label, it) }, modes.indexOf(stored).coerceAtLeast(0))
  }
  val answered = j3.agents.J3_ANSWERED_MODES
  // Supervised, Auto-accept edits and Full access are j3's own answers: they hold from the first message, for an
  // agent that asks ([answersHold]). Auto needs the agent's own review: offered once a session says the agent has
  // it, greyed until then.
  val hold = answersHold(reported)
  val hasAuto = (reported != null && PermissionMode.AUTO in reported.ids) || (reported == null && known != null && PermissionMode.AUTO in known)
  val offered = PermissionMode.entries.filter {
    (it in answered && (hold || (reported != null && it in reported.ids))) ||
      (it == PermissionMode.AUTO && hasAuto) ||
      (reported != null && it in reported.ids)
  }
  val entries = offered.map { ModeEntry(it.label, it) } +
                listOfNotNull(ModeEntry(PermissionMode.AUTO.label, null, note = "${agent.name} has not said it reviews its own actions").takeIf { !hasAuto && hold })
  val current = reported?.current
  val confirmed = stored in offered && (
    reported == null || hasNoModes(reported) || (current != null && (reported.ids[stored] == current || (stored in answered && reported.ids[PermissionMode.SUPERVISED] == current))))
  if (confirmed) return ShownModes(entries, offered.indexOf(stored))
  // A mode of the agent's own that j3 did not put it in: the line in force says where the agent is.
  return ShownModes(listOf(ModeEntry(ownModeLabel(reported?.current, reported?.names.orEmpty()), null)) + entries, 0)
}

/**
 * Whether j3's own answers ([j3.agents.J3_ANSWERED_MODES]) hold for an agent whose session said [reported] (null: no
 * session yet): an agent that has no modes, or one with an asking mode j3 puts it in. An agent that is only in a
 * mode of its own that does not ask may act unasked: then only its own modes are offered.
 */
fun answersHold(reported: ReportedModes?): Boolean =
  reported == null || hasNoModes(reported) || PermissionMode.SUPERVISED in reported.ids

/** Whether the session said the agent has no modes at all: none j3 knows, none by name, and none it is in. */
fun hasNoModes(reported: ReportedModes): Boolean = reported.ids.isEmpty() && reported.names.isEmpty() && reported.current == null
