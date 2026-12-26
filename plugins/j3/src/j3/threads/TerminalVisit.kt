package j3.threads

import com.intellij.openapi.diagnostic.logger
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import java.io.IOException

/** Where a thread stands that went on in the agent's own terminal program (#30). */
@Serializable
enum class VisitState {
  /** The program runs in a terminal of the thread, or is about to be started there. */
  IN_TERMINAL,

  /** The program is gone, and j3 takes the thread back. Also what a visit is that was not over when j3 closed. */
  RETURNING,

  /** The agent did not open the conversation again: the thread keeps it and offers to try again. */
  CANNOT_RETURN,
}

/**
 * One stay of a thread in the agent's own terminal program: what j3 noted before the program started, for the return.
 * The [id] is that of the visit: what the return adds to the conversation has it, so that nothing is added twice.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class TerminalVisit(
  val id: String,
  val agentId: String,
  /** The agent's own id of the conversation: the program opens it, and the return opens the same one and no other. */
  val sessionId: String,
  /** How far j3 had read the agent's record: its cursor, and the id of the last message there. Null when it could not be read. */
  val cursor: String? = null,
  val lastMessageId: String? = null,
  /** The commit of the snapshot of the folder before the visit; null for a folder without snapshots. */
  val checkpoint: String? = null,
  val startedAt: Long = 0,
  /** A state that this version does not know is a return: j3 never holds a thread for a terminal that it does not know of. */
  @EncodeDefault val state: VisitState = VisitState.RETURNING,
  /** When the program ended; null while it runs, and when j3 was closed before it saw the end. */
  val endedAt: Long? = null,
)

/**
 * Notes that the thread [threadId] goes on in a terminal. True only when it is on the disk: the program is started
 * after that. False, and nothing is noted, when the thread is gone, has a visit already, or talks to another session
 * by now, and when the disk refuses.
 */
fun ThreadStore.beginVisit(threadId: String, visit: TerminalVisit): Boolean =
  changeVisit(threadId, flushed = true) { thread ->
    if (thread.visit != null || thread.agentId != visit.agentId || thread.sessionId != visit.sessionId) null
    else thread.copy(visit = visit.copy(state = VisitState.IN_TERMINAL, endedAt = null))
  }

/** The program of the visit is gone, at [at], or the return is tried again. The first end that is said counts. Whether that changed anything. */
fun ThreadStore.visitReturns(threadId: String, visitId: String, at: Long): Boolean = changeVisit(threadId) { thread ->
  thread.visit?.takeIf { it.id == visitId && it.state != VisitState.RETURNING }?.let { thread.copy(visit = it.copy(state = VisitState.RETURNING, endedAt = it.endedAt ?: at)) }
}

/** The agent did not open the conversation of the visit again. Whether that changed anything. */
fun ThreadStore.visitCannotReturn(threadId: String, visitId: String): Boolean = changeVisit(threadId) { thread ->
  thread.visit?.takeIf { it.id == visitId && it.state == VisitState.RETURNING }?.let { thread.copy(visit = it.copy(state = VisitState.CANNOT_RETURN)) }
}

/** The visit is over: the thread is j3's again, [also] changed in the same write. False when it was over already. */
fun ThreadStore.endVisit(threadId: String, visitId: String, also: (J3Thread) -> J3Thread = { it }): Boolean = changeVisit(threadId) { thread ->
  if (thread.visit?.id == visitId) also(thread).copy(visit = null) else null
}

/** The thread as a start of j3 finds it: no terminal outlives j3, so a visit that is not over is a return. */
internal fun J3Thread.visitAfterStart(): J3Thread =
  if (visit == null || visit.state == VisitState.RETURNING) this else copy(visit = visit.copy(state = VisitState.RETURNING))

/**
 * Whether [change] gave the thread another record; null from it changes nothing. With [flushed] a disk that refuses
 * leaves the thread as it was. Without it the running app has the change, and the file gets it with the next one.
 */
private fun ThreadStore.changeVisit(threadId: String, flushed: Boolean = false, change: (J3Thread) -> J3Thread?): Boolean {
  var changed = false
  val apply = { thread: J3Thread -> change(thread)?.also { changed = true } ?: thread }
  try {
    if (flushed) updateFlushed(threadId, apply) else update(threadId, apply)
  }
  catch (e: IOException) {
    logger<TerminalVisit>().warn("j3: the visit of the thread $threadId in the terminal was not written", e)
    if (flushed) return false
  }
  catch (e: IllegalStateException) {
    // It was deleted, maybe in this moment: there is nothing to note.
    if (get(threadId) == null) return false
    throw e
  }
  return changed
}
