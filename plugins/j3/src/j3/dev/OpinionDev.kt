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
      sessions.get(id).submit("Round the totals per order, not per line.")
      until("the first turn") { store.get(id)?.let { it.state == ThreadState.IDLE && it.outcome != null } == true }
      fun lines() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().filter { it.opinion != null }
      suspend fun ask() = withContext(Dispatchers.IO) { sessions.opinions.ask(id, OpinionAsk(ChangeScope.UNCOMMITTED, "the rounding", null)) { true } }
      said += "$name none=${ask()}"
      delay(1_500)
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
