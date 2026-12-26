package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import j3.actions.ProjectActions
import j3.actions.ProjectScript
import j3.permissions.PermissionMode
import j3.threads.TranscriptItem
import j3.ui.kit.ButtonKind
import j3.ui.kit.Chip
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitTooltip
import org.jetbrains.jewel.ui.component.Text

/**
 * Whether [item] is a message that started a turn: the user's, or one of another thread's agent. A steered message
 * went into a turn and starts none. Each reader that counts turns, or looks for the start of one, uses this rule.
 */
fun startsTurn(item: TranscriptItem): Boolean = (item is TranscriptItem.UserMessage && !item.steer) || (item is TranscriptItem.FromThread && !item.steer)

/** The turn a thread is in: how many of [items] started one. */
fun turnOf(items: List<TranscriptItem>): Int = items.count { startsTurn(it) }

/** The chip at the right end of the bar while the thread is in plan mode. */
const val PLAN_PILL = "Plan mode · read-only"

/** The parts of the left of the thread bar: the [place] and nothing else. Who answers, the mode and the turn are in Details. */
fun threadBarParts(place: List<String>): List<String> = place.filter { it.isNotBlank() }

/**
 * Where the thread works, for the left of the thread bar: `j3`, and for a thread in a worktree of its own
 * `j3`, `worktree j3/paste-fix`, `from main`. The base is said only when the user picked one. A thread with no
 * project says so.
 */
fun placeLine(projectPath: String, scratch: Boolean, worktree: Boolean, branch: String?, baseBranch: String?): List<String> {
  if (scratch) return listOf(NO_PROJECT)
  val project = projectPath.trimEnd('/').substringAfterLast('/').ifEmpty { projectPath }
  if (!worktree) return listOf(project)
  return listOfNotNull(project, "worktree" + (branch?.let { " $it" } ?: ""), baseBranch?.let { "from $it" })
}

/**
 * What a thread's tab says when the folder the thread works in is gone: [text], the word of the button that makes it
 * again ([recreate]; null when it cannot be made again), and then why not ([whyNot]).
 */
data class GoneFolder(val text: String, val recreate: String?, val whyNot: String?)

/**
 * [GoneFolder] for a thread that works in [folder]; null while the folder is there ([exists]), and for a settled
 * thread, which is done with it. Only a worktree j3 made ([worktree]) can be made again, from the thread's [branch]
 * when that is still there ([branchExists]) in a repository that is still there ([repository]): the project's own folder and a folder with no project are not j3's to make.
 */
fun goneFolder(folder: String, worktree: Boolean, exists: Boolean, branch: String?, branchExists: Boolean, settled: Boolean, repository: Boolean = true): GoneFolder? {
  if (exists || settled) return null
  val text = "This thread's folder is gone: ${j3.shownFullPath(folder)}"
  return when {
    !worktree -> GoneFolder(text, null, "j3 did not make this folder, so it cannot make it again.")
    !repository -> GoneFolder(text, null, "The project's repository is not there either, so the folder cannot be made again.")
    branch == null -> GoneFolder(text, null, "The thread has no branch to make the folder from.")
    !branchExists -> GoneFolder(text, null, "The branch $branch is gone too, so the folder cannot be made again.")
    else -> GoneFolder(text, "Recreate from branch $branch", null)
  }
}

/** The quick actions of a thread's tab: a button per script, and whether a script can be added from the tab. */
data class QuickActions(val scripts: List<ProjectScript>, val canAdd: Boolean) {
  companion object {
    val NONE = QuickActions(emptyList(), canAdd = false)
  }
}

/**
 * The quick actions for what `j3.json` holds. None, and no way to add one, for a thread with no project ([scratch]),
 * while the file is not read ([actions] is null), and for a file with a problem: that file is not written over.
 */
fun quickActions(actions: ProjectActions?, scratch: Boolean): QuickActions =
  if (scratch || actions == null || actions.problem != null) QuickActions.NONE else QuickActions(actions.scripts, canAdd = true)

/**
 * The folder whose `j3.json` a thread's tab reads and writes. A thread in a worktree uses the worktree's file, so a
 * change to it is part of the thread's changes. It uses the project's file when only the project has one: a file
 * that was never committed is in no worktree. [inWorktree] and [inProject] say where a file is.
 */
fun commandsFolder(projectPath: String, worktreePath: String?, inWorktree: Boolean, inProject: Boolean): String =
  if (worktreePath == null || (!inWorktree && inProject)) projectPath else worktreePath

/** A press that opens something under the pressed thing: the panel that holds it, and where in its Compose content it is. */
typealias UnderPress = (host: javax.swing.JComponent?, bounds: androidx.compose.ui.geometry.Rect?) -> Unit

