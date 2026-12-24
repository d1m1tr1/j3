package j3.sessions

import j3.agents.compareVersions

/*
 * Whether the agent of a thread makes room for another version of its program (spec 2026-12-23, "Admission and
 * restart"). What is not certain keeps the agent: it takes the message then.
 */

/** What an agent of a thread was started with: the [version] of its program (null: not read), and whether it said that it can take up a session. */
data class RanVersion(val agentId: String, val version: String?, val canResume: Boolean)

/** The [model] that the user typed and the agent [agentId] refused, as the thread names it, and what the agent [runs] instead (null: not known). */
data class RefusedModel(val agentId: String, val model: String, val runs: String?)

/** What the decision needs, as it is at one moment. */
data class RestartFacts(
  /** The version that the agent was started with, and the one that is installed now; null for one that could not be read. */
  val running: String?, val installed: String?,
  /** j3 starts the installed one: it is not too old. */
  val accepted: Boolean,
  /** The agent said that it can take up a session. */
  val canResume: Boolean,
  /** How many commands and subagents live, also those that are being stopped. */
  val live: Int,
  /**
   * A turn of the agent's own is open, waits or is due; a start or a report of a subagent waits for its other half; a
   * task is followed that has no end yet; a Done is not written yet.
   */
  val unsettled: Boolean,
  /** The message is the user's own, and it is no [command] of the agent: only such a one can carry the conversation. */
  val fromUser: Boolean, val command: Boolean,
)

/** Both versions are known, and they are not the same. A lower one is another one too. */
fun anotherVersion(running: String?, installed: String?): Boolean =
  running != null && installed != null && compareVersions(running, installed).let { it != null && it != 0 }

fun restartsForVersion(facts: RestartFacts): Boolean =
  anotherVersion(facts.running, facts.installed) && facts.accepted && facts.canResume && facts.live == 0 && !facts.unsettled && facts.fromUser && !facts.command

/** The steps of a start for a new version at which a test can hold a session. */
internal enum class RestartStep {
  /** A new version is to start, and what decides it is looked at next. */
  MARKED,

  /** The new session can be used, and the thread still has the old one. */
  STORING,

  /** The thread has the new one. */
  STORED,

  /** The agent is the session's, and what it says between turns is listened to next. Of any start. */
  LISTENING,
}
