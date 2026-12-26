package j3.dev

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import j3.J3Paths
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.KnownModels
import j3.agents.ModelChoice
import j3.agents.OwnTerminal
import j3.agents.ToolStatus
import j3.sessions.HandOver
import j3.sessions.ThreadSession
import j3.sessions.ThreadSessions
import j3.sessions.VisitStart
import j3.threads.J3Thread
import j3.threads.TerminalVisit
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.VisitMessage
import j3.threads.VisitState
import j3.ui.chat.ChatView
import j3.ui.chat.ChatViewModel
import j3.ui.chat.SwitchDialogSize
import j3.ui.chat.ThreadFiles
import j3.ui.chat.VisitEntry
import j3.ui.chat.VisitQuestionView
import j3.ui.chat.WorkLogDev
import j3.ui.chat.visitWord
import j3.ui.kit.Kit
import j3.ui.kit.KitThreadRow
import j3.ui.threadsPanelState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import javax.imageio.ImageIO

private const val TITLE = "Round the cart totals"
private const val SESSION = "01a2b03a-bb27-7c01-8914-1757300e5296"
private const val MINUTES_12 = 12 * 60_000L + 5_000

private val firstTurn: List<TranscriptItem> =
  listOf(TranscriptItem.UserMessage("t1-u", "Round the totals per order, not per line.", seconds = 72)) +
  (1..9).map { TranscriptItem.ToolCall("t1-c$it", "src/$it", if (it % 2 == 0) "read" else "execute", ToolStatus.DONE, null, null) } +
  TranscriptItem.AgentMessage("t1-m0", "Done. The totals are rounded once per order. 12 tests pass.")

private fun write(name: String, image: BufferedImage) = ImageIO.write(image, "png", J3Paths.home().resolve("dev-frame-visit-$name.png").toFile())

/**
 * `visit-shots` (#30): the frames of board `ContinueInTerminal` from the views of the app, in j3 Light and j3 Dark, as
 * `dev-frame-visit-<frame>-<width>-<light|dark>.png`; and the whole window with a thread that went through the hand over
 * of the app into a stand-in for the agent's program. No agent is started. [frame] draws the window under a name.
 */
internal suspend fun visitShotsDev(project: Project, repository: String, remember: (String) -> Unit, frame: suspend (String) -> Unit): String {
  val made = ArrayList<String>()
  inBothThemes { theme ->
    suspend fun keep(name: String, width: Int, image: BufferedImage) {
      withContext(Dispatchers.IO) { write("$name-$width-$theme", image) }
      made += "$name-$width-$theme=${image.width}x${image.height}"
    }
    for ((width, narrow) in listOf(SwitchDialogSize.width to false, SwitchDialogSize.narrow to true)) {
      keep("c1-question", width, withContext(Dispatchers.EDT) {
        StatesSheet.compose(width, 900) { Box(Modifier.width(width.dp)) { VisitQuestionView("claude", "Claude Code", narrow = narrow, onCancel = {}, onOpen = {}) } }
      })
    }
    row(::keep)
    details(::keep)
    chats(::keep)
    window(project, repository, theme, remember, ::keep) { frame("visit-window-$theme") }.let { made += it }
  }
  return "pictures=${made.size} $made"
}

/** C2: the row of the list. */
private suspend fun row(keep: suspend (String, Int, BufferedImage) -> Unit) {
  val now = System.currentTimeMillis()
  val there = J3Thread("t1", TITLE, "/x/shop", "claude", "Opus 5.5", ThreadState.IDLE, "s", createdAt = now - 5_400_000, updatedAt = now, finishedAt = now - 900_000, readAt = now,
                       lastSaid = "The totals are rounded once per order.", visit = TerminalVisit("v", "claude", "s", startedAt = now - MINUTES_12, state = VisitState.IN_TERMINAL))
  for (width in listOf(328, 200)) {
    val rows = threadsPanelState(listOf(there), nowMs = now, selectedId = "t1").groups.flatMap { it.rows }
    keep("c2-row", width, withContext(Dispatchers.EDT) {
      StatesSheet.compose(width, 400) { Column(Modifier.width(width.dp).background(Kit.colors.surfaceIsland)) { for (r in rows) KitThreadRow(r, buttons = {}) } }
    })
  }
}

