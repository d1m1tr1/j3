package j3.ui.panel

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.permissions.PermissionMode
import j3.review.OpeningKey
import j3.review.PickFor
import j3.review.PickerRow
import j3.review.ReviewAsk
import j3.review.ReviewFit
import j3.review.ReviewerChoices
import j3.review.openReview
import j3.review.reviewerChoices
import j3.review.reviewerWord
import j3.review.whoCanReview
import j3.sessions.ThreadSessions
import j3.threads.J3Thread
import j3.threads.TranscriptItem
import j3.ui.right.ChangeScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Dimension
import java.awt.event.KeyEvent
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.swing.JComponent

/**
 * Who reviews: the picker, the pick that a thread keeps, and the start of a review (#93). A review starts only on a press of Review, or on a pick
 * after one; always by the agent that was picked, never by another one.
 */
@Service(Service.Level.PROJECT)
internal class ReviewerPicks(private val project: Project, private val scope: CoroutineScope) {
  private val sessions get() = ThreadSessions.getInstance()
  private val store get() = sessions.store

  /** The modes that the last session of an agent named, as they were read last, by the agent and its command. For the UI thread, which reads no file. */
  private val modesRead = ConcurrentHashMap<j3.threads.AgentIdentity, Set<PermissionMode>>()

  private fun ready(agentId: String) = j3.settings.AgentStatesService.getInstance().book.all.value[j3.agents.gateId(agentId)]

  /** The modes that the last session of [agent] named; null for none. Reads a file. */
  fun known(agent: AgentDefinition): Set<PermissionMode>? {
    return sessions.modesOf(agent)?.also { modesRead[j3.sessions.identityOf(agent)] = it }
  }

  /** Whether the reviewer of [thread] can review; null for a thread that has none. Reads a file: not for the UI thread. */
  fun fit(thread: J3Thread): ReviewFit? = thread.reviewer?.let { j3.review.reviewerFit(it, ::known) }

  /** As [fit], by what was read last. An agent whose modes were not read yet is looked at when the button is pressed. */
  fun fitShown(thread: J3Thread): ReviewFit? = thread.reviewer?.let { pick ->
    val now = AgentDefinitions.byId(pick.agent.id)
    val modes = now?.takeIf { it.learnsModes }?.let { modesRead[j3.sessions.identityOf(it)] }
    whoCanReview(pick, now, ready(pick.agent.id), modes).takeIf { (it as? ReviewFit.No)?.why != j3.review.ReviewNo.NOT_SEEN }
  }

  private fun choices(what: PickFor, thread: J3Thread): ReviewerChoices = reviewerChoices(
    what, thread.agentId, thread.reviewer, AgentDefinitions.all(), j3.settings.J3SettingsService.getInstance().values.value.hiddenAgents.toSet(),
    j3.settings.AgentStatesService.getInstance().book.all.value, ::known, agentAsks = j3.talk.SECOND_OPINION_ENABLED,
  )

  /**
   * The press on the value of the row Reviewer of the thread [threadId]: the picker, whose pick is stored and starts nothing. [shown]: the row
   * still shows that thread.
   */
  fun pickForThread(threadId: String, host: JComponent?, bounds: androidx.compose.ui.geometry.Rect?, shown: () -> Boolean) {
    val opened = openedBy()
    scope.launch(Dispatchers.IO) {
      val thread = store.get(threadId)?.takeIf { !it.isReview } ?: return@launch
      open(PickFor.Thread, thread, opened, { shown() }, { popup -> showUnder(popup, host, bounds) }) { row ->
        keep(threadId, row, reviewerWord("save.pick"))
        null
      }
    }
  }

