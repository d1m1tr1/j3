package j3.threads

import j3.agents.AgentEvent
import j3.agents.FileDiff
import j3.agents.ToolStatus
import j3.permissions.isPlanReview

/** The most characters of one tool output a transcript keeps. */
const val OUTPUT_MAX_CHARS = 200_000

/** The most characters of one side of a file diff a transcript keeps. A diff with a longer side keeps none. */
const val DIFF_SIDE_MAX_CHARS = 1_000_000

/**
 * [text] cut to [OUTPUT_MAX_CHARS]: its start, a line that says how many characters were left out, and its end. The
 * number is true: the mark takes room from the end, and the number counts that too. The cut is made from the whole
 * text each time, so an output that grows keeps one mark.
 *
 * [missing] is for a [text] that lost so many characters in its middle before: they are counted too. It has more than
 * [OUTPUT_MAX_CHARS] / 2 characters on each side of that place.
 */
fun capOutput(text: String, missing: Int = 0): String {
  if (text.length + missing <= OUTPUT_MAX_CHARS) return text
  val head = OUTPUT_MAX_CHARS / 2
  var left = text.length + missing - OUTPUT_MAX_CHARS
  // The number is in the mark and the mark takes room from the end: the two settle after a few rounds.
  repeat(4) {
    val mark = markOf(left)
    val (headEnd, tailStart) = cutAt(text, head, OUTPUT_MAX_CHARS - head - mark.length)
    val now = tailStart - headEnd + missing
    if (now == left) return text.substring(0, headEnd) + mark + text.substring(tailStart)
    left = now
  }
  val mark = markOf(left)
  val (headEnd, tailStart) = cutAt(text, head, OUTPUT_MAX_CHARS - head - mark.length)
  return text.substring(0, headEnd) + markOf(tailStart - headEnd + missing) + text.substring(tailStart)
}

private fun markOf(left: Int) = "\n[j3: ${"%,d".format(java.util.Locale.ROOT, left)} characters left out]\n"

/** Where to cut [text] to keep [head] characters at the start and [tail] at the end, never inside a surrogate pair. */
private fun cutAt(text: String, head: Int, tail: Int): Pair<Int, Int> {
  val headEnd = if (text[head - 1].isHighSurrogate()) head - 1 else head
  val tailStart = (text.length - tail).let { if (text[it].isLowSurrogate()) it + 1 else it }
  return headEnd to tailStart
}

/** [diff], or its path alone and marked [FileDiff.tooLarge] when a side is longer than [DIFF_SIDE_MAX_CHARS]. */
fun capped(diff: FileDiff): FileDiff =
  if ((diff.before?.length ?: 0) > DIFF_SIDE_MAX_CHARS || (diff.after?.length ?: 0) > DIFF_SIDE_MAX_CHARS) FileDiff(diff.path, null, null, tooLarge = true)
  else diff

/**
 * Folds one turn's agent events into transcript items. Streamed text arrives in many small chunks; each run of
 * chunks grows a single item, so a long answer is one row however many pieces it came in.
 *
 * Keys carry the turn number, so a second turn never overwrites rows of the first even when the agent reuses ids.
 *
 * [part] is for a turn that the agent starts by itself. With a part above 0, each key starts with `t<turn>-o<part>-`
 * in place of `t<turn>-`. So the rows of such a turn never replace the rows of the turn that they belong to.
 *
 * [agentId] is the agent whose events these are: a row that asks for a sign-in names it.
 */
class TranscriptReducer(private val turn: Int, part: Int = 0, private val agentId: String? = null, private val now: () -> Long = System::currentTimeMillis) {
  private enum class Run { NONE, MESSAGE, THOUGHT }

  /** What each key of this reducer starts with. */
  private val head = if (part > 0) "t$turn-o$part" else "t$turn"

  private var run = Run.NONE
  private var messages = 0
  private var messageStartedAt: Long? = null
  private var thoughts = 0
  private var notices = 0
  private val text = StringBuilder()
  private val toolCalls = HashMap<String, TranscriptItem.ToolCall>()
  private val runningTaskStartedAt = HashMap<String, Long>()

