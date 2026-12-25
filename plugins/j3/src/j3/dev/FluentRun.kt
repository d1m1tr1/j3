package j3.dev

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import j3.J3Paths
import j3.sessions.ThreadSessions
import j3.talk.ThreadWait
import j3.talk.WaitKind
import j3.talk.WaitOutcome
import j3.talk.waitTarget
import j3.threads.AskedQuestion
import j3.threads.DurableKind
import j3.threads.DurableMessage
import j3.threads.DurableState
import j3.threads.QuestionAnswer
import j3.threads.QuestionSet
import j3.threads.QuestionSetReply
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.ui.chat.AnsweredQuestions
import j3.ui.chat.BoxStrip
import j3.ui.chat.QuestionsCard
import j3.ui.chat.QuestionsCardState
import j3.ui.chat.StripLinkOf
import j3.ui.chat.StripWarnDot
import j3.ui.chat.ThreadEditor
import j3.ui.chat.ThreadFiles
import j3.ui.chat.WaitEndLine
import j3.ui.chat.WaitLiveLine
import j3.ui.chat.WaitsPanelState
import j3.ui.details.ActivityHeader
import j3.ui.details.DetailsFacts
import j3.ui.details.DetailsView
import j3.ui.details.FactRow
import j3.ui.details.WaitRow
import j3.ui.kit.DotState
import j3.ui.kit.Kit
import j3.ui.kit.KitSpace.dp as S
import j3.ui.threadsPanelState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Color
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

private const val MIN = 60_000L

/** The two layouts of the board, as an agent would draw them. */
private fun layouts(file: Path): Path {
  val image = BufferedImage(464, 320, BufferedImage.TYPE_INT_RGB)
  val g = image.createGraphics()
  g.color = Color.WHITE
  g.fillRect(0, 0, 464, 320)
  for ((n, x) in listOf(14, 246).withIndex()) {
    g.color = Color.DARK_GRAY
    g.drawString(if (n == 0) "A - Total below" else "B - Total beside", x + 50, 24)
    g.color = Color.GRAY
    g.drawRoundRect(x, 40, 204, 260, 12, 12)
    g.color = Color.LIGHT_GRAY
    for (row in 0 until 4) g.fillRoundRect(x + 14, 60 + row * 36, if (n == 0) 120 else 86, 20, 6, 6)
    g.color = Color.BLUE
    if (n == 0) g.fillRoundRect(x + 14, 254, 176, 28, 6, 6) else g.fillRoundRect(x + 126, 180, 62, 24, 6, 6)
  }
  g.dispose()
  Files.createDirectories(file.parent)
  ImageIO.write(image, "png", file.toFile())
  return file
}

private fun questions(picture: Path?) = QuestionSet(
  "dev-${System.nanoTime()}", listOf(
    AskedQuestion("q1", "Which layout should the cart have?", listOf("A, the total below", "B, the total beside")),
    AskedQuestion("q2", "Where does the voucher field go?", listOf("Above the total", "Behind a link")),
    AskedQuestion("q3", "Should the total stay in view when you scroll?", listOf("Always", "Only on a phone")),
  ), pictureCopy = picture?.toString(), pictureName = picture?.let { "cart-layouts.png" }, askedAt = System.currentTimeMillis(),
)

