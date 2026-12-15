package j3.dev

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import j3.J3Paths
import j3.agents.replay.REVIEW_FEED_PROMPT
import j3.sessions.ThreadSessions
import j3.talk.Level
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.ui.chat.ThreadFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.awt.image.BufferedImage
import javax.imageio.ImageIO

/** The first message of the drawing `StartThread`, as the starter's agent asks it; Replay plays its scenario. */
private const val P25_TEXT = "$REVIEW_FEED_PROMPT Read internal/pricing/feed.go and its tests, and report what you find. Do not change files."
private const val P25_TITLE = "Review the price feed"

/** [component] drawn at twice its size to `<j3 home>/<name>.png`; the file's name, or `none` for nothing to draw. */
private suspend fun p25Draw(component: java.awt.Component?, name: String): String {
  val image = withContext(Dispatchers.EDT) {
    val drawn = component?.takeIf { it.width > 0 && it.height > 0 } ?: return@withContext null
    BufferedImage(drawn.width * 2, drawn.height * 2, BufferedImage.TYPE_INT_RGB).also {
      val graphics = it.createGraphics()
      graphics.scale(2.0, 2.0)
      drawn.paint(graphics)
      graphics.dispose()
    }
  } ?: return "none"
  val file = "$name.png"
  withContext(Dispatchers.IO) { ImageIO.write(image, "png", J3Paths.home().resolve(file).toFile()) }
  return file
}

/**
 * Settings › Agents in a window tall enough for the rows of each project under the agents, built without being shown
 * (it is modal), drawn at twice its size to `<j3 home>/<name>.png`. The file's name.
 */
private suspend fun p25Settings(project: Project, name: String): String {
  val dialog = withContext(Dispatchers.EDT) { j3.settings.J3SettingsDialog(project, j3.settings.SettingsPage.AGENTS).also { it.window.pack() } }
  try {
    // The page draws itself after it is made; the agents are asked on the side.
    delay(3500)
    suspend fun draw(): String {
      val root = withContext(Dispatchers.EDT) {
        dialog.window.setSize(dialog.window.width, 1700)
        dialog.rootPane.also { root -> com.intellij.util.ui.UIUtil.uiTraverser(root).forEach { it.doLayout() } }
      }
      return p25Draw(root, name)
    }
    // A Compose page measures itself when it is first drawn and is laid out at that height after it: the picture is the second.
    draw()
    delay(900)
    return draw()
  }
  finally {
    withContext(NonCancellable + Dispatchers.EDT) { dialog.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE) }
  }
}

/**
 * `p25-start` (issue #25, drawing `StartThread`): in the dev repository [repository], the Replay threads `Fix the
 * price feed` (Supervised) and `Docs for the API` (done). Its agent calls j3's tools through the real tool server as an
 * agent does; no real agent is started. Messaging is Ask each time for the run; starting is Ask each time, then Allowed.
 * Both levels are set back at the end, as the file held them; an unreadable talk.json changes nothing, a level not kept
 * stops the run, and the line says when the levels could not be put back. Frames, each in J3 Light and J3 Dark, to `p25-start-<n>-<theme>.png`:
 * 1 the card, 2 the line after `Start`, 3 the thread list, 4 Settings › Agents (messaging Off as drawn), 5 under Allowed
 * the step line and the note, 6 the stopped thread (and `6s`, the starter after the stop). The line says the words of
 * each frame. [thread] makes a Replay thread of the dev repository with its tab in front; [remember] records a thread
 * for `dev-clean`.
 */
