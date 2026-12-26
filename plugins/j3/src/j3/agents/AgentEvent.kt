package j3.agents

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.nio.file.Files
import java.nio.file.Path

/** The title of a permission request that has no words of its own: it is about its tool call as that was announced. */
const val PERMISSION_UNTITLED = "Permission needed"

/**
 * What an agent tells j3 during a turn, in j3's own terms. The rest of j3 depends on these types and on
 * [AgentConnection] only, so the protocol library behind them can change without touching threads or UI.
 */
sealed interface AgentEvent {
  data class MessageChunk(val text: String) : AgentEvent
  data class ThoughtChunk(val text: String) : AgentEvent
  data class PlanUpdated(val entries: List<PlanEntry>) : AgentEvent
  /** [paths] are the files the tool call names; empty when it names none. */
  data class ToolCallStarted(
    val id: String, val title: String, val kind: String, val paths: List<String> = emptyList(),
    /** The agent's own name for the tool, and the id of the tool call that launched the subagent making this call. */
    val toolName: String? = null, val parent: String? = null,
    /** What the call names: the sort of subagent it launches, or the skill it loads. Null when it names neither. */
    val subject: String? = null,
    /** The command the call runs, as the agent gives it to its own tool; null when it gives none. The title is only what the agent calls it. */
    val command: String? = null,
    /** What the call is for, in the words of the agent ([j3.agents.acp.toolDescription]). Null when it says none. */
    val description: String? = null,
    /** The answer that a subagent hands back with this call ([j3.agents.acp.handbackReport]). Null when it is no such call. */
    val report: String? = null,
    /** The background task that this call of the agent's stop tool asks to stop ([j3.agents.acp.stopTarget]). Null for every other call. */
    val stopsTask: String? = null,
    /** The field of the input that named [stopsTask] (`task_id` or `shell_id`): it must be the one of the call's tool. */
    val stopsField: String? = null,
  ) : AgentEvent {
    /** The place of the event on the wire of its connection: a later event has a higher number. 0 when it is not known. It is no part of what the event says. */
    var wire: Long = 0
    internal var liveChildren: j3.threads.LiveChildren? = null
  }

  /** A null [status] or [title] means "unchanged". */
  data class ToolCallUpdated(
    val id: String, val status: ToolStatus?, val title: String?, val output: String?, val diff: FileDiff?,
    /** Files named by this update, added to the ones already known. */
    val paths: List<String> = emptyList(),
    /** The kind the agent now gives the tool call; null means "unchanged". */
    val kind: String? = null,
    /** As on [ToolCallStarted]; null means "not said here". */
    val toolName: String? = null, val parent: String? = null,
    /** The exit code of the command, when the agent reports one. */
    val exitCode: Int? = null,
    /** As on [ToolCallStarted]; null means "not said here". */
    val subject: String? = null,
    val command: String? = null,
    /** The agent says here that the call runs in the background. False means "not said here". */
    val backgroundAsked: Boolean = false,
    /** The background task that the output of this update names. Null when the output names none. */
    val background: j3.threads.BackgroundStart? = null,
    /** As on [ToolCallStarted]; null means "not said here". */
    val description: String? = null,
    /** As on [ToolCallStarted]; null means "not said here". */
    val report: String? = null,
    /** As on [ToolCallStarted]; null means "not said here". */
    val stopsTask: String? = null,
    val stopsField: String? = null,
  ) : AgentEvent {
    /** As on [ToolCallStarted]. */
    var wire: Long = 0
    internal var liveChildren: j3.threads.LiveChildren? = null
  }

  /**
   * [toolKind] and [paths] are what the request itself says it is about, which can differ from what the tool call said
   * when it was announced. Null and empty when the request does not say.
   */
  data class PermissionAsked(
    val requestId: String, val toolCallId: String, val title: String, val choices: List<PermissionChoice>,
    val toolKind: String? = null, val paths: List<String> = emptyList(),
    /** The command the request is for, as the agent hands it to its own tool ([j3.agents.acp.toolCommand]); null when the request names none. */
    val command: String? = null,
  ) : AgentEvent

  /**
   * The agent asks the user something and waits. [toolCallId] is the tool call the question belongs to, when the agent
   * says so. After [autoAnswerSeconds] the agent goes on without an answer; null when it waits for as long as it takes.
   */
  data class QuestionAsked(
    val requestId: String, val toolCallId: String?, val message: String, val fields: List<QuestionField>,
    val autoAnswerSeconds: Long? = null,
  ) : AgentEvent

