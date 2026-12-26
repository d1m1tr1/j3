package j3.threads

import j3.agents.Attachment
import j3.agents.FileDiff
import j3.agents.PermissionChoice
import j3.agents.PlanEntry
import j3.agents.QuestionField
import j3.agents.ToolStatus
import j3.permissions.PermissionMode
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Structured fields from background output. The transcript excludes the raw tail. */
@Serializable
data class RunEvidence(val counts: Map<String, Int>, val failures: List<String>, val outcome: String)

enum class ThreadState {
  /** Nothing is running. */
  IDLE,

  /** A turn is running. */
  WORKING,

  /** A turn is running but blocked on the user, for example on a permission request. */
  WAITING,

  /** The user marked the thread as finished. */
  SETTLED,
}

/** How a thread's last turn ended. */
enum class TurnOutcome {
  DONE, FAILED, STOPPED,

  /** The turn did not finish because the agent reported, during it, that an account limit is reached. */
  LIMITED,
}

/** The thread that started another with `start_thread`, and its title when that happened. */
@Serializable
data class StartedBy(val threadId: String, val title: String)

/** The agent that the user picked to review a thread: which program it is, and its [name], for the time when it is gone from Settings. */
@Serializable
data class ReviewerPick(val agent: AgentIdentity, val name: String)

@Serializable
data class TurnArtifactFile(
  val path: String,
  val kind: String,
  val changedDuringTurn: Boolean = false,
  val subagent: Boolean = false,
)

@Serializable
data class TurnArtifactRecord(
  val turn: Int,
  val files: List<TurnArtifactFile> = emptyList(),
  val overflowCount: Int? = null,
  val turnKey: String? = null,
)

