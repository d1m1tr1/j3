package j3.ui

import j3.agents.AgentDefinitions
import j3.palette.PaletteItem
import j3.permissions.isPlanReview
import j3.threads.J3Thread
import j3.threads.SubagentState
import j3.threads.ThreadState
import j3.threads.codexChild
import j3.threads.liveChild
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.usage.duration
import j3.usage.isLimited
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged

/** What the list calls the threads with no project. */
internal const val SCRATCH = "Scratch"

/** The heading of the section of pinned threads. */
const val PINNED = "Pinned"

/** The ids of the list's own sections, in the order they are shown. */
const val PINNED_ID = "pinned"
const val NEEDS_YOU_ID = "needs-you"
const val WORKING_ID = "working"
const val DONE_ID = "done"
const val SETTLED_ID = "settled"

/** The id of the rows of the threads that have no message yet. They are above every section, under no head. */
const val DRAFT_ID = "draft"

/** How a row of the list is drawn. */
enum class RowKind {
  /** A thread with no message yet: its title with `draft`, then the project and `not started`. */
  DRAFT,

  /** Two lines: the title with a mark for the cause, then what the thread waits for and for how long. */
  NEEDS_YOU,

  /** Two lines: the title with the running time, then where and who. */
  WORKING,

  /** Two lines: the title with its age, then the project and the lines changed, with Settle at the end. */
  DONE,

  /** One line: the title, dim. */
  SETTLED,

  /** A thread that a search found by a message: the title, then the words that were found. */
  FOUND,
}

/**
 * What a waiting thread waits for: the word of its mark ([chip]) and the short words of the request ([what]). [since]
 * is when the request was asked, the start of its tool call. [answer] is the request as Details shows it. [unreadable]
 * is true when the transcript could not be read: then j3 does not know what is asked. [kind] is the kind of the tool
 * call that asks, `execute` for a command. [command] is the command the request runs, in one line, when the agent
 * named one; null when it named none, and the request's words are then all that is asked.
 */
data class Waiting(
  val chip: String, val what: String?, val since: Long? = null, val answer: j3.ui.details.NeedsYou? = null, val unreadable: Boolean = false,
  val kind: String? = null, val command: String? = null,
)

/** The most characters of a line that are looked at for the words of a row. */
private const val LINE_LOOKED_AT = 400

/** The most characters of a text that are looked through for its first line. */
private const val TEXT_LOOKED_AT = 4_000

/** The words of a section head: the title while the section is open, and the title with the count while it is closed. */
fun sectionHeadText(title: String, count: Int, closed: Boolean): String = if (closed) "$title $count" else title

/**
 * The first line of [text] that is not blank, trimmed and cut to [LINE_LOOKED_AT] characters. Only the first
 * [TEXT_LOOKED_AT] characters of the text are looked at: what an agent wrote can be of any length, and a row is
 * made again each time the threads change.
 */
fun lineLookedAt(text: String): String =
  text.take(TEXT_LOOKED_AT).lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty().take(LINE_LOOKED_AT)


/** The most characters of a question that a row shows. */
private const val QUESTION_SHOWN = 48

/**
 * What the thread [thread], which waits, waits for, from its transcript [items]: a plan to review, a question with
 * its first words, or an approval with the short name of the command or the tool. The request as Details shows it at
 * [nowMs] is its answer when Details offers one. Null for a thread that does not wait. [items] is null when the
 * transcript could not be read: the thread keeps its mark, and the row says that it cannot tell what is asked.
 */
fun waitingOf(thread: J3Thread, items: List<TranscriptItem>?, nowMs: Long): Waiting? {
  if (thread.state != ThreadState.WAITING) return null
  // The time of a request is the start of its tool call; without one, the start of the turn.
  val turn = thread.turnStartedAt
  if (items == null) return Waiting(if (thread.question) ThreadStatus.QUESTION.label else ThreadStatus.APPROVAL.label, null, since = turn, unreadable = true)
  val answer = j3.ui.details.needsYou(thread, items, nowMs)?.takeIf { it.allowId != null }
  if (thread.question) {
    val open = items.lastOrNull { (it is TranscriptItem.Question && !it.resolved) || (it is TranscriptItem.Permission && !it.resolved && it.toolCallKey.isEmpty()) }
    val text = when (open) {
      is TranscriptItem.Question -> open.message
      is TranscriptItem.Permission -> open.title
      else -> return Waiting(ThreadStatus.QUESTION.label, null, since = turn)
    }
    return Waiting(ThreadStatus.QUESTION.label, firstWords(text, QUESTION_SHOWN).ifEmpty { null }, since = turn)
  }
  val open = items.lastOrNull { it is TranscriptItem.Permission && !it.resolved } as? TranscriptItem.Permission
             ?: return Waiting(ThreadStatus.APPROVAL.label, null, since = turn)
  val tool = items.firstOrNull { it.key == open.toolCallKey } as? TranscriptItem.ToolCall
  val since = tool?.startedAt ?: turn
  if (isPlanReview(open.kind) || isPlanReview(tool?.kind)) return Waiting("Plan", "plan ready for review", since = since)
  // The tool call says what is asked only when the request is about that call.
  // A character that is not drawn is shown by its number, as the card shows it.
  val title = j3.ui.chat.visible(lineLookedAt(tool?.takeIf { !open.kindMismatch }?.title.orEmpty()))
  // The command the agent handed its tool, not the title of the call: a title can have a verb of its own ("Run echo hello").
  val command = open.command?.takeIf { it.isNotEmpty() && !open.kindMismatch }?.let { j3.ui.chat.plain(j3.ui.chat.visible(lineLookedAt(it)), LINE_LOOKED_AT, oneLine = true) }
  val what = when (open.kind ?: tool?.kind) {
    "execute" -> (if (command != null) commandWords(command) else firstWords(title, QUESTION_SHOWN)).ifEmpty { "run a command" }
    "edit" -> firstWords(title, QUESTION_SHOWN).ifEmpty { "edit a file" }
    "delete" -> firstWords(title, QUESTION_SHOWN).ifEmpty { "delete a file" }
    "move" -> firstWords(title, QUESTION_SHOWN).ifEmpty { "move a file" }
    "read" -> firstWords(title, QUESTION_SHOWN).ifEmpty { "read a file" }
    else -> firstWords(title.ifEmpty { j3.ui.chat.visible(lineLookedAt(open.title)) }, QUESTION_SHOWN).ifEmpty { null }
  }
  return Waiting(ThreadStatus.APPROVAL.label, what, since = since, answer = answer, kind = open.kind ?: tool?.kind, command = command?.ifEmpty { null })
}

/**
 * The place of [row] in Needs you by its kind: Approval 0, Plan 1, Question 2, Failed 3, Limited 4. Inside a kind the
 * longest wait comes first.
 */
fun needsYouRank(row: ThreadRow): Int = when (row.status) {
  ThreadStatus.APPROVAL -> if (row.wait?.chip == "Plan") 1 else 0
  ThreadStatus.QUESTION -> 2
  ThreadStatus.FAILED -> 3
  ThreadStatus.LIMITED -> 4
  ThreadStatus.CONTINUE -> 5
  ThreadStatus.WORKING, ThreadStatus.DONE_UNREAD, ThreadStatus.IDLE, ThreadStatus.SETTLED -> 6
}

/**
 * The short name of a command: its first two words, the program without its folder and without `./`.
 * `./gradlew test --tests ComposerPasteTest` is `gradlew test`.
 */
fun commandWords(command: String): String {
  // Cut before it is taken apart: a command can be as long as an agent likes.
  val words = lineLookedAt(command).split(Regex("\\s+"), limit = 3).filter { it.isNotEmpty() }
  if (words.isEmpty()) return ""
  val program = words.first().trimEnd('/').substringAfterLast('/')
  return j3.ui.chat.plain((listOf(program) + words.drop(1).take(1)).joinToString(" "), QUESTION_SHOWN, oneLine = true)
}

/**
 * The first line of [text] for a row of one line: without the marks of Markdown, and cut at a word with `…` when it
 * has more than [limit] characters.
 */
fun firstWords(text: String, limit: Int): String {
  // Cut before the marks are looked for: the cost does not grow with what an agent wrote.
  val line = lineLookedAt(text).ifEmpty { return "" }
  val bare = line
    .replace(Regex("^(#{1,6}\\s+|>\\s*|[-*+]\\s+|\\d+[.)]\\s+)"), "")
    .replace(Regex("!?\\[([^\\]]*)]\\([^)]*\\)"), "$1")
    .replace(Regex("(\\*\\*|__|~~|`)"), "")
    .replace(Regex("(?<![\\w*])[*_](?=\\S)|(?<=\\S)[*_](?![\\w*])"), "")
    .trim()
  val plain = j3.ui.chat.plain(bare, limit + 1, oneLine = true)
  if (bare.length <= limit) return plain
  val cut = bare.take(limit)
  val atWord = cut.substringBeforeLast(' ', cut).trimEnd()
  return j3.ui.chat.plain(atWord.ifEmpty { cut }, limit, oneLine = true).trimEnd('…') + "…"
}

/** The key of the user's message that begins a turn: `t3-u`. */
private val TURN_MESSAGE = Regex("t\\d+-u")

/** The most characters of the agent's last words that a row keeps. */
private const val LAST_SAID_SHOWN = 80

/**
 * What the row of a thread says it did after the turn [turn] ended with [outcome]: the first line of the agent's last
 * answer in that turn, without the marks of Markdown, cut at a word at [LAST_SAID_SHOWN] characters. Null unless the
 * turn ended done with words. A turn whose message is not in [items] says nothing.
 */
fun lastSaidOf(items: List<j3.threads.TranscriptItem>, turn: Int, outcome: TurnOutcome): String? {
  if (outcome != TurnOutcome.DONE) return null
  val from = items.indexOfLast { it.key == "t$turn-u" }
  if (from < 0) return null
  // The turn ends where the message of another turn begins.
  val end = (from + 1 until items.size).firstOrNull { at -> TURN_MESSAGE.matches(items[at].key) && items[at].key != "t$turn-u" } ?: items.size
  val said = items.subList(from + 1, end).lastOrNull { it is TranscriptItem.AgentMessage } as? TranscriptItem.AgentMessage ?: return null
  // The first line only is looked at, before anything else is done with the text: an answer can be of any length.
  return firstWords(j3.ui.chat.visible(lineLookedAt(said.text)), LAST_SAID_SHOWN).ifEmpty { null }
}

/** What a thread is to the person looking at the list. */
enum class ThreadStatus(val label: String) {
  WORKING("Working"),
  /** The agent wants to do something and waits for a yes or no. */
  APPROVAL("Approval"),
  /** j3 itself is asking something. */
  QUESTION("Question"),
  /** The agent went on by itself as often as it may, or was stopped: it goes on with `Continue` (#92). */
  CONTINUE(j3.talk.waitWord("row.you")),
  /** The last turn finished and has not been looked at. */
  DONE_UNREAD("Done"),
  FAILED("Failed"),
  /** The last turn was ended by an account limit that has not reset yet. */
  LIMITED("Limited"),
  IDLE(""),
  SETTLED("Settled"),
}