/** The frames F2 and F3 from made-up states, each at the widths of the board. */
private suspend fun fluentFrames(picture: Path): Int {
  val set = questions(picture)
  val now = System.currentTimeMillis()
  fun wait(id: String, ago: Long, outcome: WaitOutcome? = null, change: (ThreadWait) -> ThreadWait = { it }) =
    change(ThreadWait(id, WaitKind.RUN, "7", "acme/shop", "1", now - ago * MIN, now - ago * MIN + 60 * MIN, outcome, "https://github.com/acme/shop/actions/runs/7", name = "release.yml", endedAt = now, messageId = outcome?.let { "wait-$id" }))
  val half = QuestionsCardState(set).selectOption("q1", "B, the total beside").setFreeText("q2", "Below the list of goods")
  val live = listOf(wait("a", 4), wait("b", 38) { it.copy(closedMs = 20 * MIN) }, wait("c", 9) { it.copy(lastErrorAt = now - MIN) })
  val thread = ThreadStore(J3Paths.home().resolve("dev-fluent-${System.nanoTime()}")).let { store ->
    store.create("/x/shop", "claude", null, "Round the cart totals").copy(state = ThreadState.IDLE, outcome = TurnOutcome.DONE, finishedAt = now, readAt = now + 1)
  }
  val held = thread.copy(id = "held", waits = listOf(wait("d", 12, WaitOutcome.PASSED)), continueWaiting = true, durableMessages = listOf(DurableMessage("wait-d", "x", DurableKind.AUTO_CONTINUATION, DurableState.WAITING)))
  @Composable
  fun Card(state: QuestionsCardState, open: String) = QuestionsCard(state, open, true, {}, {}, {}, {}, {})
  val frames = listOf<Triple<String, Int, @Composable () -> Unit>>(
    Triple("f2-new", 648) { Card(QuestionsCardState(set), "q1") }, Triple("f2-part", 648) { Card(half, "q2") }, Triple("f2-small", 648) { Card(QuestionsCardState(set, collapsed = true), "q1") },
    Triple("f2-narrow", 320) { Card(QuestionsCardState(set).selectOption("q1", "B, the total beside"), "q1") },
    Triple("f2-sent", 648) { AnsweredQuestions(QuestionSetReply(set.id, listOf(QuestionAnswer("q1", "B, the total beside"), QuestionAnswer("q2", "Below the list of goods"), QuestionAnswer("q3", null)), now), set) },
    Triple("f3-lines", 648) {
      Column(verticalArrangement = Arrangement.spacedBy(S.s2)) {
        for (row in WaitsPanelState.from(live, now) { "14:32" }.rows) WaitLiveLine(row) {}
        for (each in listOf(
          wait("1", 12, WaitOutcome.PASSED), wait("2", 9, WaitOutcome.FAILED) { it.copy(failedCount = 1, total = 7) }, wait("3", 60, WaitOutcome.TIMED_OUT), wait("4", 5, WaitOutcome.STOPPED), wait("5", 30, WaitOutcome.PASSED) { it.copy(whileClosed = true) },
        )) WaitEndLine(each)
        BoxStrip({ StripWarnDot() }, j3.talk.waitWord("strip.count"), listOf(StripLinkOf(j3.talk.waitWord("strip.continue")) {}))
      }
    },
    Triple("f3-details", 328) {
      DetailsView(DetailsFacts(
        title = "Round the cart totals", threadId = "t", started = true, activity = ActivityHeader("Working in background", DotState.Working, "Turn 3"),
        waits = live.take(1).map { WaitRow(it.id, waitTarget(it), it.startedAt, it.url) }, thread = listOf(FactRow("Agent", "Claude Code"), FactRow("Model", "Opus 5.5 · Medium"), FactRow("Mode", "Supervised", "· Normal")),
      ), emptySet())
    },
    Triple("f3-rows", 328) { DevList(threadsPanelState(listOf(thread.copy(waits = live.take(1)), held), nowMs = now), 328) },
  )
  var made = 0
  inBothThemes { theme ->
    for ((name, width, content) in frames) {
      val image = withContext(Dispatchers.EDT) { StatesSheet.compose(width, 1_200, frames = 20) { Box(Modifier.fillMaxWidth().background(Kit.colors.surfaceIsland).padding(S.s3)) { content() } } }
      withContext(Dispatchers.IO) { ImageIO.write(image, "png", J3Paths.home().resolve("dev-frame-fluent-$name-$theme.png").toFile()) }
      made++
    }
  }
  return made
}