/** One conversation with one agent about one project folder. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class J3Thread(
  val id: String,
  val title: String,
  val projectPath: String,
  val agentId: String,
  val modelId: String?,
  /** IDLE when the file says a state that this version does not know. It is always written, also when it is IDLE. */
  @EncodeDefault val state: ThreadState = ThreadState.IDLE,
  /** The agent's own id for this conversation, once it has started. */
  val sessionId: String?,
  val createdAt: Long,
  val updatedAt: Long,
  val permissionMode: PermissionMode = PermissionMode.SUPERVISED,
  /** The agent's reasoning-effort level picked for this thread, in the agent's own ids. */
  val effortId: String? = null,
  /**
   * [modelId] is a model of this thread alone: the user typed its id, or set it in the agent, and the agent does not
   * list it for a new session. It is sent to the agent at the start, and it is not offered for new threads.
   */
  val modelUnlisted: Boolean = false,
  /** The user asked for this thread to work in its own git worktree. It is made with the first message. */
  val wantsWorktree: Boolean = false,
  val worktreePath: String? = null,
  /** The branch made for the worktree. */
  val branch: String? = null,
  /** The commit the thread started from: what "changes since the thread started" are measured against. */
  val baseCommit: String? = null,
  /** What the agent last reported about context, cost and limits. */
  val usage: j3.usage.ThreadUsage? = null,
  /** When the user last had this thread in front of them. */
  val readAt: Long = 0,
  /** When the running turn started; null when none is running. */
  val turnStartedAt: Long? = null,
  /** How long the last completed or stopped turn lasted in milliseconds; null when unknown or in an older file. */
  val turnDurationMs: Long? = null,
  /** When the last turn ended and how. [problem] is the first line of what went wrong, for a failed one. */
  val finishedAt: Long? = null,
  val outcome: TurnOutcome? = null,
  val problem: String? = null,
  /** The first line of the agent's last answer in a turn that ended done, for the thread's row. Null for none, and in an old file. */
  val lastSaid: String? = null,
  /** While waiting: a question is open (the agent's, or j3's own about setup scripts), not only an approval. */
  val question: Boolean = false,
  /** The branch the thread's worktree starts from; null for where the checkout is when the worktree is made. */
  val baseBranch: String? = null,
  /**
   * [baseBranch] is the branch that the checkout was on when the worktree was made. The user picked none. A new
   * thread does not take such a base over: its worktree starts where the checkout is then.
   */
  val baseRecorded: Boolean = false,
  /** The mode the thread had when it went into [PermissionMode.PLAN], for a plan answer that means "go on as before". */
  val modeBeforePlan: PermissionMode? = null,
  /** After a turn that a limit ended: when that limit resets, in seconds since 1970. Null when the agent did not say. */
  val limitedUntil: Long? = null,
  /** The user asked for the thread to go on by itself at this time, in seconds since 1970. */
  val continueAt: Long? = null,
  /** What [updatedAt] was when the user asked for that: a later update means the user did something else first. */
  val continueAskedAt: Long? = null,
  /** The user closed the note about the limit. */
  val limitDismissed: Boolean = false,
  /**
   * Lines added and removed since [baseCommit], as counted when the last turn ended. Null when they were not counted:
   * no starting commit, a folder that is not a repository, or a count that failed.
   */
  val linesAdded: Int? = null,
  val linesRemoved: Int? = null,
  /** The user marked the thread unread while it was in front: it becomes unread when its tab stops being in front. */
  val unreadWhenLeft: Boolean = false,
  /** The user pinned the thread: while it is idle it is shown at the top of the list. */
  val pinned: Boolean = false,
  /**
   * While waiting: the key of the transcript item of the newest request the thread waits on. Null when the thread
   * does not wait, and when the newest request was answered and an older one is still open.
   */
  val waitingOn: String? = null,
  /**
   * The conversation was cut back and the agent's session ended with it: the next message starts a new agent session
   * and carries the conversation that is kept, as text. Cleared when that message went to the agent.
   */
  val handoffDue: Boolean = false,
  /** The thread whose agent started this thread with `start_thread`; null for a thread that the user made. */
  val startedBy: StartedBy? = null,
  /** The starter was told how this thread's first turn ended (one note only). */
  val firstTurnNoted: Boolean = false,
  /** For a thread that an agent started: how its first turn ended, for the note to the starter. Null before, and in an old file. */
  val firstOutcome: TurnOutcome? = null,
  /**
   * The id of the thread whose conversation goes with the first message of this one, as text. Null for none.
   * Cleared when the agent took the message that carried it, and when that thread is found gone.
   */
  val continues: String? = null,
  /** The title the thread of [continues] had when it was chosen: said when it is gone at Start. */
  val continuesTitle: String? = null,
  /**
   * The first message of the thread as the user typed it: no review comment, no attachment, nothing that j3 put in
   * front; [FIRST_PROMPT_MAX_CHARS] characters at most. Null for a thread that has no message, and for one that
   * began before this was kept: its conversation says it then.
   */
  val firstPrompt: String? = null,
  /**
   * The subagents of the running turn. They stay after the turn when one of them failed, until the next turn starts.
   * Empty otherwise: then [subagentsRan] says how many the last turn had.
   */
  val subagents: List<SubagentInfo> = emptyList(),
  val subagentsRan: Int = 0,
  /** The other agents that have checked this thread's work through their plugin, by name: `Codex`. Kept for good. */
  val checkedBy: List<String> = emptyList(),
  /** The agent was told where the notes of the thread are ([NOTES_FILE]): the path, never what is in them. */
  val notesTold: Boolean = false,
  /** Why the path of the notes goes with the next message again: `summary` or `resume`. Null when it does not. */
  val notesDue: String? = null,
  /** The colour label the user gave the thread: one of [j3.ui.LABELS]; null for none. */
  val label: String? = null,
  /** For a review thread: the thread it reviews, as it was at the press of Review. Null for any other thread. */
  val reviewOf: j3.review.ReviewOf? = null,
  /**
   * When the user archived the thread; null when it is not archived. Only a settled thread is archived, and only by
   * hand: it leaves the list and the searches, and nothing of it is deleted. A thread that works again is not archived.
   */
  val archivedAt: Long? = null,
  /** A file the agent wrote or a turn changed: documents and pictures captured at turn end (#100). */
  val turnArtifacts: List<TurnArtifactRecord> = emptyList(),
  /** Durable id-tracked messages from j3 (answers, waits, GitHub outcomes, reviews) (#92). */
  val durableMessages: List<DurableMessage> = emptyList(),
  /** The turns in a row without a word of the user, whatever woke the thread (#92, #120). */
  val autoContinueCount: Int = 0,
  /** What j3 has to tell is held for the user to press `Continue`: [AUTO_CONTINUE_LIMIT] turns went without them (#92). */
  val continueWaiting: Boolean = false,
  /** A message of another thread is held for `Continue`, for the same reason (#120). */
  val threadsHeld: Boolean = false,
  /** The user stopped the thread and did not go on since: a message of another thread starts no turn (#120). Not for a Stop of the thread that started it. */
  val userStopped: Boolean = false,
  /** What waits for `Continue` waits because the user pressed Stop (#92). */
  val stopHeld: Boolean = false,
  /** Active and completed GitHub waits started by `wait_for` (#92). */
  val waits: List<j3.talk.ThreadWait> = emptyList(),
  /** When the thread was last settled: the questions that its agent had asked until then ended with it, also when it is opened again. */
  val questionsEndedAt: Long? = null,
  /** Bounded GitHub issue change records for idempotency & write-ahead crash recovery (#92). */
  val issueChanges: List<j3.talk.IssueChangeRecord> = emptyList(),
  /** The ids of the requests of [issueChanges] that are not kept there any more: none goes a second time. */
  val issueRequests: Set<String> = emptySet(),
  /** Per-thread "Don't ask again" grant for GitHub issue changes (#92). */
  val issueAutoGrant: j3.talk.IssueAutoGrant? = null,
  /** The question which board belongs to the project, while it waits for the user (#92). */
  val boardAsk: j3.talk.BoardAsk? = null,
  /** The user picked `Not now` for it: this thread does not ask again. */
  val boardLater: Boolean = false,
  /** The pull request of the thread's branch as `gh` last said, for its chip; null when none was read. */
  val pull: j3.pulls.PullRef? = null,
  /** `gh` was asked for the pull request of the thread's branch, of every state, and [pull] is its answer: none says `no PR`. */
  val pullAsked: Boolean = false,
  /** A read-only review of this pull request (`Review PR #45`): its head offers `Post comment to PR #45`. Null for any other thread. */
  val reviewOfPull: j3.pulls.PullReview? = null,
  /**
   * The threads this one's agent exchanged messages with through j3's tools, the newest first: what Details › Now
   * and the link mark of the row say. Ids, titles and counts only, never what was said.
   */
  val talked: List<Talked> = emptyList(),
  /**
   * The background commands and subagents of the thread that run now, as its session's live work counts them
   * ([j3.sessions.LiveWorkState.counts]). It is no state of a turn: [state] does not change with it. It is the mirror
   * for readers that have only the thread.
   */
  val live: LiveCounts = LiveCounts(),
  /**
   * The [finishedAt] that the end of the last background subagent wrote, with no turn after it. Null when no such
   * end wrote one. A turn writes another [finishedAt], and this time and [turnFinishedAt] then say nothing.
   */
  val backgroundFinishedAt: Long? = null,
  /** The end of the last turn, kept when [backgroundFinishedAt] took its place in [finishedAt]. Read it by [turnEnd]. */
  val turnFinishedAt: Long? = null,
  /** The number of the segment that runs: one more at each change of the thread's agent. */
  val segment: Int = 0,
  /** The segments that are over, the oldest first. Empty for a thread that had one agent only. */
  val segments: List<AgentSegment> = emptyList(),
  /** The agent before the last change, for as long as the user can go back to its session. Null when there is no such way back. */
  val previous: PreviousAgent? = null,
  /** The agent of the segment that runs has taken no message yet that opened it: only the user's own message starts it. */
  val opening: Boolean = false,
  /**
   * The program that the user confirmed for the segment that runs. One that has another command by then is not that
   * one, and is not started before the user confirms it, too. In a review it is the program that was picked for it. Null in any other
   * thread that never changed its agent.
   */
  val openingAs: AgentIdentity? = null,
  /** A session that cannot be resumed is given the conversation with the next message. Never set in a thread that never changed its agent. */
  val handoffIfNew: Boolean = false,
  /**
   * The newest attempt ([SentHandover.attempt]) that is done with: it was counted as given, or a rewind made the
   * conversation due again after it. After a crash j3 looks at the newest attempt, and not at this one.
   */
  val handoffSettled: String? = null,
  /** [agentId] only stands in: the thread was made when no agent could run, and nobody chose one. Until one is there, or was picked. */
  val agentStandIn: Boolean = false,
  /** The thread goes on in the agent's own terminal program, or is on its way back from it (#30). Null when it does not: then it can be written in. */
  val visit: TerminalVisit? = null,
  /** The user has said yes once to going on in the terminal: this thread does not ask again (#30). */
  val terminalAsked: Boolean = false,
  /** User-given thread name and automatic name to restore when cleared (#99). */
  val ownName: OwnName? = null,
  /** Who reviews this thread when the user asks for a review (#93); null for nobody, as in every new thread. A review has none. */
  val reviewer: ReviewerPick? = null,
  /** In a review: the turn after whose message j3 still has to look at the folder. Null when nothing is left to look at. */
  val lookDue: j3.review.LookDue? = null,
  /** Masked thread name waiting to be sent to the agent's session via `session/set_title` (#99). */
  val nameToSend: NameToSend? = null,
  /** In a review that the agent of the reviewed thread asked for (#92): what it belongs to and what was reported. Null in any other thread. */
  val asked: j3.review.AskedOpinion? = null,
) {
  /** How many background subagents of the thread run now: [live]'s subagents. */
  val backgroundAgents: Int get() = live.subagents

  /** How many background commands and subagents of the thread run now. */
  val liveWork: Int get() = live.commands + live.subagents

  /**
   * When the last turn of the thread ended. A reply that ended while work lived wrote [turnFinishedAt] and no
   * [finishedAt]; the end of its last work wrote [finishedAt] later ([backgroundFinishedAt]).
   */
  val turnEnd: Long? get() = when {
    turnFinishedAt != null && (finishedAt == null || finishedAt < turnFinishedAt) -> turnFinishedAt
    finishedAt != null && finishedAt == backgroundFinishedAt -> turnFinishedAt ?: finishedAt
    else -> finishedAt
  }

  /**
   * The last end that the user can have missed: [finishedAt], or [turnFinishedAt] when it is later (a reply that
   * ended while work lived, and whose work then ended with its session, wrote no [finishedAt]).
   */
  val lastEndAt: Long? get() = if (turnFinishedAt != null && (finishedAt == null || finishedAt < turnFinishedAt)) turnFinishedAt else finishedAt

  /** A read-only review thread: of a thread's changes ([reviewOf]) or of a pull request ([reviewOfPull]). Held to the same rules either way. */
  val isReview: Boolean get() = reviewOf != null || reviewOfPull != null

  /** The folder the agent works in, and the one "inside the thread's folder" refers to. */
  val workDir: String get() = worktreePath ?: projectPath
}