  /**
   * The new or replaced item, or null when the event leaves nothing to store. With [stopped] the user has asked for
   * the turn to stop: a call that ends as failed from then on is marked as interrupted. A plan review is not, as in [close].
   */
  fun apply(event: AgentEvent, stopped: Boolean = false, runRevision: String? = null): TranscriptItem? = when (event) {
    is AgentEvent.MessageChunk -> {
      if (run != Run.MESSAGE) { run = Run.MESSAGE; messages++; text.setLength(0); messageStartedAt = now() }
      text.append(event.text)
      TranscriptItem.AgentMessage("$head-m$messages", text.toString(), startedAt = messageStartedAt)
    }
    is AgentEvent.ThoughtChunk -> {
      if (run != Run.THOUGHT) { run = Run.THOUGHT; thoughts++; text.setLength(0) }
      text.append(event.text)
      TranscriptItem.Thought("$head-th$thoughts", text.toString())
    }
    is AgentEvent.PlanUpdated -> {
      run = Run.NONE
      val ts = now()
      val activeKeys = HashSet<String>()
      val stamped = event.entries.map { entry ->
        if (entry.running && !entry.done) {
          val k = plainLine(entry.text).trim()
          activeKeys += k
          val since = entry.startedAt ?: runningTaskStartedAt.getOrPut(k) { ts }
          entry.copy(startedAt = since)
        }
        else entry.copy(startedAt = null)
      }
      runningTaskStartedAt.keys.retainAll(activeKeys)
      TranscriptItem.Plan("$head-plan", stamped, ts)
    }
    is AgentEvent.ToolCallStarted -> {
      run = Run.NONE
      val before = toolCalls[event.id]
      val call = if (before == null) {
        TranscriptItem.ToolCall(
          toolKey(event.id), event.title, event.kind, ToolStatus.PENDING, paths = event.paths,
          startedAt = now(), parent = parentKey(event.id, event.parent), toolName = event.toolName, subject = named(event.toolName, event.subject),
          answered = false, runRevision = runRevision, command = event.command, description = event.description, report = event.report,
        )
      }
      else {
        // Announced again, or after an update of it came first: how it ended and what it gave stay.
        before.copy(
          title = event.title, kind = if (isPlanReview(before.kind)) before.kind else event.kind, paths = (before.paths + event.paths).distinct(),
          interrupted = before.interrupted && !isPlanReview(event.kind),
          parent = before.parent ?: parentKey(event.id, event.parent), toolName = before.toolName ?: event.toolName,
          subject = before.subject ?: named(before.toolName ?: event.toolName, event.subject),
          command = laterCommand(before.command, event.command), description = before.description ?: event.description,
          report = event.report ?: before.report, runRevision = before.runRevision ?: runRevision,
        )
      }
      call.also { toolCalls[event.id] = it }
    }
    is AgentEvent.ToolCallUpdated -> {
      run = Run.NONE
      val before = toolCalls[event.id] ?: TranscriptItem.ToolCall(toolKey(event.id), event.title ?: UNNAMED_CALL, "other", ToolStatus.PENDING, startedAt = now(), answered = false)
      val status = event.status ?: before.status
      val output = event.output?.let(::capOutput)
      // A plan review stays one: no later update may turn it into a tool call that a mode answers by itself.
      val kind = if (isPlanReview(before.kind)) before.kind else event.kind ?: before.kind
      before.copy(
        title = event.title ?: before.title,
        kind = kind,
        status = status,
        // Only the first end counts here too: a call that failed before the Stop stays failed.
        interrupted = !isPlanReview(kind) && (before.interrupted || (stopped && status == ToolStatus.FAILED && before.endedAt == null)),
        output = output ?: before.output,
        // When the call last said something new: a command that says nothing for long is marked so, and nothing else.
        outputAt = if (output != null && output != before.output) now() else before.outputAt,
        diff = event.diff?.let(::capped) ?: before.diff,
        paths = (before.paths + event.paths).distinct(),
        // The first end counts: agents repeat a final status with more output.
        endedAt = before.endedAt ?: if (status == ToolStatus.DONE || status == ToolStatus.FAILED) now() else null,
        parent = before.parent ?: parentKey(event.id, event.parent),
        toolName = before.toolName ?: event.toolName,
        subject = before.subject ?: named(before.toolName ?: event.toolName, event.subject),
        // Of a subagent's call only, whose text is first what it was asked: the text changed, or came with the end,
        // so it is what the call gave back. The receipt of a subagent that runs in the background is a note of the
        // tool for the agent: it is kept as the text, and it is no answer. It takes the place of the text before
        // it, so the call has no answer from then, whatever was known before.
        answered = if (output != null && isLaunchReceipt(output)) false
                   else before.answered == true || ((before.toolName ?: event.toolName) in SUBAGENT_TOOLS && output != null && (
                     if (before.output != null) output != before.output else event.status == ToolStatus.DONE || event.status == ToolStatus.FAILED)),
        exitCode = event.exitCode ?: before.exitCode,
        // What was said first stays: a call does not become another command afterwards. One that names another is
        // no longer known: it is the empty command, which a project's rules ask about and no allow rule covers.
        command = laterCommand(before.command, event.command),
        description = before.description ?: event.description,
        // The newest answer that a subagent handed back with this call.
        report = event.report ?: before.report, runRevision = before.runRevision ?: runRevision,
      ).also { toolCalls[event.id] = it }
    }
    is AgentEvent.PermissionAsked -> {
      run = Run.NONE
      TranscriptItem.Permission("perm-${event.requestId}", toolKey(event.toolCallId), event.title, event.choices)
    }
    is AgentEvent.QuestionAsked -> {
      run = Run.NONE
      TranscriptItem.Question("question-${event.requestId}", event.message, event.fields)
    }
    is AgentEvent.QuestionWithdrawn -> null
    is AgentEvent.ModeChanged -> null
    is AgentEvent.Notice -> notice(event.text, isError = false)
    is AgentEvent.Failed -> notice(event.message, isError = true).let { if (event.signIn) it.copy(signIn = true, agentId = agentId) else it }
    is AgentEvent.TurnEnded -> null
    is AgentEvent.Usage, is AgentEvent.TurnTokens -> null
    is AgentEvent.BackgroundReported, is AgentEvent.BackgroundEnded -> null
    is AgentEvent.CommandsAvailable -> null
  }