/**
 * [selected] is true for the thread whose tab is in front: what happens there is seen as it happens, so it is never
 * unread. A failure is shown whether or not it was seen, because it says what state the thread is in.
 */
fun threadStatus(thread: J3Thread, selected: Boolean = false, nowMs: Long = System.currentTimeMillis()): ThreadStatus = when (thread.state) {
  // A card about GitHub waits for the user, whatever the agent does meanwhile.
  ThreadState.WORKING -> if (j3.talk.asksOnGitHub(thread) != null) ThreadStatus.CONTINUE else ThreadStatus.WORKING
  ThreadState.WAITING -> if (thread.question) ThreadStatus.QUESTION else ThreadStatus.APPROVAL
  ThreadState.SETTLED -> ThreadStatus.SETTLED
  ThreadState.IDLE -> when {
    // It goes on in the terminal: whatever was before that is not what the thread is at.
    inTerminal(thread) -> ThreadStatus.WORKING
    j3.talk.asksOnGitHub(thread) != null -> ThreadStatus.CONTINUE
    thread.outcome == TurnOutcome.FAILED -> ThreadStatus.FAILED
    // Like a failure, shown whether or not it was seen; unlike one, over by itself when the limit resets.
    isLimited(thread, nowMs / 1000) -> ThreadStatus.LIMITED
    // A background command or subagent of the thread runs: the thread works, with no turn open (#79). A failure
    // and a limit win (Ruling 18), and so does what waits for the user to let it go on; the row still shows the live
    // work ([ThreadRow.liveWork]). It works also while it waits for something on GitHub.
    j3.threads.showsContinueStrip(thread) -> ThreadStatus.CONTINUE
    thread.liveWork > 0 -> ThreadStatus.WORKING
    j3.talk.isWaiting(thread) -> ThreadStatus.WORKING
    thread.outcome == TurnOutcome.DONE && !selected && (thread.lastEndAt ?: 0) > thread.readAt -> ThreadStatus.DONE_UNREAD
    else -> ThreadStatus.IDLE
  }
}

/**
 * Whether [thread] is shown as working ([status]) with no turn open: a background subagent of it runs. The stored
 * state of such a thread is idle. The composer and the Stop of a turn read the stored state.
 */
fun worksBehind(thread: J3Thread, status: ThreadStatus): Boolean = thread.state == ThreadState.IDLE && status == ThreadStatus.WORKING

/** Whether [thread] goes on in the agent's own terminal program, or comes back from there in this moment (#30). */
fun inTerminal(thread: J3Thread): Boolean = thread.visit?.state.let { it == j3.threads.VisitState.IN_TERMINAL || it == j3.threads.VisitState.RETURNING }

/** Since when what a thread does behind its last reply goes on: its stay in the terminal, its live work, else what it waits for on GitHub. Null when not known. */
private fun behindSince(thread: J3Thread): Long? = if (inTerminal(thread)) thread.visit?.startedAt else thread.live.since ?: thread.waits.filter { it.outcome == null }.minOfOrNull { it.startedAt }

data class ThreadRow(
  val threadId: String, val title: String, val subtitle: String,
  val status: ThreadStatus = ThreadStatus.IDLE,
  /** For a running turn how long it has run, otherwise how long ago the last one ended. */
  val time: String = "",
  /** The thread whose tab is in front. */
  val selected: Boolean = false,
  /** The background commands and subagents of the thread that live now: the row shows them, also under Failed (#79 Ruling 18). */
  val liveWork: Int = 0,
  /** The reply ended and its work lives: the row stays under Working and says `Reply done · Background · N` (#79 L1). */
  val replyDone: Boolean = false,
  /** How [time] is said, when it is said in words of its own (`22 minutes`); null: as it is drawn. */
  val timeSaid: String? = null,
  /** The thread goes on in the agent's own terminal program (#30). */
  val inTerminal: Boolean = false,
  /** The project's name, for searching. */
  val project: String = "",
  /** Something short about the status, at the row's right: `resets in 1h 12m`. */
  val note: String = "",
  /** Lines added and removed by the thread, for a row that is not working. Null when not counted, or nothing changed. */
  val lines: Pair<Int, Int>? = null,
  /** A pinned thread shown outside the Pinned section: the row carries a small pin. */
  val pinMark: Boolean = false,
  /** The thread's subagents that run, wait for the user or failed, under the row. */
  val children: List<SubagentRow> = emptyList(),
  /** The word of the mark at the right of the title of a thread that needs the user: `Approval`, `Question`, `Plan`, `Failed`, `Limited`. */
  val chip: String = "",
  val kind: RowKind = RowKind.DONE,
  /** The first line: the project's name, and `No project` for a thread without one. */
  val projectLabel: String = project,
  /** The colour of the project's mark, as its place in the project colours. Null for a thread with no project: its mark is an outline. */
  val projectMark: Int? = null,
  /** What a thread that works runs or waits for, on a line of its own above [subtitle]; empty for nothing to say. */
  val waiting: String = "",
  /** The third line ([subtitle]) is the branch of a worktree that j3 made: it is drawn with the mark of a worktree. */
  val worktree: Boolean = false,
  /** The agent's mark at the right of the third line, and what its tooltip says: the agent and the model. */
  val agentMark: String = "",
  val agentTip: String = "",
  /** The marks of the other agents that have checked the thread, after the agent's own: each a mark and its tooltip. */
  val checkMarks: List<Pair<String, String>> = emptyList(),
  /** What the row says under the pointer; empty for nothing. A settled thread that kept its worktree says why. */
  val tip: String = "",
  /** The colour label of the thread, one of [LABELS]: a thin bar at the row's left edge. Null for none. */
  val label: String? = null,
  /** The row is drawn unread ([isUnread]): its title heavier and its time in the colour of the text ([unreadLook]); no dot of its own. */
  val unread: Boolean = false,
  /** A review thread drawn under the thread it reviews, in the same section: indented, with the link mark. */
  val reviews: Boolean = false,
  /** The chip of the pull request of the thread's branch, as last read (`#41 merged`); null for none. */
  val pull: String? = null,
  val pullTone: j3.pulls.PullTone? = null,
  /** The thread's agent messaged another thread through j3's tools: the link mark at the row's right says with whom (`Talked to <title>`). Empty for none. */
  val talked: String = "",
  /** The thread that started this one with `start_thread`: `Started by <title>` on the third line. Null for none. */
  val startedBy: StarterLink? = null,
  /** The agent of the thread: its id, for the badge, and its name. */
  val agentId: String = "",
  val agentName: String = "",
  /** The model the thread uses; null when it uses the agent's own. */
  val model: String? = null,
  /** The user pinned the thread, in the Pinned section and out of it. [pinMark] says whether a pin is drawn. */
  val pinned: Boolean = false,
  /** The first line of the agent's last answer, kept when the turn ended; null for none. */
  val lastSaid: String? = null,
  /** What the thread does or waits for at this moment ([threadNow]); null for nothing known. */
  val now: ThreadNow? = null,
  /** The thread's branch; null for none, and for a thread with no project. */
  val branch: String? = null,
  /** Where the thread works: `own worktree`, `project folder` or `scratch folder`. */
  val place: String = "",
  /** The state of the thread's pull request and its number (`#41`); null for none. */
  val prTone: PrTone? = null,
  val prNumber: String? = null,
  /** What a waiting thread waits for; null for a thread that does not wait. */
  val wait: Waiting? = null,
  /** The first line of what went wrong in the last turn; null for none. */
  val problem: String? = null,
  /** A check of another agent that runs (`Codex checking`), and the subagents (`2 subagents`); null for none. */
  val checking: String? = null,
  val subagentsWords: String? = null,
  /** The other agents that checked the thread, by name. */
  val checkedBy: List<String> = emptyList(),
  /** A review thread: it changes nothing. */
  val readOnly: Boolean = false,
  /** The agents that had the thread before the one that answers now, the newest first; empty for a thread with one agent. */
  val before: List<AgentBefore> = emptyList(),
) {
  val statusLabel: String get() = status.label
  val live: Boolean get() = status == ThreadStatus.WORKING || status == ThreadStatus.APPROVAL || status == ThreadStatus.QUESTION

  /** The request as Details shows it, for a waiting thread whose transcript was read; null otherwise. */
  val answer: j3.ui.details.NeedsYou? get() = wait?.answer

  /** The transcript of a waiting thread could not be read: j3 does not know what it asks. */
  val unreadable: Boolean get() = wait?.unreadable == true
}

/** The tone of a state word and of the second line of a row. */
enum class RowTone { Quiet, Success, Warning, Danger }

/** The state word on line 1 of a row, its [tone], and the [dot] beside it; none for a thread in the terminal, where j3 sees no work. */
data class StateWord(val word: String, val tone: RowTone, val dot: j3.ui.kit.DotState?)

/**
 * Line 2 of a row: [lead], then [code] in the code style, then [tail], all in [tone]. With [starter] the words are
 * [lead] and a link to the starter. With [branchIcon] the words are a branch of a worktree, after its icon.
 */
data class Line2(
  val lead: String, val code: String? = null, val tail: String = "", val tone: RowTone = RowTone.Quiet, val starter: StarterLink? = null,
  val branchIcon: Boolean = false,
  /** The live work after the words (#79 L1): `Background · 2`, after `Reply done` when [replyDone]; null for none. */
  val background: Int? = null,
  val replyDone: Boolean = false,
) {
  /** The words before the live work. */
  val words: String get() = lead + code.orEmpty() + tail + starter?.title.orEmpty()

  /** The words of the line as one text. */
  val text: String get() = listOf(words, backgroundWords(true).joinToString(LIVE_DOT)).filter { it.isNotEmpty() }.joinToString(LIVE_DOT)

  /** The parts of the live work, joined by muted dots: `Reply done` (when [wide]), `Background`, the count. */
  fun backgroundWords(wide: Boolean): List<String> = background?.let { n -> listOfNotNull(REPLY_DONE.takeIf { replyDone && wide }, BACKGROUND, "$n") }.orEmpty()

  /** The live work as it is said: `reply done, 2 in the background`. */
  val backgroundSaid: String? get() = background?.let { n -> listOfNotNull(REPLY_DONE.lowercase().takeIf { replyDone }, "$n in the background").joinToString(", ") }
}

/** The words of a row whose reply ended while its work lives, and of that work (#79 L1). */
const val REPLY_DONE = "Reply done"
const val BACKGROUND = "Background"
const val LIVE_DOT = " · "

/** The state of a pull request, as the colour of its glyph on the chip. */
enum class PrTone { Merged, Open, Closed, Draft }

