package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.KnownModels
import j3.permissions.PermissionMode
import j3.threads.AgentIdentity
import j3.threads.AgentSegment
import j3.threads.J3Thread
import j3.threads.LimitedState
import j3.threads.PreviousAgent
import j3.threads.TurnOutcome

/*
 * What a change of agent makes of a thread. Each function is pure and is applied in one update of the store. Each asks
 * for the segment it is about: done twice, or for a segment that is over, it changes nothing.
 */

/**
 * [thread] after something went to the agent of segment [segment]: there is no free way back any more. The segment of
 * the agent before is closed, once.
 */
internal fun reached(thread: J3Thread, segment: Int): J3Thread {
  val before = thread.previous
  if (thread.segment != segment || before == null) return thread
  val closed = if (thread.segments.any { it.number == before.segment }) thread.segments
               else thread.segments + AgentSegment(before.segment, before.agent, before.agentName, before.usage)
  return thread.copy(previous = null, segments = closed)
}

/**
 * [thread] after the agent of segment [segment] worked on a message of the user. With [carried] the message had all
 * that was due with it: the conversation, whose [attempt] this was, or nothing because none was due. Without it the
 * conversation stays due: a command of the agent's own cannot carry one.
 */
internal fun delivered(thread: J3Thread, segment: Int, carried: Boolean, attempt: String?): J3Thread {
  if (thread.segment != segment) return thread
  val now = reached(thread, segment)
  if (!carried) return now
  val made = now.copy(handoffDue = false, opening = false, handoffIfNew = now.handoffIfNew || segment > 0, handoffSettled = attempt ?: now.handoffSettled)
  return if (made == thread) thread else made
}

/** Which program [agent] is: its id, and for an agent the user added its command too. */
internal fun identityOf(agent: AgentDefinition): AgentIdentity = AgentIdentity(agent.id, agent.custom?.command?.let(KnownModels::fingerprint))

/**
 * [thread], whose agent is [from], after a change to the agent [to] that has it in [mode]. Nothing was sent to [to]
 * yet. The user can go back to the agent that last had the conversation: a second change before that keeps the way back.
 *
 * What belongs to a session or to an agent starts fresh: the session, model and effort, usage, the mode after Plan,
 * the open question, a wait, where the notes are, and all about a limit with the outcome and the problem it left.
 *
 * What is the thread's stays: its id, title, folder, branch, times, label, pin, archive, read state, first prompt,
 * line counts, reviews, pull request, messages with other threads, who started it and the conversation it still
 * continues; [J3Thread.checkedBy], the last answer, and an outcome DONE, FAILED or STOPPED with its problem and
 * subagents, which are facts of the last turn. [J3Thread.live] is the live work's own to write.
 */
internal fun switched(
  thread: J3Thread, from: AgentDefinition, to: AgentDefinition, mode: PermissionMode,
  secrets: Collection<String>, nextTitleNumber: () -> Long,
): J3Thread {
  val limited = thread.outcome == TurnOutcome.LIMITED
  // A mode that the user picked since the last change is what they want in this thread, also after a return.
  val back = thread.previous?.let { before ->
    if (thread.permissionMode == before.switchedMode) before.copy(switchedMode = mode)
    else before.copy(switchedMode = mode, permissionMode = thread.permissionMode, modeBeforePlan = thread.modeBeforePlan)
  } ?: PreviousAgent(
    // The program that the user confirmed: Settings can have another one under its id by now, and that is no way back.
    agent = (thread.openingAs ?: identityOf(from)).copy(id = thread.agentId), agentName = from.name, segment = thread.segment, sessionId = thread.sessionId,
    modelId = thread.modelId, modelUnlisted = thread.modelUnlisted, effortId = thread.effortId,
    permissionMode = thread.permissionMode, modeBeforePlan = thread.modeBeforePlan, switchedMode = mode,
    usage = thread.usage, handoffDue = thread.handoffDue,
    limited = if (limited) LimitedState(thread.limitedUntil, thread.limitDismissed, thread.problem) else null,
    nameToSend = thread.nameToSend,
  )
  return fresh(thread).copy(
    agentId = to.id, segment = thread.segment + 1, previous = back, handoffDue = true, opening = true, openingAs = identityOf(to), handoffIfNew = false, agentStandIn = false,
    permissionMode = mode, modeBeforePlan = null,
    outcome = if (limited) null else thread.outcome, problem = if (limited) null else thread.problem,
    nameToSend = j3.threads.nameFor(thread, secrets)?.let { j3.threads.NameToSend(it, nextTitleNumber(), thread.title) },
  )
}

