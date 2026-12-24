package j3.threads

import j3.agents.ToolStatus
import j3.agents.acp.ChildActivity
import j3.agents.acp.ChildState
import j3.agents.acp.CollabCall
import j3.agents.acp.childAnswer
import j3.agents.acp.childWords

internal data class SeenCall(
  val id: String,
  val title: String? = null,
  val kind: String? = null,
  val status: ToolStatus? = null,
  val collab: CollabCall? = null,
  val activity: ChildActivity? = null,
  val command: String? = null,
  val fresh: Boolean = false,
  val mcp: Boolean = false,
)

data class CodexStart(val callId: String, val task: BackgroundStart, val words: String, val generation: Long = 0)
data class CodexEnd(val taskId: String, val state: BackgroundState, val answer: String? = null, val kind: BackgroundKind = BackgroundKind.SUBAGENT)
internal data class LiveChildren(val starts: List<CodexStart>, val ends: List<CodexEnd>)
internal data class CodexRoute(val consume: Boolean = false, val ends: List<CodexEnd> = emptyList(), val commandId: String? = null, val generation: Long = 0, val live: LiveChildren? = null)

private const val MAX_RUNNING = 200
private const val MAX_RECENT = 4_096
private val commandId = Regex("[a-zA-Z0-9_-]{1,256}")

private fun MutableSet<String>.remember(id: String) {
  add(id)
  if (size > MAX_RECENT) remove(first())
}

private fun ChildState.end(): BackgroundState? = when (this) {
  ChildState.PENDING, ChildState.RUNNING -> null
  ChildState.COMPLETED -> BackgroundState.FINISHED
  ChildState.INTERRUPTED -> BackgroundState.STOPPED
  ChildState.ERRORED, ChildState.SHUTDOWN, ChildState.NOT_FOUND -> BackgroundState.FAILED
}

/** One connection. The caller holds the same lock for all events and the result of each prompt. */
internal class CodexBackground {
  private class Child(val callId: String) {
    var name: String? = null
    var prompt: String? = null
    var model: String? = null
    var running = false
    fun start(id: String) = CodexStart(callId, BackgroundStart(id, "", BackgroundKind.SUBAGENT, model),
                                       childWords(name, prompt).ifEmpty { "Subagent" })
  }

  private val children = linkedMapOf<String, Child>()
  private val executing = linkedMapOf<String, SeenCall>()
  private val runningChildren = mutableSetOf<String>()
  // A new command can reuse an id while the previous command’s last updates are still in the queue.
  private var nextGeneration = 0L
  private val runningCommands = mutableMapOf<String, Long>()
  /** Those of [runningCommands] whose call named its command: they are commands, whatever comes for their id. */
  private val namedCommands = mutableSetOf<String>()
  /** The ids that MCP calls had. What comes with the marker for a command that has one of them now is of the call before it. */
  private val mcpCalls = linkedSetOf<String>()
  private val retiredCommands = linkedMapOf<String, Long>()
  private val endedChildren = linkedSetOf<String>()

  /** A fresh call took the id of a command that ran. Nobody can tell when that command ends, so this stays. */
  private var lostCommand = false

  /** No command and no child that went to the background runs, as far as anybody can tell. */
  val nothingRuns: Boolean get() = !lostCommand && runningChildren.isEmpty() && runningCommands.isEmpty()
  private val consumedCalls = linkedSetOf<String>()