/** What the stand-in for `gh` says of issues and boards. What is sent through it goes into the file `sent`. The PATH of a dev run has no other program. */
private fun issueGitHub(gh: Path, sent: Path) {
  val board = """{"id":"B1","title":"Shop roadmap","closed":false,"viewerCanUpdate":true,"owner":{"login":"acme"},"items":{"totalCount":48},"fields":{"nodes":[{"name":"Status","options":[{"name":"In progress"},{"name":"Ready for test"}]}]}}"""
  Files.writeString(gh, """
    #!/bin/sh
    said=$(/bin/cat)
    case "$*" in
      *graphql*) case "${'$'}said" in
        *updateProjectV2ItemFieldValue*) echo "move" >> "$sent"; echo '{"data":{"updateProjectV2ItemFieldValue":{"projectV2Item":{"id":"C1"}}}}' ;;
        *projectItems*) echo '{"data":{"repository":{"issue":{"id":"I1","projectItems":{"pageInfo":{"hasNextPage":false},"nodes":[{"id":"C1","project":{"id":"B1"},"fieldValueByName":{"name":"In progress"}}]}}},"node":{"fields":{"pageInfo":{"hasNextPage":false},"nodes":[{"id":"F1","name":"Status","options":[{"id":"o1","name":"In progress"},{"id":"o2","name":"Ready for test"}]}]}}}}' ;;
        *organization*|*viewer\ *) echo '{"data":{}}' ;;
        *) echo '{"data":{"repository":{"projectsV2":{"nodes":[$board]}}}}' ;;
      esac ;;
      *"-X POST"*) echo "post" >> "$sent"; echo '{"id":1,"html_url":"https://github.com/acme/shop/issues/92#c"}' ;;
      *" user") echo '{"id":5,"login":"someone"}' ;;
      *issues/92) echo '{"number":92,"state":"open","title":"Checkout is slow","body":"","updated_at":"2026-12-24T10:00:00Z","html_url":"https://github.com/acme/shop/issues/92"}' ;;
      *repos/acme/shop) echo '{"id":9,"private":false,"full_name":"acme/shop"}' ;;
      *) echo "not found (HTTP 404)" >&2; exit 1 ;;
    esac
  """.trimIndent() + "\n")
  gh.toFile().setExecutable(true)
}

/** Replay calls the real tools: a comment is asked for on a card and posted once, the board of the project is asked for, and a card is moved. */
private suspend fun issueSteps(
  project: Project, dir: Path, gh: Path, remember: (String) -> Unit, step: suspend (String, suspend () -> List<String?>) -> Unit, until: suspend (String, Int, () -> Any?, () -> Boolean) -> Unit,
) {
  val sessions = ThreadSessions.getInstance()
  val store = sessions.store
  val sent = dir.resolve("sent")
  val slug = J3Paths.home().resolve("fake-gh").resolve(j3.pulls.DEV_SLUG_FILE)
  val slugBefore = withContext(Dispatchers.IO) {
    issueGitHub(gh, sent)
    Files.createDirectories(slug.parent)
    (if (Files.isRegularFile(slug)) Files.readString(slug) else null).also { Files.writeString(slug, "acme/shop") }
  }
  val settings = j3.settings.J3SettingsService.getInstance()
  val folder = J3Paths.workspace().toString()
  val boardBefore = settings.values.value.projectBoards[folder]
  try {
    settings.change { it.copy(projectBoards = it.projectBoards - folder) }
    val id = store.create(folder, j3.agents.AgentDefinitions.replay.id, null, "Checkout is slow").id
    remember(id)
    val file = project.service<ThreadFiles>().file(id)
    val tab = withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).openFile(file, true).filterIsInstance<ThreadEditor>().first() }
    val session = sessions.get(id)
    suspend fun shot(name: String) = inBothThemes { theme -> draw(tab.component, J3Paths.home().resolve("dev-frame-fluent-tab-$name-$theme.png")) }
    fun ends() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().filter { it.issueEnd != null }.map { it.text }
    fun turns() = store.transcript(id).count { j3.ui.chat.startsTurn(it) }
    fun posts() = if (Files.isRegularFile(sent)) Files.readAllLines(sent) else emptyList()
    until("the tab has read its thread", 20, { "" }) { !tab.stateForDev.loading }
    step("a comment waits on its card, and one press posts it once") {
      tab.sendForDev("""talk: issue_change {"act":"comment","number":92,"body":"@mara the slow part is the tax lookup.\nFixed in 4f2c1aa.","request_id":"d1"}""")
      until("the card", 20, { store.transcript(id).takeLast(3) }) { tab.stateForDev.issue != null && !session.busy }
      delay(500)
      shot("issue")
      val card = tab.stateForDev.issue!!
      val status = j3.ui.threadStatus(store.get(id)!!)
      kotlinx.coroutines.coroutineScope { repeat(3) { launch { tab.issueForDev(card.id, j3.talk.IssueCardAction.CONFIRM) } } }
      until("a turn of its own", 20, { ends() }) { turns() == 2 && !session.busy }
      listOf("sent ${posts()}".takeIf { posts() != listOf("post") }, "the line is ${ends()}".takeIf { ends() != listOf("Commented on #92") }, "the thread was $status".takeIf { status != j3.ui.ThreadStatus.CONTINUE })
    }
    step("the board is asked for once and picking moves nothing, then a card is moved") {
      fun move(n: Int) = """talk: issue_change {"act":"move","number":92,"column":"Ready for test","version":"${j3.talk.issueVersion("2026-12-24T10:00:00Z", "B1", "C1", "F1", "In progress")}","request_id":"m$n"}"""
      tab.sendForDev(move(1))
      until("the question", 20, { store.transcript(id).takeLast(3) }) { tab.stateForDev.boardAsk != null && !session.busy }
      delay(500)
      shot("board")
      tab.boardForDev(tab.stateForDev.boardAsk!!.ask.boards.single())
      until("the agent has the columns", 20, { turns() }) { turns() == 4 && !session.busy }
      val afterPick = posts().size
      tab.sendForDev(move(2))
      until("the card of the move", 20, { store.transcript(id).takeLast(3) }) { tab.stateForDev.issue != null && !session.busy }
      delay(500)
      shot("move")
      tab.issueForDev(tab.stateForDev.issue!!.id, j3.talk.IssueCardAction.DONT_ASK_AGAIN)
      until("it is told", 20, { ends() }) { turns() == 6 && !session.busy }
      delay(500)
      shot("moved")
      listOf("the pick sent something".takeIf { afterPick != 1 }, "sent ${posts()}".takeIf { posts() != listOf("post", "move") }, "the line is ${ends().last()}".takeIf { ends().last() != "Moved #92 to Ready for test" },
             "no permission was kept".takeIf { store.get(id)!!.issueAutoGrant?.boardId != "B1" })
    }
  }
  finally {
    withContext(NonCancellable + Dispatchers.IO) {
      if (slugBefore == null) Files.deleteIfExists(slug) else Files.writeString(slug, slugBefore)
      settings.change { it.copy(projectBoards = if (boardBefore == null) it.projectBoards - folder else it.projectBoards + (folder to boardBefore)) }
    }
  }
}

