package j3.ui.details

import j3.actions.ProjectScript
import j3.agents.PlanEntry
import j3.permissions.PermissionMode
import j3.permissions.isPlanReview
import j3.permissions.label
import j3.setup.SetupGroup
import j3.setup.SetupGroupView
import j3.setup.SetupRow
import j3.threads.BackgroundKind
import j3.threads.BackgroundState
import j3.threads.CallEnd
import j3.threads.DocState
import j3.threads.J3Thread
import j3.threads.SUBAGENT_TOOLS
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.threads.backgroundKind
import j3.threads.backgroundState
import j3.threads.callEnd
import j3.threads.checkOf
import j3.threads.pluginOf
import j3.threads.skillName
import j3.threads.skillsOfTurn
import j3.threads.subagentTitle
import j3.ui.ThreadAgents
import j3.ui.chat.plain
import j3.ui.chat.plainLine
import j3.ui.chat.showsWhole
import j3.ui.chat.visible
import j3.ui.panel.SnapshotsSection
import j3.ui.panel.ThreadPanelState
import j3.ui.panel.shortPath
import j3.ui.panel.startedText
import j3.ui.shortElapsed
import java.util.ResourceBundle

private val detailsWords by lazy { ResourceBundle.getBundle("messages.J3Details") }

internal fun detailsText(key: String): String = detailsWords.getString(key)

/** The blocks of the Details window, in the order of the boards. The boards call the second `Workspace`: that word now names the sets of projects. */
enum class BlockId {
  NEEDS_YOU, NOW, WORKSPACE, NOTES, FILES, SETUP, USAGE, SNAPSHOTS, THREAD, PROJECT, COMMANDS, PROJECTS, SPACE;

  val title: String get() = detailsText("section.$name")
}

/** A block that is drawn. [folded] shows its head alone, with [summary] at the right: one line of what it holds. */
data class Block(val id: BlockId, val folded: Boolean, val summary: String = "")

/** The blocks that are folded before the user has folded or opened any, by the names of their ids. */
val DEFAULT_FOLDED: Set<String> = setOf(BlockId.NOTES.name, BlockId.SETUP.name, BlockId.USAGE.name, BlockId.SNAPSHOTS.name, BlockId.THREAD.name)

/** How the value of a fact is drawn: plain, in the fixed-width letters of a name, as a path, or dim as a whole. */
enum class FactStyle { PLAIN, MONO, PATH, DIM }

/** One fact of a grid: its [name] at the left, its [value], and [dim] after the value: `Worktree` `of j3`. [dot] is the colour of a project's dot. */
data class FactRow(
  val name: String, val value: String, val dim: String = "", val style: FactStyle = FactStyle.PLAIN, val dot: Int? = null,
  /** The label whose colour stands before the value as a swatch; null for none. */
  val label: String? = null,
  /** What a click on the value asks for (`label`: the swatches of the labels); null for a fact that is only read. */
  val action: String? = null,
  /** The tooltip of the value: the whole of what is cut; null for none. */
  val tip: String? = null,
  /** j3's line icon before the value ([STACK_ICON]); null for none. */
  val icon: String? = null,
  /** The agent whose badge stands before the value, by its id; null for none. */
  val agent: String? = null,
  /** The link after the value; null for none. */
  val link: FactLink? = null,
  /** A small arrow stands after the value: its click opens a list. */
  val arrow: Boolean = false,
  /** What stands after the value says that something is wrong. */
  val warns: Boolean = false,
)

/** What the panel says of a worktree whose folder is gone. */
const val WORKTREE_GONE = "The worktree folder is gone."

/** The icon of a workspace: three layers. */
const val STACK_ICON = "stack"

/**
 * The card of a request that waits. The text is [lead], then [code] on its own ground, then [tail]:
 * `Run` `./gradlew test` `in the worktree`. [allowId] and [denyId] are the one-time allow and the one-time refusal
 * of the request [key]; null for a request that is read and answered in the thread.
 */
data class NeedsYou(
  val key: String, val lead: String, val code: String?, val tail: String, val age: String, val allowId: String?, val denyId: String?,
  /** The revision of the request the card was made from: an answer from the card names it. */
  val revision: Int = 0,
  /** Full retained, masked command with line breaks intact for Details AskBox; null when not a command. */
  val fullCode: String? = null,
)

/** A command of the project as a row. [terminal] is the id of the terminal that was opened for it and is still open. */
data class CommandRow(val name: String, val command: String, val terminal: Int?)

/**
 * Where the thread works. [commandsNote] stands in place of the commands when there is none, with `Set up…`
 * after it when [canSetUp]. [note] is a line about the worktree and [problem] what is wrong with `j3.json`.
 */
data class Workspace(
  val rows: List<FactRow>, val folder: String, val commands: List<CommandRow>, val commandsNote: String? = null, val canSetUp: Boolean = false,
  val note: String? = null, val problem: String? = null, val summary: String = "", val checkoutBranch: String? = null,
)

/** The agent's task list as one [line] and a bar filled to [percent]; [short] is the line without the task's words. */
data class TaskProgress(val line: String, val short: String, val percent: Int)

/** The colour of the state of a row: something that runs, something that needs the user, a failure, or nothing new. */
enum class Tone { RUNNING, ASK, FAILED, QUIET }

/**
 * A subagent or a check as a row: what it is ([title]), what it was given or what it found ([tail]), and what is
 * news about it ([fact]): the time it runs, `needs you`, `failed`, or the turn of an earlier one. [tone] is the
 * colour of the [fact]. [copy] is what a finished check answered, for `Copy findings`.
 * [check] says that it is a check by another agent, and no other subagent.
 * [key] is the key of its line in the conversation.
 */
data class AgentRow(val key: String, val title: String, val tail: String, val fact: String, val tone: Tone, val copy: String?, val check: Boolean = false)

/** What the agent is doing: the turn and its time, the task list, the subagents ([more] are not listed), the skills of the turn. */
data class Now(
  val head: String, val progress: TaskProgress?, val rows: List<AgentRow>, val more: Int, val skills: List<String>, val summary: String,
  /** The last result of each kind of command the project declares: what j3 saw of the agent's test, build and lint runs. */
  val evidence: List<j3.actions.EvidenceRow> = emptyList(),
  /** What the thread does or waits for at this moment ([j3.ui.threadNow]), and the words for it. */
  val doing: j3.ui.ThreadNow? = null,
  val waiting: j3.ui.WaitingLine? = null,
  /** The thread its agent last exchanged messages with through j3's tools, and how many went each way; null for none. */
  val talked: j3.threads.Talked? = null,
  /** The kinds and counts of the ended rows below the cut, or an empty string if all rows fit. */
  val earlier: String = "",
  val skillsCaption: String = detailsText("skills.last"),
)

/** A document of the thread: its title, its path from the top of the folder, the turn that wrote it, and whether it can be opened. */
data class DocumentRow(val title: String, val path: String, val turn: Int, val state: DocState)

/**
 * The notes of the thread: the [fact] beside `Notes of this thread`, which is the
 * counts of notes with something in them and the whole line of any other notes. [tip] is the whole line, with
 * `kept by the agent` after it when the agent [kept] them, which it did once there is something in them.
 */
data class NotesRow(
  val fact: String,
  val tip: String,
  val kept: Boolean,
  val openItems: List<String> = emptyList(),
  val decisionItems: List<String> = emptyList(),
)