  /** The agent took a question back before it was answered. It can no longer be answered. */
  data class QuestionWithdrawn(val requestId: String) : AgentEvent

  /** A line for the user about something the connection did by itself. The turn goes on. */
  data class Notice(val text: String) : AgentEvent

  /** The agent says it is now in the mode [modeId], one of its own. It does so after a plan was accepted. */
  data class ModeChanged(val modeId: String) : AgentEvent

  /** [reason] is the protocol's stop reason in lower case: `end_turn`, `cancelled`, `max_tokens`, `refusal`. */
  /** The agent's own report of context use, cost and limits. Not part of the transcript. */
  data class Usage(val usage: j3.usage.ThreadUsage) : AgentEvent
  /** Token count spent in the latest turn alone; updates `turnTokens` without touching context size or summary detection. */
  data class TurnTokens(val tokens: Long) : AgentEvent
  /**
   * The agent took the report of the background task [taskId]: the task is over. Not part of the transcript. Only
   * the id is kept of what the agent sent. The report itself is not read.
   */
  data class BackgroundReported(val taskId: String) : AgentEvent
  /**
   * The background work [taskId], a command or a subagent, has ended: any agent can say it. A [state] of
   * [j3.threads.BackgroundState.GONE] says that it runs no more and that nobody knows how it ended. [exitCode] is that of
   * a command, null when not known. Not part of the transcript.
   */
  data class BackgroundEnded(val taskId: String, val state: j3.threads.BackgroundState, val exitCode: Int? = null) : AgentEvent
  /** The commands the agent offers from now on, replacing any list sent before. Not part of the transcript. */
  data class CommandsAvailable(val commands: List<AgentCommand>) : AgentEvent
  data class TurnEnded(
    val reason: String, val codexStarts: List<j3.threads.CodexStart> = emptyList(), val missingTools: List<CodexTool> = emptyList(),
  ) : AgentEvent
  /** The turn failed with [message]; [signIn]: the agent asked for a sign-in, and the line offers one. */
  data class Failed(val message: String, val signIn: Boolean = false) : AgentEvent
}

@Serializable
data class PlanEntry(val text: String, val done: Boolean, val running: Boolean = false, val startedAt: Long? = null)

enum class ToolStatus { PENDING, RUNNING, DONE, FAILED }

/** One occurrence of a call. A fresh call with the same wire id gets a new identity. */
class CodexTool(val id: String)

data class CodexToolResult(val tool: CodexTool, val status: ToolStatus)

/** Work reported after the turn. Command output stays in session memory only. */
data class CodexUpdate(
  val ends: List<j3.threads.CodexEnd>,
  val commandId: String? = null,
  val exitCode: Int? = null,
  val output: String? = null,
  val generation: Long = 0,
  val toolResult: CodexToolResult? = null,
)

/**
 * One edit of a file. A side of [tooLarge] diff is not kept: [before] and [after] are null, and the Changes tab
 * reads the file from git.
 */
@Serializable
data class FileDiff(val path: String, val before: String?, val after: String?, val tooLarge: Boolean = false)

/** [once] is false for an answer that also changes what the agent does from now on ("always allow"). */
@Serializable
data class PermissionChoice(val id: String, val label: String, val allows: Boolean, val once: Boolean = true)

/** One answer the agent offers to a question. [value] is what the agent gets back; [label] is what the user reads. */
@Serializable
data class QuestionOption(val value: String, val label: String, val description: String? = null)

/**
 * One question of the agent's. With [options] the user picks one, or several when [multiple]. With [freeText] the user
 * may also answer in words: under [freeTextId] when the agent has a field of its own for that, else under [id].
 */
@Serializable
data class QuestionField(
  val id: String, val title: String, val description: String? = null,
  val options: List<QuestionOption> = emptyList(), val multiple: Boolean = false,
  val freeText: Boolean = false, val required: Boolean = false, val freeTextId: String? = null,
)

data class ModelChoice(val id: String, val label: String)

/** A command of the agent's own, typed as `/name`. [hint] says what to type after it, when the agent says so. */
data class AgentCommand(val name: String, val description: String, val hint: String? = null)

