package j3.ui.chat

import j3.agents.AgentCommand
import j3.agents.AgentDefinition
import j3.projects.J3Projects
import j3.threads.J3Thread
import j3.threads.Scratch
import j3.ui.ProjectChoice
import j3.ui.SCRATCH_PROJECT
import j3.worktrees.WorktreeManager
import j3.agents.Attachment
import j3.agents.AttachmentKind
import j3.agents.Message
import j3.agents.PromptCapabilities
import j3.agents.ModelChoice
import j3.permissions.PermissionMode
import j3.permissions.label
import j3.review.ReviewComment
import j3.review.ReviewComments
import j3.review.formatReview
import j3.sessions.QueuedMessage
import j3.sessions.ThreadSession
import j3.threads.ThreadDecision
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.visibleItems
import j3.usage.ThreadUsage
import j3.usage.LimitBanner
import j3.usage.continueLabel
import j3.usage.isLimited
import j3.usage.limitBanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path

/** Everything the chat tab shows, as one value. */
data class ChatState(
  val title: String,
  val items: List<TranscriptItem>,
  /** [items] grouped for display. */
  val blocks: List<ChatBlock>,
  val running: Boolean,
  val canSend: Boolean,
  val models: List<ModelChoice>,
  val modelId: String?,
  val agentName: String,
  val permissionMode: PermissionMode,
  val permissionModes: List<PermissionMode>,
  val efforts: List<ModelChoice>,
  val effortId: String?,
  /** Review comments waiting to go out with the next message. */
  val comments: List<ReviewComment> = emptyList(),
  /** The line of each cut that is shown, by the cut's key. */
  val cuts: Map<String, CutLine> = emptyMap(),
  /** Follow-ups waiting for the running turn to end. */
  val queued: List<QueuedMessage> = emptyList(),
  /** What holds the messages of [queued]; null when there is nothing to say about it. */
  val queueHold: j3.sessions.QueueHold? = null,
  /** The words of the agent's gate, when that holds them. */
  val queueReason: String? = null,
  /** When the running turn started, for the clock on it; null when nothing runs. */
  val turnStartedAt: Long? = null,
  /** When the last turn ended, in epoch milliseconds: the end time on the head of its work. Null when none ended or one runs. */
  val finishedAt: Long? = null,
  /** The folder the agent works in: paths in it are shown from it. */
  val workDir: String? = null,
  /** The agent's own commands, for the `/` menu. Empty until the agent has started, and for agents that list none. */
  val commands: List<AgentCommand> = emptyList(),
  /** True while the thread's files are being listed for the first time, for the `@` menu to say so. */
  val filesListing: Boolean = false,
  /** Goes up each time the thread's files have been listed, so that a menu showing matches looks again. */
  val filesRevision: Int = 0,
  /** Every agent j3 knows by name, for the picker; the thread's own is [agentName]. */
  val agentNames: List<String> = emptyList(),
  /** What the agent takes beside text. Before the agent has started nobody knows: images are let through until it says. */
  val takes: PromptCapabilities = PromptCapabilities(images = true),
  /** Where the thread works and who answers, for the row above an empty thread's text. Null until it has been worked out. */
  val newThread: NewThreadChoices? = null,
  /** The agent says it takes a message in the middle of a turn. False until it has started. */
  val canSteer: Boolean = false,
  /** What to tell the user when the thread's agent is not among the agents j3 knows; null when it is. No message is taken then. */
  val missingAgent: String? = null,
  /** The agent's question that waits for the user, for the panel above the composer. Null when none is open. */
  val question: TranscriptItem.Question? = null,
  /** What the agent last reported about context and cost, for the meter. Null before its first report. */
  val usage: ThreadUsage? = null,
  /** The note over the composer after a limit ended the thread's last turn. Null when there is nothing to say. */
  val limit: LimitBanner? = null,
  /** `Will continue at 14:30`, once the user asked for that. */
  val continueLabel: String? = null,
  /** The mode menu as it is drawn: for an agent the user added it follows what the agent's session says. */
  val shownModes: j3.sessions.ShownModes = j3.sessions.ShownModes(permissionModes.map { j3.sessions.ModeEntry(it.label, it) }, permissionModes.indexOf(permissionMode).coerceAtLeast(0)),
  /** The folder the thread works in is gone: what the tab says and offers. Null while it is there. */
  val gone: GoneFolder? = null,
  /** The thread is settled: it takes no message until it is opened again. */
  val settled: Boolean = false,
  /** How many requests wait for the user: approvals that are not answered, and the agent's question. */
  val openRequests: Int = 0,
  /** The request and the choice that a press of Enter in an empty box approves; null when there is none: see [ApprovalCard.enterChoice]. */
  val enter: EnterApproval? = null,
  /** The turn the thread is in: see [turnOf]. 0 before its first message. */
  val turn: Int = 0,
  /** The skills the agent loaded in the current turn, as it names them, for the chips of the info line. */
  val skills: List<String> = emptyList(),
  /** The mode the thread had when it went into plan mode; null when it is not known. */
  val modeBeforePlan: PermissionMode? = null,
  /** The buttons for the scripts of `j3.json`. None until the file was read. */
  val quick: QuickActions = QuickActions.NONE,
  /** Where the thread works, for the start of the info line: see [placeLine]. Empty until it is known. */
  val place: List<String> = emptyList(),
  /** The thread has a branch of its own, which the title bar shows with the folder. */
  val placeHasBranch: Boolean = false,
  /** True until the thread was first read off the caller's thread: the tab shows its empty ground and no text. */
  val loading: Boolean = false,
  /** Why the thread could not be read; null when it was. The tab says it in place of the conversation. */
  val readProblem: String? = null,
  /** The head and block of a project that has had no thread yet; null otherwise. */
  val firstSteps: FirstStepsState? = null,
  /** Why the thread did not start by itself when that was asked; null when there is nothing to say. Gone with the next thing typed. */
  val notStarted: String? = null,
  /** Why a press of Start did not start the thread; null when there is nothing to say. The prompt is back in the box. */
  val startProblem: String? = null,
  /** What stands over the box after a change of agent; null for nothing. */
  val switchLine: SwitchLine? = null,
  /** The thread is in the agent's terminal program, or could not go there or come back (#30). It stands in place of the other lines; null for nothing. */
  val visit: VisitStripState? = null,
  /** Where the install of the thread's agent stands. It stands in place of [switchLine]; null for nothing. */
  val installLine: InstallLine? = null,
  /** The thread is new and no agent can run: the box says `No agent`. What is written stays in the box. */
  val noAgent: Boolean = false,
  /** The command of the agent was changed after the user picked it: `Try again` asks about it anew. */
  val mustPickAgain: Boolean = false,
  /** Which program the agent of the thread is now; null for one that is gone. */
  val answers: j3.threads.AgentIdentity? = null,
  /** For each waiting message of another thread that was approved for another agent, by its id: for whom, in a sentence. */
  val approvedForOther: Map<String, String> = emptyMap(),
  /** The agent has taken no message yet: only the user's own starts it. */
  val opening: Boolean = false,
  /** What the button of the picker says of the model while the agent has not started in this thread; null for what is picked. */
  val lastModel: String? = null,
  /** The agents that cannot take the thread over, by their id, each with the reason. Empty for a thread with no message. */
  val refusedAgents: Map<String, String> = emptyMap(),
  /** The question that `Answer and build` did not answer, with the line for its card. */
  val buildRefused: j3.sessions.BuildRefused? = null,
  /** The suggested next messages, in order, for the empty prompt of a thread whose turn has ended ([suggestionsFor]); empty for none. */
  val suggestions: List<String> = emptyList(),
  /** The end of the turn the suggestions are for: with another turn ended, they are other suggestions. */
  val suggestionsOf: Long? = null,
  /** [ThreadSession.offers] when the suggestions were made: once it has moved, they are over, and a take of them too. */
  val offers: Long = 0,
  /** What is selected in a file of the thread and goes with its next message; null for none. */
  val selection: j3.ui.files.LiveSelection? = null,
  /** The selections the user pinned for the next message, oldest first. */
  val pinned: List<j3.sessions.SelectionPayload> = emptyList(),
  /** The pieces of other threads that wait in the box, as quoted blocks: they go with the next message, on the user's send. */
  val quotes: List<j3.sessions.ThreadQuote> = emptyList(),
  /** What the box says about blocks that were taken out of it at a send; null for nothing. */
  val quotesNote: String? = null,
  /** The offers of answers whose use could not be written: their cards say so ([j3.sessions.OFFER_NOT_SAVED]). */
  val offersNotSaved: Set<String> = emptySet(),
  /** The card that hands over the conversation of another thread of the project; null when there is none to offer. */
  val continueCard: StartCard? = null,
  /** The thread [continueCard] is about. */
  val continueSource: String? = null,
  /** The prompts of the project that are offered again under the box, each with its card. */
  val recent: List<Pair<StartCard, String>> = emptyList(),
  /** [models] and [efforts] are what the agent listed the last time it ran: its session has not started and listed none. */
  val modelsKept: Boolean = false,
  /** The list came from the adapter of an earlier j3, and the new one comes with the adapter that is not there yet. */
  val modelsOlder: Boolean = false,
  /** What the Model section says while it has no list (part 46); null when it has one. */
  val modelsNote: ModelsNote? = null,
  /** A check of the thread's agent before its start was seen to leave a conversation in its history. */
  val modelsLeaveHistory: Boolean = false,
  /** The pick that the newest list lacks, said over the box before sending; null when there is none. */
  val gonePick: GonePick? = null,
  /** The skills `$` offers: what the setup scan found for the thread's agent in its folder. None for an agent j3 reads no skills of. */
  val skillsOffered: List<j3.setup.SetupSkill> = emptyList(),
  /** j3 can read the skills of the thread's agent: the empty box names `$ skills`. */
  val skillsReader: Boolean = false,
  /** The skills the thread loaded, as the agent names them, in small letters: they stand first in the menu. */
  val usedSkills: Set<String> = emptySet(),
  /** How the thread's agent takes the name of a skill in a message. */
  val skillAgent: j3.setup.AgentKind = j3.setup.AgentKind.OTHER,
  /** For a review thread: what it reviews, and whether that thread is still there. */
  val reviewOf: j3.review.ReviewOf? = null,
  val reviewedThere: Boolean = false,
  /** In a review: what stands under the pointer on `read-only`. */
  val readOnlyTip: String = "",
  /** The threads that this thread's agent started, by id, as they are now: the started card draws their agent and state. */
  val startedThreads: Map<String, StartedThread> = emptyMap(),
  /** For a review thread of a pull request: which one, and the reviewer's last answer, which `Post comment` shows before it posts it. */
  val reviewOfPull: j3.pulls.PullReview? = null,
  val lastAnswer: String? = null,
  /** The thread's live work as its session holds it: the one source of what runs in the background (#79). */
  val live: j3.sessions.LiveWorkState = j3.sessions.LiveWorkState(),
  /** The background commands of the whole thread, also those that a cut hides, in order. */
  val background: List<BackgroundRow> = emptyList(),
  /** The ids of the background tasks that live now, from [live]. Only these are shown as running: see [backgroundRunning]. */
  val followed: Set<String> = emptySet(),
  /** Per background task that is stopping now (#79: an entry of [live] that is STOPPING), the time of its last step. */
  val stopping: Map<String, Long> = emptyMap(),
  /** Saved choices never hold a turn open. */
  val pendingDecisions: List<ThreadDecision> = emptyList(),
  val decisionQuestions: Map<String, String> = emptyMap(),
  /** The questions of the agent that the user has not answered; null for none. [questionsAside]: the key of the last message that the user wrote since. */
  val questions: j3.threads.QuestionSet? = null,
  val questionsAside: String? = null,
  /** The change on GitHub that the user is asked about or that is being made, and the question for the project's board; null for none. */
  val issue: j3.talk.IssueChangeRecord? = null,
  val boardAsk: BoardPickerCardState? = null,
  /** The id of the thread's agent, for the badge of that card. */
  val issueAgent: String = "",
  /** The changes that did not go and can be tried again. */
  val issuesAgain: Set<String> = emptySet(),
  /** All question sets of the thread, by id: an answer names its set. */
  val questionSets: Map<String, j3.threads.QuestionSet> = emptyMap(),
  /** What the thread waits for on GitHub. */
  val waits: List<j3.talk.ThreadWait> = emptyList(),
  /** `Continue` over the box; null while the agent needs none. */
  val continueStrip: ContinueStripState? = null,
) {
  /**
   * Whether the queue, the approval card and the question are drawn with their buttons, and take a press: not while
   * the thread could not be read, since what is shown may not be what the thread holds.
   */
  val takesAnswers: Boolean get() = readProblem == null
}

/** What the tab says when its thread could not be read. */
const val THREAD_NOT_READ = "This thread could not be read. Close the tab and open it again."

/** What the tab says when its thread was read once and could not be read again: what is shown may be out of date. */
const val THREAD_NOT_READ_AGAIN = "This thread could not be read again. What is shown may be out of date, and it takes no answer until it is read."

/** What the tab shows before the thread was first read: the empty ground, no text, nothing to send. */
fun loadingChatState(agentName: String, modes: List<PermissionMode>): ChatState = ChatState(
  title = "", items = emptyList(), blocks = emptyList(), running = false, canSend = false, models = emptyList(), modelId = null,
  agentName = agentName, permissionMode = modes.firstOrNull() ?: PermissionMode.SUPERVISED, permissionModes = modes, efforts = emptyList(), effortId = null,
  loading = true,
)

/** A short mark of what [file] holds: another text has another mark. Read through a small buffer, whatever the size of the file. */
fun textMark(file: Path): String {
  val digest = java.security.MessageDigest.getInstance("SHA-256")
  Files.newInputStream(file).use { input ->
    val buffer = ByteArray(8192)
    while (true) {
      val read = input.read(buffer)
      if (read < 0) break
      digest.update(buffer, 0, read)
    }
  }
  return digest.digest().joinToString("") { "%02x".format(it) }
}

/** What came of a press in the box: whether the message left, and the [problem] of an attachment that kept it. */
class BoxPress(val sent: Boolean, val problem: String? = null)

/** A pasted text as it was read for its chip's View: [text], and whether that is the [whole] of the file. */
class PastedRead(val text: String, val whole: Boolean)

/** A `j3.json` as it was read for the user to change: the [folder] it is in, its [text] (null for no file), and what it declares. */
class CommandsFile(
  val folder: String, val text: String?, val actions: j3.actions.ProjectActions,
  /** The folder as it was when the file was read: a write goes to that folder or nowhere. Null when it could not be told: then nothing is written. */
  val folderId: j3.actions.FolderId? = null,
)

/** What came of attaching some files: the ones taken, what their chips say about them, and why the first refused one was. */
class Attached(val attachments: List<Attachment>, val facts: Map<String, AttachmentFacts>, val refusal: String?)

/**
 * The chat tab without its drawing: turns the store and the session into one [ChatState] and passes the user's
 * actions on. Holds no Compose types, so it is tested without a window.
 */
/** The file work of the cards that comes from outside a tab runs in the order it was asked for: `Stopping` before `Ended`. */
private val CARD_WORK = Dispatchers.IO.limitedParallelism(1)

/** How often a view that shows no `Added …` line looks whether it does now. */
private const val ADDED_LOOK_MS = 30_000L