/** What the lines about a stay in the agent's terminal program do outside the conversation. */
class VisitActions(val show: () -> Unit = {}, val end: () -> Unit = {}, val again: () -> Unit = {}, val changes: (j3.threads.TranscriptItem.Visit) -> Unit = {})

/** What the thread's tab can do outside the conversation. Each is the user's click. */
class ThreadTabActions(
  /** The card `Review PR #N` of the new-thread form, with what its press does; null when there is none to offer. */
  val pullReviewCard: () -> Pair<StartCard, UnderPress>? = { null },
  /** `Show changes` of the line about a review: the folder before and after it. Null where that cannot be shown. */
  val showLook: ((j3.review.FolderLook) -> Unit)? = null,
  /** The terminal of the agent's own program, for this thread (#30): `Show terminal`, `End and return`, a new try, and what changed there. */
  val visit: VisitActions = VisitActions(),
  /** `Pick a reviewer` of the line about a second opinion: the picker of the row Reviewer. A pick starts nothing. Null where there is none. */
  val pickReviewer: UnderPress? = null,
  /** `Post comment` under the exact text shown, for this review thread of a pull request. */
  val postComment: (text: String, confirmation: String) -> Unit = { _, _ -> },
  /** `Commit & PR`: the sheet that commits, pushes and creates a pull request, saying all of it before it does it. Null where there is none. */
  val ship: (() -> Unit)? = null,
  /** Runs a script of `j3.json` in a terminal of the thread. */
  val runScript: (ProjectScript) -> Unit = {},
  /** Opens the dialog "Project commands", which creates and changes `j3.json`; null where there is none. */
  val addQuickAction: (() -> Unit)? = null,
  /** Shows where the thread works: the popup of the branch in the title bar. Null where there is none. */
  val showPlace: (() -> Unit)? = null,
  /** Running now's Details: the Background group of the Details window, for this thread (#79 Call 14). */
  val showBackground: () -> Unit = {},
  /** Settles the thread, as its row in the list does. Null where there is no list. */
  val settle: (() -> Unit)? = null,
  /** Opens a file of the disk as a tab: the file of a skill. Null where there are no tabs. */
  val openFile: ((java.nio.file.Path) -> Unit)? = null,
  /** Opens the document at this path of the folder it was looked at in: as its preview, or with `true` as its text. The last runs when the file is gone. */
  val openDocument: (String, String?, Boolean, () -> Unit) -> Unit = { _, _, _, _ -> },
  /** Brings the Changes window up: it lists what the thread in front changed. */
  val showChanges: () -> Unit = {},
  /** Brings the Changes window up with this scope picked for the thread in front. */
  val showChangesScope: (j3.ui.right.ChangeScope) -> Unit = {},
  /** Brings the Changes window up with the documents that this turn wrote and nothing else: their paths from the top of the thread's folder. */
  val showDocumentsInChanges: (turn: Int, paths: Set<String>) -> Unit = { _, _ -> },
  /** Opens the list of threads for a piece of this thread: the text, the key of the item it stands at, and whether an answer is asked for. Null where no list can open. */
  val sendTo: ((String, String?, Boolean) -> Unit)? = null,
  /** Brings the tab of another thread forward. */
  val openThread: (String) -> Unit = {},
  /** Brings the tab forward in which the selection that goes with the next message was made, at its lines. */
  val showSelection: () -> Unit = {},
  /** Opens the file of a selection that went with a message, at its lines. */
  val openLines: (j3.threads.SelectionRef) -> Unit = {},
  /** Opens the file of a picture that went with a message in the picture tab. */
  val openPicture: (path: String) -> Unit = {},
  /** Opens the `j3.json` of the thread's project, whose rules a line of the thread names. */
  val openRules: () -> Unit = {},
  /** The line about the submodules of the thread's worktree; null while there is nothing to say. */
  val submodules: kotlinx.coroutines.flow.StateFlow<j3.repos.SubmoduleLine?> = kotlinx.coroutines.flow.MutableStateFlow(null),
  /** Runs `git submodule update --init` in the thread's worktree. Only ever the user's click. */
  val initSubmodules: () -> Unit = {},
  /** Stops that command. */
  val stopSubmodules: () -> Unit = {},
  /** What the first steps of a project just added do. */
  val firstSteps: FirstStepsActions = FirstStepsActions(),
  /** Cancel, Try again and `Start after clone` for the clone into the folder given. */
  val cancelClone: () -> Unit = {},
  val retryClone: (String) -> Unit = {},
  val startAfterClone: (folder: String, on: Boolean, threadId: String) -> Unit = { _, _, _ -> },
  /** Adds a project in one of the ways of [j3.projects.ADD_PROJECT_WAYS], as the thread list does. */
  val addProject: (way: String) -> Unit = {},
  /** What the agent picker knows of the agents, and how it asks. */
  val agents: AgentPickerActions = AgentPickerActions(),
)

