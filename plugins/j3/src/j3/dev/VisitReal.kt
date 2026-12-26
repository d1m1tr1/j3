package j3.dev

import com.intellij.notification.Notification
import com.intellij.notification.NotificationsManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import j3.J3Paths
import j3.projects.J3Projects
import j3.sessions.ThreadSession
import j3.sessions.ThreadSessions
import j3.settings.J3SettingsService
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.threads.VisitState
import j3.threads.away
import j3.ui.chat.ThreadEditor
import j3.ui.chat.ThreadFiles
import j3.ui.chat.WorkLogDev
import j3.ui.panel.TerminalVisitStarter
import j3.ui.panel.ThreadTerminals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicBoolean

private val LOG = logger<VisitRun>()

private const val FIRST = "Remember the word KIWI. Answer only: ok."
private const val SECOND = "Remember the word PLUM too. Answer only: ok."
private const val THIRD = "Which words did you remember? Only the words."

/** How long an answer may take, and the first start of the agent, which can fetch its adapter. */
private const val ANSWER_MS = 120_000L
private const val START_MS = 300_000L

/** What a home has once a real run began to send: each step of it, one a line. */
private fun realMark(): Path = J3Paths.home().resolve("visit-real.txt")

private val running = AtomicBoolean()

/** Something was not as expected: nothing more is sent. */
private class VisitStopped(message: String) : RuntimeException(message)

/**
 * `visit-real <claude|codex|stand-in [answers|silent|ends]>` (#30, dev home only): one round trip of a thread into the agent's own
 * program and back, through the ways of the app. With claude or codex it is real: it sends three short messages on the
 * user's account, two from j3 and one in the terminal, and never one of them twice. A home takes one real run. `stand-in` is the
 * rehearsal, with a made-up Claude Code ([VisitStandIn]) that speaks to nobody.
 *
 * At the first thing that is not as expected it stops, sends nothing more, ends the program, and says the step and the end
 * of the screen. What the agent asks in Supervised gets a no. Pictures: `dev-frame-visit-real-<who>-<terminal|line|end>.png`.
 */
internal suspend fun visitReal(project: Project, words: List<String>, remember: (String) -> Unit, frame: suspend (String) -> Unit): String {
  devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home"))?.let { return "not run: $it" }
  if (!running.compareAndSet(false, true)) return "not run: another one runs"
  try {
    visitRealProblem(words, Files.exists(realMark()), Files.exists(visitStandInMark()), visitInherited(j3.agents.agentEnv().keys))?.let { return "not run: $it" }
    val real = words[0] in VISIT_REAL_AGENTS
    val standIn = if (real) null else VisitStandIn(words.getOrNull(1) ?: "answers")
    val settings = J3SettingsService.getInstance()
    val suggests = settings.loadedValues().suggestNextMessage
    try {
      withContext(Dispatchers.IO) { standIn?.lay() }
      // A suggestion for the next message is asked of the agent, too: it would be one more.
      settings.change { it.copy(suggestNextMessage = false) }
      val said = VisitRun(project, if (real) words[0] else "claude", words.joinToString("-"), real, remember) { withoutBalloons(project); frame(it) }.run()
      return said + standIn?.let { " got: ${it.got()}" }.orEmpty()
    }
    finally {
      withContext(NonCancellable + Dispatchers.IO) {
        settings.change { it.copy(suggestNextMessage = suggests) }
        standIn?.clear()
      }
    }
  }
  finally {
    running.set(false)
  }
}

/** What the app says at its start lies over the box, and would be in the pictures. */
private suspend fun withoutBalloons(project: Project) {
  withContext(Dispatchers.EDT) {
    val notices = NotificationsManager.getNotificationsManager()
    for (owner in listOf(project, null)) notices.getNotificationsOfType(Notification::class.java, owner).forEach { it.hideBalloon() }
  }
  delay(600)
}