enum class AttachmentKind {
  @SerialName("image") IMAGE,
  @SerialName("file") FILE,
}

/**
 * A file the user attached to a message. [path] is where it is on disk; its bytes are read when the message is sent.
 * A file that j3 copied into the thread when it was attached has [path] of the copy and [source] of the place the
 * user took it from. [source] is never read: it only tells that the same file is attached again.
 */
@Serializable
data class Attachment(val path: String, val name: String, val kind: AttachmentKind, val mimeType: String? = null, val source: String? = null)

/**
 * What the user sends: text and the files attached to it. [selections] is what was selected in files and goes with
 * the text; the session writes it in front of the text, and a message that goes to an agent has none.
 */
data class Message(
  val text: String, val attachments: List<Attachment> = emptyList(), val selections: List<j3.sessions.SelectionPayload> = emptyList(),
  /** The folder the thread worked in when [selections] were taken; null for not said. They go only to a thread that still works there. */
  val selectionsFolder: String? = null,
  /** The card "Run this yourself" whose result this message carries, and which run of it. The session keeps it with a message that waits; an agent is not told. */
  val runCard: j3.threads.RunRef? = null,
  /** The pieces of other threads that go with the message: the session writes each in front of the text, as quotes under a line that says whose words they are. */
  val quotes: List<j3.sessions.ThreadQuote> = emptyList(),
  /** What of [text] the user typed, without the review comments that go with it. Kept in memory only. Null when nobody said. */
  val typed: String? = null,
  /** Review comments folded into [text], kept so a steered message held for an answer can restore them as chips after a restart. */
  val comments: List<j3.review.ReviewComment> = emptyList(),
  /** What the user typed without the formatted [comments] preamble; null when [comments] is empty. */
  val rawText: String? = null,
)

/** What an agent takes in a message beside text. A link to a file is part of the protocol's base; images are not. */
data class PromptCapabilities(val images: Boolean = false, val files: Boolean = true)

const val MAX_IMAGE_BYTES = 5L * 1024 * 1024
const val MAX_IMAGES = 10

/** `14 KB`, `7.2 MB`: a file's size for a person. */
fun sizeText(bytes: Long): String = when {
  bytes < 1024 -> "$bytes B"
  bytes < 1024 * 1024 -> "${(bytes + 512) / 1024} KB"
  else -> "%.1f MB".format(java.util.Locale.ROOT, bytes / (1024.0 * 1024.0))
}

/**
 * Why [attachment] cannot be sent as it is on disk now, as a sentence for the user; null when it can. Reads the
 * file's attributes: not for the UI thread.
 */
fun attachmentProblem(attachment: Attachment): String? {
  val file = try { Path.of(attachment.path) } catch (_: Exception) { return "${attachment.name} has a path that cannot be read." }
  return try {
    // Asked once: a file can change between two questions about it.
    val size = if (attachment.kind == AttachmentKind.IMAGE && Files.isRegularFile(file)) Files.size(file) else 0
    when {
      !Files.exists(file) -> "${attachment.name} is no longer there."
      !Files.isRegularFile(file) -> "${attachment.name} is not a file any more."
      !Files.isReadable(file) -> "${attachment.name} cannot be read."
      size > MAX_IMAGE_BYTES -> "${attachment.name} is now ${sizeText(size)}; an image can be at most 5 MB."
      else -> null
    }
  }
  catch (_: Exception) {
    "${attachment.name} cannot be read."
  }
}

/** Why [attachments] are too many for one message, whatever is on disk; null when they are not. */
fun countProblem(attachments: List<Attachment>): String? {
  val images = attachments.count { it.kind == AttachmentKind.IMAGE }
  return if (images > MAX_IMAGES) "A message can carry at most $MAX_IMAGES images; this one has $images." else null
}

/** Why a message with [attachments] cannot go out as they are now; the first problem found, or null. Not for the UI thread. */
fun attachmentsProblem(attachments: List<Attachment>): String? = countProblem(attachments) ?: attachments.firstNotNullOfOrNull(::attachmentProblem)

/** What came of handing a message to the agent in the middle of its turn. */
enum class SteerOutcome {
  /** The agent took the message into the turn it is in. */
  INJECTED,
  /** The agent has no turn running: nothing was taken, and the message is to be sent the ordinary way. */
  NO_RUNNING_TURN,
  /** The agent cannot be steered, or the message could not be made ready: nothing went to the agent. */
  UNSUPPORTED,
  /** The message went to the agent and no usable answer came back. The agent has the message, or does not. */
  UNKNOWN,
}

