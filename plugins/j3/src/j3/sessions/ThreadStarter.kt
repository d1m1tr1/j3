package j3.sessions

import j3.permissions.PermissionMode
import j3.talk.REFUSED_BRANCHES_UNREAD
import j3.talk.REFUSED_NO_REPOSITORY
import j3.talk.START_CHANGED
import j3.talk.START_NOT_MADE
import j3.talk.REFUSED_PROJECT_GONE
import j3.talk.StartAsk
import j3.talk.Started
import j3.talk.Starter
import j3.talk.ThreadFacts
import j3.talk.noSuchAgent
import j3.talk.startAgent
import j3.talk.startedMode
import j3.threads.J3Thread
import j3.threads.StartedBy
import j3.threads.ThreadStore
import j3.ui.chat.NewThreadStart
import j3.worktrees.RepositoryRead
import j3.worktrees.WorktreeManager
import java.nio.file.Files
import java.nio.file.Path

/** What a [ThreadStarter] asks of git. */
interface StartGit {
  fun repositoryRead(folder: String): RepositoryRead

  /** Whether [repository] has the local branch [branch]; null when git could not tell. */
  fun branchThere(repository: String, branch: String): Boolean?

  companion object {
    /** Git as it is on the disk now. */
    val OF_DISK: StartGit = object : StartGit {
      override fun repositoryRead(folder: String): RepositoryRead = WorktreeManager().repositoryRead(folder)
      override fun branchThere(repository: String, branch: String): Boolean? = WorktreeManager().branchThere(repository, branch)
    }
  }
}

/**
 * The [Starter] of the app: makes the thread that a thread's agent starts, in the starter's project, and hands it its
 * first message as a message of the starter's ([TranscriptItem.FromThread][j3.threads.TranscriptItem.FromThread]),
 * never as the user's. [session] gives a thread's session. [offered] gives the agents that the pickers offer now, as
 * id and shown name. [defaults] gives the user's defaults for a new thread in a project, or null for none.
 * [modesOf] gives the modes of an agent. Reads the disk and git: not for the UI thread.
 */