/** The row of the notes whose text is [text] (null when they could not be read): see [j3.threads.notesLine]. */
fun notesRow(text: String?, changedIn: Int?, told: Boolean): NotesRow {
  val items = mutableListOf<String>()
  val decisions = mutableListOf<String>()
  val summary = text?.let {
    j3.threads.notesSummary(
      it,
      onOpenItem = { item ->
        if (items.size < 3) items.add(plain(visible(j3.threads.notesDisplayText(j3.git.shownLine(item))), 180, oneLine = true))
      },
      onDecisionItem = { item ->
        if (decisions.size < 3) decisions.add(plain(visible(j3.threads.notesDisplayText(j3.git.shownLine(item))), 180, oneLine = true))
      },
    )
  }
  val line = j3.threads.notesLine(summary, changedIn, told)
  if (summary == null || summary.empty) return NotesRow(line, line, kept = false)
  val tip = if (summary.decisions == 0) "$line · ${detailsText("notes.countHint")}" else "$line · kept by the agent"
  return NotesRow(j3.threads.notesCounts(summary), tip, kept = true, openItems = items, decisionItems = decisions)
}

/**
 * What the thread's agent brings with it. [used] are the skills the thread loaded ([usedSkills]) and [missing] the
 * setup files the project has and this worktree lacks, by name. [cli] is the agent's own command for a terminal.
 */
data class Setup(
  val agent: String, val groups: List<SetupGroupView>, val used: Set<String>, val missing: List<String>, val summary: String,
  val cli: String? = null, val folder: java.nio.file.Path? = null,
) {
  val skillsCaption: String get() = detailsText("skills.thread")
}

/** The context as a bar of [percent] with `84k` and `of 200k`; null numbers before the agent has reported any. */
data class UsageFacts(
  val percent: Int?, val used: String?, val size: String?, val lines: List<String>, val command: String?, val summary: String,
  /** `This turn` and `Thread`, as the board draws them under the bar; none before the agent reported anything. */
  val grid: List<FactRow> = emptyList(),
)

/** A snapshot as a row: `Turn 3`, `before “add the test”`, `6m`. */
data class SnapRow(val index: Int, val turn: String, val what: String, val age: String)

data class Snapshots(val rows: List<SnapRow>, val older: Int, val whyNotCompare: String?, val whyNotRestore: String?)

/** A repository of a project: its name, the branch it is on or what stands in its place, a submodule [indent]ed, one that is not initialised [dim]. */
data class RepoRow(val name: String, val note: String, val indent: Boolean, val dim: Boolean)

/** The project that is shown while no thread is in front. [threads] and [threadsDim] are [threadCounts]. */
data class ProjectFacts(
  val name: String, val path: String, val folder: String, val threads: String, val threadsDim: String, val repos: List<RepoRow>,
  val commands: List<CommandRow>, val canEdit: Boolean, val problem: String? = null,
)

/** A project as one row, for when none is chosen. */
data class ProjectRow(val path: String, val name: String, val dot: Int, val threads: String, val threadsDim: String, val chosen: Boolean = false)

/** The workspace of the window as the block `Workspace` shows it with no thread in front: its [name] and a row per project. */
data class SpaceFacts(val name: String, val rows: List<ProjectRow>)

/** The workspace of the window as the first row of `Works in`: its [name], and the other workspaces the project is also in ([alsoIn], `Home, Play`). */
data class SpacePlace(val name: String, val alsoIn: String)

/** The names of the workspaces of [all], other than [windowId], that hold [project]; joined by commas. */
fun alsoIn(project: String, windowId: String, all: List<j3.workspaces.Workspace>): String {
  val place = j3.noEndSlash(project)
  return all.filter { it.id != windowId && it.projects.any { path -> j3.noEndSlash(path) == place } }.joinToString(", ") { it.name }
}

/** One in the terminal goes on there: it is not done, and its stored state is idle (#30). */
private fun countsAsWorking(thread: J3Thread): Boolean = thread.state == ThreadState.WORKING || j3.ui.inTerminal(thread)

private fun countsAsDone(thread: J3Thread): Boolean =
  (thread.state == ThreadState.IDLE || thread.state == ThreadState.SETTLED) && thread.outcome == TurnOutcome.DONE && !j3.ui.inTerminal(thread)

/** What a project's row of the block `Workspace` says its threads do. */
fun spaceRowWords(threads: List<J3Thread>): String {
  // As the board: what runs and what waits; what is done only when nothing runs or waits.
  val working = threads.count(::countsAsWorking)
  val needs = threads.count { it.state == ThreadState.WAITING }
  val done = threads.count(::countsAsDone)
  val busy = listOfNotNull(working.takeIf { it > 0 }?.let { "$it working" }, needs.takeIf { it > 0 }?.let { "$it ${if (it == 1) "needs" else "need"} you" })
  return when {
    busy.isNotEmpty() -> busy.joinToString(" · ")
    done > 0 -> "$done done"
    else -> "no threads"
  }
}

/** [now] as it stands under the card [card]: the same wait is not said twice. */
fun nowBesideCard(now: Now?, card: NeedsYou?): Now? = if (card != null && now?.waiting?.forUser == true) now.copy(waiting = null) else now

/** The agent's name as the boards of Details write it. */
fun detailsAgentName(agentId: String, name: String): String = when (agentId) {
  "claude" -> "Claude"
  "codex" -> "Codex"
  else -> name
}

/** [text] cut in the middle with `…` so that [measure] of it is at most [width]; whole when it fits. */
fun middleCut(text: String, width: Int, measure: (String) -> Int): String {
  if (measure(text) <= width) return text
  // The most characters that fit, the end keeping as many as the start or one fewer.
  var keep = text.length - 1
  while (keep > 0) {
    val head = (keep + 1) / 2
    val cut = text.take(head) + "…" + text.takeLast(keep - head)
    if (measure(cut) <= width) return cut
    keep--
  }
  return "…"
}

/** One changed file of the thread for Details › Results › Files (board J4). */
data class ChangedFileRow(val path: String, val added: Int, val removed: Int)

/** When this thread is itself a review, what it reviews and how many findings it gave (board J3). */
data class ReviewTargetInfo(val threadId: String, val title: String, val findings: Int?)

/**
 * Everything the Details window shows, as one value. With a thread in front [threadId] is set. With none,
 * [project] is the project that is shown, or [projects] lists them all. A part with nothing to say is null or empty.
 */