/** Card 1 of Details for a thread in the terminal, with a message that waits, and for one whose conversation could not be opened again. */
private suspend fun details(keep: suspend (String, Int, BufferedImage) -> Unit) {
  val now = System.currentTimeMillis()
  for ((name, state) in listOf("details" to VisitState.IN_TERMINAL, "details-not-opened" to VisitState.CANNOT_RETURN)) {
    val thread = J3Thread("t1", TITLE, "/x/shop", "claude", "Opus 5.5", ThreadState.IDLE, "s", createdAt = now - 5_400_000, updatedAt = now, finishedAt = now - 900_000, readAt = now, outcome = j3.threads.TurnOutcome.DONE,
                          turnDurationMs = 125_000, lastSaid = "The totals are rounded once per order.", visit = TerminalVisit("v", "claude", "s", startedAt = now - MINUTES_12, state = state))
    val model = j3.ui.details.DetailsModel(thread = { thread }, threads = { listOf(thread) }, projects = { emptyList() }, repos = { emptyList() }, transcript = { firstTurn })
    val facts = withContext(Dispatchers.IO) { model.facts(j3.ui.details.DetailsAsk(j3.ui.panel.threadPanelState(thread, null, null), emptyList(), null, null)) }
    val waits = j3.sessions.QueueView(listOf(j3.sessions.QueuedMessage("q1", "And the tax line, please", queuedAt = now - 180_000)), null)
    val shown = j3.ui.details.withLiveWork(facts.copy(live = j3.ui.details.LiveGroups(true, null, null, false, null, null)), null, waits, takesSteer = true, waitingForUser = false)
    for (width in listOf(340, 240)) keep(name, width, withContext(Dispatchers.EDT) { StatesSheet.compose(width, 420, whole = true) { j3.ui.details.DetailsView(shown, j3.ui.details.DEFAULT_FOLDED) } })
  }
}

/** C2 to C4: the chat with its box, over a store of its own. */
private suspend fun chats(keep: suspend (String, Int, BufferedImage) -> Unit) {
  val root = Files.createDirectories(J3Paths.home().resolve("dev-visit-states"))
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  try {
    val claude = AgentDefinition("claude", "Claude Code", modeIds = AgentDefinitions.claude.modeIds) { error("A picture starts no agent") }
    val known = KnownModels(root.resolve("models.json"))
    known.put("claude", null, listOf(ModelChoice("opus", "Opus 5.5")), listOf(ModelChoice("medium", "Medium")), "opus", "medium")
    val now = System.currentTimeMillis()
    val said = listOf(
      VisitMessage(true, "Fix the tax line too."), VisitMessage(false, "The tax line now uses `Order.total`. I ran the 12 tests again and they pass."),
      VisitMessage(true, "Is the change in the changelog?"), VisitMessage(false, "It is now, under “Fixed”."),
    )
    val line = TranscriptItem.Visit("visit-v", "claude", now - MINUTES_12, now, files = 3, before = 1, after = 2)

    suspend fun draw(name: String, items: List<TranscriptItem>, state: VisitState?, elsewhere: Boolean = false, opened: Boolean = false, failed: Boolean = false, vararg sizes: Pair<Int, Int>) {
      val home = root.resolve("threads-${System.nanoTime()}")
      val store = ThreadStore(home)
      val id = store.create(root.toString(), "claude", null, TITLE).id
      for (item in items) store.append(id, item)
      store.update(id) { it.copy(modelId = "opus", effortId = "medium", finishedAt = now, sessionId = SESSION) }
      val session = ThreadSession(id, store, claude, scope, currentAgent = { claude.takeIf { a -> a.id == it } }, knownModels = known, claudeConfig = { root.resolve("no-claude") })
      if (state != null) store.update(id) { it.copy(visit = TerminalVisit("v", "claude", SESSION, startedAt = System.currentTimeMillis() - MINUTES_12, state = state, elsewhere = elsewhere)) }
      // The line of a start that failed is the session's own.
      if (failed) session.handOver { _, _ -> VisitStart(null, "no such program") }.let { check(it is HandOver.NotStarted) { "$it ${(it as? HandOver.Refused)?.why}" } }
      val model = ChatViewModel(id, store, session, "Claude Code", claude.modes, scope, comments = j3.review.ReviewComments(home), drafts = j3.ui.chat.Drafts(home), agents = listOf(claude), known = known,
                                signIns = j3.settings.SignIns(find = { claude }, offered = { true }, open = { _, _ -> }))
      withTimeout(10_000) { while (model.state.value.loading || model.state.value.newThread == null || (state != null || failed) != (model.state.value.visit != null)) delay(20) }
      if (opened) WorkLogDev.open.value = id to setOf(line.key)
      for ((width, height) in sizes) {
        keep(name, width, withContext(Dispatchers.EDT) {
          StatesSheet.compose(width, height, whole = true, frames = 30, act = { scene -> repeat(20) { Thread.sleep(20); scene.render(it * 1_000_000L) } }) {
            Box(Modifier.fillMaxSize().background(Kit.colors.surfaceIsland)) { ChatView(model, chooseFiles = { emptyList() }) }
          }
        })
      }
      WorkLogDev.open.value = null
    }
    draw("c2-chat", firstTurn, VisitState.IN_TERMINAL, sizes = arrayOf(672 to 300, 320 to 380))
    draw("c3-a", firstTurn + line, null, sizes = arrayOf(672 to 340, 320 to 420))
    draw("c3-b", firstTurn + line.copy(messages = said), null, sizes = arrayOf(672 to 340, 320 to 420))
    draw("c3-open", firstTurn + line.copy(messages = said), null, opened = true, sizes = arrayOf(672 to 540, 320 to 680))
    draw("c4-elsewhere", firstTurn, VisitState.CANNOT_RETURN, elsewhere = true, sizes = arrayOf(672 to 300, 320 to 420))
    draw("c4-not-opened", firstTurn, VisitState.CANNOT_RETURN, sizes = arrayOf(672 to 300, 320 to 420))
    draw("c4-not-started", firstTurn, null, failed = true, sizes = arrayOf(672 to 340, 320 to 460))
  }
  finally {
    scope.cancel()
    runCatching { root.toFile().deleteRecursively() }
  }
}