class ChatViewModel(
  val threadId: String,
  private val store: ThreadStore,
  private val session: ThreadSession,
  private val agentName: String,
  /** The permission modes this thread's agent supports. */
  private val modes: List<PermissionMode>,
  private val scope: CoroutineScope,
  private val comments: ReviewComments = ReviewComments(),
  private val drafts: Drafts = Drafts(),
  /** The names of all agents, for the picker to show beside the thread's own. */
  private val agentNames: List<String> = listOf(agentName),
  /** Every agent a thread can have. The thread's own is looked up here by its id; empty leaves [agentName] and [modes] as given. */
  private val agents: List<AgentDefinition> = emptyList(),
  /** [agents] as they are now: the user can add and remove agents while a thread is open. */
  private val allAgents: () -> List<AgentDefinition> = { agents },
  /** Says something each time the agents changed, so an idle thread shows it. */
  private val agentsChanged: kotlinx.coroutines.flow.Flow<*>? = null,
  /** The project switcher's list as it is now. Must not touch the file system: it is asked for on any thread. */
  private val projects: () -> List<ProjectChoice> = { emptyList() },
  private val worktrees: WorktreeManager = WorktreeManager(),
  /** Called after the thread moved to another project folder, off the UI thread. */
  private val projectChanged: () -> Unit = {},
  /** What j3 keeps about first steps; null for a view that draws none. */
  private val firstSteps: j3.projects.FirstSteps? = null,
  /** The clone that a tab may be about. */
  private val cloneTabs: j3.projects.CloneTabs = j3.projects.CloneTabs(),
  /** What each agent listed the last time it ran; null for a view that shows none of it. */
  private val known: j3.agents.KnownModels? = null,
  /** The checks of the agents' models before their first thread (part 46); null for a view that asks for none. */
  private val checks: j3.agents.ModelChecks? = null,
  /** What is selected in the files of the threads, and what the user pinned of it. */
  private val selections: j3.ui.files.LiveSelections = j3.ui.files.LiveSelections.shared,
  /** The quoted blocks that wait in the boxes of the threads. */
  private val quotes: j3.sessions.ThreadQuotes = j3.sessions.ThreadQuotes.shared,
  /** Reads the skills of an agent for a folder, as the setup scan finds them; null for a view that offers none. Reads the disk: called off the UI thread. */
  private val readSkills: ((agentId: String, folder: String) -> List<j3.setup.SetupSkill>)? = null,
  /** The terminals a card "Run this yourself" runs its command in; null for a view that has none: then a press runs nothing. */
  private val runTerminal: RunTerminal? = null,
  /**
   * Says whether the folder a thread works in holds changes nothing committed, null when that is not known; null
   * for a view that does not ask. Asked once after each turn that ended, off the UI thread, for the suggested next message.
   */
  private val uncommitted: ((workDir: String) -> Boolean?)? = null,
  /** Asks the user the question of a Stop that also stops subagents ([j3.sessions.stopQuestion]). True stops. */
  private val confirmStop: suspend (question: String) -> Boolean = { true },
  /** The sign-ins of the agents that j3 can open in a terminal. */
  private val signIns: j3.settings.SignIns = j3.settings.SignIns(),
  /** Starts the update of an agent whose program is too old. */
  internal val updates: j3.settings.UpdatePresses = j3.settings.UpdatePresses(),
  /** The installs of the agents. */
  private val installs: ThreadInstalls = ThreadInstalls(),
  /** What j3 knows of the agents: a thread without one takes the first that is there. */
  private val agentsThere: AgentsThere = AgentsThere(),
  /** Asks the user before a change of agent, and returns when the question is over. A view that has no window asks nothing, and changes nothing. */
  private val askSwitch: SwitchAsker = SwitchAsker { _, _ -> },
  /** The versions of the agents. Its notices are told when this view opens and closes: a new version is said in a thread that is open. Null for a view that says none. */
  private val versions: ThreadVersions? = null,
) {
  /** The install that the thread shows. */
  private val followed = FollowedInstall(store.get(threadId)?.let { installs.runs.value[j3.agents.gateId(it.agentId)] })

  /** What [uncommitted] said for the turn that ended at the moment and in the folder of its key; null before it said anything. */
  @Volatile private var uncommittedSaid: Pair<String, Boolean?>? = null
  @Volatile private var uncommittedAsked: String? = null
  private val uncommittedLock = Any()

  /** What [uncommitted] said of [thread] after its last turn; null while it is not known. Asks, once for a turn, when it was not asked. */
  private fun uncommittedAfterTurn(thread: J3Thread, running: Boolean): Boolean? {
    val reader = uncommitted ?: return null
    if (running || thread.outcome == null) return null
    val key = "${thread.finishedAt}:${thread.workDir}"
    uncommittedSaid?.takeIf { it.first == key }?.let { return it.second }
    val ask = synchronized(uncommittedLock) { (uncommittedAsked != key).also { if (it) uncommittedAsked = key } }
    if (ask) {
      scope.launch(Dispatchers.IO) {
        val said = runCatching { reader(thread.workDir) }.getOrNull()
        // Only what was asked last is kept, looked at and kept in one step: an older answer that comes later is of a turn before.
        synchronized(uncommittedLock) {
          if (uncommittedAsked != key) return@launch
          uncommittedSaid = key to said
        }
        // Only a yes changes what is shown.
        if (said == true) refresh()
      }
    }
    return null
  }

  private val runCards = j3.threads.RunYourselfCards.of(store)
  private fun runItem(key: String): TranscriptItem.RunYourself? = store.transcript(threadId).firstOrNull { it.key == key } as? TranscriptItem.RunYourself

  /**
   * The agent that asked for a sign-in with [item], as the settings have it now; null for one that is gone or that has no
   * sign-in j3 can open. It is the agent that the notice names, in an older file the one of its turn, and never the
   * agent that the thread has since. An agent the user added that is a catalogue agent is that agent.
   */
  private fun askedSignIn(item: TranscriptItem.Notice): AgentDefinition? {
    val id = item.agentId ?: store.get(threadId)?.let { j3.threads.agentOfItem(store.transcript(threadId), item.key, it) } ?: return null
    // A notice names the agent it was then: an id that leads to another agent since is not that one.
    return signIns.find(id)?.takeIf { (item.agentId == null || it.id == id) && signIns.offered(it.id) }
  }

  /** Whether the line [item] offers the sign-in of the agent that asked. */
  fun canSignIn(item: TranscriptItem.Notice): Boolean = askedSignIn(item) != null

  /** Opens the sign-in of the agent that asked with [item] in a terminal, as Settings › Agents does. j3 reads nothing from it. On the UI thread. */
  fun signIn(item: TranscriptItem.Notice) {
    val agent = askedSignIn(item) ?: return
    signIns.open(agent.id, agent.name)
  }

  /**
   * `Run in terminal`, or `Run again`: the command of the card [key] runs in a new terminal of this thread, in the
   * folder the card names, which must lie in the thread's folder as every terminal's. Only a press of the user
   * comes here. While the command runs a second press does nothing. What the command prints is never logged.
   */
  fun runYourself(key: String): Job = scope.launch(Dispatchers.IO) {
    val terminal = runTerminal ?: return@launch
    val item = runItem(key) ?: return@launch
    if (!runCards.apply(threadId, key, j3.threads.RunEvent.Run(System.currentTimeMillis()))) return@launch
    // What the terminal says comes on any thread, and at any time: the log of the thread is written off the UI
    // thread, and not in the scope of this tab, which may be closed before the command has ended.
    terminal.run(threadId, key, item.command, item.folder, { problem ->
      if (problem != null) afterDrop {
        if (runCards.apply(threadId, key, j3.threads.RunEvent.NotStarted)) {
          store.append(threadId, TranscriptItem.Notice("$key-not-run", "The command was not run: $problem.", isError = true))
        }
      }
    }, {
      // The terminal was closed and the process may still run: the card stops, and offers nothing until the process is gone.
      afterDrop { runCards.apply(threadId, key, j3.threads.RunEvent.Closing) }
    }) { exit, output ->
      // The output is cut and cleaned on the thread that brings it: the work the cards share stays short.
      val tail = j3.threads.runTail(output)
      afterDrop { runCards.apply(threadId, key, j3.threads.RunEvent.Finished(exit, tail)) }
    }
  }

  /**
   * `Send result`: the exit code and the last lines of the card [key] go to the agent as the user's next message,
   * through the gate every message goes through. Only this press sends them. [run] is the number of the run whose
   * result the card showed when it was pressed: the result is read and marked as sent in one step
   * ([j3.threads.RunYourselfCards.takeForSend]), and what is sent is what was marked. A card that has the result
   * of another run by now sends nothing. True when the message was taken: sent, or put in the queue behind a turn
   * that runs, where the user sees it. Reads files: not for the UI thread.
   */
  fun sendRunResult(key: String, run: Int): Boolean {
    val result = runCards.takeForSend(threadId, key, run) ?: return false
    // The message says which card and which run it carries: it may wait in a queue, and leave it unsent.
    // Once it is handed to the session, the session says when it is dropped, and the card is restored there and nowhere else.
    var handed = false
    // A send of j3's making, after a press on the card: it takes the result, and no quoted block of the box.
    if (pressed(j3.threads.runResultMessage(result.command, result.folder, result.exit, result.tail), emptyList(), steer = false, runCard = j3.threads.RunRef(key, result.run), onHanded = { handed = true }, fromBox = false)) return true
    // The message did not get as far as the session: the result is there to send again.
    if (!handed) runCards.apply(threadId, key, j3.threads.RunEvent.NotSent(result.exit, result.tail))
    return false
  }

  /** The press of `Send result`, off the UI thread. */
  fun sendRunResultPressed(key: String, run: Int): Job = scope.launch(Dispatchers.IO) { sendRunResult(key, run) }

  /** What the thread [id] is called, from what is kept in memory; its id when it is gone. */
  fun titleOf(id: String): String = store.get(id)?.title ?: id

  /** `Dismiss`: the card [key] is over. Nothing is sent. */
  fun dismissRun(key: String) {
    scope.launch(Dispatchers.IO) { runCards.apply(threadId, key, j3.threads.RunEvent.Dismiss) }
  }

  /** `Show terminal` of the card [key]. */
  fun showRunTerminal(key: String) {
    runTerminal?.show?.invoke(threadId, key)
  }

  /** The skills that were read for the thread's agent in its folder. */
  private class SkillsRead(val agentId: String, val folder: String, val list: List<j3.setup.SetupSkill>)
  @Volatile private var skillsRead: SkillsRead? = null
  /** The skills are read one at a time: a later reading is never replaced by an earlier one. */
  private val skillsQueue = Dispatchers.IO.limitedParallelism(1)

  /**
   * Reads the skills of the thread's agent again, off the caller's thread: when the tab opens, when the thread has
   * another agent or folder, and each time the menu of `$` comes up. Names and descriptions only.
   */
  fun readSkillsAgain(): Job = scope.launch(skillsQueue) {
    val read = readSkills ?: return@launch
    val thread = store.get(threadId) ?: return@launch
    if (!hasSkillsReader(thread.agentId)) return@launch
    val list = try { read(thread.agentId, thread.workDir) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { emptyList() }
    skillsRead = SkillsRead(thread.agentId, thread.workDir, list)
    refresh()
  }

  /**
   * Reads the review comments that wait, from their file, and promises them to one message. A seam for tests.
   * Above `init`: a start after a clone, which a coroutine of `init` makes, uses it.
   */
  internal var takeComments: () -> j3.review.TakenComments = { j3.review.takePending(comments, threadId) }

  /** The cross of the chip of the selection: it does not go with the next message, until the selection changes. */
  fun dismissSelection() = selections.dismiss(threadId)

  /**
   * What is selected in a file of this thread now, as it would go with a message: for `Send to thread…` on the chip
   * of the live selection. Nothing is taken: the selection stays the one of the next message. Null for none, and
   * for one whose text cannot go, and for a selection that is no longer the one with [key]. Reads the text: not for the UI thread.
   */
  fun liveSelectionText(key: String? = null): String? =
    // The selection whose chip was pressed ([key]), and no other that took its place since the press.
    selections.preview(threadId)?.takeIf { it.text != null && (key == null || it.key == key) }?.let { j3.sessions.withSelections(listOf(it), "") }

  /** The cross of a pinned selection. */
  fun unpinSelection(key: String) = selections.unpin(threadId, key)

  /** What `j3.json` declares for the thread, read for the folder [workDir] the thread worked in then. Off the UI thread. */
  private class Quick(val workDir: String, val scratch: Boolean, val actions: j3.actions.ProjectActions?, val stamp: String?)
  @Volatile private var quick: Quick? = null
  /** What was found the last time the thread's folder was looked for. Off the UI thread. */
  @Volatile private var gone: GoneFolder? = null
  /** The scripts are read one at a time: a later reading is never replaced by an earlier one. */
  private val quickQueue = Dispatchers.IO.limitedParallelism(1)

  /** What the row above an empty thread needs to know about the thread's folder; asked of the file system and git, off the UI thread. */
  private class RowFacts(
    val path: String, val scratch: Boolean, val isRepository: Boolean, val branches: List<String>, val current: String? = null,
    /** Git could not be read: whether the folder is a repository, or whether its checkout is on a branch, is not known. */
    val unread: Boolean = false,
    /** It could not be read because no git is on this computer. */
    val missing: Boolean = false,
    /** Git said that the checkout is on no branch. */
    val detached: Boolean = false,
  )
  @Volatile private var rowFacts: RowFacts? = null

  /** The first prompts of the threads of the project [firstsOf], as they were typed: read off the UI thread ([loadFirsts]). */
  @Volatile private var firsts: Firsts = Firsts(null, emptyList())

  /** The first prompts of the threads of one [project], each with the id of its thread: one value, read as one. */
  private class Firsts(val project: String?, val prompts: List<Pair<String, FirstPrompt>>)

  /** What the agent with this id listed the last time it ran, as far as it was read: off the UI thread ([loadKnown]). */
  @Volatile private var knownNow: KnownOf? = null

  /** What was kept for the agent [agentId] as it was set up with [command] (null for a built-in agent). */
  private class KnownOf(val agentId: String, val command: List<String>?, val known: j3.agents.Known?, val mark: j3.agents.ModelCheckMark? = null,
                        /** The list waits for the adapter that this j3 starts the agent through. */
                        val waitsForAdapter: Boolean = false)

  // The first steps of a project that has had no thread yet. Declared before the listeners below, which read them.
  /** Whether the block is drawn: decided off the UI thread with [rowFacts]. */
  @Volatile private var noThreadYet = false
  /** What j3 found in the folder [lookFor], as far as it has looked. */
  @Volatile private var look: j3.projects.FirstLook? = null
  @Volatile private var lookFor: String? = null
  @Volatile private var addedAt: Long? = null
  @Volatile private var initProblem: String? = null
  private var lookJob: Job? = null
  /** The folder whose finished clone this view has taken: its thread was read again, and started if that was asked. */
  @Volatile private var cloneTaken: String? = null
  /** Changes made in the row happen one at a time, in the order they were asked for. */
  private val rowQueue = Dispatchers.IO.limitedParallelism(1)

  // The thread's files for the `@` menu. Declared before the state below: reading the state looks at them.
  private val fileLock = Any()
  private var fileList: List<String>? = null
  private var filesLoading = false
  private var filesLoadedOnce = false
  /** When the thread's last turn had ended at the time of the last listing; a later end means the files may have changed. */
  private var filesLoadedFor: Long? = null
  private var filesRevision = 0

  // Several things can ask for a refresh at the same moment, on different threads. Reading and publishing is one
  // step, so an older reading can never be published over a newer one and leave the view behind for good.
  // Declared before the listeners below are started: they use it straight away.
  private val refreshLock = Any()

  /** How long a press of `Stop` holds, in milliseconds. A test makes it short. */

  /** How often the view looks whether the time of a press of `Stop` is over, in milliseconds. */
  internal var stopTickMs = 1_000L

  /** How long a box that is drawn waits for the writes of its draft, in milliseconds. A test makes it short. */
  internal var draftWaitMs = DRAFT_WAIT_MS

  // The draft: what was typed last and is not on disk yet, numbered so that writes can be told apart by age.
  private val draftLock = Any()
  private val draftWriteLock = Any()
  private var draftNumber = 0L
  private var draftWritten = 0L
  private var unsavedDraft: Pair<Long, Draft>? = null
  private var draftWriteWaiting = false
  /** The draft this view last read from the disk or handed over to be written; null before either. */
  private var draftSeen: Draft? = null
  /**
   * The number ([DraftWrites.handOver]) of the draft this view last handed over or took, or of the draft on the disk
   * when it last read it. A draft of the thread handed over later, by another view of it, is newer than [draftSeen].
   */
  private var draftMark = 0L
  /** The number the draft in [unsavedDraft] was handed over as: its write carries it. */
  private var unsavedHandover = 0L
  /** The writing the box was last known to hold, and its number: what a press of Send sends. Null when the box has a new one. */
  private var boxSeen: Pair<Long, Draft>? = null
  /** What left the box with a press, until the box says what it holds next; null otherwise. */
  private var leftBox: Draft? = null
  /** The writing that stands for a draft which could not be read; [NO_WRITING] when the last read was good. */
  private var draftUnread = NO_WRITING
  private val pasteNumber = java.util.concurrent.atomic.AtomicInteger()

  /**
   * Every writing of the prompt leaves through here: a press of Send, and a start by itself. Never taken while
   * [draftLock] is held. Declared before the listeners below: the clone's uses it.
   */
  private val gate = SubmitGate { synchronized(draftLock) { draftNumber } }
  // Declared before the listeners below: a start by itself goes through them.
  /** The removals of review comments that are not over. A message waits for them before it takes the comments. */
  private val removals = java.util.concurrent.CopyOnWriteArrayList<Job>()
  /** The tab of this view closed ([closed]). */
  @Volatile private var isClosed = false

  /** First messages that came back and that no box has taken yet. */
  private val backs = java.util.concurrent.CopyOnWriteArrayList<Draft>()

  /** The folder of the clone this view was last told of for its thread: where a press of `Start after clone` is kept. */
  @Volatile private var cloneFolder: String? = null
  private val cloneFolderLock = Any()
  /** Why the start by itself did not happen; null when there is nothing to say. */
  @Volatile private var notStarted: String? = null

  // The first read can load the transcript from its file under the store's lock: not in the constructor, which runs on
  // the UI thread. Until it is done the tab shows its empty ground.
  private val _state = MutableStateFlow(loadingChatState(agentName, modes))
  private fun refresh() = synchronized(refreshLock) {
    _state.value = try {
      val look = StoreLook.of(store, threadId, projects())
      read(look).also { lookRead = look }.also { knowAgent(look.thread) }
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (e: Exception) {
      // The kind of failure only: its message can hold anything.
      com.intellij.openapi.diagnostic.Logger.getInstance(ChatViewModel::class.java).warn("j3 chat: the thread could not be read (${e.javaClass.simpleName})")
      // Read before: what was shown stays, said to be out of date, and nothing on it can be answered. Never read: nothing is shown.
      val before = _state.value
      before.copy(loading = false, readProblem = if (before.loading || before.readProblem == THREAD_NOT_READ) THREAD_NOT_READ else THREAD_NOT_READ_AGAIN, canSend = false, enter = null)
    }
  }
  val state: StateFlow<ChatState> = _state

  /** What the last good [read] took from the store; null before the first one. Written under [refreshLock]. */
  @Volatile private var lookRead: StoreLook? = null

  /** How often [read] was started, also when it failed. For a test to count. */
  @Volatile internal var rebuilds = 0
    private set

  /** Reads again after a change of the store, but only when something [read] takes from the store is another. */
  private fun refreshForStore() {
    // A look that cannot be taken is a change: the read that follows says what went wrong.
    val same = try { StoreLook.of(store, threadId, projects()).sameAs(lookRead) } catch (_: Exception) { false }
    // A read that failed is tried again at any change: the look of the last good read says nothing about it.
    if (!same || _state.value.readProblem != null) refresh()
  }

  /**
   * Looks whether the folder the thread works in is there: when the tab opens and every two seconds. On [quickQueue]
   * only. A folder that is gone is said in the tab, with what can be done.
   */
  private fun checkFolder() {
    val thread = store.get(threadId) ?: return
    // A folder that a clone is making, or failed to make, is not one that went: the tab says what the clone does.
    if (cloneOf(thread.projectPath) != null) {
      if (gone != null) { gone = null; refresh() }
      return
    }
    val found = runCatching {
      val exists = Files.isDirectory(Path.of(thread.workDir))
      val branch = thread.branch
      val worktree = thread.worktreePath != null
      val repository = exists || !worktree || (Files.isDirectory(Path.of(thread.projectPath)) && worktrees.isRepository(thread.projectPath))
      val branchThere = !exists && worktree && repository && branch != null && worktrees.branchExists(thread.projectPath, branch)
      goneFolder(thread.workDir, worktree, exists, branch, branchThere, thread.state == ThreadState.SETTLED, repository)
    }.getOrNull()
    if (found != gone) {
      gone = found
      refresh()
    }
  }

  /**
   * Makes the thread's worktree again from its branch, after its folder was deleted outside j3: see
   * [WorktreeManager.recreate]. Returns why it was not made, or null when it was.
   */
  suspend fun recreateFolder(): String? = withContext(quickQueue) {
    val thread = store.get(threadId) ?: return@withContext "The thread is gone."
    val path = thread.worktreePath
    val branch = thread.branch
    if (path == null || branch == null) return@withContext "This thread has no worktree of its own."
    val problem = try {
      worktrees.recreate(thread.projectPath, path, branch)
      session.filesChanged(path)
      null
    }
    catch (e: Exception) {
      e.message ?: "The folder could not be made."
    }
    checkFolder()
    loadQuick()
    problem
  }

  /** Reads the thread's `j3.json` again, off the caller's thread: when the tab opens, when it gets the focus, and after the file was written. */
  fun reloadQuick(): Job = scope.launch(quickQueue) {
    checkFolder()
    loadQuick()
  }

  /** One reading, on [quickQueue] only. A thread that moved to another folder while it was read is read again. */
  private fun loadQuick() {
    repeat(3) {
      val thread = store.get(threadId) ?: return
      val scratch = Scratch.isScratch(thread.projectPath)
      // The stamp is taken before the file is read: a change after it is seen at the next look.
      val stamp = if (scratch) null else runCatching { commandsStamp(thread) }.getOrNull()
      quick = Quick(thread.workDir, scratch, if (scratch) null else runCatching { readCommands(thread).actions }.getOrNull(), stamp)
      refresh()
      if (store.get(threadId)?.workDir == thread.workDir) return
    }
  }

  private fun commandsFolderOf(thread: J3Thread): String {
    fun has(folder: String?) = folder != null && Files.isRegularFile(Path.of(folder, j3.actions.ProjectActions.FILE_NAME))
    return commandsFolder(thread.projectPath, thread.worktreePath, has(thread.worktreePath), has(thread.projectPath))
  }

  /** Which file the thread's commands are in and what it holds. Another stamp means it changed. */
  private fun commandsStamp(thread: J3Thread): String {
    val folder = commandsFolderOf(thread)
    val file = Path.of(folder, j3.actions.ProjectActions.FILE_NAME)
    if (!Files.isRegularFile(file)) return "$folder:none"
    // The text itself: a change that keeps the size and the date is a change.
    // A file too large to be a list of commands is not read through every two seconds: it goes by its size and date.
    val size = Files.size(file)
    return if (size > j3.actions.ProjectActions.MAX_BYTES) "$folder:large:$size:${Files.getLastModifiedTime(file).toMillis()}" else "$folder:text:" + textMark(file)
  }

  private fun readCommands(thread: J3Thread): CommandsFile {
    val folder = commandsFolderOf(thread)
    // Which folder it is, before the file is read and again after it: the text is then that folder's.
    val id = j3.actions.folderId(folder)
    val file = (id?.real ?: Path.of(folder)).resolve(j3.actions.ProjectActions.FILE_NAME)
    // Read once: what is shown to the user and what is compared at the time of writing is the same text.
    val text = if (Files.isRegularFile(file)) j3.actions.ProjectActions.readBounded(file) else null
    return CommandsFile(folder, text, if (text == null) j3.actions.ProjectActions.load(folder) else j3.actions.ProjectActions.parse(text),
                        folderId = id?.takeIf { it == j3.actions.folderId(folder) })
  }

  /** The thread's `j3.json` as it is now, for a dialog that changes it. Null for a thread with no project. Reads a file. */
  suspend fun commandsFile(): CommandsFile? = withContext(Dispatchers.IO) {
    val thread = store.get(threadId) ?: return@withContext null
    if (Scratch.isScratch(thread.projectPath)) null else readCommands(thread)
  }

  /**
   * Adds a script to the `j3.json` that [file] was read from. Returns why it was not added, or null when it was. The
   * buttons are read again either way.
   */
  suspend fun addQuickAction(file: CommandsFile, name: String, command: String): String? {
    val refusal = if (file.folderId == null) "j3.json could not be read, so it was not written."
                  else withContext(Dispatchers.IO) { j3.actions.ProjectActions.add(file.folder, name, command, file.text, file.folderId) }
    reloadQuick().join()
    return refusal
  }

  /**
   * Answers the request [seen] with its one-time allow, for a press of Enter. The view may be a moment behind: the
   * thread is looked at again as it is now, and nothing is answered unless [seen] is still the one request Enter is
   * for, in the revision that was drawn. Another request or a question that arrived meanwhile leaves it to the
   * buttons. Returns whether the press was taken for the request. The store is asked off the caller's thread.
   */
  fun approveByEnter(seen: EnterApproval): Boolean {
    if (!_state.value.takesAnswers) return false
    // What the view shows now, read from the state it was given: no question to the store on the UI thread.
    if (_state.value.enter != seen) return false
    // The composer can lag behind the pending comments and quotes.
    if (comments.pending(threadId).isNotEmpty() || quotes.of(threadId).isNotEmpty()) return false
    // So is a long paste that is still being made into a file: Enter is for the message it belongs to.
    if (pastePending) return false
    scope.launch {
      val thread = store.get(threadId) ?: return@launch
      val running = thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING
      val items = visibleItems(store.transcript(threadId))
      if (openRequests(items, running, openQuestion(items, running) != null, thread.permissionMode).enter != seen) return@launch
      session.answer(seen.key, seen.choiceId, seen.revision)
    }
    return true
  }

  /** Long pastes that are being made into files: not in the box yet, as text or as a chip. */
  private val pendingPastes = java.util.concurrent.CopyOnWriteArrayList<String>()

  /** A long paste is on its way into the box: a message sent now would go without it. */
  val pastePending: Boolean get() = pendingPastes.isNotEmpty()

  /** A long paste was taken out of the clipboard and is being made into a file: until [pasteSettled] it is nowhere but here. */
  fun pastePending(text: String) {
    pendingPastes += text
  }

  /** The paste [text] is in the box now, as a chip or as text. */
  fun pasteSettled(text: String) {
    pendingPastes.remove(text)
  }

  /** Runs [work] for the tab, for as long as the tab is open. */
  fun launch(work: suspend () -> Unit): Job = scope.launch { work() }

  /**
   * Sends [text] together with the review comments collected so far; comments alone are enough to send. While a turn
   * is running the message waits behind it. True also when this writing of the box left by itself a moment before:
   * it is sent, and not a second time. Reads the thread and the review comments: not for the UI thread, which has
   * [sendFromBox].
   */
  fun send(text: String, attachments: List<Attachment> = emptyList()): Boolean = pressed(text, attachments, steer = false)

  /**
   * Hands [text] to the agent now, into the turn it is in, with the review comments collected so far. If the agent
   * does not take it (no turn running any more, an agent that cannot be steered), it is sent as [send] would. Not for
   * the UI thread, as [send].
   */
  fun steer(text: String, attachments: List<Attachment> = emptyList()): Boolean = pressed(text, attachments, steer = true)

  private fun pressed(
    text: String, attachments: List<Attachment>, steer: Boolean, seen: Long = boxWriting(Draft(text, attachments)), runCard: j3.threads.RunRef? = null, onHanded: () -> Unit = {},
    /** The message box's own send: only that takes the quoted blocks that wait in the box. */
    fromBox: Boolean = true,
    /** The agent that the user saw at the press, by the number of the last change of agent. */
    pressedAt: Long = session.changeMark,
    /** The quoted blocks that stood in the box at the press, by their names; null for those of the moment in which the message leaves. */
    quotesAtPress: Set<String>? = null,
    /** The message is a suggestion that the user took and did not change. */
    take: j3.sessions.SuggestionTake? = null,
    /** What of the text the user wrote; null when that is not known, and for what j3 made. */
    typed: String? = null,
  ): Boolean =
    when (deliver(text, attachments, steer, seen, byItself = false, runCard = runCard, onHanded = onHanded, fromBox = fromBox, pressedAt = pressedAt, quotesAtPress = quotesAtPress, take = take, typed = typed)) {
      Passed.SENT -> true
      Passed.ALREADY_SENT -> {
        // The caller empties the box: what is typed next is a new writing, also the same words. Until it does, the box
        // still holds what left ([leftBox] stays).
        synchronized(draftLock) { boxSeen = null }
        true
      }
      Passed.NOT_CURRENT -> {
        // The box holds something this view was not told: the next press sends it as a new writing.
        synchronized(draftLock) { boxSeen = null }
        false
      }
      Passed.NOTHING, Passed.CLOSED -> false
    }

  /**
   * Which writing [inBox] is: the one the box was last known to hold, or a new one when the box moved on and this
   * view was not told yet. The box tells of a change a moment after it. [draft]: it is the user's own, and is kept.
   */
  private fun boxWriting(inBox: Draft, draft: Boolean = true): Long = synchronized(draftLock) {
    boxSeen?.takeIf { it.second == inBox }?.first ?: (++draftNumber).also { number ->
      boxSeen = number to inBox
      // Not noted as seen on the disk: a press that never reaches the gate leaves these words to be written when the box goes.
      // A write that waits carries this writing.
      if (unsavedDraft != null && draft) {
        unsavedDraft = number to inBox
        unsavedHandover = DraftWrites.handedOver(threadId, inBox)
      }
    }
  }

  /** What the user does with the note about a limit happens in the order it was pressed, off the caller's thread. */
  private val limitActions = Dispatchers.IO.limitedParallelism(1)

  /**
   * Passes the writing [seen] of the prompt through the [gate]. [byItself] is a start nobody pressed for. [admit] is
   * asked in the gate, before anything is handed over.
   */
  private fun deliver(
    text: String, attachments: List<Attachment>, steer: Boolean, seen: Long, byItself: Boolean, runCard: j3.threads.RunRef? = null, onHanded: () -> Unit = {}, admit: () -> Boolean = { true },
    /** False for a send that is not the box's own (the result of a card): the quoted blocks stay in the box. A start nobody pressed for ([byItself]) takes none either. */
    fromBox: Boolean = true,
    /** See [pressed]; null for a start that nobody pressed for. */
    pressedAt: Long? = null,
    /** See [pressed]. */
    quotesAtPress: Set<String>? = null, take: j3.sessions.SuggestionTake? = null, typed: String? = null,
  ): Passed {
    // A thread that could not be read takes no message: the user has not seen what it holds.
    if (_state.value.readProblem != null) return Passed.NOTHING
    // A thread whose agent is gone takes no message: nobody would answer.
    if (missingAgentNow() || noAgentNow()) return Passed.NOTHING
    // A thread whose folder a clone is still making takes none: there is no folder to start the agent in.
    if (store.get(threadId)?.let { cloneOf(it.projectPath) } != null) return Passed.NOTHING
    // A settled or deleted thread takes none either: the caller keeps what was typed, and nothing is cleared.
    if (store.get(threadId).let { it == null || it.state == ThreadState.SETTLED }) return Passed.NOTHING
    // A comment the user took out a moment ago is not taken: its removal is over first. Never on the UI thread.
    removals.toList().let { waiting -> if (waiting.isNotEmpty()) kotlinx.coroutines.runBlocking { waiting.forEach { it.join() } } }
    // The comments that wait go with the message. Their file is read here, before the gate, for a steered message too.
    val taken = takeComments()
    var handed = false
    val afterwards = ArrayList<() -> Unit>()
    // What is selected in the files of this thread, taken in the gate with the message and given back when it does not go.
    val picked = java.util.concurrent.atomic.AtomicReference<j3.ui.files.TakenSelections?>(null)
    // The quoted blocks of the box, taken in the gate with the message and given back with the selections.
    val quoted = java.util.concurrent.atomic.AtomicReference<List<j3.sessions.ThreadQuote>>(emptyList())
    // A block that comes back is looked at again: the thread may be of another project by now.
    val unpick = {
      picked.getAndSet(null)?.let { selections.giveBack(threadId, it) }
      val project = store.get(threadId)?.projectPath
      quotes.giveBack(threadId, quoted.getAndSet(emptyList())) { project != null && j3.sessions.ofSameProject(it.fromProject, project) }
    }
    // The folder the thread works in as the selections are taken: the session sends them only to a thread that is still there.
    var pickedIn: String? = null
    val passed = try {
      beforeSubmit?.invoke()
      gate.submit(seen) {
        whileSubmitting?.invoke()
        if (!admit()) false
        // A suggestion is for the end of a turn: with a turn to steer it is over, and without one it is an ordinary message.
        else if (steer && take == null) {
          handed = true
          if (j3.sessions.takesSelection(text)) picked.set(selections.take(threadId, store.get(threadId)?.workDir.also { pickedIn = it }).also(::sayDropped))
          if (fromBox && j3.sessions.takesSelection(text)) quoted.set(takeQuotes(quotesAtPress))
          // Handed to the session in the gate: a tab that closes after this has sent it, and one that closed before sends
          // nothing. The session asks the agent and waits for its answer on its own.
          val press = Press(pressLimitMs)
          val sent = j3.review.sendTaken(session, comments, threadId, taken, text, attachments, steer = true, later = { afterwards += it },
                                         selections = picked.get()?.payloads.orEmpty(), dropped = unpick, selectionsFolder = pickedIn, quotes = quoted.get(), pressedAt = pressedAt, typed = typed,
                                         notStarted = { _, whole -> press.comesBack(); unpick(); cameBack(Draft(whole ?: text, attachments), firstStepsWent = false) })
          afterHanded?.invoke()
          // The box is emptied by whoever called; what was typed is the session's from here on and no longer a draft.
          press.ends { if (sent != j3.review.Sent.NOTHING) clearDraft() else unpick() }
          sent != j3.review.Sent.NOTHING
        }
        else {
          handed = true
          onHanded()
          // A start nobody pressed for takes no selection with it, and neither does a command of the agent.
          if (!byItself && j3.sessions.takesSelection(text)) picked.set(selections.take(threadId, store.get(threadId)?.workDir.also { pickedIn = it }).also(::sayDropped))
          // A start nobody pressed for takes no quoted block either: a block goes on the user's own send.
          if (fromBox && !byItself && j3.sessions.takesSelection(text)) quoted.set(takeQuotes(quotesAtPress))
          handOver(text, attachments, taken, seen, byItself, picked.get()?.payloads.orEmpty(), pickedIn, unpick, runCard, quoted.get(), pressedAt, take, typed) { afterwards += it }.also { if (!it) unpick() }
        }.also { sent ->
          // In the gate: a box that goes away before it was emptied still holds this, and it is not a draft again ([closeDraft]).
          if (sent) synchronized(draftLock) { leftBox = Draft(text, attachments) }
        }
      }
    }
    finally {
      // Not handed over: the comments wait for the next message.
      if (!handed) j3.review.giveBack(comments, taken)
    }
    afterwards.forEach { it() }
    return passed
  }

  /** Save the answer without sending a prompt or changing how the agent can act. */
  internal suspend fun answerDecision(decision: ThreadDecision, answer: String?): Boolean = withContext(Dispatchers.IO) {
    val state = _state.value
    if (!state.takesAnswers || state.settled || decision !in state.pendingDecisions) return@withContext false
    try {
      store.answerDecision(threadId, decision, answer, System.currentTimeMillis())
    }
    catch (e: Exception) {
      com.intellij.diagnostic.rethrowControlFlowException(e)
      false
    }
  }

  /**
   * `Send answers` of [set], or with null [answers] `Dismiss`. Answers go to the agent at once, or start its next turn; a dismissal goes
   * with the next message. False when nothing was saved: the picks stay.
   */
  internal suspend fun answerQuestions(set: j3.threads.QuestionSet, answers: List<j3.threads.QuestionAnswer>?): Boolean = withContext(Dispatchers.IO) {
    val state = _state.value
    if (!state.takesAnswers || state.settled || set.id != state.questions?.id) return@withContext false
    try {
      val now = System.currentTimeMillis()
      if (answers == null) j3.talk.dismissQuestionSet(store, threadId, set, now)
      else j3.talk.answerQuestionSet(store, threadId, set, answers, now).also { if (it) session.drainDurableMessages() }
    }
    catch (e: Exception) {
      com.intellij.diagnostic.rethrowControlFlowException(e)
      false
    }
  }

  /** Where the project of [thread] is on GitHub, as the changes of the thread say it; else the folder's name. */
  private fun boardRepo(thread: J3Thread): String = thread.issueChanges.lastOrNull()?.repo ?: talk()?.repoFor(thread) ?: j3.talk.projectName(thread.projectPath)

  /** A press on the card or the line of the change [id] on GitHub. It ends when GitHub answered; the press goes on when the tab is closed. */
  internal suspend fun pressIssue(id: String, action: j3.talk.IssueCardAction) = deskWork { it.press(threadId, id, action) }

  internal suspend fun pickBoard(board: j3.talk.GitHubBoardOption?) = deskWork { it.pick(threadId, board) }

  internal suspend fun boardLater() = deskWork { it.later(threadId) }

  /** `Look again` and `Pick a board`: j3 asks GitHub for the boards. */
  internal suspend fun lookForBoards() = deskWork { if (store.get(threadId)?.boardAsk != null) it.lookAgain(threadId) else it.askForBoard(threadId) }

  private suspend fun deskWork(work: (j3.talk.IssueDesk) -> Unit) = scope.launch(Dispatchers.IO) {
    val desk = desk ?: talk()?.issueDesk ?: return@launch
    try { work(desk) }
    catch (e: Exception) {
      com.intellij.diagnostic.rethrowControlFlowException(e)
      com.intellij.openapi.diagnostic.Logger.getInstance(ChatViewModel::class.java).warn("j3: a press on a card of GitHub was not carried out (${e.javaClass.simpleName})")
    }
  }.join()

  /** For a test: the desk of no app. */
  internal var desk: j3.talk.IssueDesk? = null

  /** `Stop waiting` for the wait [id]. */
  internal fun stopWaiting(id: String): Job = scope.launch(Dispatchers.IO) { j3.talk.stopWait(store, threadId, id, System.currentTimeMillis(), byUser = true) }

  /** `Continue` over the box. */
  internal fun continueAgent(): Job = scope.launch(Dispatchers.IO) { session.continueFromHold() }

  /** The folder of this thread's project, for a new thread beside it; null for a thread with no project. */
  fun projectOfThread(): String? = store.get(threadId)?.projectPath?.takeIf { !Scratch.isScratch(it) }

  /** What this thread's project is called; null for a thread with no project. */
  fun projectName(): String? = projectOfThread()?.trimEnd('/')?.substringAfterLast('/')

  /**
   * `Send answer back`: puts the answer of the offer [key] into this thread's message box as a quoted block, and
   * the offer is used. Nothing is sent. `Dismiss` ([dismissOffer]) ends the offer with nothing. Either only once:
   * an offer that is no longer open does nothing. They write the thread's log: off the caller's thread.
   */
  fun sendAnswerBack(key: String): Job = scope.launch(Dispatchers.IO) { settleOffer(key, used = true) }

  fun dismissOffer(key: String): Job = scope.launch(Dispatchers.IO) { settleOffer(key, used = false) }

  /** `Dismiss` ([dismissed]) or `Undo` on the finding [index] of the second opinion [key]: the agent hears of it with the user's next message. */
  fun dismissFinding(key: String, index: Int, dismissed: Boolean): Job = scope.launch(Dispatchers.IO) { j3.sessions.ThreadSessions.getInstance().opinions.dismiss(threadId, key, index, dismissed) }

  /** The user's press on the sender's card [key] of j3's messaging tools: `Send once` ([send]) or `Deny`. */
  fun answerTalk(key: String, send: Boolean): Job = scope.launch(Dispatchers.IO) { talk()?.answerAsk(threadId, key, send) }

  /** The user's press on the start card [key]: `Start` ([start]) or `Don't start`. */
  fun answerStart(key: String, start: Boolean): Job = scope.launch(Dispatchers.IO) { talk()?.answerStart(threadId, key, start) }

  /** `Continue` on the paused notice [key]: the user's word that the two threads may go on. */
  fun continueTalk(key: String): Job = scope.launch(Dispatchers.IO) { talk()?.continueTalk(threadId, key) }

  /** The app's messaging tools; null where there is no app (a test of the view). */
  private fun talk(): j3.talk.TalkService? = try { j3.sessions.ThreadSessions.getInstance().talk } catch (_: Exception) { null }

  internal fun settleOffer(key: String, used: Boolean): Boolean {
    val said = j3.sessions.settleOfferSaid(store, quotes, threadId, key, used)
    // The card says that its press was not written, until a press is.
    val changed = if (said == j3.sessions.OfferSettled.NOT_SAVED) offersNotSaved.add(key) else offersNotSaved.remove(key)
    if (changed) refresh()
    return said == j3.sessions.OfferSettled.DONE
  }

  /** The offers whose last press could not be written. */
  private val offersNotSaved: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

  /**
   * The quoted blocks of the box, for a message that leaves now: those made in the project this thread is of at
   * this moment. One of another project is taken out, and the box says so ([j3.sessions.QUOTE_OTHER_PROJECT]).
   */
  private fun takeQuotes(only: Set<String>?): List<j3.sessions.ThreadQuote> {
    val project = store.get(threadId)?.projectPath
    return quotes.take(threadId, only) { project != null && j3.sessions.ofSameProject(it.fromProject, project) }
  }

  /** The press of `×` on a quoted block of the box: it goes with no message. */
  fun removeQuote(id: String) = quotes.remove(threadId, id)

  /** Whom a piece of this thread can be sent to ([j3.sessions.sendTargets]). Reads what is kept in memory. */
  fun sendTargets(): List<j3.sessions.SendTarget> = store.get(threadId)?.let { j3.sessions.sendTargets(j3.projects.shownThreads(store.list()), it) }.orEmpty()

  /**
   * `Send to thread…` and `Ask another thread…`: puts [text], a piece of this thread that stands at the item
   * [itemKey], into the message box of the thread [target] as a quoted block. Nothing is sent: the block waits
   * there for the user's own send. With [ask], the answer of that thread's next turn is offered back here. False
   * when the box of that thread is full, that thread is of another project, or it or the piece is gone. Not for the UI thread.
   */
  fun sendTo(target: String, text: String, itemKey: String?, ask: Boolean = false): Boolean = j3.sessions.sendPiece(store, quotes, threadId, target, text, itemKey, ask)

  /** Says in the thread which pins did not go with the message, by the names of their files: their file is another one by now. */
  private fun sayDropped(taken: j3.ui.files.TakenSelections) {
    j3.ui.files.pinsDropped(taken.dropped)?.let { store.append(threadId, TranscriptItem.Notice("pin-${System.nanoTime()}", it, isError = false)) }
  }

  /**
   * [send] or [steer] for the box, which is on the UI thread. Which writing leaves is said at the press, on the
   * caller's thread. The thread and the review comments are read off it, before the gate. Words typed meanwhile
   * make the press one of a writing the box no longer holds: nothing leaves, and the next press sends them.
   */
  suspend fun sendFromBox(text: String, attachments: List<Attachment> = emptyList(), steer: Boolean = false): Boolean = pressFromBox(text, attachments, steer).sent

  /** The user is done with the suggestions after the reply [number], in this box and in every other of the thread. */
  fun suggestionsDone(number: Long) = session.suggestionsDone(number)

  /** The user took the suggestion [text] into the box. */
  fun suggestionTaken(text: String) = session.suggestionTaken(text)

  /** The message box [key] of a window is as [view] says; null when it is gone. */
  fun boxSeen(key: Any, view: j3.sessions.BoxView?) = session.boxSeen(key, view)

  /** The blocks that wait in the box now, by their ids. */
  fun quoteIds(): Set<String> = quotes.of(threadId).mapTo(HashSet()) { it.id }

  /**
   * A press of Send or Steer in the box. [text] and [attachments] are what the box held at the press: which writing
   * that is, is said then, on the caller's thread. The files are looked at once more off it, before anything leaves:
   * one may have gone or grown. What is typed or taken out meanwhile is another writing, and this one does not leave.
   * [take]: the text is a suggestion that the user did not change; it is refused, and said so in it, once its moment is over.
   * [typed]: what of it the user wrote, when that is known.
   * [quoted]: the blocks that the box held at the press ([quoteIds]). One that is added later is for the next message.
   */
  suspend fun pressFromBox(text: String, attachments: List<Attachment> = emptyList(), steer: Boolean = false, quoted: Set<String> = quoteIds(), take: j3.sessions.SuggestionTake? = null, typed: String? = null): BoxPress {
    val seen = boxWriting(Draft(text, attachments), draft = take == null)
    // The files are looked at after this: the user can change the agent meanwhile, and the message was not for that one.
    val pressedAt = session.changeMark
    return withContext(Dispatchers.IO) {
      val problem = if (attachments.isEmpty()) null else firstProblem(attachments)
      if (problem != null) BoxPress(sent = false, problem = problem) else BoxPress(pressed(text, attachments, steer, seen, pressedAt = pressedAt, quotesAtPress = quoted, take = take, typed = typed))
    }
  }

  /** The box was emptied for a message that left: what it holds next is a new writing, also the same words. */
  fun boxEmptied() {
    synchronized(draftLock) {
      boxSeen = null
      leftBox = null
    }
  }

  /**
   * Runs the file work of a card "Run this yourself" that does not come from a press in this tab: a message that
   * leaves the queue gives the card its result back, and a terminal says that a command stops or has ended. It is
   * written to the thread's log off the thread that said so, one piece after the other, and not in the scope of
   * this tab: the queue and the command outlive it. A seam for tests.
   */
  @OptIn(DelicateCoroutinesApi::class)
  internal var afterDrop: (() -> Unit) -> Unit = { work -> kotlinx.coroutines.GlobalScope.launch(CARD_WORK) { work() } }

  /** For tests: runs before files are looked at that the user attaches. */
  internal var beforeAttach: (() -> Unit)? = null

  /** For tests: runs after a message was checked and before it reaches the gate. */
  internal var beforeSubmit: (() -> Unit)? = null

  /** For tests: runs in the gate, before the message is handed over. */
  internal var whileSubmitting: (() -> Unit)? = null

  /**
   * A press that hands a message to the session. The message can come back before the press is over: then it waits, so
   * that the press does not clear the draft that has the message again. A press that takes longer than [limitMs] does
   * not clear it any more.
   */
  private class Press(private val limitMs: Long) {
    private val by = Thread.currentThread()
    private val over = java.util.concurrent.CountDownLatch(1)
    private var cameBack = false

    /** The press is over: [clear] clears what was typed, unless the message is back by now. */
    fun ends(clear: () -> Unit) {
      synchronized(this) { if (!cameBack) clear() }
      over.countDown()
    }

    /** The message comes back. */
    fun comesBack() {
      if (Thread.currentThread() !== by) over.await(limitMs, java.util.concurrent.TimeUnit.MILLISECONDS)
      synchronized(this) { cameBack = true }
    }
  }

  /** How long a message that comes back waits for the end of the press that sent it, in milliseconds. */
  @Volatile internal var pressLimitMs = 5_000L

  /** For tests: runs after the session has the message, and before what was typed is no draft any more. */
  internal var afterHanded: (() -> Unit)? = null

  private fun missingAgentNow(): Boolean {
    val agents = allAgents()
    return agents.isNotEmpty() && store.get(threadId)?.let { thread -> agents.none { it.id == thread.agentId } } == true
  }

  /**
   * Hands the message to the session, in the gate. False when the session took nothing: the thread was settled or
   * deleted in this moment, and what was typed is the caller's to keep. File work goes to [later].
   */
  private fun handOver(
    text: String, attachments: List<Attachment>, taken: j3.review.TakenComments, seen: Long, byItself: Boolean,
    picked: List<j3.sessions.SelectionPayload>, pickedIn: String?, unpick: () -> Unit, runCard: j3.threads.RunRef? = null,
    quoted: List<j3.sessions.ThreadQuote> = emptyList(), pressedAt: Long? = null, take: j3.sessions.SuggestionTake? = null, typed: String? = null, later: (() -> Unit) -> Unit,
  ): Boolean {
    // A message that did not start the thread, or the agent the user changed to, comes back: to the draft, and to the box when there is one.
    // Asked before the message is handed over: it can come back at any moment after that.
    val firstOfProject = noThreadYet
    // A message that carries the result of a card and never reaches the agent, whoever drops it: the card has its result again.
    // The restore writes the thread's log: never on the thread that dropped the message, which is the UI thread for Edit and Remove.
    // Once for a message: the session can say twice that it did not go (a first message that did not start, and then the drop).
    val restored = java.util.concurrent.atomic.AtomicBoolean()
    val back = { unpick(); runCard?.let { from -> if (restored.compareAndSet(false, true)) afterDrop { runCards.leftQueue(threadId, from.card, from.run) } }; Unit }
    val press = Press(pressLimitMs)
    val sent = j3.review.sendTaken(session, comments, threadId, taken, text, attachments, later = later, selections = picked, dropped = back, selectionsFolder = pickedIn, runCard = runCard, quotes = quoted, pressedAt = pressedAt, take = take, typed = typed,
                                   notStarted = { _, whole -> press.comesBack(); back(); cameBack(Draft(whole ?: text, attachments), firstOfProject) })
    afterHanded?.invoke()
    // The session has the message from here on; what was typed is no longer a draft. After a message that left by
    // itself, only the writing that was sent is cleared: words typed while it left stay.
    press.ends { if (sent == j3.review.Sent.STARTED || sent == j3.review.Sent.WAITING) { if (byItself) clearDraftIf(seen) else clearDraft() } }
    // The project has its first thread: the first steps go, for good.
    if (sent != j3.review.Sent.NOTHING && noThreadYet) {
      noThreadYet = false
      lookJob?.cancel()
      val key = store.get(threadId)?.projectPath?.trimEnd('/')?.ifEmpty { "/" }
      if (key != null && firstSteps != null) scope.launch(Dispatchers.IO) { firstSteps.markStarted(key) }
    }
    return sent != j3.review.Sent.NOTHING
  }


  /**
   * The message [back] did not start the thread, or the agent that the user changed to. It is the draft again, in front of what was typed since, on
   * the disk before this returns: a tab that is closed finds it when it opens. A box that is drawn takes it too.
   * [firstStepsWent]: the first steps of the project went with the press, and are decided again.
   */
  @OptIn(DelicateCoroutinesApi::class)
  private fun cameBack(back: Draft, firstStepsWent: Boolean) {
    // The project has no thread that started after all. One that did start meanwhile is found and noted again.
    // Not in the scope of the tab: it is over when the tab closed.
    if (firstStepsWent && firstSteps != null) GlobalScope.launch(Dispatchers.IO) {
      store.get(threadId)?.projectPath?.trimEnd('/')?.ifEmpty { "/" }?.let { firstSteps.forgetStarted(it) }
    }
    if (isClosed) {
      // The tab of this view is gone, and what it knew of the draft is old: the message goes in front of the draft
      // that is on the disk now, and to any box of the thread that is drawn. A write of the draft that is on its way
      // is waited for: it would replace what is written here. A box that goes away later keeps the message ([closeDraft]).
      backs += back
      kotlinx.coroutines.runBlocking { DraftWrites.await(threadId) }
      synchronized(draftWriteLock) {
        val onDisk = DraftWrites.written(threadId)
        val read = drafts.readChecked(threadId) ?: Draft()
        // The box can go away in this moment and take the message with it ([closeDraft]): it is in that draft then.
        val merged = synchronized(draftLock) {
          if (backs.none { it === back }) null
          // A draft another view handed over that is not on the disk yet is newer than the disk's.
          else DraftWrites.handOver(threadId) { newest -> backInBox(newest?.takeIf { it.first > onDisk }?.second ?: read, back) }
        }
        merged?.let { (handover, draft) -> DraftWrites.writeInOrder(threadId, handover) { store.ifExists(threadId) { drafts.write(threadId, draft.text, draft.attachments) } } }
      }
      // The write of the box that took it: the message is on the disk before it leaves the chat.
      kotlinx.coroutines.runBlocking { DraftWrites.await(threadId) }
      ComposerRequests.back(threadId, back)
      return
    }
    val (number, merged, handover) = synchronized(draftLock) {
      val own = unsavedDraft?.second ?: boxSeen?.takeIf { it.first == draftNumber }?.second ?: draftSeen ?: Draft()
      val mark = draftMark
      // A draft that another view of the thread handed over since is newer than anything this view knows.
      val (handover, merged) = DraftWrites.handOver(threadId) { newest -> backInBox(newest?.takeIf { it.first > mark }?.second ?: own, back) }!!
      unsavedDraft = null
      draftSeen = merged
      draftMark = handover
      leftBox = null
      boxSeen = null
      // In one step with the draft: a box that closes now finds the message in both, or in neither ([closeDraft]).
      backs += back
      Triple(++draftNumber, merged, handover)
    }
    writeDraft(number, merged, handover)
    ComposerRequests.back(threadId, back, owner = this)
    if (firstStepsWent && firstSteps != null) scope.launch(rowQueue) {
      decideFirstSteps()
      refresh()
    }
  }

  /** The box holds the message [back] that came back to it. */
  fun backTaken(back: Draft) {
    backs.remove(back)
  }

  /** The text left in this thread's box the last time; empty when there is none. Reads a file: not for the UI thread. */
  fun draft(): String = fullDraft().text

  /** What was left in this thread's box the last time, attachments included. Reads a file: not for the UI thread. */
  fun fullDraft(): Draft {
    // Restore any steered messages held while a plan, approval, or question waited before an earlier close or kill.
    j3.sessions.HeldSteers.shared.restore(store, threadId, drafts, comments, quotes, keepIds = session.heldOnDiskIds())
    // Taken before the read: the disk holds this draft or a newer one.
    val onDisk = DraftWrites.written(threadId)
    val read = drafts.readChecked(threadId)
    // A draft that a view handed over and that is not on the disk yet is newer than the disk's: a write of it is on
    // its way, or stalls. That is the draft, a file taken out in it included.
    val handed = DraftWrites.newerThan(threadId, onDisk)
    return if (handed != null) took(handed.second, handed.first, readable = true) else took(read ?: Draft(), onDisk, readable = read != null)
  }

  /** This view holds [draft], which is the thread's draft as of [mark]. [readable] is false for a draft that could not be read. */
  private fun took(draft: Draft, mark: Long, readable: Boolean): Draft {
    synchronized(draftLock) {
      draftSeen = draft
      draftMark = mark
      boxSeen = draftNumber to draft
      // A box that reads the draft holds what it read, not what left another box.
      leftBox = null
      // What came back is in the draft that was read.
      backs.clear()
      // The box shows nothing for a draft that cannot be read. A start by itself must not take that for an empty prompt.
      draftUnread = if (readable) NO_WRITING else draftNumber
    }
    return draft
  }

  /** For tests: runs before the draft is read for a box, off the UI thread. */
  internal var beforeDraftRead: (() -> Unit)? = null

  /**
   * [fullDraft], for a box that is drawn. The writes of the draft that are on their way are waited for first: a box
   * that comes back at once reads what its tab left, not an older draft from the disk.
   */
  suspend fun draftForBox(): Draft = withContext(Dispatchers.IO) {
    beforeDraftRead?.invoke()
    // Bounded: other views of the thread that keep writing do not hold this box back for long. A write that
    // stalls longer is not read past: [fullDraft] takes the draft it carries.
    kotlinx.coroutines.withTimeoutOrNull(draftWaitMs) { DraftWrites.await(threadId) }
    fullDraft()
  }

  /**
   * Notes [text] and [attachments] as the draft. It reaches the disk within half a second, however fast the user
   * types: one write carries the newest draft, not one write per key.
   */
  fun saveDraft(text: String, attachments: List<Attachment> = emptyList()) {
    val draft = Draft(text, attachments)
    val waiting = synchronized(draftLock) {
      unsavedDraft = ++draftNumber to draft
      draftSeen = draft
      draftMark = DraftWrites.handedOver(threadId, draft)
      unsavedHandover = draftMark
      leftBox = null
      boxSeen = draftNumber to draft
      draftWriteWaiting.also { draftWriteWaiting = true }
    }
    wroteOn()
    // A prompt that is in the box is not offered under it: looked at with every change of the box.
    if (firsts.prompts.isNotEmpty() && _state.value.newThread?.locked == false) scope.launch { refresh() }
    // A write that waits carries this draft.
    if (waiting) return
    scope.launch(Dispatchers.IO) {
      delay(DRAFT_WRITE_MS)
      val (number, newest, handover) = synchronized(draftLock) {
        draftWriteWaiting = false
        unsavedDraft?.let { (number, newest) -> Triple(number, newest, unsavedHandover) }.also { unsavedDraft = null }
      } ?: return@launch
      writeDraft(number, newest, handover)
    }.also { DraftWrites.track(threadId, it) }
  }

  /**
   * Writes the draft now, off the caller's thread. For the moments that cannot wait: the tab closing, a message
   * sent. It does not run in this view's scope, which is over by the time a closing tab asks.
   */
  @OptIn(DelicateCoroutinesApi::class)
  fun flushDraft(text: String, attachments: List<Attachment> = emptyList()): Job {
    val draft = Draft(text, attachments)
    val (number, handover) = synchronized(draftLock) {
      unsavedDraft = null
      draftSeen = draft
      draftMark = DraftWrites.handedOver(threadId, draft)
      leftBox = null
      (++draftNumber).also { boxSeen = it to draft } to draftMark
    }
    wroteOn()
    return GlobalScope.launch(Dispatchers.IO) { writeDraft(number, draft, handover) }.also { DraftWrites.track(threadId, it) }
  }

  /** The message left with a press: the draft is empty, and what the box holds next is a new writing. */
  @OptIn(DelicateCoroutinesApi::class)
  private fun clearDraft(): Job {
    val empty = Draft()
    val (number, handover) = synchronized(draftLock) {
      unsavedDraft = null
      draftSeen = empty
      draftMark = DraftWrites.handedOver(threadId, empty)
      boxSeen = null
      ++draftNumber to draftMark
    }
    return GlobalScope.launch(Dispatchers.IO) { writeDraft(number, empty, handover) }.also { DraftWrites.track(threadId, it) }
  }

  /**
   * The box that shows this draft is going away. Writes it if this box has something the disk does not: a write
   * still waiting, or a draft it never noted. A box that only shows what it read or already saved writes nothing, so a
   * second tab on the same thread cannot bring back a draft the first tab sent or replaced. Null when nothing is written.
   */
  fun closeDraft(text: String, attachments: List<Attachment> = emptyList()): Job? = synchronized(draftLock) {
    // A paste that is still on its way into the box would be lost with the box: it is kept as text of the draft.
    val waiting = pendingPastes.toList()
    // A message that came back and is not in the box yet goes with the box: it is kept in front of the draft.
    val returned = backs.toList()
    if (waiting.isNotEmpty() || returned.isNotEmpty()) {
      backs.clear()
      val typed = if (waiting.isEmpty()) text else (listOf(text).filter { it.isNotEmpty() } + waiting).joinToString("\n")
      val kept = returned.fold(Draft(typed, attachments)) { box, back -> backInBox(box, back) }
      return flushDraft(kept.text, kept.attachments)
    }
    val draft = Draft(text, attachments)
    // The box was not emptied yet for the message that left with a press: that message is not a draft.
    if (leftBox == draft) return null
    val needed = unsavedDraft != null || (draft != draftSeen && (draftSeen != null || text.isNotEmpty() || attachments.isNotEmpty()))
    return if (needed) flushDraft(text, attachments) else null
  }

  /**
   * [closeDraft] for a box that goes away before it showed the draft. It holds what it got back with its tab and
   * what was typed since, never the draft's files: those stay, as [boxAfterRead] keeps them. The draft's files are
   * those of the newest draft: one that another view of the thread handed over since, with a file taken out, counts.
   * One step under the lock, as [closeDraft]: a message that comes back now is in the box that goes, or finds its write.
   */
  @OptIn(DelicateCoroutinesApi::class)
  fun closeUnshown(text: String, attachments: List<Attachment> = emptyList()): Job? = synchronized(draftLock) {
    if (synchronized(draftLock) { unsavedDraft == null && draftSeen == null }) return closeDraft(text, attachments)
    // A paste on its way is kept as text, and a first message that came back goes in front, as for any box that goes.
    val waiting = pendingPastes.toList()
    val returned = backs.toList().also { if (it.isNotEmpty()) backs.clear() }
    val typed = if (waiting.isEmpty()) text else (listOf(text).filter { it.isNotEmpty() } + waiting).joinToString("\n")
    val box = returned.fold(Draft(typed, attachments)) { inBox, back -> backInBox(inBox, back) }
    val forced = waiting.isNotEmpty() || returned.isNotEmpty()
    // The box was not emptied yet for the message that left with a press: that message is not a draft.
    if (!forced && synchronized(draftLock) { leftBox == box }) return null
    val (number, handover, held) = synchronized(draftLock) {
      val own = unsavedDraft?.second ?: draftSeen ?: Draft()
      val mark = draftMark
      val needed = forced || unsavedDraft != null
      // In one step with the handover: no other view's draft can come between the newest one read here and this.
      // Nothing is handed over when nothing is to be written.
      val handed = DraftWrites.handOver(threadId) { newest ->
        val known = newest?.takeIf { it.first > mark }?.second ?: own
        boxAfterRead(known, box).box.takeIf { needed || it != known }
      } ?: return null
      unsavedDraft = null
      draftSeen = handed.second
      draftMark = handed.first
      leftBox = null
      Triple((++draftNumber).also { boxSeen = it to handed.second }, handed.first, handed.second)
    }
    wroteOn()
    return GlobalScope.launch(Dispatchers.IO) { writeDraft(number, held, handover) }.also { DraftWrites.track(threadId, it) }
  }



  /**
   * Checks [files] one by one against what is [already] attached and what the agent takes. The ones that pass are
   * returned in order; of the ones refused, the first one's reason. Only ever called for files the user picked,
   * pasted or dropped: nothing an agent says leads here.
   */
  suspend fun attach(files: List<Path>, already: List<Attachment>): Attached = withContext(Dispatchers.IO) {
    beforeAttach?.invoke()
    val takes = _state.value.takes
    val added = ArrayList<Attachment>()
    val facts = HashMap<String, AttachmentFacts>()
    var refusal: String? = null
    for (file in files) {
      val checked = try { checkAttachment(file, already + added, takes) } catch (e: Exception) { AttachCheck.Refused("${file.fileName} cannot be read.") }
      when (val check = if (checked is AttachCheck.Ok) kept(checked.attachment) else checked) {
        is AttachCheck.Ok -> {
          added += check.attachment
          runCatching { readFacts(check.attachment) }.getOrNull()?.let { facts[check.attachment.path] = it }
        }
        is AttachCheck.Refused -> if (refusal == null) refusal = check.reason
      }
    }
    // A thread deleted while the files were copied took the copies with its folder: none of them is kept.
    var still = false
    store.ifExists(threadId) { still = true }
    if (!still && added.isNotEmpty()) Attached(emptyList(), emptyMap(), refusal ?: "The thread was deleted, so nothing was attached.")
    else Attached(added, facts, refusal)
  }

  /** Where [files] that were dropped go in the message ([placeDrop]), for the folder that the thread works in now. */
  internal suspend fun placeDrop(files: List<Path>): PlacedDrop = withContext(Dispatchers.IO) {
    placeDrop(files, store.get(threadId)?.workDir?.let { runCatching { Path.of(it) }.getOrNull() })
  }

  /**
   * [a] as it is kept: copied into the thread's own folder of attachments, so that j3 never reads the first place
   * again. A plain file in that folder already (a paste) stays; a link there is copied as any link. A file that is no image and is over [MAX_COPY_BYTES] goes
   * as a link to where it is, as before. Each copy has a folder of its own and keeps the file's name. A thread that
   * was deleted gets no copy and no folder back. Not for the UI thread.
   */
  /** A seam for tests: runs after the bytes of an attached file were copied, before the copy is taken. */
  internal var afterCopy: (() -> Unit)? = null

  private fun kept(a: Attachment): AttachCheck {
    val file = Path.of(a.path)
    val own = drafts.attachmentsFolder(threadId).toAbsolutePath().normalize()
    if (file.startsWith(own) && ownFile(file, own)) return AttachCheck.Ok(a)
    val notCopied = AttachCheck.Refused("${a.name} could not be copied into the thread, so it was not attached.")
    val image = a.kind == j3.agents.AttachmentKind.IMAGE
    if (!image && (try { Files.size(file) } catch (_: Exception) { return notCopied }) > MAX_COPY_BYTES) return AttachCheck.Ok(a)
    var folder: Path? = null
    var known = false
    // The folder is made while the store holds the thread; the bytes are copied after, outside its lock.
    store.ifExists(threadId) {
      known = true
      folder = try { copyFolder(own) } catch (_: java.io.IOException) { null }
    }
    if (!known) return AttachCheck.Refused("${a.name} was not attached: the thread was deleted.")
    val into = folder ?: return notCopied
    val copy = try { copyAttached(file, into, if (image) j3.agents.MAX_IMAGE_BYTES else MAX_COPY_BYTES) } catch (_: Exception) { null }
    if (copy == null) {
      try { Files.deleteIfExists(into) } catch (_: java.io.IOException) {}
      return notCopied
    }
    afterCopy?.invoke()
    // A thread deleted while the bytes were copied took the copy with its folder: the copy is taken only while the store holds the thread.
    var still = false
    store.ifExists(threadId) { still = Files.isRegularFile(copy, java.nio.file.LinkOption.NOFOLLOW_LINKS) }
    if (!still) return AttachCheck.Refused("${a.name} was not attached: the thread was deleted.")
    return AttachCheck.Ok(a.copy(path = copy.toString(), source = a.path))
  }

  /**
   * A new folder for one copy in the thread's own folder of attachments [own]. A folder of the thread or of its
   * attachments that is a link leads out of the thread: no copy goes there. A name that another box took in the same
   * millisecond is not shared: the next number is tried.
   */
  private fun copyFolder(own: Path): Path {
    val none = java.nio.file.LinkOption.NOFOLLOW_LINKS
    if (Files.isSymbolicLink(own.parent) || Files.isSymbolicLink(own)) throw java.io.IOException("The folder of attachments is a link.")
    if (!Files.isDirectory(own, none)) Files.createDirectory(own)
    repeat(8) {
      try {
        return Files.createDirectory(own.resolve("copied-${System.currentTimeMillis()}-${pasteNumber.incrementAndGet()}"))
      }
      catch (_: java.nio.file.FileAlreadyExistsException) {
      }
    }
    throw java.io.IOException("No new folder for the copy.")
  }

  /** Whether [file] below the thread's own folder [own] is a plain file there, with no link on the way down to it from [own]. */
  private fun ownFile(file: Path, own: Path): Boolean = try {
    // A folder of the thread or of its attachments that is a link leads out of the thread: nothing below it is the thread's own.
    !Files.isSymbolicLink(own.parent) && !Files.isSymbolicLink(own) &&
    Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS) && own.toRealPath().resolve(own.relativize(file)) == file.toRealPath()
  }
  catch (_: Exception) {
    false
  }

  /** What the chips of [attachments] say about their files, by path. A file that is gone, or behind a link in j3's folder, has no entry. */
  suspend fun facts(attachments: List<Attachment>): Map<String, AttachmentFacts> = withContext(Dispatchers.IO) {
    // A file in j3's folder is read through no link; an attachment elsewhere is read where it lies.
    attachments.filter { readableAttachment(it.path) }.mapNotNull { a -> runCatching { readFacts(a) }.getOrNull()?.let { a.path to it } }.toMap()
  }

  /** The folder j3 writes this thread's pasted files into: see [isPasted]. Asks nothing of the disk. */
  val attachmentsFolder: Path get() = drafts.attachmentsFolder(threadId)

  /** The whole of a pasted text, for its chip's View; null when the file is no longer there. At most the first 2 MB. */
  suspend fun pastedText(attachment: Attachment): PastedRead? = withContext(Dispatchers.IO) {
    runCatching {
      val file = Path.of(attachment.path)
      if (!Files.isRegularFile(file)) null
      else Files.newInputStream(file).use { input ->
        val bytes = input.readNBytes(PASTED_VIEW_LIMIT + 1)
        val whole = bytes.size <= PASTED_VIEW_LIMIT
        // A text cut in the middle of a letter ends with a mark for it: the mark is taken off.
        val text = String(bytes, 0, minOf(bytes.size, PASTED_VIEW_LIMIT), Charsets.UTF_8)
        PastedRead(if (whole) text else text.trimEnd('\uFFFD'), whole)
      }
    }.getOrNull()
  }

  /**
   * A small picture of an attached picture for its chip; null when it cannot be read, or lies in j3's folder behind a
   * link. Decoded and made small off the UI thread.
   */
  suspend fun thumbnail(attachment: Attachment, width: Int, height: Int): java.awt.image.BufferedImage? = withContext(Dispatchers.IO) {
    runCatching {
      if (!readableAttachment(attachment.path)) return@runCatching null
      val file = Path.of(attachment.path)
      if (!Files.isRegularFile(file) || Files.size(file) > j3.agents.MAX_IMAGE_BYTES) return@runCatching null
      // Read at a part of its points: a small file can hold a picture that does not fit in memory when it is read whole.
      val full = javax.imageio.ImageIO.createImageInputStream(file.toFile())?.use { input ->
        val readers = javax.imageio.ImageIO.getImageReaders(input)
        if (!readers.hasNext()) return@use null
        val reader = readers.next()
        try {
          reader.input = input
          val sampling = thumbnailSampling(reader.getWidth(0), reader.getHeight(0), width, height) ?: return@use null
          reader.read(0, reader.defaultReadParam.apply { setSourceSubsampling(sampling, sampling, 0, 0) })
        }
        finally {
          reader.dispose()
        }
      } ?: return@runCatching null
      // Fills the frame and keeps its shape: the middle of the picture is what is seen.
      val scale = maxOf(width.toDouble() / full.width, height.toDouble() / full.height)
      val w = (full.width * scale).toInt().coerceAtLeast(1)
      val h = (full.height * scale).toInt().coerceAtLeast(1)
      val small = java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_ARGB)
      val graphics = small.createGraphics()
      graphics.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
      graphics.drawImage(full, (width - w) / 2, (height - h) / 2, w, h, null)
      graphics.dispose()
      small
    }.getOrNull()
  }

  /** Why [attachments] cannot go out as they are on disk now; null when they can. */
  suspend fun sendProblem(attachments: List<Attachment>): String? =
    if (attachments.isEmpty()) null else withContext(Dispatchers.IO) { firstProblem(attachments) }

  /** Keeps an image pasted from the clipboard as a PNG in the thread's folder. Null when it could not be written. */
  suspend fun savePastedImage(image: java.awt.image.RenderedImage): Path? = savePasted("png") { file -> javax.imageio.ImageIO.write(image, "png", file.toFile()) }

  /** Keeps a long paste as a text file in the thread's folder. Null when it could not be written. */
  suspend fun savePastedText(text: String): Path? = savePasted("txt") { file -> Files.writeString(file, text); true }

  private suspend fun savePasted(ending: String, write: (Path) -> Boolean): Path? = withContext(Dispatchers.IO) {
    var saved: Path? = null
    // A thread deleted meanwhile gets no folder back, and cannot be deleted in the middle of the write.
    store.ifExists(threadId) {
      try {
        val folder = Files.createDirectories(drafts.attachmentsFolder(threadId))
        val file = folder.resolve("pasted-${System.currentTimeMillis()}-${pasteNumber.incrementAndGet()}.$ending")
        if (write(file)) saved = file
      }
      catch (_: java.io.IOException) {
      }
    }
    saved
  }

  /** Writes happen one at a time and never go back in time: an older text that comes late is dropped. */
  private fun writeDraft(number: Long, draft: Draft, handover: Long) {
    synchronized(draftWriteLock) {
      if (number < draftWritten) return
      draftWritten = number
      // Not after a newer draft of another view of the thread. A thread deleted meanwhile gets nothing written, and
      // cannot be deleted in the middle of the write.
      DraftWrites.writeInOrder(threadId, handover) { store.ifExists(threadId) { drafts.write(threadId, draft.text, draft.attachments) } }
    }
  }

  /**
   * A file menu has opened. The thread's folder is listed the first time, and again when a turn has ended since the
   * last listing; off the caller's thread either way. Until a first list is there, the state says it is being made.
   */
  fun fileMenuOpened() {
    // Nothing of the thread is read on the caller's thread: the menu shows what is known and follows the state.
    scope.launch(Dispatchers.IO) {
      val thread = store.get(threadId) ?: return@launch
      val turnEnd = thread.finishedAt
      synchronized(fileLock) {
        if (filesLoading || (filesLoadedOnce && filesLoadedFor == turnEnd)) return@launch
        filesLoading = true
      }
      refresh()
      var listed: List<String>? = null
      try {
        listed = try { listFiles(Path.of(thread.workDir)) } catch (_: java.io.IOException) { emptyList() }
      }
      finally {
        synchronized(fileLock) {
          filesLoading = false
          if (listed != null) {
            fileList = listed
            filesLoadedOnce = true
            filesLoadedFor = turnEnd
            filesRevision++
          }
        }
        refresh()
      }
    }
  }

  /** The files of the thread's folder that match [query], best first. Empty until the folder has been listed. */
  fun files(query: String): List<String> = matchFiles(synchronized(fileLock) { fileList } ?: emptyList(), query)

  private fun loadRowFacts() {
    val thread = store.get(threadId) ?: return
    val path = thread.projectPath
    val scratch = Scratch.isScratch(path)
    // Three answers: a git that could not be read is not "no repository".
    val read = if (scratch) j3.worktrees.RepositoryRead.NONE
               else try { worktrees.repositoryRead(path) } catch (_: Exception) { j3.worktrees.RepositoryRead.UNREAD }
    val repository = read == j3.worktrees.RepositoryRead.REPOSITORY
    val current = if (repository) runCatching { worktrees.currentBranch(path) }.getOrNull() else null
    // No branch named: git is asked whether the checkout is on none. No answer is not "on none": then nothing is known, and no place is offered.
    val onNoBranch = if (repository && current == null) worktrees.detached(path) else false
    rowFacts = RowFacts(path, scratch, repository, if (repository) runCatching { worktrees.branches(path) }.getOrDefault(emptyList()) else emptyList(), current,
                        unread = read == j3.worktrees.RepositoryRead.UNREAD || onNoBranch == null, missing = read == j3.worktrees.RepositoryRead.UNREAD && noGitFor(path),
                        detached = onNoBranch == true)
  }

  /** Whether this computer has no git to look at the folder [path] with. One that was passed over for its place is not "none". */
  private fun noGitFor(path: String): Boolean = j3.git.displayGit(path).let { it.path == null && !it.refused }

  /** True once the thread has a message, or is about to: from then on where it works and who answers stay as they are. */
  private fun hasMessages(thread: J3Thread, items: List<TranscriptItem>): Boolean =
    items.any { it is TranscriptItem.UserMessage } || thread.sessionId != null || thread.worktreePath != null ||
    thread.state != ThreadState.IDLE || session.queued.value.isNotEmpty()

  /**
   * Changes something the row of an empty thread offers. Does nothing for a thread that has a message, or that a
   * message is on its way to: the session is held unused while the change is made.
   */
  /** A seam for tests: runs while a row change is being worked out, where it asks the file system and git. */
  internal var whileRowChangeIsWorkedOut: (() -> Unit)? = null

  /**
   * A change to an empty thread, worked out beforehand: [apply] only writes thread fields (null: not after all), and
   * [undo] takes back what working it out made, when the change is not applied.
   */
  private class RowChange(val apply: (J3Thread) -> J3Thread?, val undo: () -> Unit = {})

  /**
   * Changes something the row of an empty thread offers, in two steps. [workOut] asks the file system and git what it
   * needs to, holding nothing. The result is then applied while the session is held unused, which takes no longer
   * than writing the thread's fields: a Send pressed meanwhile never waits for git. A thread that got a message in
   * between, or was changed by someone else, is left as it is.
   */
  private fun changeRow(reload: Boolean = true, workOut: (J3Thread) -> RowChange?) {
    scope.launch(rowQueue) { applyRowChange(reload, workOut) }
  }

  private fun applyRowChange(reload: Boolean, workOut: (J3Thread) -> RowChange?) {
    val seen = store.get(threadId) ?: return
    if (hasMessages(seen, store.transcript(threadId))) return
    val change = workOut(seen) ?: return
    whileRowChangeIsWorkedOut?.invoke()
    val applied = session.whileUnused {
      val now = store.get(threadId)
      val same = now != null && now.projectPath == seen.projectPath && now.agentId == seen.agentId && now.wantsWorktree == seen.wantsWorktree
      if (!same || hasMessages(now!!, store.transcript(threadId))) false
      else {
        // Decided before anything is written: the function given to the store only hands the result over.
        val changed = change.apply(now)
        // Who reviews can be picked in another window in this moment: that is not taken back.
        if (changed != null) store.update(threadId) { changed.copy(reviewer = it.reviewer) }
        changed != null
      }
    } ?: false
    if (!applied) {
      change.undo()
      return
    }
    // Where the thread works or who answers changed: what was said about a start that failed is about another place.
    session.forgetStartProblem()
    if (!reload) return
    // Another agent has a list of its own.
    loadKnown()
    loadRowFacts()
    tidyRow()
    // Another project or another agent: the block is decided and looked at again.
    decideFirstSteps()
    refresh()
    // Outside the session's hold: whoever listens may take its time.
    if (store.get(threadId)?.projectPath != seen.projectPath) try { projectChanged() } catch (_: Exception) {}
    // Another project has prompts of its own.
    if (store.get(threadId)?.projectPath != firsts.project) {
      loadFirsts()
      refresh()
    }
  }

  /**
   * An empty thread can carry a worktree choice or a base branch that does not fit its folder: carried over by "New"
   * from a thread whose branch is gone since, or written before the folder stopped being a repository. The row would
   * show one thing and the first message would do another, so such a choice is cleared. Call after [loadRowFacts].
   */
  private fun tidyRow() {
    val facts = rowFacts ?: return
    // Nobody knows whether the folder is a repository: the choice stays as the user made it.
    if (facts.unread) return
    applyRowChange(reload = false) { thread ->
      if (thread.projectPath != facts.path) return@applyRowChange null
      // A checkout on no branch gives no worktree: a thread that asked for one, as the last thread did, works in the checkout.
      val worktree = thread.wantsWorktree && facts.isRepository && !isDetached(facts.isRepository, facts.unread, facts.detached)
      val branch = thread.baseBranch?.takeIf { worktree && it in facts.branches }
      if (worktree == thread.wantsWorktree && branch == thread.baseBranch) null
      else RowChange({ it.copy(wantsWorktree = worktree, baseBranch = branch) })
    }
  }

  /** Moves an empty thread to the project at [path], or with [SCRATCH_PROJECT] to a folder of its own. */
  fun setProject(path: String) = changeRow { thread ->
    val wasScratch = Scratch.isScratch(thread.projectPath)
    var made: Path? = null
    val target = if (path == SCRATCH_PROJECT) {
      if (wasScratch) return@changeRow null
      Scratch.newFolder(id = threadId).also { made = it }.toString()
    }
    else {
      val folder = J3Projects.normalise(path)
      if (folder == J3Projects.normalise(thread.projectPath) || !Files.isDirectory(Path.of(folder)) || Scratch.isScratch(folder)) return@changeRow null
      j3.projects.makeProject(folder)
      // A folder taken out of j3 before is back, with its threads: the windows read the list again.
      com.intellij.openapi.application.ApplicationManager.getApplication()?.let { runCatching { j3.workspaces.WorkspacesService.getInstance().reload() } }
      folder
    }
    RowChange(
      apply = {
        synchronized(fileLock) {
          fileList = null
          filesLoadedOnce = false
          filesRevision++
        }
        // The worktree choice was made for the folder the thread leaves. A scratch folder it leaves stays on disk:
        // nothing here can prove that nobody else put something in it or works in it.
        // So was the thread to continue: it is of the project the thread leaves.
        it.copy(projectPath = target, wantsWorktree = false, baseBranch = null, continues = null, continuesTitle = null)
      },
      // Made a moment ago for this change and given to nobody: it goes again if the change does not happen.
      undo = { made?.let { folder -> try { Files.delete(folder) } catch (_: java.io.IOException) {} } },
    )
  }

  /** Whether the thread works in a worktree of its own. Only a repository can give one. */
  fun setWorktree(wanted: Boolean) = changeRow { thread ->
    // Asked of git again, off the UI thread: a repository whose checkout git says is on no branch gives no worktree.
    if (wanted && (Scratch.isScratch(thread.projectPath) || !worktrees.isRepository(thread.projectPath) || worktrees.detached(thread.projectPath) == true)) null
    else RowChange({ it.copy(wantsWorktree = wanted, baseBranch = if (wanted) it.baseBranch else null) })
  }

  /** The branch the worktree starts from; null for where the checkout is. */
  fun setBaseBranch(branch: String?) = changeRow { thread ->
    if (!thread.wantsWorktree || (branch != null && branch !in worktrees.branches(thread.projectPath))) null
    else RowChange({ if (it.wantsWorktree) it.copy(baseBranch = branch) else null })
  }

  /**
   * Reads the first message of the [RECENT_THREADS] newest threads of the project that have begun, for the prompts
   * that are offered again. Only what was typed: the review comments in front of a message are not part of it, and
   * an attachment is not read. A thread without a project is offered none. It reads transcripts: on [rowQueue].
   */
  private fun loadFirsts() {
    val thread = store.get(threadId) ?: return
    val facts = rowFacts?.takeIf { it.path == thread.projectPath }
    val project = thread.projectPath.trimEnd('/')
    val found = if (facts == null || facts.scratch || hasMessages(thread, store.transcript(threadId))) emptyList() else {
      store.list().asSequence()
        .filter { it.id != threadId && it.projectPath.trimEnd('/') == project && j3.projects.threadStarted(it) }
        .sortedByDescending { it.createdAt }.take(RECENT_THREADS).toList()
        .mapNotNull { other ->
          // What the thread keeps of its first message; the conversation is read only for a thread that keeps none.
          if (other.firstPrompt != null) return@mapNotNull other.id to FirstPrompt(other.firstPrompt, other.createdAt)
          // A transcript that cannot be read gives no prompt.
          val first = try { visibleItems(store.peekTranscript(other.id)).firstOrNull { it is TranscriptItem.UserMessage && !it.steer } as? TranscriptItem.UserMessage } catch (_: Exception) { null }
          first?.let { other.id to FirstPrompt(typedPart(it.text), other.createdAt) }
        }
    }
    firsts = Firsts(thread.projectPath, found)
  }

  /** A press of a card `Recent: …`: the prompt goes into the box, as its text when the box is empty and at the caret otherwise. Nothing is sent. */
  fun useRecent(text: String) {
    ComposerRequests.prompt(threadId, text)
  }

  /** A thread has a message when it has ever begun to work: asked of the store's memory only. */
  private fun hasBegun(id: String): Boolean = store.get(id)?.let { j3.projects.threadStarted(it) } == true

  /**
   * A press of the card `Continue …`. It sets the thread to start from the conversation of the thread the card
   * names, in a new worktree from that thread's branch while the repository has it. A press of the chosen card takes
   * the conversation back and leaves the row as it is. Nothing is sent to an agent.
   */
  fun toggleContinue(shown: String? = _state.value.continueSource) = changeRow { thread ->
    if (thread.continues != null) RowChange({ it.copy(continues = null, continuesTitle = null) })
    else {
      // The thread the card named at the press, if it is still one to continue: never another that came up since.
      val source = shown?.let { store.get(it) }?.takeIf { it.id == continueCandidate(listOf(it), thread, ::hasBegun)?.id } ?: return@changeRow null
      val branch = source.branch?.takeIf { runCatching { worktrees.branchExists(thread.projectPath, it) }.getOrDefault(false) }
      RowChange({
        val continued = it.copy(continues = source.id, continuesTitle = source.title)
        if (branch == null) continued else continued.copy(wantsWorktree = true, baseBranch = branch)
      })
    }
  }

  /** Who answers in an empty thread. The model and effort picked for the agent before do not carry over. */
  fun setAgent(agentId: String) = setAgent(agentId, byItself = false)

  /** As [setAgent]; [byItself]: j3 takes it for a thread that has none, and never over a pick of the user's. */
  private fun setAgent(agentId: String, byItself: Boolean) = changeRow { thread ->
    // Looked at again when it is its turn: the user can have picked one, or turned this one off.
    if (byItself && (!thread.agentStandIn || firstAgentNow() != agentId)) return@changeRow null
    val definition = allAgents().firstOrNull { it.id == agentId }
    if (definition == null) null
    else if (thread.agentId == agentId) {
      // The agent that stood in is the user's choice from now on, or is there.
      if (thread.agentStandIn) RowChange({ it.copy(agentStandIn = false) }) else null
    }
    else RowChange({
      // The session changes hands in the same hold in which the thread says so.
      if ((byItself && !it.agentStandIn) || !session.useAgent(definition)) null
      // A review goes to the program that was picked for it: from now on that is this one.
      else it.copy(agentId = agentId, agentStandIn = false, openingAs = if (it.isReview) j3.sessions.identityOf(definition) else it.openingAs, modelId = null, modelUnlisted = false, effortId = null,
                   permissionMode = if (it.permissionMode in definition.modes) it.permissionMode else PermissionMode.SUPERVISED)
    })
  }

  /** Does [action] of the line of an install. Nothing of it sends the message in the box. */
  internal fun installAction(action: j3.settings.InstallAction, shown: InstallLine? = _state.value.installLine) {
    // The line as it was drawn: another one can stand there by now.
    val line = shown ?: return
    val update = line.update
    if (action == j3.settings.InstallAction.UPDATE && update != null) updates.press(update, threadId)
    else installs.act(action, j3.agents.gateId(line.agentId), line.agentName, update)
  }

  private val _versionLine = MutableStateFlow<VersionLine?>(null)

  /** What stands over the box about the version of the thread's agent: an update, or a new version. Null for nothing, and beside another line of the agent. */
  val versionLine: StateFlow<VersionLine?> = _versionLine

  /** The new version that the line named before the turn that runs. */
  private var versionSeen: String? = null

  @Synchronized
  private fun lookAtVersions(from: ThreadVersions) {
    // Until the thread was read nobody knows whether a turn runs.
    if (_state.value.loading) return
    // The store knows of a turn a moment before the view shows it. Its end changes what the view shows, so it is looked at again then.
    fun runs() = _state.value.running || store.get(threadId)?.state.let { it == ThreadState.WORKING || it == ThreadState.WAITING }
    var running = runs()
    var line = versionLineNow(from, running)
    // A turn began while this was put together: what is new in the line was not there before it.
    if (!running && runs()) {
      running = true
      line = versionLineNow(from, true)
    }
    if (!running) versionSeen = line?.version
    _versionLine.value = line
  }

  private fun versionLineNow(from: ThreadVersions, running: Boolean): VersionLine? {
    val shown = _state.value
    val thread = store.get(threadId) ?: return null
    if (thread.state == ThreadState.SETTLED || thread.archivedAt != null || shown.noAgent || shown.missingAgent != null || shown.installLine != null || shown.switchLine != null) return null
    val id = j3.agents.gateId(thread.agentId)
    val changing = from.gate.changing.value[id]
    return versionLine(VersionLineFacts(
      id, shown.agentName, threadId, from.notices.notices.value[id], from.notices.ends.value[threadId], from.updates.value[id], changing,
      waits = session.waitsForProgram.value, running, versionSeen, from.gate.held(id), from.refused.value[id], from.ready.value[id], session.refusedModel.value,
      session.ranVersion.value?.version?.takeIf { session.agentConnected() },
      j3.ui.details.whenItComes(session.ranVersion.value, session.agentConnected(), session.liveWork.value.live, session.waitsForWork()),
    ))
  }

  /** Does what [link] of the drawn [line] says. On the UI thread. */
  internal fun versionAction(link: VersionLink, line: VersionLine) {
    versions?.act?.invoke(link, line, threadId)
  }

  /** The × of [line]. */
  internal fun hideVersion(line: VersionLine) {
    val notices = versions?.notices ?: return
    when (line.hide) {
      VersionHide.NOTICE -> line.version?.let { notices.hide(line.agentId, it) }
      VersionHide.END -> notices.hideEnd(threadId)
      null -> {}
    }
  }

  /** `Install…` in the line over the box. */
  internal fun install(agentId: String) = installs.open(j3.agents.gateId(agentId))

  /** The × of the line of an install. */
  internal fun hideInstall() {
    followed.hide()
    scope.launch(Dispatchers.IO) { refresh() }
  }

  /** The line of the install of [thread]'s agent, called [name]; null for none. */
  private fun installLineOf(thread: J3Thread, name: String, running: Boolean): InstallLine? {
    val id = j3.agents.gateId(thread.agentId)
    val problem = session.switchProblem.value
    val install = followed.shown(installs.runs.value[id], needs = problem != null && problem.kind.ofProgram && problem.agentId == thread.agentId, running, id) ?: return null
    val ready = agentsThere.ready.value[id]
    val run = install.run
    // It was updated since.
    if (run is j3.settings.InstallRun.Installed && run.tooOld && ready?.state == j3.agents.ReadyState.CHECKED && ready.version != run.version) return null
    val update = j3.settings.updateOf(id, name, install, ready)
    return installLine(run, thread.agentId, name, j3.agents.minimumOf(id), ready?.check?.signedIn, installs.signInOffered(id), update != null).copy(update = update)
  }

  /** `Send` was pressed in a thread that has no agent: the line over the box asks for one. */
  private val asksForAgent = MutableStateFlow(false)

  /** `Send` in a thread that has no agent. What was typed stays in the box. */
  fun askForAgent() {
    if (!noAgentNow()) return
    asksForAgent.value = true
    scope.launch(Dispatchers.IO) { refresh() }
  }

  /** Whether the agent of the thread only stands in, and the thread is new. */
  private fun noAgentNow(): Boolean = store.get(threadId)?.let { it.agentStandIn && !hasMessages(it, store.transcript(threadId)) } == true

  /** What [agentsThere] said last. */
  @Volatile private var agentsNow: Pair<Map<String, j3.agents.Readiness>, Set<String>> = emptyMap<String, j3.agents.Readiness>() to emptySet()

  private fun firstAgentNow(): String? = agentsNow.let { (ready, hidden) -> firstAccepted(allAgents().map { it.id }, ready, hidden) }

  /** An agent can run now: it answers in a thread that had none. */
  private fun takeFirstAgent(now: Pair<Map<String, j3.agents.Readiness>, Set<String>>) {
    agentsNow = now
    if (!noAgentNow()) return
    setAgent(firstAgentNow() ?: return, byItself = true)
  }

  /** Whether a question about another agent is open, or a change is on its way: one at a time. */
  private val changingAgent = MutableStateFlow(false)

  /** Whether a press on `Back to …` waits or is on its way: another one adds nothing to it. */
  private val goingBack = java.util.concurrent.atomic.AtomicBoolean()

  /**
   * The user picked the agent [agentId] in the picker. In a thread with no message it answers from now on. In any other
   * the user is asked first ([askSwitch]), but for the agent that a change can still be taken back to. True when the
   * picker closes for it. [key] is the key that made the pick, when it is down still.
   */
  internal fun pickAgent(agentId: String, key: PickKey? = null): Boolean {
    val shown = _state.value
    if (shown.newThread?.locked != true) {
      key?.close()
      setAgent(agentId)
      return false
    }
    if (shown.newThread.agentId == agentId || agentId in shown.refusedAgents || !changingAgent.compareAndSet(false, true)) {
      key?.close()
      return false
    }
    // Also for a view that closes before this begins: nothing listens to the keys for ever.
    scope.launch(Dispatchers.IO) { agentChanged(changeAgent(agentId, key)) }.invokeOnCompletion {
      key?.close()
      changingAgent.value = false
    }
    return true
  }

  /**
   * Takes a change back that no message was sent after (`Back to …`). Asks nothing. The line shows as soon as the thread
   * has its new agent, a moment before the change is over: a press in that moment waits for the end of the change.
   */
  fun switchBack() {
    val shown = _state.value.switchLine?.agentId ?: return
    if (!goingBack.compareAndSet(false, true)) return
    scope.launch(Dispatchers.IO) {
      while (!changingAgent.compareAndSet(false, true)) changingAgent.first { !it }
      try {
        // Only the change that the line told of. What the user did after the press counts: a message that went meanwhile stays.
        val now = store.get(threadId)
        if (now?.agentId != shown || now.previous == null) return@launch
        // A message that is on its way by now is not stopped unasked: the line is gone then, too.
        agentChanged(session.switchBack(onlyIdle = true))
      }
      finally { changingAgent.value = false }
    }.invokeOnCompletion { goingBack.set(false) }
  }

  /** The user, who saw the agent [seen], gives the waiting message [id] of another thread, approved for another agent, to the agent that the thread has now. */
  fun sendToAgent(id: String, seen: j3.threads.AgentIdentity?) = session.sendTo(id, seen)

  /** Opens the sign-in of the thread's agent, for the line over the box. On the UI thread. */
  fun signInNew() {
    val agent = store.get(threadId)?.agentId?.let(signIns.find)?.takeIf { signIns.offered(it.id) } ?: return
    signIns.open(agent.id, agent.name)
  }

  /** Asks again about the agent that the thread was changed to, because its command was changed after the pick. */
  fun pickAgain() {
    val id = store.get(threadId)?.agentId ?: return
    if (!changingAgent.compareAndSet(false, true)) return
    scope.launch(Dispatchers.IO) {
      try { agentChanged(changeAgent(id, null)) } finally { changingAgent.value = false }
    }
  }

  /** Asks about a change to [agentId] until it is made or given up. Null when the user cancelled. */
  private suspend fun changeAgent(agentId: String, key: PickKey?): j3.sessions.SwitchResult? {
    fun find() = allAgents().firstOrNull { it.id == agentId }
    val to = find() ?: return null
    // Free only while nothing runs: a message on its way would be stopped, and the user is asked about that.
    if (store.get(threadId)?.previous?.agent == j3.sessions.identityOf(to)) {
      session.switchBack(onlyIdle = true).let { if (it != j3.sessions.SwitchResult.LookAgain) return it }
    }
    var held = key
    while (true) {
      val asking = SwitchAsking(session, ::find, to.name, scope)
      if (asking.look()) {
        val follows = scope.launch(Dispatchers.IO) { asking.follow() }
        try { askSwitch.ask(asking, held) }
        finally {
          asking.gone()
          follows.cancel()
        }
      }
      // Something changed at the last moment, after the window was gone: the user sees what is so now.
      val came = asking.result.await()
      if (came != j3.sessions.SwitchResult.LookAgain) return came
      held = null
    }
  }

  /** The agent whose lists were asked for last. Written under [refreshLock]. */
  private var knownFor: String? = null

  /** The agent of [thread] can be changed from another view of it, too: what it listed last is read then. */
  private fun knowAgent(thread: J3Thread?) {
    val id = thread?.agentId ?: return
    val before = knownFor
    knownFor = id
    if (before != null && before != id) pickerOpened()
  }

  /** Says what the thread does not show by itself, and gives the focus to the box after a change, else back to the picker's button. */
  private fun agentChanged(came: j3.sessions.SwitchResult?) {
    if (came is j3.sessions.SwitchResult.Refused && store.get(threadId) != null) {
      store.append(threadId, TranscriptItem.Notice("switch-${System.nanoTime()}", came.reason, isError = true))
    }
    if (came == j3.sessions.SwitchResult.Done) {
      loadKnown()
      refresh()
      ComposerRequests.focusWhenShown(threadId)
    }
    else ComposerRequests.focusPicker(threadId)
  }

  /** Why each agent of [agents] cannot take [thread] over; empty for a thread with no message. Reads what is kept in memory. */
  private fun refusedAgents(thread: J3Thread, hasMessages: Boolean, agents: List<AgentDefinition>): Map<String, String> {
    if (!hasMessages) return emptyMap()
    val others = agents.filter { it.id != thread.agentId }
    val closed = when {
      thread.archivedAt != null -> "closed.archived"
      thread.state == ThreadState.SETTLED -> "closed.settled"
      else -> null
    }?.let { j3.sessions.switchWord(it) }
    if (closed != null) return others.associate { it.id to closed }
    return others.filter { thread.previous?.agent != j3.sessions.identityOf(it) }
      .mapNotNull { agent -> (j3.sessions.switchFit(thread, agent, agentModes[agent.id]?.takeIf { it.first == agent.custom?.command }?.second) as? j3.sessions.SwitchFit.Refused)?.let { agent.id to it.reason } }.toMap()
  }

  /** For whom each waiting message of another thread was approved, by its id, when that is not the agent that [thread] has now. */
  private fun approvals(waiting: List<QueuedMessage>, thread: J3Thread, agent: AgentDefinition?, agents: List<AgentDefinition>): Map<String, String> {
    val now = agent?.let { j3.sessions.identityOf(it).copy(id = thread.agentId) } ?: return emptyMap()
    fun name(id: String) = agents.firstOrNull { it.id == id }?.name ?: thread.previous?.takeIf { it.agent.id == id }?.agentName ?: thread.segments.lastOrNull { it.agent.id == id }?.agentName ?: id
    return waiting.filter { it.from != null }.mapNotNull { message -> approvedForOther(message.approvedFor, now, agent.name, ::name)?.let { message.id to it } }.toMap()
  }

  /** Which of j3's modes the last session of each agent had, for the agents whose modes only a session tells, each with the command it had then. Read when the picker opens. */
  @Volatile private var agentModes: Map<String, Pair<List<String>?, Set<PermissionMode>>> = emptyMap()

  private fun loadModes() {
    val kept = known ?: return
    agentModes = allAgents().filter { it.learnsModes }.mapNotNull { agent ->
      try { kept.modesOf(agent.id, agent.custom?.command)?.let { agent.id to (agent.custom?.command to it) } } catch (_: Exception) { null }
    }.toMap()
  }

  /** The thread's earlier messages for ↑, newest first. */
  fun recall(): List<String> = recallable(_state.value.items)

  /** Sends the waiting message [id] now. False, and nothing is sent, while the thread could not be read. */
  fun sendNow(id: String): Boolean {
    if (!_state.value.takesAnswers) return false
    session.sendNow(id)
    return true
  }

  /** Takes a waiting message back for editing; null when it is no longer waiting. */
  fun editQueued(id: String): QueuedMessage? = if (!_state.value.takesAnswers) null else session.takeQueued(id)?.also {
    // The box gets the message back: what it holds from here on is a draft, also the words that left.
    synchronized(draftLock) { leftBox = null }
    // When it carried the result of a card, it was not sent: the card has its result again, through what the session calls for a message it drops.
  }

  fun removeQueued(id: String) {
    // Only a message that was still waiting: one that left for the agent in this moment was sent. When it carried
    // the result of a card, the card has that result again: the session says so to who sent it, for every message it drops.
    session.removeQueued(id)
  }

  /** Removes the review comment [id]. It writes a file: off the caller's thread. */
  fun removeComment(id: String) {
    val removal = scope.launch(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) { removeOne(id) }
    // Known before this returns: a press made next waits for it, and does not take the comment.
    removals += removal
    removal.invokeOnCompletion { removals.remove(removal) }
    removal.start()
  }



  /** A seam for tests: removes one review comment from its file. */
  internal var removeOne: (String) -> Unit = { comments.remove(threadId, it) }

  /**
   * Reads what the thread's agent listed the last time it ran, and the mark of its last check. With [ask], a thread
   * with no message asks for a check of its agent's models (part 46): it runs when one is due. It reads a small file: on [rowQueue].
   */
  private fun loadKnown(ask: Boolean = true) {
    val kept = known ?: return
    val thread = store.get(threadId) ?: return
    val command = allAgents().firstOrNull { it.id == thread.agentId }?.custom?.command
    val mark = if (command != null) null else try { kept.lastCheck(thread.agentId) } catch (_: Exception) { null }
    knownNow = KnownOf(thread.agentId, command, try { kept.of(thread.agentId, command) } catch (_: Exception) { null }, mark,
                       waitsForAdapter = checks?.waitsForAdapter(thread.agentId, mark) == true)
    // A custom agent is never checked; a thread that has a message, or whose agent runs, needs no check.
    if (ask && command == null && session.promptCapabilities.value == null && !hasMessages(thread, store.transcript(threadId))) checks?.request(thread.agentId)
  }

  /** The picker opened: what the agent listed last may be newer than what this view read. Off the caller's thread. */
  fun pickerOpened(): Job = scope.launch(rowQueue) {
    loadKnown()
    loadModes()
    refresh()
  }

  /** Reads again what the row needs to know about the folder: `Try again`, after git could not be read. */
  fun readRowAgain(): Job = scope.launch(rowQueue) {
    loadRowFacts()
    tidyRow()
    decideFirstSteps()
    refresh()
  }

  internal val codexTails get() = session.codexTails

  /**
   * `Stop` was pressed for the background tasks [taskIds]: the session stops the live entries of those that run
   * (#79 Call 7): it asks the agent with one message, as if the user typed it, and only when no turn runs and no
   * message waits; then it ends the commands' own processes. True when something is being stopped.
   */
  fun stopBackground(entryKeys: List<String>): Boolean {
    // By the entries' own keys, as Details stops: a task id used again since the line was drawn names another entry.
    val seen = _state.value
    val keys = seen.live.live.filter { it.key in entryKeys && it.state == j3.sessions.LiveState.RUNNING }.map { it.key }
    if (keys.isEmpty() || !session.stopLive(keys)) return false
    scope.launch(Dispatchers.IO) { refresh() }
    return true
  }

  fun stop() {
    scope.launch { session.stopAsUser(confirmStop) }
  }

  /** Answers the request [permissionKey] as it was drawn at [seenRevision]: see [j3.sessions.answerRequest]. */
  fun answer(permissionKey: String, choiceId: String?, seenRevision: Int): Job? =
    // Null, and nothing answered, while the thread could not be read: the card may not be the request as it is.
    if (!_state.value.takesAnswers) null else j3.sessions.answerRequest(scope, session, permissionKey, choiceId, seenRevision)

  /**
   * `Always for <command>`: keeps j3's allow rule [pattern] for the thread's project in j3's home, approves this
   * request once ([choiceId]), and keeps the rule only when that answer was taken. A rule that could not be kept is said in the thread.
   */
  fun answerAlways(permissionKey: String, pattern: String, choiceId: String, seenRevision: Int): Job? {
    if (!_state.value.takesAnswers) return null
    val project = store.get(threadId)?.projectPath ?: return null
    return scope.launch {
      // The answer first: a request that changed, or a Stop, refuses it, and then no rule is kept either.
      j3.sessions.answerRequest(scope, session, permissionKey, choiceId, seenRevision).join()
      val answered = store.transcript(threadId).firstOrNull { it.key == permissionKey } as? TranscriptItem.Permission
      if (!j3.permissions.rules.keepsAlwaysRule(answered, choiceId, seenRevision)) return@launch
      val problem = withContext(Dispatchers.IO) { j3.permissions.rules.AllowRulesStore(j3.permissions.rules.allowRulesFile()).add(project, pattern) }
      if (problem != null) store.append(threadId, TranscriptItem.Notice("allow-${System.nanoTime()}", problem, isError = true))
    }
  }

  /**
   * `Send findings to "<title>"` of a review thread: the reviewer's last answer, as a quote, into the message box of the
   * reviewed thread, unsent. Its tab comes to the front through [open]. False when there is no answer or no such thread.
   */
  fun sendFindings(open: (String) -> Unit): Boolean {
    val thread = store.get(threadId) ?: return false
    val to = thread.reviewOf?.threadId?.takeIf { store.get(it) != null } ?: return false
    val items = store.transcript(threadId)
    val quote = j3.review.findingsQuote(thread.title, turnOf(items).takeIf { it > 0 }, items, running = thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING) ?: return false
    open(to)
    ComposerRequests.insertWhenShown(to, quote)
    return true
  }

  /** The thread goes on by itself when the limit that stopped it resets: `continue` is sent then, once. */
  fun continueAtReset(): Boolean {
    // Not while the thread could not be read: the note may be about a limit that is no longer so.
    if (!_state.value.takesAnswers) return false
    // The thread as the user sees it at the press: if it changes before the wish is written, that change came first.
    val thread = store.get(threadId) ?: return false
    val until = thread.limitedUntil ?: return false
    if (!isLimited(thread, now())) return false
    // A new wish: an earlier Cancel or Dismiss no longer holds it back.
    store.allowContinue(threadId)
    // Written only if no Cancel or Dismiss was pressed after this press: those take back every wish asked before them.
    scope.launch(limitActions) { store.setContinueAt(threadId, until, seenUpdatedAt = thread.updatedAt, unlessWithdrawn = true) }
    return true
  }

  /** Takes [continueAtReset] back. */
  fun cancelContinue() {
    // At the press, before it is written: a `continue` due at this moment looks at this right before it is sent.
    val pressedOn = store.withdrawContinue(threadId)
    // Written after the thread moved on (a later limit, its wish perhaps on its way): not pressed on that, so nothing.
    scope.launch(limitActions) { store.cancelContinue(threadId, pressedOn) }
  }

  /** Closes the note about the limit. A wish to continue at reset goes with it. */
  fun dismissLimit() {
    store.withdrawContinue(threadId)
    scope.launch(limitActions) { store.dismissLimit(threadId) }
  }

  private fun now() = System.currentTimeMillis() / 1000

  /**
   * "Get a tour": puts [TOUR_PROMPT] in the box and sets Plan mode. Nothing is sent and no agent is started: the
   * user presses Start.
   */
  fun takeTour() {
    ComposerRequests.type(threadId, TOUR_PROMPT)
    selectPermissionMode(PermissionMode.PLAN)
  }

  /**
   * "Initialise git…", after the user said yes: `git init` in the project folder and nothing else (no commit, no
   * template copied), then the block is read again. Why it failed is said in the block.
   */
  fun initGit(): Job = scope.launch(rowQueue) {
    val thread = store.get(threadId) ?: return@launch
    initProblem = null
    // The folder the user said yes for, as it is now: a folder that became a link leads elsewhere, and nothing is run there.
    val folder = Path.of(thread.projectPath)
    val plain = try {
      !Files.isSymbolicLink(folder) && Files.isDirectory(folder, java.nio.file.LinkOption.NOFOLLOW_LINKS) && folder.toRealPath() == folder.toAbsolutePath().normalize()
    }
    catch (_: java.io.IOException) {
      false
    }
    if (!plain) {
      initProblem = "git init failed: the folder is not the plain folder it was."
      refresh()
      return@launch
    }
    val run = try {
      // The git of the search path that is not a file of the folder ([j3.git.displayGit]): nothing of the folder is run.
      val git = j3.git.displayGit(thread.projectPath).path ?: throw j3.git.GitUnavailable()
      j3.git.runProcess(thread.projectPath, listOf(git, "init", "--quiet", "--template="), 30, mapOf("GIT_TERMINAL_PROMPT" to "0"))
        .also { session.filesChanged(thread.projectPath) }
    }
    catch (_: j3.git.GitUnavailable) {
      null
    }
    if (run == null || !run.ok) {
      initProblem = "git init failed: " + j3.projects.safeLine(run?.let { j3.projects.cloneFailure(it.errors) ?: it.reason() } ?: "git was not found.")
      refresh()
      return@launch
    }
    loadRowFacts()
    tidyRow()
    decideFirstSteps()
    refresh()
    try { projectChanged() } catch (_: Exception) {}
  }

  /** Looks at the folder again, after something the user did there (`j3.json` written). */
  fun lookAgain(): Job = scope.launch(rowQueue) {
    decideFirstSteps()
    refresh()
  }

  /** Whether a clone into [path] is under way or failed: the folder is the clone's, not one that went. */
  private fun cloneOf(path: String): j3.projects.CloneTabState? = cloneTabs.of(path)?.takeIf { !(it.done && cloneTaken == it.folder) }

  /**
   * Decides whether the block is drawn, and starts the look at the folder when it is. Reads files: on [rowQueue],
   * after [loadRowFacts].
   */
  private fun decideFirstSteps() {
    val steps = firstSteps ?: return
    val thread = store.get(threadId) ?: return
    val facts = rowFacts
    val key = thread.projectPath.trimEnd('/').ifEmpty { "/" }
    val shown = facts != null && facts.path == thread.projectPath && !facts.scratch && !hasMessages(thread, store.transcript(threadId)) &&
                steps.hasNoThreadYet(key, store.list())
    noThreadYet = shown
    addedAt = if (shown) steps.addedAt(key) else null
    lookJob?.cancel()
    look = null
    lookFor = null
    // While a clone runs the folder is not there to look at.
    if (!shown || cloneOf(thread.projectPath)?.done == false) return
    lookFor = thread.projectPath
    lookJob = scope.launch { j3.projects.firstLook(Path.of(thread.projectPath), thread.agentId).collect { look = it; refresh() } }
  }

  /** The clone into this thread's folder is done: the folder is read as any project's, and the thread starts when that was asked. On [rowQueue]. */
  private fun afterClone(clone: j3.projects.CloneTabState) {
    val thread = store.get(threadId) ?: return
    if (thread.projectPath.trimEnd('/') != clone.folder || cloneTaken == clone.folder) return
    cloneTaken = clone.folder
    loadRowFacts()
    tidyRow()
    decideFirstSteps()
    refresh()
    // Only the tab that pressed starts. Asked again in the gate, where the press is taken.
    if (cloneTabs.of(clone.folder)?.let { j3.projects.startPressedIn(it, threadId) } != true) return
    // What the box holds now: the newest the view was told, written to the disk or not yet, and which writing it is.
    val (revision, known) = draftNow()
    val unread = synchronized(draftLock) { draftUnread == revision }
    val draft = if (unread) null else known ?: drafts.readChecked(threadId)
    if (draft == null) {
      // Not taken for an empty prompt, and not sent: nobody saw what it holds. The press is over.
      cloneTabs.revokeStart(clone.folder, threadId)
      notStarted = NOT_STARTED_UNREAD
      refresh()
      return
    }
    val started = startWith(revision, draft) {
      // Once for the clone, whatever number of tabs of the folder are open.
      if (!cloneTabs.claimStart(clone.folder, threadId) || draft.isEmpty) false
      else {
        // In this checkout, with what the box holds.
        applyRowChange(reload = false) { now -> if (now.wantsWorktree) RowChange({ it.copy(wantsWorktree = false, baseBranch = null) }) else null }
        true
      }
    }
    // Sent only if nothing was typed since that reading; the box is emptied only if it still holds what was sent.
    if (started) ComposerRequests.clearSent(threadId, draft)
    // A start that did not happen is over: the press does not wait for another clone.
    else cloneTabs.revokeStart(clone.folder, threadId)
  }

  /**
   * The thread is in [folder] now, the folder of a clone, or in [path] with no clone. A press of `Start after clone`
   * made for another folder is taken back: the thread that left starts nothing there.
   */
  private fun inCloneFolder(folder: String?, path: String? = folder) {
    val before = synchronized(cloneFolderLock) {
      cloneFolder.also { if (folder != null) cloneFolder = folder }
    }
    if (before != null && path != null && before != path) cloneTabs.revokeStart(before, threadId)
  }

  /** Takes the line about a start that did not happen away: the user wrote on. */
  private fun wroteOn() {
    if (notStarted == null) return
    notStarted = null
    scope.launch { refresh() }
  }

  /**
   * The tab of this view closed. From now on nothing leaves it: a clone that ends later starts nothing for a tab
   * nobody looks at, and the prompt stays a draft. Its press of `Start after clone` is taken back.
   */
  fun closed() {
    isClosed = true
    versions?.notices?.viewClosed(threadId, this)
    gate.close()
    // By the thread and not by its folder: this view may not have heard yet which folder that is.
    cloneTabs.revokeStarts(threadId)
  }

  /** The prompt as this view knows it now, and which writing of it that is: one reading. Null when this view has seen none. */
  internal fun draftNow(): Pair<Long, Draft?> = synchronized(draftLock) {
    // The newest writing may be one a press named and no write carries: it is the box's, on the disk or not.
    draftNumber to (unsavedDraft?.second ?: boxSeen?.takeIf { it.first == draftNumber }?.second ?: draftSeen)
  }

  /**
   * Sends [draft], which was read as the writing [revision], as the message that starts the thread by itself. Only
   * if nothing was typed since: the start sends what the user saw, and words typed after that cancel it and stay.
   */
  internal fun startWith(revision: Long, draft: Draft, admit: () -> Boolean = { true }): Boolean =
    deliver(draft.text, draft.attachments, steer = false, seen = revision, byItself = true, admit = admit) == Passed.SENT

  /**
   * Empties the draft, only if it is still the writing [revision]: what was typed after a message left by itself is
   * not wiped. Null when nothing was cleared.
   */
  @OptIn(DelicateCoroutinesApi::class)
  internal fun clearDraftIf(revision: Long): Job? {
    val empty = Draft("", emptyList())
    val (number, handover) = synchronized(draftLock) {
      if (draftNumber != revision) return null
      unsavedDraft = null
      draftSeen = empty
      draftMark = DraftWrites.handedOver(threadId, empty)
      ++draftNumber to draftMark
    }
    return GlobalScope.launch(Dispatchers.IO) { writeDraft(number, empty, handover) }.also { DraftWrites.track(threadId, it) }
  }

  /** Answers the agent's open question. Null [answers] dismiss it without an answer. */
  fun answerQuestion(key: String, answers: Map<String, List<String>>?): Boolean {
    // Not while the thread could not be read: the question shown may not be the one that waits.
    if (!_state.value.takesAnswers) return false
    scope.launch { session.answerQuestion(key, answers) }
    return true
  }

  /**
   * The words typed in the message box answer the question [key]. True when the agent was given them: only then the
   * box is emptied. False while the thread could not be read, and for a question that waits no longer.
   */
  suspend fun answerInWords(key: String, answers: Map<String, List<String>>): Boolean =
    if (!_state.value.takesAnswers) false else withContext(Dispatchers.Default) { session.answerQuestion(key, answers) }

  /** `Answer and build`: see [ThreadSession.answerAndBuild]. False, and nothing done, while the thread could not be read. */
  fun answerAndBuild(key: String, answers: Map<String, List<String>>): Boolean {
    if (!_state.value.takesAnswers) return false
    // In the session's own scope, not this tab's: closing the tab between the switch and the answer does not cut the step in two.
    session.answerAndBuildInSession(key, answers)
    return true
  }

  /** Picks the model [id] for the agent the thread has at the press ([forAgent]): a pick made for another agent is dropped. */
  fun selectModel(id: String, forAgent: String? = store.get(threadId)?.agentId): Job =
    // In the order of the presses, with a change of the agent among them.
    scope.launch(rowQueue) { session.selectModel(id, forAgent) }

  /** Presses the switch `Normal | Plan`: see [modeAfterToggle]. Nothing happens for an agent with no plan mode. */
  fun togglePlan() {
    val now = _state.value
    val next = modeAfterToggle(now.permissionMode, now.modeBeforePlan, now.shownModes.entries.mapNotNull { it.mode })
    if (next != now.permissionMode) selectPermissionMode(next)
  }

  fun selectPermissionMode(mode: PermissionMode) {
    scope.launch { session.selectPermissionMode(mode) }
  }

  /**
   * What going back to before the message [messageKey] would do, for the dialog that asks. Null when it is not on
   * offer: a turn runs, or the message is not one to go back to. Asks git how many files would change, off the UI thread.
   */
  suspend fun rewindOffer(messageKey: String): RewindOffer? {
    // All of it off the UI thread: whether a thread has a project is asked of the file system.
    return withContext(Dispatchers.IO) {
      // Waits for a turn that just ended to let go of the session. Still not let go: what the files would do is not
      // known yet, and nothing is offered, rather than an offer that says the snapshot is gone.
      val changed = session.changedSince(messageKey)
      if (changed == null && session.busy) return@withContext null
      val thread = store.get(threadId) ?: return@withContext null
      rewindOffer(thread, store.transcript(threadId), messageKey, changed)
    }
  }

  /** Cuts the conversation back to before [messageKey], with the files when [restoreFiles], and puts the message in the box. */
  fun rewind(messageKey: String, restoreFiles: Boolean): Job = scope.launch(Dispatchers.IO) {
    session.rewind(messageKey, restoreFiles)?.let { ComposerRequests.type(threadId, it) }
  }

  /**
   * Takes the cut [cutKey] back, while it still can be. The message that the rewind put into the box stands in the
   * conversation again: it leaves the box, unless the user changed it there.
   */
  fun undoRewind(cutKey: String): Job = scope.launch(Dispatchers.IO) {
    val items = store.transcript(threadId)
    val from = (items.firstOrNull { it.key == cutKey } as? TranscriptItem.Cut)?.fromKey
    val message = items.firstOrNull { it.key == from } as? TranscriptItem.UserMessage
    if (session.undoRewind(cutKey) && message != null) ComposerRequests.unsay(threadId, message.text)
  }

  /** Picks the effort [id] for the agent the thread has at the press, as [selectModel] does. */
  fun selectEffort(id: String, forAgent: String? = store.get(threadId)?.agentId): Job = scope.launch(rowQueue) { session.selectEffort(id, forAgent) }

  private companion object {
    /** No writing of the prompt: the numbers of writings begin at 0. */
    const val NO_WRITING = -1L
    /** How long a box that is drawn waits for the writes of its draft before it reads the disk. */
    const val DRAFT_WAIT_MS = 2_000L
    const val DRAFT_WRITE_MS = 500L
    const val LIMIT_TICK_MS = 20_000L
    const val QUICK_WATCH_MS = 2_000L
    const val PASTED_VIEW_LIMIT = 2 * 1024 * 1024
  }

  private fun read(look: StoreLook): ChatState {
    // Before anything else is read: what is offered from a state that is older than its mark would pass for a new one.
    val offers = session.offers.value
    val replied = session.replies.now.value?.takeIf { it.reply.number == offers }
    // One look: the messages and what holds them are of one moment.
    val waiting = session.queueNow()
    rebuilds++
    val thread = look.thread
    val running = thread?.state == ThreadState.WORKING || thread?.state == ThreadState.WAITING
    val all = look.transcript
    // What a cut hides is in the file and nowhere on show: not drawn, not found, not recalled.
    val items = visibleItems(all)
    val agents = allAgents()
    val agent = agents.firstOrNull { it.id == thread?.agentId }
    // Only where the agents are known at all: a view made without them goes by the name it was given.
    val missing = if (thread != null && agents.isNotEmpty() && agent == null) j3.agents.missingAgentNotice(thread.agentId) else null
    val facts = rowFacts?.takeIf { it.path == thread?.projectPath }
    val scripts = quick?.takeIf { it.workDir == thread?.workDir }
    val scratch = facts?.scratch ?: scripts?.scratch
    val decisions = j3.threads.decisions(all)
    val question = openQuestion(items, running)
    val requests = openRequests(items, running, question != null, thread?.permissionMode ?: PermissionMode.SUPERVISED)
    // Until the agent has started, what it listed the last time it ran. Never another agent's list.
    // Nor the list of the same id as it was set up before: an agent the user added is its command.
    val kept = knownNow?.takeIf { thread != null && it.agentId == thread.agentId && it.command == agent?.custom?.command && session.promptCapabilities.value == null }?.known
    val (models, modelsKept) = shownChoices(session.models.value, kept?.models)
    val (shownEfforts, effortsKept) = shownChoices(session.efforts.value, kept?.efforts.takeIf { session.models.value.isEmpty() })
    // Part 46: what the Model section says while it has no list, and a pick that the newest list lacks.
    val started = session.promptCapabilities.value != null
    val ofThread = knownNow?.takeIf { thread != null && it.agentId == thread.agentId && it.command == agent?.custom?.command }
    val checking = thread != null && checks?.running?.value?.contains(thread.agentId) == true
    val listedNone = ofThread?.mark?.listedNone == true && ofThread.known?.models.isNullOrEmpty()
    val note = if (thread == null) null else modelsNote(models, started, checking, j3.agents.checksModels(thread.agentId) && checks != null, listedNone = listedNone)
    // No efforts while the models are looked for: the board draws none until the list is there.
    val efforts = if (note == ModelsNote.LOOKING) emptyList() else shownEfforts
    // A model set by its full ID is the row that the agent takes it for.
    val modelId = thread?.let { j3.agents.listedModel(it.agentId, it.modelId, models) }
    val gonePicked = if (thread == null) null else gonePick(modelId, models, started || thread.sessionId != null || thread.modelUnlisted, ofThread?.known?.dropped.orEmpty(), ofThread?.known?.current, agent?.name ?: agentName, listedNone = listedNone && models.isEmpty())
    val row = if (thread == null || facts == null) null else newThreadChoices(
      thread, hasMessages(thread, all), look.projects, facts.isRepository, facts.branches, facts.scratch,
      if (agents.isEmpty()) listOf(thread.agentId to agentName) else agents.map { it.id to it.name },
      detached = isDetached(facts.isRepository, facts.unread, facts.detached),
    ).copy(checkoutBranch = facts.current, gitUnread = facts.unread, gitMissing = facts.missing, lastReportedModel = chosen(models, kept?.current)?.label)
    val first = thread?.let { firstStepsOf(it, all) }
    // Under the box of a thread that has no message, once its project has a thread to start from.
    val source = if (thread == null || facts == null || row?.locked != false || first != null) null
                 else if (thread.continues != null) store.get(thread.continues)
                 else continueCandidate(look.threads, thread, ::hasBegun, scratch = facts.scratch)
    val noAgent = thread?.agentStandIn == true && row?.locked != true
    val live = session.liveWork.value
    val background = backgroundRows(all)
    val followed = liveFollowed(live)
    // A task that left the running ones is not stopping any more, and a press is forgotten after its time.
    val runs = backgroundRunning(background, followed).map { it.taskId }.toSet()
    val stopping = live.live.filter { it.state == j3.sessions.LiveState.STOPPING && it.taskId in runs }.associate { it.taskId to it.lastSignalAt }
    val asked = if (thread == null || thread.archivedAt != null || thread.state == ThreadState.SETTLED) null else j3.talk.openQuestionSet(items, thread.questionsEndedAt)
    return ChatState(
      // Of the whole transcript: a command that a cut hides still runs.
      live = live,
      background = background,
      followed = followed,
      stopping = stopping,
      pendingDecisions = if (thread == null || thread.archivedAt != null || thread.state == ThreadState.SETTLED) emptyList()
                         else decisions.filter { it.reply == null }.map { it.decision },
      decisionQuestions = decisions.associate { it.decision.id to it.decision.question },
      questions = asked,
      questionsAside = asked?.let { items.subList(items.indexOfLast { item -> item.key == "qset-${it.id}" } + 1, items.size) }?.lastOrNull { it is TranscriptItem.UserMessage && !it.stop }?.key,
      issue = thread?.let { j3.talk.issueOnCard(it) },
      issueAgent = thread?.agentId.orEmpty(),
      boardAsk = thread?.let { now -> j3.talk.boardOnCard(now)?.let { BoardPickerCardState(j3.talk.projectName(now.projectPath), boardRepo(now), it) } },
      issuesAgain = thread?.issueChanges.orEmpty().filter { it.canTryAgain }.mapTo(HashSet()) { it.id },
      questionSets = items.mapNotNull { (it as? TranscriptItem.Notice)?.questionSet }.associateBy { it.id },
      waits = thread?.waits?.filter { it.outcome == null }.orEmpty().takeIf { thread?.archivedAt == null && thread?.state != ThreadState.SETTLED }.orEmpty(),
      continueStrip = thread?.takeIf { it.archivedAt == null && it.state != ThreadState.SETTLED }?.let { ContinueStripState.from(it) },
      reviewOf = thread?.reviewOf,
      reviewedThere = thread?.reviewOf?.let { store.get(it.threadId) } != null,
      readOnlyTip = thread?.takeIf { it.isReview }?.let { j3.review.readOnlyTip(it.agentId, j3.agents.AgentDefinitions.byId(it.agentId)?.name ?: it.agentId, it.permissionMode) }.orEmpty(),
      startedThreads = startedThreads(items, store::get) { id -> agents.firstOrNull { it.id == id }?.name },
      reviewOfPull = thread?.reviewOfPull,
      lastAnswer = if (thread?.reviewOfPull == null) null else j3.talk.lastAnswer(items, running),
      gone = gone,
      settled = thread?.state == ThreadState.SETTLED,
      openRequests = requests.count,
      enter = requests.enter,
      turn = turnOf(items),
      finishedAt = if (running) null else thread?.finishedAt,
      skills = j3.threads.skillsOfTurn(items),
      skillsOffered = skillsRead?.takeIf { thread != null && it.agentId == thread.agentId && it.folder == thread.workDir }?.list.orEmpty(),
      skillsReader = readSkills != null && thread != null && hasSkillsReader(thread.agentId),
      usedSkills = j3.ui.details.usedSkills(items),
      skillAgent = j3.setup.agentKind(j3.setup.setupAgent(thread?.agentId.orEmpty())),
      modeBeforePlan = thread?.modeBeforePlan,
      quick = if (scripts == null) QuickActions.NONE else quickActions(scripts.actions, scripts.scratch),
      place = if (thread == null || scratch == null) emptyList() else placeLine(thread.projectPath, scratch, thread.worktreePath != null, thread.branch, thread.baseBranch),
      placeHasBranch = thread?.branch != null && scratch == false,
      title = thread?.title ?: "",
      items = items,
      blocks = chatBlocks(items, running, planMode = thread?.permissionMode == PermissionMode.PLAN, workDir = thread?.workDir,
                          agentOf = thread?.let { turnAgents(all, it) { id -> agents.firstOrNull { a -> a.id == id }?.name } }),
      running = running,
      canSend = thread != null && !running && missing == null,
      missingAgent = missing,
      models = withOwnModel(models, modelId, gone = gonePicked != null),
      modelsKept = modelsKept || effortsKept,
      // Also while the new list is read.
      modelsOlder = modelsKept && models.isNotEmpty() && ofThread != null && (ofThread.waitsForAdapter || checking && checks?.isOfOtherAdapter(ofThread.agentId, ofThread.mark) == true),
      modelsNote = note,
      modelsLeaveHistory = thread != null && j3.agents.checkLeavesHistory(thread.agentId),
      gonePick = gonePicked,
      modelId = modelId,
      agentName = agent?.name ?: if (missing != null) thread!!.agentId else agentName,
      permissionMode = thread?.permissionMode ?: PermissionMode.SUPERVISED,
      permissionModes = agent?.modes ?: modes,
      shownModes = j3.sessions.shownModes(
        agent,
        modes,
        session.reportedModes.value,
        thread?.permissionMode ?: PermissionMode.SUPERVISED,
        known = if (session.reportedModes.value != null) null else agent?.takeIf { it.learnsModes }?.let { def ->
          agentModes[def.id]?.takeIf { (cmd, _) -> cmd == def.custom?.command }?.second
        },
      ),
      efforts = efforts,
      effortId = thread?.effortId,
      comments = if (thread == null) emptyList() else comments.pending(threadId),
      cuts = items.filterIsInstance<TranscriptItem.Cut>().associate { it.key to cutLine(all, it, running) },
      queued = waiting.messages, queueHold = waiting.hold, queueReason = waiting.reason,
      turnStartedAt = thread?.turnStartedAt,
      workDir = thread?.workDir,
      commands = session.commands.value,
      canSteer = session.canSteer.value,
      question = question,
      usage = thread?.usage,
      limit = thread?.let { limitBanner(it, agent?.name ?: agentName, now()) },
      continueLabel = thread?.let { continueLabel(it) },
      agentNames = if (agents.isEmpty()) agentNames else agents.map { it.name },
      newThread = row,
      // Of the project the thread is in now, and of threads that are still in it: a thread that is deleted or moved takes its prompt with it.
      recent = firsts.takeIf { thread != null && row?.locked == false && first == null && it.project == thread.projectPath }?.let { read ->
        val at = System.currentTimeMillis()
        recentPrompts(stillOffered(read.prompts, thread!!.projectPath) { id -> store.get(id)?.projectPath }, draftNow().second?.text.orEmpty(), at).map { recentCard(it, at) to it.text }
      }.orEmpty(),
      // A chosen card names the branch only while the row starts the worktree from it.
      continueCard = source?.let {
        val chosen = thread?.continues == it.id
        continueCard(it, it.branch != null && (if (chosen) row?.worktree == true && row.baseBranch == it.branch else facts?.branches?.contains(it.branch) == true), chosen)
      },
      continueSource = source?.id,
      // Of the folder the thread works in now: what was selected in another, before the thread was moved, is not its.
      selection = if (thread == null) null else selections.shown(threadId, thread.workDir),
      pinned = if (thread == null) emptyList() else selections.pinned(threadId, thread.workDir),
      quotes = quotes.of(threadId), quotesNote = quotes.note(threadId), offersNotSaved = offersNotSaved.toSet(),
      takes = session.promptCapabilities.value ?: PromptCapabilities(images = true),
      filesListing = synchronized(fileLock) { filesLoading && fileList == null },
      filesRevision = synchronized(fileLock) { filesRevision },
      firstSteps = first,
      notStarted = notStarted,
      startProblem = session.startProblem.value,
      noAgent = noAgent,
      visit = thread?.let { visitStrip(it, agent?.name ?: agentName, session.visitProblem.value) },
      installLine = if (thread == null || missing != null || noAgent) null else installLineOf(thread, agent?.name ?: agentName, running),
      switchLine = if (thread == null || missing != null) null else if (noAgent) noAgentLine().takeIf { asksForAgent.value } else switchLine(
        thread, agent?.name ?: agentName, session.switchProblem.value, waiting.messages.count { it.from == null }, signIns.offered(agent?.id ?: thread.agentId),
        idle = !running && thread.state != ThreadState.SETTLED, cut = items.any { it is TranscriptItem.Cut },
        replies = items.any { it is TranscriptItem.AgentMessage || it is TranscriptItem.ToolCall }, queued = waiting.messages.mapTo(HashSet()) { it.id },
      ),
      answers = if (thread == null) null else agent?.let { j3.sessions.identityOf(it).copy(id = thread.agentId) },
      approvedForOther = if (thread == null) emptyMap() else approvals(waiting.messages, thread, agent, agents),
      opening = thread?.opening == true,
      mustPickAgain = session.switchProblem.value?.kind == j3.sessions.SwitchProblem.Kind.CHANGED,
      lastModel = if (thread?.opening != true || thread.modelId != null) null
                  else chosen(models, kept?.current)?.let { modelButtonLabel(agent?.name ?: agentName, it, chosen(efforts, thread.effortId ?: kept?.currentEffort)) },
      refusedAgents = if (thread == null) emptyMap() else refusedAgents(thread, row?.locked == true, agents),
      buildRefused = session.buildRefused.value,
      // Made from what is known of the thread, by fixed rules: no model is asked, and nothing is sent.
      suggestions = if (thread == null || missing != null || first != null || replied == null || replied.reply.folder != thread.workDir || waiting.messages.isNotEmpty() || decisions.any { it.reply == null }) emptyList()
                    else suggestionsAfter(replied, suggestionInput(thread, items, running, requests.count, uncommittedAfterTurn(thread, running))),
      suggestionsOf = replied?.reply?.number, offers = offers,
    )
  }

  /** The head and block of [thread], while its project has had no thread, or while a clone makes its folder. */
  private fun firstStepsOf(thread: J3Thread, all: List<TranscriptItem>): FirstStepsState? {
    val clone = cloneOf(thread.projectPath)
    if (!noThreadYet && clone == null) return null
    if (hasMessages(thread, all)) return null
    // Another thread of the project has started: the project has its first thread. The store's memory only.
    val key = thread.projectPath.trimEnd('/')
    if (store.list().any { it.id != threadId && it.projectPath.trimEnd('/') == key && j3.projects.threadStarted(it) }) return null
    val path = thread.projectPath.trimEnd('/')
    return FirstStepsState(
      name = path.substringAfterLast('/').ifEmpty { path }, folder = j3.projects.homeAsTilde(path),
      added = addedAt?.let { j3.projects.addedWhen(it, System.currentTimeMillis()) },
      look = look?.takeIf { lookFor == thread.projectPath && clone == null }, clone = clone, initProblem = initProblem,
      gitMissing = rowFacts?.takeIf { it.path == thread.projectPath }?.missing == true,
    )
  }

  /** `Try again` after a stay in the terminal whose conversation did not open again (#30). */
  fun returnAgain() {
    scope.launch(Dispatchers.IO) { session.tryReturnAgain() }
  }

  /** `Start new with the visible conversation`: the agent gets a new conversation, with the next message. */
  fun startNewAfterVisit() {
    scope.launch(Dispatchers.IO) { session.startNewAfterVisit() }
  }

  // Last in the class, after every property has its value: what is started here reads the thread at once, on
  // other threads, and a property written further down would still be nothing for it then (a thread that "could
  // not be read" for no reason of its own).
  init {
    versions?.let { v ->
      v.notices.viewOpened(threadId, this)
      scope.launch(Dispatchers.IO) {
        kotlinx.coroutines.flow.merge(_state, v.notices.notices, v.notices.ends, v.ready, v.updates, v.refused, v.gate.holds, v.gate.changing, session.ranVersion, session.liveWork, session.refusedModel, session.waitsForProgram)
          .collect { lookAtVersions(v) }
      }
    }
    // A card that says it runs, from a run of the app before this one: its command is not this app's to wait for.
    scope.launch(Dispatchers.IO) { runCards.settleStale(threadId) }
    scope.launch(Dispatchers.IO) { refresh() }
    // The revision cannot skip the last change, so the view never ends up showing a finished turn as running.
    scope.launch { store.revision.collect { refreshForStore() } }
    scope.launch { session.models.collect { refresh() } }
    scope.launch { session.efforts.collect { refresh() } }
    scope.launch { session.reportedModes.collect { refresh() } }
    scope.launch { comments.revision.collect { refresh() } }
    scope.launch { session.queue.collect { refresh() } }
    scope.launch { session.visitProblem.collect { refresh() } }
    scope.launch { session.offers.collect { refresh() } }
    scope.launch { session.replies.now.collect { refresh() } }
    // The live work can change with no write of the store (a turn's end): the view reads it again.
    scope.launch { session.liveWork.collect { refresh() } }
    scope.launch { session.commands.collect { refresh() } }
    scope.launch { session.promptCapabilities.collect { refresh() } }
    scope.launch { session.canSteer.collect { refresh() } }
    scope.launch { session.startProblem.collect { refresh() } }
    scope.launch { session.switchProblem.collect { refresh() } }
    scope.launch(Dispatchers.IO) { agentsThere.now.collect { takeFirstAgent(it); refresh() } }
    scope.launch { installs.runs.collect { refresh() } }
    scope.launch { session.buildRefused.collect { refresh() } }
    scope.launch { selections.changes.collect { refresh() } }
    scope.launch { quotes.changes.collect { refresh() } }
    // The skills are the agent's in the folder the thread works in: read again when either is another.
    if (readSkills != null) scope.launch {
      store.revision.map { store.get(threadId)?.let { it.agentId to it.workDir } }.distinctUntilChanged().collect { if (it != null) readSkillsAgain() }
    }
    // A check of an agent's models began or ended: the Model section says so, and shows what it found.
    checks?.let { c -> scope.launch { c.running.collect { launch(rowQueue) { loadKnown(ask = false); refresh() } } } }
    if (agentsChanged != null) scope.launch {
      agentsChanged.collect {
        refresh()
        // An agent that was set up anew has a list of its own, or none.
        launch(rowQueue) {
          loadKnown()
          loadModes()
          refresh()
        }
      }
    }
    // `Stopping…` ends by itself when the task did not end. Each view of the thread looks: the press can be of another view.
    scope.launch(Dispatchers.IO) {
      while (true) {
        delay(stopTickMs)
        if (_state.value.stopping.isNotEmpty()) refresh()
      }
    }
    // "resets in…" moves with the clock, and the note goes when the limit has reset.
    scope.launch {
      while (true) {
        delay(LIMIT_TICK_MS)
        if (_state.value.limit != null) refresh()
      }
    }
    scope.launch(rowQueue) {
      loadKnown()
      loadRowFacts()
      tidyRow()
      decideFirstSteps()
      refresh()
      loadFirsts()
      refresh()
    }
    // The folder can be added again while this tab is open: the line then says that add.
    firstSteps?.let { steps ->
      scope.launch {
        steps.revision.collect {
          launch(rowQueue) {
            val key = store.get(threadId)?.projectPath?.trimEnd('/')?.ifEmpty { "/" }
            if (noThreadYet && key != null) {
              addedAt = steps.addedAt(key)
              refresh()
            }
          }
        }
      }
    }
    // `Added just now` moves with the clock: drawn again when what it says changes next.
    scope.launch {
      while (true) {
        val at = addedAt
        if (at == null) delay(ADDED_LOOK_MS)
        else {
          // Never longer than a look: the time can be replaced by a newer add meanwhile.
          delay(minOf(j3.projects.addedChangesIn(at, System.currentTimeMillis()), ADDED_LOOK_MS))
          if (_state.value.firstSteps?.added != null) refresh()
        }
      }
    }
    // The clone of the folder: drawn as it goes, and taken when it is done.
    scope.launch {
      cloneTabs.state.collect { clones ->
        val clone = store.get(threadId)?.let { clones[it.projectPath.trimEnd('/')] }
        // Known before the clone is drawn: a press made the moment it shows is taken back when the tab closes.
        inCloneFolder(clone?.folder)
        refresh()
        if (clone?.done == true) launch(rowQueue) { afterClone(clone) }
      }
    }
    // The thread can be given another project while a clone runs: its press stays with the folder it left.
    scope.launch { store.revision.collect { store.get(threadId)?.let { inCloneFolder(cloneTabs.of(it.projectPath.trimEnd('/'))?.folder, it.projectPath.trimEnd('/')) } } }
    reloadQuick()
    // The thread gets its worktree with its first message: the scripts are then the ones of that folder.
    scope.launch { store.revision.collect { if (quick?.let { it.workDir != store.get(threadId)?.workDir } == true) reloadQuick() } }
    // The file can change with nobody telling j3: an agent edits it, a rewind puts it back, the user saves it. A
    // button must not run a command the file no longer has. One look at the file's date and size, off the UI thread.
    scope.launch(quickQueue) {
      while (true) {
        delay(QUICK_WATCH_MS)
        checkFolder()
        val seen = quick ?: continue
        val thread = store.get(threadId) ?: continue
        if (seen.scratch) continue
        if (thread.workDir != seen.workDir || runCatching { commandsStamp(thread) }.getOrNull() != seen.stamp) loadQuick()
      }
    }
  }
}
