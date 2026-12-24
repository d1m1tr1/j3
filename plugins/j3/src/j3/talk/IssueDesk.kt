package j3.talk

import com.intellij.diagnostic.rethrowControlFlowException
import j3.threads.DurableKind
import j3.threads.DurableMessage
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.scheduleDurableMessage
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.text.MessageFormat
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.ResourceBundle

/*
 * What becomes of a change on GitHub that an agent asked for, and of the question for a project's board (#92; board FluentTools, F5 and F6): the
 * presses of the user, the line in the conversation, and what the agent is told. The calls of the agent are in [TalkService.issues].
 */

private val words by lazy { ResourceBundle.getBundle("messages.J3Issues") }

internal fun issueWord(key: String, vararg args: Any): String =
  if (args.isEmpty()) words.getString(key) else MessageFormat(words.getString(key), java.util.Locale.ROOT).format(args.map { "$it" }.toTypedArray())

/** The question which board of GitHub belongs to the project of a thread, as it waits for the user. */
@Serializable
data class BoardAsk(
  val boards: List<GitHubBoardOption> = emptyList(),
  /** `gh` may not read boards: the card shows the command that changes it. */
  val noRight: Boolean = false,
  /** Why there are no boards to pick from; null when they were read. */
  val problem: String? = null,
  val sourceKey: String? = null,
)

/** The most changes of a thread that wait for the user. */
internal const val ISSUE_CARDS_MAX = 3

private fun over(status: IssueChangeStatus) = status != IssueChangeStatus.PENDING_CARD && status != IssueChangeStatus.SENDING

/** The change whose card is shown: the one that is being made, else the first that waits. Null for none, and in a settled thread. */
internal fun issueOnCard(thread: J3Thread): IssueChangeRecord? =
  if (thread.archivedAt != null || thread.state == ThreadState.SETTLED) null
  else thread.issueChanges.filter { it.asked }.let { all -> all.firstOrNull { it.status == IssueChangeStatus.SENDING } ?: all.firstOrNull { it.status == IssueChangeStatus.PENDING_CARD } }

/** The question for the board that is shown; null for none. */
internal fun boardOnCard(thread: J3Thread): BoardAsk? = thread.boardAsk.takeIf { thread.archivedAt == null && thread.state != ThreadState.SETTLED }

/** What [thread] waits for from the user before something happens on GitHub, as a question; null for nothing. No text of the change is in it. */
internal fun asksOnGitHub(thread: J3Thread): String? =
  issueOnCard(thread)?.takeIf { it.status == IssueChangeStatus.PENDING_CARD }?.let(::issueQuestion)
  ?: boardOnCard(thread)?.let { issueWord("board.which", projectName(thread.projectPath)) }

/** `Comment on #92?` */
internal fun issueQuestion(record: IssueChangeRecord): String = issueWord("card.${record.act.name.lowercase()}", record.number ?: "")

/** What waits for the user in [thread] ends with it, and so does the permission. A change that is being made goes on. */
internal fun endIssuesOfSettled(thread: J3Thread): J3Thread = thread.copy(
  issueChanges = thread.issueChanges.map { if (it.status == IssueChangeStatus.PENDING_CARD) it.withdrawn() else it.copy(canTryAgain = false) },
  issueAutoGrant = null, boardAsk = null, boardLater = false,
)

/** Takes away the cards that were asked for in the turns that a rewind hides. */
internal fun dropRewoundIssues(thread: J3Thread, hidden: Set<String>): J3Thread = thread.copy(
  issueChanges = thread.issueChanges.map { if (it.status == IssueChangeStatus.PENDING_CARD && it.sourceKey in hidden) it.withdrawn() else it },
  boardAsk = thread.boardAsk?.takeUnless { it.sourceKey in hidden },
)

private fun IssueChangeRecord.withdrawn() = copy(status = IssueChangeStatus.CANCELLED, canTryAgain = false, told = true, bodyShown = bodyShown?.take(200), oldBody = null)

/**
 * Says the end of [record] once: its line in the conversation, on the disk, and with [toAgent] a message for the agent. A cancelled one goes with the
 * next message of the user's, any other as an answer does. When j3 ends in between, the next start does it again ([IssueDesk.recover]).
 */