/**
 * The background work of a thread that runs now: [commands] and [subagents], counted apart. [since] is the start of
 * the reply whose work lives; null when nothing lives.
 */
@Serializable
data class LiveCounts(val commands: Int = 0, val subagents: Int = 0, val since: Long? = null)

/** The messages this thread's agent [sent] to the thread [thread], called [title], and [received] from it; [at] is the last of them. */
@Serializable
data class Talked(val thread: String, val title: String, val sent: Int = 0, val received: Int = 0, val at: Long = 0)

/** [talked] with one more message to ([sent]) or from the thread [other], called [title], at [at]: that thread first, at most 20 kept. */
fun talkedWith(talked: List<Talked>, other: String, title: String, sent: Boolean, at: Long): List<Talked> {
  val was = talked.firstOrNull { it.thread == other } ?: Talked(other, title)
  val now = was.copy(title = title, sent = was.sent + if (sent) 1 else 0, received = was.received + if (sent) 0 else 1, at = at)
  return (listOf(now) + talked.filter { it.thread != other }).take(20)
}

/** Lines of a file that went with a message:the [path] from the top of the thread's folder, the first and the last line, counted from 1. */
@Serializable
data class SelectionRef(
  val path: String, val startLine: Int, val endLine: Int,
  /** The disk revision and the editor state when the user shared these lines. */
  val revision: String? = null, val unsaved: Boolean? = null,
)