  /**
   * The press of Review for the changes of the thread [threadId] in [scope] against [base], [files] of them: the review that is open comes to the
   * front; else the reviewer of the thread starts one; with none, or one that cannot review, the picker opens at [anchor], and the pick is
   * stored and starts it. [filesNow] says how many files the list shows for that very thread and scope; null when it shows something else.
   */
  fun review(threadId: String, scope: ChangeScope, base: String?, files: Int, scopeWords: String, anchor: () -> JComponent?, filesNow: () -> Int?, restart: Boolean = false) {
    val opened = openedBy()
    this.scope.launch(Dispatchers.IO) {
      val thread = store.get(threadId) ?: return@launch
      val chosenAgentId = thread.reviewer?.agent?.id
      openReview(store.list(), threadId, reviewerAgentId = chosenAgentId, runningOnly = restart)?.let { return@launch show(it.id) }
      if (files <= 0 || !j3.review.reviewOffered(scope, thread.isReview).first) return@launch
      (fit(thread) as? ReviewFit.Can)?.let { return@launch start(thread, it, scope, base, files, scopeWords, restart = restart) }
      open(PickFor.Changes(files), thread, opened, { filesNow() != null }, { popup -> anchor()?.takeIf { it.isShowing }?.let { inside(popup, it, java.awt.Point(0, it.height)) } ?: popup.showCenteredInCurrentWindow(project) }) { row ->
        val now = store.get(threadId) ?: return@open null
        val pickedAgentId = row.pick?.agent?.id
        openReview(store.list(), threadId, reviewerAgentId = pickedAgentId, runningOnly = restart)?.let { show(it.id); return@open null }
        val left = withContext(Dispatchers.EDT) { filesNow() } ?: return@open null
        if (left <= 0) return@open j3.review.REVIEW_NOTHING
        val fit = fit(row)
        if (fit !is ReviewFit.Can) return@open (fit as? ReviewFit.No)?.words
        if (keep(threadId, row, reviewerWord("save.review"))) start(now, fit, scope, base, left, scopeWords, restart = restart)
        null
      }
    }
  }

  /** The press of the card of the pull request [number]: the picker, each time. Nothing is stored; [start] is told who reviews. */
  fun pickForPull(formId: String, number: Int, host: JComponent?, bounds: androidx.compose.ui.geometry.Rect?, start: (AgentDefinition, Set<PermissionMode>?) -> Unit) {
    val opened = openedBy()
    scope.launch(Dispatchers.IO) {
      val thread = store.get(formId) ?: return@launch
      open(PickFor.Pull(number), thread, opened, { project.service<j3.ui.ThreadsController>().visibleId() == formId }, { popup -> showUnder(popup, host, bounds) }) { row ->
        val fit = fit(row)
        if (fit is ReviewFit.Can) start(fit.agent, known(fit.agent))
        (fit as? ReviewFit.No)?.words
      }
    }
  }

  /** Whether the agent of [row] can review at this moment. */
  private fun fit(row: PickerRow): ReviewFit? = row.pick?.let { j3.review.reviewerFit(it, ::known) }

  /** Stores the pick of [row] on the disk. A disk that refuses leaves the one from before, and the thread says [refused]. */
  private fun keep(threadId: String, row: PickerRow, refused: String): Boolean = try {
    store.setReviewer(threadId, row.pick)
    true
  }
  catch (_: IOException) {
    try { store.append(threadId, TranscriptItem.Notice("reviewer-${System.nanoTime()}", refused, isError = true)) } catch (_: Exception) { }
    false
  }

  private suspend fun start(thread: J3Thread, by: ReviewFit.Can, scope: ChangeScope, base: String?, files: Int, scopeWords: String, restart: Boolean = false) {
    val started = j3.review.startReview(
      store, ReviewAsk(thread.id, thread.title, scope, base, files, thread.workDir), by.agent, scopeWords, thread.baseCommit, secrets = sessions.talk.secretsOf(thread.id), known = known(by.agent), restart = restart,
    ) { made, prompt -> send(made, prompt) } ?: return
    show(started.threadId)
  }

  /** The first message of the review [threadId], which counts as one that the user sends now: when it does not go it is in the box there. */
  fun send(threadId: String, prompt: String) {
    sessions.get(threadId).submit(j3.agents.Message(prompt), onNotStarted = { j3.ui.chat.backToBox(store, threadId, j3.ui.chat.Draft(prompt)) })
  }

  private suspend fun show(threadId: String) = withContext(Dispatchers.EDT) { if (!project.isDisposed) project.service<j3.ui.ThreadsController>().actions.open(threadId) }

  /** Whether a key opens what is opened now, and the look at that key. Called in the press itself. */
  private fun openedBy(): Pair<OpeningKey, Boolean> {
    val event = java.awt.EventQueue.getCurrentEvent()
    return OpeningKey((event as? KeyEvent)?.id == KeyEvent.KEY_PRESSED) to (event is KeyEvent)
  }

  private var shown: JBPopup? = null

  /** For a dev run, whose window can stand behind another app's: the picker stays open there. */
  @Volatile internal var staysBehind = false

  /** Under the thing at [bounds] of the Compose content of [host]. */
  private fun showUnder(popup: JBPopup, host: JComponent?, bounds: androidx.compose.ui.geometry.Rect?) {
    if (host == null || !host.isShowing) popup.showCenteredInCurrentWindow(project)
    else inside(popup, host, j3.ui.pointUnder(bounds, com.intellij.ui.scale.JBUIScale.sysScale(host)))
  }

