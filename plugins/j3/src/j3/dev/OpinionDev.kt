package j3.dev

import com.intellij.ide.ui.LafManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import j3.agents.AgentDefinitions
import j3.review.Finding
import j3.review.OpinionAsk
import j3.review.OpinionState
import j3.review.Severity
import j3.sessions.ThreadSessions
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.ui.J3_DARK
import j3.ui.J3_LIGHT
import j3.ui.right.ChangeScope
import j3.ui.windows.J3Window
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.nio.file.Path

/**
 * `opinion-shots` (#92, boards `FluentTools` F4 and `ThreadReviewer` R6): in the running app, light and dark, with Replay alone. The question of
 * the agent is asked in its place, as the tool does it, and so is the list of findings: Replay has no tools. Nobody is asked, a review runs, a
 * file is written meanwhile, it has ended, one finding is dismissed and one is put into the box. Drawn as `opinion-<theme>-<what>`.
 */
internal suspend fun opinionShots(
  project: Project, repository: String, remember: (String) -> Unit, open: suspend (String) -> Unit, window: suspend (J3Window) -> Unit, frame: suspend (String) -> Unit,
): String {
  devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home"))?.let { return "not run: $it" }
  val sessions = ThreadSessions.getInstance()
  val store = sessions.store
  val said = ArrayList<String>()
  suspend fun <T> ui(act: () -> T): T = withContext(Dispatchers.EDT) { act() }
  suspend fun until(what: String, limitMs: Long = 60_000, done: () -> Boolean) { withTimeoutOrNull(limitMs) { while (!done()) delay(20) } ?: run { said += "TOO LONG: $what" } }
  val laf = LafManager.getInstance()
  val was = ui { laf.currentUIThemeLookAndFeel }
  val folder = Path.of(repository)
  val files = listOf("Cart.kt", "Totals.kt")
  try {
    for ((theme, name) in listOf(J3_LIGHT to "light", J3_DARK to "dark")) {
      ui { laf.setCurrentLookAndFeel(laf.installedThemes.first { it.id == theme }, false); laf.updateUI() }
      withContext(Dispatchers.IO) { Files.writeString(folder.resolve("Cart.kt"), "fun total() = 1\nfun count() = 2\n") }
      val id = store.create(repository, AgentDefinitions.replay.id, null, "Round the cart totals").id.also(remember)
      open(id)
      window(J3Window.DETAILS)
      sessions.get(id).submit(j3.agents.replay.OPINION_PROMPT)
      until("the agent asks") { store.transcript(id).any { it is TranscriptItem.AgentMessage } }
      fun lines() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().filter { it.opinion != null }
      suspend fun ask() = withContext(Dispatchers.IO) { sessions.opinions.ask(id, OpinionAsk(ChangeScope.UNCOMMITTED, "the rounding", null)) { true } }
      said += "$name none=${ask()}"
      delay(800)
      frame("opinion-$name-none")
      withContext(Dispatchers.IO) { store.setReviewer(id, j3.review.reviewerPick(AgentDefinitions.replay)) }
      said += "asked=${ask().javaClass.simpleName}"
      val review = store.list().firstOrNull { it.reviewOf?.threadId == id } ?: run { said += "NO REVIEW"; return said.joinToString(" | ") }
      remember(review.id)
      until("the reviewer works") { store.get(review.id)?.turnStartedAt != null }
      sessions.opinions.report(review.id, listOf(
        Finding(Severity.HIGH, "The tax line still uses the old rounding", "Cart.kt", 1, "It rounds each line, so an order of three lines can be one cent off.", sure = true),
        Finding(Severity.MEDIUM, "No test for an empty order", "Cart.kt", 2, "Order.total divides by the number of lines.", sure = true),
        Finding(Severity.LOW, "The name “calc” says little", null, null, "“roundedTotal” would tell what it gives."),
      )).let { said += "reported=$it" }
      until("the look before") { (store.transcript(review.id).firstOrNull() as? TranscriptItem.UserMessage)?.checkpoint != null }
      delay(1_000)
      frame("opinion-$name-runs")
      said += "runs=${lines().last().opinion?.state}"
      withContext(Dispatchers.IO) { Files.writeString(folder.resolve("Cart.kt"), "fun total() = 3\nfun count() = 2\n") }
      until("the end") { lines().last().opinion?.state != OpinionState.RUNS }
      until("the result is given and the review settled") { store.get(review.id)?.state == ThreadState.SETTLED && store.get(id)?.state == ThreadState.IDLE }
      delay(1_500)
      frame("opinion-$name-ended")
      val key = lines().last().key
      withContext(Dispatchers.IO) { sessions.opinions.dismiss(id, key, 2, true) }
      j3.ui.chat.ComposerRequests.insertWhenShown(id, j3.review.findingMessage("Replay", lines().last().opinion!!.findings.first()))
      delay(1_500)
      frame("opinion-$name-dismissed")
      val opinion = lines().last().opinion!!
      said += "ended='${lines().last().text}' notes=${j3.review.opinionNotes(opinion)} changed=${opinion.findings.map { it.changed }} review=${store.get(review.id)?.state} " +
              "messages=${store.get(id)?.durableMessages?.map { "${it.kind} ${it.state}" }}"
    }
  }
  finally {
    withContext(NonCancellable) {
      ui { if (was != null) { laf.setCurrentLookAndFeel(was, false); laf.updateUI() } }
      withContext(Dispatchers.IO) { for (file in files) Files.deleteIfExists(folder.resolve(file)) }
    }
  }
  return said.joinToString(" | ")
}

