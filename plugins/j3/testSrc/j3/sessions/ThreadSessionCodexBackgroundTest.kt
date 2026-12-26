package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.CodexTool
import j3.agents.CodexToolResult
import j3.agents.CodexUpdate
import j3.agents.ToolStatus
import j3.agents.agentTest
import j3.threads.BackgroundKind
import j3.threads.BackgroundStart
import j3.threads.BackgroundState
import j3.threads.CodexEnd
import j3.threads.CodexFormsDev
import j3.threads.CodexStart
import j3.threads.codexAnswer
import j3.threads.codexItem
import j3.threads.codexChild
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class ThreadSessionCodexBackgroundTest {
  private fun child(id: String) = CodexStart("launch", BackgroundStart(id, "", BackgroundKind.SUBAGENT, "model"), "Worker $id")
  private val command = CodexStart("same", BackgroundStart("same", ""), "sleep 30; echo done")

  private class Fake(val agent: ScriptedAgent) : AgentConnection by agent {
    val updates = Channel<CodexUpdate>(Channel.UNLIMITED)
    var hold: CompletableDeferred<Unit>? = null
    private val delivered = CompletableDeferred<Unit>()
    override val codexUpdates = flow {
      for (update in updates) {
        hold?.await()
        emit(update)
        delivered.complete(Unit)
      }
    }
    override suspend fun awaitCodexUpdates() {
      if (hold != null) delivered.await()
    }
    var runCommand: String? = null
    var live = emptyList<AgentEvent>()
    var missing = emptyList<CodexTool>()
    var nextStarts: List<CodexStart>? = null
    var enabled = false
    var installed = 0
    var afterInstall: () -> Unit = {}
    var beforeResult: suspend () -> Unit = {}
    override fun enableCodexBackground() { enabled = true }
    var holdWake: () -> Unit = {}
    override fun codexStartsInstalled() {
      installed++
      holdWake()
      afterInstall()
    }
    fun update(value: CodexUpdate) { check(updates.trySend(value).isSuccess) }
  }

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val fake: Fake) {
    fun items() = store.transcript(id)
    fun rows() = items().filterIsInstance<TranscriptItem.Background>()
    fun notices() = items().filterIsInstance<TranscriptItem.CommandEnded>()
    fun call() = items().filterIsInstance<TranscriptItem.ToolCall>().single { it.kind == "execute" }
    suspend fun await(test: () -> Boolean) = withTimeout(5_000) { while (!test()) delay(5) }
    fun end(vararg ends: CodexEnd) = fake.update(CodexUpdate(ends.toList()))
    fun commandEnd(state: BackgroundState, code: Int, output: String? = null) {
      fake.update(CodexUpdate(listOf(CodexEnd("same", state, kind = BackgroundKind.COMMAND)), "same", code, output))
    }
  }

  private fun trial(
    starts: List<CodexStart>, agentId: String = "codex", reason: String = "end_turn", run: suspend Fixture.() -> Unit,
  ) = withTempHome { root ->
    agentTest { scope ->
      lateinit var fake: Fake
      fake = Fake(ScriptedAgent(beforeLast = { fake.beforeResult() }) {
        buildList {
          if (starts.any { it.task.kind == BackgroundKind.SUBAGENT }) {
            add(AgentEvent.ToolCallStarted("launch", "spawnAgent", "other"))
            add(AgentEvent.ToolCallUpdated("launch", ToolStatus.DONE, null, null, null))
          }
          if (starts.any { it.task.kind == BackgroundKind.COMMAND } || reason == "cancelled") {
            add(AgentEvent.ToolCallStarted("same", "Terminal", "execute", command = fake.runCommand ?: command.words))
            add(AgentEvent.ToolCallUpdated("same", ToolStatus.RUNNING, null, null, null))
          }
          addAll(fake.live)
          add(AgentEvent.TurnEnded(reason, fake.nextStarts ?: starts, fake.missing))
        }
      })
      val agent = AgentDefinition(agentId, "Fake") {
        if (!fake.agent.closed) fake else ScriptedAgent { listOf(AgentEvent.TurnEnded("end_turn")) }
      }
      val store = ThreadStore()
      val id = store.create(root.toString(), agentId, null, "New thread").id
      // These tests look at the end itself. The turn that it starts is [CodexWakeTest]'s: here it waits for Continue.
      fake.holdWake = { store.update(id) { it.copy(autoContinueCount = j3.threads.AUTO_CONTINUE_LIMIT) } }
      val reads = AtomicInteger()
      val session = ThreadSession(id, store, agent, scope, claudeConfig = { reads.incrementAndGet(); root.resolve("none") })
      try {
        session.swept.join()
        Fixture(store, id, session, fake).run()
        if (agentId == "codex") {
          assertTrue(fake.enabled)
          assertNull(session.followerJob())
          assertEquals(0, reads.get())
        }
      }
      finally {
        session.close()
      }
    }
  }

  @Test
  fun replayKeepsASilentBuildAndChildAfterTheNotesCallEnds() = trial(listOf(command, child("worker")), agentId = "replay") {
    CodexFormsDev.replay += id
    try {
      fake.live = listOf(
        AgentEvent.ToolCallStarted("notes", "mcp.j3.update_notes", "execute"),
        AgentEvent.ToolCallUpdated("notes", ToolStatus.RUNNING, null, null, null),
      )
      fake.missing = listOf(CodexTool("notes"))
      session.send("test")
      val live = session.liveWork.value
      val later = live.live.maxOf { it.startedAt } + 62 * 60_000L
      val details = j3.ui.details.liveGroups(live, turnRuns = false, queued = false, agentAlive = true, openedOnto = true, now = later)
      val shown = details.background.orEmpty()
      assertEquals(setOf("command:same", "child:worker"), shown.map { it.entry.taskId }.toSet())
      assertTrue(shown.all { !it.ended && it.end.single().text == "1h 02m" })
      assertTrue(shown.single { it.kind == LiveKind.COMMAND }.stop != null)
      assertEquals(live.counts, store.get(id)!!.live)
      val notes = items().filterIsInstance<TranscriptItem.ToolCall>().single { it.title == "mcp.j3.update_notes" }
      assertTrue(notes.interrupted)
      commandEnd(BackgroundState.FINISHED, 0, "build complete")
      await { session.followedTasks == setOf("child:worker") }
      assertEquals(0, rows().single { it.taskId == "command:same" }.exit)
    }
    finally {
      CodexFormsDev.replay -= id
    }
  }

  @Test
  fun aDelayedResultRefinesOnlyTheOriginalToolOnce() = trial(emptyList()) {
    val first = CodexTool("notes")
    val second = CodexTool("notes")
    fake.live = listOf(
      AgentEvent.ToolCallStarted("notes", "mcp.j3.update_notes", "execute"),
      AgentEvent.ToolCallUpdated("notes", ToolStatus.RUNNING, null, null, null),
    )
    fake.missing = listOf(first)
    session.send("first")
    assertTrue(call().interrupted)
    assertTrue(session.liveWork.value.live.isEmpty())
    fake.missing = listOf(second)
    session.send("second")
    fun calls() = items().filterIsInstance<TranscriptItem.ToolCall>()
    fake.update(CodexUpdate(emptyList(), toolResult = CodexToolResult(first, ToolStatus.DONE)))
    fake.update(CodexUpdate(emptyList(), toolResult = CodexToolResult(first, ToolStatus.FAILED)))
    fake.update(CodexUpdate(emptyList(), toolResult = CodexToolResult(CodexTool("notes"), ToolStatus.DONE)))
    fake.update(CodexUpdate(emptyList(), toolResult = CodexToolResult(second, ToolStatus.FAILED)))
    await { calls().size == 2 && calls().none { it.interrupted } }
    assertEquals(listOf(ToolStatus.DONE, ToolStatus.FAILED), calls().map { it.status })
    assertTrue(rows().isEmpty() && notices().isEmpty())
    assertTrue(session.followedTasks.isEmpty())
    assertTrue(store.get(id)!!.live == session.liveWork.value.counts)
  }

  @Test
  fun countsAfterCommandCompletionUpdateTheSavedRun() = trial(listOf(command)) {
    fake.runCommand = "./tests.cmd --module intellij.j3.tests"
    session.send("go")
    commandEnd(BackgroundState.FAILED, 1, "j3.Example#broken :: [FAILED]")
    await { session.followedTasks.isEmpty() }
    fake.update(CodexUpdate(emptyList(), "same", output = "Results: 4 tests, 3 passed, 1 failed, 0 skipped"))
    await { call().runEvidence?.counts?.get("total") == 4 }
    store.flush(id)
    val saved = ThreadStore().transcript(id).filterIsInstance<TranscriptItem.ToolCall>().single()
    assertEquals(listOf("j3.Example#broken"), saved.runEvidence?.failures)
    assertEquals(1, saved.runEvidence?.counts?.get("failed"))
    assertEquals(1, notices().size)
  }

  @Test
  fun lateBackgroundResultsSurviveRestartWithoutSavingTheRawOutput() = trial(listOf(command)) {
    fake.runCommand = "./tests.cmd --module intellij.j3.tests"
    session.send("go")
    commandEnd(BackgroundState.FAILED, 1, "private text\nResults: 4 tests, 3 passed, 1 failed, 0 skipped")
    await { session.followedTasks.isEmpty() }
    val saved = ThreadStore().transcript(id).filterIsInstance<TranscriptItem.ToolCall>().single()
    assertEquals(1, saved.runEvidence?.counts?.get("failed"))
    assertNull(saved.output)
    assertFalse(saved.toString().contains("private text"))
  }

  @Test
  fun childrenCanStartAndFinishBeforeTheReply() = trial(emptyList()) {
    fake.live = listOf(
      AgentEvent.ToolCallStarted("launch", "Start subagent Worker", "other").also {
        it.liveChildren = j3.threads.LiveChildren(listOf(child("one"), child("two")), emptyList())
      },
      AgentEvent.ToolCallUpdated("launch", ToolStatus.DONE, null, null, null),
      AgentEvent.ToolCallStarted("end", "Complete subagent Worker", "other").also {
        it.liveChildren = j3.threads.LiveChildren(emptyList(), listOf(CodexEnd("one", BackgroundState.FINISHED, "answer")))
      },
    )
    fake.beforeResult = {
      assertEquals(listOf("Worker two"), store.get(id)?.subagents?.map { it.task })
      assertEquals("answer", rows().first().answer)
      assertEquals(0, fake.installed)
    }
    session.send("go")
    assertTrue(store.get(id)!!.subagents.isEmpty())
    assertEquals(listOf("finished", "gone"), rows().map { it.state })
    assertEquals(2, notices().size)
  }

  @Test
  fun aLiveChildSurvivesTheReplyWithoutADuplicate() = trial(listOf(child("one"))) {
    fake.live = listOf(AgentEvent.ToolCallUpdated("launch", ToolStatus.DONE, null, null, null).also {
      it.liveChildren = j3.threads.LiveChildren(listOf(child("one")), emptyList())
    })
    fake.beforeResult = { assertEquals("Worker one", store.get(id)?.subagents?.single()?.task) }
    session.send("go")
    assertEquals(rows().single().key, store.get(id)?.subagents?.single()?.key)
    assertEquals(1, fake.installed)
    end(CodexEnd("one", BackgroundState.FINISHED))
    await { store.get(id)!!.subagents.isEmpty() }
  }

  @Test
  fun `two children of one call have separate answers and notices and repeated starts are ignored`() =
    trial(listOf(child("one"), child("two"), child("one"))) {
      session.send("go")
      assertEquals(setOf("child:one", "child:two"), session.followedTasks)
      assertEquals(2, rows().size)
      assertEquals(2, rows().map { it.key }.distinct().size)
      assertTrue(rows().all { it.codex && it.toolKey == "t1-tool-launch" && it.state == "running" && it.model == "model" })
      assertEquals("Worker one", rows().first().command)
      assertEquals(2, store.get(id)?.backgroundAgents)
      assertEquals(1, fake.installed)
      end(CodexEnd("one", BackgroundState.FINISHED, "first answer"))
      end(CodexEnd("one", BackgroundState.FAILED), CodexEnd("not-started", BackgroundState.FINISHED))
      end(CodexEnd("two", BackgroundState.FAILED))
      await { session.followedTasks.isEmpty() }
      assertEquals(listOf("finished", "failed"), rows().map { it.state })
      assertEquals(listOf("first answer", null), rows().map { it.answer })
      assertEquals(2, notices().map { it.key }.distinct().size)
      assertEquals(rows(), ThreadStore().transcript(id).filterIsInstance<TranscriptItem.Background>())
    }

  @Test
  fun `the connection releases a buffered child end only after the task is visible`() = trial(listOf(child("one"))) {
    fake.afterInstall = {
      assertEquals("running", rows().single().state)
      end(CodexEnd("one", BackgroundState.STOPPED))
    }
    session.send("go")
    await { rows().single().state == "stopped" }
    assertEquals(1, notices().size)
  }

  @Test
  fun `the same events never start a Codex task for Claude`() = trial(listOf(child("one")), agentId = "claude") {
    session.send("go")
    assertFalse(fake.enabled)
    assertTrue(rows().isEmpty())
    assertTrue(session.followedTasks.isEmpty())
  }

  @Test
  fun `an idle process exit ends its remaining work once without inventing an answer`() = trial(listOf(child("one"), command)) {
    session.send("go")
    assertEquals(2, rows().size)
    fake.agent.exit.complete(1)
    await { session.followedTasks.isEmpty() }
    session.close()
    assertEquals(listOf("gone", "gone"), rows().map { it.state })
    assertTrue(rows().all { it.answer == null })
    assertEquals(2, notices().size)
    assertTrue(call().interrupted)
  }

  @Test
  fun `a child and command can share an id and late command output stays off disk`() = trial(listOf(child("same"), command)) {
    session.send("go")
    assertEquals(setOf("command:same", "child:same"), session.followedTasks)
    assertEquals(ToolStatus.RUNNING, call().status)
    assertFalse(call().interrupted)
    val item = rows().single { it.taskId == "command:same" }
    commandEnd(BackgroundState.FINISHED, 0, "PRIVATE-LATE-OUTPUT")
    await { session.followedTasks == setOf("child:same") }
    val tail = session.codexTails.watch(item.key)
    try {
      assertEquals(tail.value, session.codexTails.available.value[notices().single().key.removePrefix("bg-end-")])
      assertEquals(TailRead.Text("PRIVATE-LATE-OUTPUT"), tail.value)
      assertEquals(0, rows().single { it.key == item.key }.exit)
      assertEquals(0, notices().single().exit)
      assertEquals(ToolStatus.DONE, call().status)
      assertFalse(call().interrupted)
      assertFalse(Files.readString(store.notesFile(id).resolveSibling("transcript.jsonl")).contains("PRIVATE-LATE-OUTPUT"))
    }
    finally {
      session.codexTails.release(item.key)
    }
    session.close()
    assertEquals("gone", rows().single { it.taskId == "child:same" }.state)
    assertEquals("finished", rows().single { it.key == item.key }.state)
  }

  @Test
  fun `a failed command keeps its exit code and never becomes interrupted`() = trial(listOf(command)) {
    session.send("go")
    commandEnd(BackgroundState.FAILED, 3)
    await { rows().single().state == "failed" }
    assertEquals(3, rows().single().exit)
    assertEquals(ToolStatus.FAILED, call().status)
    assertFalse(call().interrupted)
  }

  @Test
  fun `a cancelled command gets the usual interrupted row and no background task`() = trial(emptyList(), reason = "cancelled") {
    session.send("go")
    assertTrue(rows().isEmpty())
    assertTrue(call().interrupted)
    assertEquals(0, fake.installed)
  }

  @Test
  fun `only the Replay thread named by the dev command takes Codex events`() = trial(listOf(child("one")), agentId = "replay") {
    CodexFormsDev.replay += id
    try {
      assertFalse(j3.threads.codexForms("replay", "another"))
      assertFalse(j3.threads.codexForms("claude", id))
      session.send("go")
      assertTrue(fake.enabled)
      assertEquals("child:one", rows().single().taskId)
    }
    finally {
      CodexFormsDev.replay -= id
    }
  }

  @Test
  fun `task words are masked and the child answer keeps Markdown and its length limit`() =
    trial(listOf(child("one").copy(words = "Worker API_TOKEN=PRIVATE"), command.copy(words = "curl -H Authorization: PRIVATE"))) {
      session.send("go")
      assertTrue(rows().none { "PRIVATE" in it.command })
      val markdown = "**answer**\n\n- item\n" + "a".repeat(100_000)
      end(CodexEnd("one", BackgroundState.FINISHED, markdown))
      await { "child:one" !in session.followedTasks }
      assertEquals(markdown.take(100_000), rows().first().answer)
      session.close()
      assertTrue(notices().none { "PRIVATE" in it.command })
    }

  @Test
  fun `a command end in the pipe at process exit counts before the sweep`() = trial(listOf(command)) {
    session.send("go")
    fake.agent.exit.complete(0)
    commandEnd(BackgroundState.FINISHED, 0)
    await { session.followedTasks.isEmpty() }
    assertEquals("finished", rows().single().state)
    assertEquals(1, notices().size)
  }

  @Test
  fun `exit before the prompt result leaves no child running even after the exit wait`() = trial(listOf(child("one"))) {
    fake.beforeResult = {
      fake.agent.exit.complete(1)
      delay(1_300)
    }
    session.send("go")
    assertEquals(1, rows().size)
    await { session.followedTasks.isEmpty() }
    assertEquals("gone", rows().single().state)
    assertEquals(1, notices().size)
  }

  @Test
  fun `a command already finished before prompt cleanup is never overwritten as interrupted`() = trial(listOf(command)) {
    fake.afterInstall = {
      commandEnd(BackgroundState.FINISHED, 0)
      kotlinx.coroutines.runBlocking { await { call().status == ToolStatus.DONE } }
    }
    session.send("go")
    assertEquals(ToolStatus.DONE, call().status)
    assertFalse(call().interrupted)
    assertEquals(0, call().exitCode)
    assertEquals("finished", rows().single().state)
    assertEquals(1, notices().size)
  }

  @Test
  fun `output and exit code after completion update the same command without a second notice`() = trial(listOf(command)) {
    session.send("go")
    assertEquals(1, rows().size)
    val key = rows().single().key
    val tail = session.codexTails.watch(key)
    try {
      fake.update(CodexUpdate(listOf(CodexEnd("same", BackgroundState.FINISHED, kind = BackgroundKind.COMMAND)), "same"))
      await { session.followedTasks.isEmpty() }
      assertNull(notices().single().exit)
      val ended = rows().single().endedAt
      fake.update(CodexUpdate(emptyList(), "same", 0, "PRIVATE-EXTRA"))
      await { tail.value == TailRead.Text("PRIVATE-EXTRA") && notices().single().exit == 0 }
      assertEquals(0, rows().single().exit)
      assertEquals(ended, rows().single().endedAt)
      assertEquals(0, call().exitCode)
      assertEquals(ToolStatus.DONE, call().status)
      assertFalse(Files.readString(store.notesFile(id).resolveSibling("transcript.jsonl")).contains("PRIVATE-EXTRA"))
    }
    finally {
      session.codexTails.release(key)
    }
  }

  @Test
  fun `a command keeps its exit code when completion arrives in a later update`() = trial(listOf(command)) {
    session.send("go")
    val key = rows().single().key
    val tail = session.codexTails.watch(key)
    try {
      fake.update(CodexUpdate(emptyList(), "same", 7, "first packet"))
      // Make sure the first update was read before sending the second one.
      await { tail.value == TailRead.Text("first packet") }
      assertEquals("running", rows().single().state)
      assertTrue(notices().isEmpty())
      fake.update(CodexUpdate(listOf(CodexEnd("same", BackgroundState.FAILED, kind = BackgroundKind.COMMAND)), "same"))
      await { session.followedTasks.isEmpty() }
      assertEquals(7, rows().single().exit)
      assertEquals(7, notices().single().exit)
      assertEquals(7, call().exitCode)
      assertEquals(ToolStatus.FAILED, call().status)
    }
    finally {
      session.codexTails.release(key)
    }
  }

  @Test
  fun `a tool secret cut short by the name or answer limit is still hidden`() {
    val secret = "abcdefgh12345678abcdefgh"
    val secrets = listOf(secret)
    val fragment = secret.take(8)
    val child = child("one").copy(words = "x".repeat(72) + fragment).codexItem("tool", null, 0, secrets)
    assertEquals("x".repeat(72) + "[secret]", child.command)
    val answer = "**hello**\n".padEnd(99_992, 'a')
    assertEquals(answer + "[secret]", codexAnswer(answer + fragment, secrets))
    assertEquals("**hello**\n[secret] ok", codexAnswer("**hello**\n$secret ok", secrets))
    assertEquals("hello", codexAnswer("hello", secrets))
  }

  @Test
  fun `a child end already in the pipe waits for a slow prompt to install the child`() = trial(listOf(child("one"))) {
    val ready = CompletableDeferred<Unit>()
    fake.hold = ready
    fake.beforeResult = {
      end(CodexEnd("one", BackgroundState.FINISHED, "known answer"))
      fake.agent.exit.complete(0)
      delay(1_300)
    }
    fake.afterInstall = { ready.complete(Unit) }
    session.send("go")
    await { session.followedTasks.isEmpty() }
    assertEquals("finished", rows().single().state)
    assertEquals("known answer", rows().single().answer)
    assertEquals(1, notices().size)
  }

  @Test
  fun `reconnecting right after exit lets a queued command end reach its own row`() = trial(listOf(command)) {
    session.send("go")
    val ready = CompletableDeferred<Unit>()
    fake.hold = ready
    commandEnd(BackgroundState.FAILED, 4)
    fake.agent.exit.complete(0)
    coroutineScope {
      launch { delay(300); ready.complete(Unit) }
      session.send("next")
    }
    assertTrue(fake.agent.closed)
    assertEquals("failed", rows().single().state)
    assertEquals(4, notices().single().exit)
    assertEquals(4, call().exitCode)
  }

  @Test
  fun `an old command end and late exit code cannot update a new command of the same name`() = trial(listOf(command)) {
    session.send("first")
    fake.nextStarts = listOf(command.copy(generation = 1L))
    session.send("second")
    assertEquals(setOf("command:same", "command-1:same"), session.followedTasks)
    val ended = CodexEnd("same", BackgroundState.FINISHED, kind = BackgroundKind.COMMAND)
    fake.update(CodexUpdate(listOf(ended), "same"))
    fake.update(CodexUpdate(emptyList(), "same", exitCode = 0))
    await { rows().first().exit == 0 }
    assertEquals("running", rows().last().state)
    assertNull(rows().last().exit)
    assertEquals(setOf("command-1:same"), session.followedTasks)
    fake.update(CodexUpdate(listOf(ended.copy(state = BackgroundState.FAILED)), "same", exitCode = 3, generation = 1L))
    await { session.followedTasks.isEmpty() }
    assertEquals(listOf(0, 3), rows().map { it.exit })
    assertEquals(listOf(0, 3), notices().map { it.exit })
    assertEquals(listOf(0, 3), items().filterIsInstance<TranscriptItem.ToolCall>().map { it.exitCode })
  }

  @Test
  fun `a Codex command's start and end go through LiveWork and keep the thread Working until it ends`() = trial(listOf(command)) {
    session.send("go")
    val entry = session.liveWork.value.live.single()
    assertEquals(j3.sessions.LiveProvider.CODEX, entry.provider)
    assertEquals(j3.ui.ThreadStatus.WORKING, j3.ui.threadStatus(store.get(id)!!))
    commandEnd(BackgroundState.FINISHED, 0)
    await { session.liveWork.value.live.isEmpty() && rows().single().state == "finished" }
    assertEquals(j3.sessions.EndedBy.CODEX, session.liveWork.value.entries.single().endedBy)
    assertEquals(0, session.liveWork.value.entries.single().exit)
    await { j3.ui.threadStatus(store.get(id)!!) != j3.ui.ThreadStatus.WORKING }
  }

  @Test
  fun `a Codex exit ends its commands GONE`() = trial(listOf(child("one"), command)) {
    session.send("go")
    fake.agent.exit.complete(1)
    await { session.liveWork.value.live.isEmpty() }
    assertEquals(listOf(j3.sessions.LiveState.GONE, j3.sessions.LiveState.GONE), session.liveWork.value.entries.map { it.state })
    await { rows().all { it.state == "gone" } }
  }

  @Test
  fun `a late exit code of an ended Codex command fills its exit only`() = trial(listOf(command)) {
    session.send("go")
    fake.update(CodexUpdate(listOf(CodexEnd("same", BackgroundState.FAILED, kind = BackgroundKind.COMMAND)), "same"))
    await { rows().single().state == "failed" }
    val ended = session.liveWork.value.entries.single()
    assertNull(ended.exit)
    fake.update(CodexUpdate(emptyList(), "same", 9, null))
    await { rows().single().exit == 9 && notices().single().exit == 9 && session.liveWork.value.entries.single().exit == 9 }
    assertEquals(ended.copy(exit = 9), session.liveWork.value.entries.single())
    assertEquals("failed", rows().single().state)
  }

  @Test
  fun `Stop on a Codex command asks the agent and sends no signal`() = trial(listOf(command)) {
    session.send("go")
    session.liveStop.termMs = 100
    session.liveStop.killMs = 50
    session.liveStop.lookMs = 20
    val key = session.liveWork.value.live.single().key
    assertTrue(session.stopLive(listOf(key)))
    await { items().filterIsInstance<TranscriptItem.UserMessage>().any { it.text.startsWith("Stop the background command same:") } }
    // No identity: nothing is signalled, and after the steps the command reads Running with the agent's failure.
    await { session.liveWork.value.live.single().stop?.failure == j3.sessions.StopFailure.AGENT_DID_NOT_END }
    assertEquals(j3.sessions.LiveState.RUNNING, session.liveWork.value.live.single().state)
    assertNull(session.liveWork.value.live.single().identity)
  }

  @Test
  fun `Codex children keep their child rows after the reply`() = trial(listOf(child("one"))) {
    session.send("go")
    val thread = store.get(id)!!
    assertEquals(1, thread.live.subagents)
    assertEquals(listOf("Worker one"), thread.subagents.filter { it.codexChild }.map { it.task })
    assertEquals(j3.ui.ThreadStatus.WORKING, j3.ui.threadStatus(thread))
    end(CodexEnd("one", BackgroundState.FINISHED, "done"))
    await { store.get(id)!!.subagents.none { it.codexChild } && store.get(id)!!.live.subagents == 0 }
  }
}