/** The most characters of a first prompt that are kept with its thread. */
const val FIRST_PROMPT_MAX_CHARS = 2_000

/**
 * One row of a thread's transcript. [key] identifies the row: storing an item whose key already exists replaces
 * that row, which is how a streamed message or a running tool call is updated in place.
 */
@Serializable
sealed interface TranscriptItem {
  val key: String

  @Serializable @SerialName("UserMessage")
  /** [seconds] is how long the turn this message started took; filled in when the turn ends. */
  data class UserMessage(
    override val key: String, val text: String, val seconds: Long? = null,
    /** What was attached, by name and place. The files' bytes are not kept here. */
    val attachments: List<Attachment> = emptyList(),
    /** It started no turn: it was handed to the agent in the middle of one, or it went [joined] with the message that did. */
    val steer: Boolean = false,
    /** The number of the snapshot of the thread's folder taken just before this message went to the agent; null when none was taken. */
    val checkpoint: Int? = null,
    /** What was selected in files and went with the message: the files and the lines. The selected text is not kept here. */
    val selections: List<SelectionRef> = emptyList(),
    /** The pieces of other threads that went with the message: whose they were, and from which turn. Their text is not kept here. */
    val quotes: List<j3.sessions.QuoteRef> = emptyList(),
    /** The project's rules that went to the agent in front of this message; null when none went. */
    val rulesSent: j3.permissions.rules.SentRules? = null,
    /** The id of the agent that got this message. Null for a message saved before j3 kept it: see [agentOfTurn]. */
    val agentId: String? = null,
    /** The conversation that went to the agent in front of this message; null when none went. */
    val handover: SentHandover? = null,
    /** The message of a Stop to the agent: its turn is no reply of the user's. */
    val stop: Boolean = false,
    /** How the turn that this message started ended; null while it runs, and in an older file: see [outcomeOfTurn]. */
    val outcome: TurnOutcome? = null,
    /** It waited, and went in one turn with others: the first of them started the turn. [steer] is set too, as 0.1.8 counts the turns by it. */
    val joined: Boolean = false,
  ) : TranscriptItem

