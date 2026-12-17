package j3.dev

import j3.J3Paths
import j3.agents.AgentDefinitions
import j3.sessions.ThreadSession
import j3.sessions.ThreadSessions
import j3.threads.CodexFormsDev
import j3.threads.TranscriptItem
import j3.threads.nextOwnPart
import j3.threads.runningBackground
import j3.ui.chat.BackgroundDev
import j3.ui.chat.backgroundLine
import j3.ui.chat.backgroundRows
import j3.ui.chat.backgroundRunning
import kotlinx.coroutines.delay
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
    BackgroundDev.open.compareAndSet(id, null)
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
