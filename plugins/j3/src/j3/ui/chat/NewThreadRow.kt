package j3.ui.chat

import j3.agents.AgentDefinitions
import j3.permissions.PermissionMode
import j3.threads.J3Thread
import j3.threads.Scratch
import j3.ui.ProjectChoice
import j3.ui.SCRATCH_PROJECT
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** Where a thread works and who answers, as the first line of the form of an empty thread offers it ([WhereLine]). */
data class NewThreadChoices(
  /** The switcher's projects without "All projects", then "No project" (path [SCRATCH_PROJECT]). */
  val projects: List<ProjectChoice>,
  /** The thread's project: its path, or [SCRATCH_PROJECT]. */
  val project: String?,
  val canWorktree: Boolean,
  val worktree: Boolean,
  val baseBranches: List<String>,
  /** Null for where the checkout is. */
  val baseBranch: String?,
  /** Id and name of every agent. */
  val agents: List<Pair<String, String>>,
  val agentId: String,
  /** True once the thread has a message: nothing in the row can be changed any more. */
  val locked: Boolean,
  /** The branch the checkout is on, for `on main`; null when it is on none or was not read. */
  val checkoutBranch: String? = null,
  /** Git could not be read in the folder: whether it is a repository is not known, and no place is on offer until it is. */
  val gitUnread: Boolean = false,
  /** Git could not be read because this computer has none. */
  val gitMissing: Boolean = false,
  /** The checkout of a repository is on no branch: no worktree is offered from it, and no branch is promised. */
  val detached: Boolean = false,
  /** The model the agent last reported before a choice. This can change when the agent starts. */
  val lastReportedModel: String? = null,
)

const val DETACHED_TIP = "Check out a branch first: this checkout is on no branch"
const val WORKTREE_TIP = "The agent works in a worktree of its own, on a new branch"

/** Whether `New worktree` can be pressed in [row], and what its tooltip says. */
fun worktreeHalf(row: NewThreadChoices): Pair<Boolean, String> = if (row.detached) false to DETACHED_TIP else true to WORKTREE_TIP

/**
 * Whether the checkout of a folder is on no branch: a repository that was read ([unread] is false), of which git
 * itself said so ([onNoBranch], null when it could not say). A read that failed is not "on no branch".
 */
fun isDetached(isRepository: Boolean, unread: Boolean, onNoBranch: Boolean?): Boolean = isRepository && !unread && onNoBranch == true

/** What the place part of the row is: nothing (no project), the words `this folder`, the two fixed choices, a wait for a clone, or a git that could not be read. */
enum class PlaceKind { NONE, THIS_FOLDER, CHOICE, CLONING, UNREAD, NO_GIT }

/** The place part of the row: its [kind]; for This checkout the branch it is [on]; for New worktree [from] and the base branch. */
data class PlaceParts(val kind: PlaceKind, val on: String? = null, val from: Boolean = false)

/** The place part for [row], as the boards of `docs/design/2026-11-30-project-added/` draw it. */
fun placeParts(row: NewThreadChoices, cloning: Boolean): PlaceParts = when {
  cloning -> PlaceParts(PlaceKind.CLONING)
  row.project == SCRATCH_PROJECT -> PlaceParts(PlaceKind.NONE)
  row.gitUnread -> PlaceParts(if (row.gitMissing) PlaceKind.NO_GIT else PlaceKind.UNREAD)
  !row.canWorktree -> PlaceParts(PlaceKind.THIS_FOLDER)
  row.worktree -> PlaceParts(PlaceKind.CHOICE, from = true)
  else -> PlaceParts(PlaceKind.CHOICE, on = row.checkoutBranch)
}

const val NO_PROJECT = "No project"
const val THIS_CHECKOUT = "This checkout"
const val NEW_WORKTREE = "New worktree"

/**
 * The row for [thread]. [projects] is the switcher's list (`j3.ui.projectChoices`); [isRepository] and [branches] are
 * about the thread's project folder. A worktree is on offer only for a repository. [scratch] says the thread has no
 * project; its default asks the file system, so a caller on the UI thread passes what it worked out before.
 */