/** The frames F5 and F6 from made-up states, at the widths of the board. */
private suspend fun issueFrames(): Int {
  val create = j3.talk.IssueChangeRecord(
    "c", "r", j3.talk.IssueAct.CREATE, "acme/shop", "9", "a", isPublic = true, title = "Totals are rounded per line", labels = listOf("bug"), asked = true, boardTitle = "Shop roadmap", boardOwner = "acme",
    bodyShown = "An order with three lines can be one cent off.\n\nSteps: add three goods at 0.335 and look at the total.\nExpected: 1.01. Seen: 1.02.",
  )
  val comment = create.copy(act = j3.talk.IssueAct.COMMENT, number = 92, title = null, labels = emptyList(), issueTitle = "Checkout is slow", bodyShown = "@mara the slow part is the tax lookup.\nFixed in 4f2c1aa.")
  val edit = comment.copy(act = j3.talk.IssueAct.EDIT, oldBody = "The checkout takes 4 s.\nWe do not know why.", bodyShown = "The checkout takes 4 s.\nThe tax lookup takes 3 s.\nKeep the rates for a day.")
  val move = comment.copy(act = j3.talk.IssueAct.MOVE, bodyShown = null, fromColumn = "In progress", toColumn = "Ready for test")
  val boards = listOf(j3.talk.GitHubBoardOption("B1", "Shop roadmap", "acme", 48, true, listOf("Ready")), j3.talk.GitHubBoardOption("B2", "Everything", "acme", 210, false, listOf("Ready")), j3.talk.GitHubBoardOption("B3", "Ideas", "mine", 12, false, listOf("Ready")))
  @Composable
  fun Card(record: j3.talk.IssueChangeRecord, mode: j3.permissions.PermissionMode, always: Boolean = false, posting: Boolean = false) =
    j3.ui.chat.IssueCard(j3.ui.chat.IssueChangeCardState(record, mode, always, posting), "claude", "Claude Code", true, S.s8 * 10, {}, {}, {})
  @Composable
  fun Board(ask: j3.talk.BoardAsk) = j3.ui.chat.BoardCard(j3.ui.chat.BoardPickerCardState("shop", "acme/shop", ask), true, {}, {}, {}, {})
  fun row(name: String, choice: j3.talk.ProjectBoardChoice?) = j3.ui.chat.ProjectBoardRowState("/x/$name", name, choice)
  val frames = listOf<Triple<String, Int, @Composable () -> Unit>>(
    Triple("f5-create", 648) { Card(create, j3.permissions.PermissionMode.SUPERVISED) },
    Triple("f5-comment", 328) { Card(comment, j3.permissions.PermissionMode.AUTO) },
    Triple("f5-edit", 328) { Card(edit, j3.permissions.PermissionMode.AUTO_ACCEPT_EDITS) },
    Triple("f5-move", 328) { Card(move, j3.permissions.PermissionMode.SUPERVISED, always = true) },
    Triple("f5-posting", 328) { Card(comment, j3.permissions.PermissionMode.SUPERVISED, posting = true) },
    Triple("f6-asked", 648) { Board(j3.talk.BoardAsk(boards)) },
    Triple("f6-right", 648) { Board(j3.talk.BoardAsk(noRight = true)) },
    Triple("f6-settings", 680) { j3.settings.BoardRows(listOf(row("price-feed", null), row("website", j3.talk.ProjectBoardChoice(none = true)), row("shop", j3.talk.ProjectBoardChoice("B1", "Shop roadmap", "acme"))), j3.settings.BoardChoices({ j3.talk.BoardAsk() }, { _, _ -> })) },
    Triple("f5-details", 328) {
      DetailsView(DetailsFacts(title = "Round the cart totals", threadId = "t", started = true, thread = listOf(
        FactRow("Agent", "Claude Code"), FactRow("Mode", "Supervised", "· Normal"),
        FactRow(j3.talk.issueWord("details.name"), j3.talk.issueWord("details.value"), style = j3.ui.details.FactStyle.DIM, link = j3.ui.details.FactLink(j3.talk.issueWord("details.again"), "claude", asksAgain = true)),
      )), emptySet())
    },
  )
  var made = 0
  inBothThemes { theme ->
    for ((name, width, content) in frames) {
      val image = withContext(Dispatchers.EDT) { StatesSheet.compose(width, 1_200, frames = 20) { Box(Modifier.fillMaxWidth().background(Kit.colors.surfaceIsland).padding(S.s3)) { content() } } }
      withContext(Dispatchers.IO) { ImageIO.write(image, "png", J3Paths.home().resolve("dev-frame-fluent-$name-$theme.png").toFile()) }
      made++
    }
  }
  return made
}

