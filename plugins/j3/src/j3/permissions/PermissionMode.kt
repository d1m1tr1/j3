package j3.permissions

import kotlinx.serialization.Serializable

/**
 * How much a thread's agent may do without asking. This is j3's own setting; where the agent has a mode of the same
 * meaning it is switched to it as well, but j3 applies the rule itself to every request it receives either way.
 */
@Serializable
enum class PermissionMode {
  /** Ask for everything. */
  SUPERVISED,

  /** File edits inside the thread's folder go through; everything else asks. */
  AUTO_ACCEPT_EDITS,

  /** The agent's own automatic review decides. Only offered for agents that have one. */
  AUTO,

  /** Everything goes through. */
  FULL_ACCESS,
}

val PermissionMode.label: String
  get() = when (this) {
    PermissionMode.SUPERVISED -> "Supervised"
    PermissionMode.AUTO_ACCEPT_EDITS -> "Auto-accept edits"
    PermissionMode.AUTO -> "Auto"
    PermissionMode.FULL_ACCESS -> "Full access"
  }