/** A button of a row that shows under the pointer, with the focus in the row, or on the selected row. */
enum class HoverButton { Settle, Pin, Unpin, OpenStarter, More, Reopen }

/** The line of a row where its buttons stand. */
enum class HoverPlace { Line1, Line2 }

/** A line of the card of a row. */
enum class TipKind { State, Agent, Place, CheckedBy, Talked, Subagents, Pull, ReadOnly, WorktreeKept, StartedBy }

/**
 * One line of the card of a row: [text], then [muted] in the quiet ink. [agentId] names the agent of the badge before
 * it; [dot] the state of the dot before a state word.
 */
data class TipLine(val kind: TipKind, val text: String, val muted: String = "", val agentId: String? = null, val dot: j3.ui.kit.DotState? = null)

/**
 * The card's lines of [row] when line 1 had no room for its state word ([wordDropped]): the word and its time first,
 * then [tipLines]. The row says the word to a screen reader either way ([rowSaid]).
 */
fun cardLines(row: ThreadRow, wordDropped: Boolean): List<TipLine> {
  val word = stateWord(row)?.takeIf { wordDropped } ?: return tipLines(row)
  return listOf(TipLine(TipKind.State, word.word, row.time, dot = word.dot)) + tipLines(row)
}

/** Where a thread with a worktree of its own works, as its card says it. */
const val OWN_WORKTREE = "own worktree"

/** A line of the card as frame 3 draws it: [lead] in the quiet ink, then [text], then [tail] in the quiet ink. */
data class TipParts(val lead: String, val text: String, val tail: String)

/** The parts of the card's [line] (Kit.png frame 3 `tipcard`): `Checked by` and `Talked to` quiet before the name, a model or a place quiet after it. */
fun tipParts(line: TipLine): TipParts {
  val lead = when (line.kind) {
    TipKind.CheckedBy -> "Checked by"
    TipKind.Talked -> "Talked to"
    else -> null
  }?.takeIf { line.text.startsWith("$it ") }
  return TipParts(lead.orEmpty(), if (lead == null) line.text else line.text.removePrefix("$lead "), if (line.muted.isEmpty()) "" else "· ${line.muted}")
}

/** The state word of [row]: for a thread that needs the user, works, or was found by a message in such a state. Null for no word. */
fun stateWord(row: ThreadRow): StateWord? {
  if (row.kind != RowKind.NEEDS_YOU && row.kind != RowKind.WORKING && row.kind != RowKind.FOUND) return null
  if (row.inTerminal) return StateWord(j3.ui.chat.visitWord("row.state"), RowTone.Quiet, null)
  return when (row.status) {
    ThreadStatus.APPROVAL, ThreadStatus.QUESTION, ThreadStatus.CONTINUE -> StateWord(row.chip.ifEmpty { row.status.label }, RowTone.Warning, j3.ui.kit.DotState.Waiting)
    ThreadStatus.FAILED, ThreadStatus.LIMITED -> StateWord(row.status.label, RowTone.Danger, j3.ui.kit.DotState.Failed)
    ThreadStatus.WORKING -> StateWord(row.status.label, RowTone.Success, j3.ui.kit.DotState.Working)
    ThreadStatus.DONE_UNREAD, ThreadStatus.IDLE, ThreadStatus.SETTLED -> null
  }
}

/**
 * Line 2 of a working row from what the thread does ([now]): the whole command that runs, a check or a resource that
 * it waits for. Null for the user's answer (the row of Needs you says it) and for nothing. The text is not cut: the
 * row cuts it by its width.
 */
@Suppress("UNUSED_PARAMETER")
fun line2OfNow(now: ThreadNow?, nowMs: Long): Line2? = when (now) {
  null, is ThreadNow.ForUser -> null
  is ThreadNow.Running -> {
    val text = now.command.trimStart()
    // A command that goes on after what is shown ends with `…`; spaces at its end are no more of it.
    val more = text.length > TEXT_LOOKED_AT && text.substring(TEXT_LOOKED_AT).isNotBlank()
    // What looks like a secret (a token, a password, an Authorization header) is taken out, as a request's command is.
    // A word that the cut goes through can be the start of a secret the patterns no longer know: it is not shown.
    val looked = text.take(TEXT_LOOKED_AT).let { if (more) it.take(maxOf(it.indexOfLast { c -> c.isWhitespace() }, 0)) else it }.trimEnd()
    val shown = j3.git.maskedLine(j3.ui.chat.plain(j3.ui.chat.visible(looked), TEXT_LOOKED_AT, oneLine = true))
    val command = if (more && !shown.endsWith("…")) "$shown…" else shown
    if (command.isEmpty()) Line2("Running a command") else Line2("Running ", code = command)
  }
  is ThreadNow.ForCheck -> Line2("Waiting for ${now.agent} check")
  is ThreadNow.ForReview -> Line2(j3.review.reviewerWord(if (now.waits) "now.review.user" else "now.review", now.agent))
  is ThreadNow.OnGitHub -> Line2(now.words)
  is ThreadNow.ForResource ->
    Line2("Waiting for ", code = now.name, tail = " · held by “${j3.ui.chat.plain(now.holder, 40, oneLine = true)}”" + now.heldMs?.let { " · " + j3.actions.heldFor(it) }.orEmpty())
}

/** Only settled rows omit the preview and project line. */
fun oneLine(row: ThreadRow): Boolean = row.kind == RowKind.SETTLED

/**
 * Line 2 of [row]: what a live thread does or needs, the problem of a failed one, the words a search found, and for
 * a done row of two lines the starter, else the agent's last words, else the branch. Null for a row of one line and
 * for nothing to say.
 */
fun line2(row: ThreadRow): Line2? {
  if (row.kind == RowKind.FOUND) return Line2(row.subtitle)
  if (row.kind == RowKind.DRAFT) return row.startedBy?.let { Line2("$STARTED_BY ", starter = it) } ?: Line2("not started")
  if (oneLine(row)) return null
  if (row.inTerminal) return Line2(j3.ui.chat.visitWord("line.went"))
  return when (row.status) {
    // After the reply, while its work lives: what is left (#79 L1).
    ThreadStatus.WORKING -> if (row.replyDone) Line2("", background = row.liveWork, replyDone = true) else {
      val first = listOfNotNull(row.checking, row.subagentsWords).joinToString(" · ")
      val does = line2OfNow(row.now, 0)
      when {
        does != null && first.isNotEmpty() -> does.copy(lead = "$first · ${does.lead}")
        does != null -> does
        first.isNotEmpty() -> Line2(first)
        else -> Line2("Thinking")
      }
    }
    ThreadStatus.APPROVAL, ThreadStatus.QUESTION -> needsLine(row)
    ThreadStatus.CONTINUE -> (row.now as? ThreadNow.OnGitHub)?.let { Line2(it.words) }
    // A failed reply's row also shows its live work (Ruling 18).
    ThreadStatus.FAILED -> {
      val work = row.liveWork.takeIf { it > 0 }
      row.problem?.takeIf { it.isNotBlank() }?.let { Line2(it, tone = RowTone.Danger, background = work) } ?: work?.let { Line2("", background = it) }
    }
    ThreadStatus.LIMITED -> Line2(listOf("Usage limit", row.note).filter { it.isNotEmpty() }.joinToString(" · "), tone = RowTone.Danger, background = row.liveWork.takeIf { it > 0 })
    ThreadStatus.DONE_UNREAD, ThreadStatus.IDLE, ThreadStatus.SETTLED -> when {
      // Its turn is over, and the review that its agent asked for goes on (#92).
      row.now is ThreadNow.ForReview && row.status != ThreadStatus.SETTLED -> line2OfNow(row.now, 0)
      row.startedBy != null -> Line2("$STARTED_BY ", starter = row.startedBy)
      row.lastSaid != null -> Line2(row.lastSaid)
      row.branch != null -> Line2(row.branch, branchIcon = row.worktree)
      else -> null
    }
  }
}

/** Line 2 of a row that waits for the user: what the request asks, in the warning tone. */
private fun needsLine(row: ThreadRow): Line2? {
  val wait = row.wait
  val answer = row.answer
  return when {
    row.unreadable -> Line2("Open the thread to see the request", tone = RowTone.Warning)
    wait?.chip == "Plan" -> Line2("Plan ready for review", tone = RowTone.Warning)
    row.status == ThreadStatus.QUESTION -> wait?.what?.let { Line2("Asks: $it", tone = RowTone.Warning) }
    answer?.code != null && wait?.kind == "execute" -> Line2("Wants to run ", code = answer.code, tone = RowTone.Warning)
    wait?.kind == "execute" && wait.command != null -> Line2("Wants to run ", code = wait.command, tone = RowTone.Warning)
    answer?.code != null && wait?.kind in FILE_KINDS -> Line2("${answer.lead} ", code = answer.code, tone = RowTone.Warning)
    // A request with no command named: its own words, once, as Details says them.
    answer != null && wait?.kind == "execute" -> Line2(answer.lead, tone = RowTone.Warning)
    else -> wait?.what?.let { Line2(it, tone = RowTone.Warning) }
  }
}

/** A press of Approve once or Deny on the request [key] of [threadId] at its [revision]: the buttons of that request stay off. */
data class Pressed(val threadId: String, val key: String, val revision: Int)

/** The request of [row] as [Pressed] names it; null for a row that asks nothing it can answer. */
fun pressedOf(row: ThreadRow): Pressed? = row.answer?.let { Pressed(row.threadId, it.key, it.revision) }

/** [pressed] with [request] added; null when it was pressed already, so a second press does nothing. */
fun pressOnce(pressed: Set<Pressed>, request: Pressed): Set<Pressed>? = if (request in pressed) null else pressed + request

/**
 * Whether the selected [row] offers Approve once and Deny (plan #47 Call 14): an approval (not a plan) whose request
 * gave an allow choice, read whole from its transcript. The row draws them only when the request also fits ([answerFits]).
 */
fun answerOffered(row: ThreadRow): Boolean =
  row.selected && row.kind == RowKind.NEEDS_YOU && row.status == ThreadStatus.APPROVAL && row.wait?.chip != "Plan" &&
    row.answer?.allowId != null && !row.unreadable && line2(row).let { it != null && (it.code != null || row.answer?.code == null) }

/** The tooltip of Approve once on the request said by [line]: what is approved, the command or path, else the request's words. */
fun approveOnceTip(line: Line2): String = "Approve once: ${line.code ?: line.lead}"

/** Whether the words of a request, laid out at the row's width and font in [lines] lines, are whole: at most three, none cut. */
fun answerFits(lines: Int, overflow: Boolean): Boolean = lines <= ANSWER_LINES && !overflow

/** The most lines the words of a request take in a row that answers it. */
const val ANSWER_LINES = 3

/**
 * Whether the selected [row] waits for an answer the user gives (an approval, a plan, a question) and can be read: it
 * says `Open the thread to answer` when it offers no buttons.
 */