/** [efforts] are the reasoning-effort levels the agent offers, in its own words; empty when it offers none. */
data class SessionInfo(
  val sessionId: String,
  val models: List<ModelChoice>,
  val currentModelId: String?,
  val efforts: List<ModelChoice> = emptyList(),
  val currentEffortId: String? = null,
  /** True when this is an earlier session picked up again, so the agent still has the conversation. */
  val resumed: Boolean = false,
  /** What the agent takes in a message beside text. */
  val prompt: PromptCapabilities = PromptCapabilities(),
  /** The agent says it takes a message in the middle of a turn. */
  val canSteer: Boolean = false,
  /** The ids of the modes the agent offers, in its own words; empty when it offers none. */
  val modeIds: List<String> = emptyList(),
  /** The mode the session is in, by its id; null when the agent offers no modes. */
  val currentModeId: String? = null,
  /** The agent's own name for each mode it offers, by the mode's id. */
  val modeNames: Map<String, String> = emptyMap(),
  /** The version of the installed program that this start runs; null when it is not known. */
  val programVersion: String? = null,
  /** The agent says that it can take up an earlier session. */
  val canResume: Boolean = false,
)

/**
 * How the stop of an agent's processes ended. [notEnded] are the processes that still ran when the stop gave up.
 * [unsure]: the stop could not tell whether a process of the agent is left.
 */
class AgentEnd(val notEnded: List<ProcessHandle> = emptyList(), val unsure: Boolean = false) {
  /** No process of the agent runs now, as far as the stop could tell. */
  val allEnded: Boolean get() = !unsure && notEnded.none { it.isAlive }
}

/**
 * A stdio tool server for an agent's session: the argv [command] and what is put in its environment, [env]. The
 * environment can hold a secret: it is never logged, and [toString] leaves it out.
 */
class AgentTools(
  val command: List<String>, val env: Map<String, String> = emptyMap(),
  /**
   * Fresh tools for the new session that follows a resume that failed: a new secret, the one of the failed resume
   * refused from then on (the agent may have started its tool server with it). Null: there is nothing to renew.
   */
  val renew: (() -> AgentTools?)? = null,
  /** The session ended: these tools' socket closes. A later session's tools stay open. */
  val release: () -> Unit = {},
  /** The secrets these tools hold now, renewed ones too: never to be shown or logged. */
  val secrets: () -> List<String> = { env.values.toList() },
) {
  override fun toString(): String = "AgentTools($command, env ${env.keys})"
}

/**
 * What the agent said of its models and its effort levels after its session started: a config update. A null list
 * was not named in the update. The current ids are what the agent runs at that moment.
 */
data class ModelsListed(val models: List<ModelChoice>?, val currentModelId: String?, val efforts: List<ModelChoice>?, val currentEffortId: String?) {
  /** Whether the user's pick of a model or an effort went to the agent after this. The answer to that pick brings the newer state. */
  var outdated: () -> Boolean = { false }
}

/** What `session/options` gave: the lists, or why nothing was learned (for the log only). */
sealed interface SessionOptions {
  /** The agent's models and effort levels, in its own words. [current] is the id of the model the agent would take. */
  data class Listed(val models: List<ModelChoice>, val efforts: List<ModelChoice>, val current: String?) : SessionOptions

  /** Nothing was learned. This is not "no models". [why] is one of the `OPTIONS_` words, for the log only. */
  data class NotLearned(val why: String) : SessionOptions
}

/** The agent answered `-32601`, or the connection has no `session/options` call. */
const val OPTIONS_UNSUPPORTED: String = "unsupported"

/** The answer has no model option, or a model option with no choices. */
const val OPTIONS_NO_MODELS: String = "no model options"

/** The call failed in a different way. */
const val OPTIONS_ERROR: String = "error"

/**
 * A turn that the agent starts by itself, with no prompt. The connection opens it at the first content update or
 * request that comes while no prompt is open.
 */
interface OwnTurn {
  /** The time at which the turn opened, in epoch milliseconds. */
  val startedAt: Long

