package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import j3.actions.ProjectActions
import j3.actions.ProjectScript
import j3.agents.ModelChoice
import j3.permissions.PermissionMode
import j3.permissions.label
import j3.threads.TranscriptItem
import j3.ui.J3Palette
import j3.ui.ThemeKeys
import j3.ui.shadeColor
import j3.ui.themeColor
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip

/**
 * The turn a thread is in: how many of [items] are messages that started one, the user's and those of other threads'
 * agents. A steered message went into a turn and starts none.
 */
fun turnOf(items: List<TranscriptItem>): Int = items.count { (it is TranscriptItem.UserMessage && !it.steer) || it is TranscriptItem.FromThread }

/** The chip at the right end of the info line while the thread is in plan mode. */
const val PLAN_PILL = "Plan mode · read-only"

/**
 * The parts of the info line after the place: who answers ([pickerLabel]), what it may do, and the turn. In plan mode
 * ([plan]) the [permissions] are not said: the chip [PLAN_PILL] at the right end of the line says that the agent
 * only reads. `turn N` is left out before the first turn.
 */
fun infoLine(agent: String, model: ModelChoice?, effort: ModelChoice?, permissions: String, plan: Boolean, turn: Int): List<String> =
  listOfNotNull(pickerLabel(agent, model, effort), permissions.takeIf { !plan }, "turn $turn".takeIf { turn > 0 })

