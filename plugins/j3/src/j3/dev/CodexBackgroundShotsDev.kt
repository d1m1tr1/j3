package j3.dev

import com.intellij.ide.ui.LafManager
import com.intellij.notification.Notification
import com.intellij.notification.NotificationsManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import j3.J3Paths
import j3.agents.AgentDefinitions
import j3.sessions.TailRead
import j3.sessions.ThreadSession
import j3.sessions.ThreadSessions
import j3.threads.CodexFormsDev
import j3.threads.TranscriptItem
import j3.threads.nextOwnPart
import j3.threads.runningBackground
import j3.ui.J3_DARK
import j3.ui.J3_LIGHT
import j3.ui.chat.backgroundLine
import j3.ui.chat.backgroundRows
import j3.ui.chat.backgroundRunning
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Enable Codex events for this Replay thread only. The caller keeps the id for dev-clean. */
private suspend fun <T> codexReplay(
  scenario: String, remember: (String) -> Unit, show: suspend (String) -> Unit, check: suspend (String, ThreadSession) -> T,
): T {
  require(devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home")) == null)
  val sessions = ThreadSessions.getInstance()
  val id = sessions.store.create(J3Paths.workspace().toString(), AgentDefinitions.replay.id, null, "Check background work").id
  remember(id)
  CodexFormsDev.replay += id
  try {
    show(id)
    val session = sessions.get(id)
    withTimeout(15_000) { session.start(scenario).join() }
    return check(id, session)
  }
  finally {
    CodexFormsDev.replay -= id
    sessions.close(id)
  }
}

internal suspend fun codexBackgroundDev(remember: (String) -> Unit, show: suspend (String) -> Unit): String =
  codexReplay("codex-background", remember, show) { id, session ->
    val store = ThreadSessions.getInstance().store
    fun items() = store.transcript(id)
    fun notices() = items().filterIsInstance<TranscriptItem.CommandEnded>()
    val line = backgroundLine(backgroundRunning(backgroundRows(items()), session.followedTasks))
    val count = store.get(id)?.backgroundAgents
    check(runningBackground(items()).size == 2 && line?.dashed == true && count == 1)
    withTimeout(10_000) { while (notices().size < 2) delay(20) }
    delay(300)
    val ownTurns = nextOwnPart(items(), 1) - 1
    check(ownTurns == 0 && session.ownEndedBy == null && !session.busy)
    check(notices().map { it.kind } == listOf("command", "subagent") && notices().all { it.state == "finished" && it.exit == null })
    check(runningBackground(items()).isEmpty())
    "line=${line.words} dashed=${line.dashed} count=$count notice=${notices().size} ownTurns=$ownTurns"
  }

internal suspend fun codexBackgroundShots(
  project: Project, remember: (String) -> Unit, show: suspend (String) -> Unit, frame: suspend (String) -> Unit,
): String {
  require(devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home")) == null)
  val laf = LafManager.getInstance()
  val before = withContext(Dispatchers.EDT) { laf.currentUIThemeLookAndFeel }
  val store = ThreadSessions.getInstance().store
  var pictures = 0
  try {
    for ((theme, name) in listOf(J3_LIGHT to "light", J3_DARK to "dark")) {
      withContext(Dispatchers.EDT) {
        laf.setCurrentLookAndFeel(laf.installedThemes.first { it.id == theme }, false)
        laf.updateUI()
        val notices = NotificationsManager.getNotificationsManager()
        for (owner in listOf(project, null)) notices.getNotificationsOfType(Notification::class.java, owner).forEach { it.hideBalloon() }
      }
      delay(2_500)
      suspend fun shot(page: String) {
        delay(1_000)
        frame("codex-bg-$page-$name")
        pictures++
      }
      for (child in listOf(true, false)) {
        val scenario = if (child) "codex-background-answer" else "codex-background-output"
        codexReplay(scenario, remember, show) { id, session ->
          fun items() = store.transcript(id)
          val running = runningBackground(items()).single()
          if (child) shot("line")
          // Running now's Details: the Background group of the Details window (#79 Ruling 7).
          withContext(Dispatchers.EDT) { j3.ui.windows.DetailsReveal.getInstance(project).request(id) }
          shot(if (child) "child" else "command")
          check(runningBackground(items()).size == 1)
          withTimeout(15_000) { while (runningBackground(items()).isNotEmpty()) delay(50) }
          val ended = items().filterIsInstance<TranscriptItem.Background>().single()
          check(ended.state == "finished" && (if (child) ended.answer == "done" else ended.exit == 0))
          shot(if (child) "answer" else "output")
          fun hasOutput(): Boolean {
            val watch = session.codexTails.watch(running.key)
            try {
              return (watch.value as? TailRead.Text)?.text?.trim() == "done"
            }
            finally {
              session.codexTails.release(running.key)
            }
          }
          if (!child) check(hasOutput())
          if (child) shot("notice")
          else withTimeout(3_000) { while (hasOutput()) delay(100) }
        }
      }
    }
  }
  finally {
    withContext(NonCancellable + Dispatchers.EDT) {
      if (before != null) {
        laf.setCurrentLookAndFeel(before, false)
        laf.updateUI()
      }
    }
  }
  return "pictures=$pictures outputCleared=true"
}