internal fun sayIssueEnd(store: ThreadStore, threadId: String, record: IssueChangeRecord, toAgent: Boolean, now: Long) {
  if (!over(record.status) || record.told) return
  // An older attempt says nothing over a newer one, and what went away says nothing at all.
  if (store.get(threadId)?.issueChanges?.none { it.id == record.id && it.attempts == record.attempts && over(it.status) && !it.told } != false) return
  val line = record.copy(bodyShown = null, oldBody = null, labels = emptyList(), told = true)
  if (!store.appendFlushed(threadId, TranscriptItem.Notice("issue-end-${record.id}", record.resultLine.orEmpty(), isError = false, issueEnd = line))) return
  val said = issueChangeAgentSentence(record)
  store.note(threadId) { current ->
    if (current.issueChanges.none { it.id == record.id && it.attempts == record.attempts && !it.told }) return@note current
    val told = current.copy(issueChanges = current.issueChanges.map { if (it.id == record.id) it.copy(told = true, oldBody = null) else it })
    if (!toAgent || said == null) told
    else scheduleDurableMessage(told, DurableMessage(
      "issue-${record.id}-${record.attempts}", said, if (record.status == IssueChangeStatus.CANCELLED) DurableKind.PASSIVE_NOTE else DurableKind.USER_PRESSED,
      createdAt = now, sourceKey = record.sourceKey,
    )).thread
  }
}

