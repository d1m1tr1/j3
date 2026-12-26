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
 * `visit-real <claude|codex|stand-in [answers|silent|ends|stops|leaves|asks]>` (#30, dev home only): one round trip of a thread into the agent's own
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
    // What `visit-real-finish` ends stays in its place.
    val cut = words.getOrNull(1)?.takeIf { it in VISIT_CUT_WAYS }
    val settings = J3SettingsService.getInstance()
    val suggests = settings.loadedValues().suggestNextMessage
    try {
      withContext(Dispatchers.IO) { standIn?.lay() }
      // A suggestion for the next message is asked of the agent, too: it would be one more.
      settings.change { it.copy(suggestNextMessage = false) }
      val said = VisitRun(project, if (real) words[0] else "claude", words.joinToString("-"), if (real) realMark() else visitRehearsedMark(), if (real) words[0] else "stand-in", cut, remember) { withoutBalloons(project); frame(it) }.run()
      return said + standIn?.let { " got: ${it.got()}" }.orEmpty()
    }
    finally {
      withContext(NonCancellable + Dispatchers.IO) {
        settings.change { it.copy(suggestNextMessage = suggests) }
        if (cut == null) standIn?.clear()
      }
    }
  }
  finally {
    running.set(false)
  }
}

/**
 * `visit-real-finish <claude|codex|stand-in>` (#30, dev home only): the rest of a `visit-real` that stopped after the message in the
 * terminal, in the same home, after a new start of the app. The thread comes back by itself with what was said there; it
 * goes to the terminal once more and back, with no message; and then the third and last message goes from j3. With claude that
 * one is real. It is noted in the home before it goes, so a home takes one finish that came so far. `stand-in` ends
 * the rehearsals `stops`, `leaves` and `asks`. With codex, and after `asks`, the run stopped before its message in the terminal:
 * the thread comes back with nothing said, and the rest is as in [visitReal], with the second and the third message. Pictures: `dev-frame-visit-real-finish-<who>-<back|terminal|line|end>.png`.
 */