data class DetailsFacts(
  val title: String,
  val threadId: String? = null,
  /** The thread's active agent id and display name for the K3 Agent card head; null when no thread is shown. The id is empty for a draft that has no agent yet. */
  val agentId: String? = null,
  val agentName: String? = null,
  val needsYou: NeedsYou? = null,
  val workspace: Workspace? = null,
  val now: Now? = null,
  val documents: List<DocumentRow> = emptyList(),
  /** The notes of the thread; null for a thread that has none yet. */
  val notes: NotesRow? = null,
  val setup: Setup? = null,
  val usage: UsageFacts? = null,
  val snapshots: Snapshots? = null,
  val thread: List<FactRow> = emptyList(),
  val started: Boolean = false,
  val project: ProjectFacts? = null,
  val projects: List<ProjectRow> = emptyList(),
  val footer: String? = null,
  /** With no thread in front, the workspace of the window; null when it is not known. */
  val space: SpaceFacts? = null,
  /** The thread's artifacts: how many, and the newest (board `ArtifactsMore`, 3); null for none. */
  val artifacts: DetailsArtifacts? = null,
  val activity: ActivityHeader? = null,
  /** The groups of the thread's live work in Now (#79); null when its session has none to show. */
  val live: LiveGroups? = null,
  /** What the thread waits for on GitHub (#92; board FluentTools, F3). */
  val waits: List<WaitRow> = emptyList(),
  /** The first line of the agent's last words, shown: what a `Reply · done` fold holds when the reply listed nothing (Ruling 14). */
  val lastSaid: String? = null,
  /** Plan 2.1: the thread's work in the agent-agnostic model. */
  val work: j3.threads.ThreadWork = j3.threads.ThreadWork.NONE,
  /** Changed files of the thread for Results › Files (board J1-J4). */
  val changedFiles: List<ChangedFileRow> = emptyList(),
  /** Background subagent keys currently waiting for an approval. */
  val waitingBackgroundKeys: Set<String> = emptySet(),
  /** Sequential turns without user input (shown from 8 onward). */
  val turnsWithoutUser: Int = 0,
  /** Why waiting messages are held (for Stop vs Waiting wording). */
  val queueHold: j3.sessions.QueueHold? = null,
  /** Non-null when this thread is itself a review thread (board J3). */
  val reviewTarget: ReviewTargetInfo? = null,
  /** Id of the running or latest finished review thread of this thread, for opening/stopping. */
  val reviewThreadId: String? = null,
  /** True when the picked reviewer cannot review specifically because it is signed out. */
  val reviewerSignIn: Boolean = false,
  /** Failure detail for J2 Failed state. */
  val failedProblem: String? = null,
  /** True only while the thread's usage limit is currently active (false once limitedUntil has passed). */
  val isLimited: Boolean = false,
  /** Limit reached note, optional reset time label (e.g. "23:10"), and whether continue-at-reset is scheduled. */
  val limitNote: String? = null,
  val limitResetAt: String? = null,
  val limitScheduled: Boolean = false,
  /** Outcome of the latest turn (for distinguishing FAILED vs LIMITED cleanly). */
  val outcome: TurnOutcome? = null,
  /** Non-null when Git changes could not be read (distinguished from an empty diff). */
  val changesProblem: String? = null,
  /** Number of changed files omitted by the reader cap, plus unnamed files. */
  val changesNotListed: Int = 0,
  /** Current turn number in the transcript (for per-thread Clear cutoff). */
  val currentTurn: Int = 0,
  /** Where a thread is that went on in the agent's own terminal program (#30); null for any other. */
  val visit: j3.threads.VisitState? = null,
) {
  /** It goes on in the terminal, or comes back from there in this moment. */
  val inTerminal: Boolean get() = visit == j3.threads.VisitState.IN_TERMINAL || visit == j3.threads.VisitState.RETURNING
  /** No message goes to the agent now: it is in the terminal, or its conversation could not be opened again. */
  val takesNoMessage: Boolean get() = visit?.holds == true
}

/** One wait of the thread in Now: [what] it waits for, [since] when, and its page on GitHub ([url]; null for none). [offline]: GitHub cannot be reached. */
data class WaitRow(val id: String, val what: String, val since: Long, val url: String?, val offline: Boolean = false)

/** Details › Artifacts: how many the thread has ([count]) and all rows in [newest] order. */
data class DetailsArtifacts(val count: Int, val newest: List<j3.artifacts.ArtifactRow>)

/** The link under them: the Artifacts window, filtered to this thread. */
val ALL_ARTIFACTS: String get() = detailsText("files.openArtifacts")

/** Details › Artifacts of the thread's [rows]; null for none. */
fun detailsArtifacts(rows: List<j3.artifacts.ArtifactRow>): DetailsArtifacts? = if (rows.isEmpty()) null else DetailsArtifacts(rows.size, j3.artifacts.newestArtifacts(rows, rows.size))

const val QUIET_FOOTER = "Files, usage and snapshots appear as the thread progresses."
const val NONE_FOOTER = "Open a thread to see what its agent is doing, what it wrote and what it costs. With no project chosen this window lists the projects, one row each."
const val NO_COMMANDS = "No project commands yet."
const val SPACE_FOOTER = "Open a thread to see what its agent is doing, what it wrote and what it costs. With All projects chosen, the Workspace block lists the projects and the Project block is not drawn."

/** [facts] with the line at the foot of a thread that has not started. */
fun quietFacts(facts: DetailsFacts): DetailsFacts = facts.copy(footer = if (facts.threadId != null && !facts.started) QUIET_FOOTER else null)

/**
 * The blocks of the window for [facts], top to bottom. A block with nothing to say is not drawn. [folded] holds the
 * names of the ids of the blocks the user has folded. The card of a request never folds.
 */
fun detailsBlocks(facts: DetailsFacts, folded: Set<String>, files: Int = threadFileCount(facts)): List<Block> {
  val out = ArrayList<Block>()
  fun add(id: BlockId, summary: String = "") {
    out += Block(id, folded = id != BlockId.NEEDS_YOU && id != BlockId.NOTES && id.name in folded, summary = summary)
  }
  if (facts.threadId != null) {
    if (facts.needsYou != null) add(BlockId.NEEDS_YOU)
    else if (facts.now != null || facts.activity != null || facts.waits.isNotEmpty()) add(BlockId.NOW, facts.now?.summary ?: facts.activity?.label.orEmpty())
    facts.workspace?.let { add(BlockId.WORKSPACE, it.summary) }
    facts.notes?.let { add(BlockId.NOTES, it.fact) }
    if (files > 0) add(BlockId.FILES, files.toString())
    facts.setup?.let { add(BlockId.SETUP, it.agent) }
    facts.usage?.let { add(BlockId.USAGE, it.summary) }
    facts.snapshots?.takeIf { it.rows.isNotEmpty() }?.let { add(BlockId.SNAPSHOTS, it.rows.size.toString()) }
    if (facts.thread.isNotEmpty()) add(BlockId.THREAD, detailsText("thread.summary"))
    return out
  }
  facts.space?.let { add(BlockId.SPACE, it.name) }
  val project = facts.project
  if (project != null) {
    add(BlockId.PROJECT)
    if (project.commands.isNotEmpty() || project.canEdit) add(BlockId.COMMANDS)
  }
  else if (facts.projects.isNotEmpty() && facts.space == null) add(BlockId.PROJECTS)
  return out
}

private const val COMMAND_SHOWN = 120
private const val LEAD_SHOWN = 160

/**
 * The card for what [thread] waits on, when [items] is its transcript as shown; null for a thread that does not
 * wait. One approval of a command or of files that matches what the agent announced can be answered here, with its
 * one-time allow and its one-time refusal, and only when the card shows all of what is asked: a command of several
 * lines or one too long for the card, and a path that is cut, are answered where they can be read whole. A plan, a
 * question, a request that does not match its tool call, and several requests at once are read and answered in the
 * thread too: the card leads there. So is a request whose own text is not the title of its tool call, and one with
 * a character that is not drawn ([showsWhole]): the card shows that one with the character made visible.
 */
