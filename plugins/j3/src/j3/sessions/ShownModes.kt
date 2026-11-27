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
)

/** One line of the mode menu. [mode] is null for the line that only says where the agent is: it cannot be picked. */
data class ModeEntry(val label: String, val mode: PermissionMode?)

/** The mode menu of a thread: its lines and the one that is in force. */
data class ShownModes(val entries: List<ModeEntry>, val selected: Int)

/** What the menu says for an agent that told j3 nothing about its modes. */
const val OWN_PERMISSIONS = "Agent's own permissions"

private const val NAME_LIMIT = 40

/** What the menu says for an agent that is in the mode [id] of its own, which j3 did not put it in. */
fun ownModeLabel(id: String?, names: Map<String, String>): String {
  if (id == null) return OWN_PERMISSIONS
  val name = (names[id]?.takeIf { it.isNotBlank() } ?: id).replace(Regex("\\s+"), " ").trim()
  return "Agent's mode: " + if (name.length > NAME_LIMIT) name.take(NAME_LIMIT) + "…" else name
}

/**
 * The mode menu of a thread of [agent] whose thread holds the mode [stored].
 *
 * An agent j3 knows ahead of a session has the modes of its definition. An agent the user added is shown in one of
 * j3's modes only while its session says it is in the matching mode of its own. In every other case the line in
 * force names the agent's own mode, or says that the agent goes by its own permissions, and cannot be picked.
 */
fun shownModes(agent: AgentDefinition?, fallback: List<PermissionMode>, reported: ReportedModes?, stored: PermissionMode): ShownModes {
  if (agent == null || !agent.learnsModes) {
    val modes = agent?.modes ?: fallback
    return ShownModes(modes.map { ModeEntry(it.label, it) }, modes.indexOf(stored).coerceAtLeast(0))
  }
  if (reported == null) {
    // No session yet. A mode the user picked in an earlier session stays on show: it is confirmed, or refused, before
    // a message goes out. The line above it takes it back.
    return if (stored == PermissionMode.SUPERVISED) ShownModes(listOf(ModeEntry(OWN_PERMISSIONS, null)), 0)
    else ShownModes(listOf(ModeEntry(OWN_PERMISSIONS, PermissionMode.SUPERVISED), ModeEntry(stored.label, stored)), 1)
  }
  val offered = PermissionMode.entries.filter { it != PermissionMode.PLAN && it in reported.ids }
  val confirmed = reported.current != null && reported.ids[stored] == reported.current && stored in offered
  val entries = offered.map { ModeEntry(it.label, it) }
  return if (confirmed) ShownModes(entries, offered.indexOf(stored))
  else ShownModes(listOf(ModeEntry(ownModeLabel(reported.current, reported.names), null)) + entries, 0)
}
