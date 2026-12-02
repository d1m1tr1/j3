package j3.threads

import j3.agents.AgentEvent
import j3.agents.ToolStatus
import j3.permissions.isPlanReview

/**
 * Folds one turn's agent events into transcript items. Streamed text arrives in many small chunks; each run of
 * chunks grows a single item, so a long answer is one row however many pieces it came in.
 *
 * Keys carry the turn number, so a second turn never overwrites rows of the first even when the agent reuses ids.
 */
class TranscriptReducer(private val turn: Int, private val now: () -> Long = System::currentTimeMillis) {
  private enum class Run { NONE, MESSAGE, THOUGHT }

  private var run = Run.NONE
  private var messages = 0
  private var thoughts = 0
  private var notices = 0
  private val text = StringBuilder()
  private val toolCalls = HashMap<String, TranscriptItem.ToolCall>()

  /**
   * The new or replaced item, or null when the event leaves nothing to store. With [stopped] the user has asked for
   * the turn to stop: a call that ends as failed from then on is marked as interrupted. A plan review is not, as in [close].
   */
  fun apply(event: AgentEvent, stopped: Boolean = false): TranscriptItem? = when (event) {
    is AgentEvent.MessageChunk -> {
      if (run != Run.MESSAGE) { run = Run.MESSAGE; messages++; text.setLength(0) }
      text.append(event.text)
      TranscriptItem.AgentMessage("t$turn-m$messages", text.toString())
    }
    is AgentEvent.ThoughtChunk -> {
      if (run != Run.THOUGHT) { run = Run.THOUGHT; thoughts++; text.setLength(0) }
      text.append(event.text)
      TranscriptItem.Thought("t$turn-th$thoughts", text.toString())
    }
    is AgentEvent.PlanUpdated -> {
      run = Run.NONE
      TranscriptItem.Plan("t$turn-plan", event.entries, now())
    }
    is AgentEvent.ToolCallStarted -> {
      run = Run.NONE
      val before = toolCalls[event.id]
      val call = if (before == null) {
        TranscriptItem.ToolCall(
          toolKey(event.id), event.title, event.kind, ToolStatus.PENDING, paths = event.paths,
          startedAt = now(), parent = parentKey(event.id, event.parent), toolName = event.toolName, subject = named(event.toolName, event.subject),
          answered = false, command = event.command,
        )
      }
      else {
        // Announced again, or after an update of it came first: how it ended and what it gave stay.
        before.copy(
          title = event.title, kind = if (isPlanReview(before.kind)) before.kind else event.kind, paths = (before.paths + event.paths).distinct(),
          interrupted = before.interrupted && !isPlanReview(event.kind),
          parent = before.parent ?: parentKey(event.id, event.parent), toolName = before.toolName ?: event.toolName,
          subject = before.subject ?: named(before.toolName ?: event.toolName, event.subject),
          command = laterCommand(before.command, event.command),
        )
      }
      call.also { toolCalls[event.id] = it }
    }
    is AgentEvent.ToolCallUpdated -> {
      run = Run.NONE
      val before = toolCalls[event.id] ?: TranscriptItem.ToolCall(toolKey(event.id), event.title ?: "Tool", "other", ToolStatus.PENDING, startedAt = now(), answered = false)
      val status = event.status ?: before.status
      // A plan review stays one: no later update may turn it into a tool call that a mode answers by itself.
      val kind = if (isPlanReview(before.kind)) before.kind else event.kind ?: before.kind
      before.copy(
        title = event.title ?: before.title,
        kind = kind,
        status = status,
        // Only the first end counts here too: a call that failed before the Stop stays failed.
        interrupted = !isPlanReview(kind) && (before.interrupted || (stopped && status == ToolStatus.FAILED && before.endedAt == null)),
        output = event.output ?: before.output,
        // When the call last said something new: a command that says nothing for long is marked so, and nothing else.
        outputAt = if (event.output != null && event.output != before.output) now() else before.outputAt,
        diff = event.diff ?: before.diff,
        paths = (before.paths + event.paths).distinct(),
        // The first end counts: agents repeat a final status with more output.
        endedAt = before.endedAt ?: if (status == ToolStatus.DONE || status == ToolStatus.FAILED) now() else null,
        parent = before.parent ?: parentKey(event.id, event.parent),
        toolName = before.toolName ?: event.toolName,
        subject = before.subject ?: named(before.toolName ?: event.toolName, event.subject),
        // Of a subagent's call only, whose text is first what it was asked: the text changed, or came with the end,
        // so it is what the call gave back.
        answered = before.answered == true || ((before.toolName ?: event.toolName) in SUBAGENT_TOOLS && event.output != null && (
          if (before.output != null) event.output != before.output else event.status == ToolStatus.DONE || event.status == ToolStatus.FAILED)),
        exitCode = event.exitCode ?: before.exitCode,
        // What was said first stays: a call does not become another command afterwards. One that names another is
        // no longer known: it is the empty command, which a project's rules ask about and no allow rule covers.
        command = laterCommand(before.command, event.command),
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
    is AgentEvent.Failed -> notice(event.message, isError = true).let { if (event.signIn) it.copy(signIn = true) else it }
    is AgentEvent.TurnEnded -> null
    is AgentEvent.Usage -> null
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
      call.copy(status = ToolStatus.FAILED, endedAt = call.endedAt ?: at, interrupted = true).also { toolCalls[id] = it }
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
    return TranscriptItem.Notice("t$turn-n$notices", message, isError)
  }

  private fun toolKey(id: String) = "t$turn-tool-$id"
}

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