/**
 * The line over a thread's conversation, across the tab. At the left it says where the thread works. At the right it has
 * a button for each script of `j3.json` and `+`. The Details window says who answers, the mode and the turn. Too narrow
 * for both, the buttons go to a line of their own.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThreadBar(state: ChatState, actions: ThreadTabActions) {
  val submodules by actions.submodules.collectAsState()
  val soft = Kit.colors.ink
  val faint = Kit.colors.inkSubtle
  val rule = Kit.colors.border
  FlowRow(
    Modifier.fillMaxWidth().drawBehind { drawLine(rule, Offset(0f, size.height - KitSpace.stroke.toPx() / 2), Offset(size.width, size.height - KitSpace.stroke.toPx() / 2), KitSpace.stroke.toPx()) }
      .padding(horizontal = S.s3, vertical = S.s1_5),
    horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(S.s1_5),
  ) {
    Row(Modifier.heightIn(min = Kit.size.controlH.dp).align(Alignment.CenterVertically), horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalAlignment = Alignment.CenterVertically) {
      if (state.place.isNotEmpty()) {
        val click = actions.showPlace?.takeIf { state.placeHasBranch }
        Row(Modifier.weight(1f, fill = false).then(if (click != null) Modifier.clip(RoundedCornerShape(KitRadius.dp.control)).clickable(onClick = click) else Modifier),
            horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalAlignment = Alignment.CenterVertically) {
          for ((index, part) in threadBarParts(state.place).withIndex()) {
            if (index > 0) Text("·", color = faint, style = Kit.type.body)
            Text(part, color = soft, style = Kit.type.body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = if (index == 0) Modifier.weight(1f, fill = false) else Modifier)
          }
        }
      }
      // The skills loaded in the turn, as small chips: three, then a number.
      if (state.skills.isNotEmpty()) {
        val chips = j3.threads.skillChips(state.skills)
        KitTooltip("Skills loaded in this turn: " + state.skills.take(12).joinToString(", ") { plain(it, 60, oneLine = true) } + if (state.skills.size > 12) ", …" else "") {
          Row(horizontalArrangement = Arrangement.spacedBy(S.s1), verticalAlignment = Alignment.CenterVertically) {
            for (chip in chips.shown) {
              Chip(plain(chip, 40, oneLine = true))
            }
            if (chips.more > 0) Text("+${chips.more}", color = soft, style = Kit.type.badge, maxLines = 1, softWrap = false)
          }
        }
      }
    }
    submodules?.let { line ->
      // Its own part of the line: what is not there yet, and the one button that fetches it. Nothing runs without the click.
      Row(Modifier.heightIn(min = Kit.size.controlH.dp).align(Alignment.CenterVertically), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
        Text(line.note, color = soft, style = Kit.type.body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        KitTooltip(line.tooltip) {
          KitButton(line.button, if (line.running) actions.stopSubmodules else actions.initSubmodules)
        }
        line.problem?.let { problem ->
          Box(Modifier.weight(1f, fill = false)) {
            KitTooltip(problem) { Text(problem.lineSequence().last(), color = Kit.colors.danger, style = Kit.type.body, maxLines = 1, overflow = TextOverflow.Ellipsis) }
          }
        }
      }
    }
    val planning = state.permissionMode == PermissionMode.PLAN
    val ship = actions.ship?.takeIf { state.placeHasBranch }
    if (planning || ship != null || state.quick.scripts.isNotEmpty() || (state.quick.canAdd && actions.addQuickAction != null)) {
      FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalArrangement = Arrangement.spacedBy(S.s1_5), modifier = Modifier.align(Alignment.CenterVertically)) {
        for (script in state.quick.scripts) ScriptButton(script) { actions.runScript(script) }
        if (state.quick.canAdd && actions.addQuickAction != null) {
          IconBox("Add quick action: set up the project's commands", onClick = actions.addQuickAction) { ink -> plusGlyph(ink) }
        }
        // `Commit & PR` at the right of the quick actions, after a thin rule, as the board `Main` draws it.
        if (ship != null) {
          Box(Modifier.align(Alignment.CenterVertically).size(width = KitSpace.stroke, height = Kit.px.body.line.dp).background(Kit.colors.border))
          KitTooltip("Commit, push and open a pull request") {
            KitButton("Commit & PR", ship, kind = ButtonKind.Primary)
          }
        }
        if (planning) Chip(PLAN_PILL, Modifier.align(Alignment.CenterVertically))
      }
    }
  }
}

/** A script of `j3.json` as a button: a green mark of "run", and the script's name as the file writes it. Its tooltip is the command. */
@Composable
private fun ScriptButton(script: ProjectScript, onClick: () -> Unit) {
  KitTooltip(script.command) { KitButton(script.name, onClick, run = true) }
}
