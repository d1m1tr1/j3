package j3.talk

import j3.git.lineOf
import j3.permissions.PermissionMode
import j3.permissions.label
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TurnOutcome
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/*
 * A thread whose agent starts a new thread, the pure parts: what a `start_thread` call asks for, whether it may
 * start one now, the mode of the new thread, the note that tells the starter how the first turn ended, and
 * whether a thread may stop a thread. Nothing here makes, stores or stops a thread.
 *
 * The new thread gets no wider rights than its starter: the same project, the starter's mode or a stricter one,
 * never Full access. A thread that an agent started always asks the user before it starts one.
 */

const val TOOL_START: String = "start_thread"
const val TOOL_STOP: String = "stop_thread"
const val TOOL_LIST_STARTED: String = "list_started_threads"
internal const val STARTED_LIST_MAX = 50
const val START_SETTING: String = "Threads may start threads"
const val START_SETTING_LINE: String = "In the same project, in the mode of the thread that asks or a stricter one. A thread that an agent started always asks."
const val START_TURN_LIMIT: Int = 3
const val START_HOUR_LIMIT: Int = 10

const val REFUSED_START_OFF: String = "Refused: threads may not start threads in this project."
const val REFUSED_START_TURN: String = "Refused: $START_TURN_LIMIT threads in one turn is the limit."
const val REFUSED_START_HOUR: String = "Refused: $START_HOUR_LIMIT threads in one hour is the limit."
const val REFUSED_NO_PROJECT: String = "Refused: a thread with no project does not start threads."
const val REFUSED_NO_REPOSITORY: String = "Refused: the project is no Git repository, so the thread cannot have a worktree."
const val REFUSED_NOT_STARTER: String = "Refused: this thread did not start that thread."
const val REFUSED_NOT_RUNNING: String = "Refused: that thread is not running."

private const val NEEDS_TEXT = "$TOOL_START needs \"text\"."
private const val TOO_LONG = "The first message is too long: 20,000 characters is the limit."
private const val WORKTREE_WORD = "$TOOL_START: \"worktree\" is true or false."
private const val AGENT_WORD = "$TOOL_START: \"agent\" is the name of an agent."
private const val NO_SUCH_THREAD = "No such thread."
private const val GIVEN_TITLE_MAX = 120
private const val TEXT_TITLE_MAX = 60
private const val NAME_MAX = 60

/** What a `start_thread` call asks for, checked. [agent] and [worktree] are null when the call does not say: the caller's defaults apply. */
data class StartAsk(
  val text: String, val title: String, val agent: String?, val worktree: Boolean?,
  /** The base branch that the card named: Start makes the worktree from it, or nothing. Null for none named. */
  val base: String? = null,
  /** The mode that the card named: Start makes the thread in it, or nothing. Null when no card was shown. */
  val mode: PermissionMode? = null,
  /** The program that the card named, by [agent] and its command: Start makes the thread for it, or nothing. Null when no card was shown. */
  val agentIs: j3.threads.AgentIdentity? = null,
)

/** What a starter started before the start that is asked about: since its turn began, and in the last hour. */
data class StartCounts(val thisTurn: Int, val lastHour: Int)

/** [text] on one line, at most [max] characters, never half of a character that takes two places. */
private fun oneLine(text: String, max: Int): String {
  // Trimmed before the bound: leading spaces must not fill the room of the words.
  val line = lineOf(text.trimStart().take(4 * max), max).trim()
  return if (line.isNotEmpty() && line.last().isHighSurrogate()) line.dropLast(1) else line
}

/**
 * The arguments of a `start_thread` call, or the error for the agent. `text` is required, not blank, at most
 * 20,000 characters. `title` is one line of at most 120; none or a blank one: the first line of `text` that is
 * not blank, cut at 60. `agent` is a name or nothing. `worktree` is true, false or nothing.
 */