fun needsYou(thread: J3Thread, items: List<TranscriptItem>, nowMs: Long): NeedsYou? {
  if (thread.state != ThreadState.WAITING) return null
  val open = items.filter { (it is TranscriptItem.Permission && !it.resolved) || (it is TranscriptItem.Question && !it.resolved) }
  val last = open.lastOrNull() ?: return null
  fun age(since: Long?): String = shortElapsed(((nowMs - (since ?: thread.updatedAt)) / 1000).coerceAtLeast(0))
  if (open.size > 1) return NeedsYou(last.key, "${open.size} requests wait", null, "", age(null), null, null)
  if (last is TranscriptItem.Question) return NeedsYou(last.key, plain(j3.attention.firstLine(last.message), LEAD_SHOWN, oneLine = true).ifEmpty { "The agent asks a question" }, null, "", age(null), null, null)
  val request = last as TranscriptItem.Permission
  val tool = items.firstOrNull { it.key == request.toolCallKey } as? TranscriptItem.ToolCall
  val since = tool?.startedAt
  // j3's own question about setup scripts is written as a request with no tool call.
  if (request.toolCallKey.isEmpty()) return NeedsYou(request.key, plain(j3.attention.firstLine(request.title), LEAD_SHOWN, oneLine = true), null, "", age(since), null, null)
  if (isPlanReview(request.kind) || isPlanReview(tool?.kind)) return NeedsYou(request.key, "The agent proposes a plan", null, "", age(since), null, null)
  val mismatch = tool == null || request.kindMismatch || (request.kind != null && request.kind != tool.kind)
  val words = j3.threads.requestWords(request, tool)
  if (mismatch || words.differs) return NeedsYou(request.key, "A request that does not match what the agent announced", null, "", age(since), null, null)
  val place = when {
    thread.worktreePath != null -> "in the worktree"
    j3.threads.Scratch.isScratch(thread.projectPath) -> "in the scratch folder"
    else -> "in the project folder"
  }
  val paths = request.paths.ifEmpty { tool!!.paths }.distinct()
  fun short(path: String): String = plain(visible(path.removePrefix(thread.workDir.trimEnd('/') + "/")), COMMAND_SHOWN, oneLine = true)
  // Whether the card shows all of what the request is about: only then is it answered from the card. Never with
  // a character that is not drawn in what is asked or in a path.
  val drawn = showsWhole(words.asked) && paths.all { showsWhole(it) } && request.choices.all { showsWhole(it.label) }
  var whole = true
  // A request with no command and no path is answered here only when it is a command the agent named none for: its words are all that is asked.
  var wordsOnly = false
  var fullCode: String? = null
  val (lead, code, tail) = when (val kind = request.kind ?: tool!!.kind) {
    "execute" -> when (val command = request.command) {
      // The agent named no command: what is asked is the request's words, said once as they are. The title of a
      // call often has its own verb ("Run echo hello"), so no `Run` stands before it.
      null, "" -> {
        val said = plain(visible(j3.attention.firstLine(words.asked, LEAD_SHOWN)), LEAD_SHOWN, oneLine = true)
        // A command that was given and not kept (empty) is not known: the words do not stand in for it.
        whole = command == null && said.isNotEmpty() && said == words.asked && paths.isEmpty()
        wordsOnly = true
        Triple(said.ifEmpty { "Run a command" }, null, "")
      }
      else -> {
        val shown = plain(visible(j3.attention.firstLine(command, COMMAND_SHOWN)), COMMAND_SHOWN, oneLine = true)
        fullCode = visible(command).takeIf { it.isNotEmpty() && it != shown }
        // The command is kept with what looks like a secret taken out ([j3.permissions.rules.keptCommand]): it is the
        // command that runs only when it is the one the call was announced with, as the agent gave it.
        whole = shown == command && paths.isEmpty() && tool?.command == command
        Triple("Run", shown.ifEmpty { null }, place)
      }
    }
    "edit", "delete", "move", "read" -> {
      val verb = kind.replaceFirstChar { it.uppercase() }
      when (paths.size) {
        0 -> Triple("$verb a file", null, "").also { whole = false }
        // The words of the request and the file. Answered here only when the card shows both as they are: words
        // that are cut or of several lines, and a name with a character that is not drawn, are read in the thread.
        1 -> Triple(plain(visible(j3.attention.firstLine(words.asked, LEAD_SHOWN)), LEAD_SHOWN, oneLine = true), short(paths[0]), "").also {
          whole = it.first == words.asked && it.second == paths[0].removePrefix(thread.workDir.trimEnd('/') + "/") && kind != "move"
        }
        else -> Triple("$verb ${paths.size} files", null, "").also { whole = false }
      }
    }
    else -> Triple(plain(j3.attention.firstLine(request.title), LEAD_SHOWN, oneLine = true), null, "").also { whole = false }
  }
  val allow = request.choices.firstOrNull { it.allows && it.once }?.takeIf { whole && drawn && (code != null || wordsOnly) }
  val deny = request.choices.firstOrNull { !it.allows && it.once }?.takeIf { allow != null }
  return NeedsYou(request.key, if (code == null && lead == "Run") "Run a command" else lead, code, if (code == null) "" else tail, age(since), allow?.id, deny?.id, request.revision, fullCode = fullCode)
}

/** The scripts of `j3.json` as rows. [terminals] are the terminals of the thread that are open, by their names. */
fun commandRows(scripts: List<ProjectScript>, terminals: Map<String, Int>): List<CommandRow> = scripts.map { CommandRow(it.name, it.command, terminals[it.name]) }

/** Where the thread of [state] works, with its project's [commands]. [home] is the user's home folder, shown as `~`. */
fun workspace(state: ThreadPanelState, home: String, commands: List<CommandRow>, place: SpacePlace? = null): Workspace {
  val rows = ArrayList<FactRow>()
  place?.let { rows += FactRow("Workspace", it.name, if (it.alsoIn.isEmpty()) "" else "· also in ${it.alsoIn}", icon = STACK_ICON) }
  if (state.scratch) rows += FactRow("Project", j3.ui.NO_PROJECT)
  else rows += FactRow("Project", state.project, dot = j3.ui.projectColor(state.project))
  rows += when {
    state.scratch -> FactRow("Place", "Scratch folder")
    state.worktree -> FactRow("Place", "Worktree", "of ${state.project}")
    else -> FactRow("Place", "This checkout", state.headBranch?.let { "· $it" }.orEmpty())
  }
  val branch = state.branch
  if (!state.scratch && state.worktree && branch != null) {
    val stand = state.branchState
    val dim = listOfNotNull(
      (stand?.base ?: state.baseBranch)?.let { "from $it" },
      stand?.takeIf { it.ahead > 0 || it.behind == 0 }?.let { "${it.ahead} ahead" },
      stand?.takeIf { it.behind > 0 }?.let { "${it.behind} behind" },
    ).joinToString(" · ")
    rows += FactRow("Branch", branch, dim, style = FactStyle.MONO)
  }
  // j3's own folder is no folder of the user's: its path is not shown.
  if (!state.ownFolder) rows += FactRow("Folder", shortPath(state.folder, home, max = 200), style = FactStyle.PATH, tip = j3.shownFullPath(state.folder))
  val summary = when {
    state.scratch -> "scratch folder"
    state.worktree -> listOfNotNull("worktree", branch).joinToString(" · ")
    else -> listOfNotNull("this checkout", state.headBranch).joinToString(" · ")
  }
  return Workspace(
    rows, state.folder, commands,
    commandsNote = NO_COMMANDS.takeIf { commands.isEmpty() && !state.scratch && state.problem == null },
    canSetUp = !state.scratch,
    // A worktree that is not there: said. What is uncommitted is not: Changes says it (board, version 9).
    note = state.worktreeNote?.takeIf { it == WORKTREE_GONE },
    problem = state.problem, summary = summary, checkoutBranch = state.headBranch?.takeUnless { state.scratch || state.worktree },
  )
}

private const val TASK_SHOWN = 90

/** The agent's task list in one line: the task it is at, of how many. Null for no list. The bar stands half-way into the task that runs. */
fun taskProgress(entries: List<PlanEntry>): TaskProgress? {
  if (entries.isEmpty()) return null
  val all = entries.size
  val at = entries.indexOfFirst { !it.done }
  if (at < 0) return TaskProgress("$all of $all tasks done", "$all of $all done", 100)
  val done = entries.count { it.done }
  val words = plain(plainLine(entries[at].text), TASK_SHOWN, oneLine = true)
  val short = "Task ${at + 1} of $all"
  return TaskProgress(if (words.isEmpty()) short else "$short · $words", short, Math.round((done + 0.5) * 100 / all).toInt())
}

private const val ROW_TITLE = 59
private const val ROW_DETAIL = 80

/** How many skills of a turn the block shows as chips. */
private const val SKILL_CHIPS = 12

/** How many ended subagents the block lists after those that run or ask; the rest are counted. */
const val ENDED_ROWS = 3

/** What a check found, for its row: `2 findings`; `no findings` for a count of 0; nothing for [count] null, which is not counted. */
internal fun findingsTail(count: Int?): String = when (count) {
  null -> ""
  0 -> "no findings"
  1 -> "1 finding"
  else -> "$count findings"
}

