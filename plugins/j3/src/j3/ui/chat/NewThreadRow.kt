package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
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
  /** The branch the checkout is on, for `on main`; null when it is on none or was not read. */
  val checkoutBranch: String? = null,
)

/** What the place part of the row is: nothing (no project), the words `this folder`, the two fixed choices, or a wait for a clone. */
enum class PlaceKind { NONE, THIS_FOLDER, CHOICE, CLONING }

/** The place part of the row: its [kind]; for This checkout the branch it is [on]; for New worktree [from] and the base branch. */
data class PlaceParts(val kind: PlaceKind, val on: String? = null, val from: Boolean = false)

/** The place part for [row], as the boards of `docs/design/2026-11-30-project-added/` draw it. */
fun placeParts(row: NewThreadChoices, cloning: Boolean): PlaceParts = when {
  cloning -> PlaceParts(PlaceKind.CLONING)
  row.project == SCRATCH_PROJECT -> PlaceParts(PlaceKind.NONE)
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
 * Where a new thread works: its project, `in` this checkout or a worktree of its own (`on` the branch of the checkout,
 * or `from` the branch the worktree starts from), as the boards draw it. Each choice applies at once. Once the thread
 * has a message the row is one line of text. While a clone makes the folder there is no place to choose yet.
 */
@Composable
fun NewThreadRow(row: NewThreadChoices, model: ChatViewModel, cloning: Boolean = false) {
  val colors = JewelTheme.globalColors
  if (row.locked) {
    Text(lockedRowText(row), color = colors.text.info, maxLines = 1)
    return
  }
  val dim = j3.ui.shadeColor(j3.ui.J3Palette.boxDim)
  val parts = placeParts(row, cloning)
  Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
    // A select: the projects are a list that grows ([j3.ui.choiceControl]).
    j3.ui.J3Select(
      items = row.projects.map { it.name },
      selected = row.projects.indexOfFirst { it.path == row.project }.coerceAtLeast(0),
      onSelect = { index -> row.projects.getOrNull(index)?.path?.let { if (it != row.project) model.setProject(it) } },
      modifier = Modifier.widthIn(min = 100.dp, max = 220.dp), name = "project",
    )
    when (parts.kind) {
      PlaceKind.NONE -> {}
      PlaceKind.CLONING -> Text("· the place can be chosen when the clone is done", color = dim, fontSize = 12.5.sp)
      PlaceKind.THIS_FOLDER -> {
        Text("in", color = dim, fontSize = 12.5.sp)
        Text("this folder", fontSize = 12.5.sp)
        Text("· no git, so no worktree to choose", color = dim, fontSize = 12.5.sp)
      }
      PlaceKind.CHOICE -> {
        Text("in", color = dim, fontSize = 12.5.sp)
        // Two fixed choices: a segmented control ([j3.ui.choiceControl] gives pills for them).
        PlaceSwitch(row.worktree) { wanted -> if (wanted != row.worktree) model.setWorktree(wanted) }
        if (parts.from) {
          Text("from", color = dim, fontSize = 12.5.sp)
          val branches = listOf<String?>(null) + row.baseBranches
          // The branches are a list that grows.
          j3.ui.J3Select(
            items = branches.map { it ?: CURRENT_BRANCH },
            selected = branches.indexOf(row.baseBranch).coerceAtLeast(0),
            onSelect = { index -> if (index in branches.indices && branches[index] != row.baseBranch) model.setBaseBranch(branches[index]) },
            modifier = Modifier.widthIn(min = 140.dp, max = 240.dp), name = "base",
          )
        }
        parts.on?.let { branch ->
          Text("on", color = dim, fontSize = 12.5.sp)
          Text(branch, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 12.sp, color = j3.ui.shadeColor(j3.ui.J3Palette.soft), maxLines = 1)
        }
      }
    }
  }
}

/** `This checkout | New worktree`: two halves in one outline, the chosen one filled. */
@Composable
private fun PlaceSwitch(worktree: Boolean, onChoose: (Boolean) -> Unit) {
  val line = j3.ui.shadeColor(j3.ui.J3Palette.strongLine)
  val shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp)
  @Composable fun half(label: String, on: Boolean, tip: String, choose: Boolean) {
    org.jetbrains.jewel.ui.component.Tooltip(tooltip = { Text(tip) }) {
      Text(label, maxLines = 1, softWrap = false, fontSize = 12.5.sp, color = if (on) JewelTheme.globalColors.text.normal else j3.ui.shadeColor(j3.ui.J3Palette.soft),
           modifier = Modifier.background(if (on) j3.ui.themeColor(j3.ui.ThemeKeys.SELECTION, j3.ui.J3Palette.selection) else androidx.compose.ui.graphics.Color.Transparent)
             .clickable(enabled = !on) { onChoose(choose) }.padding(horizontal = 10.dp, vertical = 2.dp))
    }
  }
  Row(Modifier.clip(shape).border(1.dp, line, shape).height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
    half(THIS_CHECKOUT, !worktree, "The agent works in the project folder itself", choose = false)
    Box(Modifier.width(1.dp).fillMaxHeight().background(line))
    half(NEW_WORKTREE, worktree, "The agent works in a worktree of its own, on a new branch", choose = true)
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
