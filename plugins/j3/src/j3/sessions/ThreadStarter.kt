package j3.sessions

import j3.permissions.PermissionMode
import j3.talk.REFUSED_NO_REPOSITORY
import j3.talk.REFUSED_PROJECT_GONE
import j3.talk.StartAsk
import j3.talk.Started
import j3.talk.Starter
import j3.talk.ThreadFacts
import j3.talk.noSuchAgent
import j3.talk.startAgent
import j3.talk.startedMode
import j3.threads.StartedBy
import j3.threads.ThreadStore
import j3.ui.chat.NewThreadStart
import j3.worktrees.RepositoryRead
import j3.worktrees.WorktreeManager
import java.nio.file.Files
import java.nio.file.Path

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
  private val worktrees: WorktreeManager = WorktreeManager(),
) : Starter {
  override fun start(from: ThreadFacts, ask: StartAsk, mode: PermissionMode): Started {
    val starter = store.get(from.id) ?: return Started.Not(j3.talk.TOOLS_CLOSED)
    val project = from.project.trimEnd('/').ifEmpty { "/" }
    // Looked at the moment of making: a folder moved since the starter began is no place for a thread.
    if (!Files.isDirectory(Path.of(project))) return Started.Not(REFUSED_PROJECT_GONE)
    val (agentId, names) = startAgent(ask.agent, starter.agentId, offered())
    if (agentId == null) return Started.Not(noSuchAgent(names))
    val newMode = startedMode(mode, modesOf(agentId))
    val chosen = defaults(project)
    val wantsWorktree = ask.worktree ?: chosen?.wantsWorktree ?: false
    // Asked of git now. A folder that git could not read keeps the worktree asked for: the first message then says why it was not made.
    val read = if (wantsWorktree) runCatching { worktrees.repositoryRead(project) }.getOrDefault(RepositoryRead.UNREAD) else RepositoryRead.NONE
    if (ask.worktree == true && read == RepositoryRead.NONE) return Started.Not(REFUSED_NO_REPOSITORY)
    val worktree = wantsWorktree && read != RepositoryRead.NONE
    val base = if (!worktree) null else baseOf(project, starter.branch, chosen)
    val sameAgent = agentId == starter.agentId
    val made = store.create(
      project, agentId, starter.modelId.takeIf { sameAgent }, ask.title, wantsWorktree = worktree, effortId = starter.effortId.takeIf { sameAgent },
      permissionMode = newMode, baseBranch = base, modeBeforePlan = PermissionMode.SUPERVISED.takeIf { newMode == PermissionMode.PLAN },
    )
    // Marked before its first message: a start of its own asks the user from its first turn on.
    store.update(made.id) { it.copy(startedBy = StartedBy(from.id, from.title)) }
    val taken = session(made.id)?.deliverFromThread(from, ask.text) {}
    return Started.Made(made.id, made.title, taken = taken != null)
  }

  /** The branch a new worktree starts from: the starter's branch when the repository has it, else the user's default base. */
  private fun baseOf(project: String, starterBranch: String?, chosen: NewThreadStart?): String? {
    starterBranch?.let { if (runCatching { worktrees.branchThere(project, it) }.getOrNull() == true) return it }
    val base = chosen?.baseBranch ?: return null
    return base.takeIf { runCatching { worktrees.branches(project) }.getOrDefault(emptyList()).contains(it) }
  }
}