  /**
   * The events of the turn, in the order of the wire. One collector. The flow completes after
   * [AgentEvent.TurnEnded] or [AgentEvent.Failed]. It completes with neither when the connection ended.
   */
  val events: Flow<AgentEvent>

  /**
   * Null while the turn is open. Then one of `mark`, `record`, `quiet`, `stop`, `prompt`, `closed`, `reader`, `exit`.
   * `reader` is the end that the session gives a turn that it cannot read to its end.
   * `exit` is the end of a turn that was open when the process of the agent ended.
   */
  val endedBy: String?

  /**
   * Whether a prompt of the connection started after this turn opened. Such a turn stands before that prompt on
   * the wire, and it has its end. False for a connection that does not know.
   */
  val beforePrompt: Boolean get() = false

  /** Ends this turn only, with [reason] as [endedBy]. It does nothing for a turn that ended. */
  fun end(reason: String = "record")
}

/**
 * Asked by a connection right before a message goes to the agent: whether it may still go. After a yes the message
 * counts as sent, whatever becomes of it. After a no the connection sends nothing. A connection asks once for a message.
 */
fun interface Dispatch {
  suspend fun claim(): Boolean

  companion object {
    /** For a message that nobody takes back. */
    val ALWAYS: Dispatch = Dispatch { true }
  }
}

/** What an agent proposes as the user's next message: the [texts] as they came. [current] is false once another message went to the agent. */
class Proposal(val texts: List<String>, val current: () -> Boolean = { true })

/** One live conversation with one agent. Not thread-safe across turns: one [prompt] at a time. */
interface AgentConnection {
  /** Call before start for a Codex session. The connection sends the same greeting in either case. */
  fun enableCodexBackground() {}

  /**
   * Call before start: the agent may propose the user's next message after a reply. Only for a thread that the user writes in,
   * as an agent can make a paid request of its own for each reply.
   */
  fun askForSuggestions(
    /** Looked at again as the greeting goes: the user can say no while the agent starts. */
    wanted: () -> Boolean = { true },
  ) {}

  /**
   * Call before start: [then] is called once when the agent shows that it takes no messages into a running turn after all (#120).
   * From then on they wait for the end of the turn, until the agent starts anew.
   */
  fun steeringEnded(then: () -> Unit) {}

  /**
   * Call before start: the start takes up the session it is given and makes no other (#30). When the agent does not
   * open it, the start fails with [SessionNotResumed], and nothing was begun.
   */
  fun resumeOnly() {}

  /** Whether the agent was asked: it goes on until its process ends. */
  val asksSuggestions: Boolean get() = false

  /** What the agent proposes for its last reply, each list in place of the one before. The texts are as they came. One collector at a time. */
  val suggestionUpdates: Flow<Proposal> get() = kotlinx.coroutines.flow.emptyFlow()

  /** Collect after start. The stream belongs to this connection alone. */
  val codexUpdates: Flow<CodexUpdate> get() = kotlinx.coroutines.flow.emptyFlow()

  /** The session has installed all the starts from the last turn with new background work. */
  fun codexStartsInstalled() {}

  /** Wait for queued Codex updates, including the one being delivered. The caller bounds the wait on exit. */
  suspend fun awaitCodexUpdates() {}

  /**
   * The end of the agent's processes. It completes after [close], when the processes are gone or the stop gave up.
   * Null for a connection that has no process to end.
   */
  val ended: java.util.concurrent.CompletableFuture<AgentEnd>? get() = null

  /**
   * The exit of the agent's process, however it ends: it completes with the exit code. Null for a connection that
   * has no process, and for one that does not tell.
   */
  val exited: kotlinx.coroutines.Deferred<Int>? get() = null

  /** The agent's own process with its start, once it was started; null for an agent with no process j3 started (Replay, fakes). */
  val agentProcess: j3.sessions.AgentProcess? get() = null

  /** The version of the installed program, once a start found it: also of a start that failed. Null when it is not known. */
  val programVersion: String? get() = null

  /**
   * Starts the agent's session. With a [resumeSessionId] the agent is asked to pick that earlier session up again;
   * if it cannot, a new session is started instead and [SessionInfo.resumed] is false.
   *
   * [onStatus] may be called with a short line for the user when starting takes a while for a reason worth telling,
   * such as a first-time download.
   */
  suspend fun start(cwd: Path, resumeSessionId: String? = null, onStatus: (String) -> Unit = {}): SessionInfo

