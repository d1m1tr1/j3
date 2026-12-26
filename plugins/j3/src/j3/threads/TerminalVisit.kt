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

  /** The program is gone, and j3 takes the thread back. Also what a visit is whose program ran when j3 closed. */
  RETURNING,

  /** The thread is j3's again, and its line is written. The next message opens the conversation of the visit, and no new one. */
  BACK,

  /** The agent did not open the conversation again: the thread keeps it and offers to try again. */
  CANNOT_RETURN;

  /** Whether no message goes to the agent meanwhile. */
  val holds: Boolean get() = this != BACK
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
  /** The number of the snapshot of the folder before the visit; null for a folder without snapshots. */
  val checkpoint: Int? = null,
  val startedAt: Long = 0,
  /** A state that this version does not know is a return: j3 never holds a thread for a terminal that it does not know of. */
  @EncodeDefault val state: VisitState = VisitState.RETURNING,
  /** When the program ended; null while it runs, and when j3 was closed before it saw the end. */
  val endedAt: Long? = null,
  /** With [VisitState.CANNOT_RETURN]: another program has the conversation open. */
  val elsewhere: Boolean = false,
)

/** Whether the thread is of Codex and in Plan: the program would not start in it. */
internal val J3Thread.planOfCodex: Boolean get() = agentId.startsWith("codex") && permissionMode == j3.permissions.PermissionMode.PLAN

/** Whether the thread is in a terminal, or on its way back: no agent of j3's gets anything. */
val J3Thread.away: Boolean get() = visit?.state?.holds == true

/** What was said in the terminal, as one text to search in: a match is at the line of the stay. Null when nothing was read back. */
val TranscriptItem.Visit.said: String? get() = messages.joinToString("\n\n") { it.text }.ifEmpty { null }

/** The key of the message number [n] of the stay [visit], for whoever reads its messages one by one. */
internal fun saidKey(visit: TranscriptItem.Visit, n: Int): String = "${visit.key}-$n"

/**
 * [items] for whoever reads the conversation as a whole: what was said in the terminal stands as messages of the user
 * and of the agent, in place of the line of the stay, each through [mask] as a whole. The very list when there is no such line.
 */
fun withTerminalMessages(items: List<TranscriptItem>, mask: (String) -> String = { it }): List<TranscriptItem> {
  if (items.none { it is TranscriptItem.Visit }) return items
  return items.flatMap { item ->
    if (item !is TranscriptItem.Visit) listOf(item)
    else item.messages.mapIndexed { n, message ->
      val key = saidKey(item, n)
      if (message.user) TranscriptItem.UserMessage(key, mask(message.text)) else TranscriptItem.AgentMessage(key, mask(message.text))
    }
  }
}

/**
 * Notes that the thread [threadId] goes on in a terminal. True only when it is on the disk: the program is started
 * after that. False, and nothing is noted, when the thread is gone, has a visit already, or talks to another session
 * by now, when Codex is in Plan, which its program does not keep, and when the disk refuses.
 */
fun ThreadStore.beginVisit(threadId: String, visit: TerminalVisit): Boolean =
  changeVisit(threadId, flushed = true) { thread ->
    if (thread.away || thread.agentId != visit.agentId || thread.sessionId != visit.sessionId || thread.planOfCodex) null
    else thread.copy(visit = visit.copy(state = VisitState.IN_TERMINAL, endedAt = null, elsewhere = false))
  }

/** The program of the visit is gone, at [at]. The first end that is said counts. Whether that changed anything. */
fun ThreadStore.visitReturns(threadId: String, visitId: String, at: Long): Boolean = changeVisit(threadId) { thread ->
  thread.visit?.takeIf { it.id == visitId && it.state == VisitState.IN_TERMINAL }?.let { thread.copy(visit = it.copy(state = VisitState.RETURNING, endedAt = at)) }
}

/** The thread is j3's again after its return, or the user tries again to open its conversation. Whether that changed anything. */
fun ThreadStore.visitBack(threadId: String, visitId: String): Boolean = changeVisit(threadId) { thread ->
  thread.visit?.takeIf { it.id == visitId && (it.state == VisitState.RETURNING || it.state == VisitState.CANNOT_RETURN) }
    ?.let { thread.copy(visit = it.copy(state = VisitState.BACK, elsewhere = false)) }
}

/** The agent did not open the conversation of the visit again; [elsewhere]: another program has it. Whether that changed anything. */
fun ThreadStore.visitCannotReturn(threadId: String, visitId: String, elsewhere: Boolean = false): Boolean = changeVisit(threadId) { thread ->
  thread.visit?.takeIf { it.id == visitId && it.state == VisitState.BACK }?.let { thread.copy(visit = it.copy(state = VisitState.CANNOT_RETURN, elsewhere = elsewhere)) }
}

/** The program of the visit never ran: the thread is as it was, with the visit [before]. */
fun ThreadStore.undoVisit(threadId: String, visitId: String, before: TerminalVisit?): Boolean = changeVisit(threadId) { thread ->
  if (thread.visit?.id == visitId) thread.copy(visit = before) else null
}

/** The user gives the conversation of the visit up: nothing is left of the visit, and [also] is changed in the same write. False, and nothing is changed, when it is over or being tried again. */
fun ThreadStore.endVisit(threadId: String, visitId: String, also: (J3Thread) -> J3Thread = { it }): Boolean = changeVisit(threadId) { thread ->
  if (thread.visit?.id == visitId && thread.visit.state == VisitState.CANNOT_RETURN) also(thread).copy(visit = null) else null
}

/** The thread as a start of j3 finds it: no terminal outlives j3, so one that was in a terminal returns. What waits for the user waits on. */
internal fun J3Thread.visitAfterStart(): J3Thread =
  if (visit?.state != VisitState.IN_TERMINAL) this else copy(visit = visit.copy(state = VisitState.RETURNING))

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
