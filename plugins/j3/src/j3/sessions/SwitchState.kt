package j3.sessions

import j3.threads.AgentSegment
import j3.threads.J3Thread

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