fun answerAsked(row: ThreadRow): Boolean =
  row.selected && row.kind == RowKind.NEEDS_YOU && (row.status == ThreadStatus.APPROVAL || row.status == ThreadStatus.QUESTION) && !row.unreadable

/** The kinds of a request about one file that a row says with its path. */
private val FILE_KINDS = setOf("edit", "delete", "move", "read")

/**
 * The buttons of [row], in their order. A thread that can be settled (an idle one) offers Settle; a settled one
 * Reopen. Pin or Unpin follows the thread's own pin. A row with a starter that is still there offers to open it.
 */
fun hoverButtons(row: ThreadRow): List<HoverButton> {
  val starter = HoverButton.OpenStarter.takeIf { row.startedBy?.threadId != null }
  val pin = if (row.pinned) HoverButton.Unpin else HoverButton.Pin
  return when {
    row.status == ThreadStatus.SETTLED -> listOfNotNull(HoverButton.Reopen, starter, HoverButton.More)
    row.live || row.kind == RowKind.DRAFT -> listOfNotNull(pin, starter, HoverButton.More)
    else -> listOfNotNull(HoverButton.Settle, pin, starter, HoverButton.More)
  }
}

/** Where the buttons of [row] stand: on line 1 in place of the time, or on line 2 when line 1 has a state word to keep. */
fun hoverPlace(row: ThreadRow): HoverPlace = if (stateWord(row) == null) HoverPlace.Line1 else HoverPlace.Line2

/** The lines of the card of [row], in their order: the agent and the ones before it, the place, the checks, the talk, the pull request, and what the row does not show. */
fun tipLines(row: ThreadRow): List<TipLine> = buildList {
  add(TipLine(TipKind.Agent, row.agentName, row.model.orEmpty(), agentId = row.agentId))
  for (agent in row.before) add(TipLine(TipKind.Agent, agent.name, if (agent.turns.isEmpty()) "before" else "before, ${agent.turns}", agentId = agent.id))
  add(if (row.branch != null) TipLine(TipKind.Place, row.branch, row.place) else TipLine(TipKind.Place, row.place))
  for (name in row.checkedBy) add(TipLine(TipKind.CheckedBy, "Checked by $name", agentId = j3.agents.AgentDefinitions.all().firstOrNull { it.name == name }?.id))
  if (row.talked.isNotEmpty()) add(TipLine(TipKind.Talked, row.talked))
  // A working row says its subagents on line 2.
  if (row.status != ThreadStatus.WORKING) row.subagentsWords?.let { add(TipLine(TipKind.Subagents, it)) }
  // A branch that was looked up and has no pull request says so: that is not the same as not known.
  if (row.pull != null) add(TipLine(TipKind.Pull, if (row.prTone != null) "Pull request ${row.pull}" else "No pull request"))
  if (row.readOnly) add(TipLine(TipKind.ReadOnly, "Read-only review"))
  if (row.tip.isNotEmpty()) add(TipLine(TipKind.WorktreeKept, row.tip))
  if (row.startedBy != null && line2(row)?.starter == null) add(TipLine(TipKind.StartedBy, "$STARTED_BY ${row.startedBy.title}"))
}

/**
 * What [row] says to a screen reader: its title, its state and time, line 2, its project, whether it is read, pinned
 * and labelled, whether it reviews the row above, and the lines of its card.
 */
fun rowSaid(row: ThreadRow): String {
  val word = stateWord(row)?.word ?: when {
    row.kind == RowKind.DRAFT -> "Draft"
    row.status == ThreadStatus.SETTLED -> "Settled"
    else -> "Done"
  }
  val second = line2(row)
  val secondSaid = if (second?.background != null) listOf(second.words, second.backgroundSaid.orEmpty()).filter { it.isNotEmpty() }.joinToString(", ") else second?.text
  return listOfNotNull(
    row.title, word, (row.timeSaid ?: row.time).ifEmpty { null }, secondSaid?.ifEmpty { null }, row.projectLabel.ifEmpty { null },
    if (row.unread) "unread" else "read", "pinned".takeIf { row.pinned }, row.label?.let { "label $it" },
    "reviews the thread above".takeIf { row.reviews },
  ).plus(tipLines(row).map { line -> listOf(line.text, line.muted).filter { it.isNotEmpty() }.joinToString(" · ") }.filter { it.isNotEmpty() })
    .joinToString(", ")
}

/** The words before the starter's title on the row of a started thread. */
const val STARTED_BY = "Started by"

/** The starter of a thread: its [title], and its [threadId] for the link; null when the starter is gone (no link). */
data class StarterLink(val title: String, val threadId: String?)

/** What a screen reader hears on the link to the starter. */
fun starterLinkSaid(link: StarterLink): String = j3.talk.openWords(link.title)

/**
 * A subagent under its thread's row: the [task] it was given in one line, a [word] for its state in the colour of
 * [status], and its clock. [key] is the key of its line in the conversation.
 */
data class SubagentRow(val key: String, val task: String, val status: ThreadStatus, val word: String, val time: String)

/**
 * `3 subagents` for the subagents of a turn that runs, `3 subagents running` for those that run in the background,
 * and `3 subagents ran` afterwards. Null when the thread had none.
 */
fun subagentsText(thread: J3Thread): String? {
  val live = thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING
  val now = if (kept(thread)) subagentsOnce(thread) else 0
  val behind = if (thread.state == ThreadState.SETTLED) 0 else thread.backgroundAgents
  val (count, word) = when {
    live && now > 0 -> now to ""
    behind > 0 -> behind to " running"
    now > 0 -> now to ""
    else -> thread.subagentsRan to " ran"
  }
  if (count <= 0) return null
  return "$count ${if (count == 1) "subagent" else "subagents"}$word"
}

private const val TASK_SHOWN = 120

/** The keys of the launch rows of [thread]: a live child row of one of them is the same subagent. */
private fun launches(thread: J3Thread): Set<String> = thread.subagents.filter { !it.liveChild }.mapTo(HashSet()) { it.key }

/** Whether [sub] is the live child row of a launch row that [thread] has. */
private fun childOfLaunch(sub: j3.threads.SubagentInfo, launches: Set<String>): Boolean = sub.liveChild && !sub.codexChild && sub.key.removePrefix("bg-") in launches

/** The subagents of [thread] once each: a live child row of a launch row is the same subagent. */
private fun subagentsOnce(thread: J3Thread): Int {
  val launches = launches(thread)
  return thread.subagents.count { !childOfLaunch(it, launches) }
}

/**
 * Whether the thread's list of subagents says how things are: its turn runs, or one of them failed. A turn that j3
 * did not see end (the app was closed in it) leaves subagents that look as if they still ran.
 */
private fun kept(thread: J3Thread): Boolean =
  thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING || thread.subagents.any { it.state == SubagentState.FAILED }

private fun subagentRows(thread: J3Thread, nowMs: Long): List<SubagentRow> {
  if (thread.state == ThreadState.SETTLED) return emptyList()
  val live = thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING
  // Codex keeps the children it still follows across turns. Other agents may leave stale launch rows at rest; the
  // child rows of their live background subagents (#79 L1) stay while those run.
  val running = thread.state == ThreadState.IDLE && thread.backgroundAgents > 0
  val codex = running && j3.threads.codexForms(thread.agentId, thread.id)
  // The launch rows that show: one that runs, waits or failed. Its live child row would say the subagent twice; once
  // the launch row is done (the subagent went to the background), the child row stands for it.
  val shownLaunches = thread.subagents.filter { !it.liveChild && it.state != SubagentState.DONE }.mapTo(HashSet()) { it.key }
  return thread.subagents.mapNotNull { sub ->
    if (live && childOfLaunch(sub, shownLaunches)) return@mapNotNull null
    val behind = codex || (running && sub.liveChild)
    val (status, word) = when (sub.state) {
      SubagentState.RUNNING -> if (live || behind) ThreadStatus.WORKING to "Working" else return@mapNotNull null
      SubagentState.WAITING -> if (live) ThreadStatus.APPROVAL to "Needs you" else return@mapNotNull null
      SubagentState.FAILED -> ThreadStatus.FAILED to "Failed"
      SubagentState.DONE -> return@mapNotNull null
    }
    // Its clock runs while it does; one that failed says how long it took. A time that is not known is left out, and
    // one that waits for the user says no time.
    val until = when (sub.state) {
      SubagentState.FAILED -> sub.endedAt
      SubagentState.WAITING -> null
      else -> nowMs
    }
    val time = if (sub.startedAt != null && until != null) shortElapsed((until - sub.startedAt) / 1000) else ""
    SubagentRow(sub.key, j3.ui.chat.plain(sub.task, TASK_SHOWN, oneLine = true), status, word, time)
  }
}

/** The subagent rows drawn under [row]: none while the user has closed them with the row's `▾`. */
fun childrenShown(row: ThreadRow, closed: Set<String>): List<SubagentRow> = if (row.threadId in closed) emptyList() else row.children

/**
 * A section of the list. [id] is what the list tells its sections apart by: a project can have the name of one of
 * the list's own sections, and is still a section of its own.
 */
data class ThreadGroup(
  val title: String, val rows: List<ThreadRow>, val id: String = title,
  /** What the head counts while rows are held where they were drawn ([holdRows]); null: the rows it has. */
  val heldCount: Int? = null,
) {
  /** Whether the group is drawn under a head with its title and its count. The drafts are not. */
  val headed: Boolean get() = id != DRAFT_ID

  /** What the head counts: the section's threads as the list now has them, held rows in their new sections. */
  val count: Int get() = heldCount ?: rows.size
}

/**
 * Where the row of [threadId] is in the list: the id of its section and its place there. Null for no thread and for
 * one the list has no row for.
 */
fun locateTarget(state: ThreadsPanelState, threadId: String?): Pair<String, Int>? {
  if (threadId == null) return null
  for (group in state.groups) {
    val at = group.rows.indexOfFirst { it.threadId == threadId }
    if (at >= 0) return group.id to at
  }
  return null
}

/**
 * Whether [thread] has had no message yet: no turn of it runs or ended, and no agent has a session for it. Such a
 * thread is drawn as a draft.
 */
fun isDraft(thread: J3Thread): Boolean =
  thread.state == ThreadState.IDLE && thread.sessionId == null && thread.turnStartedAt == null && thread.finishedAt == null && thread.outcome == null &&
  // A conversation that was cut back has no session until its next message.
  !thread.handoffDue

/** Whether [thread] is a draft whose agent only stands in ([J3Thread.agentStandIn]): it is shown with [noAgentName] and no badge, as in its box. */
fun hasNoAgent(thread: J3Thread): Boolean = thread.agentStandIn && isDraft(thread)

fun noAgentName(): String = j3.ui.chat.pickerWord("noAgent")