/** The rows of the commands that ran: a kind of command that did not run has no row. */
fun evidenceShown(rows: List<j3.actions.EvidenceRow>): List<j3.actions.EvidenceRow> = rows.filter { it.evidence != null }

/**
 * Every subagent and check of the thread whose transcript as shown is [items], as rows: those that run or wait
 * first, then the newest. A row that ended in an earlier turn says its turn; one that ended in the last turn says
 * nothing of its state, which is no news. [live] is whether a turn of the thread runs: a call left open by a turn that is over
 * does not run.
 *
 * The call of a subagent that runs in the background is over when the subagent starts. The [TranscriptItem.Background]
 * of the call says what the subagent does. One that runs is a running row in each turn, and also with no turn.
 */
fun agentRows(items: List<TranscriptItem>, nowMs: Long, live: Boolean): List<AgentRow> {
  val answered = HashMap<String, TranscriptItem.Permission>()
  val asking = HashSet<String>()
  val calls = HashMap<String, TranscriptItem.ToolCall>()
  val parents = HashSet<String>()
  // Used for launch receipts. Codex can start multiple children in one call, so its rows come from the items below.
  val behind = HashMap<String, TranscriptItem.Background>()
  for (item in items) {
    when (item) {
      is TranscriptItem.Permission -> if (item.resolved) answered[item.toolCallKey] = item else asking += item.toolCallKey
      is TranscriptItem.ToolCall -> {
        calls[item.key] = item
        item.parent?.let { parents += it }
      }
      is TranscriptItem.Background -> if (backgroundKind(item.kind) == BackgroundKind.SUBAGENT) behind[item.toolKey] = item
      else -> {}
    }
  }
  // A request reaches the call it is about and every subagent above that call.
  val waiting = j3.threads.waitingCalls(asking) { calls[it]?.parent }
  fun elapsed(since: Long): String = shortElapsed(((nowMs - since) / 1000).coerceAtLeast(0))
  val turns = j3.ui.chat.turnOf(items)
  val rows = ArrayList<Pair<Int, AgentRow>>()
  var turn = 0
  for (item in items) {
    if (j3.ui.chat.startsTurn(item)) turn++
    // Codex's launch receipt is an ordinary tool call. Only the child knows its name, lifetime and outcome.
    if (item is TranscriptItem.Background && item.codex && backgroundKind(item.kind) == BackgroundKind.SUBAGENT) {
      val (fact, tone, order) = when (backgroundState(item.state)) {
        BackgroundState.RUNNING -> if (live && item.toolKey in waiting) Triple("needs you", Tone.ASK, 0)
                                   else Triple(elapsed(item.startedAt), Tone.RUNNING, 0)
        BackgroundState.FAILED -> Triple("failed", Tone.FAILED, 1)
        BackgroundState.STOPPED, BackgroundState.GONE -> Triple("interrupted", Tone.QUIET, 1)
        BackgroundState.FINISHED -> Triple(if (turn != turns) "turn $turn" else "", Tone.QUIET, 1)
      }
      val title = plain(plainLine(item.command), ROW_TITLE, oneLine = true).ifEmpty { "Subagent" }
      rows += order to AgentRow(item.key, title, "", fact, tone, null)
      continue
    }
    if (item !is TranscriptItem.ToolCall || behind[item.key]?.codex == true ||
        (item.toolName !in SUBAGENT_TOOLS && item.key !in parents)) continue
    val kind = item.subject?.takeIf { item.toolName in SUBAGENT_TOOLS && it.isNotBlank() }
    val ref = kind?.let { pluginOf(it.trim()) }
    val check = kind != null && checkOf(j3.threads.SubagentInfo(item.key, "", kind)) != null
    val named = subagentTitle(kind)
    // `Superpowers · code reviewer` is two parts here: who, and as what. Another subagent is named by its task.
    val task = plain(plainLine(item.title), ROW_DETAIL, oneLine = true)
    val title = when {
      check -> named ?: "Subagent"
      ref != null -> ref.name
      else -> plain(plainLine(item.title), ROW_TITLE, oneLine = true).ifEmpty { named ?: "Subagent" }
    }
    val end = callEnd(item, answered[item.key])
    // The receipt of a subagent that runs in the background is a note for the agent: it is no result.
    val result = item.output?.takeIf { end == CallEnd.DONE && item.answered == true && it.isNotBlank() && !j3.threads.isLaunchReceipt(it) }
    val work = behind[item.key]
    val workState = work?.let { backgroundState(it.state) }
    val (fact, tone, order) = when {
      item.key in waiting && live -> Triple("needs you", Tone.ASK, 0)
      workState == BackgroundState.RUNNING -> Triple(elapsed(work.startedAt), Tone.RUNNING, 0)
      workState == BackgroundState.FAILED -> Triple("failed", Tone.FAILED, 1)
      j3.threads.callRuns(item, answered[item.key], asking = item.key in waiting, within = live && turn == turns) -> Triple(item.startedAt?.let { elapsed(it) }.orEmpty(), Tone.RUNNING, 0)
      end == CallEnd.OPEN || end == CallEnd.INTERRUPTED -> Triple("interrupted", Tone.QUIET, 1)
      end == CallEnd.FAILED -> Triple("failed", Tone.FAILED, 1)
      end == CallEnd.REJECTED -> Triple("rejected", Tone.QUIET, 1)
      else -> Triple(if (turn != turns) "turn $turn" else "", Tone.QUIET, 1)
    }
    val tail = when {
      ref != null && !check -> plain(ref.roleWords, ROW_DETAIL, oneLine = true)
      !check -> ""
      order == 0 -> task
      else -> findingsTail(result?.let { j3.threads.findingsCount(it) })
    }
    val row = AgentRow(item.key, plain(title, ROW_TITLE, oneLine = true), tail, fact, tone, result?.takeIf { check }, check)
    rows += order to row
  }
  // Those that run first, in the order they started; then the others, the newest first.
  return rows.filter { it.first == 0 }.map { it.second } + rows.filter { it.first == 1 }.map { it.second }.asReversed()
}

/** A check is counted only as a check, even though a subagent did the work. */
private fun agentCounts(rows: List<AgentRow>): List<String> {
  fun count(number: Int, key: String): String? = when (number) {
    0 -> null
    1 -> detailsText("$key.one")
    else -> detailsText("$key.many").format(number)
  }
  val checks = rows.count { it.check }
  return listOfNotNull(count(checks, "now.check"), count(rows.size - checks, "now.subagent"))
}

private fun endedCounts(rows: List<AgentRow>): String? {
  val counts = agentCounts(rows)
  return if (counts.size == 2) detailsText("now.both").format(counts[0], counts[1]) else counts.singleOrNull()
}

/**
 * The block Now for [thread] with [items], its transcript as shown; null when there is nothing to say: no turn
 * runs, and the thread has no task list, no subagent, no skill of its last turn, and its project declares no
 * command with a kind.
 */
