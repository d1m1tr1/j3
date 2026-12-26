package j3.agents.acp

import com.agentclientprotocol.annotations.UnstableApi
import com.agentclientprotocol.client.Client
import com.agentclientprotocol.client.ClientInfo
import com.agentclientprotocol.client.ClientSession
import com.agentclientprotocol.client.setConfigOption
import com.agentclientprotocol.common.ClientSessionOperations
import com.agentclientprotocol.common.Event
import com.agentclientprotocol.common.SessionCreationParameters
import com.agentclientprotocol.model.AvailableCommandInput
import com.agentclientprotocol.model.ClientCapabilities
import com.agentclientprotocol.model.ContentBlock
import com.agentclientprotocol.model.CreateElicitationRequest
import com.agentclientprotocol.model.CreateElicitationResponse
import com.agentclientprotocol.model.ElicitationAction
import com.agentclientprotocol.model.ElicitationCapabilities
import com.agentclientprotocol.model.ElicitationFormCapabilities
import com.agentclientprotocol.model.ElicitationMode
import com.agentclientprotocol.model.ElicitationScope
import com.agentclientprotocol.model.ModelId
import com.agentclientprotocol.model.PermissionOption
import com.agentclientprotocol.model.PermissionOptionId
import com.agentclientprotocol.model.PermissionOptionKind
import com.agentclientprotocol.model.PlanEntryStatus
import com.agentclientprotocol.model.RequestPermissionOutcome
import com.agentclientprotocol.model.RequestPermissionResponse
import com.agentclientprotocol.model.SessionConfigId
import com.agentclientprotocol.model.SessionConfigOption
import com.agentclientprotocol.model.SessionConfigOptionCategory
import com.agentclientprotocol.model.SessionConfigValueId
import com.agentclientprotocol.model.SessionId
import com.agentclientprotocol.model.SessionModeId
import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.ToolCallContent
import com.agentclientprotocol.model.ToolCallLocation
import com.agentclientprotocol.model.ToolCallStatus
import com.agentclientprotocol.model.ToolKind
import com.agentclientprotocol.protocol.Protocol
import com.agentclientprotocol.rpc.TransportFrame
import com.agentclientprotocol.transport.Transport
import j3.agents.AgentCommand
import j3.agents.AgentConnection
import j3.agents.AgentEvent
import j3.agents.Attachment
import j3.agents.AttachmentKind
import j3.agents.MAX_IMAGE_BYTES
import j3.agents.attachmentProblem
import j3.agents.countProblem
import j3.agents.Message
import j3.agents.PromptCapabilities
import j3.agents.SessionInUse
import j3.agents.SessionNotResumed
import j3.agents.FileDiff
import j3.agents.ModelChoice
import j3.agents.PermissionChoice
import j3.agents.PlanEntry
import j3.agents.SessionInfo
import j3.agents.SessionOptions
import j3.agents.OPTIONS_ERROR
import j3.agents.OPTIONS_UNSUPPORTED
import com.agentclientprotocol.agent.AgentInfo
import j3.agents.SteerOutcome
import com.agentclientprotocol.rpc.MethodName
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import j3.agents.ToolStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * What Claude's adapter says about a tool call under `_meta.claudeCode`: [name] is `toolName` or `parentToolUseId`.
 * Null when it is not there, is not text, or is longer than any id or tool name.
 */
internal fun claudeMeta(meta: JsonElement?, name: String): String? =
  (((meta as? JsonObject)?.get("claudeCode") as? JsonObject)?.get(name) as? JsonPrimitive)
    ?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() && it.length <= 200 }

/** The tools of the agent that stop a background task, and the field of their input that names it. */
private val STOP_TOOLS = mapOf("TaskStop" to "task_id", "KillShell" to "shell_id", "KillBash" to "shell_id")

/** An id of a background task: the same form as the start text gives ([j3.threads.parseBackgroundStart]). */
private val TASK_ID = Regex("[A-Za-z0-9_-]{1,64}")

/**
 * The background task that a call of the agent's stop tool [toolName] asks to stop: `task_id` of `TaskStop`, or
 * `shell_id` of `KillShell` and `KillBash` (#79 Gate 0b). Null for every other tool, and for an id that is not one
 * name of at most 64 letters, digits, `_` and `-`.
 */