  /** At [point] of [host], and as far to the left as it takes to stay inside the window (board R2). */
  private fun inside(popup: JBPopup, host: JComponent, point: java.awt.Point) {
    val window = javax.swing.SwingUtilities.getWindowAncestor(host)
    val at = if (window == null) point.x else {
      val left = javax.swing.SwingUtilities.convertPoint(host, point, window).x
      point.x + pickerShift(left, com.intellij.util.ui.JBUI.scale(PICKER_WIDTH), window.width - com.intellij.util.ui.JBUI.scale(EDGE))
    }
    popup.show(com.intellij.ui.awt.RelativePoint(host, java.awt.Point(at, point.y)))
  }

  /**
   * Opens the picker for [what] of [thread]. It is for that very wish: it closes when [still] says that the window shows something else.
   * [picked] does what the pick is for, and gives a reason when it could not: the picker stays then, and says it.
   */
  private suspend fun open(what: PickFor, thread: J3Thread, opened: Pair<OpeningKey, Boolean>, still: () -> Boolean, place: (JBPopup) -> Unit, picked: suspend (PickerRow) -> String?) {
    val now = MutableStateFlow(choices(what, thread))
    withContext(Dispatchers.EDT) {
      if (project.isDisposed || !still()) return@withContext
      shown?.takeIf { !it.isDisposed }?.cancel()
      var popup: JBPopup? = null
      var busy = false
      fun pick(row: PickerRow) {
        if (busy) return
        busy = true
        scope.launch(Dispatchers.IO) {
          val why = try { picked(row) } finally { withContext(kotlinx.coroutines.NonCancellable + Dispatchers.EDT) { busy = false } }
          val fresh = if (why == null) null else store.get(thread.id)?.let { choices(what, it) }
          withContext(Dispatchers.EDT) { if (fresh == null) popup?.cancel() else now.value = fresh.copy(hint = why!!) }
        }
      }
      val panel = j3.ui.j3ComposePanel {
        val choices by now.collectAsState()
        ReviewerPickerView(
          choices, opened.first, opened.second, ::pick,
          onMore = {
            popup?.cancel()
            j3.settings.showJ3Settings(project, j3.settings.SettingsPage.AGENTS, j3.settings.AGENTS_TO_INSTALL)
          },
          // Told in the middle of the measuring, in which the window may not change its size: after it.
          onHeight = { px -> javax.swing.SwingUtilities.invokeLater { popup?.let { sized(it, px) } } },
        )
      }
      panel.preferredSize = Dimension(com.intellij.util.ui.JBUI.scale(PICKER_WIDTH), com.intellij.util.ui.JBUI.scale(estimate(now.value)))
      popup = com.intellij.openapi.ui.popup.JBPopupFactory.getInstance().createComponentPopupBuilder(panel, panel)
        .setRequestFocus(true).setFocusable(true).setMovable(false).setResizable(false).setShowBorder(false).setShowShadow(true).setCancelOnClickOutside(true).setCancelKeyEnabled(true).setCancelOnWindowDeactivation(!staysBehind)
        .createPopup().also { shown = it }
      place(popup)
      while (popup.isDisposed.not()) {
        if (!still()) popup.cancel()
        delay(STILL_MS)
      }
    }
  }

  /** Gives the window of the picker the height [px] that its content has, in pixels of that content. */
  private fun sized(popup: JBPopup, px: Int) {
    val high = j3.ui.hostHeight(px, com.intellij.ui.scale.JBUIScale.sysScale(popup.content))
    if (!popup.isDisposed && popup.isVisible && kotlin.math.abs(popup.size.height - high) > 1) popup.size = Dimension(popup.size.width, high)
  }

  private companion object {
    /** How often an open picker looks whether it is still for what the window shows. */
    const val STILL_MS = 200L

    /** The least room between the picker and the edge of the window. */
    const val EDGE = 8

    /** About how high the picker is, for the moment before it is drawn. */
    fun estimate(choices: ReviewerChoices): Int = 60 + choices.rows.sumOf { row -> 24 + (row.note?.let { (it.length / 38 + 1) * 16 } ?: 0) } + if (choices.more) 34 else 0
  }
}

/** How far a list of [width] that begins at [left] moves to the side, to end before [right]: never past the left edge of the window. */
internal fun pickerShift(left: Int, width: Int, right: Int): Int = (right - width - left).coerceAtMost(0).coerceAtLeast(-left)