  /** Read a tool event before its normal route. A matched activity can have a new call id. */
  fun note(call: SeenCall, inPrompt: Boolean): CodexRoute {
    val id = call.id
    if (id.length > 256) return CodexRoute()
    val lost = if (call.fresh) {
      executing.remove(id)
      consumedCalls.remove(id)
      retiredCommands.remove(id)
      // Stop can no longer address this command. The fresh call keeps its own routing and content.
      namedCommands.remove(id)
      runningCommands.remove(id)?.also { lostCommand = true }
    }
    else null
    if (call.mcp && id in runningCommands && id !in namedCommands && id !in mcpCalls) {
      // It was taken for a command, because both have the same kind: it never was one, and it is over for Running now.
      val generation = runningCommands.remove(id) ?: 0
      consumedCalls.remember(id)
      mcpCalls.remember(id)
      return CodexRoute(true, listOf(CodexEnd(id, BackgroundState.GONE, kind = BackgroundKind.COMMAND)), generation = generation)
    }
    if (call.mcp && (id in runningCommands || id in retiredCommands || executing[id]?.command != null)) {
      return CodexRoute(consume = true)
    }
    if (call.mcp) mcpCalls.remember(id)
    retiredCommands[id]?.let { return CodexRoute(true, commandId = id, generation = it) }
    val generation = runningCommands[id]
    if (generation != null) {
      val state = when (call.status) {
        ToolStatus.DONE -> BackgroundState.FINISHED
        ToolStatus.FAILED -> BackgroundState.FAILED
        else -> return CodexRoute(true, commandId = id, generation = generation)
      }
      runningCommands.remove(id)
      namedCommands.remove(id)
      retiredCommands[id] = generation
      if (retiredCommands.size > MAX_RECENT) retiredCommands.remove(retiredCommands.keys.first())
      return CodexRoute(true, listOf(CodexEnd(id, state, kind = BackgroundKind.COMMAND)), id, generation)
    }
    if (id in consumedCalls) return CodexRoute(true)
    val ends = mutableListOf<CodexEnd>()
    if (lost != null) ends += CodexEnd(id, BackgroundState.GONE, kind = BackgroundKind.COMMAND)
    val launched = mutableListOf<String>()
    val finished = mutableListOf<CodexEnd>()
    fun child(key: String, start: Boolean, state: ChildState?, message: String? = null): Child? {
      if (key in endedChildren) return null
      val end = state?.end()
      if (key in runningChildren) {
        if (end != null) {
          runningChildren.remove(key)
          endedChildren.remember(key)
          ends += CodexEnd(key, end, childAnswer(message))
        }
        return null
      }
      if (!inPrompt || (!start && key !in children)) return null
      if (end != null) {
        if (children.remove(key)?.running == true) finished += CodexEnd(key, end, childAnswer(message))
        endedChildren.remember(key)
        return null
      }
      if (children.size + runningChildren.size + runningCommands.size >= MAX_RUNNING && key !in children) return null
      return children.getOrPut(key) { Child(id) }.also {
        if (state != null && !it.running) {
          it.running = true
          launched += key
        }
      }
    }
    call.activity?.let { activity ->
      val matched = activity.id in runningChildren
      val start = activity.kind == "start"
      val pending = child(activity.id, start, if (start) ChildState.RUNNING else activity.ended)
      if (pending != null && start) pending.name = activity.name
      if (matched) {
        consumedCalls.remember(id)
        return CodexRoute(true, ends, generation = lost ?: 0)
      }
    }
    call.collab?.let { collab ->
      for (seen in collab.children) {
        val pending = child(seen.id, collab.spawn, seen.state, seen.message) ?: continue
        if (collab.spawn) {
          pending.model = collab.model ?: pending.model
          pending.prompt = collab.prompt ?: pending.prompt
        }
      }
    }
    if (inPrompt && commandId.matches(id)) {
      val before = executing[id]
      if (call.status == ToolStatus.DONE || call.status == ToolStatus.FAILED) executing.remove(id)
      else if ((call.kind ?: before?.kind) == "execute" && (before != null || executing.size < MAX_RUNNING)) {
        val title = call.title?.let { if (it.length <= 4_000) it else it.take(4_000).substringBeforeLast(' ', "") }
        executing[id] = SeenCall(id, title ?: before?.title, "execute", call.status ?: before?.status,
                                 command = call.command ?: before?.command, mcp = call.mcp || before?.mcp == true)
      }
    }
    val live = if (launched.isEmpty() && finished.isEmpty()) null
               else LiveChildren(launched.map { children.getValue(it).start(it) }, finished)
    return CodexRoute(ends = ends, generation = lost ?: 0, live = live)
  }

  fun missingTools(): List<String> = executing.values.filter { it.mcp }.map { it.id }

  /** Commit ownership at the prompt result. The reader of the transcript can still be behind. */
  fun finish(stopReason: String, commands: Boolean = true, capacity: Int = MAX_RUNNING): List<CodexStart> {
    val limit = minOf(MAX_RUNNING, capacity)
    val starts = mutableListOf<CodexStart>()
    for ((id, child) in children) {
      if (runningChildren.size + runningCommands.size >= limit) break
      if (!child.running) continue
      runningChildren += id
      starts += child.start(id)
    }
    if (commands && stopReason == "end_turn") {
      for ((id, call) in executing) {
        if (runningChildren.size + runningCommands.size >= limit) break
        if (call.status != ToolStatus.RUNNING || call.mcp) continue
        val generation = nextGeneration++
        runningCommands[id] = generation
        if (call.command != null) namedCommands += id
        starts += CodexStart(id, BackgroundStart(id, ""), plainLine(shownCommand(call.command, call.title.orEmpty())), generation)
      }
    }
    resetTurn()
    return starts
  }

  fun resetTurn() {
    children.clear()
    executing.clear()
  }
}