/** C1: the menu; C2: the whole window, with the list, the chat and the terminal. */
private suspend fun window(project: Project, repository: String, theme: String, remember: (String) -> Unit, keep: suspend (String, Int, BufferedImage) -> Unit, frame: suspend () -> Unit): String {
  val sessions = ThreadSessions.getInstance()
  val controller = project.service<j3.ui.ThreadsController>()
  val terminals = project.service<j3.ui.panel.ThreadTerminals>()
  val id = sessions.store.create(repository, "claude", null, TITLE).id
  remember(id)
  try {
    val program = withContext(Dispatchers.IO) {
      for (item in firstTurn) sessions.store.append(id, item)
      sessions.store.update(id) { it.copy(sessionId = SESSION, branch = "main", finishedAt = System.currentTimeMillis()) }
      val file = Files.createDirectories(J3Paths.home().resolve("own-program")).resolve("visit")
      Files.writeString(file, "#!/bin/sh\nprintf '> Fix the tax line too.\\n\\n  The tax line now uses Order.total. I ran the 12 tests again and they pass.\\n\\n> '\nread -r line\n")
      Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"))
      file.toString()
    }
    suspend fun menu(name: String, entry: VisitEntry?) {
      val popup = withContext(Dispatchers.EDT) { controller.rowMenuPopup(id, entry)?.also { it.showCenteredInCurrentWindow(project) } } ?: return
      delay(900)
      val image = withContext(Dispatchers.EDT) {
        val list = (popup as? com.intellij.ui.popup.list.ListPopupImpl)?.list
        val at = (0 until (list?.model?.size ?: 0)).firstOrNull { list!!.model.getElementAt(it).toString().contains("Terminal") }
        if (at != null) list?.selectedIndex = at
        val shown = popup.content.let { javax.swing.SwingUtilities.getWindowAncestor(it) ?: it }
        BufferedImage(shown.width, shown.height, BufferedImage.TYPE_INT_RGB).also { image -> image.createGraphics().let { shown.paint(it); it.dispose() } }
      }
      keep(name, image.width, image)
      withContext(Dispatchers.EDT) { popup.cancel() }
      delay(300)
    }
    menu("c1-menu", controller.let { withContext(Dispatchers.IO) { it.visitEntryOf(id) } })
    menu("c1-menu-works", VisitEntry(visitWord("menu.finish")))
    val ended = CompletableDeferred<Int?>()
    val started = CompletableDeferred<String?>()
    val result = withContext(Dispatchers.IO) {
      sessions.getOrNull(id)?.handOver { _, folder ->
        terminals.runOwnProgram(id, visitWord("tab.name", "Claude Code", TITLE), folder, OwnTerminal(listOf(program), mapOf("TERM" to "xterm-256color")), { false }, { started.complete(it) }, { ended.complete(it) })
        started.await()?.let { VisitStart(null, it) } ?: VisitStart(ended)
      }
    }
    if (result != HandOver.InTerminal) return "window: $result ${(result as? HandOver.NotStarted)?.why}"
    menu("c1-menu-there", withContext(Dispatchers.IO) { controller.visitEntryOf(id) })
    withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).openFile(project.service<ThreadFiles>().file(id), true) }
    project.service<j3.ui.panel.TerminalVisitStarter>().show(id)
    delay(3_000)
    frame()
    val tabs = withContext(Dispatchers.EDT) { terminals.of(id).map { it.name } }
    val here = withContext(Dispatchers.EDT) { terminals.visitsHere() == setOfNotNull(sessions.store.get(id)?.visit?.id) }
    return "window: $result tabs=$tabs endsWithWindow=$here state=${sessions.store.get(id)?.visit?.state}"
  }
  finally {
    // The thread goes while it is away: so it never starts the agent.
    withContext(kotlinx.coroutines.NonCancellable) {
      withContext(Dispatchers.EDT) { project.service<ThreadFiles>().close(id) }
      sessions.closeAndDelete(id)?.join()
      terminals.closeOwnProgram(id)
    }
  }
}