  @Serializable @SerialName("AgentMessage")
  data class AgentMessage(override val key: String, val text: String, val startedAt: Long? = null) : TranscriptItem

  @Serializable @SerialName("Thought")
  data class Thought(override val key: String, val text: String) : TranscriptItem

  @Serializable @SerialName("Plan")
  data class Plan(
    override val key: String, val entries: List<PlanEntry>,
    /** When the agent last wrote this list, in epoch milliseconds; null for a list that does not say. A list keeps its place in the conversation when it is written again. */
    val at: Long? = null,
  ) : TranscriptItem

  @Serializable @SerialName("ToolCall")
  data class ToolCall(
    override val key: String,
    val title: String,
    val kind: String,
    val status: ToolStatus,
    val output: String? = null,
    val diff: FileDiff? = null,
    val paths: List<String> = emptyList(),
    /** When the call was first seen and when it first completed or failed, in epoch milliseconds. Null when not known. */
    val startedAt: Long? = null,
    val endedAt: Long? = null,
    /** The key of the tool call that launched the subagent which made this call. Null for the agent's own calls. */
    val parent: String? = null,
    /** The agent's own name for the tool, when it gives one. */
    val toolName: String? = null,
    /** The exit code of a command, when the agent reports one. */
    val exitCode: Int? = null,
    /** The turn ended while the call was still open: it did not fail by itself. */
    val interrupted: Boolean = false,
    /**
     * What the call names, when the agent says it: the sort of subagent it launches (`codex:codex-rescue`), or the
     * skill it loads (`superpowers:brainstorming`). Text of the agent's: shown clipped, never used as a path.
     */
    val subject: String? = null,
    /**
     * For the call that launches a subagent: its text ([output]) is what the subagent gave back. It changed after
     * it was first said, or came with the call's end. Before that the text is what the subagent was asked. Null for
     * a call saved before j3 kept this: not known, and its text is shown as it was shown then.
     */
    val answered: Boolean? = null,
    /** When the text of the call ([output]) last changed, in epoch milliseconds; null when it never did. For a command that runs: when it last said something. */
    val outputAt: Long? = null,
    /**
     * The command the call runs, as the agent handed it to its own tool; null when the agent gave none, and for a
     * call saved before j3 kept it; empty when it gave one that j3 does not compare (no text, or too long). [title] is only what the agent calls the call.
     */
    val command: String? = null,
    /** What the call is for, as the agent said it first, in one line. Null when it said none, and for a call saved before j3 kept it. */
    val description: String? = null,
    /** For the call by which a subagent hands back its answer: that answer ([j3.agents.acp.handbackReport]). Null for any other call. */
    val report: String? = null,
    /** The checkout HEAD when j3 first saw this build or test command. */
    val runRevision: String? = null,
    val runEvidence: RunEvidence? = null,
  ) : TranscriptItem

  @Serializable @SerialName("Permission")
  data class Permission(
    override val key: String,
    val toolCallKey: String,
    val title: String,
    val choices: List<PermissionChoice>,
    val chosenId: String? = null,
    val resolved: Boolean = false,
    /** True when j3 answered for the user because the thread's permission mode covers the request. */
    val automatic: Boolean = false,
    /**
     * What the request covers as j3 judged it: the kind ("other" when the request and the announced tool call
     * disagree) and every path named by either. Kept here so the card shows what is really being approved.
     */
    val kind: String? = null,
    val paths: List<String> = emptyList(),
    /** The request claimed a different kind from the one the agent had announced for the tool call. */
    val kindMismatch: Boolean = false,
    /** The mode an automatic answer was given in. */
    val mode: PermissionMode? = null,
    /**
     * The version of the request: one more each time its content or its kind changes while it is open
     * ([requestContent]). An answer names the revision it saw.
     */
    val revision: Int = 0,
    /** For the review of a plan that was approved: the file the plan was written to, from the top of the thread's folder. Null when none was. */
    val savedAs: String? = null,
    /** The command the request is for, when it names one ([j3.permissions.rules.requestCommand]). */
    val command: String? = null,
    /** The project's rule or j3's allow rule that answered or asked this request; null when none did. */
    val rule: j3.permissions.rules.RuleMark? = null,
  ) : TranscriptItem

  /**
   * A question of the agent's. [answers] is what the user answered, as it went to the agent. [dismissed] means it
   * ended without an answer. [autoAnswerAt] is when the agent goes on by itself, in epoch milliseconds.
   */
  @Serializable @SerialName("Question")
  data class Question(
    override val key: String,
    val message: String,
    val fields: List<QuestionField>,
    val answers: Map<String, List<String>>? = null,
    val resolved: Boolean = false,
    val dismissed: Boolean = false,
    val autoAnswerAt: Long? = null,
  ) : TranscriptItem