internal fun stopTarget(toolName: String?, rawInput: JsonElement?): String? {
  val field = STOP_TOOLS[toolName] ?: return null
  val id = ((rawInput as? JsonObject)?.get(field) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
  return id.takeIf { TASK_ID.matches(it) }
}

/**
 * The task that the input [rawInput] of a call names as the stop tools name it (`task_id`, else `shell_id`), with
 * no tool name: the name and the input can come in different updates. The session takes it only for a call whose
 * tool is a stop tool. Null for an id that is not one name of at most 64 letters, digits, `_` and `-`.
 */
internal fun stopInputId(rawInput: JsonElement?): String? = stopInput(rawInput)?.second

/** [stopInputId] with the field that named it; null for an input that names a task in both fields, or in neither. */
internal fun stopInput(rawInput: JsonElement?): Pair<String, String>? {
  val input = rawInput as? JsonObject ?: return null
  val named = listOf("task_id", "shell_id").mapNotNull { field -> (input[field] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { field to it } }
  val one = named.singleOrNull() ?: return null
  return one.takeIf { TASK_ID.matches(it.second) }
}

/** The field of the input of the stop tool [toolName] that names its task; null for a tool that is no stop tool. */
internal fun stopField(toolName: String?): String? = STOP_TOOLS[toolName]

/** The exit code in a tool call's raw output: a whole number named `exitCode` or `exit_code`. Null when there is none. */
internal fun exitCode(rawOutput: JsonElement?): Int? {
  val output = rawOutput as? JsonObject ?: return null
  val value = (output["exitCode"] ?: output["exit_code"]) as? JsonPrimitive ?: return null
  return if (value.isString) null else value.content.toIntOrNull()
}

/**
 * Whether a tool call is asked to run in the background. The input of the call says it with `run_in_background: true`.
 * The answer of Claude's tool says it with a `backgroundTaskId` under `_meta.claudeCode.toolResponse`, and for a
 * subagent with `isAsync: true` there.
 */
internal fun backgroundAsked(rawInput: JsonElement?, meta: JsonElement?): Boolean {
  val flag = (rawInput as? JsonObject)?.get("run_in_background") as? JsonPrimitive
  if (flag != null && !flag.isString && flag.content == "true") return true
  if (asyncResponse(meta) != null) return true
  val response = ((meta as? JsonObject)?.get("claudeCode") as? JsonObject)?.get("toolResponse") as? JsonObject
  val taskId = response?.get("backgroundTaskId") as? JsonPrimitive
  return taskId != null && taskId.isString && taskId.content.isNotBlank()
}

private const val RAW_START_MAX = 4_000

/**
 * The background task that the output of a tool call names. The raw output is read when it is a text of at most
 * 4 000 characters. In all other cases [contentText] is read.
 */
internal fun backgroundStart(rawOutput: JsonElement?, contentText: String?): j3.threads.BackgroundStart? {
  val raw = (rawOutput as? JsonPrimitive)?.takeIf { it.isString && it.content.length <= RAW_START_MAX }
  return j3.threads.parseBackgroundStart(if (raw != null) raw.content else contentText)
}

/**
 * The id of the background subagent whose report the agent took, when [meta] of a usage update has the hand-back
 * mark: an object under `_claude/origin` with the kind `peer`, `handback` the boolean `true`, and `from` a text of
 * an id. The answer is `from`. No other field is read: the mark holds the report of the subagent, which is never
 * kept and never logged.
 */
internal fun handBackOf(meta: JsonElement?): String? {
  val origin = (meta as? JsonObject)?.get("_claude/origin") as? JsonObject ?: return null
  if ((origin["kind"] as? JsonPrimitive)?.takeIf { it.isString }?.content != "peer") return null
  val flag = origin["handback"] as? JsonPrimitive
  if (flag == null || flag.isString || flag.content != "true") return null
  return (origin["from"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { AGENT_ID.matches(it) }
}

/**
 * The part of [meta] of a usage update that [j3.usage.limitsFromMeta] reads, as JSON text: the limits of the account
 * under `_claude/rateLimit`, and nothing else. Null when [meta] has none. The meta can hold the report of a
 * subagent: that part is not made a text.
 */
internal fun limitsMeta(meta: JsonElement?): String? =
  (meta as? JsonObject)?.get("_claude/rateLimit")?.let { JsonObject(mapOf("_claude/rateLimit" to it)).toString() }

/** The answer of Claude's tool under `_meta.claudeCode.toolResponse`, when it says that the tool started a subagent in the background. */
private fun asyncResponse(meta: JsonElement?): JsonObject? {
  val response = ((meta as? JsonObject)?.get("claudeCode") as? JsonObject)?.get("toolResponse") as? JsonObject
  val flag = response?.get("isAsync") as? JsonPrimitive
  return response?.takeIf { flag != null && !flag.isString && flag.content == "true" }
}

/** An id of a subagent, as [j3.threads.parseSubagentStart] reads it. */
private val AGENT_ID = Regex("[A-Za-z0-9_-]{1,64}")

/** The most characters of the output path of a subagent. */
private const val AGENT_PATH_MAX = 1024

/** The most characters of the name of the model of a subagent. */
private const val AGENT_MODEL_MAX = 100

/**
 * The background subagent that a tool call started. The answer of the tool is read first: `isAsync` is the boolean
 * `true` and `agentId` is a text of an id. The path is `outputFile` when it is an absolute path of at most 1024
 * characters, else it is empty. With no such answer, [contentText] is read as a launch receipt. The receipt counts
 * only for a call of the agent's tool for subagents: another tool can print the same words.
 */
internal fun subagentStart(meta: JsonElement?, contentText: String?): j3.threads.BackgroundStart? {
  val response = asyncResponse(meta)
  val id = (response?.get("agentId") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { AGENT_ID.matches(it) }
  if (response != null && id != null) {
    val path = (response["outputFile"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.startsWith("/") && it.length <= AGENT_PATH_MAX }.orEmpty()
    // The model it runs, as the agent names it (`subagent.jsonl` line 22): a short plain text, or nothing.
    val model = (response["resolvedModel"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
      ?.takeIf { it.isNotEmpty() && it.length <= AGENT_MODEL_MAX && it.none { c -> c.isISOControl() } }
    return j3.threads.BackgroundStart(id, path, j3.threads.BackgroundKind.SUBAGENT, model)
  }
  return if (claudeMeta(meta, "toolName") in j3.threads.SUBAGENT_TOOLS) j3.threads.parseSubagentStart(contentText) else null
}

/** How many steps of background subagents a connection knows by their ids. */
internal const val BACKGROUND_STEP_CALLS_MAX = 2_000

/**
 * Whether [update] is work of the agent: a message, a thought, a tool call or its update, or a plan. Such an update
 * opens an own turn when it comes with no prompt open.
 */
internal fun opensOwnTurn(update: SessionUpdate): Boolean = when (update) {
  is SessionUpdate.AgentMessageChunk, is SessionUpdate.AgentThoughtChunk, is SessionUpdate.ToolCall, is SessionUpdate.ToolCallUpdate,
  is SessionUpdate.PlanUpdate -> true
  else -> false
}

/** Whether [update] is a message chunk or a thought chunk whose text is empty. */
internal fun emptyChunk(update: SessionUpdate): Boolean = when (update) {
  is SessionUpdate.AgentMessageChunk -> (update.content as? ContentBlock.Text)?.text?.isEmpty() == true
  is SessionUpdate.AgentThoughtChunk -> (update.content as? ContentBlock.Text)?.text?.isEmpty() == true
  else -> false
}

/**
 * Whether [meta] of a usage update has the mark of the end of a turn: an object under the name `_claude/origin`.
 * Claude sends such an update as the last message of each turn. The spec knows no message that tells the end.
 * This mark is a rule of the plan (Call 1). It was read from the trials of 2026-12-10.
 */
internal fun turnEndMark(meta: JsonElement?): Boolean = (meta as? JsonObject)?.get("_claude/origin") is JsonObject

/** The events that an own turn keeps while no caller took it. The turn drops each event over this number. */
internal const val OWN_KEPT_MAX = 10_000

/** The own turns that the connection keeps for [AgentConnection.takeOwnTurn]. The oldest goes when one more opens. */
internal const val OWN_WAITING_MAX = 16

/** The ids of tool calls of earlier turns that the connection keeps. The oldest goes first. */
private const val SETTLED_CALLS_MAX = 4_096

/** The name of j3's tool server in a session: the agent shows its tools under it (`mcp__j3__send_message`). */
const val TOOL_SERVER_NAME: String = "j3"

/**
 * The tool servers a session is given: none for no [tools], else one stdio server that runs the argv of [tools] with
 * its environment (the session's secret goes there, never in the argv). Both adapters take a stdio server (handshake
 * of 2026-12-02), and both need its command as a whole path.
 */
internal fun toolServers(tools: j3.agents.AgentTools?): List<com.agentclientprotocol.model.McpServer> {
  val command = tools?.command?.firstOrNull()?.takeIf { it.startsWith("/") } ?: return emptyList()
  val env = tools.env.map { (name, value) -> com.agentclientprotocol.model.EnvVariable(name, value) }
  return listOf(com.agentclientprotocol.model.McpServer.Stdio(TOOL_SERVER_NAME, command, tools.command.drop(1), env))
}

/** Whether an agent's `initialize` answer announces steering: `_meta.steering.supported` is `true`. */
internal fun steeringAnnounced(meta: JsonElement?): Boolean =
  (((meta as? JsonObject)?.get("steering") as? JsonObject)?.get("supported") as? JsonPrimitive)?.let { !it.isString && it.booleanOrNull == true } ?: false

/** What the agent's answer to a steering request means. Only an answer that says the agent took the message counts as taken. */
internal fun steerOutcome(answer: JsonElement?): SteerOutcome = when (((answer as? JsonObject)?.get("outcome") as? JsonPrimitive)?.takeIf { it.isString }?.content) {
  "injected" -> SteerOutcome.INJECTED
  // Not asked for, and not expected with `promptRequired`; but the agent has the message, and must not get it twice.
  "startedNewTurn" -> SteerOutcome.INJECTED
  "promptRequired" -> SteerOutcome.NO_RUNNING_TURN
  // The agent got the request and said something j3 does not know: it may have the message.
  else -> SteerOutcome.UNKNOWN
}

/**
 * What a log line says of an error that came of an agent: its class, and its code when it has one. Never its
 * words: they are the agent's own and could hold a key.
 */
internal fun errorForLog(e: Throwable): String {
  val code = try { e.javaClass.getMethod("getCode").invoke(e) as? Int } catch (_: Exception) { null }
  return e.javaClass.simpleName.ifEmpty { "an error" } + if (code == null) "" else " (code $code)"
}

/** For the log and a dev command: a thread says it in its own words. */
private const val NOT_RESUMED = "The agent did not open the earlier conversation."

/** The most characters of what an agent says of a failure in the data of its error. */
private const val FAILURE_KEPT = 500

/**
 * What the agent says of the failure [e] in the data of its error, when the error itself says only "Internal error":
 * Codex ends a turn that failed so (since 2.17.0). Null when it says nothing more.
 */
internal fun saidOfFailure(e: Throwable): String? {
  val error = e as? com.agentclientprotocol.protocol.JsonRpcException ?: return null
  if (error.message != "Internal error") return null
  return ((error.data as? JsonObject)?.get("message") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.take(FAILURE_KEPT)?.takeIf { it.isNotEmpty() }
}

/** The ids of the modes of the agents j3 knows. They are j3's own words, written in its source. */
private val KNOWN_MODES = setOf(
  "default", "acceptEdits", "accept-edits", "auto", "plan", "bypassPermissions", "read-only", "workspace-write", "agent", "agent-full-access", "ask", "edits", "full",
)

/** Whether [id] is the id of a mode of an agent j3 knows: one of j3's own words. */
internal fun isKnownMode(id: String): Boolean = id in KNOWN_MODES

/**
 * The id of a mode, for a log line: as it is when j3 knows it. Any other id is the agent's own word, and a word
 * that looks like an id can be a key.
 */
/** What an own turn says when the agent still sent updates [AcpAgentConnection.ownStopLimitMs] after a Stop. */
const val OWN_NOT_STOPPED: String = "The agent did not stop. j3 closed its session."

/** What a thread says of an agent that ended while it was greeted, before it answered. */
const val AGENT_ENDED_AT_START: String = "The agent ended before it answered. Check that it starts in a terminal, then send the message again."

internal fun modeForLog(id: String?): String = when (id) {
  null -> "none"
  in KNOWN_MODES -> id
  else -> "(a mode of the agent's own)"
}

/**
 * Asks the agent with [ask] and reads its answer. To be called once the request is on its way: from then on every
 * way this ends without a readable answer is [SteerOutcome.UNKNOWN].
 */
internal suspend fun steerAnswer(ask: suspend () -> JsonElement?): SteerOutcome = try {
  steerOutcome(ask())
}
catch (e: CancellationException) {
  // A protocol that closes under a request ends it with a cancellation. Only the caller's own cancellation is one.
  currentCoroutineContext().ensureActive()
  SteerOutcome.UNKNOWN
}
catch (e: Exception) {
  java.util.logging.Logger.getLogger("j3.agents.acp").info("j3 agent steer: no usable answer: ${errorForLog(e)}")
  SteerOutcome.UNKNOWN
}

/**
 * What a tool call names in its raw input: the sort of subagent it launches (`subagent_type`), or the skill it loads
 * (`skill`), as Claude's tools take them, when it is a name: letters, digits, `.`, `_`, `-` and `:`, 200 at most.
 * Nothing else of the raw input is read. Whether the call is one of those tools is asked where it is kept.
 */
internal fun toolSubject(rawInput: JsonElement?): String? {
  val input = rawInput as? JsonObject ?: return null
  val named = sequenceOf("subagent_type", "skill").firstNotNullOfOrNull { key -> (input[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() } } ?: return null
  // Only what is shaped like a name: it is kept with the thread, and a field of that name on some other tool may hold anything.
  return named.trim().takeIf { SUBJECT_NAME.matches(it) }
}

/** No command a project declares is as long as this: a longer one is not kept with the call. */
private const val COMMAND_KEPT = 4_000

/**
 * The command in the raw input of a tool call: the text under `command`, as the agent hands it to its own tool.
 * Null when there is none. A command that is given and is no text (a list of words is not put together by
 * guessing), is blank, or is longer than [COMMAND_KEPT] is the empty text: the call ran something, and j3 does not
 * say what, so what the agent calls the call does not stand in for it.
 */
internal fun toolCommand(rawInput: JsonElement?): String? {
  val given = (rawInput as? JsonObject)?.get("command") ?: return null
  return (given as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() && it.length <= COMMAND_KEPT } ?: ""
}

/** The most characters of a description that are kept with the call. */
private const val DESCRIPTION_KEPT = 200

/**
 * What a command is for, as the agent says it beside the command: the first line of the text under `description` in
 * the raw input, at most [DESCRIPTION_KEPT] characters. Null when there is no text. Claude gives one. Other agents
 * give none.
 */
internal fun toolDescription(rawInput: JsonElement?): String? {
  val given = ((rawInput as? JsonObject)?.get("description") as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
  val line = given.trim().lineSequence().first().trim()
  val end = if (line.length > DESCRIPTION_KEPT && Character.isHighSurrogate(line[DESCRIPTION_KEPT - 1])) DESCRIPTION_KEPT - 1 else DESCRIPTION_KEPT
  return line.take(end).takeIf { it.isNotEmpty() }
}

/** The most characters of the answer of a subagent that are kept. */
private const val REPORT_KEPT = 100_000

/**
 * The answer that a subagent hands back: the text under `message` in the raw input of a call of the tool
 * `SubagentHandback` (trial of 2026-12-10, `subagent.jsonl` line 31). At most [REPORT_KEPT] characters. Null for
 * another tool, and for a message that is no text or is blank.
 */
internal fun handbackReport(toolName: String?, rawInput: JsonElement?): String? {
  if (toolName != HANDBACK_TOOL) return null
  val message = ((rawInput as? JsonObject)?.get("message") as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
  if (message.isBlank()) return null
  val end = if (message.length > REPORT_KEPT && Character.isHighSurrogate(message[REPORT_KEPT - 1])) REPORT_KEPT - 1 else REPORT_KEPT
  return message.take(end)
}

/** The tool by which a subagent of Claude's hands back its answer. */
private const val HANDBACK_TOOL = "SubagentHandback"

private val SUBJECT_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}")

/** The plan in the raw input of a plan review's tool call: both adapters put it under `plan`. */
internal fun planText(rawInput: JsonElement?): String? =
  ((rawInput as? JsonObject)?.get("plan") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

private class Unsendable(val reason: String) : Exception(reason)

/** An image's bytes, never more than an image may have: a file that grew is not read into memory first. */
private fun imageBytes(attachment: Attachment, file: Path): ByteArray {
  val bytes = try {
    Files.newInputStream(file).use { it.readNBytes(MAX_IMAGE_BYTES.toInt() + 1) }
  }
  catch (_: java.io.IOException) {
    throw Unsendable("${attachment.name} could not be read.")
  }
  if (bytes.size > MAX_IMAGE_BYTES) throw Unsendable("${attachment.name} is now over 5 MB; an image can be at most 5 MB.")
  return bytes
}

/**
 * The parameters of the `_session/steering` extension request both adapters take: the session, the message as the
 * protocol's content blocks, and `idleBehavior: promptRequired`, so that an agent with no turn running says so
 * instead of starting one of its own accord. Reads the attached files; null when one of them cannot be sent.
 */
internal fun steeringParams(sessionId: String, message: Message): JsonObject? {
  if (countProblem(message.attachments) != null) return null
  val blocks = try {
    buildJsonArray {
      if (message.text.isNotEmpty() || message.attachments.isEmpty()) addJsonObject { put("type", "text"); put("text", message.text) }
      for (attachment in message.attachments) {
        if (attachmentProblem(attachment) != null) return null
        val file = Path.of(attachment.path)
        addJsonObject {
          when (attachment.kind) {
            AttachmentKind.IMAGE -> {
              put("type", "image")
              put("data", Base64.getEncoder().encodeToString(imageBytes(attachment, file)))
              put("mimeType", attachment.mimeType ?: "image/png")
            }
            AttachmentKind.FILE -> {
              put("type", "resource_link")
              put("name", attachment.name)
              put("uri", file.toUri().toString())
              attachment.mimeType?.let { put("mimeType", it) }
              put("size", Files.size(file))
            }
          }
        }
      }
    }
  }
  catch (_: Unsendable) {
    return null
  }
  catch (_: java.io.IOException) {
    return null
  }
  return buildJsonObject {
    put("sessionId", sessionId)
    put("prompt", blocks)
    putJsonObject("_meta") { putJsonObject("steering") { put("idleBehavior", "promptRequired") } }
  }
}

/** How long an agent must have said nothing before it is closed as idle. */
internal const val QUIET_MS = 500L

/** How long what an agent wrote may take to reach the reader of its pipe. */
private const val PIPE_LOOK_MS = 50L

/** What the reader of an agent's output did last: whether it waits for more, and since when nothing came. */
class PipeWatch {
  @Volatile private var waits = false
  @Volatile private var heardAt = System.nanoTime()
  @Volatile private var whole = true
  private val lines = java.util.concurrent.atomic.AtomicLong()
  private val taken = java.util.concurrent.atomic.AtomicLong()

  /** A line was read, and goes to whoever handles it. */
  fun line() { lines.incrementAndGet() }

  /** Whoever handles the lines is done with one. */
  fun handled() {
    heardAt = System.nanoTime()
    taken.incrementAndGet()
  }

  /** [input], and this knows what is read of it. One reader. */
  fun over(input: java.io.InputStream): java.io.InputStream = object : java.io.FilterInputStream(input) {
    private inline fun reading(read: () -> Int): Int {
      waits = true
      try { return read() } finally { waits = false }
    }

    private fun came(last: Int) {
      heardAt = System.nanoTime()
      whole = last == '\n'.code
    }

    override fun read(): Int = reading { `in`.read().also { if (it >= 0) came(it) } }

    override fun read(b: ByteArray, off: Int, len: Int): Int = reading { `in`.read(b, off, len).also { if (it > 0) came(b[off + it - 1].toInt()) } }
  }

  /** The reader took all that came, the last line of it was whole, each line was handled, and nothing came for [ms]. */
  fun isQuiet(ms: Long): Boolean = waits && whole && lines.get() == taken.get() && System.nanoTime() - heardAt >= ms * 1_000_000
}

/**
 * [AgentConnection] over the Agent Client Protocol. The only place in j3 that knows the protocol library's types.
 * [transport] is called once, on [start], with the scope the connection lives in.
 */
class AcpAgentConnection(
  parentScope: CoroutineScope,
  /** What the reader of the agent's output knows of it; null for an agent with no process. */
  private val pipe: PipeWatch? = null,
  private val transport: (CoroutineScope) -> Transport,
) : AgentConnection {
  private val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext.job))
  private var protocol: Protocol? = null
  @Volatile private var wire: WatchedTransport? = null
  @Volatile private var session: ClientSession? = null

  /** The models and the effort levels of the agent, and the ones it runs. */
  internal val models = ModelWire { turn != null }

  /** Whether the agent announced that it takes a message in the middle of a turn. */
  @Volatile
  private var canSteer = false

  /** Whether a second prompt may go to an agent that takes one (#120): the user's switch. */
  @Volatile private var secondPrompts: () -> Boolean = { false }

  /** The agent takes a second prompt in place of a steering request. */
  @Volatile private var steersByPrompt = false

  /** The time without an answer to the open prompt after which it is not known whether the agent took the second one. */
  @Volatile internal var secondPromptMs = 15_000L

  override fun takeSecondPrompts(wanted: () -> Boolean) { secondPrompts = wanted }

  /** Guards the writes of [turn], and [own], [ownWaiting], [settledCalls], [backgroundCalls] and [closed]. */
  private val turnLock = Any()

  /** Where permission requests go while a turn is running; null between turns. */
  @Volatile
  private var turn: SendChannel<AgentEvent>? = null

  /**
   * The open own turn. Null when the agent does no work of its own. A prompt that starts ends it. It can open
   * beside a prompt only after the result of that prompt.
   */
  private var own: Own? = null

  /**
   * Set from the start of a prompt until its reader has read its last event. An own turn that opens in that time
   * is held: [takeOwnTurn] gives it after the last event of the prompt.
   */
  private var promptOpen = false

  /**
   * The own turns that opened while a prompt was open, the oldest first. Such a turn is work that the agent did
   * after the result of the prompt. A turn stays here when it ends.
   */
  private val heldTurns = ArrayDeque<Own>()

  /**
   * The number of prompts that started: one more each time a prompt puts its sink in. An own turn keeps the number
   * of the moment at which it opened. So the connection knows which turns stand before a prompt on the wire.
   * Written with [turnLock] held.
   */
  @Volatile
  private var promptsStarted = 0

  /** The id of the request of the open prompt on the wire. Null before it is sent. */
  private var promptRequest: com.agentclientprotocol.rpc.RequestId? = null

  /** The channel of the own turn that the open prompt took over, and the sink of that prompt. */
  private var adoptedFrom: SendChannel<AgentEvent>? = null
  private var adoptedTo: SendChannel<AgentEvent>? = null

  /**
   * The time with no update after which an own turn ends. A tool call with no end, and a request that waits for the
   * user, keep the turn open.
   */
  @Volatile
  internal var ownQuietMs = 45_000L

  /** The time with no update after which an own turn ends as stopped, counted from a Stop. An open tool call does not keep it open. */
  @Volatile
  internal var ownStopQuietMs = 5_000L

  /** The time after a Stop at which an own turn that still gets updates ends with [OWN_NOT_STOPPED]. */
  @Volatile
  internal var ownStopLimitMs = 30_000L

  /** Where the request of the open prompt is: not sent yet, with the agent, or answered. */
  private enum class PromptOnWire { NOT_SENT, SENT, RESULTED }

  private var promptOnWire = PromptOnWire.NOT_SENT

  /** The prompts of the turn that the agent has not answered. Read and written with [turnLock] held. */
  private val openPrompts = OpenPrompts()

  @Volatile private var codex: CodexEvents? = null

  override fun enableCodexBackground() {
    synchronized(turnLock) {
      if (!closed && codex == null) codex = CodexEvents()
    }
  }

  @Volatile private var onlyResume = false

  override fun resumeOnly() { onlyResume = true }

  private val suggestions = SuggestionWire()

  override fun askForSuggestions(wanted: () -> Boolean) { suggestions.wanted = wanted }

  override val asksSuggestions: Boolean get() = suggestions.asks

  override val suggestionUpdates: Flow<j3.agents.Proposal> = suggestions.news

  override val codexUpdates: Flow<j3.agents.CodexUpdate> get() = codex?.updates ?: emptyFlow()

  override suspend fun awaitCodexUpdates() { codex?.awaitUpdates() }

  override fun codexStartsInstalled() {
    synchronized(turnLock) { codex?.installed() }
  }

  private fun messages(frame: TransportFrame): List<com.agentclientprotocol.rpc.JsonRpcMessage> = when (frame) {
    is TransportFrame.Single -> listOf(frame.message)
    is TransportFrame.Batch -> frame.entries.filterIsInstance<TransportFrame.Single>().map { it.message }
    else -> emptyList()
  }

  @Volatile private var initRequestId: com.agentclientprotocol.rpc.RequestId? = null
  @Volatile private var titleSupported: Boolean = false
  override val canSetTitle: Boolean get() = titleSupported

  /** A frame goes to the agent. The request of the open prompt is noted: from now the agent has the prompt. */
  private fun frameSent(frame: TransportFrame) {
    for (message in messages(frame)) {
      models.sent(message)
      if (message is com.agentclientprotocol.rpc.JsonRpcRequest && message.method == MethodName("initialize")) {
        initRequestId = message.id
      }
      if (message !is com.agentclientprotocol.rpc.JsonRpcRequest || message.method != PROMPT_METHOD) continue
      synchronized(turnLock) {
        if (turn != null && promptOnWire == PromptOnWire.NOT_SENT) {
          promptRequest = message.id
          promptOnWire = PromptOnWire.SENT
          openPrompts.opened(message.id)
          suggestions.prompted()
        }
      }
    }
  }

  /** Keep the order of a batch. Only the matched background calls bypass the SDK's prompt and own turn. */
  private fun frameReceived(frame: TransportFrame): TransportFrame? {
    heardAt = System.nanoTime()
    messages(frame).forEach(models::received)
    // The answer to a prompt, as the library gets it. Null: it gets none, as the turn goes on under another prompt.
    fun promptAnswer(message: com.agentclientprotocol.rpc.JsonRpcMessage): com.agentclientprotocol.rpc.JsonRpcMessage? {
      if (message !is com.agentclientprotocol.rpc.JsonRpcResponse) return message
      return synchronized(turnLock) {
        val own = openPrompts.isOwn(message.id)
        if (promptOnWire == PromptOnWire.SENT && (own || message.id == promptRequest)) openPrompts.answered(message, turnCancelled)?.also {
          // In one step with the last open prompt: no message goes into a turn that has its end.
          promptOnWire = PromptOnWire.RESULTED
          suggestions.answered()
          codex?.result(it)
        }
        else message.takeUnless { own }
      }
    }
    fun consumed(message: com.agentclientprotocol.rpc.JsonRpcMessage): Boolean {
      if (message is com.agentclientprotocol.rpc.JsonRpcResponse) {
        if (initRequestId != null && message.id == initRequestId) {
          initRequestId = null
          titleSupported = message is com.agentclientprotocol.rpc.JsonRpcSuccessResponse && supportsSessionTitle(message.result)
        }
      }
      if (suggestions.consumed(message, session?.sessionId?.value, synchronized(turnLock) { promptOnWire == PromptOnWire.SENT && turn != null })) return true
      val events = codex ?: return false
      if (message !is com.agentclientprotocol.rpc.JsonRpcNotification) return false
      val update = events.tool(message, session?.sessionId?.value ?: return false) ?: return false
      return synchronized(turnLock) {
        !closed && events.note(update, promptOnWire == PromptOnWire.SENT && turn != null)
      }
    }
    fun passed(entry: TransportFrame.Single): TransportFrame.Single? {
      val message = promptAnswer(entry.message) ?: return null
      if (message is com.agentclientprotocol.rpc.JsonRpcResponse) answerRead?.invoke()
      return if (consumed(message)) null else if (message === entry.message) entry else TransportFrame.Single(message)
    }
    return when (frame) {
      is TransportFrame.Single -> passed(frame)
      is TransportFrame.Batch -> {
        val left = frame.entries.mapNotNull { if (it is TransportFrame.Single) passed(it) else it }
        when {
          left == frame.entries -> frame
          left.isEmpty() -> null
          else -> TransportFrame.Batch(left)
        }
      }
      else -> frame
    }
  }

  /** [delegate], and the connection is told of each frame before the protocol library handles it. */
  private inner class WatchedTransport(private val delegate: Transport) : Transport by delegate {
    /** Writes [message] past the protocol library, which does not learn of it. */
    fun sendUnseen(message: com.agentclientprotocol.rpc.JsonRpcRequest) = delegate.send(TransportFrame.Single(message))

    override fun send(frame: TransportFrame) {
      frameSent(frame)
      delegate.send(suggestions.outgoing(frame))
    }

    override fun onFrame(handler: (TransportFrame) -> Unit) = delegate.onFrame {
      frameReceived(it)?.let(handler)
    }
  }

  /** When the agent said something last, as [System.nanoTime] gives it. */
  @Volatile
  private var heardAt = System.nanoTime()

  /** A seam for tests: runs on the reader after an answer of the agent was looked at, and before the protocol library gets it. */
  @Volatile internal var answerRead: (() -> Unit)? = null

  /** For tests: whether the result of the open prompt came over the wire. */
  internal val promptResulted: Boolean get() = synchronized(turnLock) { promptOnWire == PromptOnWire.RESULTED }

  /** The own turns that no caller took, the oldest first. */
  private val ownWaiting = ArrayDeque<Own>()

  /** One value for each own turn that opened. A value that nobody collects is dropped when the buffer is full. */
  private val ownOpened = kotlinx.coroutines.channels.Channel<Unit>(OWN_WAITING_MAX, kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)

  override val ownTurnSignals: Flow<Unit> = ownOpened.receiveAsFlow()

  /** The ids of the tool calls of the turns that ended. An update of such a call opens no own turn. */
  private val settledCalls = LinkedHashSet<String>()

  /**
   * The ids of the tool calls that started a background subagent that still runs, the oldest first. A tool call
   * whose parent is one of them is a step of that subagent. At most [BACKGROUND_CALLS_MAX] ids are kept.
   */
  private val backgroundCalls = LinkedHashSet<String>()

  /**
   * The steps of the running background subagents that came with no prompt open. A step that nobody collects is
   * dropped when the buffer is full, the oldest first. Nothing waits to put a step in.
   */
  private val backgroundStepsChannel =
    kotlinx.coroutines.channels.Channel<AgentEvent>(BACKGROUND_STEPS_MAX, kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)

  override val backgroundSteps: Flow<AgentEvent> = backgroundStepsChannel.receiveAsFlow()

  /** For tests: the number of steps that the connection knows by their ids. */
  internal val backgroundStepCount: Int get() = synchronized(turnLock) { backgroundStepCalls.size }

  /**
   * The ids of the steps of the running background subagents, each with the id of the call that started its
   * subagent, the oldest first. An update of a step does not always name its parent. At most
   * [BACKGROUND_STEP_CALLS_MAX] are kept.
   */
  private val backgroundStepCalls = LinkedHashMap<String, String>()

  override fun backgroundAgentEnded(callId: String, last: (Long) -> Unit) {
    synchronized(turnLock) {
      backgroundCalls -= callId
      backgroundStepCalls.values.removeAll { it == callId }
      last(lastWire)
    }
  }

  /**
   * The id of the call that started the background subagent of which the tool call [id] is a step. [parent] is the
   * parent that the update names, or null. A step is known by its id from its first update with a parent. Null for a
   * call that is no step of a subagent that runs. To be called with [turnLock] held.
   */
  private fun launcherOf(id: String, parent: String?): String? {
    val launcher = parent?.takeIf { it in backgroundCalls } ?: backgroundStepCalls[id]?.takeIf { it in backgroundCalls } ?: return null
    if (backgroundStepCalls.put(id, launcher) == null) {
      val over = backgroundStepCalls.size - BACKGROUND_STEP_CALLS_MAX
      if (over > 0) backgroundStepCalls.keys.iterator().let { ids -> repeat(over) { ids.next(); ids.remove() } }
    }
    return launcher
  }

  /** [event] with [launcher] as its parent, when it names none. The session finds the subagent of a step by that parent. */
  private fun underLauncher(event: AgentEvent, launcher: String): AgentEvent = when {
    event is AgentEvent.ToolCallStarted && event.parent == null -> event.copy(parent = launcher).also { it.wire = event.wire }
    event is AgentEvent.ToolCallUpdated && event.parent == null -> event.copy(parent = launcher).also { it.wire = event.wire }
    else -> event
  }

  /** The number of the last event of a tool call on the wire ([AgentEvent.ToolCallStarted.wire]). Guarded by [turnLock]. */
  private var lastWire = 0L

  /**
   * [map], with the place on the wire in each event of a tool call. The steps of a background subagent reach the
   * session by two ways, and the number says which event came first. To be called with [turnLock] held.
   */
  private fun wired(update: SessionUpdate): List<AgentEvent> = map(update).onEach { event ->
    when (event) {
      is AgentEvent.ToolCallStarted -> event.wire = ++lastWire
      is AgentEvent.ToolCallUpdated -> event.wire = ++lastWire
      else -> {}
    }
  }

  /** Set by [close]. No own turn opens after that. A turn that no caller took before can still be taken. */
  private var closed = false

  /** A turn that the agent started by itself. [turnLock] guards each member that changes. */
  private inner class Own : j3.agents.OwnTurn {
    override val startedAt: Long = System.currentTimeMillis()

    /** The value of [promptsStarted] when this turn opened. A turn is made with [turnLock] held. */
    private val promptsBefore = promptsStarted

    override val beforePrompt: Boolean get() = promptsStarted > promptsBefore

    /** Unlimited, so that an event goes in with no wait and the order of the wire is kept. */
    val channel = kotlinx.coroutines.channels.Channel<AgentEvent>(kotlinx.coroutines.channels.Channel.UNLIMITED)

    /** The ids of the tool calls of this turn that have no end. */
    val openCalls = HashSet<String>()

    /** The time of the last update of this turn, as [System.nanoTime] gives it. */
    var lastUpdate: Long = System.nanoTime()

    /** Set when a caller took the turn. From then the caller reads the events, and no limit applies. */
    var taken = false

    /** The number of events that went in while no caller took the turn. */
    var kept = 0

    /** Set when the turn dropped an event. */
    var overLimit = false

    @Volatile
    override var endedBy: String? = null

    override val events: Flow<AgentEvent> = channel.receiveAsFlow()

    /** The time of the Stop of this turn, as [System.nanoTime] gives it. Null when the user sent no Stop. */
    var stoppedAt: Long? = null

    /** The number of requests of the agent that are in this turn and have no answer. */
    var asking = 0

    /** The coroutine that ends this turn after quiet. It runs in the scope of the connection. */
    var timer: kotlinx.coroutines.Job? = null

    /** Tells [timer] to look at the turn now. */
    val look = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    override fun end(reason: String) {
      if (!synchronized(turnLock) { endOwnTurn(this, reason, AgentEvent.TurnEnded("end_turn")) }) return
      dismissPendingPermissions(setOf(channel))
      cancelPendingQuestions(setOf(channel))
    }

    /**
     * Puts [event] in the turn. False when the turn dropped the event: then nothing is kept of it. To be called
     * with [turnLock] held.
     */
    fun put(event: AgentEvent): Boolean {
      lastUpdate = System.nanoTime()
      // The end of a call counts also when its event is dropped: a call with no end keeps the turn open.
      if (event is AgentEvent.ToolCallUpdated && (event.status == ToolStatus.DONE || event.status == ToolStatus.FAILED)) openCalls -= event.id
      if (!taken) {
        if (kept == OWN_KEPT_MAX) {
          if (!overLimit) LOG.info("j3 agent own turn: no caller took the turn, and it drops the events over the limit")
          overLimit = true
          return false
        }
        kept++
      }
      if (event is AgentEvent.ToolCallStarted) openCalls += event.id
      // An update can be the first word of a call. A call of a turn that ended is not a call of this turn.
      if (event is AgentEvent.ToolCallUpdated && (event.status == ToolStatus.PENDING || event.status == ToolStatus.RUNNING) && event.id !in settledCalls) {
        openCalls += event.id
      }
      channel.trySend(event)
      return true
    }
  }

  /** For tests: the number of tool call ids that the connection keeps for the turn that is open or ended last. */
  internal val announcedCallCount: Int get() = announcedToolCalls.value.size

  /** For tests: the number of tool calls with no end in the open own turn. */
  internal val openCallCount: Int get() = synchronized(turnLock) { own?.openCalls?.size ?: 0 }

  override fun takeOwnTurn(): j3.agents.OwnTurn? = synchronized(turnLock) { ownWaiting.removeFirstOrNull()?.also { it.taken = true } }

  /** Moves the ids of the announced tool calls to [settledCalls]: their turn is over. To be called with [turnLock] held. */
  private fun settleCalls() {
    settledCalls += announcedToolCalls.value
    val over = settledCalls.size - SETTLED_CALLS_MAX
    if (over > 0) settledCalls.iterator().let { ids -> repeat(over) { ids.next(); ids.remove() } }
    announcedToolCalls.value = emptySet()
  }

  /**
   * Opens an own turn. With no prompt open it tells [ownTurnSignals]. With a prompt open the turn is held until the
   * reader of that prompt has read its last event. To be called with [turnLock] held, when no own turn is open.
   */
  private fun openOwnTurn(): Own {
    settleCalls()
    planReviews.clear()
    turnCancelled = false
    val opened = Own()
    own = opened
    opened.timer = scope.launch { watchOwnTurn(opened) }
    if (promptOpen) {
      heldTurns.addLast(opened)
      // Only the newest turn can be open, so a turn that goes here has ended.
      while (heldTurns.size > OWN_WAITING_MAX) heldTurns.removeFirst()
    }
    else offerOwnTurn(opened)
    return opened
  }

  /** For tests: the timer of the open own turn. */
  internal fun ownTurnTimer(): kotlinx.coroutines.Job? = synchronized(turnLock) { own?.timer }

  /**
   * The time in milliseconds after which [watchOwnTurn] looks at [turn] again. Null when the turn ended: this
   * function ends the turn when its time of quiet passed. To be called with [turnLock] held.
   */
  private fun ownTurnWait(turn: Own): Long? {
    if (own !== turn) return null
    val now = System.nanoTime()
    val stopped = turn.stoppedAt
    if (stopped != null) {
      // After a Stop only quiet counts. An agent that does not go quiet is given up at the limit.
      val quietFor = (now - maxOf(stopped, turn.lastUpdate)) / 1_000_000
      val sinceStop = (now - stopped) / 1_000_000
      if (quietFor >= ownStopQuietMs) {
        endOwnTurn(turn, "stop", AgentEvent.TurnEnded("cancelled"))
        return null
      }
      if (sinceStop >= ownStopLimitMs) {
        endOwnTurn(turn, "stop", AgentEvent.Failed(OWN_NOT_STOPPED))
        return null
      }
      return minOf(ownStopQuietMs - quietFor, ownStopLimitMs - sinceStop)
    }
    val quiet = ownQuietMs
    val quietFor = (now - turn.lastUpdate) / 1_000_000
    if (quietFor < quiet) return quiet - quietFor
    // The turn works, or waits for the user. The end of the call and the answer restart the time.
    if (turn.openCalls.isNotEmpty() || turn.asking > 0) return quiet
    endOwnTurn(turn, "quiet", AgentEvent.TurnEnded("end_turn"))
    return null
  }

  /** Ends [turn] when it was quiet for [ownQuietMs]. It returns when the turn ended. */
  private suspend fun watchOwnTurn(turn: Own) {
    while (true) {
      val wait = synchronized(turnLock) { ownTurnWait(turn) } ?: return
      withTimeoutOrNull(wait.coerceAtLeast(1)) { turn.look.receive() }
    }
  }

  /** Puts [opened] in the list of [takeOwnTurn] and tells [ownTurnSignals]. To be called with [turnLock] held. */
  private fun offerOwnTurn(opened: Own) {
    ownWaiting.addLast(opened)
    // Only the newest turn can be open, so a turn that goes here has ended.
    while (ownWaiting.size > OWN_WAITING_MAX) ownWaiting.removeFirst()
    ownOpened.trySend(Unit)
  }

  /**
   * Ends [ended] when it is the open own turn: [last] is its last event, and its events complete. False for a turn
   * that ended before. To be called with [turnLock] held.
   */
  private fun endOwnTurn(ended: Own, reason: String, last: AgentEvent?): Boolean {
    if (own !== ended) return false
    ended.endedBy = reason
    if (last != null) ended.channel.trySend(last)
    ended.channel.close()
    ended.timer?.cancel()
    own = null
    LOG.info("j3 agent own turn: ended by $reason")
    return true
  }

  /**
   * Where a request of the agent goes: the channel of the open own turn, else the sink of a prompt that has no
   * result yet. With [opens] and neither, a new own turn opens. Null only after [close].
   */
  private fun sink(opens: Boolean): SendChannel<AgentEvent>? = synchronized(turnLock) {
    // An own turn that is open beside a prompt is work after the result of that prompt. A request is part of that work.
    // A request keeps its own turn open until [requestOver].
    if (closed) null
    else own?.also { it.asking++ }?.channel
         ?: turn?.takeIf { promptOnWire != PromptOnWire.RESULTED }
         ?: if (opens) openOwnTurn().also { it.asking++ }.channel else null
  }

  /** The request that [sink] gave a sink to is over. For an own turn the time of quiet starts again. */
  private fun requestOver(sink: SendChannel<AgentEvent>) {
    synchronized(turnLock) {
      own?.takeIf { it.channel === sink }?.let {
        it.asking--
        it.lastUpdate = System.nanoTime()
      }
    }
  }

  /** Sends [event] to [sink]. False when the sink closed: its turn ended, or the connection closed. */
  private suspend fun sent(sink: SendChannel<AgentEvent>, event: AgentEvent): Boolean = try {
    sink.send(event)
    true
  }
  catch (_: kotlinx.coroutines.channels.ClosedSendChannelException) {
    // A prompt took the own turn of the request over. The request is shown in the turn of that prompt.
    val heir = synchronized(turnLock) { adoptedTo?.takeIf { adoptedFrom === sink } }
    heir != null && sentTo(heir, event)
  }
  catch (e: CancellationException) {
    // The reader of the sink was cut off. Only the cancellation of this request is a cancellation.
    currentCoroutineContext().ensureActive()
    false
  }

  /** Sends [event] to [heir]. False when it closed or its reader was cut off. */
  private suspend fun sentTo(heir: SendChannel<AgentEvent>, event: AgentEvent): Boolean = try {
    heir.send(event)
    true
  }
  catch (_: kotlinx.coroutines.channels.ClosedSendChannelException) {
    false
  }
  catch (e: CancellationException) {
    currentCoroutineContext().ensureActive()
    false
  }

  /** Keeps the id of the tool call of [event], as the turn of a prompt does. */
  private fun noteToolCall(event: AgentEvent) {
    if (event is AgentEvent.ToolCallStarted) announcedToolCalls.update { it + event.id }
    if (event is AgentEvent.ToolCallUpdated) announcedToolCalls.update { it + event.id }
    if (event is AgentEvent.ToolCallStarted && event.kind == "switch_mode") planReviews += event.id
    if (event is AgentEvent.ToolCallUpdated && event.kind == "switch_mode") planReviews += event.id
    // A step of a background subagent in the events of a turn: a later update of it can name no parent.
    when (event) {
      is AgentEvent.ToolCallStarted -> event.parent?.let { synchronized(turnLock) { launcherOf(event.id, it) } }
      is AgentEvent.ToolCallUpdated -> event.parent?.let { synchronized(turnLock) { launcherOf(event.id, it) } }
      else -> {}
    }
    // The call started a background subagent: the steps of that subagent name this call as their parent.
    if (event is AgentEvent.ToolCallUpdated && event.background?.kind == j3.threads.BackgroundKind.SUBAGENT) {
      synchronized(turnLock) {
        backgroundCalls += event.id
        val over = backgroundCalls.size - BACKGROUND_CALLS_MAX
        if (over > 0) backgroundCalls.iterator().let { ids -> repeat(over) { ids.next(); ids.remove() } }
      }
    }
  }

  /**
   * Gives an update that came with no prompt open to the own turn, and opens that turn at the first content update.
   * This function does not suspend, so the order of the wire is kept.
   */
  private fun ownTurnUpdate(update: SessionUpdate) {
    // [notified] keeps the mode and the command list. They are no events of an own turn.
    if (update is SessionUpdate.CurrentModeUpdate || update is SessionUpdate.ConfigOptionUpdate || update is SessionUpdate.AvailableCommandsUpdate) {
      // It is a sign of life of the agent.
      synchronized(turnLock) { own?.lastUpdate = System.nanoTime() }
      return
    }
    val marked = ownTurnEvents(update) ?: return
    // The end of an own turn cancels its requests, as [Own.end] does.
    dismissPendingPermissions(setOf(marked.channel))
    cancelPendingQuestions(setOf(marked.channel))
  }

  /**
   * [ownTurnUpdate] for an update that can be an event. The answer is the own turn that [update] ended.
   * An update ends a turn when it has the mark of [turnEndMark]. Null when it ended none.
   */
  private fun ownTurnEvents(update: SessionUpdate): Own? {
    synchronized(turnLock) {
      if (closed) return null
      val prompt = turn
      if (prompt != null && promptOnWire != PromptOnWire.RESULTED) {
        // The agent sent this update before the result of the prompt. It is work of the turn of the prompt.
        // The sink has no limit, so it refuses an event only when its reader is gone.
        for (event in wired(update)) {
          if (prompt.trySend(event).isSuccess) noteToolCall(event)
        }
        return null
      }
      // A step of a background subagent that runs. It opens no own turn, and it is no event of an open one: the
      // calls and the time of quiet of that turn stay as they are. The end of a step that started in the turn of a
      // prompt is such a step too, so it is not dropped below.
      val launcher = when (update) {
        is SessionUpdate.ToolCall -> launcherOf(update.toolCallId.value, claudeMeta(update._meta, "parentToolUseId"))
        is SessionUpdate.ToolCallUpdate -> launcherOf(update.toolCallId.value, claudeMeta(update._meta, "parentToolUseId"))
        else -> null
      }
      if (launcher != null) {
        // The id of a step is not kept with the calls that a turn announced: no turn ends that would let it go.
        for (event in wired(update)) backgroundStepsChannel.trySend(underLauncher(event, launcher))
        return null
      }
      val open = own
      // The agent took the report of a background task, and no turn is open that can say so. The usage of such an
      // update is dropped, as before. Nothing of the mark but the id of the task is read.
      if (open == null && update is SessionUpdate.UsageUpdate) {
        handBackOf(update._meta)?.let { backgroundStepsChannel.trySend(AgentEvent.BackgroundReported(it)) }
      }
      // Each update is a sign of life of the agent, also one that gives no event.
      open?.lastUpdate = System.nanoTime()
      if (open == null) {
        if (!opensOwnTurn(update)) return null
        // A chunk with an empty text is no work. It opens no turn, and the thread does not say Working for it.
        if (emptyChunk(update)) return null
        // The call belongs to a turn that ended. Its update is dropped.
        if (update is SessionUpdate.ToolCallUpdate && update.toolCallId.value.let { it in settledCalls || it in announcedToolCalls.value }) return null
      }
      val events = wired(update)
      if (events.isEmpty()) return null
      val into = open ?: openOwnTurn()
      for (event in events) {
        if (into.put(event)) noteToolCall(event)
      }
      // The last message of a turn of Claude. Its usage went in before the end.
      return into.takeIf { update is SessionUpdate.UsageUpdate && turnEndMark(update._meta) && endOwnTurn(it, "mark", AgentEvent.TurnEnded("end_turn")) }
    }
  }
  /**
   * A request of the agent's that waits for the user. [answer] is completed with the answer, or with null to cancel.
   * [taken] says whether the handler that waits for it got the answer while it was still alive. [owner] is the sink
   * of the turn in which the request is shown.
   */
  private class Pending<T>(val owner: SendChannel<AgentEvent>) {
    val answer = CompletableDeferred<T?>()
    val taken = CompletableDeferred<Boolean>()

    /** Hands [value] over. True only when a live handler took it: a handler that was cut off takes nothing. */
    suspend fun deliver(value: T?): Boolean = answer.complete(value) && taken.await()

    /** For the handler: waits for the answer and says that it has it. Throws when the handler was cut off first. */
    suspend fun take(): T? {
      val value = answer.await()
      currentCoroutineContext().ensureActive()
      taken.complete(true)
      return value
    }

    /** For the handler's `finally`: an answer that comes from now on is taken by nobody. */
    fun abandon() {
      taken.complete(false)
    }
  }

  private val pendingPermissions = ConcurrentHashMap<String, Pending<String>>()

  /** Questions waiting for the user, by request id. */
  private val pendingQuestions = ConcurrentHashMap<String, Pending<Map<String, List<String>>>>()

  /** Guards [knownMode] and [modeAnnouncementCount]. */
  private val modeRecord = Any()

  /** The agent's mode as j3 last set it or the agent last announced it; null before the session exists. */
  private var knownMode: String? = null

  /** The mode that the agent itself said last that it is in: at the start of the session, or in an update. Never what j3 asked for. */
  private val saidMode = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

  /** Counts what the agent said about its mode, so a switch can tell that the agent spoke while it was on its way. */
  private var modeAnnouncementCount = 0L

  /** Mode announcements that came while no turn was collecting, for [modeAnnouncements]. Only the newest are kept. */
  private val announced = kotlinx.coroutines.channels.Channel<AgentEvent.ModeChanged>(16, kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)

  override val modeAnnouncements: Flow<AgentEvent.ModeChanged> = announced.receiveAsFlow()

  override val modelAnnouncements: Flow<j3.agents.ModelsListed> get() = models.news

  /** Set when the running turn is being cancelled: a question that comes after that is not shown. */
  @Volatile
  private var turnCancelled = false

  /**
   * The newest command list that arrived outside a turn and has not been passed on yet. Agents send their commands
   * right after the session is made, before any prompt; the list is handed to the next turn that can take it.
   */
  private val commandsOutsideTurn = AtomicReference<AgentEvent.CommandsAvailable?>(null)
  private val commandsOrder = Mutex()

  /** Ids of the tool calls of the running turn that the agent announced as a plan review. */
  private val planReviews: MutableSet<String> = ConcurrentHashMap.newKeySet()

  /** Ids of the tool calls announced so far in the running turn. */
  private val announcedToolCalls = MutableStateFlow<Set<String>>(emptySet())

  /** The name and the version the agent gave of itself when greeted: its own words. Null before that, and when it gave none. */
  @Volatile
  internal var implementation: Pair<String, String>? = null
    private set

  private val isCodex: Boolean get() = implementation?.first == CODEX_IMPLEMENTATION

  /**
   * Whether the session was told a mode. Codex reads the mode that it reports at the start of a session from the
   * sandbox of the user's configuration, or of the earlier session, and keeps the approvals of that configuration until
   * it is told a mode (since 2.17.0). So it is told also the mode that it reports.
   */
  @Volatile
  private var modeTold = false

  override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo = start(cwd, resumeSessionId, onStatus, null)

  override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit, tools: j3.agents.AgentTools?): SessionInfo =
    open(cwd, resumeSessionId, tools, null)

  override suspend fun startForCheck(cwd: Path, meta: JsonObject?): SessionInfo = open(cwd, null, null, meta)

  override suspend fun sessionOptions(cwd: Path, meta: JsonObject?): SessionOptions {
    return try {
      greet()
      val protocol = this.protocol ?: return SessionOptions.NotLearned(OPTIONS_ERROR)
      sessionOptionsOf(protocol.sendRequestRaw(MethodName(SESSION_OPTIONS), sessionOptionsParams(cwd, meta)))
    }
    catch (e: CancellationException) {
      // A protocol that closes under a request ends it with a cancellation. Only the caller's own cancellation is one.
      currentCoroutineContext().ensureActive()
      LOG.info("j3 agent options: no answer: ${errorForLog(e)}")
      SessionOptions.NotLearned(OPTIONS_ERROR)
    }
    catch (e: com.agentclientprotocol.protocol.JsonRpcException) {
      LOG.info("j3 agent options: ${errorForLog(e)}")
      SessionOptions.NotLearned(if (e.code == com.agentclientprotocol.rpc.JsonRpcErrorCode.METHOD_NOT_FOUND.code) OPTIONS_UNSUPPORTED else OPTIONS_ERROR)
    }
    catch (e: Exception) {
      LOG.info("j3 agent options: ${errorForLog(e)}")
      SessionOptions.NotLearned(OPTIONS_ERROR)
    }
  }

  /**
   * Runs a protocol call that cancels with a [CancellationException] when the protocol closes. Only the caller's own
   * cancellation stays a cancellation; a closed protocol becomes an [java.io.IOException] with [closedMessage].
   */
  private suspend fun <T> protocolCall(closedMessage: String = "The agent closed the conversation.", block: suspend () -> T): T = try {
    block()
  }
  catch (e: CancellationException) {
    currentCoroutineContext().ensureActive()
    throw java.io.IOException(closedMessage, e)
  }

  /**
   * Starts the protocol and greets the agent. It sets [protocol], [implementation] and [canSteer]. The greeting is
   * the same for a thread and for a check.
   */
  private suspend fun greet(): Pair<Client, AgentInfo> {
    val wire = WatchedTransport(transport(scope)).also { this.wire = it }
    val protocol = Protocol(scope, wire)
    this.protocol = protocol
    val client = Client(protocol)
    protocol.start()
    // Without this the agents do not ask: Claude switches its question tool off, Codex answers itself with nothing.
    val agent = protocolCall(AGENT_ENDED_AT_START) {
      client.initialize(ClientInfo(capabilities = ClientCapabilities(elicitation = ElicitationCapabilities(form = ElicitationFormCapabilities()), _meta = WRITER_GUARD)))
    }
    implementation = agent.implementation?.let { it.name to it.version }
    val announced = steeringAnnounced(agent._meta) || steeringAnnounced(agent.capabilities._meta)
    steersByPrompt = !announced && takesSecondPrompt(implementation)
    canSteer = announced || (steersByPrompt && secondPrompts())
    return client to agent
  }

  /** [start], with [meta] as the `_meta` of a new session. A thread gives no [meta]; only a check gives one. */
  @OptIn(UnstableApi::class)
  private suspend fun open(cwd: Path, resumeSessionId: String?, tools: j3.agents.AgentTools?, meta: JsonObject?): SessionInfo {
    val (client, agent) = greet()
    val takes = PromptCapabilities(images = agent.capabilities.promptCapabilities.image, files = true)
    val parameters = SessionCreationParameters(cwd.toString(), toolServers(tools), _meta = meta)
    var resumed = false
    if (onlyResume && (resumeSessionId == null || agent.capabilities.sessionCapabilities.resume == null)) throw SessionNotResumed(NOT_RESUMED)
    val session = if (resumeSessionId != null && agent.capabilities.sessionCapabilities.resume != null) {
      val resumedSession = try {
        // Resume, not load: the transcript is already on j3's side, so the agent must not replay its history.
        client.resumeSession(SessionId(resumeSessionId), parameters) { _, _ -> newOperations() }.also { resumed = true }
      }
      catch (e: CancellationException) {
        // A protocol that closes under resume ends it with a cancellation: do not fall back to a new session.
        currentCoroutineContext().ensureActive()
        throw java.io.IOException(AGENT_ENDED_AT_START, e)
      }
      catch (e: Exception) {
        if (heldElsewhere(e)) {
          LOG.info("j3 agent resume: another program has the session open")
          throw SessionInUse("The conversation is open in another program.")
        }
        if (onlyResume) {
          LOG.info("j3 agent resume: the session could not be resumed (${errorForLog(e)})")
          // A request for a sign-in stays one: it has its own words and its own way out.
          throw if (j3.agents.needsSignIn(e)) e else SessionNotResumed(NOT_RESUMED)
        }
        LOG.info("j3 agent resume: the earlier session could not be resumed (${errorForLog(e)}); starting a new session")
        null
      }
      resumedSession ?: protocolCall(AGENT_ENDED_AT_START) {
        // A fresh secret for the new session: the agent may have started the failed resume's tool server with the old one.
        val fresh = if (tools?.renew != null) SessionCreationParameters(cwd.toString(), toolServers(tools.renew.invoke())) else parameters
        client.newSession(fresh) { _, _ -> newOperations() }
      }
    }
    else {
      protocolCall(AGENT_ENDED_AT_START) { client.newSession(parameters) { _, _ -> newOperations() } }
    }
    this.session = session
    if (session.modesSupported) synchronized(modeRecord) {
      knownMode = session.currentMode.value.value
      // What it said since the session was made is newer.
      if (modeAnnouncementCount == 0L) saidMode.value = session.currentMode.value.value
    }
    val effort = selectOption(session, SessionConfigOptionCategory.THOUGHT_LEVEL, "effort")
    val efforts = choices(effort)
    // An agent may offer both a model list and a "model" option (Codex does, and its list repeats every model once
    // per effort level). The option is the shorter, truer list, and effort has its own option beside it.
    // Only an option the agent itself marks as the model one replaces a model list; one merely called "model" is
    // trusted only when there is no list to go by.
    val hasModelList = session.modelsSupported && session.availableModels.isNotEmpty()
    val modelOption = if (hasModelList) selects(session).firstOrNull { it.category == SessionConfigOptionCategory.MODEL }
                      else selectOption(session, SessionConfigOptionCategory.MODEL, "model")
    val withList = modelOption == null && hasModelList
    // Some agents (Claude's adapter among them) offer their models as a "model" config option instead of a model list.
    val offered = if (withList) session.availableModels.map { ModelChoice(it.modelId.value, it.name) } else choices(modelOption)
    val current = if (withList) session.currentModel.value.value else modelOption?.currentValue?.value
    val currentEffort = effort?.currentValue?.value
    models.started(session.sessionId.value, j3.agents.ModelsListed(offered, current, efforts, currentEffort), modelOption?.id, effort?.id, session.configOptionsSupported, withList)
    return SessionInfo(session.sessionId.value, offered, current, efforts, currentEffort, resumed, takes, canSteer, modeIds(session), currentModeId(session), modeNames(session),
                       canResume = agent.capabilities.sessionCapabilities.resume != null)
  }

  /** The ids of the modes the session offers in its mode list: the ones [selectMode] can switch to. */
  @OptIn(UnstableApi::class)
  private fun modeIds(session: ClientSession): List<String> = if (session.modesSupported) session.availableModes.map { it.id.value } else emptyList()

  @OptIn(UnstableApi::class)
  private fun currentModeId(session: ClientSession): String? = if (session.modesSupported) session.currentMode.value.value else null

  @OptIn(UnstableApi::class)
  private fun modeNames(session: ClientSession): Map<String, String> =
    if (session.modesSupported) session.availableModes.associate { it.id.value to it.name } else emptyMap()

  private fun choices(option: SessionConfigOption.Select?): List<ModelChoice> = choicesOf(option)

  override fun prompt(text: String): Flow<AgentEvent> = prompt(Message(text))

  /**
   * The message as the protocol's content blocks: the text, then each attachment in order. An image goes with its
   * bytes; any other file as a link to where it is on disk, which the agent opens itself. Reads files.
   */
  /** The message last made ready by [check], with its content; used by the [prompt] that follows for that message. */
  @Volatile
  private var ready: Pair<Message, List<ContentBlock>>? = null

  override suspend fun check(message: Message): String? {
    ready = null
    if (message.attachments.isEmpty()) return null
    return try {
      val content = withContext(Dispatchers.IO) { blocks(message) }
      ready = message to content
      null
    }
    catch (e: Unsendable) {
      e.reason
    }
  }

  private fun blocks(message: Message): List<ContentBlock> {
    val blocks = ArrayList<ContentBlock>()
    countProblem(message.attachments)?.let { throw Unsendable(it) }
    if (message.text.isNotEmpty() || message.attachments.isEmpty()) blocks += ContentBlock.Text(message.text)
    for (attachment in message.attachments) {
      attachmentProblem(attachment)?.let { throw Unsendable(it) }
      val file = Path.of(attachment.path)
      blocks += when (attachment.kind) {
        AttachmentKind.IMAGE -> ContentBlock.Image(
          data = Base64.getEncoder().encodeToString(imageBytes(attachment, file)), mimeType = attachment.mimeType ?: "image/png",
        )
        AttachmentKind.FILE -> ContentBlock.ResourceLink(
          name = attachment.name, uri = file.toUri().toString(), mimeType = attachment.mimeType,
          size = try { Files.size(file) } catch (_: java.io.IOException) { throw Unsendable("${attachment.name} could not be read.") },
        )
      }
    }
    return blocks
  }

  override fun prompt(message: Message): Flow<AgentEvent> = prompt(message, j3.agents.Dispatch.ALWAYS)

  override fun prompt(message: Message, dispatch: j3.agents.Dispatch): Flow<AgentEvent> = prompt(message, dispatch) {}

  /** Tell the process watcher as soon as this prompt has put its end in the queue. */
  internal fun prompt(message: Message, dispatch: j3.agents.Dispatch, queued: () -> Unit): Flow<AgentEvent> {
    val run = PromptRun(queued)
    // No limit: an update that the library hands over outside the prompt goes in with no wait.
    return promptEvents(message, dispatch, run).buffer(kotlinx.coroutines.channels.Channel.UNLIMITED).onCompletion {
      // A message that was not sent opened no prompt.
      val sink = run.sink ?: return@onCompletion
      // The reader has read the last event. The own turns that opened after the result of the prompt can be taken now.
      synchronized(turnLock) {
        promptOpen = false
        adoptedFrom = null
        adoptedTo = null
        while (true) offerOwnTurn(heldTurns.removeFirstOrNull() ?: break)
      }
      // Only the requests of this prompt, and of the own turn that it took over. An own turn that is open now keeps its requests.
      val ended = setOfNotNull(sink, run.adopted)
      dismissPendingPermissions(ended)
      cancelPendingQuestions(ended)
    }
  }

  /** One collection of [prompt]: its sink when the prompt opened, and the channel of the own turn that it took over. */
  private class PromptRun(val queued: () -> Unit) {
    @Volatile var sink: SendChannel<AgentEvent>? = null
    @Volatile var adopted: SendChannel<AgentEvent>? = null
  }

  private fun promptEvents(message: Message, dispatch: j3.agents.Dispatch, run: PromptRun): Flow<AgentEvent> = channelFlow {
    suspend fun finish(event: AgentEvent) {
      send(event)
      run.queued()
    }
    val session = session
    if (session == null) {
      finish(AgentEvent.Failed("The agent is not connected."))
      return@channelFlow
    }
    // What [check] read for this very message is what goes; a message nobody checked is read now.
    val checked = ready?.takeIf { it.first === message }?.second
    ready = null
    val content = try {
      checked ?: withContext(Dispatchers.IO) { blocks(message) }
    }
    catch (e: Unsendable) {
      // Nothing has been sent: the turn ends here with the reason.
      finish(AgentEvent.Failed("Nothing was sent: ${e.reason}"))
      return@channelFlow
    }
    var adopted: SendChannel<AgentEvent>? = null
    synchronized(turnLock) {
      // The prompt takes over. The requests of the own turn stay: the user can answer them in the turn of the prompt.
      own?.let {
        adopted = it.channel
        endOwnTurn(it, "prompt", AgentEvent.TurnEnded("end_turn"))
      }
      adoptedFrom = adopted
      adoptedTo = this
      run.adopted = adopted
      run.sink = this
      // Each own turn that opened up to here stands before this prompt.
      promptsStarted++
      promptOpen = true
      promptRequest = null
      promptOnWire = PromptOnWire.NOT_SENT
      settleCalls()
      planReviews.clear()
      turnCancelled = false
      turn = this
    }
    try {
      commandsOrder.withLock { commandsOutsideTurn.getAndSet(null)?.let { send(it) } }
      val children = if (codex != null) PromptChildren() else null
      // The last thing before the request: after a no, nothing of the message goes.
      if (!dispatch.claim()) return@channelFlow
      session.prompt(content).collect { event ->
        when (event) {
          is Event.SessionUpdateEvent -> for (mapped in map(event.update).also {
            children?.attach(event.update, it)
          }) {
            send(mapped)
            noteToolCall(mapped)
          }
          is Event.PromptResponseEvent -> {
            val reason = event.response.stopReason.name.lowercase()
            val end = synchronized(turnLock) {
              AgentEvent.TurnEnded(reason, codex?.takeStarts().orEmpty(), codex?.takeMissingTools().orEmpty())
            }
            finish(end)
          }
        }
      }
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Throwable) {
      // The agent asks for a sign-in: the thread offers one. The agent's own words are not shown for it.
      val failure = if (j3.agents.needsSignIn(e)) AgentEvent.Failed(j3.agents.SIGN_IN_NEEDED, signIn = true)
                    else AgentEvent.Failed(saidOfFailure(e) ?: e.message ?: e.javaClass.simpleName)
      finish(failure)
    }
    finally {
      // The requests of the prompt wait until its reader has read the last event ([prompt]).
      synchronized(turnLock) {
        codex?.abortPending()
        openPrompts.over()
        turn = null
      }
    }
  }

  override suspend fun steer(message: Message): SteerOutcome = steer(message, j3.agents.Dispatch.ALWAYS)

  override suspend fun steer(message: Message, dispatch: j3.agents.Dispatch): SteerOutcome {
    val session = session ?: return SteerOutcome.UNSUPPORTED
    val protocol = protocol ?: return SteerOutcome.UNSUPPORTED
    if (!canSteer || (steersByPrompt && !secondPrompts())) return SteerOutcome.UNSUPPORTED
    // A message that cannot be read is not steered; sent the ordinary way, it is refused there with the reason.
    val params = withContext(Dispatchers.IO) { steeringParams(session.sessionId.value, message) } ?: return SteerOutcome.UNSUPPORTED
    if (!dispatch.claim()) return SteerOutcome.NO_RUNNING_TURN
    // Up to here nothing went to the agent. From here the request may have reached it, whatever comes back.
    if (steersByPrompt) return secondPrompt(JsonObject(params - "_meta"))
    return steerAnswer { protocol.sendRequestRaw(MethodName(STEERING), params) }
  }

  /** Sends a prompt with [params] into the open turn. The library allows one prompt at a time, so this one goes past it. */
  private suspend fun secondPrompt(params: JsonObject): SteerOutcome {
    val taken = synchronized(turnLock) {
      if (turn == null || turnCancelled || promptOnWire != PromptOnWire.SENT) return SteerOutcome.NO_RUNNING_TURN
      val wire = wire ?: return SteerOutcome.NO_RUNNING_TURN
      val (id, taken) = openPrompts.add()
      try {
        // With the lock held: the answer to the open prompt is read after this one is noted and sent.
        wire.sendUnseen(com.agentclientprotocol.rpc.JsonRpcRequest(id, PROMPT_METHOD, params))
      }
      catch (e: Exception) {
        // The channel to the agent is closed: nothing went out.
        openPrompts.notSent(id)
        LOG.info("j3 agent steer: the second prompt was not sent: ${errorForLog(e)}")
        return SteerOutcome.NO_RUNNING_TURN
      }
      taken
    }
    return withTimeoutOrNull(secondPromptMs) { taken.await() } ?: SteerOutcome.UNKNOWN
  }

  override suspend fun setTitle(title: String): Boolean {
    if (!titleSupported) return false
    val activeSession = session ?: return false
    val activeProtocol = protocol ?: return false
    val params = kotlinx.serialization.json.buildJsonObject {
      put("sessionId", kotlinx.serialization.json.JsonPrimitive(activeSession.sessionId.value))
      put("title", kotlinx.serialization.json.JsonPrimitive(title))
    }
    return try {
      activeProtocol.sendRequestRaw(MethodName("session/set_title"), params)
      true
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      currentCoroutineContext().ensureActive()
      false
    }
    catch (e: Exception) {
      // Never log the thread title; only event kind / exception class.
      com.intellij.openapi.diagnostic.Logger.getInstance(AcpAgentConnection::class.java)
        .info("j3 #99: session/set_title refused (${e.javaClass.simpleName})")
      false
    }
  }

  override suspend fun answerPermission(requestId: String, choiceId: String?) {
    deliverPermission(requestId, choiceId)
  }

  override suspend fun answerQuestion(requestId: String, answers: Map<String, List<String>>?) {
    deliverQuestion(requestId, answers)
  }

  // True only when the agent's request was still waiting and this is the answer it gets. What the protocol then
  // does with the answer on its way out is not known here.
  override suspend fun deliverPermission(requestId: String, choiceId: String?): Boolean =
    pendingPermissions.remove(requestId)?.deliver(choiceId) ?: false

  override suspend fun deliverQuestion(requestId: String, answers: Map<String, List<String>>?): Boolean =
    pendingQuestions.remove(requestId)?.deliver(answers) ?: false

  override suspend fun selectModel(modelId: String) {
    val session = session ?: return
    val configId = models.modelOption
    protocolCall { if (configId != null) session.setConfigOption(configId, SessionConfigValueId(modelId)) else session.setModel(ModelId(modelId)) }
  }

  private fun isModeOption(option: SessionConfigOption.Select) = option.category == SessionConfigOptionCategory.MODE || option.id.value == "mode"

  override suspend fun selectMode(modeId: String): Boolean {
    val session = session ?: return false
    if (!session.modesSupported || session.availableModes.none { it.id.value == modeId }) return false
    // Not the library's own record: that one follows mode updates only, and some agents never send one.
    val (known, saidBefore) = synchronized(modeRecord) { knownMode to modeAnnouncementCount }
    val before = known ?: session.currentMode.value.value
    if (before == modeId && (modeTold || !isCodex)) return true
    try {
      session.setMode(SessionModeId(modeId))
      modeTold = true
      // The agent said something about its mode while the switch was on its way: which of the two came last is not
      // known, so what the agent said stays on record and the next switch to this mode goes out again.
      synchronized(modeRecord) { if (modeAnnouncementCount == saidBefore) knownMode = modeId }
    }
    catch (e: CancellationException) {
      currentCoroutineContext().ensureActive()
      LOG.info("j3 agent mode: ${modeForLog(before)} -> ${modeForLog(modeId)} refused: ${errorForLog(e)}")
      return false
    }
    catch (e: Exception) {
      LOG.info("j3 agent mode: ${modeForLog(before)} -> ${modeForLog(modeId)} refused: ${errorForLog(e)}")
      return false
    }
    // The agent confirms a mode change with an update of its own; without that confirmation the request may have been
    // accepted and ignored, which for an ask-first mode must not go unnoticed. Claude's adapter reports it as a change
    // of its "mode" config option rather than as a mode update, so both count.
    // Checked on the side: the caller must not wait several seconds for an agent that never sends a confirmation.
    scope.launch {
      val confirmed = withTimeoutOrNull(MODE_CONFIRM_MS) {
        val byMode = session.currentMode.map { it.value == modeId }
        // Asking an agent without config options for them is an error, not an empty list.
        val byOption = if (!session.configOptionsSupported) emptyFlow() else session.configOptions.map { options ->
          options.filterIsInstance<SessionConfigOption.Select>().any { isModeOption(it) && it.currentValue.value == modeId }
        }
        merge(byMode, byOption).first { it }
      } != null
      LOG.info("j3 agent mode: ${modeForLog(before)} -> ${modeForLog(modeId)}, confirmed by the agent: $confirmed")
    }
    return true
  }

  override fun isInMode(modeId: String): Boolean = saidMode.value == modeId

  override suspend fun confirmsMode(modeId: String): Boolean = withTimeoutOrNull(MODE_CONFIRM_MS) { saidMode.first { it == modeId } } != null

  /** The agent's select option of this [category], or failing that the one with this [id]. */
  private fun selectOption(session: ClientSession, category: SessionConfigOptionCategory, id: String): SessionConfigOption.Select? {
    val selects = selects(session)
    return selects.firstOrNull { it.category == category } ?: selects.firstOrNull { it.id.value == id }
  }

  private fun selects(session: ClientSession): List<SessionConfigOption.Select> =
    if (!session.configOptionsSupported) emptyList() else session.configOptions.value.filterIsInstance<SessionConfigOption.Select>()

  override suspend fun selectEffort(effortId: String) {
    val session = session ?: return
    // Refused, so that the thread does not show a level that the agent was never told.
    val configId = models.effortOption ?: throw IllegalStateException("The agent gives no way to change its effort.")
    protocolCall { session.setConfigOption(configId, SessionConfigValueId(effortId)) }
  }

  override suspend fun cancel() {
    // The flag first, the sweeps second. A request registers first and reads the flag second: one of the two sees the other.
    // In one step with the choice of the turns: a turn that opens after this step is not stopped, and keeps its requests.
    val stopped = synchronized(turnLock) {
      turnCancelled = true
      // An open own turn notes the time. Its timer ends it when the agent went quiet, or at the limit.
      own?.let {
        if (it.stoppedAt == null) it.stoppedAt = System.nanoTime()
        it.look.trySend(Unit)
      }
      (listOfNotNull(turn, own?.channel, adoptedFrom) + heldTurns.map { it.channel }).toSet()
    }
    dismissPendingPermissions(stopped)
    cancelPendingQuestions(stopped)
    // A transport that is closed has no agent to tell: the agent went away, or the connection was closed, as the
    // cancel was on its way. Its turn ends by that end. A cancel of the caller itself is still thrown.
    try {
      session?.cancel()
    }
    catch (_: kotlinx.coroutines.channels.ClosedSendChannelException) {
    }
    catch (_: kotlin.coroutines.cancellation.CancellationException) {
      kotlinx.coroutines.currentCoroutineContext().ensureActive()
    }
  }

  /** Whether nothing of the agent is open, waits or is on its way. To be called with [turnLock] held. */
  private fun isQuiet(): Boolean =
    !closed && session != null && turn == null && !promptOpen && own == null && ownWaiting.isEmpty() && heldTurns.isEmpty() && backgroundCalls.isEmpty() &&
    codex?.quiet != false && pendingPermissions.isEmpty() && pendingQuestions.isEmpty() &&
    System.nanoTime() - heardAt >= QUIET_MS * 1_000_000 && pipe?.isQuiet(QUIET_MS) != false

  override fun closeIfIdle(): Boolean {
    if (!synchronized(turnLock) { isQuiet() }) return false
    // What the agent had written by then is with the reader after this, and the second look sees it.
    try {
      Thread.sleep(PIPE_LOOK_MS)
    }
    catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
      return false
    }
    synchronized(turnLock) {
      if (!isQuiet()) return false
      endTurns()
    }
    closeRest()
    return true
  }

  override fun close() {
    synchronized(turnLock) { endTurns() }
    closeRest()
  }

  /** No own turn opens from here on, and the open one ends. To be called with [turnLock] held. */
  private fun endTurns() {
    closed = true
    codex?.close()
    own?.let { endOwnTurn(it, "closed", null) }
    // The turns that no caller took stay for [takeOwnTurn]: each has its end now, and its events are work of
    // the agent. A turn that waited for the end of a prompt is newer than each turn of the list.
    while (true) ownWaiting.addLast(heldTurns.removeFirstOrNull() ?: break)
    while (ownWaiting.size > OWN_WAITING_MAX) ownWaiting.removeFirst()
    backgroundCalls.clear()
    backgroundStepCalls.clear()
  }

  private fun closeRest() {
    ownOpened.close()
    backgroundStepsChannel.close()
    try {
      dismissPendingPermissions()
      cancelPendingQuestions()
      protocol?.close()
    }
    finally {
      // In every case: the end of the scope is what stops the agent's process.
      scope.cancel()
    }
  }

  /** Cancels the requests for permission that wait: all of them, or with [owners] only the requests of those turns. */
  private fun dismissPendingPermissions(owners: Set<SendChannel<AgentEvent>>? = null) {
    for ((id, pending) in ArrayList(pendingPermissions.entries)) {
      if (owners == null || pending.owner in owners) pendingPermissions.remove(id)?.answer?.complete(null)
    }
  }

  /**
   * The mode an update of the agent's says the session is in now, when that is news: a mode update, or a change of
   * the config option that holds the mode. Null for any other update and for a mode that is already known.
   */
  @OptIn(UnstableApi::class)
  internal fun modeAnnounced(update: SessionUpdate): AgentEvent.ModeChanged? {
    val modeId = when (update) {
      is SessionUpdate.CurrentModeUpdate -> update.currentModeId.value
      is SessionUpdate.ConfigOptionUpdate -> update.configOptions.filterIsInstance<SessionConfigOption.Select>().firstOrNull { isModeOption(it) }?.currentValue?.value
      else -> null
    } ?: return null
    return synchronized(modeRecord) {
      modeAnnouncementCount++
      saidMode.value = modeId
      if (knownMode == modeId) null else AgentEvent.ModeChanged(modeId).also { knownMode = modeId }
    }
  }

  /**
   * An update that came while no turn was collecting. The command list and the mode of the agent are kept. Work of
   * the agent goes to its own turn.
   */
  internal suspend fun notified(notification: SessionUpdate) {
    modeAnnounced(notification)?.let { announced.trySend(it) }
    ownTurnUpdate(notification)
    if (notification !is SessionUpdate.AvailableCommandsUpdate) return
    // One at a time with the start of a turn, so a list is passed on once and never after a newer one.
    commandsOrder.withLock {
      commandsOutsideTurn.set(commands(notification))
      val sink = turn ?: return
      val waiting = commandsOutsideTurn.getAndSet(null) ?: return
      if (!sink.trySend(waiting).isSuccess) commandsOutsideTurn.compareAndSet(null, waiting)
    }
  }

  /**
   * A question from the agent. Suspends until the user answers or dismisses it, or the turn ends. Only the user
   * answers: every other way out is a cancel. A question that is a web page to open is declined with a notice.
   */
  @OptIn(UnstableApi::class)
  internal suspend fun elicit(request: CreateElicitationRequest): CreateElicitationResponse {
    val sink = sink(opens = true) ?: return CreateElicitationResponse(ElicitationAction.Cancel)
    return try {
      elicitIn(sink, request)
    }
    finally {
      requestOver(sink)
    }
  }

  /** [elicit], with the question shown in the turn of [sink]. */
  @OptIn(UnstableApi::class)
  private suspend fun elicitIn(sink: SendChannel<AgentEvent>, request: CreateElicitationRequest): CreateElicitationResponse {
    val form = request.mode as? ElicitationMode.Form
    if (form == null) {
      // With nobody to read the notice, the agent is told that nobody answered.
      return CreateElicitationResponse(if (sent(sink, AgentEvent.Notice(URL_DECLINED))) ElicitationAction.Decline else ElicitationAction.Cancel)
    }
    val fields = questionFields(form.requestedSchema)
    val requestId = UUID.randomUUID().toString()
    val pending = Pending<Map<String, List<String>>>(sink)
    pendingQuestions[requestId] = pending
    if (turnCancelled) {
      pendingQuestions.remove(requestId)
      return CreateElicitationResponse(ElicitationAction.Cancel)
    }
    try {
      val shown = sent(sink, AgentEvent.QuestionAsked(
        requestId, (request.scope as? ElicitationScope.Session)?.toolCallId?.value, request.message, fields, autoAnswerSeconds(request._meta),
      ))
      // Nobody can see the question: its turn ended. The agent is told that nobody answered.
      if (!shown) {
        pendingQuestions.remove(requestId)
        return CreateElicitationResponse(ElicitationAction.Cancel)
      }
      val given = pending.take()
      return CreateElicitationResponse(
        if (given == null) ElicitationAction.Cancel else ElicitationAction.Accept(questionAnswer(fields, given, form.requestedSchema))
      )
    }
    finally {
      pending.abandon()
      // Still pending here means the agent took the question back (Codex does after its time limit).
      if (pendingQuestions.remove(requestId) != null) sink.trySend(AgentEvent.QuestionWithdrawn(requestId))
    }
  }

  /** Every open question is cancelled at the agent. Nothing is ever answered here on the user's behalf. */
  private fun cancelPendingQuestions(owners: Set<SendChannel<AgentEvent>>? = null) {
    for ((id, pending) in ArrayList(pendingQuestions.entries)) {
      if (owners == null || pending.owner in owners) pendingQuestions.remove(id)?.answer?.complete(null)
    }
  }

  /** [toolCommand], for Codex without the shell that it runs each command in ([withoutShell]). */
  private fun commandOf(rawInput: JsonElement?): String? = toolCommand(rawInput)?.let { if (isCodex) withoutShell(it) else it }

  private fun map(update: SessionUpdate): List<AgentEvent> = when (update) {
    is SessionUpdate.AgentMessageChunk -> text(update.content)?.let { listOf(AgentEvent.MessageChunk(it)) } ?: emptyList()
    is SessionUpdate.UsageUpdate -> {
      val limits = j3.usage.limitsFromMeta(limitsMeta(update._meta))
      // The usage first, as before. Then the report of a background subagent, when the update has the mark of it.
      listOfNotNull(
        AgentEvent.Usage(j3.usage.ThreadUsage(
          update.used, update.size, update.cost?.amount, update.cost?.currency, limits,
          limitsAt = if (limits.isEmpty()) null else System.currentTimeMillis() / 1000,
        )),
        handBackOf(update._meta)?.let { AgentEvent.BackgroundReported(it) },
      )
    }
    is SessionUpdate.AgentThoughtChunk -> text(update.content)?.let { listOf(AgentEvent.ThoughtChunk(it)) } ?: emptyList()
    is SessionUpdate.PlanUpdate -> listOf(AgentEvent.PlanUpdated(update.entries.map { PlanEntry(it.content, it.status == PlanEntryStatus.COMPLETED) }))
    is SessionUpdate.ToolCall -> {
      val id = update.toolCallId.value
      val started = AgentEvent.ToolCallStarted(
        id, update.title, update.kind?.name?.lowercase() ?: "other", paths(update.locations, update.content),
        toolName = claudeMeta(update._meta, "toolName"), parent = claudeMeta(update._meta, "parentToolUseId"),
        subject = toolSubject(update.rawInput), command = commandOf(update.rawInput),
        description = toolDescription(update.rawInput), report = handbackReport(claudeMeta(update._meta, "toolName"), update.rawInput),
        stopsTask = stopInputId(update.rawInput), stopsField = stopInput(update.rawInput)?.first,
      )
      val code = exitCode(update.rawOutput)
      val asked = backgroundAsked(update.rawInput, update._meta)
      val background = backgroundStart(update.rawOutput, output(update.content)) ?: subagentStart(update._meta, output(update.content))
      val hasDetail = update.content.isNotEmpty() || (update.status != null && update.status != ToolCallStatus.PENDING) || code != null ||
                      asked || background != null
      // The update that the start carries says the tool and the parent of its start: a reader of updates alone finds them.
      if (hasDetail) listOf(started, AgentEvent.ToolCallUpdated(id, status(update.status), null, output(update.content), diff(update.content), exitCode = code,
                                                                toolName = started.toolName, parent = started.parent,
                                                                backgroundAsked = asked, background = background, stopsTask = started.stopsTask, stopsField = started.stopsField))
      else listOf(started)
    }
    is SessionUpdate.ToolCallUpdate -> listOf(
      AgentEvent.ToolCallUpdated(update.toolCallId.value, status(update.status), update.title, output(update.content), diff(update.content),
                                 paths(update.locations, update.content), kind = update.kind?.name?.lowercase(),
                                 toolName = claudeMeta(update._meta, "toolName"), parent = claudeMeta(update._meta, "parentToolUseId"),
                                 exitCode = exitCode(update.rawOutput), subject = toolSubject(update.rawInput), command = commandOf(update.rawInput),
                                 description = toolDescription(update.rawInput), report = handbackReport(claudeMeta(update._meta, "toolName"), update.rawInput),
                                 backgroundAsked = backgroundAsked(update.rawInput, update._meta),
                                 background = backgroundStart(update.rawOutput, output(update.content)) ?: subagentStart(update._meta, output(update.content)),
                                 stopsTask = stopInputId(update.rawInput), stopsField = stopInput(update.rawInput)?.first)
    )
    is SessionUpdate.AvailableCommandsUpdate -> listOf(commands(update))
    // In either form the agent reports it: as a mode update, or as a change of its mode option.
    is SessionUpdate.CurrentModeUpdate, is SessionUpdate.ConfigOptionUpdate -> listOfNotNull(modeAnnounced(update))
    else -> emptyList()
  }

  private fun commands(update: SessionUpdate.AvailableCommandsUpdate) = AgentEvent.CommandsAvailable(
    update.availableCommands.map { AgentCommand(it.name, it.description, (it.input as? AvailableCommandInput.Unstructured)?.hint) }
  )

  private companion object {
    const val STEERING = "_session/steering"
    val PROMPT_METHOD: MethodName = com.agentclientprotocol.model.AcpMethod.AgentMethods.V1.SessionPrompt.methodName
    const val ANNOUNCE_WAIT_MS = 2_000L

    /** How many tool calls that started a background subagent the connection keeps. */
    const val BACKGROUND_CALLS_MAX = 200

    /** How many steps of background subagents the connection keeps for a collector that is slow or not there. */
    const val BACKGROUND_STEPS_MAX = 10_000
    const val MODE_CONFIRM_MS = 3_000L
    const val URL_DECLINED = "The agent asked to open a web page for an answer. j3 does not do that, so the request was declined."
    val LOG: java.util.logging.Logger = java.util.logging.Logger.getLogger("j3.agents.acp")
  }

  private fun text(block: ContentBlock): String? = (block as? ContentBlock.Text)?.text

  private fun status(status: ToolCallStatus?): ToolStatus? = when (status) {
    null -> null
    ToolCallStatus.PENDING -> ToolStatus.PENDING
    ToolCallStatus.IN_PROGRESS -> ToolStatus.RUNNING
    ToolCallStatus.COMPLETED -> ToolStatus.DONE
    ToolCallStatus.FAILED -> ToolStatus.FAILED
  }

  private fun output(content: List<ToolCallContent>?): String? {
    val texts = content.orEmpty().filterIsInstance<ToolCallContent.Content>().mapNotNull { text(it.content) }
    return if (texts.isEmpty()) null else texts.joinToString("\n")
  }

  /** Every file a tool call names: its declared locations and the files of its diffs. */
  private fun paths(locations: List<ToolCallLocation>?, content: List<ToolCallContent>?): List<String> =
    (locations.orEmpty().map { it.path } + content.orEmpty().filterIsInstance<ToolCallContent.Diff>().map { it.path }).distinct()

  private fun diff(content: List<ToolCallContent>?): FileDiff? =
    content.orEmpty().filterIsInstance<ToolCallContent.Diff>().firstOrNull()?.let { FileDiff(it.path, it.oldText, it.newText) }

  /**
   * A permission request from the agent. Suspends until it is answered or dismissed, or the turn ends. A request
   * whose handler is cut off can no longer be answered.
   */
  internal suspend fun askPermission(
    toolCall: SessionUpdate.ToolCallUpdate, permissions: List<PermissionOption>, meta: JsonElement? = null,
  ): RequestPermissionResponse {
    val sink = sink(opens = true) ?: return RequestPermissionResponse(RequestPermissionOutcome.Cancelled)
    return try {
      askPermissionIn(sink, toolCall, permissions, meta)
    }
    finally {
      requestOver(sink)
    }
  }

  /** [askPermission], with the request shown in the turn of [sink]. */
  private suspend fun askPermissionIn(
    sink: SendChannel<AgentEvent>, toolCall: SessionUpdate.ToolCallUpdate, permissions: List<PermissionOption>, meta: JsonElement?,
  ): RequestPermissionResponse {
    // A permission request is a separate message from the updates of the turn, and can overtake the tool call it is
    // about. Hold it until that tool call has been shown, so the chat never asks about something not yet on screen.
    // The wait is bounded: an agent may ask about a tool call it never announced.
    val toolCallId = toolCall.toolCallId.value
    // A step of a background subagent that came with no prompt was shown by another way. It is never announced here.
    val said = claudeMeta(toolCall._meta, "parentToolUseId") ?: claudeMeta(meta, "parentToolUseId")
    // The place on the wire of the update that names the parent. It is taken in one step with the look for the
    // subagent: an end of that subagent stands wholly before the two, or after them.
    var place = 0L
    var launcher = synchronized(turnLock) {
      place = ++lastWire
      backgroundStepCalls[toolCallId]?.takeIf { it in backgroundCalls }
    }
    if (launcher == null) {
      withTimeoutOrNull(ANNOUNCE_WAIT_MS) { announcedToolCalls.first { toolCallId in it } }
      // The step can come in the wait, by its own way. Or the request itself names the subagent that runs.
      launcher = synchronized(turnLock) {
        place = ++lastWire
        launcherOf(toolCallId, said)
      }
    }
    if (toolCall.kind == ToolKind.SWITCH_MODE || toolCallId in planReviews) {
      // A plan review carries the plan in the request. It is shown as the text of the tool call, which is made
      // here when the agent never announced it (Codex does not).
      if (toolCallId !in announcedToolCalls.value) {
        sent(sink, AgentEvent.ToolCallStarted(toolCallId, toolCall.title ?: "Plan", "switch_mode"))
        announcedToolCalls.update { it + toolCallId }
      }
      (output(toolCall.content) ?: planText(toolCall.rawInput))?.let { sent(sink, AgentEvent.ToolCallUpdated(toolCallId, null, null, it, null)) }
    }
    // A subagent's request says whose it is. That goes on the tool call, which is where the chat looks for it. A call
    // nobody announced gets no row from this: its request stands alone, as before.
    // For a step of a background subagent the update goes in each case: the step went another way, and its reader
    // can be behind. The update says whose step the call is, so the request is put at the row of that step.
    val parent = said ?: launcher
    val toolName = claudeMeta(toolCall._meta, "toolName") ?: claudeMeta(meta, "toolName")
    if ((parent != null || toolName != null) && (launcher != null || toolCallId in announcedToolCalls.value)) {
      // The reader tells by the place of which run of a subagent the step is.
      sent(sink, AgentEvent.ToolCallUpdated(toolCallId, null, null, null, null, toolName = toolName, parent = parent).also { it.wire = place })
    }
    val requestId = UUID.randomUUID().toString()
    val pending = Pending<String>(sink)
    pendingPermissions[requestId] = pending
    // Held back for its tool call, the request can come after the turn was cancelled: then it is not shown.
    if (turnCancelled) {
      pendingPermissions.remove(requestId)
      return RequestPermissionResponse(RequestPermissionOutcome.Cancelled)
    }
    val choices = permissions.map {
      PermissionChoice(
        id = it.optionId.value,
        label = it.name,
        allows = it.kind == PermissionOptionKind.ALLOW_ONCE || it.kind == PermissionOptionKind.ALLOW_ALWAYS,
        once = it.kind == PermissionOptionKind.ALLOW_ONCE || it.kind == PermissionOptionKind.REJECT_ONCE,
      )
    }
    try {
      val shown = sent(sink, AgentEvent.PermissionAsked(
        requestId, toolCallId, toolCall.title ?: j3.agents.PERMISSION_UNTITLED, choices,
        toolKind = toolCall.kind?.name?.lowercase(),
        paths = paths(toolCall.locations, toolCall.content),
        command = commandOf(toolCall.rawInput),
      ))
      // Nobody can see the request: its turn ended.
      if (!shown) return RequestPermissionResponse(RequestPermissionOutcome.Cancelled)
      val chosen = pending.take()
      return RequestPermissionResponse(
        if (chosen == null) RequestPermissionOutcome.Cancelled else RequestPermissionOutcome.Selected(PermissionOptionId(chosen))
      )
    }
    finally {
      // Whoever waited is gone, or has its answer: the request is not left behind as one that can be answered.
      pending.abandon()
      pendingPermissions.remove(requestId)
    }
  }

  /** What the newest session says comes through here. One that was asked for before it, and did not come to be, says nothing of the mode any more. */
  @Volatile private var operations: ClientSessionOperations? = null

  /** The way of a session that is opened now. What an earlier one said of its mode is not this one's. */
  internal fun newOperations(): ClientSessionOperations = Operations().also {
    synchronized(modeRecord) {
      operations = it
      modeAnnouncementCount = 0L
      saidMode.value = null
      knownMode = null
    }
  }

  /** What the agent may ask of j3: permission for a tool call, and an answer to a question. j3 advertises nothing else. */
  private inner class Operations : ClientSessionOperations {
    override suspend fun requestPermissions(
      toolCall: SessionUpdate.ToolCallUpdate,
      permissions: List<PermissionOption>,
      _meta: JsonElement?,
    ): RequestPermissionResponse = askPermission(toolCall, permissions, _meta)

    @OptIn(UnstableApi::class)
    override suspend fun createElicitation(request: CreateElicitationRequest): CreateElicitationResponse = elicit(request)

    override suspend fun notify(notification: SessionUpdate, _meta: JsonElement?) {
      val ofMode = notification is SessionUpdate.CurrentModeUpdate || notification is SessionUpdate.ConfigOptionUpdate
      if (!ofMode || operations === this) notified(notification)
    }
  }
}