/** One entry of the menu of the list's "Group and sort" button. It has its [text]. [checked] is null, or says whether an entry that is on or off is on. */
data class MenuEntry(val text: String, val checked: Boolean? = null)

/** The entries of the menu of the "Group and sort" button, top to bottom. `Group by project` is checked while the list is [grouped]. */
fun listMenu(grouped: Boolean): List<MenuEntry> = listOf(MenuEntry("Filter…"), MenuEntry("Locate open thread"), MenuEntry("Group by project", grouped))

/**
 * The tooltip and the accessible name of the "Group and sort" button. While a filter by label or `Unread only` is on
 * ([filtering]) they say so, and the button shows a dot.
 */
fun groupAndSortName(filtering: Boolean): String = if (filtering) "Group and sort, filter on" else "Group and sort"

/**
 * Whether the title row of the thread list is drawn for a window of [type]. It is hidden while the window is docked
 * or sliding. A floating window and a window of its own have no other handle to move them by, so the row is drawn there.
 */
fun titleRowShown(type: com.intellij.openapi.wm.ToolWindowType): Boolean = when (type) {
  com.intellij.openapi.wm.ToolWindowType.DOCKED, com.intellij.openapi.wm.ToolWindowType.SLIDING -> false
  com.intellij.openapi.wm.ToolWindowType.FLOATING, com.intellij.openapi.wm.ToolWindowType.WINDOWED -> true
}

/** One press of Locate Open Thread. It names the thread whose row is asked for. [number] tells two presses for one thread apart. */
data class LocateRequest(val threadId: String, val number: Long)

/** The request that is open after the request [done] ended. A request made since stays. */
fun afterLocated(current: LocateRequest?, done: LocateRequest): LocateRequest? = current.takeIf { it != done }

data class ThreadsPanelState(
  val groups: List<ThreadGroup>,
  /** `2 working · 1 needs you`, or empty when nothing is going on. */
  val summary: String = "",
  /** The first thread waiting for the user, for the summary to lead to. */
  val needsYouId: String? = null,
  /** How many threads need the user and how many work, for the bottom bar. */
  val needsYouCount: Int = 0,
  val workingCount: Int = 0,
  /** What each thread that works or waits does at this moment, in the short words of a row, by its id: for the bottom bar. */
  val doing: Map<String, String> = emptyMap(),
  /** The filter by label or by unread is on: a list without rows says so, and is not the page of a j3 without threads. */
  val filtered: Boolean = false,
  /** The link under Settled to the archived list: `Archived · 14`; null with nothing archived. */
  val archivedLink: String? = null,
  /** False before the first build of the list: the panel then draws no page, not the page of a j3 without threads. */
  val built: Boolean = true,
) {
  /**
   * The rows whose title or project contains [query], whatever the case; groups left without rows are dropped.
   * With a query of two characters or more, the threads of [messageHits] that were not found that way follow in a
   * section of their own, each once, with the snippet of its first hit as the subtitle. [messageHits] must have been
   * found for this query.
   */
  fun search(query: String, messageHits: List<PaletteItem.MessageItem> = emptyList()): ThreadsPanelState {
    val wanted = query.trim()
    if (wanted.isEmpty()) return this
    val kept = groups.mapNotNull { group ->
      group.rows.filter { it.title.contains(wanted, ignoreCase = true) || it.project.contains(wanted, ignoreCase = true) }
        .takeIf { it.isNotEmpty() }?.let { group.copy(rows = it, heldCount = null) }
    }
    if (wanted.length < 2 || messageHits.isEmpty()) return copy(groups = kept)
    val found = kept.flatMap { group -> group.rows.map { it.threadId } }.toHashSet()
    val rows = groups.flatMap { it.rows }.associateBy { it.threadId }
    val byMessage = ArrayList<ThreadRow>()
    for (hit in messageHits) {
      // A thread the list does not show (another project is picked, or it is gone) is not found here either.
      val row = rows[hit.threadId] ?: continue
      if (found.add(hit.threadId)) byMessage += row.copy(subtitle = hit.snippet, lines = null, kind = RowKind.FOUND)
    }
    return copy(groups = if (byMessage.isEmpty()) kept else kept + ThreadGroup("In messages", byMessage, MESSAGES_ID))
  }

  /** Every thread the list has a row for. */
  val threadIds: Set<String> get() = groups.flatMapTo(HashSet()) { group -> group.rows.map { it.threadId } }

  /** Whether anything shown counts time by the second. */
  val ticking: Boolean get() = groups.any { group ->
    group.rows.any { row -> row.live && row.time.isNotEmpty() || row.children.any { it.status != ThreadStatus.FAILED && it.time.isNotEmpty() } }
  }
}

/**
 * Whether Locate takes the filters off to show the row of [threadId]: only when the built list [state] has no row of
 * it. Before the first build the list has no rows, and that says nothing about the filters.
 */
fun locateTakesFiltersOff(state: ThreadsPanelState, threadId: String): Boolean = state.built && threadId !in state.threadIds

/** The id of the section of threads that the search found by a message only. */
const val MESSAGES_ID = "j3:messages"

/** What the message index found for [query]. Kept with its query: the field may say something else by now. */
data class MessageHits(val query: String = "", val items: List<PaletteItem.MessageItem> = emptyList(), val pending: Boolean = false) {
  fun searching(typed: String): Boolean = typed.trim().let { it.length >= 2 && (it != query || pending) }

  /** The hits, if they were found for what the field says now. */
  fun forQuery(typed: String): List<PaletteItem.MessageItem> = if (query.isNotEmpty() && query == typed.trim()) items else emptyList()
}

/** What stands for "threads without a project" where a project's folder is expected. */
const val SCRATCH_PROJECT = j3.repos.NO_PROJECT_FILTER

/**
 * The state of a thread after a click on Settle ([settle]) or on Reopen and Undo, when it is in the state [now] at
 * the moment of the write; null to leave it as it is. Only an idle thread is settled: one that got a message
 * since the click works on. Only a settled thread is brought back.
 */
fun stateAfterSettle(now: ThreadState, settle: Boolean): ThreadState? = when {
  settle && now == ThreadState.IDLE -> ThreadState.SETTLED
  !settle && now == ThreadState.SETTLED -> ThreadState.IDLE
  else -> null
}

/** One entry of the project switcher. [path] is null for "All projects" and [SCRATCH_PROJECT] for threads without one. */
data class ProjectChoice(val path: String?, val name: String, val threads: Int)



/** The title text beside the project switcher: the thread in front and its branch. */
fun titleText(title: ToolbarTitle): String =
  if (title.project == null) "" else title.title + (title.branch?.let { "   ⎇ $it" } ?: "")

/** What the window's title bar says: `postplan / Add expiring draft share links` and the branch, if the thread has one. */
data class ToolbarTitle(val project: String?, val title: String, val branch: String?)


/** The bar shown for a few seconds after a thread is settled. [text] is one line; [full] is the same with nothing cut short, for a tooltip. */
data class SettleBar(val threadId: String, val text: String, val canUndo: Boolean, val full: String = text, val act: BarAct? = null)

/** What the word at the end of a bar does when it is not the Undo of a settling (issue #10). */
sealed interface BarAct {
  val words: String

  /** A link named a thread of the removed [folder]: the folder is made a project again, then [threadId] opens. */
  data class AddProject(val folder: String, val threadId: String) : BarAct {
    override val words: String get() = "Add project"
  }

  /** The project [name] was taken out of j3 from [places]: Undo puts it back there. */
  data class UndoRemoval(val places: j3.projects.RemovedPlaces, val name: String) : BarAct {
    override val words: String get() = "Undo"
  }
}

/** The bar of a link to the thread [threadId] of the removed folder [folder] (issue #10, frame 5). */
fun hiddenLinkBar(threadId: String, folder: String): SettleBar {
  val name = samePlaceName(folder)
  val words = j3.projects.hiddenLinkWords(name)
  return SettleBar(threadId, words, canUndo = false, act = BarAct.AddProject(folder, threadId))
}

/** How many lines a bar about a project may take in a narrow panel: its words are not cut short. */
const val BAR_WRAP_LINES: Int = 4

/**
 * The lines of [bar]: a bar about a project (a removal, its failure) or with a word of its own at its end (Undo, Add
 * Project) wraps, as its words say what happened and what to do; the bar of a settled thread is one line, cut, with
 * the whole of it in its tooltip.
 */
fun barMaxLines(bar: SettleBar): Int = if (bar.act != null || bar.threadId == REMOVAL_BAR || bar.threadId == RENAME_BAR) BAR_WRAP_LINES else 1

/** The thread id of a bar that is about a project, not a thread: no thread has it. */
const val REMOVAL_BAR: String = "j3:removal"

/** What the bar of a name that could not be saved is of, in place of a thread: its sentence has two parts, and wraps. */
const val RENAME_BAR: String = "j3:rename"

/** What the bar of files dropped beside the rows is of, in place of a thread. */
const val DROP_BAR: String = "j3:drop"

/** How long the line after a removal stays, with its Undo (issue #10). */
const val REMOVAL_BAR_MS: Long = 10_000L

/** The line after the project [name] was taken out of j3 from [places] (frame 4), with its Undo. */
fun removalBar(places: j3.projects.RemovedPlaces, name: String): SettleBar =
  SettleBar(REMOVAL_BAR, j3.projects.removedLine(name), canUndo = false, act = BarAct.UndoRemoval(places, name))

/** The line after a removal when [count] files could not be saved: their tabs stay open. */
fun removedUnsaved(name: String, count: Int): String =
  "${j3.git.lineOf(name, 80)} is removed. " + if (count == 1) "1 file could not be saved and stays open." else "$count files could not be saved and stay open."

/** The last name of [folder], as the project is called in a line. */
internal fun samePlaceName(folder: String): String = folder.trimEnd('/').substringAfterLast('/').ifEmpty { folder }

/** Why a settled thread still has its worktree, as the settle bar and the tooltip of its row say it. [reason] is the reason of the clean-up. */
fun worktreeKept(reason: String): String = "worktree kept: ${reason.trimEnd('.')}"

/**
 * Undo is offered only while it really undoes: once the thread's worktree folder has been removed, bringing the
 * thread back would not bring that back, so the bar says what happened instead.
 */
fun settleBar(threadId: String, title: String, worktreeRemoved: Boolean, kept: String? = null): SettleBar {
  val shown = if (title.length > 40) title.take(40).trimEnd() + "…" else title
  val worktree = when {
    worktreeRemoved -> " · worktree removed"
    // Why the worktree stays: the rule of the clean-up keeps it, so removing it was not offered.
    kept != null -> " · ${worktreeKept(kept)}"
    else -> ""
  }
  return SettleBar(threadId, "Settled \u201c$shown\u201d$worktree", canUndo = !worktreeRemoved, full = "Settled \u201c$title\u201d$worktree")
}


