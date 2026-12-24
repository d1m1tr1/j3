package j3.dev

import com.intellij.ide.ui.LafManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import j3.agents.AgentDefinitions
import j3.sessions.ThreadSessions
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.ui.J3_DARK
import j3.ui.J3_LIGHT
import j3.ui.windows.J3Window
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.nio.file.Path
import javax.accessibility.AccessibleContext

/** The part named by [fits] under [at] that a press works on; null when none is drawn. */
internal fun named(at: AccessibleContext?, depth: Int = 0, fits: (String) -> Boolean): AccessibleContext? {
  if (at == null || depth > 60) return null
  if (at.accessibleAction != null && fits(at.accessibleName.orEmpty())) return at
  for (index in 0 until at.accessibleChildrenCount) named(at.getAccessibleChild(index)?.accessibleContext, depth + 1, fits)?.let { return it }
  return null
}

/**
 * `reviewer-shots` (#93, board `ThreadReviewer`): in the running app, light and dark, with Replay alone. The row Reviewer in Details and the
 * picker that a press on it opens; the press of Review with nobody picked, whose picker is answered too; the review that starts, in
 * which a file is written meanwhile; the line about it and the row while it runs. Drawn as `reviewer-<theme>-<what>`.
 */
internal suspend fun reviewerShots(
  project: Project, repository: String, remember: (String) -> Unit, open: suspend (String) -> Unit, window: suspend (J3Window) -> Unit, changes: suspend () -> j3.ui.right.ChangesTab?, frame: suspend (String) -> Unit,
): String {
  devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home"))?.let { return "not run: $it" }
  val store = ThreadSessions.getInstance().store
  val said = ArrayList<String>()
  suspend fun <T> ui(act: () -> T): T = withContext(Dispatchers.EDT) { act() }
  /** Presses Replay in the picker that is open, by its name: a window behind another app's has no keys. */
  suspend fun pick(): String = ui {
    java.awt.Window.getWindows().filter { it.isShowing }.firstNotNullOfOrNull { window -> named(window.accessibleContext) { it.startsWith("Replay") && "new session" in it } }
      ?.let { row -> row.accessibleName.also { row.accessibleAction.doAccessibleAction(0) } } ?: "NO ROW"
  }
  suspend fun pressRow(): String = ui {
    val details = ToolWindowManager.getInstance(project).getToolWindow(J3Window.DETAILS.id)?.component
    named(details?.accessibleContext) { it.startsWith("Reviewer:") }?.let { row -> row.accessibleName.also { row.accessibleAction.doAccessibleAction(0) } } ?: "no row"
  }
  fun picked(id: String) = store.get(id)?.reviewer?.name
  fun review(id: String): J3Thread? = store.list().firstOrNull { it.reviewOf?.threadId == id }
  val laf = LafManager.getInstance()
  val was = ui { laf.currentUIThemeLookAndFeel }
  val folder = Path.of(repository)
  val picks = project.service<j3.ui.panel.ReviewerPicks>()
  picks.staysBehind = true
  try {
    for ((theme, name) in listOf(J3_LIGHT to "light", J3_DARK to "dark")) {
      ui { laf.setCurrentLookAndFeel(laf.installedThemes.first { it.id == theme }, false); laf.updateUI() }
      withContext(Dispatchers.IO) { Files.writeString(folder.resolve("Cart.kt"), "fun total() = 1\n") }
      val id = store.create(repository, AgentDefinitions.replay.id, null, "Round the cart totals").id.also(remember)
      open(id)
      j3.ui.windows.DetailsDev.folded.value = j3.ui.details.BlockId.entries.map { it.name }.toSet() - j3.ui.details.BlockId.THREAD.name
      window(J3Window.DETAILS)
      delay(3_500)
      val row = pressRow()
      delay(1_200)
      frame("reviewer-$name-details")
      val first = pick()
      delay(1_500)
      said += "$name row='$row' pressed='$first' then picked=${picked(id)} review=${review(id) != null}"
      frame("reviewer-$name-picked")
      // Back to nobody, and the press of Review.
      withContext(Dispatchers.IO) { store.setReviewer(id, null) }
      window(J3Window.CHANGES)
      delay(3_500)
      val tab = changes()
      ui { tab?.pickScope(j3.ui.right.ChangeScope.UNCOMMITTED) }
      delay(2_500)
      val button = ui { tab?.pressReview() }
      delay(1_500)
      frame("reviewer-$name-asks")
      val second = pick()
      val made = withTimeoutOrNull(15_000) { while (review(id) == null) delay(20); review(id) }
      made?.id?.let(remember)
      // Somebody writes while the reviewer works, after j3 looked at the folder.
      if (made != null) withTimeoutOrNull(15_000) { while ((store.transcript(made.id).firstOrNull() as? TranscriptItem.UserMessage)?.checkpoint == null) delay(5) }
      withContext(Dispatchers.IO) { Files.writeString(folder.resolve("Totals.kt"), "fun totals() = 2 // $name\n") }
      if (made != null) withTimeoutOrNull(30_000) { while (store.get(made.id)?.state != ThreadState.IDLE || store.get(made.id)?.lookDue != null) delay(50) }
      delay(1_500)
      frame("reviewer-$name-review")
      val line = made?.let { store.transcript(it.id).filterIsInstance<TranscriptItem.Notice>().lastOrNull { notice -> notice.look != null }?.text }
      said += "button='$button' pressed='$second' picked=${picked(id)} mode=${made?.let { store.get(it.id)?.permissionMode }} answered=${made?.let { m -> store.transcript(m.id).any { it is TranscriptItem.AgentMessage } }} line='$line'"
      withContext(Dispatchers.IO) { for (file in listOf("Cart.kt", "Totals.kt")) Files.deleteIfExists(folder.resolve(file)) }
    }
  }
  finally {
    withContext(NonCancellable) {
      picks.staysBehind = false
      j3.ui.windows.DetailsDev.folded.value = null
      ui { if (was != null) { laf.setCurrentLookAndFeel(was, false); laf.updateUI() } }
      withContext(Dispatchers.IO) { for (file in listOf("Cart.kt", "Totals.kt")) Files.deleteIfExists(folder.resolve(file)) }
    }
  }
  return said.joinToString(" | ")
}
