package j3.agents.acp

import com.agentclientprotocol.model.ContentBlock
import com.agentclientprotocol.model.PlanEntryStatus
import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.ToolCallContent
import com.agentclientprotocol.model.ToolCallLocation
import com.agentclientprotocol.model.ToolCallStatus
import j3.agents.AgentEvent
import j3.agents.FileDiff
import j3.agents.PlanEntry
import j3.agents.ToolStatus
import j3.threads.BackgroundKind
import j3.threads.BackgroundStart
import j3.threads.BackgroundState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

internal const val ANTIGRAVITY_IMPLEMENTATION: String = "Antigravity ACP Server"

private const val MAX_COMMAND_LEN = 4_000
private const val MAX_SUMMARY_LEN = 200
/** Only the three statuses observed in the Antigravity trial; unknown statuses fall back to the normal tool row. */
private val VALID_STEP_STATUSES = setOf("pending", "in_progress", "done")

/** Collaborators that an [AgentUpdateTranslator] reads from its connection without coupling to [AcpAgentConnection]. */
internal data class TranslatorContext(
  val nowMs: () -> Long = System::currentTimeMillis,
  val modeAnnounced: (SessionUpdate) -> AgentEvent.ModeChanged? = { null },
  val commands: (SessionUpdate.AvailableCommandsUpdate) -> AgentEvent.CommandsAvailable = { AgentEvent.CommandsAvailable(emptyList()) },
  /** Schedules [action] after [delayMs] and returns a cancel function. Used for elapsed-time background command promotion. */
  val schedule: (delayMs: Long, action: () -> Unit) -> (() -> Unit) = { _, _ -> {} },
  /** Emits an asynchronous event into the active turn; returns true iff the event was accepted into that turn's queue. */
  val emitAsync: (AgentEvent) -> Boolean = { true },
)

/**
 * Translates ACP [SessionUpdate]s and `session/prompt` responses into j3's agent-agnostic [AgentEvent]s (Plan 2.4).
 * Lives at the one place where updates arrive (`AcpAgentConnection.map`), while `rawInput` and `_meta` are still present.
 */
internal interface AgentUpdateTranslator {
  fun onTurnStart() {}
  fun map(update: SessionUpdate, ctx: TranslatorContext): List<AgentEvent>
  fun onPromptResponse(result: JsonObject?, final: Boolean, cancelled: Boolean, ctx: TranslatorContext): List<AgentEvent> = emptyList()
  fun commandOf(rawInput: JsonElement?): String? = toolCommand(rawInput)
}

internal fun translatorFor(implementation: Pair<String, String>?): AgentUpdateTranslator = when (implementation?.first) {
  ANTIGRAVITY_IMPLEMENTATION -> AntigravityAgentTranslator()
  CODEX_IMPLEMENTATION -> CodexAgentTranslator()
  else -> ClaudeAgentTranslator()
}