class ThreadStarter(
  private val store: ThreadStore,
  private val session: (String) -> ThreadSession?,
  private val offered: () -> List<Pair<String, String>>,
  private val defaults: (project: String) -> NewThreadStart?,
  private val modesOf: (agentId: String) -> Set<PermissionMode> = { j3.agents.AgentDefinitions.byId(it)?.modes.orEmpty().toSet() },
  private val git: StartGit = StartGit.OF_DISK,
  /** Which program an agent is now, by its id. */
  private val identity: (agentId: String) -> j3.threads.AgentIdentity = { id -> j3.agents.AgentDefinitions.byId(id)?.let(::identityOf)?.copy(id = id) ?: j3.threads.AgentIdentity(id) },
) : Starter {
  override fun start(from: ThreadFacts, ask: StartAsk, mode: PermissionMode, call: j3.talk.StartCall): Started {
    val made = try {
      make(from, ask, mode, call)
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (_: Exception) {
      // Before the thread exists, or in its making: nothing was made, and the count goes back.
      return Started.Not(START_NOT_MADE)
    }
    if (made !is Making) return made as Started
    // A thread not marked as started by an agent would start threads without asking: it gets no first message.
    if (!made.marked) {
      call.notTaken(made.thread.id)
      return Started.Made(made.thread.id, made.thread.title, taken = false)
    }
    return deliver(from, ask, made.thread, made.identity, call)
  }

  /** The thread [made] and whether it was marked as started by an agent. */
  private class Making(val thread: J3Thread, val marked: Boolean, val identity: j3.threads.AgentIdentity)

  /** Hands [made] its first message. From here the thread is made: a failure is a first message not taken, never a start given back. */
  private fun deliver(from: ThreadFacts, ask: StartAsk, made: J3Thread, identity: j3.threads.AgentIdentity, call: j3.talk.StartCall): Started {
    return try {
      // A refusal now, a drop later, and a message held back unsent (the thread settled before its turn) go the same way.
      // Only by the agent that the start was let go for: the user can give the new thread another one at once.
      val session = session(made.id)
      val taken = session?.whileAgentIs(identity) {
        session.deliverFromThread(from, ask.text, onDropped = { call.notTaken(made.id) }, onHeld = { call.notTaken(made.id) })
      }?.value
      if (taken == null) call.notTaken(made.id)
      Started.Made(made.id, made.title, taken = taken != null)
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (_: Exception) {
      call.notTaken(made.id)
      Started.Made(made.id, made.title, taken = false)
    }
  }

  override fun foresee(from: ThreadFacts, ask: StartAsk, mode: PermissionMode): j3.talk.Foreseen {
    val plan = try {
      plan(from, ask, mode)
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (_: Exception) {
      return j3.talk.Foreseen.Not(START_NOT_MADE)
    }
    if (plan is Started.Not) return j3.talk.Foreseen.Not(plan.reason)
    plan as Plan
    return j3.talk.Foreseen.Would(
      plan.agentName, plan.agentId, j3.talk.startPlace(plan.project, plan.worktree, plan.base.branch), plan.mode,
      ask.copy(agent = plan.agentId, worktree = plan.worktree, base = plan.base.branch, mode = plan.mode, agentIs = plan.identity),
    )
  }

  /** What a start of [ask] makes, read now: the agent, the mode, the folder and the worktree with its base. */
  private class Plan(val starter: J3Thread, val project: String, val agentId: String, val agentName: String, val mode: PermissionMode, val worktree: Boolean, val base: Base, val identity: j3.threads.AgentIdentity)

  /** The [Plan] of a start, or the [Started.Not] of why there is none. Reads the disk and git; makes nothing. */
  private fun plan(from: ThreadFacts, ask: StartAsk, mode: PermissionMode): Any {
    val starter = store.get(from.id) ?: return Started.Not(j3.talk.TOOLS_CLOSED)
    val project = from.project.trimEnd('/').ifEmpty { "/" }
    // Looked at the moment of making: a folder moved since the starter began is no place for a thread.
    if (!Files.isDirectory(Path.of(project))) return Started.Not(REFUSED_PROJECT_GONE)
    val agents = offered()
    val (agentId, names) = startAgent(ask.agent, starter.agentId, agents)
    if (agentId == null) return Started.Not(noSuchAgent(names))
    val agentIs = identity(agentId)
    // The same name for another program: not what the card said.
    if (ask.agentIs != null && ask.agentIs != agentIs) return Started.Not(START_CHANGED)
    val newMode = startedMode(mode, modesOf(agentId))
    // A start that a card showed ([StartAsk.mode] pinned) makes what the card said, or nothing.
    val pinned = ask.mode != null
    if (pinned && newMode != ask.mode) return Started.Not(START_CHANGED)
    val chosen = defaults(project)
    val wantsWorktree = ask.worktree ?: chosen?.wantsWorktree ?: false
    // Asked of git now. A folder that git could not read keeps the worktree asked for: the first message then says why it was not made.
    val read = if (wantsWorktree) runCatching { git.repositoryRead(project) }.getOrDefault(RepositoryRead.UNREAD) else RepositoryRead.NONE
    if (ask.worktree == true && read == RepositoryRead.NONE) return Started.Not(REFUSED_NO_REPOSITORY)
    val worktree = wantsWorktree && read != RepositoryRead.NONE
    val base = when {
      !worktree -> Base(null)
      !pinned || ask.base == null -> if (pinned) Base(null) else baseOf(project, starter.branch, chosen)
      // The card's base is gone, or git cannot tell: not what the card said.
      runCatching { git.branchThere(project, ask.base) }.getOrNull() == true -> Base(ask.base)
      else -> return Started.Not(START_CHANGED)
    }
    // A branch git could not tell of is not taken for "no such branch": the worktree would start somewhere else.
    if (base.unread) return Started.Not(REFUSED_BRANCHES_UNREAD)
    return Plan(starter, project, agentId, agents.firstOrNull { it.first == agentId }?.second ?: agentId, newMode, worktree, base, agentIs)
  }

  /** The [Making] of the thread, or the [Started.Not] of why there is none. */
  private fun make(from: ThreadFacts, ask: StartAsk, mode: PermissionMode, call: j3.talk.StartCall): Any {
    val plan = plan(from, ask, mode)
    if (plan !is Plan) return plan
    val starter = plan.starter
    val agentId = plan.agentId
    val newMode = plan.mode
    val sameAgent = agentId == starter.agentId
    // The socket is asked, and the thread made and marked, in one step: a call over a socket opened anew makes nothing.
    return call.ifLive {
      // The starter is looked at last in the store's own step: a mode written meanwhile is seen, or comes after.
      val (made, refusal) = store.createIf(
        from.id, call::lastLook,
        plan.project, agentId, starter.modelId.takeIf { sameAgent }, ask.title, wantsWorktree = plan.worktree, effortId = starter.effortId.takeIf { sameAgent },
        permissionMode = newMode, baseBranch = plan.base.branch, modeBeforePlan = PermissionMode.SUPERVISED.takeIf { newMode == PermissionMode.PLAN },
      )
      if (made == null) return@ifLive Started.Not(refusal ?: START_NOT_MADE)
      // Marked before its first message: a start of its own asks the user from its first turn on. A failure here
      // leaves the thread made: it is a first message not taken.
      val marked = try {
        // A model that only the starter had is sent as it was there: the agent decides.
        store.update(made.id) { it.copy(startedBy = StartedBy(from.id, from.title), modelUnlisted = sameAgent && starter.modelUnlisted) }
        true
      }
      catch (_: Exception) {
        false
      }
      Making(made, marked, plan.identity)
    } ?: Started.Not(j3.talk.TOOLS_CLOSED)
  }

  /** The base of a new worktree: a [branch] or none; [unread] when git could not tell. */
  private data class Base(val branch: String?, val unread: Boolean = false)

  /**
   * The branch a new worktree starts from: the starter's branch when the repository has it, else the user's default
   * base when the repository has it, else none (where the checkout is). Unread when git could not tell of either.
   */
  private fun baseOf(project: String, starterBranch: String?, chosen: NewThreadStart?): Base {
    for (branch in listOfNotNull(starterBranch, chosen?.baseBranch)) {
      when (runCatching { git.branchThere(project, branch) }.getOrNull()) {
        true -> return Base(branch)
        false -> {}
        null -> return Base(null, unread = true)
      }
    }
    return Base(null)
  }
}