fun now(thread: J3Thread, items: List<TranscriptItem>, nowMs: Long, /** The results of the declared commands: see [j3.ui.chat.evidenceRows]. */ evidence: List<j3.actions.EvidenceRow> = emptyList()): Now? {
  val live = thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING
  val turn = j3.ui.chat.turnOf(items)
  if (turn == 0) return null
  val from = items.indexOfLast { j3.ui.chat.startsTurn(it) }
  // The task list of the last turn, as the agent last said it.
  val plan = (from + 1 until items.size).mapNotNull { items[it] as? TranscriptItem.Plan }.lastOrNull()
  val progress = plan?.let { taskProgress(it.entries) }
  val all = agentRows(items, nowMs, live)
  val skills = skillsOfTurn(items).take(SKILL_CHIPS).map { name -> plain(pluginOf(name)?.role ?: name.trim(), 40, oneLine = true) }
  val talked = thread.talked.firstOrNull()?.let { t ->
    val live = runCatching { j3.sessions.ThreadSessions.getInstance().store.get(t.thread)?.title }.getOrNull()
    if (live != null) t.copy(title = live) else t
  }
  val doing = j3.ui.threadNow(thread, items)
  if (!live && progress == null && all.isEmpty() && skills.isEmpty() && evidence.isEmpty() && talked == null && doing == null) return null
  val time = when {
    live -> thread.turnStartedAt?.let { shortElapsed(((nowMs - it) / 1000).coerceAtLeast(0)) }
    else -> thread.turnDurationMs?.let { shortElapsed((it / 1000).coerceAtLeast(0)) }
  }
  val head = listOfNotNull(detailsText("now.turn").format(turn), time).joinToString(" · ")
  val (running, ended) = all.partition { it.tone == Tone.RUNNING || it.tone == Tone.ASK }
  val hidden = ended.subList(minOf(ENDED_ROWS, ended.size), ended.size)
  val earlier = endedCounts(hidden)?.let { detailsText("now.earlier").format(it) }.orEmpty()
  val summary = buildList {
    if (thread.state == ThreadState.WAITING && time != null) add(head)
    progress?.let { add(it.short) }
    // One that waits for the user does not run: its row and the head say that it needs you.
    for (count in agentCounts(running.filter { it.tone == Tone.RUNNING })) add(detailsText("now.running").format(count))
    endedCounts(ended)?.let { add(detailsText("now.ended").format(it)) }
  }.joinToString(" · ").ifEmpty { head }
  return Now(
    head, progress, running + ended.take(ENDED_ROWS), hidden.size, skills, summary, evidence, doing, j3.ui.waitingLine(doing, nowMs), talked,
    earlier = earlier, skillsCaption = detailsText(if (live) "skills.current" else "skills.last"),
  )
}

/** `3 instructions · 12 skills · 2 plugins · 2 MCP`: what the setup holds, for the head of the folded block. Kinds with nothing are left out. */
fun setupSummary(groups: List<SetupGroupView>): String {
  fun count(group: SetupGroup) = groups.firstOrNull { it.group == group }?.count ?: 0
  fun said(count: Int, one: String, many: String) = if (count <= 0) null else "$count ${if (count == 1) one else many}"
  return listOfNotNull(
    said(count(SetupGroup.INSTRUCTIONS), "instruction", "instructions"), said(count(SetupGroup.SKILLS), "skill", "skills"),
    said(count(SetupGroup.PLUGINS), "plugin", "plugins"), said(count(SetupGroup.MCP), "MCP", "MCP"),
  ).joinToString(" · ")
}

/** The skills the thread loaded, as the agent names them, in small letters: `superpowers:brainstorming`, `tdd`. */
fun usedSkills(items: List<TranscriptItem>): Set<String> {
  val used = HashSet<String>()
  for (item in items) (item as? TranscriptItem.ToolCall)?.let { skillName(it) }?.let { used += it.trim().lowercase() }
  return used
}

/**
 * Whether the skill of [row] is among the [used] ones. A skill of a plugin is used when the agent named it with
 * that plugin; a skill of the user or of the project when the agent named it alone.
 */
fun skillUsed(row: SetupRow, used: Set<String>): Boolean {
  val name = row.name.trim().lowercase()
  val plugin = row.source.takeIf { it.startsWith("Plugin ") }?.removePrefix("Plugin ")?.trim()?.lowercase()
  return if (plugin != null) "$plugin:$name" in used else name in used
}

/** How many rows of a group are drawn before `Show N more`. */
const val GROUP_ROWS = 5

/** The rows of a group that are drawn, and how many more there are: all of them once the group is [expanded]. */
fun shownRows(rows: List<SetupRow>, expanded: Boolean): Pair<List<SetupRow>, Int> =
  if (expanded || rows.size <= GROUP_ROWS) rows to 0 else rows.take(GROUP_ROWS) to rows.size - GROUP_ROWS

/** How many documents Documents lists before `Show N more`. */
const val DOCUMENT_ROWS = 5

/** The documents that are listed, and how many more there are: all of them once the list is [expanded]. */
fun shownDocuments(rows: List<DocumentRow>, expanded: Boolean): Pair<List<DocumentRow>, Int> =
  if (expanded || rows.size <= DOCUMENT_ROWS) rows to 0 else rows.take(DOCUMENT_ROWS) to rows.size - DOCUMENT_ROWS

/**
 * The menu of a document's row (board `Panels`, 6), each entry with whether it is enabled: `Open`, then the two that
 * go to another thread. `Open` is listed but not enabled for a document that [canOpen] is false for.
 */
fun documentMenuEntries(canOpen: Boolean): List<Pair<String, Boolean>> =
  listOf("Open" to canOpen, j3.ui.chat.SEND_TO_THREAD to true, j3.ui.chat.ASK_ANOTHER_THREAD to true)

/**
 * Whether a choice of a document's menu may still act: the window shows the thread [thread] ([shownThread]), and
 * its documents ([shownPaths]) still hold [path]. A window that shows no thread holds no document.
 */
fun documentStillShown(shownThread: String?, shownPaths: List<String>, thread: String, path: String): Boolean =
  shownThread != null && shownThread == thread && path in shownPaths

/** The name of a document's row: its [title], else the name of its [path] ([j3.artifacts.shownFileName]). */
fun documentTitle(title: String, path: String): String = title.ifBlank { j3.artifacts.shownFileName(path) }

/** The fact of a document's row, which is never cut: its turn when it can be opened, else `removed` or `not checked`. */
fun documentFact(row: DocumentRow): String = when (row.state) {
  DocState.THERE -> "turn ${row.turn}"
  DocState.REMOVED -> "removed"
  DocState.UNKNOWN -> "not checked"
}

/** The tooltip of a document's row: its path, and after it the state of one that cannot be opened. */
fun documentTip(row: DocumentRow): String = if (row.state == DocState.THERE) row.path else "${row.path} · ${documentFact(row)}"

/** Whether a group of the setup is closed before the user has touched it: the commands, which the `/` menu lists. */
fun groupClosedAtFirst(group: SetupGroup): Boolean = group == SetupGroup.COMMANDS

/** The setup files that are looked for in a project folder and in its worktree: files git ignores, which a new worktree lacks. */
val SETUP_FILES: List<String> = listOf(".claude/settings.local.json", "CLAUDE.local.md", ".mcp.json", "AGENTS.override.md")

/**
 * The setup files that the project folder has and the worktree lacks, in the order of [SETUP_FILES]. [inProject]
 * and [inWorktree] are the names found in each; null for a folder that could not be asked, and then nothing is
 * called missing.
 */
fun missingSetupFiles(inProject: Set<String>?, inWorktree: Set<String>?): List<String> =
  if (inProject == null || inWorktree == null) emptyList() else SETUP_FILES.filter { it in inProject && it !in inWorktree }

/** `2 setup files are not in this worktree`. */
fun missingLine(count: Int): String = if (count == 1) "1 setup file is not in this worktree" else "$count setup files are not in this worktree"

private const val QUOTE_SHOWN = 28

/** The start of a message for a row, cut between words: `add the test, and then make…`. */
private fun quoted(text: String): String {
  val line = plain(plainLine(text), 200, oneLine = true).trim()
  if (line.length <= QUOTE_SHOWN) return line
  val cut = line.take(QUOTE_SHOWN + 1).substringBeforeLast(' ', line.take(QUOTE_SHOWN)).trimEnd(',', '.', ';', ':', ' ')
  return "$cut…"
}

/**
 * The snapshots of [section] as rows; null while they are not read and when there is none. [messages] are the
 * messages that started the turns, by the number of the turn. [worktree] says the thread works in a worktree j3 made.
 */