internal suspend fun p25Start(
  project: Project, repository: String, thread: suspend (String) -> j3.threads.J3Thread, remember: (String) -> Unit,
): String {
  val sessions = ThreadSessions.getInstance()
  val store = sessions.store
  val levels = j3.talk.TalkStore()
  // The levels as the file holds them, in one read: a file that cannot be read is no Off, and then nothing is changed.
  val before = p25LevelsBefore(withContext(Dispatchers.IO) { levels.levelsNow() }, repository)
    ?: return "talk.json cannot be read, nothing was done"
  /** Sets the levels given; false when one of them was not kept. */
  suspend fun write(messages: Level? = null, starts: Level? = null): Boolean = withContext(Dispatchers.IO) {
    val kept = messages?.let { levels.setLevel(repository, it) } ?: true
    kept and (starts?.let { levels.setStartLevel(repository, it) } ?: true)
  }
  /** Sets the levels given; a level not kept stops the run, which then puts back what it can. */
  suspend fun level(messages: Level? = null, starts: Level? = null) {
    if (!write(messages, starts)) throw P25LevelNotSet()
  }
  suspend fun until(check: () -> Boolean): Boolean = withTimeoutOrNull(90_000) { while (!check()) delay(100); true } ?: false
  fun idle(id: String) = store.get(id)?.state.let { it != ThreadState.WORKING } && sessions.getOrNull(id)?.busy != true
  fun startLine() = "talk: start_thread " + buildJsonObject {
    put("text", JsonPrimitive(P25_TEXT)); put("title", JsonPrimitive(P25_TITLE)); put("worktree", JsonPrimitive(true))
  }
  fun stopLine(id: String) = "talk: stop_thread " + buildJsonObject { put("id", JsonPrimitive(id)) }
  fun cards(id: String) = store.transcript(id).filterIsInstance<TranscriptItem.TalkStart>()
  fun notes(id: String) = store.transcript(id).filterIsInstance<TranscriptItem.FromThread>().filter { it.note }
  suspend fun front(id: String) = withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).openFile(project.service<ThreadFiles>().file(id), true) }
  suspend fun tab() = withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).selectedEditor?.component }
  suspend fun list() = withContext(Dispatchers.EDT) { ToolWindowManager.getInstance(project).getToolWindow(j3.ui.windows.J3Window.THREADS.id)?.also { it.show() }?.component }
  /** The thread [starter] started that is not among [known], once it is there; its id is recorded for `dev-clean`. */
  suspend fun startedOf(starter: String, known: Set<String>): String? {
    until { store.list().any { it.startedBy?.threadId == starter && it.id !in known } }
    return store.list().firstOrNull { it.startedBy?.threadId == starter && it.id !in known }?.id?.also(remember)
  }
  val pictures = ArrayList<String>()
  val said = ArrayList<String>()
  var restored = false
  // True once the run has a line of its own to say, which then says a failed restore.
  var lineSaid = false
  val ended = try {
    level(messages = Level.ASK, starts = Level.ASK)
    val docs = thread("Docs for the API")
    store.update(docs.id) { it.copy(finishedAt = System.currentTimeMillis() - 3_600_000, outcome = j3.threads.TurnOutcome.DONE, sessionId = "p25-docs") }
    val starter = thread("Fix the price feed")
    val id = starter.id
    // On main, as drawn: a worktree it starts is made from main, and the card says so.
    store.update(id) { it.copy(branch = "main") }
    // 1: under Ask each time, the card, and nothing starts before Start.
    sessions.get(id).start(startLine())
    val asked = until { cards(id).any { it.state == "asked" } }
    val card = cards(id).last()
    val madeBefore = store.list().count { it.startedBy?.threadId == id }
    front(id)
    delay(1500)
    inBothThemes { theme -> pictures += p25Draw(tab(), "p25-start-1-$theme") }
    val (place, where) = j3.talk.placeParts(card.place)
    said += "1=[${j3.talk.START_CARD_TITLE} | ${j3.talk.START_CARD_LINE} | Agent ${card.agent} | Place $place · $where | " +
            "Mode ${j3.talk.startModeWords(card.mode, card.starterMode)} | Title ${card.title} | ${card.text} | ${j3.talk.startCardFoot(card.left)} | " +
            "${j3.talk.DONT_START} | ${j3.talk.START_BUTTON}] asked=$asked madeBefore=$madeBefore"
    // 2 and 3: Start; the card becomes the line of what started, with its state now; the list says who started it.
    sessions.talk.answerStart(id, card.key, start = true)
    val first = startedOf(id, emptySet())
    val working = first != null && until { store.transcript(first).any { it is TranscriptItem.ToolCall && it.title.startsWith("go test") } }
    until { idle(id) }
    // A window just shown paints after a moment: drawn before, it is black.
    list()
    delay(2500)
    inBothThemes { theme ->
      front(id)
      list()
      delay(2500)
      pictures += p25Draw(tab(), "p25-start-2-$theme")
      pictures += p25Draw(list(), "p25-start-3-$theme")
    }
    val line = cards(id).last { it.key == card.key }
    val firstThread = first?.let { store.get(it) }
    val row = project.service<j3.ui.ThreadsController>().state.value.groups.flatMap { it.rows }.firstOrNull { it.threadId == first }
    said += "2=[${j3.talk.STARTED_CARD_TITLE} | ${line.title} · ${firstThread?.agentId} · ${firstThread?.let { j3.ui.threadStatus(it).label }} | " +
            "${line.at?.let { j3.talk.pressedStart(it) }}] working=$working"
    said += "3=[${row?.title} | ${row?.startedBy?.let { "${j3.ui.STARTED_BY} ${it.title}" }} | ${row?.projectLabel} | ${row?.statusLabel}]"
    // Its first turn ends: one note comes.
    val firstNoted = first != null && until { idle(first) && notes(id).isNotEmpty() && idle(id) }
    // 4: Settings › Agents, as drawn: messaging Off, starting Ask each time.
    level(messages = Level.OFF)
    inBothThemes { theme -> pictures += p25Settings(project, "p25-start-4-$theme") }
    said += "4=[${j3.talk.START_SETTING} | ${j3.talk.START_SETTING_LINE} | Off, Ask each time, Allowed | start=${withContext(Dispatchers.IO) { levels.startLevel(repository) }}]"
    level(messages = Level.ASK, starts = Level.ALLOWED)
    // 5: under Allowed the step line `Started`, and the note when its first turn ends.
    sessions.get(id).start(startLine())
    val second = startedOf(id, setOfNotNull(first))
    val secondNoted = second != null && until { idle(second) && notes(id).size >= 2 && idle(id) }
    inBothThemes { theme ->
      // After the theme changed the chat stands where it was: shown anew from another tab, it is at its newest.
      second?.let { front(it) }
      delay(500)
      front(id)
      delay(1500)
      pictures += p25Draw(tab(), "p25-start-5-$theme")
    }
    val step = cards(id).lastOrNull { it.state == "allowed" }
    said += "5=[Started ${step?.title} ${step?.at?.let { j3.talk.startClock(it) }} | From ${notes(id).lastOrNull()?.fromTitle}${j3.talk.NOTE_FROM_J3} | not from you | " +
            "${notes(id).lastOrNull()?.text}] noted=$firstNoted,$secondNoted"
    // 6: one more, stopped by its starter while it works.
    sessions.get(id).start(startLine())
    val third = startedOf(id, setOfNotNull(first, second))
    val running = third != null && until { store.transcript(third).any { it is TranscriptItem.ToolCall && it.title.startsWith("go test") } }
    until { idle(id) }
    if (third != null) sessions.get(id).start(stopLine(third))
    val stopped = third != null && until {
      store.transcript(third).any { it is TranscriptItem.StoppedBy } && store.transcript(id).any { it is TranscriptItem.StartedStopped } && idle(third) && idle(id)
    }
    // The stop's note comes too; then the pictures.
    third?.let { until { notes(id).size >= 3 && idle(id) } }
    inBothThemes { theme ->
      third?.let { front(it) }
      delay(1500)
      pictures += p25Draw(tab(), "p25-start-6-$theme")
      front(id)
      delay(1500)
      pictures += p25Draw(tab(), "p25-start-6s-$theme")
    }
    val by = third?.let { store.transcript(it).filterIsInstance<TranscriptItem.StoppedBy>().lastOrNull() }
    val stop = store.transcript(id).filterIsInstance<TranscriptItem.StartedStopped>().lastOrNull()
    said += "6=[${by?.let { j3.talk.stoppedByWords(it.byTitle, it.at) }} | ${stop?.let { j3.talk.startedStoppedWords(it.title, it.at) }} | " +
            "outcome=${third?.let { store.get(it)?.outcome }} | note=${notes(id).lastOrNull()?.text}] running=$running stopped=$stopped"
    (said.joinToString(" ") + " pictures=" + pictures.joinToString(",")).also { lineSaid = true }
  }
  catch (_: P25LevelNotSet) {
    lineSaid = true
    "a level of the dev repository could not be set; the run stopped. " + said.joinToString(" ")
  }
  finally {
    restored = withContext(NonCancellable) { write(messages = before.first, starts = before.second) }
    // Whatever goes on from here: a failed restore is in the log.
    p25RestoreLog(restored, lineSaid)?.let { com.intellij.openapi.diagnostic.Logger.getInstance("#j3.dev.P25Dev").warn(it) }
  }
  return ended + p25RestoreWords(restored)
}

/** A level of the dev repository that was not kept: the run stops. */
private class P25LevelNotSet : RuntimeException()

/** Messaging and starting of [repository] as [snapshot] holds them; null when talk.json could not be read. */
internal fun p25LevelsBefore(snapshot: j3.talk.TalkLevels?, repository: String): Pair<Level, Level>? =
  snapshot?.let { (it.levels[repository] ?: Level.OFF) to (it.starts[repository] ?: Level.ASK) }

/** The words the line ends with when the levels were not put back; none when they were. */
internal fun p25RestoreWords(restored: Boolean): String = if (restored) "" else " RESTORE FAILED: the levels of the dev repository were not put back"

/** A dev log line for a restore that failed while the run itself failed, so that no line of the run says it; null otherwise. */
internal fun p25RestoreLog(restored: Boolean, lineSaid: Boolean): String? =
  if (restored || lineSaid) null else "j3 dev p25-start: the run failed;" + p25RestoreWords(false)
