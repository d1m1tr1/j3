package j3.permissions

import kotlinx.serialization.Serializable

/**
 * How much a thread's agent may do without asking. This is j3's own setting, applied to every permission request the
 * agent sends. Where the agent has a mode of the same meaning it is switched to that mode as well.
 *
 * In [AUTO] and [FULL_ACCESS] the agent's own mode means it sends few or no requests, so there is nothing for j3 to
 * apply its rule to: the agent acts on its own. [warning] is what the user is told about that.
 */
@Serializable
enum class PermissionMode {
  /** The agent reads and proposes a plan, and changes nothing until the user accepts it. Only for agents that have such a mode. */
  PLAN,

  /** Ask for everything. */
  SUPERVISED,

  /** File edits inside the thread's folder go through; everything else asks. */
  AUTO_ACCEPT_EDITS,

  /** The agent's own automatic review decides. Only offered for agents that have one. */
  AUTO,

  /** Everything goes through. */
  FULL_ACCESS,
}

/** What the user must know before picking this mode; null for the modes in which the agent still asks. */
val PermissionMode.warning: String?
  get() = when (this) {
    PermissionMode.PLAN, PermissionMode.SUPERVISED, PermissionMode.AUTO_ACCEPT_EDITS -> null
    PermissionMode.AUTO -> "The agent decides for itself what to ask about."
    PermissionMode.FULL_ACCESS -> "The agent will not ask before changing files or running commands."
  }

/** One line on what the mode lets through, for the place where it is picked. */
val PermissionMode.description: String
  get() = when (this) {
    PermissionMode.PLAN -> "Reads and proposes; changes nothing until you accept"
    PermissionMode.SUPERVISED -> "Asks before every edit and command"
    PermissionMode.AUTO_ACCEPT_EDITS -> "Edits inside this thread's folder go through; commands ask"
    PermissionMode.AUTO -> "The agent reviews its own actions and asks about risky ones"
    PermissionMode.FULL_ACCESS -> "Nothing asks"
  }

val PermissionMode.label: String
  get() = when (this) {
    PermissionMode.PLAN -> "Plan"
    PermissionMode.SUPERVISED -> "Supervised"
    PermissionMode.AUTO_ACCEPT_EDITS -> "Auto-accept edits"
    PermissionMode.AUTO -> "Auto"
    PermissionMode.FULL_ACCESS -> "Full access"
  }