/**
 * Whether a press on a row opens its menu. A secondary press does. On macOS a primary press with Control held
 * does too, as it does in the rest of the system. The press is described by [secondary], [primary] and [control].
 */
fun opensRowMenu(secondary: Boolean, primary: Boolean, control: Boolean, mac: Boolean): Boolean = secondary || (mac && primary && control)


/** The bar after `New Thread on This Branch` for a thread whose [branch] is gone: it says so, and nothing was made. */
fun branchGoneBar(threadId: String, branch: String): SettleBar {
  // A branch's name is the repository's own text: one line of it, and cut in the bar.
  val name = j3.git.lineOf(branch.take(4_000), 1_000)
  val shown = if (name.length > 40) name.take(40).trimEnd() + "\u2026" else name
  return SettleBar(threadId, "Branch $shown is no longer there.", canUndo = false, full = "Branch $name is no longer there.")
}

/**
 * What the list's bar says after `New Thread on This Branch` when no thread was made: the branch is gone ([exists]
 * false), or it could not be looked up (null): then j3 does not know, and does not call it gone. Null for a branch that is there.
 */
fun branchBar(threadId: String, branch: String, exists: Boolean?): SettleBar? = when (exists) {
  true -> null
  false -> branchGoneBar(threadId, branch)
  null -> branchGoneBar(threadId, branch).let { gone ->
    fun said(text: String) = text.replace("Branch ", "j3 could not tell whether branch ").replace(" is no longer there.", " is still there.")
    gone.copy(text = said(gone.text), full = said(gone.full))
  }
}

/**
 * The bar after news of a settling that came some time after it, [update]. The news is shown while the bar is still
 * of that thread, or gone. A bar of a thread that was settled meanwhile stays: its Undo is the newer offer.
 */
fun barAfter(current: SettleBar?, update: SettleBar): SettleBar? = if (current == null || current.threadId == update.threadId) update else current

/**
 * The bar shown after a thread was settled. It is taken away again after [shownMs], unless a newer one has
 * replaced it by then.
 */
class SettleBars(
  private val scope: kotlinx.coroutines.CoroutineScope, private val shownMs: Long,
  /** The time now in milliseconds, of a clock that only goes on: when a bar's time is up is told by it too, not by the timer alone. */
  private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
  private val _bar = kotlinx.coroutines.flow.MutableStateFlow<SettleBar?>(null)

  val bar: kotlinx.coroutines.flow.StateFlow<SettleBar?> = _bar

  private val lock = Any()

  /** The number of the showing in force. Under [lock]. */
  private var shown = 0L

  /** When the bar in force is up, by [now]. Under [lock]. */
  private var until = 0L

  /** The settling in force of each thread that has one, by its number. Under [lock]. */
  private val settlements = HashMap<String, Long>()
  private var settled = 0L

  /** Shows the bar of a thread that was settled now. Gives the number of this settling, for [showLater]. */
  fun show(bar: SettleBar): Long {
    var settlement = 0L
    // One step with the showing: no news of an earlier settling of the thread comes between them.
    synchronized(lock) {
      put {
        settlement = ++settled
        settlements[bar.threadId] = settlement
        bar
      }
    }
    return settlement
  }

  /** Shows a bar that only says something, for [ms] (as long as any bar): it is no settling, and the news of one still comes after it. */
  fun say(bar: SettleBar, ms: Long = shownMs) = put(ms) { bar }

  /** Takes away the bar on show when it carries [act], and says whether it did: a word pressed after its time does nothing. */
  fun take(act: BarAct): Boolean = synchronized(lock) {
    if (_bar.value?.act != act || now() > until) return false
    _bar.value = null
    true
  }

  /**
   * News of the settling [settlement] of a thread that comes some time after it: see [barAfter]. News of a settling
   * that is over is not shown: the thread was brought back since, or settled once more.
   */
  fun showLater(bar: SettleBar, settlement: Long) {
    put { current -> if (settlements[bar.threadId] != settlement) null else barAfter(current, bar).takeIf { it === bar } }
  }

  /**
   * Shows the bar that [next] gives for the bar in force, and nothing new when it gives none. The look at the bar
   * in force, the new bar and the number of its showing are one step: no other bar comes between them.
   */
  private fun put(ms: Long = shownMs, next: (SettleBar?) -> SettleBar?) {
    // Each showing has its own number, and a timer only takes away the bar it was started for: two bars can be
    // equal, and an earlier timer that has already woken up must not remove a later one.
    val mine = synchronized(lock) {
      _bar.value = next(_bar.value) ?: return
      until = now() + ms
      ++shown
    }
    scope.launch {
      kotlinx.coroutines.delay(ms)
      synchronized(lock) { if (shown == mine) _bar.value = null }
    }
  }

  /** The thread was brought back: a bar of it has nothing left to offer, and news of its settling is no longer shown. */
  fun takeAway(threadId: String) {
    synchronized(lock) {
      settlements.remove(threadId)
      if (_bar.value?.threadId == threadId) _bar.value = null
    }
  }
}

/**
 * The automatic clean-up that followed the settling [settlement] of a thread has ended. When it removed the
 * thread's worktree and the thread is [stillSettled], the bar says so. That is late news: it does not take the
 * place of the bar of a thread that was settled meanwhile.
 */
fun cleanedAfterSettle(bars: SettleBars, settlement: Long, threadId: String, title: String, removed: Boolean, stillSettled: Boolean) {
  if (removed && stillSettled) bars.showLater(settleBar(threadId, title, worktreeRemoved = true), settlement)
}

/**
 * Whether the worktree asked about when [asked] was settled may still be removed, given the thread as it is [now].
 * The question stays open for as long as the user likes; in that time the thread may have been brought back.
 */
fun mayRemoveWorktree(asked: J3Thread, now: J3Thread?): Boolean =
  now != null && now.state == ThreadState.SETTLED && now.turnStartedAt == null && now.finishedAt == asked.finishedAt &&
  now.worktreePath == asked.worktreePath

/**
 * The question before the thread [title] is deleted, with what happens to its folder: a scratch folder stays, a
 * worktree stays or is removed as the settings say ([clean]), a project is not touched. j3's own folder
 * ([ownFolder]) is not named.
 */
fun deleteQuestion(title: String, folder: String, worktree: String?, branch: String?, clean: Boolean, scratch: Boolean, ownFolder: Boolean): String =
  "Delete the thread \"$title\" and its transcript? " + when {
    ownFolder -> "Files in its folder are not touched."
    scratch -> "Its scratch folder ${j3.shownFullPath(folder)} stays on disk."
    worktree != null -> deletedWorktreeNote(worktree, branch, clean)
    else -> "Files in the project are not touched."
  }

/** What the question before a deletion says about the thread's worktree. [clean]: the settings remove such worktrees. */
fun deletedWorktreeNote(worktree: String, branch: String?, clean: Boolean): String =
  if (clean) "Its worktree $worktree is removed when nothing in it would be lost. The branch $branch stays."
  else "Its worktree $worktree and branch $branch stay as they are."

/** `+48` and `−6`: the signs say which is which, also without the colours. */
fun linesText(lines: Pair<Int, Int>): Pair<String, String> = "+${lines.first}" to "\u2212${lines.second}"

/** The colour family of the state word at the right of a row's third line. */
enum class StateTone { DIM, AMBER, RED, GREEN, LINES }


/** How long something has been going on: `24s`, `1m 12s`, `1h 5m`. */
fun elapsed(seconds: Long): String {
  val s = seconds.coerceAtLeast(0)
  return when {
    s < 60 -> "${s}s"
    s < 3600 -> "${s / 60}m ${s % 60}s"
    else -> "${s / 3600}h ${s % 3600 / 60}m"
  }
}

/** The tone of the glyph of the pull request [pull]. */
private fun prToneOf(pull: j3.pulls.PullRef): PrTone = when (pull.state) {
  j3.pulls.PullState.MERGED -> PrTone.Merged
  j3.pulls.PullState.CLOSED -> PrTone.Closed
  j3.pulls.PullState.OPEN -> if (pull.draft) PrTone.Draft else PrTone.Open
}

/** What a row says for a thread with no project. */
const val NO_PROJECT = "No project"

/**
 * The colour of the dot of the project called [name], as its place in the kit's `project-1…8` ([j3.ui.kit.KitColor.projects]). It comes from the name
 * alone, so a project has the same colour in every list and at every start.
 */
fun projectColor(name: String): Int = Math.floorMod(name.fold(7) { sum, c -> sum * 31 + c.code }, j3.ui.kit.KitColor.projects.size)

/** At most this many marks of checking agents stand on a row. */
private const val CHECK_MARKS = 2

/**
 * The mark of the agent called [name]: the one j3 has for the name ([j3.threads.knownMark]), else its first two
 * letters, the first one a capital. `?` for no name.
 */
fun agentMark(name: String): String {
  j3.threads.knownMark(name)?.let { return it }
  val letters = name.trim().take(2)
  return if (letters.isEmpty()) "?" else letters.replaceFirstChar { it.uppercase() }
}

/** How long a turn has run, as a row says it: `48s` under a minute, then `6m`, then `1h 5m`. No seconds past a minute. */
fun shortElapsed(seconds: Long): String {
  val s = seconds.coerceAtLeast(0)
  return when {
    s < 60 -> "${s}s"
    s < 3600 -> "${s / 60}m"
    else -> "${s / 3600}h ${s % 3600 / 60}m"
  }
}

/** How long ago something happened, roughly: `now`, `7m`, `4h`, `1d`. */
private fun age(seconds: Long): String = when {
  seconds < 60 -> "now"
  seconds < 3600 -> "${seconds / 60}m"
  seconds < 86_400 -> "${seconds / 3600}h"
  else -> "${seconds / 86_400}d"
}

/**
 * Whether [thread], whose status is [status], is in Needs you: it waits for an answer, or its last turn failed or
 * met a limit that has not reset. A failure is there whether or not it was looked at: it stays what the thread
 * needs until the thread goes on or is settled.
 */
fun needsUser(thread: J3Thread, status: ThreadStatus): Boolean =
  thread.state == ThreadState.WAITING || status == ThreadStatus.FAILED || status == ThreadStatus.LIMITED || status == ThreadStatus.CONTINUE

/**
 * How the thread list is laid out, as an inbox: the idle threads the user pinned, then the threads that need the
 * user, the threads that work, the threads that are done and not settled, and the settled ones. Each thread is in
 * one section: a pinned thread that needs the user or works is with those, and a settled one with the settled.
 * Empty sections are left out. [waiting] says what each waiting thread waits for: see [waitingOf]. With [byProject]
 * the done threads are under their project's folder name, threads without a project last.
 */