  /**
   * [start], and the session gets [tools]: a stdio tool server (j3's messaging tools, plan phase 11 section 7c),
   * or null for none. A connection that cannot hand a tool server over starts without it.
   */
  suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit, tools: j3.agents.AgentTools?): SessionInfo = start(cwd, resumeSessionId, onStatus)

  /**
   * Greets the agent and asks it for its session options in [cwd], with [meta] as the request's `_meta`. It opens
   * no session. Use it for a model check only, never for a thread. A connection that has no such call does not learn.
   */
  suspend fun sessionOptions(cwd: Path, meta: JsonObject?): SessionOptions = SessionOptions.NotLearned(OPTIONS_UNSUPPORTED)

  /**
   * [start] for a model check: a new session with no tools, and [meta] as the `_meta` of `session/new`. Never use it
   * for a thread. A connection that cannot send the meta starts as [start] does.
   */
  suspend fun startForCheck(cwd: Path, meta: JsonObject?): SessionInfo = start(cwd)

  /** The flow completes after [AgentEvent.TurnEnded] or [AgentEvent.Failed]. It never throws for agent or transport errors. */
  fun prompt(text: String): Flow<AgentEvent>

  /** [prompt] with attachments. An implementation that does not override it sends the text alone. */
  fun prompt(message: Message): Flow<AgentEvent> = prompt(message.text)

  /**
   * [prompt], when [dispatch] says yes right before the message goes. After a no the flow completes with no event. A
   * connection that does work before it sends overrides this, and asks after that work.
   */
  fun prompt(message: Message, dispatch: Dispatch): Flow<AgentEvent> = kotlinx.coroutines.flow.flow {
    if (dispatch.claim()) prompt(message).collect { emit(it) }
  }

  /**
   * Gets [message] ready to be sent: reads what its attachments need read. Returns why it cannot be sent as it is, as
   * a sentence for the user, or null. A [prompt] with the same message straight after sends exactly what was read here.
   */
  suspend fun check(message: Message): String? = null

  /**
   * Hands [message] to the agent for the turn it is in, without stopping that turn and without starting one.
   * [SteerOutcome.NO_RUNNING_TURN] and [SteerOutcome.UNSUPPORTED] mean the agent does not have the message.
   * [SteerOutcome.UNKNOWN] means it may have it: the message must not be sent again.
   */
  suspend fun steer(message: Message): SteerOutcome = SteerOutcome.UNSUPPORTED

  /** [steer], when [dispatch] says yes right before the message goes. After a no it is [SteerOutcome.NO_RUNNING_TURN]. */
  suspend fun steer(message: Message, dispatch: Dispatch): SteerOutcome = if (dispatch.claim()) steer(message) else SteerOutcome.NO_RUNNING_TURN

  /** Whether the agent announced `sessionCapabilities.title` and accepts `session/set_title` (#99). */
  val canSetTitle: Boolean get() = false

  /** Sends [title] for the active session via `session/set_title`. Returns true when accepted; never throws into a turn. */
  suspend fun setTitle(title: String): Boolean = false

  /** Answers a [AgentEvent.PermissionAsked]. A null [choiceId] means the user dismissed it. */
  suspend fun answerPermission(requestId: String, choiceId: String?)

  /**
   * Answers a [AgentEvent.QuestionAsked]. [answers] holds the picked option values by field id, and the user's own
   * words by [QuestionField.freeTextId]. Null cancels the question: the agent is told that nobody answered.
   */
  suspend fun answerQuestion(requestId: String, answers: Map<String, List<String>>?) {}

  /**
   * [answerPermission], saying whether the agent's request was still waiting for an answer. False: the request was
   * gone (taken back, its turn over, the connection closed) and the agent did not get this one.
   */
  suspend fun deliverPermission(requestId: String, choiceId: String?): Boolean {
    answerPermission(requestId, choiceId)
    return true
  }

  /** [answerQuestion], saying whether the agent's question was still waiting for an answer. */
  suspend fun deliverQuestion(requestId: String, answers: Map<String, List<String>>?): Boolean {
    answerQuestion(requestId, answers)
    return true
  }

  suspend fun selectModel(modelId: String)

  suspend fun selectEffort(effortId: String)

  /** Switches the agent to one of its own modes. False when the agent has no such mode or refused the switch. */
  suspend fun selectMode(modeId: String): Boolean

  /**
   * Whether the agent itself says that it is in its mode [modeId]: by what it said last, or within a few seconds. That it took a request for
   * the mode is not enough. False for a connection that cannot tell.
   */
  suspend fun confirmsMode(modeId: String): Boolean = false

  /** As [confirmsMode], by what the agent said last, without waiting: for the very step in which a message goes. */
  fun isInMode(modeId: String): Boolean = false

  /**
   * The modes the agent says it went into while no turn was running. What it says during a turn comes through
   * [prompt]. One collector at a time.
   */
  val modeAnnouncements: Flow<AgentEvent.ModeChanged> get() = kotlinx.coroutines.flow.emptyFlow()

  /**
   * The models and the effort levels of the agent after its start, with the ones it runs: each time a config update
   * changes them, and after each pick that the agent answered. In a turn and between turns. One collector at a time.
   */
  val modelAnnouncements: Flow<ModelsListed> get() = kotlinx.coroutines.flow.emptyFlow()

  /**
   * One value each time an own turn opens: a turn that the agent starts with no prompt. The turn is then ready for
   * [takeOwnTurn]. One collector at a time.
   */
  val ownTurnSignals: Flow<Unit> get() = kotlinx.coroutines.flow.emptyFlow()

  /**
   * The oldest own turn that no caller took, or null when there is none. One caller gets each turn. This function
   * does not suspend, and it takes no lock of a caller.
   * After [close] it still gives the turns that no caller took before: each has its end then.
   */
  fun takeOwnTurn(): OwnTurn? = null

  /**
   * The steps of the running background subagents that came with no prompt open, in the order of the wire: the tool
   * calls whose parent is the call that started such a subagent. A step opens no own turn. The report of a
   * background task that came with no prompt and no own turn open is given here too
   * ([AgentEvent.BackgroundReported]). One collector at a time. It completes after [close].
   */
  val backgroundSteps: Flow<AgentEvent> get() = kotlinx.coroutines.flow.emptyFlow()

  /**
   * The background subagent that the tool call [callId] started has its end. A later step of it is work as each
   * other. [last] gets the place on the wire ([AgentEvent.ToolCallStarted.wire]) of the last event before that, and
   * it gets it before the connection takes one more event: a step that starts after it is of a subagent that was
   * started again. [last] is short and takes no lock. A connection with no such places does not call it.
   */
  fun backgroundAgentEnded(callId: String, last: (Long) -> Unit = {}) {}

  suspend fun cancel()

  /**
   * [close], when the agent is quiet: no prompt and no own turn is open or waits, no background call is open, and nothing
   * that it wrote is unread. The look and the close are one step. False: nothing was changed, and the agent takes the
   * next prompt. It takes no lock of a caller and calls nothing of one. A connection that cannot tell says false.
   */
  fun closeIfIdle(): Boolean = false

  fun close()
}