/**
 * `fluent-run` (#92, dev home only): the questions of an agent and what a thread waits for on GitHub, in a tab of a Replay thread, through the real
 * stores, the real session and the real look at GitHub with a stand-in for `gh` in the dev home. Answers are sent and start one turn; a run ends and starts one;
 * after three ends the fourth waits for `Continue`. The conversation holds no message of the user for any of it. Then Replay calls `issue_change`: a comment
 * and a move go once each after a press, and the board is asked for once. The tab and the frames F2, F3, F5 and F6 of
 * board FluentTools are drawn in j3 Light and j3 Dark (`dev-frame-fluent-<frame>-<light|dark>.png`). No agent but Replay runs, and the user's `gh` is never started.
 */
internal suspend fun fluentRun(project: Project, remember: (String) -> Unit, say: (String) -> Unit): String {
  val sessions = ThreadSessions.getInstance()
  val store = sessions.store
  val dir = withContext(Dispatchers.IO) { Files.createTempDirectory(J3Paths.home(), "fluent-run") }
  val gh = dir.resolve("gh")
  fun github(done: Boolean) {
    val said = if (done) """"status":"completed","conclusion":"success"""" else """"status":"in_progress","conclusion":null"""
    Files.writeString(gh, "#!/bin/sh\necho '{\"run_attempt\":1,$said,\"path\":\".github/workflows/release.yml\",\"html_url\":\"https://github.com/acme/shop/actions/runs/7\"}'\n")
    gh.toFile().setExecutable(true)
  }
  withContext(Dispatchers.IO) { github(done = false) }
  if (!project.service<j3.pulls.PullsService>().useForDev(gh)) return "the stand-in for gh was refused, nothing was done"
  var wrong = 0
  var steps = 0
  suspend fun until(what: String, seconds: Int = 20, now: () -> Any? = { "" }, done: () -> Boolean) =
    check(withTimeoutOrNull(seconds * 1000L) { while (!done()) delay(50); true } == true) { "waited in vain: $what ${now()}" }
  suspend fun step(name: String, body: suspend () -> List<String?>) {
    steps++
    val problems = try { body().filterNotNull() } catch (e: IllegalStateException) { if (e is kotlinx.coroutines.CancellationException) throw e else listOf(e.message.orEmpty()) }
    if (problems.isNotEmpty()) wrong++
    say("$name: " + if (problems.isEmpty()) "ok" else problems.joinToString("; "))
  }
  try {
    val id = store.create(J3Paths.workspace().toString(), j3.agents.AgentDefinitions.replay.id, null, "Round the cart totals").id
    remember(id)
    val file = project.service<ThreadFiles>().file(id)
    val tab = withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).openFile(file, true).filterIsInstance<ThreadEditor>().first() }
    val session = sessions.get(id)
    fun turns() = store.transcript(id).count { j3.ui.chat.startsTurn(it) }
    fun ofUser() = store.transcript(id).count { it is TranscriptItem.UserMessage }
    suspend fun shot(name: String) = inBothThemes { theme -> draw(tab.component, J3Paths.home().resolve("dev-frame-fluent-tab-$name-$theme.png")) }
    until("the tab has read its thread") { !tab.stateForDev.loading }
    tab.sendForDev("count")
    until("the first turn is over") { turns() == 1 && !session.busy }
    val picture = withContext(Dispatchers.IO) { layouts(store.notesFile(id).parent.resolve("question-pictures/dev.png")) }
    val set = questions(picture)
    store.append(id, TranscriptItem.Notice("qset-${set.id}", "3 questions", isError = false, questionSet = set))
    step("questions, and their answers start one turn") {
      until("the card is there") { tab.stateForDev.questions?.id == set.id }
      delay(1_000)
      shot("questions")
      check(tab.answerForDev(set, listOf(QuestionAnswer("q1", "B, the total beside"), QuestionAnswer("q2", null), QuestionAnswer("q3", null)))) { "the answers were not saved" }
      until("a turn of its own") { turns() == 2 && !session.busy }
      delay(500)
      shot("answered")
      listOf("the user's messages are ${ofUser()}".takeIf { ofUser() != 1 }, "the card stayed".takeIf { tab.stateForDev.questions != null })
    }
    fun waits(key: String) {
      val now = System.currentTimeMillis()
      store.update(id) { it.copy(waits = it.waits + ThreadWait(key, WaitKind.RUN, "7", "acme/shop", "1", now - 4 * MIN, now + 56 * MIN, checkedAt = now)) }
      sessions.talk.resumeWaits()
    }
    step("a wait stands in the chat and keeps the thread under Working; its end starts one turn") {
      waits("w1")
      until("GitHub named the run", seconds = 45) { store.get(id)!!.waits.last().name == "release.yml" }
      delay(500)
      shot("waiting")
      val status = j3.ui.threadStatus(store.get(id)!!)
      withContext(Dispatchers.IO) { github(done = true) }
      until("a turn of its own", seconds = 60) { turns() == 3 && !session.busy }
      listOf("the thread was $status".takeIf { status != j3.ui.ThreadStatus.WORKING }, "the user's messages are ${ofUser()}".takeIf { ofUser() != 1 }, "count=${store.get(id)!!.autoContinueCount}".takeIf { store.get(id)!!.autoContinueCount != 1 })
    }
    step("the end after the last turn without the user waits for Continue") {
      store.update(id) { it.copy(autoContinueCount = j3.threads.AUTO_CONTINUE_LIMIT) }
      waits("w2")
      until("the strip is there", seconds = 60) { tab.stateForDev.continueStrip != null }
      delay(500)
      shot("continue")
      val before = turns()
      tab.continueForDev()
      until("it goes on") { turns() == before + 1 && !session.busy && tab.stateForDev.continueStrip == null }
      listOf("it went on by itself".takeIf { before != 3 }, "the user's messages are ${ofUser()}".takeIf { ofUser() != 1 })
    }
    issueSteps(project, dir, gh, remember, ::step, ::until)
    return "wrong=$wrong steps=$steps pictures=${fluentFrames(picture) + issueFrames()}; Replay and a stand-in for gh only"
  }
  finally {
    withContext(NonCancellable + Dispatchers.IO) {
      // From now on there is no gh for this run of the dev app: an empty folder stands for it, as before.
      Files.deleteIfExists(gh)
    }
  }
}