fun threadsPanelState(
  given: List<J3Thread>, nowMs: Long = System.currentTimeMillis(), selectedId: String? = null,
  waiting: Map<String, Waiting> = emptyMap(), byProject: Boolean = false,
  /** Why the clean-up keeps the worktree of a settled thread, by the id of the thread. */
  kept: Map<String, String> = emptyMap(),
  /** What each thread that works or waits does at this moment: see [threadNow]. */
  doing: Map<String, ThreadNow> = emptyMap(),
  /** How many threads are archived where the list looks: the link under Settled says it ([j3.threads.archivedLink]). */
  archived: Int = 0,
  /** Every thread the store has, archived ones and those the filters leave out: a starter among them is not gone. */
  known: List<J3Thread> = given,
  /**
   * The threads with no project: their folder is a scratch folder. The caller asks the file system for them, off the
   * UI thread ([j3.threads.Scratch.isScratch]): this builder reads no file.
   */
  scratchIds: Set<String> = emptySet(),
  /** The agents that a thread had before: asked for the rows that are made alone. */
  before: (J3Thread) -> List<AgentBefore> = { emptyList() },
): ThreadsPanelState {
  // An archived thread is in no section: the sections are built from the rest.
  val threads = j3.threads.listed(given) { it.archivedAt }
  fun project(thread: J3Thread) =
    if (thread.id in scratchIds) SCRATCH else thread.projectPath.trimEnd('/').substringAfterLast('/').ifEmpty { thread.projectPath }
  fun agent(thread: J3Thread) = if (hasNoAgent(thread)) noAgentName() else AgentDefinitions.byId(thread.agentId)?.name ?: thread.agentId
  val statuses = threads.associate { it.id to threadStatus(it, selected = it.id == selectedId, nowMs = nowMs) }
  // A starter that is archived or filtered out is still there to open; one that was deleted is not.
  val present = known.associateBy { it.id }
  // The starter's title as it is now, or as it was when it started the thread; a review row stays as it is.
  fun starter(thread: J3Thread): StarterLink? = thread.startedBy?.takeIf { !thread.isReview && it.threadId != thread.id }?.let { by ->
    val now = present[by.threadId]
    StarterLink(j3.git.lineOf((now?.title ?: by.title).take(4_000), 1_000), now?.id)
  }
  fun status(thread: J3Thread) = statuses.getValue(thread.id)
  fun since(atMs: Long?) = atMs?.let { age(((nowMs - it) / 1000).coerceAtLeast(0)) } ?: ""
  fun row(thread: J3Thread, kind: RowKind, inPinned: Boolean = false): ThreadRow {
    val status = status(thread)
    val live = thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING
    val lines = if (live) null else thread.linesAdded?.let { added -> thread.linesRemoved?.let { removed -> (added to removed).takeIf { added > 0 || removed > 0 } } }
    val note = if (status == ThreadStatus.LIMITED) thread.limitedUntil?.let { "resets in ${duration(it - nowMs / 1000)}" } ?: "" else ""
    val waits = waiting[thread.id].takeIf { thread.state == ThreadState.WAITING }
    val scratch = thread.id in scratchIds
    // The third line: what is more urgent than the branch, or the branch. A thread with no project has no branch to say.
    val branch = thread.branch?.takeIf { !scratch }
    val urgent = if (kind != RowKind.NEEDS_YOU) null else when (status) {
      ThreadStatus.FAILED -> thread.problem
      ThreadStatus.LIMITED -> note.ifEmpty { null }
      else -> waits?.what
    }
    // A thread that works says what it runs or waits for, in the words of Details and the bottom bar.
    val does = if (kind == RowKind.WORKING) waitingLine(doing[thread.id], nowMs, short = true)?.text else null
    val detail = if (kind == RowKind.DRAFT) "not started" else urgent ?: branch
    return ThreadRow(
      threadId = thread.id,
      title = thread.title,
      // The count comes first: the end of a long subtitle is cut off.
      // A check that runs is said before the count: it is what the thread is doing now.
      checkMarks = thread.checkedBy.take(CHECK_MARKS).map { agentMark(it) to "Checked by $it" },
      talked = thread.talked.firstOrNull()?.let { talked ->
        val live = runCatching { j3.sessions.ThreadSessions.getInstance().store.get(talked.thread)?.title }.getOrNull() ?: talked.title
        j3.talk.talkedTo(live)
      }.orEmpty(),
      startedBy = starter(thread),
      projectLabel = if (scratch) NO_PROJECT else project(thread),
      projectMark = if (scratch) null else projectColor(project(thread)),
      agentId = if (hasNoAgent(thread)) "" else thread.agentId,
      agentName = agent(thread),
      before = before(thread),
      model = thread.modelId.takeIf { !hasNoAgent(thread) },
      pinned = thread.pinned,
      lastSaid = thread.lastSaid,
      now = j3.talk.waitRowWords(thread)?.takeIf { status == ThreadStatus.CONTINUE || (thread.state == ThreadState.IDLE && thread.liveWork == 0) }?.let { ThreadNow.OnGitHub(it) } ?: doing[thread.id],
      branch = branch,
      place = when {
        scratch -> "scratch folder"
        thread.worktreePath != null -> OWN_WORKTREE
        else -> "project folder"
      },
      prTone = thread.pull?.let { prToneOf(it) },
      prNumber = thread.pull?.let { "#${it.number}" },
      wait = waits,
      problem = thread.problem?.takeIf { status == ThreadStatus.FAILED },
      checking = j3.threads.checkingText(thread.subagents).takeIf { kept(thread) && live },
      subagentsWords = subagentsText(thread),
      checkedBy = thread.checkedBy,
      readOnly = thread.isReview,
      waiting = does.orEmpty(),
      worktree = urgent == null && kind != RowKind.DRAFT && branch != null && thread.worktreePath != null,
      agentMark = agentMark(agent(thread)),
      agentTip = listOfNotNull(agent(thread), thread.modelId).joinToString(" · "),
      children = subagentRows(thread, nowMs),
      tip = if (kind == RowKind.SETTLED && thread.worktreePath != null) kept[thread.id]?.let { why -> worktreeKept(why).replaceFirstChar { it.uppercase() } }.orEmpty() else "",
      status = status,
      selected = thread.id == selectedId,
      project = project(thread),
      pinMark = thread.pinned && !inPinned,
      lines = lines,
      note = note,
      chip = when (kind) {
        RowKind.NEEDS_YOU -> waits?.chip ?: status.label
        RowKind.DRAFT -> "draft"
        else -> ""
      },
      kind = kind,
      label = labelNamed(thread.label),
      pull = j3.pulls.pullChip(thread.pull, asked = thread.pullAsked, branch = thread.branch),
      pullTone = thread.pull?.let { j3.pulls.pullTone(it) },
      subtitle = listOfNotNull(j3.threads.checkingText(thread.subagents).takeIf { kept(thread) && live }, subagentsText(thread), detail, "read-only".takeIf { thread.isReview }).joinToString(" · "),
      unread = isUnread(thread, inFront = thread.id == selectedId),
      liveWork = thread.liveWork,
      inTerminal = inTerminal(thread),
      replyDone = worksBehind(thread, status) && thread.liveWork > 0,
      timeSaid = if (worksBehind(thread, status)) behindSince(thread)?.let { j3.ui.details.liveDurationSaid(nowMs - it) } else null,
      time = when {
        thread.state == ThreadState.WORKING -> thread.turnStartedAt?.let { shortElapsed((nowMs - it) / 1000) } ?: ""
        // How long the request has waited: from its tool call, else from the start of the turn.
        thread.state == ThreadState.WAITING -> (waits?.since ?: thread.turnStartedAt)?.let { shortElapsed((nowMs - it) / 1000) } ?: ""
        // After the reply the time counts from the start of the reply whose work lives (#79 L1); none when not known.
        worksBehind(thread, status) -> behindSince(thread)?.let { shortElapsed((nowMs - it) / 1000) } ?: ""
        // Line 2 says when the limit resets.
        status == ThreadStatus.LIMITED -> ""
        else -> since(thread.lastEndAt)
      },
    )
  }

  val groups = ArrayList<ThreadGroup>()
  val needing = threads.filter { it.state != ThreadState.SETTLED && needsUser(it, status(it)) }
  val needingIds = needing.mapTo(HashSet()) { it.id }
  // Above every section, and in no section's count.
  val drafts = threads.filter { isDraft(it) && it.id !in needingIds }
  if (drafts.isNotEmpty()) groups += ThreadGroup("", drafts.map { row(it, RowKind.DRAFT, inPinned = true) }, DRAFT_ID)
  val draftIds = drafts.mapTo(HashSet()) { it.id }
  // A thread whose background subagent runs counts as working, not Done, and not in a project's section.
  val behindIds = threads.filter { worksBehind(it, status(it)) }.mapTo(HashSet()) { it.id }
  val working = threads.filter { (it.state == ThreadState.WORKING && it.id !in needingIds) || it.id in behindIds }
  val workingIds = working.mapTo(HashSet()) { it.id }
  val idle = threads.filter { it.state == ThreadState.IDLE && it.id !in needingIds && it.id !in draftIds && it.id !in behindIds }
  // Pinned threads that are not settled stand at the very top (above Needs you and Working) and keep their live state.
  // Settling a pinned thread moves it to Settled.
  val pinned = threads.filter { it.pinned && it.state != ThreadState.SETTLED && it.id !in draftIds }
  val pinnedIds = pinned.mapTo(HashSet()) { it.id }
  fun pinnedKind(thread: J3Thread): RowKind = when {
    thread.id in needingIds -> RowKind.NEEDS_YOU
    thread.id in workingIds -> RowKind.WORKING
    else -> RowKind.DONE
  }
  if (pinned.isNotEmpty()) groups += ThreadGroup(PINNED, pinned.map { row(it, pinnedKind(it), inPinned = true) }, PINNED_ID)
  // By kind, then the longest wait first; a wait whose start is not known comes last in its kind.
  fun waitedFrom(thread: J3Thread): Long? = if (thread.state == ThreadState.WAITING) waiting[thread.id]?.since else thread.finishedAt
  val needingRows = needing.map { it to row(it, RowKind.NEEDS_YOU, inPinned = it.id in pinnedIds) }
    .sortedWith(compareBy({ needsYouRank(it.second) }, { waitedFrom(it.first) ?: Long.MAX_VALUE })).map { it.second }
  val shownNeeding = needingRows.filter { it.threadId !in pinnedIds }
  if (shownNeeding.isNotEmpty()) groups += ThreadGroup("Needs you", shownNeeding, NEEDS_YOU_ID)
  val shownWorking = working.filter { it.id !in pinnedIds }
  if (shownWorking.isNotEmpty()) groups += ThreadGroup("Working", shownWorking.map { row(it, RowKind.WORKING) }, WORKING_ID)
  val done = idle.filter { it.id !in pinnedIds }
  if (!byProject) {
    if (done.isNotEmpty()) groups += ThreadGroup("Done", done.map { row(it, RowKind.DONE) }, DONE_ID)
  }
  else {
    val (scratch, inProjects) = done.partition { it.id in scratchIds }
    // A project's section goes by an id of its own kind: its name may be that of one of the list's own sections.
    for ((name, ofProject) in inProjects.groupBy(::project).toSortedMap()) groups += ThreadGroup(name, ofProject.map { row(it, RowKind.DONE) }, id = "project:$name")
    // Threads with no project have nothing to be grouped by, so they share one group after the projects.
    if (scratch.isNotEmpty()) groups += ThreadGroup(SCRATCH, scratch.map { row(it, RowKind.DONE) }, id = "scratch")
  }
  val settled = threads.filter { it.state == ThreadState.SETTLED }
  if (settled.isNotEmpty()) groups += ThreadGroup("Settled", settled.map { row(it, RowKind.SETTLED) }, SETTLED_ID)
  // A review stands right under the thread it reviews when both are in one section. Not in Needs you: there the kind
  // and the wait give the order.
  for (i in groups.indices) if (groups[i].id != NEEDS_YOU_ID) groups[i] = groups[i].copy(rows = reviewsUnder(groups[i].rows, threads.mapNotNull { t -> t.reviewOf?.let { t.id to it.threadId } }.toMap()))
  // The bottom bar counts what the sections hold: its numbers and the heads of the sections agree.
  val summary = listOfNotNull(
    working.size.takeIf { it > 0 }?.let { "$it working" },
    needing.size.takeIf { it > 0 }?.let { if (it == 1) "1 needs you" else "$it need you" },
  ).joinToString(" · ")
  val said = doing.mapNotNull { (id, now) -> waitingLine(now, nowMs, short = true)?.text?.let { id to it } }.toMap()
  return ThreadsPanelState(groups, summary, needingRows.firstOrNull()?.threadId, needing.size, working.size, said, archivedLink = j3.threads.archivedLink(archived))
}