/** What a thread says when its agent answered "Authentication required" (`-32000`): it offers the sign-in in a terminal. */
const val SIGN_IN_NEEDED: String = "The agent asks you to sign in first. Sign in, then send the message again."

/** Whether [e], or what caused it, is the agent's "Authentication required" (`-32000`). The words are not read: they are the agent's own. */
fun needsSignIn(e: Throwable): Boolean {
  var at: Throwable? = e
  var depth = 0
  while (at != null && depth++ < 16) {
    if (at is com.agentclientprotocol.protocol.JsonRpcException && at.code == AUTH_REQUIRED_CODE) return true
    at = at.cause
  }
  return false
}

/** Why an agent did not start, in the words of j3: it holds nothing that the agent or its adapter said. */
open class AgentStartProblem(message: String) : IllegalStateException(message)

/** The agent did not take up the earlier session of the thread, and j3 began no new one. */
open class SessionNotResumed(message: String) : AgentStartProblem(message)

/** Another program has the session open: the agent's own one, or another app. */
class SessionInUse(message: String) : SessionNotResumed(message)

/** The agent of a thread is not among the agents that j3 knows: there is none to start. */
class AgentNotSetUp(message: String) : AgentStartProblem(message)

/** An agent did not start in the time that it had, [within]. */
class StartTooLong(message: String, val within: String) : AgentStartProblem(message)

/** The protocol's code for "Authentication required". */
const val AUTH_REQUIRED_CODE: Int = -32000