fun snapshots(section: SnapshotsSection?, messages: Map<Int, String>, worktree: Boolean): Snapshots? {
  if (section == null || section.rows.isEmpty()) return null
  val rows = section.rows.map { row ->
    val before = row.label.removePrefix("before turn ").toIntOrNull()?.takeIf { row.label.startsWith("before turn ") }
    val after = row.label.removePrefix("after turn ").toIntOrNull()?.takeIf { row.label.startsWith("after turn ") }
    when {
      before == 1 -> SnapRow(row.index, "Start", if (worktree) "the worktree as made" else "the folder before the first message", row.age)
      before != null -> SnapRow(row.index, "Turn $before", messages[before]?.let { "before “${quoted(it)}”" } ?: "before the turn", row.age)
      after != null -> SnapRow(row.index, "Turn $after", "after the turn", row.age)
      else -> SnapRow(row.index, "", row.title, row.age)
    }
  }
  return Snapshots(rows, section.older, section.whyNotCompare, section.whyNotRestore)
}

/**
 * What the session of a thread says of itself, for the rows `Model` and `Mode`. These are the picker's [models] and
 * [efforts], and the [modeLabel] of the mode in force, as the mode menu names it. The row falls back to the stored id and mode.
 */
data class ThreadChoices(val modeLabel: String? = null, val models: List<j3.agents.ModelChoice> = emptyList(), val efforts: List<j3.agents.ModelChoice> = emptyList())

/** The label of the mode in force for [thread] of [agent], as the mode menu shows it. [reported] is what the session said of its modes. */
fun modeInForce(thread: J3Thread, agent: j3.agents.AgentDefinition?, reported: j3.sessions.ReportedModes?): String? =
  j3.sessions.shownModes(agent, emptyList(), reported, thread.permissionMode).let { it.entries.getOrNull(it.selected)?.label }

/**
 * The facts of [thread]: who answers and with which model, in which mode, since when, and how many turns. [agentName] is what j3 calls its agent, [turns]
 * how many turns it has had, and [started] whether it has had a message.
 */
fun threadRows(
  thread: J3Thread, agentName: String, turns: Int, nowMs: Long, zone: java.time.ZoneId, started: Boolean, choices: ThreadChoices = ThreadChoices(),
  /** The agents of a thread that had more than one; null for one agent. */
  agents: ThreadAgents? = null,
  /** The row Version ([versionRow]); null for none. */
  version: FactRow? = null,
  /** The row Reviewer ([j3.review.reviewerRow]); null for none. */
  reviewer: FactRow? = null,
): List<FactRow> {
  val model = listOfNotNull(j3.agents.listedModel(thread.agentId, thread.modelId, choices.models)?.let { id -> choices.models.firstOrNull { it.id == id }?.label?.takeIf { it.isNotBlank() } ?: id },
                            thread.effortId?.let { id -> choices.efforts.firstOrNull { it.id == id }?.label?.takeIf { it.isNotBlank() } ?: id }).joinToString(" · ")
  val planning = thread.permissionMode == PermissionMode.PLAN
  val since = startedText(thread.createdAt, nowMs, 0, zone)
  return listOfNotNull(
    if (agents == null) FactRow("Agent", agentName)
    else FactRow("Agent", agents.now.name, agents.since?.let { "· since turn $it" } ?: "· no turn yet", agent = agents.now.id),
    *agents?.before.orEmpty().map { FactRow("Before", it.name, if (it.turns.isEmpty()) "" else "· ${it.turns}", agent = it.id) }.toTypedArray(),
    version,
    model.takeIf { it.isNotEmpty() }?.let { FactRow("Model", it) },
    // In plan mode the row says `Plan`, and after it the mode the thread comes back to.
    if (planning) FactRow("Mode", PermissionMode.PLAN.label, thread.modeBeforePlan?.let { "· was ${it.label}" }.orEmpty())
    else FactRow("Mode", choices.modeLabel ?: thread.permissionMode.label, "· Normal"),
    reviewer,
    // Only while it holds.
    if (thread.issueAutoGrant == null) null
    else FactRow(j3.talk.issueWord("details.name"), j3.talk.issueWord("details.value"), style = FactStyle.DIM, link = FactLink(j3.talk.issueWord("details.again"), thread.agentId, asksAgain = true)),
    if (started) FactRow("Started", since) else FactRow("Started", "not yet", style = FactStyle.DIM),
    turns.takeIf { started && it > 0 }?.let { FactRow("Turns", it.toString()) },
    // The colour label, with its swatch; a click opens the swatches.
    j3.ui.labelNamed(thread.label)?.let { FactRow("Label", it, label = it, action = "label") } ?: FactRow("Label", j3.ui.labelSaid(null), style = FactStyle.DIM, action = "label"),
  )
}

/**
 * What the agent reported of [usage], and its own [command] for the account's limits; null when there is neither.
 * [nowSeconds] is the time, for when a limit resets. The grid says the cost of the session beside the [turns] of the
 * thread. What a turn took is the agent's to report: j3 counts nothing itself, and says `not reported` until one does.
 */
fun usage(usage: j3.usage.ThreadUsage?, nowSeconds: Long, command: String?, turns: Int = 0, agents: ThreadAgents? = null): UsageFacts? {
  val meter = j3.ui.chat.contextMeter(usage)
  // The cost stands in the grid, the limits under it.
  val lines = j3.usage.usageLines(usage?.copy(cost = null), nowSeconds, context = false)
  if (meter == null && lines.isEmpty() && command == null && usage?.cost == null && agents == null && usage?.turnTokens == null) return null
  val used = usage?.takeIf { meter != null }?.let { j3.usage.tokens(it.used.coerceAtLeast(0)) }
  val size = usage?.takeIf { meter != null }?.let { "of ${j3.usage.tokens(it.size)}" }
  val cost = usage?.let { j3.usage.costText(it) }
  val turnsSaid = if (turns <= 0) null else "$turns ${if (turns == 1) "turn" else "turns"}"
  val thread = when {
    cost != null -> FactRow("Thread", cost, turnsSaid?.let { "· $it" }.orEmpty())
    turnsSaid != null -> FactRow("Thread", turnsSaid)
    else -> FactRow("Thread", "not reported", style = FactStyle.DIM)
  }
  val thisTurn = usage?.turnTokens?.let { FactRow("This turn", j3.usage.tokens(it)) } ?: FactRow("This turn", "not reported", style = FactStyle.DIM)
  val turnNote = usage?.turnTokens?.let { "${j3.usage.tokens(it)} this turn" }
  // One line for each agent of a thread that had more than one. What the context and the limits say is the agent's that has the thread.
  val byAgent = agents?.let { listOf(it.now) + it.before }.orEmpty().map { agent ->
    FactRow(agent.name, j3.usage.costsText(agent.costs) ?: "not reported", if (agent.count == 0) "" else "· ${agent.count} ${if (agent.count == 1) "turn" else "turns"}")
  }
  if (agents != null) {
    // The line of the folded block names whose cost it says.
    val costs = byAgent.firstOrNull { it.value != "not reported" }?.let { "${it.name} ${it.value}" }
    val multiGrid = if (usage?.turnTokens != null) listOf(thisTurn) + byAgent else byAgent
    val summary = if (used != null) listOfNotNull("context $used $size", turnNote).joinToString(" · ") else listOfNotNull(costs, turnNote).joinToString(" · ")
    return UsageFacts(meter?.percent, used, size?.let { "$it · ${agents.now.name}" }, lines.map { "${agents.now.name} $it" }, command, summary, multiGrid)
  }
  val grid = if (usage == null || (meter == null && cost == null && usage.turnTokens == null)) emptyList() else listOf(thisTurn, thread)
  val summary = if (used != null) listOfNotNull("context $used $size", turnNote).joinToString(" · ")
                else listOfNotNull(turnNote, cost, lines.firstOrNull()).firstOrNull().orEmpty()
  return UsageFacts(meter?.percent, used, size, lines, command, summary, grid)
}