  @Serializable @SerialName("Notice")
  data class Notice(
    override val key: String, val text: String, val isError: Boolean,
    /** What the line says under the pointer; null for nothing. Names, never the content of a file. */
    val tip: String? = null,
    /** The id of another thread that the line leads to, with `Open`; null for a line that leads nowhere. */
    val link: String? = null,
    /** A file the line opens with `Open j3.json`: the project's rules file; null for a line that opens none. */
    val opens: String? = null,
    /** The agent asked for a sign-in: the line offers `Sign in in a terminal`. */
    val signIn: Boolean = false,
    /** The id of the agent that asked for the sign-in; null in an older file: the agent of its turn asked. */
    val agentId: String? = null,
    /** A report from a child thread. Only j3 sets the sender, turn and receipt ID. */
    val taskReport: kotlinx.serialization.json.JsonObject? = null,
    /** The ID of a file that the user can open from this thread. */
    val artifactId: String? = null,
    /** For a file offered with show_file: its checkout-relative path, version stamp and kind (page, picture, document). */
    val shownPath: String? = null,
    val shownStamp: String? = null,
    val shownKind: String? = null,
    /** A location the user can open after j3 checks the file again. */
    val location: SelectionRef? = null,
    val locationRevision: String? = null,
    val locationView: String = "source",
    val locationDiffKey: String? = null,
    /** A snapshot the user shared from the Changes panel. */
    val feedback: j3.pulls.PullFeedback? = null,
    /** An open choice and its later reply use separate transcript rows. */
    val decision: ThreadDecision? = null,
    val decisionReply: DecisionReply? = null,
    /** In a review: what j3 found in the folder after a message. */
    val look: j3.review.FolderLook? = null,
    /** Multi-question set from `ask_questions` and its atomic reply (#92). */
    val questionSet: QuestionSet? = null,
    val questionSetReply: QuestionSetReply? = null,
    /** The second opinion that the agent of this thread asked for, with its findings (#92). */
    val opinion: j3.review.SecondOpinion? = null,
    /** The end of something that the thread waited for on GitHub (#92). */
    val waitEnd: j3.talk.ThreadWait? = null,
    /** A change on GitHub that ended, as its line says it (#92). */
    val issueEnd: j3.talk.IssueChangeRecord? = null,
    /** An agent wanted to move a card, and the project has no board: the user can pick one. */
    val noBoard: Boolean = false,
  ) : TranscriptItem

  /**
   * A card "Run this yourself": [command] is the user's to run in [folder], and [why] says why in one line.
   * [phase] says where the card is ([j3.threads.runState]): offered, running [since] a time, ended with [exit]
   * (null when nobody knows it) and the [tail] of its output after [seconds], sent, or dismissed.
   */
  @Serializable @SerialName("RunYourself")
  data class RunYourself(
    override val key: String, val command: String, val folder: String, val why: String, val phase: String = "offered",
    val since: Long? = null, val exit: Int? = null, val tail: String = "", val seconds: Long? = null,
    /** The number of the run the card is in or last had: 0 before the first. `Send result` names the run it saw. */
    val run: Int = 0,
  ) : TranscriptItem

  /**
   * The answer of another thread to a question this thread asked it (`Ask another thread…`): the thread
   * [fromThread], called [fromTitle], answered in its turn [turn] with [answer]. This thread was called [askedAs]
   * when it asked. [state] says where the offer stands: offered, put into this thread's message box by
   * `Send answer back`, or dismissed. One question has one offer.
   */
  @Serializable @SerialName("AnswerOffer")
  data class AnswerOffer(
    override val key: String, val fromThread: String, val fromTitle: String, val turn: Int, val answer: String, val askedAs: String, val state: String = "offered",
    /** The folder of the project the thread that answered was of when it answered; null for an offer that does not say. */
    val project: String? = null,
  ) : TranscriptItem