/** The presses of the user, and what follows of them. [runner] runs `gh`; [onTold]: a message waits for the agent of a thread. */
internal class IssueDesk(
  private val store: ThreadStore,
  private val repoOf: (J3Thread) -> String?,
  private val runner: (args: List<String>, stdin: String?) -> Pair<GhCommandOutput?, GhFailure>,
  private val board: (projectPath: String) -> ProjectBoardChoice?,
  private val saveBoard: (projectPath: String, ProjectBoardChoice?) -> Unit,
  private val mask: (threadId: String) -> (String) -> String,
  private val clock: () -> Long,
  private val onTold: (threadId: String) -> Unit,
) {
  private val read: (List<String>) -> Pair<GhCommandOutput?, GhFailure> = { runner(it, null) }

  /** A button of the card of [recordId], or `Try again` on its line. It blocks until GitHub answered. A second press on the same change does nothing. */
  fun press(threadId: String, recordId: String, action: IssueCardAction): IssueChangeRecord? = synchronized(issueThreadLock(threadId)) {
    val thread = store.get(threadId) ?: return null
    if (thread.archivedAt != null || thread.state == ThreadState.SETTLED) return null
    var meta: IssueBoardMeta? = null
    val ended = handleIssueCardAction(
      store, threadId, recordId, action, mask = { mask(threadId) }, now = clock(),
      boardMeta = { record -> fetchIssueBoardMeta(record.repo, record.number ?: 0, board(thread.projectPath), runner).also { meta = it.first } },
      currentBoardId = { board(thread.projectPath)?.boardId },
      // The repository of the project as it is now: with another one the change is not sent.
      fetchContext = { record ->
        val repo = repoOf(thread)
        // No repository, or none that is known: it is another one than the card names.
        if (repo == null) IssueRepoContext(record.repo, "", record.accountHash, record.isPublic) to GhFailure.NONE
        else fetchLiveIssueRepoContext(repo, record.number, meta ?: IssueBoardMeta(), read)
      },
      runner = runner,
    ) ?: return null
    // The main button is a word of the user's: the agent may go on by itself again.
    if (action != IssueCardAction.CANCEL && store.get(threadId) != null) store.note(threadId) { j3.threads.resetAutoContinueOnAnswers(it) }
    say(threadId, ended, toAgent = true)
  }

  /** Looks once more when it is not known whether [record] was made, and says its end. */
  fun say(threadId: String, record: IssueChangeRecord, toAgent: Boolean): IssueChangeRecord = synchronized(issueThreadLock(threadId)) {
    if (!over(record.status) || record.told) return record
    val known = if (record.status == IssueChangeStatus.NOT_KNOWN) found(record, store.get(threadId)) ?: record else record
    if (known !== record) store.setIssueChanges(threadId) { all -> all.map { if (it.id == known.id && it.attempts == known.attempts) known else it } }
    sayIssueEnd(store, threadId, known, toAgent, clock())
    if (toAgent) onTold(threadId)
    known
  }

  /** What an earlier run of j3 did not get to say: cards that nobody answered, and changes of which it is not known whether they were made. */
  fun recover() {
    for (thread in store.list()) for (record in thread.issueChanges) if (over(record.status) && !record.told) try {
      say(thread.id, record, toAgent = true)
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      com.intellij.openapi.diagnostic.Logger.getInstance(IssueDesk::class.java).warn("j3: the end of a change on GitHub was not said (${e.javaClass.simpleName})")
    }
  }

  /** [record] as made, when GitHub shows that it was: only reads. Null when it is not there: the request can still arrive. */
  private fun found(record: IssueChangeRecord, thread: J3Thread?): IssueChangeRecord? {
    fun get(path: String): JsonElement? = read(listOf("api", "--hostname", "github.com", path)).let { (res, fail) ->
      if (res == null || fail != GhFailure.NONE) null else try { Json.parseToJsonElement(res.stdout) } catch (_: Exception) { null }
    }
    fun JsonObject.text(key: String) = (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
    fun same(text: String?, hash: String?) = hash == null || sha256Hex(text.orEmpty()) == hash || sha256Hex(text.orEmpty().replace("\r\n", "\n")) == hash
    fun mine(item: JsonObject) = (item["user"] as? JsonObject)?.text("id")?.let { sha256Hex("github.com\u0000$it") } == record.accountHash
    // GitHub's times are whole seconds. One from before the send is another one; when the clocks differ it stays not known.
    val since = Instant.ofEpochMilli(record.sentAt ?: record.createdAt).truncatedTo(ChronoUnit.SECONDS)
    fun fresh(item: JsonObject) = item.text("created_at")?.let { try { !Instant.parse(it).isBefore(since) } catch (_: Exception) { false } } == true
    fun list(path: String) = (get(path) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    fun made(number: Int?, url: String?) = record.copy(
      status = IssueChangeStatus.SUCCEEDED, number = number, url = url, canTryAgain = false,
      resultLine = doneWords(record.act, number, if (record.act == IssueAct.CREATE) record.title else null, record.toColumn),
    )
    return when (record.act) {
      IssueAct.COMMENT -> list("repos/${record.repo}/issues/${record.number}/comments?since=$since&per_page=100").singleOrNull { mine(it) && fresh(it) && same(it.text("body"), record.bodyHash) }
        ?.let { made(record.number, it.text("html_url")) }
      IssueAct.CREATE -> list("repos/${record.repo}/issues?state=all&sort=created&direction=desc&per_page=100")
        .singleOrNull { "pull_request" !in it && mine(it) && fresh(it) && same(it.text("title"), record.titleHash) && same(it.text("body"), record.bodyHash) }
        ?.let { made(it.text("number")?.toIntOrNull(), it.text("html_url")) }
      IssueAct.MOVE -> fetchIssueBoardMeta(record.repo, record.number ?: 0, thread?.let { board(it.projectPath) }?.takeIf { it.boardId == record.boardId }, runner).first
        ?.takeIf { it.cardId != null && it.column != null && it.column == record.toColumn }?.let { made(record.number, issueUrl(record)) }
      IssueAct.EDIT, IssueAct.CLOSE, IssueAct.REOPEN -> (get("repos/${record.repo}/issues/${record.number}") as? JsonObject)?.takeIf { now ->
        when (record.act) {
          IssueAct.CLOSE -> now.text("state") == "closed"
          IssueAct.REOPEN -> now.text("state") == "open"
          else -> same(now.text("title"), record.titleHash) && same(now.text("body"), record.bodyHash) &&
            (!record.labelsPresent || (now["labels"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.text("name") }.toSet() == record.labels.toSet())
        }
      }?.let { made(record.number, it.text("html_url")) }
    }
  }

  /** The boards of [repo] to pick from, as a question. */
  private fun boardsOf(repo: String?, sourceKey: String?): BoardAsk {
    if (repo == null) return BoardAsk(problem = issueWord("git.noRepo"), sourceKey = sourceKey)
    val (boards, fail) = fetchGitHubBoards(repo, runner)
    return when (fail) {
      GhFailure.NONE -> BoardAsk(boards, problem = if (boards.isEmpty()) issueWord("board.empty") else null, sourceKey = sourceKey)
      GhFailure.NO_SCOPE -> BoardAsk(noRight = true, sourceKey = sourceKey)
      else -> BoardAsk(problem = ghErrorSentence(fail), sourceKey = sourceKey)
    }
  }

  /** The boards of the project of [projectPath], for Settings. */
  fun boards(projectPath: String, repo: String?): BoardAsk = boardsOf(repo, null)

  /** Puts the question for the board of the project of [threadId], as an agent needs it for the first time, or as the user asks for it. */
  fun askForBoard(threadId: String, sourceKey: String? = null) {
    val thread = store.get(threadId) ?: return
    val ask = boardsOf(repoOf(thread), sourceKey)
    store.note(threadId) { if (it.archivedAt != null || it.state == ThreadState.SETTLED) it else it.copy(boardAsk = ask, boardLater = false) }
  }

  /** `Look again`. */
  fun lookAgain(threadId: String) {
    val was = store.get(threadId)?.boardAsk ?: return
    val ask = boardsOf(store.get(threadId)?.let(repoOf), was.sourceKey)
    // Answered meanwhile: it does not come back.
    store.note(threadId) { if (it.boardAsk != was) it else it.copy(boardAsk = ask) }
  }

  /** The user picked [picked], or with null `No board for this project`. Nothing is moved: the agent gets the columns and calls again. */
  fun pick(threadId: String, picked: GitHubBoardOption?) = synchronized(boardLock) {
    val thread = store.get(threadId) ?: return
    val ask = thread.boardAsk ?: return
    if (picked != null && (picked !in ask.boards || !picked.hasStatusField)) return
    store.note(threadId) { j3.threads.resetAutoContinueOnAnswers(it) }
    choose(thread.projectPath, picked, pressedIn = threadId)
  }

  private val boardLock = Any()

  /**
   * Every thread of the project that asks for its board has the answer: [picked], or null for none. The press is the user's word in the thread
   * [pressedIn] alone. In another one the agent goes on without them: it counts so, and waits for `Continue` where they stopped it.
   */
  private fun answer(projectPath: String, picked: GitHubBoardOption?, pressedIn: String?) {
    val name = projectName(projectPath)
    val said = if (picked == null) "The user says that $name has no board on GitHub. Nothing was moved."
      else "The user picked the board \"${picked.title}\" for $name. Nothing was moved. Its columns: ${picked.columns.joinToString(", ") { "\"$it\"" }}. Read the issue again and call issue_change to move it."
    val now = clock()
    for (thread in store.list()) if (thread.projectPath == projectPath && thread.boardAsk != null) {
      store.note(thread.id) {
        val ask = it.boardAsk ?: return@note it
        scheduleDurableMessage(it.copy(boardAsk = null), DurableMessage("board-${it.id}-$now", said, if (it.id == pressedIn) DurableKind.USER_PRESSED else DurableKind.AUTO_CONTINUATION, createdAt = now, sourceKey = ask.sourceKey)).thread
      }
      onTold(thread.id)
    }
  }

  /** `Not now`: this thread does not ask again. */
  fun later(threadId: String) {
    val now = clock()
    store.note(threadId) {
      val ask = it.boardAsk ?: return@note it
      scheduleDurableMessage(it.copy(boardAsk = null, boardLater = true),
                             DurableMessage("board-$threadId-$now", "The user picked no board for now. Nothing was moved.", DurableKind.PASSIVE_NOTE, createdAt = now, sourceKey = ask.sourceKey)).thread
    }
  }

  /** Stores the board of a project: [picked], or with null that it has none. Another board ends the permission of every thread of the project. */
  fun choose(projectPath: String, picked: GitHubBoardOption?, pressedIn: String? = null) = synchronized(boardLock) {
    saveBoard(projectPath, if (picked == null) ProjectBoardChoice(none = true) else ProjectBoardChoice(picked.id, picked.title, picked.owner))
    answer(projectPath, picked, pressedIn)
  }
}

/** The page of the issue of [record] on GitHub; null for one that has no number. */
internal fun issueUrl(record: IssueChangeRecord): String? = record.url ?: record.number?.let { "https://github.com/${record.repo}/issues/$it" }