/** Reads total tokens from a `usage` or `turnUsage` JSON object: `totalTokens`, else `inputTokens + outputTokens`. */
internal fun usageTokens(obj: JsonElement?): Long? {
  val map = obj as? JsonObject ?: return null
  val total = (map["totalTokens"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it >= 0L }
  if (total != null) return total
  val input = (map["inputTokens"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it >= 0L }
  val output = (map["outputTokens"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it >= 0L }
  return if (input != null || output != null) (input ?: 0L) + (output ?: 0L) else null
}

/** Shared ACP protocol mapping for any agent, including added custom agents. Tracks turn tokens summed across prompts. */
internal open class BaseAgentTranslator : AgentUpdateTranslator {
  protected var settledPromptTokens: Long = 0L
  protected var currentPromptTokens: Long? = null
  protected var sawTurnTokens: Boolean = false

  @Synchronized
  override fun onTurnStart() {
    settledPromptTokens = 0L
    currentPromptTokens = null
    sawTurnTokens = false
  }

  @Synchronized
  override fun map(update: SessionUpdate, ctx: TranslatorContext): List<AgentEvent> = when (update) {
    is SessionUpdate.AgentMessageChunk -> text(update.content)?.let { listOf(AgentEvent.MessageChunk(it)) } ?: emptyList()
    is SessionUpdate.UsageUpdate -> listOf(
      AgentEvent.Usage(j3.usage.ThreadUsage(update.used, update.size, update.cost?.amount, update.cost?.currency))
    )
    is SessionUpdate.AgentThoughtChunk -> text(update.content)?.let { listOf(AgentEvent.ThoughtChunk(it)) } ?: emptyList()
    is SessionUpdate.PlanUpdate -> listOf(
      AgentEvent.PlanUpdated(update.entries.map {
        PlanEntry(it.content, done = it.status == PlanEntryStatus.COMPLETED, running = it.status == PlanEntryStatus.IN_PROGRESS)
      })
    )
    is SessionUpdate.ToolCall -> mapToolCall(update)
    is SessionUpdate.ToolCallUpdate -> mapToolCallUpdate(update)
    is SessionUpdate.AvailableCommandsUpdate -> listOf(ctx.commands(update))
    is SessionUpdate.CurrentModeUpdate, is SessionUpdate.ConfigOptionUpdate -> listOfNotNull(ctx.modeAnnounced(update))
    else -> emptyList()
  }

  @Synchronized
  override fun onPromptResponse(result: JsonObject?, final: Boolean, cancelled: Boolean, ctx: TranslatorContext): List<AgentEvent> {
    val promptTokens = usageTokens(result?.get("usage"))
    if (!final) {
      val toAdd = promptTokens ?: currentPromptTokens
      if (toAdd != null) {
        settledPromptTokens += toAdd
        sawTurnTokens = true
      }
      currentPromptTokens = null
      return emptyList()
    }
    val finalPromptTokens = promptTokens ?: currentPromptTokens
    if (finalPromptTokens != null) sawTurnTokens = true
    val total = if (sawTurnTokens) settledPromptTokens + (finalPromptTokens ?: 0L) else null
    // Token-only update: never overwrites context size/used or triggers summary detection.
    return if (total != null) listOf(AgentEvent.TurnTokens(total)) else emptyList()
  }

  protected open fun mapToolCall(update: SessionUpdate.ToolCall): List<AgentEvent> {
    val id = update.toolCallId.value
    val started = AgentEvent.ToolCallStarted(
      id, update.title, update.kind?.name?.lowercase() ?: "other", paths(update.locations, update.content),
      command = commandOf(update.rawInput), description = toolDescription(update.rawInput),
    )
    val code = exitCode(update.rawOutput)
    val hasDetail = update.content.isNotEmpty() || (update.status != null && update.status != ToolCallStatus.PENDING) || code != null
    return if (hasDetail) listOf(
      started,
      AgentEvent.ToolCallUpdated(id, status(update.status), null, output(update.content), diff(update.content), exitCode = code),
    ) else listOf(started)
  }

  protected open fun mapToolCallUpdate(update: SessionUpdate.ToolCallUpdate): List<AgentEvent> = listOf(
    AgentEvent.ToolCallUpdated(
      update.toolCallId.value, status(update.status), update.title, output(update.content), diff(update.content),
      paths(update.locations, update.content), kind = update.kind?.name?.lowercase(),
      exitCode = exitCode(update.rawOutput), command = commandOf(update.rawInput), description = toolDescription(update.rawInput),
    )
  )

  protected fun text(block: ContentBlock): String? = (block as? ContentBlock.Text)?.text

  protected fun status(status: ToolCallStatus?): ToolStatus? = when (status) {
    null -> null
    ToolCallStatus.PENDING -> ToolStatus.PENDING
    ToolCallStatus.IN_PROGRESS -> ToolStatus.RUNNING
    ToolCallStatus.COMPLETED -> ToolStatus.DONE
    ToolCallStatus.FAILED -> ToolStatus.FAILED
  }

  protected fun output(content: List<ToolCallContent>?): String? {
    val texts = content.orEmpty().filterIsInstance<ToolCallContent.Content>().mapNotNull { text(it.content) }
    return if (texts.isEmpty()) null else texts.joinToString("\n")
  }

  protected fun paths(locations: List<ToolCallLocation>?, content: List<ToolCallContent>?): List<String> = toolPaths(locations, content)

  protected fun diff(content: List<ToolCallContent>?): FileDiff? = toolDiff(content)
}

/** Every file a tool call names, each once and in the form of [j3.pathForm]: its declared [locations] and the files of the diffs in [content]. */
internal fun toolPaths(locations: List<ToolCallLocation>?, content: List<ToolCallContent>?, windows: Boolean = j3.agents.ON_WINDOWS): List<String> =
  (locations.orEmpty().map { it.path } + content.orEmpty().filterIsInstance<ToolCallContent.Diff>().map { it.path }).map { j3.pathForm(it, windows) }.distinct()

/** The first diff in [content] of a tool call; null when there is none. */
internal fun toolDiff(content: List<ToolCallContent>?, windows: Boolean = j3.agents.ON_WINDOWS): FileDiff? =
  content.orEmpty().filterIsInstance<ToolCallContent.Diff>().firstOrNull()?.let { FileDiff(j3.pathForm(it.path, windows), it.oldText, it.newText) }

/** Claude Code's existing readers behind [AgentUpdateTranslator], unchanged. */
internal open class ClaudeAgentTranslator : BaseAgentTranslator() {
  @Synchronized
  override fun map(update: SessionUpdate, ctx: TranslatorContext): List<AgentEvent> = when (update) {
    is SessionUpdate.UsageUpdate -> {
      val limits = j3.usage.limitsFromMeta(limitsMeta(update._meta))
      listOfNotNull(
        AgentEvent.Usage(j3.usage.ThreadUsage(
          update.used, update.size, update.cost?.amount, update.cost?.currency, limits,
          limitsAt = if (limits.isEmpty()) null else ctx.nowMs() / 1000,
        )),
        handBackOf(update._meta)?.let { AgentEvent.BackgroundReported(it) },
      )
    }
    else -> super.map(update, ctx)
  }

  /** The output and the exit code of a call: of the shell tool only what the command printed ([j3.threads.shellSaid]), and not its description, which the adapter sends as content first. */
  private fun said(toolName: String?, status: ToolCallStatus?, content: List<ToolCallContent>?, rawInput: JsonElement?, rawOutput: JsonElement?): Pair<String?, Int?> {
    val text = output(content)
    val code = exitCode(rawOutput)
    if (toolName != j3.threads.CLAUDE_SHELL || text == null) return text to code
    if (text == ((rawInput as? JsonObject)?.get("description") as? JsonPrimitive)?.takeIf { it.isString }?.content) return null to code
    val said = j3.threads.shellSaid(text, failed = status == ToolCallStatus.FAILED)
    return said.output to (code ?: said.exitCode)
  }

  override fun mapToolCall(update: SessionUpdate.ToolCall): List<AgentEvent> {
    val id = update.toolCallId.value
    val started = AgentEvent.ToolCallStarted(
      id, update.title, update.kind?.name?.lowercase() ?: "other", paths(update.locations, update.content),
      toolName = claudeMeta(update._meta, "toolName"), parent = claudeMeta(update._meta, "parentToolUseId"),
      subject = toolSubject(update.rawInput), command = commandOf(update.rawInput),
      description = toolDescription(update.rawInput), report = handbackReport(claudeMeta(update._meta, "toolName"), update.rawInput),
      stopsTask = stopInputId(update.rawInput), stopsField = stopInput(update.rawInput)?.first,
    )
    val (output, code) = said(started.toolName, update.status, update.content, update.rawInput, update.rawOutput)
    val asked = backgroundAsked(update.rawInput, update._meta)
    val background = backgroundStart(update.rawOutput, output(update.content)) ?: subagentStart(update._meta, output(update.content))
    val hasDetail = update.content.isNotEmpty() || (update.status != null && update.status != ToolCallStatus.PENDING) || code != null ||
                    asked || background != null
    return if (hasDetail) listOf(
      started,
      AgentEvent.ToolCallUpdated(
        id, status(update.status), null, output, diff(update.content), exitCode = code,
        toolName = started.toolName, parent = started.parent,
        backgroundAsked = asked, background = background, stopsTask = started.stopsTask, stopsField = started.stopsField,
      ),
    ) else listOf(started)
  }

  override fun mapToolCallUpdate(update: SessionUpdate.ToolCallUpdate): List<AgentEvent> {
    val (output, code) = said(claudeMeta(update._meta, "toolName"), update.status, update.content, update.rawInput, update.rawOutput)
    return listOf(AgentEvent.ToolCallUpdated(
      update.toolCallId.value, status(update.status), update.title, output, diff(update.content),
      paths(update.locations, update.content), kind = update.kind?.name?.lowercase(),
      toolName = claudeMeta(update._meta, "toolName"), parent = claudeMeta(update._meta, "parentToolUseId"),
      exitCode = code, subject = toolSubject(update.rawInput), command = commandOf(update.rawInput),
      description = toolDescription(update.rawInput), report = handbackReport(claudeMeta(update._meta, "toolName"), update.rawInput),
      backgroundAsked = backgroundAsked(update.rawInput, update._meta),
      background = backgroundStart(update.rawOutput, output(update.content)) ?: subagentStart(update._meta, output(update.content)),
      stopsTask = stopInputId(update.rawInput), stopsField = stopInput(update.rawInput)?.first,
    ))
  }
}

/** Codex's existing readers behind [AgentUpdateTranslator], unchanged (strips shell wrapper from commands). */
internal class CodexAgentTranslator : ClaudeAgentTranslator() {
  override fun commandOf(rawInput: JsonElement?): String? = toolCommand(rawInput)?.let(::withoutShell)
}

/**
 * Antigravity translator based on the real 1.6.4 wire log (`docs/research/2026-12-25-antigravity-trial/lines.jsonl`):
 * - `update_steps` (`rawInput.steps[]`, statuses `pending`/`in_progress`/`done`) -> [AgentEvent.PlanUpdated], leaving no
 *   tool-call line in chat; unreadable or unknown-status calls fall back to the normal tool row.
 * - `run_command` promotes to background ONLY after its own `WaitMsBeforeAsync` has elapsed since confirmed execution start
 *   (`IN_PROGRESS`, cancelled while `PENDING` for permission or on completion/turn end), even if no other update arrives.
 * - `invoke_subagent` -> subagent row whose immediate `completed` update is its START, standing until the turn ends.
 * - `_meta.antigravity.turnUsage` + `PromptResponse.usage` -> turn tokens summed across prompts of a steered turn.
 */
internal class AntigravityAgentTranslator : BaseAgentTranslator() {
  private class TrackedCommand(
    var runningSinceMs: Long?,
    val waitMs: Long,
    var waitingPermission: Boolean,
    var promoted: Boolean = false,
    var cancelTimer: (() -> Unit)? = null,
    val turnEpoch: Long,
  )

  private val swallowedStepCalls = HashSet<String>()
  private val trackedCommands = LinkedHashMap<String, TrackedCommand>()
  private val subagentCalls = HashSet<String>()
  private val runningSubagents = LinkedHashSet<String>()
  private var turnEpoch = 0L

  @Synchronized
  override fun onTurnStart() {
    super.onTurnStart()
    turnEpoch++
    cancelAllTimers()
    swallowedStepCalls.clear()
    trackedCommands.clear()
    subagentCalls.clear()
    runningSubagents.clear()
  }

  private fun cancelAllTimers() {
    for (cmd in trackedCommands.values) {
      cmd.cancelTimer?.invoke()
      cmd.cancelTimer = null
    }
  }

  override fun commandOf(rawInput: JsonElement?): String? {
    val standard = toolCommand(rawInput)
    if (standard != null) return standard
    val given = (rawInput as? JsonObject)?.get("CommandLine") ?: return null
    return (given as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() && it.length <= MAX_COMMAND_LEN } ?: ""
  }

  private fun descriptionOf(rawInput: JsonElement?): String? {
    val standard = toolDescription(rawInput)
    if (standard != null) return standard
    val given = ((rawInput as? JsonObject)?.get("toolSummary") as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    val line = given.trim().lineSequence().first().trim()
    val end = if (line.length > MAX_SUMMARY_LEN && Character.isHighSurrogate(line[MAX_SUMMARY_LEN - 1])) MAX_SUMMARY_LEN - 1 else MAX_SUMMARY_LEN
    return line.take(end).takeIf { it.isNotEmpty() }
  }

  @Synchronized
  override fun map(update: SessionUpdate, ctx: TranslatorContext): List<AgentEvent> {
    val now = ctx.nowMs()
    val promoted = promoteElapsedCommands(update, now)
    val mapped = when (update) {
      is SessionUpdate.UsageUpdate -> mapUsage(update)
      is SessionUpdate.ToolCall -> mapAntigravityToolCall(update, now, ctx)
      is SessionUpdate.ToolCallUpdate -> mapAntigravityToolCallUpdate(update, now, ctx)
      else -> super.map(update, ctx)
    }
    return if (promoted.isEmpty()) mapped else promoted + mapped
  }

  @Synchronized
  override fun onPromptResponse(result: JsonObject?, final: Boolean, cancelled: Boolean, ctx: TranslatorContext): List<AgentEvent> {
    val base = super.onPromptResponse(result, final, cancelled, ctx)
    if (!final) return base
    turnEpoch++
    cancelAllTimers()
    val out = ArrayList<AgentEvent>(base)
    val subState = if (cancelled) BackgroundState.STOPPED else BackgroundState.FINISHED
    for (id in runningSubagents) out += AgentEvent.BackgroundEnded(id, subState)
    runningSubagents.clear()
    for ((id, cmd) in trackedCommands) {
      if (cmd.promoted) out += AgentEvent.BackgroundEnded(id, BackgroundState.GONE)
    }
    trackedCommands.clear()
    return out
  }

  private fun schedulePromotion(id: String, cmd: TrackedCommand, ctx: TranslatorContext) {
    cmd.cancelTimer?.invoke()
    cmd.cancelTimer = ctx.schedule(cmd.waitMs) {
      synchronized(this@AntigravityAgentTranslator) {
        val active = trackedCommands[id] ?: return@synchronized
        if (active !== cmd || active.turnEpoch != turnEpoch || active.promoted || active.waitingPermission) return@synchronized
        val event = AgentEvent.ToolCallUpdated(
          id, status = null, title = null, output = null, diff = null,
          backgroundAsked = true, background = BackgroundStart(id, "", BackgroundKind.COMMAND),
        )
        // Enqueue promotion under the translator lock so a concurrent completion cannot emit BackgroundEnded first.
        if (ctx.emitAsync(event)) {
          active.promoted = true
          active.cancelTimer = null
        }
      }
    }
  }

  private fun mapUsage(update: SessionUpdate.UsageUpdate): List<AgentEvent> {
    val agyMeta = (update._meta as? JsonObject)?.get("antigravity") as? JsonObject
    val turnTokens = usageTokens(agyMeta?.get("turnUsage"))
    if (turnTokens != null) {
      currentPromptTokens = turnTokens
      sawTurnTokens = true
    }
    val combined = if (sawTurnTokens) settledPromptTokens + (currentPromptTokens ?: 0L) else null
    return listOf(AgentEvent.Usage(j3.usage.ThreadUsage(update.used, update.size, update.cost?.amount, update.cost?.currency, turnTokens = combined)))
  }

  private fun mapAntigravityToolCall(update: SessionUpdate.ToolCall, now: Long, ctx: TranslatorContext): List<AgentEvent> {
    val id = update.toolCallId.value
    if (isUpdateStepsCall(update.title, update.rawInput)) {
      val entries = parseSteps(update.rawInput)
      if (entries != null) {
        swallowedStepCalls += id
        return listOf(AgentEvent.PlanUpdated(entries))
      }
      return super.mapToolCall(update)
    }
    if (isInvokeSubagentCall(update.title, update.rawInput)) {
      val info = parseSubagent(update.rawInput)
      if (info != null) {
        subagentCalls += id
        val (role, typeName) = info
        val title = role ?: typeName!!
        val started = AgentEvent.ToolCallStarted(
          id, title, "other", paths(update.locations, update.content),
          toolName = "Agent", subject = typeName, description = role,
        )
        return if (update.status == ToolCallStatus.COMPLETED) {
          runningSubagents += id
          listOf(
            started,
            AgentEvent.ToolCallUpdated(
              id, ToolStatus.DONE, null, output(update.content), diff(update.content),
              toolName = "Agent", backgroundAsked = true, background = BackgroundStart(id, "", BackgroundKind.SUBAGENT),
            ),
          )
        }
        else listOf(started)
      }
      return super.mapToolCall(update)
    }
    val waitMs = waitMsBeforeAsync(update.rawInput)
    if (waitMs != null && commandOf(update.rawInput) != null) {
      val waitingPerm = update.status == ToolCallStatus.PENDING
      val startedRunning = update.status == ToolCallStatus.IN_PROGRESS
      val cmd = TrackedCommand(
        runningSinceMs = if (startedRunning) now else null,
        waitMs = waitMs,
        waitingPermission = waitingPerm,
        turnEpoch = turnEpoch,
      )
      trackedCommands[id] = cmd
      if (startedRunning) schedulePromotion(id, cmd, ctx)
    }
    val started = AgentEvent.ToolCallStarted(
      id, update.title, update.kind?.name?.lowercase() ?: "other", paths(update.locations, update.content),
      command = commandOf(update.rawInput), description = descriptionOf(update.rawInput),
    )
    val code = exitCode(update.rawOutput)
    val hasDetail = update.content.isNotEmpty() || (update.status != null && update.status != ToolCallStatus.PENDING) || code != null
    return if (hasDetail) listOf(
      started,
      AgentEvent.ToolCallUpdated(id, status(update.status), null, output(update.content), diff(update.content), exitCode = code),
    ) else listOf(started)
  }

  private fun mapAntigravityToolCallUpdate(update: SessionUpdate.ToolCallUpdate, now: Long, ctx: TranslatorContext): List<AgentEvent> {
    val id = update.toolCallId.value
    if (id in swallowedStepCalls) return emptyList()
    if (id in subagentCalls) {
      val launched = update.status == ToolCallStatus.COMPLETED && runningSubagents.add(id)
      val info = parseSubagent(update.rawInput)
      return listOf(
        AgentEvent.ToolCallUpdated(
          id, status(update.status), info?.first ?: info?.second, output(update.content), diff(update.content),
          paths(update.locations, update.content), kind = update.kind?.name?.lowercase(),
          toolName = "Agent", subject = info?.second, description = info?.first,
          backgroundAsked = launched,
          background = if (launched) BackgroundStart(id, "", BackgroundKind.SUBAGENT) else null,
        )
      )
    }
    val tracked = trackedCommands[id]
    val code = exitCode(update.rawOutput)
    val base = AgentEvent.ToolCallUpdated(
      id, status(update.status), update.title, output(update.content), diff(update.content),
      paths(update.locations, update.content), kind = update.kind?.name?.lowercase(),
      exitCode = code, command = commandOf(update.rawInput), description = descriptionOf(update.rawInput),
    )
    if (tracked != null) {
      when (update.status) {
        ToolCallStatus.PENDING -> {
          tracked.waitingPermission = true
          tracked.runningSinceMs = null
          tracked.cancelTimer?.invoke()
          tracked.cancelTimer = null
        }
        ToolCallStatus.IN_PROGRESS -> {
          tracked.waitingPermission = false
          // Start the promotion timer once, on the first IN_PROGRESS; repeated progress updates must not reset it.
          if (tracked.runningSinceMs == null) {
            tracked.runningSinceMs = now
            if (!tracked.promoted) schedulePromotion(id, tracked, ctx)
          }
        }
        ToolCallStatus.COMPLETED, ToolCallStatus.FAILED -> {
          tracked.cancelTimer?.invoke()
          tracked.cancelTimer = null
          trackedCommands.remove(id)
          if (tracked.promoted) {
            val state = if (update.status == ToolCallStatus.COMPLETED && (code == null || code == 0)) BackgroundState.FINISHED else BackgroundState.FAILED
            return listOf(base, AgentEvent.BackgroundEnded(id, state, code))
          }
        }
        null -> Unit
      }
    }
    return listOf(base)
  }

  /** Fallback check on incoming updates: promotes ONLY when confirmed running and `now - runningSinceMs >= waitMs`. */
  private fun promoteElapsedCommands(update: SessionUpdate, now: Long): List<AgentEvent> {
    if (trackedCommands.isEmpty()) return emptyList()
    val currentId = when (update) {
      is SessionUpdate.ToolCall -> update.toolCallId.value
      is SessionUpdate.ToolCallUpdate -> update.toolCallId.value
      else -> null
    }
    val promoted = ArrayList<AgentEvent>()
    for ((id, cmd) in trackedCommands) {
      if (cmd.promoted || cmd.waitingPermission) continue
      val since = cmd.runningSinceMs ?: continue
      if (id == currentId && update is SessionUpdate.ToolCallUpdate &&
          (update.status == ToolCallStatus.COMPLETED || update.status == ToolCallStatus.FAILED)) continue
      if (now - since >= cmd.waitMs) {
        cmd.promoted = true
        cmd.cancelTimer?.invoke()
        cmd.cancelTimer = null
        promoted += AgentEvent.ToolCallUpdated(
          id, status = null, title = null, output = null, diff = null,
          backgroundAsked = true, background = BackgroundStart(id, "", BackgroundKind.COMMAND),
        )
      }
    }
    return promoted
  }

  private fun isUpdateStepsCall(title: String, rawInput: JsonElement?): Boolean =
    title == "Run update_steps" || title == "update_steps" || (rawInput as? JsonObject)?.containsKey("steps") == true

  private fun parseSteps(rawInput: JsonElement?): List<PlanEntry>? {
    val array = (rawInput as? JsonObject)?.get("steps") as? JsonArray ?: return null
    if (array.isEmpty()) return null
    val entries = ArrayList<PlanEntry>(array.size)
    for (element in array) {
      val obj = element as? JsonObject ?: return null
      val title = (obj["title"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() } ?: return null
      val status = (obj["status"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.lowercase() ?: return null
      if (status !in VALID_STEP_STATUSES) return null
      entries += PlanEntry(title, done = status == "done", running = status == "in_progress")
    }
    return entries
  }

  private fun isInvokeSubagentCall(title: String, rawInput: JsonElement?): Boolean =
    title == "Run invoke_subagent" || title == "invoke_subagent" ||
    ((rawInput as? JsonObject)?.let { it.containsKey("TypeName") && it.containsKey("Prompt") } == true)

  private fun parseSubagent(rawInput: JsonElement?): Pair<String?, String?>? {
    val obj = rawInput as? JsonObject ?: return null
    val role = (obj["Role"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_SUMMARY_LEN }
    val typeName = (obj["TypeName"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_SUMMARY_LEN }
    if (role == null && typeName == null) return null
    return role to typeName
  }

  private fun waitMsBeforeAsync(rawInput: JsonElement?): Long? {
    val prim = (rawInput as? JsonObject)?.get("WaitMsBeforeAsync") as? JsonPrimitive ?: return null
    return if (prim.isString) null else prim.longOrNull?.takeIf { it > 0L }
  }
}