fun startAsk(params: JsonObject): Any {
  val text = string(params["text"])
  if (text == null || text.isBlank()) return ToolReply.Error(NEEDS_TEXT)
  if (text.length > MESSAGE_MAX) return ToolReply.Error(TOO_LONG)
  val agentValue = params["agent"]?.takeIf { it !is JsonNull }
  val agent = if (agentValue == null) null else string(agentValue) ?: return ToolReply.Error(AGENT_WORD)
  val worktreeValue = params["worktree"]?.takeIf { it !is JsonNull }
  val worktree = if (worktreeValue == null) null
  else (worktreeValue as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: return ToolReply.Error(WORKTREE_WORD)
  val given = string(params["title"])?.let { oneLine(it, GIVEN_TITLE_MAX) }.orEmpty()
  val title = given.ifEmpty { oneLine(text.lineSequence().first { it.isNotBlank() }, TEXT_TITLE_MAX) }
  return StartAsk(text, title, agent?.trim()?.ifEmpty { null }, worktree)
}

private fun string(value: Any?): String? = (value as? JsonPrimitive)?.takeIf { it.isString }?.content

/**
 * Whether [self] may start a thread now, by its project's [level] and what it started before ([counts]). What can
 * never start is refused first, so the user is not asked about it: a thread with no project ([scratch], or no
 * path), a level that is off, the fourth start of a turn, the eleventh of an hour. Then a thread that an agent
 * started ([startedByAgent]) asks whatever the level; else the level asks or lets it start.
 */
fun mayStart(level: Level, self: ThreadFacts, startedByAgent: Boolean, counts: StartCounts, scratch: Boolean): Delivery = when {
  scratch || self.project.isBlank() -> Delivery.Refuse(REFUSED_NO_PROJECT)
  level == Level.OFF -> Delivery.Refuse(REFUSED_START_OFF)
  counts.thisTurn >= START_TURN_LIMIT -> Delivery.Refuse(REFUSED_START_TURN)
  counts.lastHour >= START_HOUR_LIMIT -> Delivery.Refuse(REFUSED_START_HOUR)
  level == Level.ASK || startedByAgent -> Delivery.Ask
  else -> Delivery.Deliver
}

/**
 * The mode of a new thread that a thread in mode [starter] starts, for an agent that has [modes]. Full access
 * becomes Supervised; any other mode stays. A mode that the agent does not have becomes Supervised. Never Full
 * access. A Plan thread keeps Supervised as its mode after the plan; the caller sets that.
 */
fun startedMode(starter: PermissionMode, modes: Set<PermissionMode>): PermissionMode {
  val wanted = if (starter == PermissionMode.FULL_ACCESS) PermissionMode.SUPERVISED else starter
  return if (wanted in modes) wanted else PermissionMode.SUPERVISED
}

/** The words of the note for [outcome]. */
fun outcomeWords(outcome: TurnOutcome): String = when (outcome) {
  TurnOutcome.DONE -> "finished"
  TurnOutcome.FAILED -> "failed"
  TurnOutcome.STOPPED -> "stopped"
  TurnOutcome.LIMITED -> "failed (usage limit)"
}

private const val NOT_TAKEN_WORDS = "failed (its first message was not taken)"

private fun noteSentence(title: String, id: String, words: String, canRead: Boolean): String =
  "Started thread \"${inHead(title)}\" (id ${inHead(id)}$NOTE_MARK$words." + if (canRead) " Read it with $TOOL_READ." else ""

/**
 * The note's sentence: `Started thread "Fix the tests" (id t-41) ended its first turn: finished.` With [canRead]
 * (the starter has `read_thread`), ` Read it with read_thread.` follows.
 */
fun noteText(title: String, id: String, outcome: TurnOutcome, canRead: Boolean): String = noteSentence(title, id, outcomeWords(outcome), canRead)

/** What the chat says after the title of the thread that a note is about. */
const val NOTE_FROM_J3: String = " · note from j3"

/** The note's [sentence] in three parts: before the outcome word, the word, after it. Null for a text that is no note. */
fun noteParts(sentence: String): Triple<String, String, String>? {
  // The last mark: a title can say the same words, and it stands before the outcome.
  val at = sentence.lastIndexOf(NOTE_MARK).takeIf { it >= 0 } ?: return null
  val from = at + NOTE_MARK.length
  val end = sentence.indexOf('.', from).takeIf { it > from } ?: return null
  return Triple(sentence.substring(0, from), sentence.substring(from, end), sentence.substring(end))
}

private const val NOTE_MARK = ") ended its first turn: "

/** The note's sentence for a new thread whose first message was not taken. */
fun notTakenNoteText(title: String, id: String, canRead: Boolean): String = noteSentence(title, id, NOT_TAKEN_WORDS, canRead)

/** The reply to the starter's agent when the new thread was made and took its first message. */
fun startedReply(title: String, id: String): String = "Started \"${shown(title)}\" (id ${shown(id)}). One note comes when its first turn ends."

/** The problem line of a new thread whose first message was not taken. */
const val FIRST_NOT_TAKEN: String = "Its first message was not taken."

/** The reply to a start whose project folder is no folder now. */
const val REFUSED_PROJECT_GONE: String = "Refused: the project folder is gone."

/** The reply to a start with a worktree when git could not tell which branches the project has. */
const val REFUSED_BRANCHES_UNREAD: String = "Refused: j3 could not read the project's branches, so the thread cannot have a worktree now."

/** The reply to a start that failed before its thread was made. */
const val START_NOT_MADE: String = "Not started: j3 could not make the thread."

/** The reply to a start that asked the user and got no answer. */
const val START_NOT_ANSWERED: String = "Not started: nobody answered."

/** Where a new thread works, as the start's line and card say it: `shop · this folder`, `shop · worktree of its own, from main`. */
fun startPlace(project: String, worktree: Boolean, base: String?): String =
  projectName(project) + " · " + when {
    !worktree -> "this folder"
    base == null -> "worktree of its own"
    else -> "worktree of its own, from $base"
  }

/** The reply to the starter's agent when the new thread was made but its first message was not taken. */
fun notTakenReply(title: String, id: String): String = "Started \"${shown(title)}\" (id ${shown(id)}), but its first message was not taken."

internal const val NOTE_HEAD = "[j3: a note about a thread this thread started. It is not from the user.]"
internal const val NOTE_END = "[j3: end of that note]"
private const val NOTE_ROOM = 2_000

/** The note as the starter's agent reads it: j3's head line, the sentence quoted line by line, j3's closing line. No line of the sentence can end the note. */
fun wrapNote(sentence: String): String = NOTE_HEAD + "\n" + quoteWithin(sentence, NOTE_ROOM) + "\n" + NOTE_END

/**
 * Why [self] may not stop [target] (null when it may). [startedBy] is the id of the thread that started [target];
 * [running] says whether a turn of it runs. An unknown thread and one of another project are no such thread.
 * Only a thread that [self] itself started, and only while a turn of it runs.
 */
fun stopRefusal(self: ThreadFacts, target: ThreadFacts?, startedBy: String?, running: Boolean): String? = when {
  target == null || target.project != self.project -> NO_SUCH_THREAD
  startedBy != self.id || target.id == self.id -> REFUSED_NOT_STARTER
  !running || target.archived || target.state == ThreadState.SETTLED -> REFUSED_NOT_RUNNING
  else -> null
}

/** The part of stop_thread's check that can be made from the stored state. */
internal fun J3Thread.hasRunningTurn(): Boolean =
  state == ThreadState.WORKING || (state == ThreadState.WAITING && turnStartedAt != null)

/** Only stored children of this caller count. A title, a continued thread or a shared project does not confer ownership. */
internal fun J3Thread.directChildOf(self: ThreadFacts): Boolean =
  id != self.id && startedBy?.threadId == self.id && projectPath == self.project && LISTED_ID.matches(id)

/** A bounded snapshot, newest update first as supplied by the store. No transcript, notes, paths or agent output. */
internal fun startedThreads(
  self: ThreadFacts,
  children: List<J3Thread>,
  messaging: Boolean,
  facts: (J3Thread) -> ThreadFacts,
  canStop: (String) -> Boolean,
): String = buildJsonObject {
  put(TOOL_READ, messaging)
  put(TOOL_SEND, messaging)
  putJsonArray("threads") {
    for (child in children.take(STARTED_LIST_MAX)) {
      val of = facts(child)
      val allowed = stopRefusal(self, of, child.startedBy?.threadId, child.hasRunningTurn()) == null
      add(buildJsonObject {
        put("id", child.id)
        put("title", oneLine(j3.sessions.titleWithoutSecrets(child.title, child.firstPrompt, emptyList()), GIVEN_TITLE_MAX))
        put("state", child.state.name.lowercase())
        put("lastOutcome", child.outcome?.let { JsonPrimitive(it.name.lowercase()) } ?: JsonNull)
        put("agent", oneLine(of.agent, NAME_MAX))
        put("archived", of.archived)
        put("stoppable", allowed && canStop(child.id))
      })
    }
  }
  put("truncated", children.size > STARTED_LIST_MAX)
}.toString()

/** The head of the muted line in a stopped thread: `Stopped by <starter> · 14:09`. */
const val STOPPED_BY: String = "Stopped by"

/** The word of the step line in the starter after a stop: `Stopped <title>`, the time at the right. */
const val STOPPED_WORD: String = "Stopped"

/** The line in the thread that [title] stopped at [at], as one text: for a screen reader and for find. */
fun stoppedByWords(title: String, at: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String = "$STOPPED_BY $title · ${startClock(at, zone)}"

/** The step line in the starter that stopped the thread [title] at [at], as one text: for a screen reader and for find. */
fun startedStoppedWords(title: String, at: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String = "$STOPPED_WORD $title · ${startClock(at, zone)}"

/** The reply to the starter's agent after a stop. */
fun stoppedReply(title: String): String = "Stopped \"${shown(title)}\"."

/**
 * The agent of a new thread that [asked] names, by id or shown name, case aside, among [offered] (id and name, as
 * the pickers offer them now); none asked: [starterAgent], also only when it is offered now. Replay is offered only to a Replay starter. The id, or
 * null with the names that may be asked for.
 */
fun startAgent(asked: String?, starterAgent: String, offered: List<Pair<String, String>>): Pair<String?, List<String>> {
  val replay = j3.agents.AgentDefinitions.replay.id
  val choices = offered.filter { it.first != replay || starterAgent == replay }
  val found = if (asked == null) choices.firstOrNull { it.first == starterAgent }
              else choices.firstOrNull { it.first.equals(asked, ignoreCase = true) } ?: choices.firstOrNull { it.second.equals(asked, ignoreCase = true) }
  return found?.first to choices.map { it.second }
}

/** The error for an `agent` that names none of [names], the agents that the pickers offer now. */
fun noSuchAgent(names: List<String>): String = "j3 has no agent of that name. Its agents: ${names.joinToString(", ") { inHead(it, NAME_MAX) }}."

/** The foot of the start card: `It waits for you · 2 more can start in this turn`. */
fun startCardFoot(left: Int): String = "It waits for you · ${maxOf(left, 0)} more can start in this turn"

/** The start card's words (the drawing, frame 1 and 2). */
const val START_CARD_TITLE: String = "Start a new thread?"
const val START_CARD_LINE: String = "The agent of this thread asks to start a new thread."
const val STARTED_CARD_TITLE: String = "Started a new thread"
const val DONT_START: String = "Don't start"
const val START_BUTTON: String = "Start"

/** The labels of the card's rows of facts, in their order. */
val START_CARD_ROWS: List<String> = listOf("Agent", "Place", "Mode", "Title")

/** The reply to a start that the user answered with `Don't start`. */
const val START_DENIED: String = "Not started: the user said no."

/** The quiet line of a card answered with `Don't start`. */
private const val YOU_SAID_NO = "Not started: you said no."

/**
 * The Mode row of the card: the shown name of [mode], then `, as this thread` when it is [starterMode], else
 * `, stricter than this thread`. Both are [PermissionMode] names. A mode that j3 does not know is shown as it is.
 */
fun startModeWords(mode: String, starterMode: String?): String {
  val known = PermissionMode.entries.firstOrNull { it.name == mode }
  val shown = known?.label ?: lineOf(mode, 40)
  return when {
    starterMode == null || known == null -> shown
    starterMode == mode -> "$shown, as this thread"
    else -> "$shown, stricter than this thread"
  }
}

/** The project's name and where in it, of a [place] of [startPlace]: `shop` and `worktree of its own, from main`. */
fun placeParts(place: String): Pair<String, String> = place.substringBefore(" · ") to place.substringAfter(" · ", "")

/**
 * The card after it was answered, as one quiet line: `Not started: you said no.`, `Not started: nobody answered.`,
 * or the rule's [reason] after Start. Null while it waits and for a start: they are drawn as a card and as a line.
 */
fun startOutcome(state: String, reason: String?): String? = when (state) {
  "asked", "started", "allowed" -> null
  "denied" -> YOU_SAID_NO
  "refused" -> reason ?: START_NOT_ANSWERED
  else -> START_NOT_ANSWERED
}

private val CLOCK = java.time.format.DateTimeFormatter.ofPattern("HH:mm")

/** The time [at] as the lines of a start say it: `14:02`, on the 24-hour clock of [zone]. */
fun startClock(at: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String =
  java.time.Instant.ofEpochMilli(at).atZone(zone).format(CLOCK)

/** The last line of the started card: `You pressed Start at 14:02`. */
fun pressedStart(at: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String = "You pressed $START_BUTTON at ${startClock(at, zone)}"

/** What a screen reader says of the link to the thread [title]. */
fun openWords(title: String): String = "Open $title"

/** The reply, and the quiet line, when Start would make something other than the card showed. Nothing counts. */
const val START_CHANGED: String = "Not started: the thread changed after the card was shown."

/** What Enter presses on the card: the focused button, so `Don't start` when it has the focus ([dontStartFocused]), else Start. True for Start. */
fun startCardEnter(dontStartFocused: Boolean): Boolean = !dontStartFocused

/** The reply to a start under Allowed whose project asks now, or whose level changed while the thread was about to be made. */
const val START_SETTING_CHANGED: String = "Not started: the setting changed. Start it again to be asked."

/** The reply to a start under Allowed whose thread changed its mode while the thread was about to be made. */
const val START_MODE_CHANGED: String = "Not started: this thread's mode changed. Start it again."

/** The reply to a start under Allowed whose thread was stopped while the new thread was prepared. */
const val START_STOPPED: String = "Not started: this thread was stopped."
