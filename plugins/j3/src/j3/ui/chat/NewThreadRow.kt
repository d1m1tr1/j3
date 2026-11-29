package j3.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import j3.agents.AgentDefinitions
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import j3.permissions.PermissionMode
import j3.threads.J3Thread
import j3.threads.Scratch
import j3.ui.ProjectChoice
import j3.ui.SCRATCH_PROJECT

/** Where a thread works and who answers, as the row above an empty thread's text offers it. */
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
)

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
): NewThreadChoices {
  val own = thread.projectPath.trimEnd('/').ifEmpty { "/" }
  val listed = projects.filter { it.path != null && it.path != SCRATCH_PROJECT }
  val withOwn = if (scratch || listed.any { it.path == own }) listed
                else (listed + ProjectChoice(own, own.substringAfterLast('/').ifEmpty { own }, 0)).sortedBy { it.name.lowercase() }
  val canWorktree = !scratch && isRepository
  val worktree = canWorktree && thread.wantsWorktree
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
)

/**
 * The project is the one in front in the switcher ([inFront]: a path, [SCRATCH_PROJECT], or null for "All projects"),
 * else the last thread's, else none. The rest is what the settings choose ([chosen]), and where they choose nothing
 * what the last thread had: its agent, and a worktree when the last thread on the same project asked for one. The
 * base branch is taken over only when the user picked it for that thread. The
 * model and effort of the settings are of the agent of the settings and go with no other. A mode the agent does not
 * have ([modesOf]) gives Supervised.
 */
fun newThreadDefaults(
  threads: List<J3Thread>, inFront: String?, agentIds: Set<String>, isScratch: (String) -> Boolean = Scratch::isScratch,
  chosen: j3.settings.NewThreadDefaults = j3.settings.NewThreadDefaults(),
  modesOf: (agentId: String) -> List<PermissionMode> = { AgentDefinitions.byId(it)?.modes.orEmpty() },
): NewThreadStart {
  val last = threads.maxByOrNull { it.createdAt }
  val asChosen = chosen.agentId?.takeIf { it in agentIds }
  val agent = asChosen ?: last?.agentId?.takeIf { it in agentIds } ?: AgentDefinitions.all().first { it.id in agentIds }.id
  val lastProject = last?.projectPath?.trimEnd('/')?.takeIf { !isScratch(it) }
  val project = when (inFront) {
    SCRATCH_PROJECT -> null
    null -> lastProject
    else -> inFront.trimEnd('/')
  }
  val same = project != null && project == lastProject && last?.wantsWorktree == true
  val worktree = project != null && (chosen.worktree ?: same)
  return NewThreadStart(
    project, agent, worktree, if (worktree && same) last?.baseBranch?.takeIf { !last.baseRecorded } else null,
    modelId = chosen.modelId.takeIf { asChosen != null }, effortId = chosen.effortId.takeIf { asChosen != null },
    permissionMode = chosen.permissionMode.takeIf { it in modesOf(agent) } ?: PermissionMode.SUPERVISED,
  )
}

private const val CURRENT_BRANCH = "where the checkout is"

/**
 * Where a new thread works: its project, this checkout or a worktree of its own, and for a worktree the branch it
 * starts from. Each choice applies at once. Once the thread has a message the row is one line of text.
 */
@Composable
fun NewThreadRow(row: NewThreadChoices, model: ChatViewModel) {
  val colors = JewelTheme.globalColors
  if (row.locked) {
    Text(lockedRowText(row), color = colors.text.info, maxLines = 1)
    return
  }
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    // A select: the projects are a list that grows ([j3.ui.choiceControl]).
    j3.ui.J3Select(
      items = row.projects.map { it.name },
      selected = row.projects.indexOfFirst { it.path == row.project }.coerceAtLeast(0),
      onSelect = { index -> row.projects.getOrNull(index)?.path?.let { if (it != row.project) model.setProject(it) } },
      modifier = Modifier.widthIn(min = 140.dp, max = 220.dp), name = "project",
    )
    // A worktree is offered only where there is a repository to make one from. Two fixed choices, but the row has no
    // room for pills beside the project and the branch: a select, as the board draws it.
    if (row.canWorktree) {
      j3.ui.J3Select(
        items = listOf(THIS_CHECKOUT, NEW_WORKTREE),
        selected = if (row.worktree) 1 else 0,
        onSelect = { index -> if ((index == 1) != row.worktree) model.setWorktree(index == 1) },
        modifier = Modifier.widthIn(min = 140.dp, max = 180.dp), name = "place",
      )
    }
    if (row.worktree) {
      Text("from", color = colors.text.info)
      val branches = listOf<String?>(null) + row.baseBranches
      // The branches are a list that grows.
      j3.ui.J3Select(
        items = branches.map { it ?: CURRENT_BRANCH },
        selected = branches.indexOf(row.baseBranch).coerceAtLeast(0),
        onSelect = { index -> if (index in branches.indices && branches[index] != row.baseBranch) model.setBaseBranch(branches[index]) },
        modifier = Modifier.widthIn(min = 140.dp, max = 240.dp), name = "base",
      )
    }
  }
}

/**
 * [defaults] as far as they fit the project folder as it is now: a worktree only for a repository, and a base branch
 * only if the repository still has it. [isRepository] and [branches] are about `defaults.project`.
 */
fun checkedDefaults(defaults: NewThreadStart, isRepository: Boolean, branches: List<String>): NewThreadStart {
  val worktree = defaults.project != null && defaults.wantsWorktree && isRepository
  return defaults.copy(wantsWorktree = worktree, baseBranch = defaults.baseBranch?.takeIf { worktree && it in branches })
}