private class VisitRun(
  private val project: Project, private val agentId: String, private val name: String, private val real: Boolean,
  private val remember: (String) -> Unit, private val frame: suspend (String) -> Unit,
) {
  private val sessions = ThreadSessions.getInstance()
  private val store = sessions.store
  private val terminals = project.service<ThreadTerminals>()
  private val began = System.currentTimeMillis()
  private var step = "1 (the thread)"
  private var sent = 0
  private var refusals = 0
  private var lastScreen = ""
  private lateinit var id: String
  private lateinit var session: ThreadSession

  private val thread get() = store.get(id)
  private val visitState: VisitState? get() = thread?.visit?.state

  private fun stop(why: String): Nothing = throw VisitStopped(why)

  private fun step(now: String) {
    step = now
    LOG.info("j3 visit-real: step $now, ${(System.currentTimeMillis() - began) / 1000} s")
  }

  private suspend fun waitFor(what: String, limitMs: Long, done: suspend () -> Boolean) {
    if (withTimeoutOrNull(limitMs) { while (!done()) delay(100); true } != true) stop("waited ${limitMs / 1000} s in vain: $what")
  }

  suspend fun run(): String {
    var said = ""
    try {
      said = "ok: " + trip()
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Exception) {
      said = "STOPPED at step $step: ${if (e is VisitStopped) e.message else "${e.javaClass.simpleName} ${e.message}"}"
      if (lastScreen.isNotEmpty()) said += " screen=[${screenForLog(lastScreen)}]"
      if (::id.isInitialized) said += " notices=${store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { screenForLog(it.text) }}"
    }
    finally {
      withContext(NonCancellable) { said += " ${closed()}" }
    }
    return "$said sent=$sent answeredNo=$refusals ${(System.currentTimeMillis() - began) / 1000}s"
  }

  private suspend fun trip(): String {
    val folder = withContext(Dispatchers.IO) { repository() }
    id = store.create(folder, agentId, null, "Two words").id
    remember(id)
    // The question of the first time is a window that waits for a click: it is taken as answered.
    store.update(id) { it.copy(terminalAsked = true) }
    withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).openFile(project.service<ThreadFiles>().file(id), true) }
    session = sessions.get(id)
    // The start alone, with no message: what fails here has cost nothing, and the run can be made again.
    if (withTimeoutOrNull(START_MS) { session.startForDev() } == null) stop("the agent did not start")
    cheapestModel(session.models.value)?.let { session.selectModel(it) }
    lowestEffort(session.efforts.value)?.let { session.selectEffort(it) }
    val runs = "model=${thread?.modelId} effort=${thread?.effortId} mode=${thread?.permissionMode}"

    step("2 (the first message)")
    if (!isOk(message(FIRST))) stop("the answer was not ok: ${screenForLog(lastAnswer())}")
    val conversation = thread?.sessionId ?: stop("the thread has no session")

    step("3 (into the terminal)")
    waitFor("the thread can go: ${session.visitRefusal()}", 15_000) { session.visitRefusal() == null }
    project.service<TerminalVisitStarter>().go(id)
    waitFor("the terminal is there", 120_000) {
      session.visitProblem.value?.let { stop("the terminal did not start: $it") }
      visitState == VisitState.IN_TERMINAL && withContext(Dispatchers.EDT) { terminals.runsOwnProgram(id) }
    }
    ready()
    val locked = withContext(Dispatchers.EDT) {
      FileEditorManager.getInstance(project).getEditors(project.service<ThreadFiles>().file(id)).filterIsInstance<ThreadEditor>().firstOrNull()?.stateForDev?.visit?.locked
    }
    if (locked != true) stop("the box is not locked: $locked")
    // As a message that may start a turn asks. Were the thread not held, this one would still not go: its own condition says no.
    if (session.submitIfIdle("This is not sent", onlyIf = { false })) stop("the thread takes a message while it is in the terminal")
    if (session.connected) stop("an agent of j3 runs beside the terminal")
    delay(600)
    frame("visit-real-$name-terminal")

    step("4 (the message in the terminal)")
    type(SECOND)
    note("sending 2 in the terminal")
    sent++
    write("\r")
    waitFor("an answer in the terminal", ANSWER_MS) {
      val screen = there()
      (readVisitScreen(screen) as? VisitScreen.Menu)?.let { if (sameFor(3_000)) stop("the program asks: ${it.options}") }
      visitAnswered(screen, SECOND)
    }
    // While it works its screen moves, if only by a second that is counted.
    waitFor("the program is done", 60_000) { sameFor(3_000) }
    val leave = if (agentId == "codex") "/quit" else "/exit"
    type(leave)
    write("\r")
    // A list of commands can take the first Enter for the word alone.
    if (withTimeoutOrNull(8_000) { while (visitState == VisitState.IN_TERMINAL) delay(100); true } != true && visitTyped(there(), leave)) write("\r")

    step("5 (the return)")
    waitFor("the thread is back", 120_000) { thread?.visit?.state == VisitState.BACK }
    val line = store.transcript(id).filterIsInstance<TranscriptItem.Visit>().singleOrNull() ?: stop("there is no line of the stay, or more than one")
    val read = line.messages.map { (if (it.user) "user" else "agent") to it.text.trim() }
    if (line.endedAt == null) stop("the line has no time")
    if (line.files != 0) stop("the line says files=${line.files}")
    if (read.size != 2 || read[0] != ("user" to SECOND) || read[1].first != "agent" || !isOk(read[1].second)) stop("read back: ${read.map { "${it.first}: ${screenForLog(it.second)}" }}")
    if (thread?.away != false || thread?.state != ThreadState.IDLE) stop("the thread is not open: ${thread?.state}")
    WorkLogDev.open.value = id to setOf(line.key)
    delay(1_800)
    frame("visit-real-$name-line")
    WorkLogDev.open.value = null

    step("6 (the last message)")
    val last = message(THIRD)
    if (listOf("KIWI", "PLUM").any { it !in last.uppercase() }) stop("it does not know both words: ${screenForLog(last)}")
    if (thread?.sessionId != conversation) stop("it is another conversation")
    delay(1_000)
    frame("visit-real-$name-end")
    return "$runs words=[${screenForLog(last)}] sameSession=true files=${line.files} readBack=${read.size} stay=${(line.endedAt - line.startedAt) / 1000}s"
  }

  private fun repository(): String {
    val folder = Files.createDirectories(J3Paths.home().resolve("visit-real-$name-$began")).toRealPath()
    Files.writeString(folder.resolve("README.md"), "A throwaway folder of a dev command.\n")
    for (words in listOf(listOf("init", "-q", "-b", "main"), listOf("add", "README.md"),
                         listOf("-c", "user.name=j3 dev", "-c", "user.email=dev@example.invalid", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-qm", "One file"))) {
      if (!j3.git.runProcess("$folder", listOf("git") + words, 30).ok) stop("git ${words.first()} failed")
    }
    J3Projects().add("$folder")
    return "$folder"
  }

  /** Writes [text] into the mark of a real run, before what it says is done. A home that has the mark takes no other real run. */
  private suspend fun note(text: String) {
    if (!real) return
    withContext(Dispatchers.IO) {
      if (sent == 0) Files.writeString(realMark(), "$name: $text\n", StandardOpenOption.CREATE_NEW)
      else Files.writeString(realMark(), "$name: $text\n", StandardOpenOption.APPEND)
    }
  }

  private fun lastAnswer(): String = store.transcript(id).filterIsInstance<TranscriptItem.AgentMessage>().lastOrNull()?.text.orEmpty()
  private fun isOk(text: String): Boolean = text.filter(Char::isLetter).equals("ok", ignoreCase = true)

  /** Sends [text] from j3, once, and gives what the agent said. What it asks meanwhile gets a no. */
  private suspend fun message(text: String): String {
    val before = store.transcript(id).mapTo(HashSet()) { it.key }
    note("sending ${sent + 1} from j3")
    sent++
    val submitted = session.submit(text) ?: stop("the thread did not take the message")
    // It would go later, when nobody looks.
    if (submitted.waiting) stop("the message waits in the queue")
    fun fresh() = store.transcript(id).filter { it.key !in before }
    waitFor("the end of the turn", ANSWER_MS) {
      for (item in store.transcript(id)) when {
        item is TranscriptItem.Permission && !item.resolved -> {
          session.answer(item.key, item.choices.firstOrNull { !it.allows && it.once }?.id, item.revision)
          refusals++
        }
        item is TranscriptItem.Question && !item.resolved -> if (session.answerQuestion(item.key, null)) refusals++
      }
      !session.busy
    }
    fresh().filterIsInstance<TranscriptItem.Notice>().firstOrNull { it.isError }?.let { stop("the turn failed: ${screenForLog(it.text)}") }
    return fresh().filterIsInstance<TranscriptItem.AgentMessage>().joinToString("\n") { it.text }.ifBlank { stop("the agent said nothing") }
  }

  /** The screen of the program, which must still run. */
  private suspend fun there(): String {
    val screen = withContext(Dispatchers.EDT) { terminals.shown(id)?.widget?.widget?.getText()?.toString() }
    if (screen != null && screen != lastScreen) {
      lastScreen = screen
      changedAt = System.currentTimeMillis()
    }
    if (visitState != VisitState.IN_TERMINAL) stop("the program ended")
    return lastScreen
  }

  private var changedAt = System.currentTimeMillis()

  /** Whether the screen is the same for [ms] by now. */
  private suspend fun sameFor(ms: Long): Boolean {
    there()
    return lastScreen.isNotBlank() && System.currentTimeMillis() - changedAt >= ms
  }

  private suspend fun write(keys: String) {
    there()
    val connector = withContext(Dispatchers.EDT) { terminals.shown(id)?.widget?.widget?.ttyConnector } ?: stop("the terminal has no program")
    withContext(Dispatchers.IO) { connector.write(keys) }
  }

  /** Waits for the box of the program, and answers what it asks before: yes to the folder, no to an update. Anything else ends the run. */
  private suspend fun ready() {
    var answered: List<String>? = null
    waitFor("the box of the program", 90_000) {
      if (!sameFor(2_500)) return@waitFor false
      when (val screen = readVisitScreen(there())) {
        is VisitScreen.Input -> true
        is VisitScreen.Menu -> {
          if (screen.options != answered) {
            pick(screen)
            answered = screen.options
          }
          false
        }
        VisitScreen.Unknown -> false
      }
    }
  }

  /** Moves the mark with the arrow keys, one step at a time, and presses Enter only when it stands at the answer. */
  private suspend fun pick(menu: VisitScreen.Menu) {
    val target = menu.target ?: stop("the program asks: ${menu.options}")
    var at = menu.marked
    while (at != target) {
      val next = if (target > at) at + 1 else at - 1
      write(if (target > at) "\u001b[B" else "\u001b[A")
      waitFor("the mark moves to ${menu.options[next]}", 5_000) { (readVisitScreen(there()) as? VisitScreen.Menu)?.let { it.options == menu.options && it.marked == next } == true }
      at = next
    }
    write("\r")
  }

  /** Types [text] and waits until all of it stands in the box. */
  private suspend fun type(text: String) {
    write(text)
    waitFor("the box holds what was typed", 10_000) { visitTyped(there(), text) }
    // An Enter right behind the words can be taken for a part of a paste.
    delay(1_200)
    if (!visitTyped(there(), text)) stop("the box changed")
  }

  /** Ends all that runs: the session first, so that nothing goes when the program ends. Says what is left. */
  private suspend fun closed(): String {
    if (!::id.isInitialized) return ""
    val folder = thread?.workDir
    sessions.close(id)
    terminals.closeOwnProgram(id)
    val program = withTimeoutOrNull(20_000) { while (withContext(Dispatchers.EDT) { terminals.runsOwnProgram(id) }) delay(100); true } == true
    val agent = withTimeoutOrNull(30_000) { while (sessions.endingIn { it == folder }.isNotEmpty()) delay(200); true } == true
    return "programEnded=$program agentEnded=$agent"
  }
}
