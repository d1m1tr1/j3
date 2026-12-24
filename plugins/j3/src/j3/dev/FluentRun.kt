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
    g.color = Color(0x1D, 0x20, 0x26)
    g.drawString(if (n == 0) "A - Total below" else "B - Total beside", x + 50, 24)
    g.color = Color(0xC4, 0xCA, 0xD4)
    g.drawRoundRect(x, 40, 204, 260, 12, 12)
    g.color = Color(0xDD, 0xE2, 0xEA)
    for (row in 0 until 4) g.fillRoundRect(x + 14, 60 + row * 36, if (n == 0) 120 else 86, 20, 6, 6)
    g.color = Color(0x35, 0x74, 0xF0)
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

/**
 * `fluent-run` (#92, dev home only): the questions of an agent and what a thread waits for on GitHub, in a tab of a Replay thread, through the real
 * stores, the real session and the real look at GitHub with a stand-in for `gh` in the dev home. Answers are sent and start one turn; a run ends and starts one;
 * after three ends the fourth waits for `Continue`. The conversation holds no message of the user for any of it. The tab and the frames F2 and F3 of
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
    step("the fourth end waits for Continue") {
      store.update(id) { it.copy(autoContinueCount = 3) }
      waits("w2")
      until("the strip is there", seconds = 60) { tab.stateForDev.continueStrip != null }
      delay(500)
      shot("continue")
      val before = turns()
      tab.continueForDev()
      until("it goes on") { turns() == before + 1 && !session.busy && tab.stateForDev.continueStrip == null }
      listOf("it went on by itself".takeIf { before != 3 }, "the user's messages are ${ofUser()}".takeIf { ofUser() != 1 })
    }
    return "wrong=$wrong steps=$steps pictures=${fluentFrames(picture)}; Replay and a stand-in for gh only"
  }
  finally {
    withContext(NonCancellable + Dispatchers.IO) {
      // From now on there is no gh for this run of the dev app: an empty folder stands for it, as before.
      Files.deleteIfExists(gh)
    }
  }
}
