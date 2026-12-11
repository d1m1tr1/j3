package j3.dev

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.util.ui.UIUtil
import j3.J3Paths
import j3.agents.AgentDefinitions
import j3.sessions.ThreadSessions
import j3.threads.TranscriptItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Component
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import javax.swing.JButton

private fun picture(component: Component, name: String) {
  val image = BufferedImage(component.width.coerceAtLeast(1), component.height.coerceAtLeast(1), BufferedImage.TYPE_INT_RGB)
  image.createGraphics().also { component.paint(it) }.dispose()
  ImageIO.write(image, "png", J3Paths.home().resolve(name).toFile())
}

/** Runs [draw] in J3 Light and in J3 Dark, and puts the theme back. */
internal suspend fun inBothThemes(draw: suspend (String) -> Unit) {
  val laf = com.intellij.ide.ui.LafManager.getInstance()
  val before = withContext(Dispatchers.EDT) { laf.currentUIThemeLookAndFeel }
  try {
    for ((theme, name) in listOf(j3.ui.J3_LIGHT to "light", j3.ui.J3_DARK to "dark")) {
      withContext(Dispatchers.EDT) { laf.installedThemes.firstOrNull { it.id == theme }?.let { laf.setCurrentLookAndFeel(it, false); laf.updateUI() } }
      delay(3500)
      draw(name)
    }
  }
  finally {
    withContext(NonCancellable + Dispatchers.EDT) { if (before != null) { laf.setCurrentLookAndFeel(before, false); laf.updateUI() } }
  }
}

/** `about-shots`: the dialog About in J3 Light and J3 Dark, not shown, as `dev-frame-about-<light|dark>.png`. */
internal suspend fun aboutShots(project: Project): String {
  val sizes = ArrayList<String>()
  inBothThemes { theme ->
    withContext(Dispatchers.EDT) {
      val dialog = j3.settings.J3AboutDialog(project)
      val form = dialog.contentPane
      form.size = form.preferredSize
      UIUtil.uiTraverser(form).forEach { it.doLayout() }
      picture(form, "dev-frame-about-$theme.png")
      sizes += "${form.width}x${form.height}"
      dialog.close(DialogWrapper.CANCEL_EXIT_CODE)
    }
  }
  return "version=${j3.J3Version.shown} sizes=$sizes"
}

/**
 * `held-turn`: a Replay thread whose turn stays open while a subagent runs. Two messages are sent as Enter sends them,
 * one as the agent was quiet for less than 5 s. The line says how long each waited and whether it was steered. Then the
 * user's Stop asks its question, which is drawn in J3 Light and J3 Dark (`dev-frame-stop-question-<light|dark>.png`)
 * and closed as Esc closes it: the turn goes on. The last Stop is answered with yes.
 */
internal suspend fun heldTurnDev(project: Project, remember: (String) -> Unit, show: suspend (String) -> Unit): String = coroutineScope {
  val sessions = ThreadSessions.getInstance()
  val store = sessions.store
  val thread = store.create(J3Paths.workspace().toString(), AgentDefinitions.replay.id, null, "A subagent holds the turn")
  remember(thread.id)
  show(thread.id)
  val session = sessions.get(thread.id)
  session.start("subagent-held")
  fun users() = store.transcript(thread.id).filterIsInstance<TranscriptItem.UserMessage>()
  withTimeoutOrNull(20_000) { while (session.followedTasks.isEmpty()) delay(20) }
  val waits = ArrayList<Long?>()
  for (text in listOf("look at the tests too", "and at the docs")) {
    val at = System.currentTimeMillis()
    session.submit(text)
    waits += withTimeoutOrNull(15_000) { while (users().none { it.text == text }) delay(20); System.currentTimeMillis() - at }
    if (waits.size == 1) delay(6_000)
  }
  val steered = users().map { it.steer }
  val any = Dispatchers.EDT + ModalityState.any().asContextElement()
  val dialogs = ArrayList<String>()
  var answers = emptyList<Boolean>()
  inBothThemes { theme ->
    var answer: Boolean? = null
    val asking = async { session.stopAsUser { question -> j3.sessions.askToStop(project, question).also { answer = it } } }
    delay(2000)
    withContext(any) {
      val window = java.awt.Window.getWindows().lastOrNull { it.isShowing && (it as? java.awt.Dialog)?.isModal == true } ?: return@withContext
      picture(window, "dev-frame-stop-question-$theme.png")
      val buttons = UIUtil.uiTraverser(window).filter(JButton::class.java).filter { it.isShowing }.map { it.text + (if (it.isDefaultButton) "*" else "") }.toList()
      dialogs += "${window.width}x${window.height} buttons=$buttons focus=${(window.mostRecentFocusOwner as? JButton)?.text}"
      (window as? com.intellij.openapi.ui.DialogWrapperDialog)?.dialogWrapper?.doCancelAction()
    }
    withTimeoutOrNull(5_000) { asking.await() }
    answers = answers + listOfNotNull(answer)
  }
  val after = store.get(thread.id)?.state
  session.stopAsUser { true }
  withTimeoutOrNull(10_000) { while (session.busy) delay(20) }
  "waitedMs=$waits steered=$steered dialogs=$dialogs answers=$answers afterKeepWorking=$after afterStop=${store.get(thread.id)?.state}"
}