fun newThreadChoices(
  thread: J3Thread, hasMessages: Boolean, projects: List<ProjectChoice>, isRepository: Boolean, branches: List<String>,
  scratch: Boolean = Scratch.isScratch(thread.projectPath),
  agents: List<Pair<String, String>> = AgentDefinitions.all().map { it.id to it.name },
  detached: Boolean = false,
): NewThreadChoices {
  val own = thread.projectPath.trimEnd('/').ifEmpty { "/" }
  val listed = projects.filter { it.path != null && it.path != SCRATCH_PROJECT }
  val withOwn = if (scratch || listed.any { it.path == own }) listed
                else (listed + ProjectChoice(own, own.substringAfterLast('/').ifEmpty { own }, 0)).sortedBy { it.name.lowercase() }
  val canWorktree = !scratch && isRepository
  // From a checkout that is on no branch no worktree is made: the row is This checkout, whatever the thread asked for.
  val worktree = canWorktree && !detached && thread.wantsWorktree
  return NewThreadChoices(
    projects = withOwn + ProjectChoice(SCRATCH_PROJECT, NO_PROJECT, projects.firstOrNull { it.path == SCRATCH_PROJECT }?.threads ?: 0),
    project = if (scratch) SCRATCH_PROJECT else own,
    canWorktree = canWorktree,
    worktree = worktree,
    baseBranches = if (canWorktree) branches else emptyList(),
    baseBranch = thread.baseBranch?.takeIf { worktree && it in branches },
    agents = agents,
    agentId = thread.agentId,
    locked = hasMessages,
    detached = canWorktree && detached,
  )
}

/** The row once nothing in it can be changed: `app · New worktree from release · Claude Code`. */
fun lockedRowText(row: NewThreadChoices): String = listOfNotNull(
  row.projects.firstOrNull { it.path == row.project }?.name,
  when {
    !row.canWorktree -> null
    !row.worktree -> THIS_CHECKOUT
    row.baseBranch != null -> "$NEW_WORKTREE from ${row.baseBranch}"
    else -> NEW_WORKTREE
  },
  row.agents.firstOrNull { it.first == row.agentId }?.second,
).joinToString(" · ")

/** What a thread made with "New" starts with. [project] is null for no project: the thread gets a folder of its own. */
data class NewThreadStart(
  val project: String?, val agentId: String, val wantsWorktree: Boolean, val baseBranch: String?,
  val modelId: String? = null, val effortId: String? = null, val permissionMode: PermissionMode = PermissionMode.SUPERVISED,
  /** For a thread that starts in Plan mode: the mode it goes on with after the plan. */
  val modeBeforePlan: PermissionMode? = null,
  /** False when [agentId] only stands in: nobody chose an agent, and none that is on can run. */
  val agentChosen: Boolean = true,
)

/** A specific filter wins. In All projects, use the visible thread before the last created thread. */
internal fun newThreadProject(
  filter: String?, visibleThreadId: String?, threads: List<J3Thread>, isScratch: (String) -> Boolean = Scratch::isScratch,
): String? {
  if (filter != null || visibleThreadId == null) return filter
  val project = threads.firstOrNull { it.id == visibleThreadId }?.projectPath ?: return null
  return if (isScratch(project)) SCRATCH_PROJECT else project
}

/**
 * The project is the one in front in the switcher ([inFront]: a path, [SCRATCH_PROJECT], or null for "All projects"),
 * else the last thread's, else none. The rest is what the settings choose ([chosen]), and where they choose nothing
 * what the last thread had: its agent, and a worktree when the last thread on the same project asked for one. The
 * base branch is taken over only when the user picked it for that thread. The
 * model and effort of the settings are of the agent of the settings and go with no other. A mode the agent does not
 * have ([modesOf]) gives Supervised. A start in Plan mode ([j3.settings.NewThreadDefaults.startInPlan]) is the mode
 * Plan with the chosen mode kept for after it.
 *
 * With no agent chosen and no thread that had one it is the first one, in the order of the list, that is accepted by what is
 * known of each ([ready]) and not turned off ([hidden]). An agent that was chosen stays, also when it is missing.
 */
fun newThreadDefaults(
  threads: List<J3Thread>, inFront: String?, agentIds: Set<String>, isScratch: (String) -> Boolean = Scratch::isScratch,
  chosen: j3.settings.NewThreadDefaults = j3.settings.NewThreadDefaults(),
  modesOf: (agentId: String) -> List<PermissionMode> = { AgentDefinitions.byId(it)?.modes.orEmpty() },
  ready: Map<String, j3.agents.Readiness> = emptyMap(), hidden: Set<String> = emptySet(),
): NewThreadStart {
  val wanted = j3.settings.migrated(chosen)
  val last = threads.maxByOrNull { it.createdAt }
  val asChosen = wanted.agentId?.takeIf { it in agentIds }
  val listed = AgentDefinitions.all().map { it.id }.filter { it in agentIds }
  val picked = asChosen ?: last?.takeIf { !it.agentStandIn }?.agentId?.takeIf { it in agentIds } ?: firstAccepted(listed, ready, hidden)
  val agent = picked ?: listed.first()
  val lastProject = last?.projectPath?.trimEnd('/')?.takeIf { !isScratch(it) }
  val project = when (inFront) {
    SCRATCH_PROJECT -> null
    null -> lastProject
    else -> inFront.trimEnd('/')
  }
  val same = project != null && project == lastProject && last?.wantsWorktree == true
  val worktree = project != null && (wanted.worktree ?: same)
  val modes = modesOf(agent)
  // An agent without an Auto of its own starts in Auto-accept edits; any other mode it lacks gives Supervised.
  val mode = wanted.permissionMode.takeIf { it in modes }
             ?: PermissionMode.AUTO_ACCEPT_EDITS.takeIf { wanted.permissionMode == PermissionMode.AUTO && it in modes }
             ?: PermissionMode.SUPERVISED
  // Start in Plan mode only with an agent that has it; the chosen mode is the one it goes on with after the plan.
  val plan = wanted.startInPlan && PermissionMode.PLAN in modes
  return NewThreadStart(
    project, agent, worktree, if (worktree && same) last?.baseBranch?.takeIf { !last.baseRecorded } else null,
    modelId = wanted.modelId.takeIf { asChosen != null }, effortId = wanted.effortId.takeIf { asChosen != null },
    permissionMode = if (plan) PermissionMode.PLAN else mode, modeBeforePlan = mode.takeIf { plan }, agentChosen = picked != null,
  )
}