/**
 * `opinion-presses` (#92): the links of a second opinion pressed in the running app by their accessible names, light and dark, with Replay alone:
 * `Pick a reviewer` opens the picker, a place opens its file, `Continue` gives the result that the strip holds, `Open the review` opens it.
 * Drawn as `opinion-<theme>-<what>`.
 */
internal suspend fun opinionPresses(project: Project, repository: String, remember: (String) -> Unit, open: suspend (String) -> Unit, frame: suspend (String) -> Unit): String {
  devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home"))?.let { return "not run: $it" }
  val sessions = ThreadSessions.getInstance()
  val store = sessions.store
  val said = ArrayList<String>()
  suspend fun <T> ui(act: () -> T): T = withContext(Dispatchers.EDT) { act() }
  suspend fun until(what: String, limitMs: Long = 60_000, done: () -> Boolean) { withTimeoutOrNull(limitMs) { while (!done()) delay(20) } ?: run { said += "TOO LONG: $what" } }
  /** Only in the tab in front: the one behind it can have a link of the same name. */
  fun front() = com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).selectedEditor?.component
  suspend fun press(name: String): String = ui { named(front()?.accessibleContext) { it == name }?.let { it.accessibleAction.doAccessibleAction(0); "pressed" } ?: "NOT FOUND" }
  /** A click of the mouse on the place of the first finding, which is a link inside its words: under the title, at the left of the words. */
  suspend fun clickPlace(): String = ui {
    fun find(at: javax.accessibility.AccessibleContext?, depth: Int = 0): javax.accessibility.AccessibleContext? {
      if (at == null || depth > 60) return null
      if (at.accessibleName.orEmpty().startsWith("High. ") && at.accessibleComponent != null) return at
      for (index in 0 until at.accessibleChildrenCount) find(at.getAccessibleChild(index)?.accessibleContext, depth + 1)?.let { return it }
      return null
    }
    val row = find(front()?.accessibleContext)?.accessibleComponent ?: return@ui "NO ROW"
    val on = row.locationOnScreen
    // Where the words of a finding begin, behind the column of its severity.
    val placeAt = 110
    val x = on.x + com.intellij.util.ui.JBUI.scale(placeAt)
    val y = on.y + row.size.height - com.intellij.util.ui.JBUI.scale(j3.ui.kit.KitSpace.s4)
    val window = javax.swing.SwingUtilities.getWindowAncestor(front())
    // Under the glass pane, which hands on only what the system sends.
    val content = (window as javax.swing.RootPaneContainer).contentPane
    val inContent = java.awt.Point(x, y).also { javax.swing.SwingUtilities.convertPointFromScreen(it, content) }
    val target = javax.swing.SwingUtilities.getDeepestComponentAt(content, inContent.x, inContent.y) ?: return@ui "NO TARGET"
    val at = javax.swing.SwingUtilities.convertPoint(content, inContent, target)
    for ((kind, button) in listOf(java.awt.event.MouseEvent.MOUSE_MOVED to 0, java.awt.event.MouseEvent.MOUSE_PRESSED to 1, java.awt.event.MouseEvent.MOUSE_RELEASED to 1, java.awt.event.MouseEvent.MOUSE_CLICKED to 1)) {
      target.dispatchEvent(java.awt.event.MouseEvent(target, kind, System.currentTimeMillis(), if (kind == java.awt.event.MouseEvent.MOUSE_PRESSED) java.awt.event.InputEvent.BUTTON1_DOWN_MASK else 0, at.x, at.y, if (button == 0) 0 else 1, false, button))
    }
    "clicked"
  }
  fun files() = com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).selectedFiles.map { it.name }
  val laf = LafManager.getInstance()
  val was = ui { laf.currentUIThemeLookAndFeel }
  val file = Path.of(repository).resolve("Cart.kt")
  val picks = project.getService(j3.ui.panel.ReviewerPicks::class.java)
  picks.staysBehind = true
  try {
    for ((theme, name) in listOf(J3_LIGHT to "light", J3_DARK to "dark")) {
      ui { laf.setCurrentLookAndFeel(laf.installedThemes.first { it.id == theme }, false); laf.updateUI() }
      withContext(Dispatchers.IO) { Files.writeString(file, "fun total() = 1\nfun count() = 2\n") }
      val id = store.create(repository, AgentDefinitions.replay.id, null, "Round the cart totals").id.also(remember)
      open(id)
      sessions.get(id).submit(j3.agents.replay.OPINION_PROMPT)
      until("the agent asks") { store.transcript(id).any { it is TranscriptItem.AgentMessage } }
      suspend fun ask() = withContext(Dispatchers.IO) { sessions.opinions.ask(id, OpinionAsk(ChangeScope.UNCOMMITTED, null, null)) { true } }
      ask()
      until("its turn is over") { store.get(id)?.state == ThreadState.IDLE }
      delay(1_000)
      said += "$name pick=${press(j3.review.reviewerWord("opinion.pick"))}"
      delay(1_500)
      frame("opinion-$name-picker")
      said += "row=" + ui {
        java.awt.Window.getWindows().filter { it.isShowing }.firstNotNullOfOrNull { window -> named(window.accessibleContext) { it.startsWith("Replay") && "new session" in it } }?.let { it.accessibleAction.doAccessibleAction(0); "pressed" } ?: "NOT FOUND"
      }
      until("the pick is kept", 10_000) { store.get(id)?.reviewer != null }
      // It went on by itself as often as it may already: the next result waits for the user.
      store.note(id) { it.copy(autoContinueCount = j3.threads.AUTO_CONTINUE_LIMIT) }
      said += "asked=${ask().javaClass.simpleName}"
      val review = store.list().firstOrNull { it.reviewOf?.threadId == id } ?: return (said + "NO REVIEW").joinToString(" | ")
      remember(review.id)
      until("the reviewer works") { store.get(review.id)?.turnStartedAt != null }
      sessions.opinions.report(review.id, listOf(Finding(Severity.HIGH, "The tax line still uses the old rounding", "Cart.kt", 2, "It rounds each line.", sure = true)))
      until("Continue is offered") { store.get(id)?.let { j3.threads.showsContinueStrip(it) } == true }
      delay(1_500)
      frame("opinion-$name-strip")
      said += "held=${store.get(id)?.durableMessages?.map { it.state }} review=${store.get(review.id)?.state}"
      said += "place=${clickPlace()}"
      until("the file is in front", 10_000) { "Cart.kt" in files() }
      delay(1_000)
      frame("opinion-$name-file")
      said += "front=${ui { files() }}"
      open(id)
      delay(1_000)
      said += "continue=${press(j3.talk.waitWord("strip.continue"))}"
      until("the review is settled") { store.get(review.id)?.state == ThreadState.SETTLED && store.get(id)?.state == ThreadState.IDLE }
      delay(1_000)
      frame("opinion-$name-continued")
      said += "given=${store.get(id)?.durableMessages?.map { it.state }} count=${store.get(id)?.autoContinueCount}"
      said += "open=${press(j3.review.reviewerWord("opinion.open"))}"
      until("the review is in front", 10_000) { project.getService(j3.ui.ThreadsController::class.java).visibleId() == review.id }
      delay(1_500)
      frame("opinion-$name-review")
      said += "visible=${project.getService(j3.ui.ThreadsController::class.java).visibleId() == review.id}"
    }
  }
  finally {
    withContext(NonCancellable) {
      picks.staysBehind = false
      ui { if (was != null) { laf.setCurrentLookAndFeel(was, false); laf.updateUI() } }
      withContext(Dispatchers.IO) { Files.deleteIfExists(file) }
    }
  }
  return said.joinToString(" | ")
}