  /**
   * The turn is over: every call that never completed or failed, closed as interrupted, to be stored once more. A
   * plan review is left as it is: it is not work that runs, and its card says how it ended.
   */
  fun close(): List<TranscriptItem.ToolCall> {
    val at = now()
    val open = toolCalls.filterValues { (it.status == ToolStatus.PENDING || it.status == ToolStatus.RUNNING) && !isPlanReview(it.kind) }
    return open.map { (id, call) ->
      call.copy(status = ToolStatus.FAILED, endedAt = call.endedAt ?: at, interrupted = true).also { toolCalls[id] = it; closed += id }
    }
  }

  /**
   * The key of the call with the id [parent] in this turn. The call may come later or never: no other call can get
   * that key, and none of another turn has it. A call is not its own parent.
   */
  /** What a call names is kept only for the agent's own tools that name something: the one for subagents, the one for skills. */
  private fun named(toolName: String?, subject: String?): String? = subject?.takeIf { toolName in SUBAGENT_TOOLS || toolName == SKILL_TOOL }

  private fun parentKey(id: String, parent: String?): String? = parent?.takeIf { it != id }?.let { toolKey(it) }

  /** Whatever the agent says next starts a new row, under whatever was put in the transcript meanwhile. */
  fun split() {
    run = Run.NONE
  }

  /** A line from j3 itself, such as "Stopped." */
  fun notice(message: String, isError: Boolean): TranscriptItem.Notice {
    run = Run.NONE
    notices++
    return TranscriptItem.Notice("$head-n$notices", message, isError)
  }

  private fun toolKey(id: String) = "$head-tool-$id"

  /** The key of the tool call with the agent's id [id] in this reducer. */
  fun keyOf(id: String): String = toolKey(id)

  /**
   * Puts the stored call [call] in as the call with the agent's id [id], when the reducer has none of that id. A
   * later event of that id then changes that row. A call that the reducer has stays.
   */
  fun know(id: String, call: TranscriptItem.ToolCall) {
    toolCalls.putIfAbsent(id, call)
  }

  /**
   * Per thing that a call says, the place on the wire of the newest event that said it. 0 when no event with a place
   * did. [description] is the place of the oldest one: the first description of a call stays.
   */
  private class SaidAt(
    var title: Long = 0, var kind: Long = 0, var status: Long = 0, var output: Long = 0, var diff: Long = 0, var exitCode: Long = 0, var newest: Long = 0,
    var description: Long = 0,
  )

  /** By the agent's id of a call that [applyInOrder] took. */
  private val saidAt = HashMap<String, SaidAt>()

  /** The calls that [close] closed and whose end did not come yet, by the agent's id. */
  private val closed = HashSet<String>()

  /**
   * Takes [event] of a tool call by its place on the wire ([AgentEvent.ToolCallStarted.wire]): two readers can give
   * the events of one call out of order. Of each thing that the events say, the word of the newest one counts. Of
   * the descriptions the first one counts. A call that [close] closed stays closed until its end comes, and then it
   * has that end. Null for an event of no tool call.
   */
  fun applyInOrder(event: AgentEvent): TranscriptItem.ToolCall? {
    val (id, wire, update) = when (event) {
      is AgentEvent.ToolCallStarted -> Triple(event.id, event.wire, AgentEvent.ToolCallUpdated(
        event.id, null, event.title, null, null, event.paths, event.kind, event.toolName, event.parent, subject = event.subject, command = event.command,
        description = event.description,
      ))
      is AgentEvent.ToolCallUpdated -> Triple(event.id, event.wire, event)
      else -> return null
    }
    val said = saidAt.getOrPut(id) { SaidAt() }
    val shut = toolCalls[id]?.takeIf { id in closed }
    // A description whose place is not known came with a call that was handed over: it is the first one, and it stays.
    val described = toolCalls[id]?.description != null
    val taken = (if (wire in 1 until said.newest) older(id, update, wire, said) else apply(event) as? TranscriptItem.ToolCall) ?: return null
    if (wire > 0) {
      said.newest = maxOf(said.newest, wire)
      if (update.title != null) said.title = maxOf(said.title, wire)
      if (update.kind != null) said.kind = maxOf(said.kind, wire)
      if (update.status != null) said.status = maxOf(said.status, wire)
      if (update.output != null) said.output = maxOf(said.output, wire)
      if (update.diff != null) said.diff = maxOf(said.diff, wire)
      if (update.exitCode != null) said.exitCode = maxOf(said.exitCode, wire)
      if (update.description != null && (!described || wire < said.description)) said.description = wire
    }
    if (shut == null) return taken
    val ended = update.status == ToolStatus.DONE || update.status == ToolStatus.FAILED
    if (ended) closed -= id
    return (if (ended) taken.copy(interrupted = false) else taken.copy(status = shut.status, interrupted = true, endedAt = shut.endedAt)).also { toolCalls[id] = it }
  }