/** The agents of [listed] that are the user's to run and not turned off, in their order. */
private fun thoseOn(listed: List<String>, hidden: Set<String>): List<String> = listed.filter { it !in hidden && it != AgentDefinitions.replay.id }

/** The first agent of [listed], in their order, that is accepted and that the user did not turn off; null for none. */
internal fun firstAccepted(listed: List<String>, ready: Map<String, j3.agents.Readiness>, hidden: Set<String>): String? = thoseOn(listed, hidden).firstOrNull { isAccepted(ready[it]) }

/** Whether [ready] tells the first accepted agent of [listed]: each one before it was looked at, and so was it; or all were. */
internal fun firstIsKnown(listed: List<String>, ready: Map<String, j3.agents.Readiness>, hidden: Set<String>): Boolean {
  for (id in thoseOn(listed, hidden)) {
    val known = ready[id] ?: return false
    // Its program was found, and whether it is an agent is still asked.
    if (known.state == j3.agents.ReadyState.NOT_CHECKED || (known.state == j3.agents.ReadyState.CHECKED && known.check == null)) return false
    if (isAccepted(known)) return true
  }
  return true
}

/** Whether the agent was looked for, and is there with a version that j3 takes and as an agent. Whether it is signed in does not count. */
private fun isAccepted(ready: j3.agents.Readiness?): Boolean =
  ready?.state == j3.agents.ReadyState.CHECKED && j3.settings.canStart(ready) && ready.check?.let { j3.agents.handshakeFailed(it) } != true

/**
 * [newThreadDefaults] by the settings, once their file was read, and by what j3 knows of the agents. While nothing was
 * ever chosen the agents are looked for first, for some seconds at most. Not on the UI thread.
 */
suspend fun newThreadStart(threads: List<J3Thread>, inFront: String?): NewThreadStart {
  // Once the settings file was read: a thread must not start on the defaults by accident.
  val values = j3.settings.J3SettingsService.getInstance().loadedValues()
  val states = j3.settings.AgentStatesService.getInstance()
  val ids = AgentDefinitions.all().map { it.id }
  val hidden = values.hiddenAgents.toSet()
  val ready = if (values.defaults.agentId == null && threads.all { it.agentStandIn }) states.looked { firstIsKnown(ids, it, hidden) } else states.book.all.value
  return newThreadDefaults(threads, inFront, ids.toSet(), chosen = values.defaults, ready = ready, hidden = hidden)
}

/**
 * [defaults] as far as they fit the project folder as it is now: a worktree only for a repository, and a base branch
 * only if the repository still has it. [isRepository] and [branches] are about `defaults.project`.
 */
fun checkedDefaults(defaults: NewThreadStart, isRepository: Boolean, branches: List<String>): NewThreadStart {
  val worktree = defaults.project != null && defaults.wantsWorktree && isRepository
  return defaults.copy(wantsWorktree = worktree, baseBranch = defaults.baseBranch?.takeIf { worktree && it in branches })
}

/** What j3 knows of the agents now ([ready]), and which the user turned off ([hidden]); null for the app's. A test gives its own. */
class AgentsThere(ready: StateFlow<Map<String, j3.agents.Readiness>>? = null, hidden: Flow<Set<String>>? = null) {
  private val app = com.intellij.openapi.application.ApplicationManager.getApplication() != null

  val ready: StateFlow<Map<String, j3.agents.Readiness>> by lazy {
    ready ?: if (app) j3.settings.AgentStatesService.getInstance().book.all else MutableStateFlow(emptyMap())
  }

  private val hidden: Flow<Set<String>> by lazy {
    hidden ?: if (app) j3.settings.J3SettingsService.getInstance().values.map { it.hiddenAgents.toSet() }.distinctUntilChanged() else flowOf(emptySet())
  }

  /** Both, each time that one of them changes. */
  val now: Flow<Pair<Map<String, j3.agents.Readiness>, Set<String>>> by lazy { this.ready.combine(this.hidden) { ready, hidden -> ready to hidden } }
}