/**
 * [thread] after the user confirmed [to], another program under the id of its agent, in [mode]. A segment of its own:
 * the session, the model and what the user allowed were the other program's. There is no way back to a command that is
 * gone from Settings; the way back to another agent stays while nothing was sent.
 */
internal fun renewed(
  thread: J3Thread, to: AgentDefinition, mode: PermissionMode,
  secrets: Collection<String>, nextTitleNumber: () -> Long,
): J3Thread {
  if (thread.opening) return thread.copy(
    segment = thread.segment + 1, openingAs = identityOf(to), sessionId = null, usage = thread.usage?.afterSession(), modelId = null, modelUnlisted = false, effortId = null,
    permissionMode = mode, modeBeforePlan = if (mode == thread.permissionMode) thread.modeBeforePlan else null,
  )
  val next = switched(thread, to, to, mode, secrets, nextTitleNumber)
  return reached(next, next.segment)
}

/**
 * [thread] after its agent's session ended for good, as after a rewind: the next message starts a new session and
 * carries the conversation. The session of the agent before a change that waits knows what the rewind hid, and is
 * over too: the way back then carries the visible conversation. [settled] is the newest attempt of a handover so far.
 */
internal fun sessionEnded(
  thread: J3Thread, settled: String?, secrets: Collection<String>, nextTitleNumber: () -> Long,
): J3Thread = thread.copy(
  sessionId = null, handoffDue = true, handoffSettled = settled ?: thread.handoffSettled, usage = thread.usage?.afterSession(),
  previous = thread.previous?.let { it.copy(sessionId = null, handoffDue = true, usage = it.usage?.afterSession()) },
  nameToSend = thread.nameToSend ?: j3.threads.nameFor(thread, secrets)?.let { j3.threads.NameToSend(it, nextTitleNumber(), thread.title) },
)

/** [thread] without what a session, or the agent that had it, left on it. */
private fun fresh(thread: J3Thread): J3Thread = thread.copy(
  sessionId = null, modelId = null, modelUnlisted = false, effortId = null, usage = null,
  limitedUntil = null, continueAt = null, continueAskedAt = null, limitDismissed = false,
  question = false, waitingOn = null, notesTold = false, notesDue = null,
)

/**
 * [thread] after the user went back to the agent before the change, which is [back] now. Its own session goes on. The
 * segment gets a new number: what was meant for the segment before, or for the agent that is left, matches it no more.
 * A mode that the user picked meanwhile stays when [back] has it, and is Supervised when not. The very [thread] when
 * there is no way back.
 */
internal fun returned(thread: J3Thread, back: AgentDefinition): J3Thread {
  val before = thread.previous ?: return thread
  val kept = thread.permissionMode == before.switchedMode
  val mode = (if (kept) before.permissionMode else thread.permissionMode).takeIf { it in back.modes || (kept && back.learnsModes) } ?: PermissionMode.SUPERVISED
  val afterPlan = (if (kept) before.modeBeforePlan else thread.modeBeforePlan)?.takeIf { it in back.modes || back.learnsModes }
  // The limit that ended its last turn is the thread's state again, unless a later turn ended in another way.
  val limited = before.limited?.takeIf { thread.outcome == null }
  // Such an agent is started by the user's message alone, and only as the program that the user confirmed.
  val opens = before.handoffDue && thread.segments.isNotEmpty()
  return fresh(thread).copy(
    agentId = before.agent.id, segment = thread.segment + 1, previous = null, sessionId = before.sessionId,
    modelId = before.modelId, modelUnlisted = before.modelUnlisted, effortId = before.effortId, usage = before.usage,
    permissionMode = mode, modeBeforePlan = afterPlan,
    // Its own agent that still waits for the conversation starts with the user's message alone, as before the change.
    handoffDue = before.handoffDue, opening = opens, openingAs = identityOf(back), handoffIfNew = true,
    // Keep whichever pending title is newer so a rename made while switched away reaches the original session too.
    nameToSend = listOfNotNull(before.nameToSend, thread.nameToSend).maxByOrNull { it.number },
    outcome = if (limited != null) TurnOutcome.LIMITED else thread.outcome, problem = if (limited != null) limited.problem else thread.problem,
    limitedUntil = limited?.limitedUntil, limitDismissed = limited?.limitDismissed == true,
  )
}