/** What stands for the items of a folded summary that did not fit. */
const val SUMMARY_MORE = "…"

/**
 * [summary], a line of items with ` · ` between them, as it fits in [width] by [measure]: whole, or without items
 * from its end and [SUMMARY_MORE] in their place. An item is never cut. The mark alone when not even the first
 * item fits, and nothing when the mark does not.
 */
fun summaryThatFits(summary: String, width: Int, measure: (String) -> Int): String {
  if (summary.isEmpty() || measure(summary) <= width) return summary
  val items = summary.split(" · ")
  for (kept in items.size - 1 downTo 1) {
    val shown = items.take(kept).joinToString(" · ") + " · " + SUMMARY_MORE
    if (measure(shown) <= width) return shown
  }
  return if (measure(SUMMARY_MORE) <= width) SUMMARY_MORE else ""
}

/** The threads of a project by what they do: `2 working` and, dim after it, `· 1 needs you · 5 done`. A draft counts as none of them. */
fun threadCounts(threads: List<J3Thread>): Pair<String, String> {
  val working = threads.count(::countsAsWorking)
  val needs = threads.count { it.state == ThreadState.WAITING }
  val done = threads.count(::countsAsDone)
  val parts = listOfNotNull(
    working.takeIf { it > 0 }?.let { "$it working" }, needs.takeIf { it > 0 }?.let { "$it ${if (it == 1) "needs" else "need"} you" }, done.takeIf { it > 0 }?.let { "$it done" },
  )
  if (parts.isEmpty()) return "none yet" to ""
  return parts.first() to parts.drop(1).joinToString("") { "· $it " }.trim()
}

/**
 * The repositories of a project as rows, a submodule under its repository by its path there. [branches] is what git
 * said each is on, by its folder: a repository git did not answer for says `not read`, never a branch.
 */
fun repoRows(repos: List<j3.repos.Repo>, branches: Map<String, String>): List<RepoRow> = repos.map { repo ->
  val parent = repo.parent?.let { root -> repos.firstOrNull { it.root == root } }
  val name = if (parent != null) repo.root.removePrefix(parent.root).trim('/') else repo.name
  RepoRow(plain(name, 80, oneLine = true), if (!repo.initialised) "not initialised" else branches[repo.root] ?: "not read", indent = parent != null, dim = !repo.initialised)
}

/** What stands beside `Details` for a project: `j3 · 3 repositories`; the name alone for a project that is one repository. */
fun projectTitle(name: String, repositories: Int): String = if (repositories > 1) "$name · $repositories repositories" else name

/** The folded blocks as they were saved: the names of their ids with commas between; [DEFAULT_FOLDED] when nothing was saved yet. */
fun foldedOf(saved: String?): Set<String> {
  if (saved == null) return DEFAULT_FOLDED
  val known = BlockId.entries.mapTo(HashSet()) { it.name }
  val names = saved.split(',').map { it.trim() }.toSet()
  val folded = names.filterTo(LinkedHashSet()) { it in known }
  if ("DOCUMENTS" in names && "ARTIFACTS" in names) folded.add(BlockId.FILES.name)
  return folded
}

/** [folded] after a click on the head of the block [id]: folded when it was open, open when it was folded. */
fun foldedAfter(folded: Set<String>, id: BlockId): Set<String> = if (id.name in folded) folded - id.name else folded + id.name

/** What is saved of [folded]. */
fun foldedSaved(folded: Set<String>): String = folded.sorted().joinToString(",")

/** [facts] with what is known of the terminals that are open for the commands, by the names of the commands. */
fun withTerminals(facts: DetailsFacts, terminals: Map<String, Int>): DetailsFacts = facts.copy(
  workspace = facts.workspace?.let { space -> space.copy(commands = space.commands.map { it.copy(terminal = terminals[it.name]) }) },
  project = facts.project?.let { project -> project.copy(commands = project.commands.map { it.copy(terminal = terminals[it.name]) }) },
)

/**
 * [facts] with the rows `Holds` and `Waits for` under Workspace: what the thread holds of the things only one thread
 * may hold, and for how long, and what it waits for, with the thread that has it. [titleOf] names a thread.
 */
fun withResources(facts: DetailsFacts, resources: j3.actions.ThreadResources?, titleOf: (String) -> String): DetailsFacts {
  if (resources == null || (resources.holds.isEmpty() && resources.waits.isEmpty())) return facts
  // What the thread waits for is said in Now too, in the words of every other wait.
  val now = facts.now?.let { now ->
    val doing = j3.ui.withResource(now.doing, resources, titleOf)
    if (doing is j3.ui.ThreadNow.ForResource) now.copy(doing = doing, waiting = j3.ui.waitingLine(doing, 0)) else now
  } ?: facts.threadId?.let {
    // A thread with no turn running that waits for something only one thread may hold has no block Now of its own:
    // the wait is said there all the same, and nothing else.
    val doing = j3.ui.withResource(null, resources, titleOf) as? j3.ui.ThreadNow.ForResource ?: return@let null
    val line = j3.ui.waitingLine(doing, 0)
    Now("", null, emptyList(), 0, emptyList(), line?.text.orEmpty(), doing = doing, waiting = line)
  }
  val rows = resources.holds.map { FactRow("Holds", it.name, "· ${j3.actions.heldFor(it.sinceMs)}", FactStyle.MONO) } +
             resources.waits.map { FactRow("Waits for", it.name, "· “${plain(titleOf(it.holder), 40, oneLine = true)}”", FactStyle.MONO) }
  return facts.copy(workspace = facts.workspace?.let { it.copy(rows = it.rows + rows) }, now = now)
}

/**
 * What the window shows for the thread [threadId] in front (null for none), when [made] is what was last made:
 * [made] only when it was made for that very thread. What was made for another thread is never shown for this one:
 * until its own is made, the window shows its [title] and nothing else. With [folder], the folder the thread works
 * in now, what was made for the thread in another folder is not shown either: its commands are that folder's.
 */
fun shownFacts(made: DetailsFacts?, threadId: String?, title: String, folder: String? = null): DetailsFacts {
  if (made == null || made.threadId != threadId || threadId != null && folder != null && made.workspace?.folder != folder) {
    return DetailsFacts(title = title, threadId = threadId)
  }
  return if (threadId != null && made.title != title) made.copy(title = title) else made
}

internal fun detailsHeader(selected: String?, panel: String?, title: String?, project: String?): String? = when {
  selected != panel -> null
  panel != null -> title
  else -> project
}

/**
 * How many lines of the command of [card] are drawn. A request that is answered from the card is drawn whole: what
 * the user allows is all in sight, however narrow the window. One the card only leads to may be cut at three lines.
 */
fun codeLines(card: NeedsYou): Int = if (card.allowId != null || card.denyId != null) Int.MAX_VALUE else 3

/**
 * Whether a document may be opened in the folder the thread has now ([folderNow]), when its row was made by a look
 * in [lookedIn]. Only in that very folder: the same path in another folder names another file.
 */
fun mayOpenDocument(lookedIn: String?, folderNow: String): Boolean = lookedIn != null && lookedIn == folderNow

/** The setup as it was read for the thread [threadId] working in [folder] with [agentId]. */
data class SetupRead(val threadId: String, val folder: String, val agentId: String, val groups: List<SetupGroupView>)

/** The groups of [read] when it was read for this thread, folder, and agent; none otherwise. */
fun setupFor(read: SetupRead?, threadId: String?, folder: String?, agentId: String?): List<SetupGroupView> =
  read?.takeIf { it.threadId == threadId && it.folder == folder && it.agentId == agentId }?.groups.orEmpty()