internal suspend fun visitRealFinish(project: Project, words: List<String>, frame: suspend (String) -> Unit): String {
  devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home"))?.let { return "not run: $it" }
  if (!running.compareAndSet(false, true)) return "not run: another one runs"
  try {
    visitFinishProblem(words, marksIn(realMark()), marksIn(visitRehearsedMark()), Files.exists(visitStandInMark()), visitInherited(j3.agents.agentEnv().keys))?.let { return "not run: $it" }
    val real = words[0] in VISIT_REAL_AGENTS
    val sent = marksIn(if (real) realMark() else visitRehearsedMark()).orEmpty().size
    val standIn = if (real) null else VisitStandIn.left()
    val settings = J3SettingsService.getInstance()
    val suggests = settings.loadedValues().suggestNextMessage
    try {
      settings.change { it.copy(suggestNextMessage = false) }
      val said = VisitRun(project, if (real) words[0] else "claude", "finish-${words[0]}", if (real) realMark() else visitRehearsedMark(), words[0], null, {}) { withoutBalloons(project); frame(it) }.finish(sent)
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

private fun marksIn(file: Path): List<String>? = if (Files.exists(file)) Files.readAllLines(file).filter { it.isNotBlank() } else null

/** What the app says at its start lies over the box, and would be in the pictures. */
private suspend fun withoutBalloons(project: Project) {
  withContext(Dispatchers.EDT) {
    val notices = NotificationsManager.getNotificationsManager()
    for (owner in listOf(project, null)) notices.getNotificationsOfType(Notification::class.java, owner).forEach { it.hideBalloon() }
  }
  delay(600)
}

private class VisitRun(
  private val project: Project, private val agentId: String, private val name: String,
  /** Where each message is noted before it goes, and as whose. */
  private val mark: Path, private val who: String,
  /** One of [VISIT_CUT_WAYS]: the run is over once the answer stands in the terminal. */
  private val cut: String?,
  private val remember: (String) -> Unit, private val frame: suspend (String) -> Unit,
) {
  private val sessions = ThreadSessions.getInstance()
  private val store = sessions.store
  private val terminals = project.service<ThreadTerminals>()
  private val began = System.currentTimeMillis()
  private var step = "1 (the thread)"
  private var sent = 0
  private var refusals = 0

  /** The program was left in the terminal, for an app that is stopped then. */
  private var left = false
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

  suspend fun run(): String = guarded { trip() }

  /** The rest of a run that stopped after [sentBefore] messages, one or two. */
  suspend fun finish(sentBefore: Int): String {
    sent = sentBefore
    return guarded { if (sentBefore == 1) restFromTerminal() else rest() }
  }

  private suspend fun guarded(does: suspend () -> String): String {
    var said = ""
    try {
      said = "ok: " + does()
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
      if (!left) withContext(NonCancellable) { said += " ${closed()}" }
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

    return "$runs ${fromTerminal(conversation, stays = 1)}"
  }

  /** The steps 3 to 6: into the terminal, a message there, the return, and the last message. The line of this stay is the one with the number [stays]. */
  private suspend fun fromTerminal(conversation: String, stays: Int): String {
    step("3 (into the terminal)")
    intoTerminal()

    step("4 (the message in the terminal)")
    type(SECOND)
    val before = there()
    note()
    write("\r")
    // While it works its screen moves, if only by a second that is counted.
    waitFor("an answer in the terminal", ANSWER_MS) {
      val screen = there()
      val still = sameFor(3_000)
      if (still) (readVisitScreen(screen) as? VisitScreen.Menu)?.let { stop("the program asks: ${it.options}") }
      still && visitAnswered(screen, SECOND, before)
    }
    if (cut == "stops") stop("the rehearsal stops here")
    if (cut == "leaves") return "the program runs in the terminal: stop the app now".also { left = true }
    leaveTerminal()

    step("5 (the return)")
    val line = backAgain(stays)
    if (line.endedAt == null) stop("the line has no time")
    if (thread?.sessionId != conversation) stop("it is another conversation")
    saidThere(line)
    picture(line, "line")

    step("6 (the last message)")
    val last = lastMessage(conversation)
    return "words=[${screenForLog(last)}] sameSession=true files=${line.files} readBack=${line.messages.size} leaveReadBack=${visitSaid(line.messages, leave).second} stay=${(line.endedAt - line.startedAt) / 1000}s"
  }

  /** Finds the thread of the run that stopped, opens its tab, and gives its conversation, and what brought it back. */
  private suspend fun found(): Pair<String, String> {
    step("a (back after the start of the app)")
    val home = J3Paths.home().toRealPath()
    val found = store.list().filter { it.agentId == agentId && Path.of(it.workDir).let { dir -> dir.parent == home && dir.fileName.toString().startsWith("visit-real-$who") } }
    val mine = found.singleOrNull() ?: stop("${found.size} threads of a run are in this home")
    id = mine.id
    val conversation = mine.sessionId ?: stop("the thread has no session")
    if (mine.visit?.sessionId != conversation) stop("the thread was in no terminal with this conversation")
    if (users() != listOf(FIRST)) stop("the thread has other messages: ${users().map(::screenForLog)}")
    val by = if (mine.visit?.state == VisitState.BACK) "the start" else "its tab"
    // As the user finds it: the tab is opened, and nothing else is done.
    withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).openFile(project.service<ThreadFiles>().file(id), true) }
    session = sessions.get(id)
    return conversation to by
  }

  /** After a run that stopped in the terminal before its message there: nothing was said in the stays so far. */
  private suspend fun restFromTerminal(): String {
    val (conversation, by) = found()
    waitFor("the thread is back", 120_000) { visitState == VisitState.BACK }
    val stays = store.transcript(id).filterIsInstance<TranscriptItem.Visit>()
    stays.firstOrNull { visitSaid(it.messages, leave).first.isNotEmpty() }?.let { stop("read back: ${readBack(it)}") }
    if (thread?.away != false || thread?.state != ThreadState.IDLE) stop("the thread is not open: ${thread?.state}")
    waitFor("the box is open", 10_000) { boxLocked() == false }
    delay(600)
    frame("visit-real-$name-back")
    return "model=${thread?.modelId} effort=${thread?.effortId} back=$by staysBefore=${stays.size} ${fromTerminal(conversation, stays.size + 1)}"
  }

  private suspend fun rest(): String {
    val (conversation, by) = found()
    val first = backAgain(1)
    saidThere(first)
    if (thread?.sessionId != conversation) stop("it is another conversation")
    waitFor("the box is open", 10_000) { boxLocked() == false }
    picture(first, "back")

    step("b (a stay without a message)")
    intoTerminal()
    leaveTerminal()
    val second = backAgain(2)
    val (there, leaveRead) = visitSaid(second.messages, leave)
    if (there.isNotEmpty()) stop("read back: ${readBack(second)}")
    if (second.endedAt == null || second.files != 0) stop("the line says ended=${second.endedAt} files=${second.files}")
    if (thread?.sessionId != conversation) stop("it is another conversation")
    waitFor("the box is open", 10_000) { boxLocked() == false }
    picture(second, "line")

    step("c (the last message)")
    if (users() != listOf(FIRST)) stop("the thread has other messages: ${users().map(::screenForLog)}")
    val last = lastMessage(conversation)
    return "model=${thread?.modelId} effort=${thread?.effortId} back=$by words=[${screenForLog(last)}] sameSession=true readBack=${first.messages.size} " +
           "firstEnd=${if (first.endedAt == null) "unknown" else "known"} secondLine=[${j3.ui.chat.visitLine(second)}] leaveReadBack=$leaveRead stays=${store.transcript(id).count { it is TranscriptItem.Visit }}"
  }

  /** The user's messages of the thread, without those in the terminal. */
  private fun users(): List<String> = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text.trim() }

  /** From j3 into the program of the agent, up to its empty box. */
  private suspend fun intoTerminal() {
    waitFor("the thread can go: ${session.visitRefusal()}", 15_000) { session.visitRefusal() == null }
    val stayBefore = thread?.visit?.id
    project.service<TerminalVisitStarter>().go(id)
    waitFor("the terminal is there", 120_000) {
      session.visitProblem.value?.let { stop("the terminal did not start: $it") }
      // It can be over between two looks.
      thread?.visit?.let { if (it.id != stayBefore && it.state != VisitState.IN_TERMINAL) stop("the program ended at once") }
      visitState == VisitState.IN_TERMINAL && withContext(Dispatchers.EDT) { terminals.runsOwnProgram(id) }
    }
    ready()
    val locked = boxLocked()
    if (locked != true) stop("the box is not locked: $locked")
    // As a message that may start a turn asks. Were the thread not held, this one would still not go: its own condition says no.
    if (session.submitIfIdle("This is not sent", onlyIf = { false })) stop("the thread takes a message while it is in the terminal")
    if (session.connected) stop("an agent of j3 runs beside the terminal")
    delay(600)
    frame("visit-real-$name-terminal")
  }

  /** Whether the box of the thread's tab is locked; null for a tab that is not there. */
  private suspend fun boxLocked(): Boolean? = withContext(Dispatchers.EDT) {
    FileEditorManager.getInstance(project).getEditors(project.service<ThreadFiles>().file(id)).filterIsInstance<ThreadEditor>().firstOrNull()?.stateForDev?.let { it.visit?.locked == true }
  }

  private val leave = if (agentId == "codex") "/quit" else "/exit"

  /** Ends the program with its own word. */
  private suspend fun leaveTerminal() {
    type(leave)
    write("\r")
    // A list of commands can take the first Enter for the word alone.
    if (withTimeoutOrNull(8_000) { while (visitState == VisitState.IN_TERMINAL) delay(100); true } != true && visitTyped(there(), leave)) write("\r")
  }

  /** Waits for the thread to be j3's again, with [stays] lines of stays by now, and gives the last. */
  private suspend fun backAgain(stays: Int): TranscriptItem.Visit {
    // The state of the stay before is the same one: the line of this one says that it is over.
    waitFor("the thread is back", 120_000) { visitState == VisitState.BACK && store.transcript(id).count { it is TranscriptItem.Visit } >= stays }
    val lines = store.transcript(id).filterIsInstance<TranscriptItem.Visit>()
    if (lines.size != stays) stop("there are ${lines.size} lines of stays, not $stays")
    if (thread?.away != false || thread?.state != ThreadState.IDLE) stop("the thread is not open: ${thread?.state}")
    return lines.last()
  }

  private fun readBack(line: TranscriptItem.Visit) = line.messages.map { "${if (it.user) "user" else "agent"}: ${screenForLog(it.text)}" }

  /** The line has the message of the terminal and its answer, and no file. */
  private fun saidThere(line: TranscriptItem.Visit) {
    if (line.files != 0) stop("the line says files=${line.files}")
    val read = visitSaid(line.messages, leave).first
    if (read.size != 2 || !read[0].user || read[0].text.trim() != SECOND || read[1].user || !isOk(read[1].text)) stop("read back: ${readBack(line)}")
  }

  /** The chat with the open [line]. */
  private suspend fun picture(line: TranscriptItem.Visit, of: String) {
    WorkLogDev.open.value = id to setOf(line.key)
    delay(1_800)
    frame("visit-real-$name-$of")
    WorkLogDev.open.value = null
  }

  private suspend fun lastMessage(conversation: String): String {
    val last = message(THIRD)
    if (listOf("KIWI", "PLUM").any { it !in last.uppercase() }) stop("it does not know both words: ${screenForLog(last)}")
    if (thread?.sessionId != conversation) stop("it is another conversation")
    delay(1_000)
    frame("visit-real-$name-end")
    return last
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

  /** Notes the next message in the mark, before what it says is done. A home that has the mark of a real run takes no other one. */
  private suspend fun note() {
    withContext(Dispatchers.IO) {
      // Read again right before: what the home says to be sent is what counts, and no fourth one ever goes.
      if (sent >= 3 || marksIn(mark).orEmpty() != visitMarks(who, sent)) stop("the home says something else by now")
      Files.writeString(mark, "${visitMark(who, sent + 1)}\n", if (sent == 0) StandardOpenOption.CREATE_NEW else StandardOpenOption.APPEND)
    }
    sent++
  }

  private fun lastAnswer(): String = store.transcript(id).filterIsInstance<TranscriptItem.AgentMessage>().lastOrNull()?.text.orEmpty()
  private fun isOk(text: String): Boolean = text.filter(Char::isLetter).equals("ok", ignoreCase = true)

  /** Sends [text] from j3, once, and gives what the agent said. What it asks meanwhile gets a no. */
  private suspend fun message(text: String): String {
    val before = store.transcript(id).mapTo(HashSet()) { it.key }
    note()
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
    if (cut == "asks") stop("the rehearsal stops at the question: ${menu.options}")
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