/**
 * The archived list, opened by the link under Settled in place of the thread list: its [title] (`Archived · 3`,
 * `Archived` with no row), its [rows], newest archived first, whether it offers `All projects` / `This project`
 * ([scopes]: only with a project in front and something archived), and the words of a list without rows ([empty]).
 */
data class ArchivedList(val title: String, val rows: List<j3.threads.ArchivedRow>, val scopes: Boolean, val all: Boolean, val empty: String?)

/**
 * How long ago a thread archived at [thenMs] was archived, at [nowMs], as the board says it: `today` within a day
 * (and for a clock that went back), `3d ago` within two weeks, `2w ago` within two months, then the day (`12 Oct`).
 */
fun archivedAgo(thenMs: Long, nowMs: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
  val days = (nowMs - thenMs).coerceAtLeast(0) / 86_400_000L
  return when {
    days < 1 -> "today"
    days < 14 -> "${days}d ago"
    days < 60 -> "${days / 7}w ago"
    else -> j3.palette.ago(thenMs, nowMs, zone)
  }
}

/**
 * Whether the archived list, [widthDp] wide at the font size [base], is drawn as ThreadListA.png A2 draws it 316 wide:
 * each row's words and buttons on one line, and the head with its choice. Narrower (A2 at 240), the choice and the
 * buttons go under the words. The bound grows with the font.
 */
fun archivedOnOneLine(widthDp: Int, base: Int = j3.ui.kit.KIT_BASE): Boolean = widthDp.toLong() * j3.ui.kit.KIT_BASE >= ARCHIVED_ONE_LINE_DP.toLong() * base

/** The narrowest archived list at the base font that keeps one line. */
private const val ARCHIVED_ONE_LINE_DP = 300

/** An ask for the archived list: [all] projects or this one, and its [number]: the list shown is that of the last ask. */
data class ArchivedAsk(val all: Boolean, val number: Long)

/**
 * The archived list that is shown, and the asks for it. A list read for an ask that is not the last one, a Back
 * pressed meanwhile among them, is never shown however late its reading ends: the ask and the showing are one step.
 */
class ArchivedShown {
  private var number = 0L
  private val _asks = kotlinx.coroutines.flow.MutableStateFlow<ArchivedAsk?>(null)
  private val _shown = kotlinx.coroutines.flow.MutableStateFlow<ArchivedList?>(null)

  /** The last ask; null while the list is closed. */
  val asks: kotlinx.coroutines.flow.StateFlow<ArchivedAsk?> = _asks

  /** The list on show; null while it is closed or not read yet. */
  val shown: kotlinx.coroutines.flow.StateFlow<ArchivedList?> = _shown

  /** Opens the list ([all]: of every project) or closes it (null): closed at once. */
  @Synchronized
  fun ask(all: Boolean?) {
    number++
    _asks.value = all?.let { ArchivedAsk(it, number) }
    if (all == null) _shown.value = null
  }

  /** Shows [list], read for [ask], if that is still the last ask. Says whether it is shown. */
  @Synchronized
  fun publish(ask: ArchivedAsk, list: ArchivedList): Boolean {
    if (_asks.value != ask) return false
    _shown.value = list
    return true
  }
}

/**
 * The archived list for each ask of [asks], read again with each of [changes], on [on] by [read], which asks the
 * file system. A read under way is given up for a newer ask or change. Each list goes with the ask it was read for:
 * [ArchivedShown.publish] shows it only for the last ask.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
fun archivedFeed(
  asks: kotlinx.coroutines.flow.Flow<ArchivedAsk?>, changes: kotlinx.coroutines.flow.Flow<Any?>, on: kotlinx.coroutines.CoroutineDispatcher, read: (all: Boolean) -> ArchivedList,
): kotlinx.coroutines.flow.Flow<Pair<ArchivedAsk, ArchivedList>> =
  kotlinx.coroutines.flow.combine(asks, changes) { ask, _ -> ask }
    .mapLatest { ask ->
      ask?.let {
        try {
          it to kotlinx.coroutines.withContext(on) { read(it.all) }
        }
        catch (e: kotlinx.coroutines.CancellationException) {
          throw e
        }
        catch (_: Exception) {
          // A list that could not be read is not shown; the next ask or change reads it again.
          null
        }
      }
    }
    .filterNotNull()

/**
 * What the archived list is read again for: [facts] (what it shows depends on) at each of [revisions], only when
 * they changed. A thread that streams changes the store many times a second and the list not at all.
 */
fun archivedChanges(revisions: kotlinx.coroutines.flow.Flow<Any?>, facts: () -> Any?): kotlinx.coroutines.flow.Flow<Any?> =
  revisions.map {
    try {
      Read(facts())
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (_: Exception) {
      // Not read this time: the next revision asks again.
      null
    }
  }.filterNotNull().map { it.facts }.distinctUntilChanged()

private class Read(val facts: Any?)

/**
 * What the archived list shows depends on, compared as it is in memory: the archived threads among [threads] (with
 * whether each is being deleted, [deleting]), the project picked in the switcher ([picked]), the project of the
 * thread in front ([front]) unless it is being deleted, and the hour of [nowMs], for the ages the rows say.
 */
fun archivedFacts(threads: List<J3Thread>, deleting: (String) -> Boolean, picked: String?, front: String?, nowMs: Long): Any =
  listOf(
    threads.filter { it.archivedAt != null }.map { listOf(it.id, it.title, it.projectPath, it.archivedAt, deleting(it.id)) },
    picked,
    threads.firstOrNull { it.id == front && !deleting(it.id) }?.projectPath,
    nowMs / 3_600_000L,
  )

/** What a list of archived threads of only this project says when that project has none. */
const val ARCHIVED_NONE_HERE = "Nothing of this project is archived."


/**
 * [rows] with each review row ([reviewOf]: review thread to reviewed thread) moved right under the row of the thread
 * it reviews and marked so, when that row is among them; else the review stays where it was, unmarked.
 */
fun reviewsUnder(rows: List<ThreadRow>, reviewOf: Map<String, String>): List<ThreadRow> {
  val present = rows.mapTo(HashSet()) { it.threadId }
  val moved = rows.filter { reviewOf[it.threadId]?.let { of -> of in present && of != it.threadId } == true }
  if (moved.isEmpty()) return rows
  val movedIds = moved.mapTo(HashSet()) { it.threadId }
  val out = ArrayList<ThreadRow>(rows.size)
  for (row in rows) {
    if (row.threadId in movedIds) continue
    out += row
    for (review in moved) if (reviewOf[review.threadId] == row.threadId) out += review.copy(reviews = true)
  }
  return out
}

/** The [settled] thread without what ends with it: its waits, its changes on GitHub that nobody answered, what j3 had to tell its agent, and the open questions. */
internal fun endedWithSettle(settled: J3Thread): J3Thread = j3.talk.endIssuesOfSettled(j3.talk.endWaitsOfSettled(j3.threads.dropDurableOfSettled(settled))).copy(questionsEndedAt = System.currentTimeMillis())

/**
 * Settles the thread [threadId] ([settle]) or brings it back, decided on the thread as it is at the write
 * ([stateAfterSettle]). What a settled thread waited for, what j3 had to tell its agent and the questions of the agent end with it. Returns the thread when it is now in the asked state; null when it is gone or was left as it was.
 */
fun settleInStore(store: j3.threads.ThreadStore, threadId: String, settle: Boolean): J3Thread? {
  val thread = try {
    store.update(threadId) { now ->
      // Its program works in the folder, and what it did is still to come back.
      if (settle && inTerminal(now)) return@update now
      val next = stateAfterSettle(now.state, settle)?.let { now.copy(state = it) } ?: return@update now
      if (settle) endedWithSettle(next) else next
    }
  }
  catch (_: IllegalStateException) {
    return null
  }
  return thread.takeIf { it.state == (if (settle) ThreadState.SETTLED else ThreadState.IDLE) }
}

/** How often the thread list reads the transcripts of the threads that work, at most, while chunks stream in. */
const val THREAD_LIST_LOOK_MS = 200L

/**
 * The revision of the store, as the thread list looks at it. A change of a thread record (a state, an unread mark,
 * a title) comes at once. What streams in without changing a record, the chunks of a working thread, comes at most
 * every [THREAD_LIST_LOOK_MS], and the last one is delivered at the end of its period. A [StateFlow] never completes,
 * so no value is lost at the end. [everyMs] is the period; a test makes it long. [records] is the thread list as the store has it now.
 */
@OptIn(kotlinx.coroutines.FlowPreview::class)
fun StateFlow<Long>.threadListLooks(everyMs: Long = THREAD_LIST_LOOK_MS, records: () -> List<J3Thread>): Flow<Long> {
  var last = records()
  val changed = filter {
    val now = records()
    (!sameRecords(last, now)).also { last = now }
  }
  return merge(sample(everyMs).onStart { emit(0L) }, changed)
}

/** True when [now] holds the very thread records [before] holds: the store gives the same object for a thread that did not change. */
fun sameRecords(before: List<J3Thread>, now: List<J3Thread>): Boolean =
  before.size == now.size && before.indices.all { before[it] === now[it] }
