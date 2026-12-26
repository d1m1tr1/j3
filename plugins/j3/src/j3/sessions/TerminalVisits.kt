package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.acp.ReadPlace
import j3.agents.acp.SessionRead
import j3.agents.acp.SessionReader
import j3.agents.goesOnInTerminal
import j3.agents.resumeWords
import j3.threads.J3Thread
import j3.threads.TerminalVisit
import j3.threads.ThreadState
import j3.threads.VisitState
import j3.threads.away
import j3.threads.planOfCodex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.sync.Mutex
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/** Why a thread does not go on in a terminal now (#30). */
enum class VisitRefusal {
  /** Its agent works. */
  WORKING,

  /** A question of its agent waits for the user. */
  QUESTION,

  /** Messages wait in its queue. */
  WAITING,

  /** Work of its agent runs in the background. */
  BACKGROUND,

  /** Its agent is being changed, or the new one has taken no message yet. */
  SWITCHING,

  /** It is a review. */
  REVIEW,

  /** Its agent has no conversation yet, or gets a new one with the next message. */
  NO_SESSION,

  /** Codex is in Plan. */
  PLAN,

  /** j3 does not know how the terminal program of its agent goes on with a conversation. */
  AGENT,

  /** It is in a terminal already, or on its way there or back. */
  AWAY,

  /** Its last stay in the terminal is over, and its conversation did not open again. */
  NOT_BACK,

  /** Its folder is gone. */
  FOLDER,

  /** It is settled, archived or being deleted. */
  CLOSED,
}

/** What became of `Continue in Terminal`. */
sealed interface HandOver {
  /** The program runs in the terminal, and the thread waits for its end. */
  data object InTerminal : HandOver
  data class Refused(val why: VisitRefusal) : HandOver

  /** The agent of j3 was not known to be gone in time: nothing was started. */
  data object NotClosed : HandOver

  /** The terminal did not start, for the reason [why] when one is known: the thread is as it was. */
  data class NotStarted(val why: String?) : HandOver

  /** A Stop or a close of the thread came first: nothing was started. */
  data object Ended : HandOver
}

/** What the start of the terminal gave: its program, whose exit code comes with [ended] (null when none ever ran), or [problem]. */
class VisitStart(val ended: Deferred<Int?>?, val problem: String? = null)

/** What a stay in the terminal needs of the world around the session. */
open class VisitLink internal constructor() {
  /** The programs that run in terminals now, by thread. One for the app: a session that is made anew finds the one of its thread. */
  internal class Run(val visitId: String, val before: TerminalVisit?, private val stopped: () -> Boolean = { false }) {
    /** The exit code of the program, or null when none ever ran. */
    val ended = CompletableDeferred<Int?>()

    @Volatile var endAsked = false

    /** Whether the program is not to be launched any more: the user asked for the end of the stay, or a Stop or a close of the thread came since it was prepared. */
    val over: Boolean get() = endAsked || stopped()
  }

  internal val runs = ConcurrentHashMap<String, Run>()

  /** The user ends the stay of [threadId]. Its terminal may not be there yet: whoever starts it asks [launchOver]. */
  internal fun askEnd(threadId: String) { runs[threadId]?.endAsked = true }

  /** Whether the program of [threadId] is not to be launched any more ([Run.over]): asked up to the moment of its launch. For any thread. */
  internal fun launchOver(threadId: String): Boolean = runs[threadId]?.over == true

  /** One return at a time for each thread, whichever of its sessions does it. */
  internal val returning = ConcurrentHashMap<String, Mutex>()

  /** Whether j3 knows how the program of the agent [agentId] goes on with a conversation. */
  internal open fun goes(agentId: String): Boolean = goesOnInTerminal(agentId)

  /** Whether the program of the agent [agentId] can go on with the session [sessionId]. */
  internal open fun canGo(agentId: String, sessionId: String): Boolean = resumeWords(agentId, sessionId) != null

  /** What was said in the session [sessionId] of [agent], in [folder], after the place [after]; all of it without one. Null when it could not be read. */
  internal open suspend fun read(agent: AgentDefinition, sessionId: String, folder: Path, after: ReadPlace?): SessionRead? =
    agent.reads?.let { SessionReader(launch = it).read(sessionId, folder, after) }

  companion object {
    val shared = VisitLink()

    /** The exit code of a program whose end was not told as one. */
    internal const val UNKNOWN_EXIT = -1
  }
}

/** The key of the line that the [visit] leaves in its thread. */
internal fun visitKey(visit: TerminalVisit): String = "visit-${visit.id}"

/**
 * Why [thread] cannot go on in the agent's own terminal program now, by its record; null when it can. [work] is what of
 * its session keeps it: without one, what the record says of its agent. The program itself is not looked for. Not for the UI thread.
 */
internal fun visitRefusal(thread: J3Thread, visits: VisitLink, work: () -> VisitRefusal? = { workOf(thread) }): VisitRefusal? {
  val session = thread.sessionId
  return when {
    thread.state == ThreadState.SETTLED || thread.archivedAt != null -> VisitRefusal.CLOSED
    thread.isReview -> VisitRefusal.REVIEW
    !visits.goes(thread.agentId) -> VisitRefusal.AGENT
    thread.visit?.state == VisitState.CANNOT_RETURN -> VisitRefusal.NOT_BACK
    thread.away -> VisitRefusal.AWAY
    thread.opening -> VisitRefusal.SWITCHING
    else -> work() ?: when {
      // Its agent gets the conversation as text with the next message: what it has now is not the thread's.
      session == null || thread.handoffDue || !visits.canGo(thread.agentId, session) -> VisitRefusal.NO_SESSION
      thread.planOfCodex -> VisitRefusal.PLAN
      !Files.isDirectory(Path.of(thread.workDir)) -> VisitRefusal.FOLDER
      else -> null
    }
  }
}

private fun workOf(thread: J3Thread): VisitRefusal? = when {
  thread.state == ThreadState.WAITING -> VisitRefusal.QUESTION
  thread.state == ThreadState.WORKING -> VisitRefusal.WORKING
  thread.liveWork > 0 -> VisitRefusal.BACKGROUND
  else -> null
}