/**
 * Where the thread works, for the start of the info line: `j3`, and for a thread in a worktree of its own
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
  val text = "This thread's folder is gone: $folder"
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

/** What the thread's tab can do outside the conversation. Each is the user's click. */
class ThreadTabActions(
  /** The card `Review PR #N` of the new-thread form, with what its press does; null when there is none to offer. */
  val pullReviewCard: () -> Pair<StartCard, () -> Unit>? = { null },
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
 * The line over a thread's conversation, across the tab: at the left where it works, who answers, what the agent may
 * do and the turn; at the right a button for each script of `j3.json` and `+`. Too narrow for both, the buttons go
 * to a line of their own.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThreadBar(state: ChatState, actions: ThreadTabActions) {
  val submodules by actions.submodules.collectAsState()
  val soft = shadeColor(J3Palette.soft)
  val faint = shadeColor(J3Palette.faint)
  val rule = themeColor(ThemeKeys.HOVER, J3Palette.hover)
  val info = infoLine(state.agentName, chosen(state.models, state.modelId), chosen(state.efforts, state.effortId), state.shownModes.entries.getOrNull(state.shownModes.selected)?.label ?: state.permissionMode.label,
                      plan = state.permissionMode == PermissionMode.PLAN, turn = state.turn)
  FlowRow(
    Modifier.fillMaxWidth().drawBehind { drawLine(rule, Offset(0f, size.height - 0.5.dp.toPx()), Offset(size.width, size.height - 0.5.dp.toPx()), 1.dp.toPx()) }
      .padding(horizontal = 12.dp, vertical = 6.dp),
    horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    Row(Modifier.heightIn(min = 26.dp).align(Alignment.CenterVertically), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
      if (state.place.isNotEmpty()) {
        val place = state.place.joinToString(" · ")
        val click = actions.showPlace?.takeIf { state.placeHasBranch }
        Text(place, color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis,
             modifier = Modifier.weight(1f, fill = false).then(if (click != null) Modifier.clip(RoundedCornerShape(4.dp)).clickable(onClick = click) else Modifier))
        Text("·", color = faint)
      }
      for ((index, part) in info.withIndex()) {
        if (index > 0) Text("·", color = faint)
        Text(part, color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = if (index == 0) Modifier.weight(1f, fill = false) else Modifier)
      }
      // The skills loaded in the turn, as small chips: three, then a number.
      if (state.skills.isNotEmpty()) {
        val chips = j3.threads.skillChips(state.skills)
        Tooltip(tooltip = { Text("Skills loaded in this turn: " + state.skills.take(12).joinToString(", ") { plain(it, 60, oneLine = true) } + if (state.skills.size > 12) ", …" else "") }) {
          Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            for (chip in chips.shown) {
              Text(plain(chip, 40, oneLine = true), color = soft, fontSize = 11.sp, maxLines = 1, softWrap = false,
                   modifier = Modifier.border(1.dp, themeColor(ThemeKeys.LINE, J3Palette.line), RoundedCornerShape(9.dp)).padding(horizontal = 6.dp))
            }
            if (chips.more > 0) Text("+${chips.more}", color = soft, fontSize = 11.sp, maxLines = 1, softWrap = false)
          }
        }
      }
    }
    submodules?.let { line ->
      // Its own part of the line: what is not there yet, and the one button that fetches it. Nothing runs without the click.
      Row(Modifier.heightIn(min = 26.dp).align(Alignment.CenterVertically), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(line.note, color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Tooltip(tooltip = { Text(line.tooltip) }) {
          val shape = RoundedCornerShape(6.dp)
          Text(line.button, maxLines = 1, softWrap = false,
               modifier = Modifier.clip(shape).border(1.dp, themeColor(ThemeKeys.LINE, J3Palette.line), shape)
                 .clickable(onClick = if (line.running) actions.stopSubmodules else actions.initSubmodules).padding(horizontal = 10.dp, vertical = 3.dp))
        }
        line.problem?.let { problem ->
          Tooltip(tooltip = { Text(problem) }) { Text(problem.lineSequence().last(), color = shadeColor(J3Palette.red), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)) }
        }
      }
    }
    val planning = state.permissionMode == PermissionMode.PLAN
    val ship = actions.ship?.takeIf { state.placeHasBranch }
    if (planning || ship != null || state.quick.scripts.isNotEmpty() || (state.quick.canAdd && actions.addQuickAction != null)) {
      FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.align(Alignment.CenterVertically)) {
        for (script in state.quick.scripts) ScriptButton(script) { actions.runScript(script) }
        if (state.quick.canAdd && actions.addQuickAction != null) {
          IconBox("Add quick action: set up the project's commands", onClick = actions.addQuickAction) { ink -> plusGlyph(ink) }
        }
        // `Commit & PR` at the right of the quick actions, after a thin rule, as the board `Main` draws it.
        if (ship != null) {
          Box(Modifier.align(Alignment.CenterVertically).size(width = 1.dp, height = 18.dp).background(themeColor(ThemeKeys.LINE, J3Palette.line)))
          Tooltip(tooltip = { Text("Commit, push and open a pull request") }) {
            val shape = RoundedCornerShape(6.dp)
            Text("Commit & PR", color = Color.White, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false,
                 modifier = Modifier.clip(shape).background(Color(0xFF3574F0), shape).clickable(onClick = ship).padding(horizontal = 10.dp, vertical = 3.dp))
          }
        }
        // The chip of plan mode, at the right end of the line, as the board `Plan` draws it: 12 px, 1 by 8 around, corners of 8.
        if (planning) {
          Text(PLAN_PILL, color = shadeColor(J3Palette.planText), fontSize = 12.sp, maxLines = 1, softWrap = false,
               modifier = Modifier.align(Alignment.CenterVertically).background(shadeColor(J3Palette.planGround), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 1.dp))
        }
      }
    }
  }
}

/** A script of `j3.json` as a button: a green mark of "run", and the script's name as the file writes it. Its tooltip is the command. */
@Composable
private fun ScriptButton(script: ProjectScript, onClick: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  val green = shadeColor(J3Palette.green)
  val shape = RoundedCornerShape(6.dp)
  Tooltip(tooltip = { Text(script.command) }) {
    Row(
      Modifier.clip(shape).background(if (hovered) themeColor(ThemeKeys.HOVER, J3Palette.hover) else Color.Transparent).border(1.dp, themeColor(ThemeKeys.LINE, J3Palette.line), shape)
        .hoverable(source).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 3.dp),
      horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
      Canvas(Modifier.size(12.dp)) {
        val w = size.width / 24f
        drawPath(Path().apply { moveTo(7 * w, 5 * w); lineTo(19 * w, 12 * w); lineTo(7 * w, 19 * w); close() }, green)
      }
      Text(script.name, maxLines = 1, softWrap = false)
    }
  }
}
