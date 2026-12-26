package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.acp.ReadPlace
import j3.agents.acp.SessionRead
import j3.agents.acp.SessionReader
import j3.agents.goesOnInTerminal
import j3.agents.resumeWords
import j3.threads.TerminalVisit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.sync.Mutex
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
  internal class Run(val visitId: String, val before: TerminalVisit?) {
    /** The exit code of the program, or null when none ever ran. */
    val ended = CompletableDeferred<Int?>()
  }

  internal val runs = ConcurrentHashMap<String, Run>()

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