  /**
   * A message of the agent of another thread, [fromThread], called [fromTitle] and run by [fromAgent], sent with j3's
   * `send_message` tool. It started a turn of this thread as a message does, and it is not the user's: drawn as its
   * own card, and handed to the agent under j3's line that says so ([j3.talk.wrapForAgent]).
   */
  @Serializable @SerialName("FromThread")
  data class FromThread(override val key: String, val fromThread: String, val fromTitle: String, val fromAgent: String, val text: String,
    /** A note of j3 about a thread that [fromThread] started, not a message of that thread's agent. */
    val note: Boolean = false,
    /** The id of the agent that got this message, as in [UserMessage]. */
    val agentId: String? = null,
    /** How the turn ended, as in [UserMessage]. */
    val outcome: TurnOutcome? = null,
    /** It went into a turn that ran, as in [UserMessage], and started none. */
    val steer: Boolean = false,
    /** j3's own word to this thread (#92): the answers of the user, or the end of a wait. [fromThread] is this thread itself. The chat says what it is about elsewhere. */
    val j3: Boolean = false,
    /** As in [UserMessage]. */
    val joined: Boolean = false,
  ) : TranscriptItem

  /**
   * The sender's card under `Ask each time`: this thread's agent ([agent]) asks to send [text] to [toThread], called
   * [toTitle], run by [toAgent], of the project [toProject]. Nothing leaves before the user's answer. [state] says
   * where it stands: `asked`, `sent` (Send once, and it was taken), `denied` (Deny), `changed` (the receiver has another agent
   * since), `refused` (sent, and not taken for another reason), or `gone` (nobody answered while the agent waited).
   */
  @Serializable @SerialName("TalkAsk")
  data class TalkAsk(
    override val key: String, val toThread: String, val toTitle: String, val toAgent: String, val toProject: String, val text: String, val agent: String,
    val state: String = "asked",
    /** The program that the card was shown for. The user's word is for it alone. Null on a card of an older j3, which is answered by nobody. */
    val toIdentity: AgentIdentity? = null,
  ) : TranscriptItem

  /**
   * A start asked or made by this thread's agent: [state] `asked` (the card waits), `started`, `allowed` (made under
   * Allowed: drawn as one line), `denied`, `gone`, `refused` (Start was pressed, and the rules said no for [reason]).
   * [newThread] once made. [at] when it started. [agentId] is the id of [agent]. [starterMode] is the mode of this
   * thread when the card was asked: the card says whether [mode] is the same or stricter.
   */
  @Serializable @SerialName("TalkStart")
  data class TalkStart(
    override val key: String, val agent: String, val place: String, val mode: String, val title: String, val text: String,
    val left: Int, val state: String = "asked", val newThread: String? = null, val at: Long? = null,
    val agentId: String? = null, val starterMode: String? = null, val reason: String? = null,
  ) : TranscriptItem

  /** In the starter: `Stopped <title>`. */
  @Serializable @SerialName("StartedStopped")
  data class StartedStopped(override val key: String, val thread: String, val title: String, val at: Long) : TranscriptItem

  /** In the started thread: `Stopped by <title> · 14:09`. */
  @Serializable @SerialName("StoppedBy")
  data class StoppedBy(override val key: String, val byThread: String, val byTitle: String, val at: Long) : TranscriptItem

  /**
   * Six messages in a row between this thread and [otherThread], called [otherTitle], without the user: nothing more is
   * delivered between them until the user presses `Continue` ([continued]).
   */
  @Serializable @SerialName("TalkPaused")
  data class TalkPaused(override val key: String, val otherThread: String, val otherTitle: String, val continued: Boolean = false) : TranscriptItem

  /**
   * A command that the agent started in the background with the tool call [toolKey]. [taskId] is the agent's id of
   * the task and [outputPath] the file that gets its output: text of the agent's, checked before each read.
   * [command] is one line. [startedAt] is when the call ended. [state] is a word of [BackgroundState]. [exit] and
   * [endedAt] are null when they are not known. [sessionId] is the agent session that started the task.
   *
   * [kind] is a word of [BackgroundKind]: `command`, or `subagent` for a subagent that runs in the background. A
   * line with no kind is a command, and so is a word that this build does not know. For a subagent, [command] is
   * its description, [outputPath] can be empty, and [callId] is the agent's id of the tool call that started it.
   * [callId] is null for a command.
   */
  @Serializable @SerialName("Background")
  data class Background(
    override val key: String, val taskId: String, val toolKey: String, val command: String, val outputPath: String, val startedAt: Long,
    val state: String = "running", val exit: Int? = null, val endedAt: Long? = null, val sessionId: String? = null,
    val kind: String = "command", val callId: String? = null,
    /** The model of a subagent, when the agent named it at the start ([BackgroundStart.model]); null for a command and when it named none. */
    val model: String? = null,
    /** Codex tasks have a kind before the id. Only a child can have an answer. */
    val codex: Boolean = false, val answer: String? = null,
    /** What ended it, a name of [j3.sessions.EndedBy]; null while it runs and in files of builds before #79. */
    val endedBy: String? = null,
    /** The process of the command that j3 established while the agent lived, and its start (an ISO instant, full precision); null when none was. */
    val pid: Long? = null, val pidStart: String? = null,
  ) : TranscriptItem