  /** [applyInOrder] for an [update] of the call [id] whose place [wire] is before that of an event that was taken. */
  private fun older(id: String, update: AgentEvent.ToolCallUpdated, wire: Long, said: SaidAt): TranscriptItem.ToolCall? {
    val before = toolCalls[id] ?: return null
    val status = update.status?.takeIf { wire > said.status } ?: before.status
    val ended = status == ToolStatus.DONE || status == ToolStatus.FAILED
    return before.copy(
      title = update.title?.takeIf { wire > said.title } ?: before.title,
      kind = if (isPlanReview(before.kind)) before.kind else update.kind?.takeIf { wire > said.kind } ?: before.kind,
      status = status,
      endedAt = before.endedAt ?: if (ended) now() else null,
      output = update.output?.takeIf { wire > said.output }?.let(::capOutput) ?: before.output,
      diff = update.diff?.takeIf { wire > said.diff }?.let(::capped) ?: before.diff,
      paths = (update.paths + before.paths).distinct(),
      parent = before.parent ?: parentKey(id, update.parent),
      toolName = before.toolName ?: update.toolName,
      subject = before.subject ?: named(before.toolName ?: update.toolName, update.subject),
      exitCode = update.exitCode?.takeIf { wire > said.exitCode } ?: before.exitCode,
      command = laterCommand(update.command, before.command),
      // The first one that was sent counts, as in [apply].
      description = update.description?.takeIf { before.description == null || wire < said.description } ?: before.description,
    ).also { toolCalls[id] = it }
  }
}

/** The title of a call that the agent has not named yet. */
private const val UNNAMED_CALL = "Tool"

private val TOOL_HEAD = Regex("^t(\\d+)(?:-o(\\d+))?-tool-")

/**
 * The turn and the part of the key [toolKey] of a tool call: `t<turn>-tool-…` or `t<turn>-o<part>-tool-…`. The part
 * is 0 for a key with no part. Null for each other key.
 */
fun headOf(toolKey: String): Pair<Int, Int>? {
  val found = TOOL_HEAD.find(toolKey) ?: return null
  val turn = found.groupValues[1].toIntOrNull() ?: return null
  return turn to (found.groupValues[2].toIntOrNull() ?: 0)
}

private val OWN_PART = Regex("^t(\\d+)-o(\\d+)-")

/** The part of [key] when it is a key of a turn that the agent started by itself (`t<turn>-o<part>-…`). Null for each other key. */
fun ownPart(key: String): Int? = OWN_PART.find(key)?.groupValues?.get(2)?.toIntOrNull()

/** The part for the next own turn of the turn [turn]: one more than the highest part among the keys of that turn in [items]. 1 when there is none. */
fun nextOwnPart(items: List<TranscriptItem>, turn: Int): Int =
  (items.maxOfOrNull { item -> OWN_PART.find(item.key)?.takeIf { it.groupValues[1].toIntOrNull() == turn }?.groupValues?.get(2)?.toIntOrNull() ?: 0 } ?: 0) + 1

/** Hands each of [calls] to [store]. One that cannot be stored does not keep the others from it. Returns how many could not. */
fun storeEach(calls: List<TranscriptItem.ToolCall>, store: (TranscriptItem.ToolCall) -> Unit): Int {
  var failed = 0
  for (call in calls) {
    try {
      store(call)
    }
    catch (_: java.io.IOException) {
      failed++
    }
    catch (_: IllegalStateException) {
      // The thread is gone.
      failed++
    }
  }
  return failed
}

/** The command of a call after an update names [later]: the first one stays, and a different one makes it the empty command (not known). */
internal fun laterCommand(first: String?, later: String?): String? = when {
  first == null -> later
  later == null || later == first -> first
  else -> ""
}