  /**
   * The line that says how a background command ended, at the place in the conversation where it ended. [state] is
   * a word of [BackgroundState]. [seconds] is how long the command ran. It is null when the end time is not known.
   * [kind] is the kind of the item that ended, a word of [BackgroundKind]. A line with no kind is of a command.
   */
  @Serializable @SerialName("CommandEnded")
  data class CommandEnded(
    override val key: String, val command: String, val state: String, val exit: Int? = null, val seconds: Long? = null, val kind: String = "command",
  ) : TranscriptItem

  /**
   * Marks where the conversation was cut back: every item from the one with [fromKey] up to this marker is hidden.
   * The hidden items stay in the transcript; taking the marker out shows them again. [filesRestored] says the files
   * of the folder were put back as well, and [safetyCheckpoint] is the snapshot of the folder as it was just before.
   */
  @Serializable @SerialName("Cut")
  data class Cut(
    override val key: String, val fromKey: String, val at: Long, val filesRestored: Boolean = false, val safetyCheckpoint: Int? = null,
  ) : TranscriptItem

  /**
   * The thread went on in the terminal program of the agent [agentId], and came back (#30). It is one line, and no turn:
   * what was said there ([messages]) is kept in it, apart from what j3 saw itself, and starts nothing. [endedAt] is null when nobody saw
   * the end. [files] is how many files changed between the snapshots [before] and [after]; null when that is not known.
   */
  @Serializable @SerialName("Visit")
  data class Visit(
    override val key: String, val agentId: String, val startedAt: Long, val endedAt: Long? = null, val files: Int? = null, val before: Int? = null, val after: Int? = null,
    val messages: List<VisitMessage> = emptyList(),
  ) : TranscriptItem
}

/** One message of a stay in the terminal: of the [user], or of the agent. */
@Serializable
data class VisitMessage(val user: Boolean, val text: String)

/**
 * [items] as the thread shows them: without what a [TranscriptItem.Cut] hides. The cut itself stays, as one line.
 * A cut whose message is not there hides nothing. The very list when there is no cut.
 */
fun visibleItems(items: List<TranscriptItem>): List<TranscriptItem> {
  if (items.none { it is TranscriptItem.Cut }) return items
  val shown = ArrayList<TranscriptItem>(items.size)
  for (item in items) {
    if (item is TranscriptItem.Cut) {
      val from = shown.indexOfFirst { it.key == item.fromKey }
      // An earlier cut that lies in what this one hides goes with it.
      if (from >= 0) shown.subList(from, shown.size).clear()
    }
    shown += item
  }
  return shown
}

/**
 * How the turn [turn] of [items] ended, as its message says it. In a file of an older j3 it does not: a turn with a time
 * and no notice of an error or a stop ended done. Null when that cannot be told.
 */
fun outcomeOfTurn(items: List<TranscriptItem>, turn: Int): TurnOutcome? {
  val message = items.lastOrNull { it.key == "t$turn-u" }
  if (message is TranscriptItem.FromThread) return message.outcome
  if (message !is TranscriptItem.UserMessage) return null
  if (message.outcome != null) return message.outcome
  val cut = items.any { it is TranscriptItem.Notice && it.key.startsWith("t$turn-") && (it.isError || it.text == "Stopped.") }
  return if (message.seconds != null && !cut) TurnOutcome.DONE else null
}

/**
 * Whether the cut [cutKey] is the last thing that happened in [items]: nothing follows it but what was written with
 * it, whose keys begin with the cut's own. Only then can it be undone.
 */
fun cutIsLast(items: List<TranscriptItem>, cutKey: String): Boolean {
  val at = items.indexOfFirst { it.key == cutKey }
  if (at < 0 || items[at] !is TranscriptItem.Cut) return false
  return (at + 1 until items.size).all { items[it].key.startsWith("$cutKey-") }
}

/** The key of the message that started the turn [turn]. */
fun turnKey(turn: Int): String = "t$turn-u"

/**
 * The messages of the user's that went to the agent with the start of the turn of [message], in their order: [message] alone, or all of a
 * turn that several messages started. Empty for a message that was steered into a turn.
 */
fun startingWith(items: List<TranscriptItem>, message: TranscriptItem.UserMessage): List<TranscriptItem.UserMessage> {
  if (message.steer && !message.joined) return emptyList()
  val turn = turnNumberOf(message.key) ?: return listOf(message)
  return items.filterIsInstance<TranscriptItem.UserMessage>().filter { turnNumberOf(it.key) == turn && (!it.steer || it.joined) }
}
