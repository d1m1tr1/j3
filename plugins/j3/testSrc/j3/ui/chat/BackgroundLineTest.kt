package j3.ui.chat

import j3.agents.ToolStatus
import j3.threads.BackgroundState
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BackgroundLineTest {
  private val start = TranscriptItem.UserMessage("user", "test")
  private val process = TranscriptItem.ToolCall("one", "Terminal", "execute", ToolStatus.RUNNING, command = "npm test", startedAt = 1000)

  @Test
  fun historyKeepsFinishedCallsAndRestoresTheRequestedCommand() {
    val done = process.copy(key = "done", status = ToolStatus.DONE)
    val steps = listOf(done, process, process.copy(key = "other"))
    val activity = ChatBlock.Activity("activity", steps, running = true)
    val live = setOf("one", "other")
    assertEquals(listOf(done), historyActivity(activity, live, null).steps)
    assertEquals(listOf(done, process), historyActivity(activity, live, "one").steps)
    assertEquals(steps, historyActivity(activity, emptySet(), null).steps)
    assertEquals(steps, activity.steps)
    val ask = TranscriptItem.Permission("ask", process.key, "Allow?", emptyList())
    val pending = activity.copy(steps = listOf(process, ask))
    assertEquals(pending, historyActivity(pending, live, null))
    // A command moved to the background ends as a call while its task still runs.
    val moved = process.copy(key = "moved", status = ToolStatus.DONE)
    assertEquals(listOf(done), historyActivity(activity.copy(steps = listOf(done, moved)), setOf("moved"), null).steps)
  }

  @Test
  fun theNewestLongCommandStaysVisibleWhileShortOnesComeAndGo() {
    val next = process.copy(key = "two", command = "go build", startedAt = 5000)
    val both = foregroundProcesses(listOf(start, process, next))
    assertTrue(pinnedProcesses(both, 2999).isEmpty())
    assertEquals("one", pinnedProcesses(both, 3000).single().key)
    assertEquals("one", pinnedProcesses(both, 6999).single().key)
    assertEquals(listOf("two", "one"), pinnedProcesses(both, 7000).map { it.key })
    assertEquals("one", foregroundProcesses(listOf(start, process, next.copy(status = ToolStatus.DONE))).single().key)
  }

  @Test
  fun thePinExcludesOldTurnsRequestsAndBackgroundWork() {
    val request = TranscriptItem.Permission("ask", process.key, "Allow?", emptyList())
    val promoted = TranscriptItem.Background("bg", "id", process.key, "npm test", "", 1000)
    for (last in listOf(start.copy(key = "new"), request, request.copy(resolved = true), promoted)) {
      assertTrue(foregroundProcesses(listOf(start, process, last)).isEmpty())
    }
    for (other in listOf(process.copy(status = ToolStatus.DONE), process.copy(status = ToolStatus.FAILED), process.copy(kind = "read"))) {
      assertTrue(foregroundProcesses(listOf(start, other)).isEmpty())
    }
  }

  @Test
  fun thePinMasksCommandsForBothTheScreenAndSpeech() {
    for (command in listOf("curl -H 'Authorization: Bearer abc123secret' https://example.invalid", "npm test --token abc123secret")) {
      val line = foregroundProcesses(listOf(start, process.copy(command = command))).single().line
      assertFalse("abc123secret" in backgroundSpoken(line))
      assertEquals(process.startedAt, line.since)
    }
  }

  @Test
  fun `a command that Claude Code runs is a foreground process from its announcement to its end`() {
    // The recorded session: each call is pending, gets its input, and is completed. No update says in progress.
    val lines = j3.agents.acp.liveWorkTrial()
    fun text(line: kotlinx.serialization.json.JsonObject, key: String) = (line[key] as? kotlinx.serialization.json.JsonPrimitive)?.content
    assertEquals(setOf("pending", "completed", null), lines.mapTo(HashSet()) { text(it, "status") })
    val id = text(lines.first { text(it, "kind") == "execute" }, "toolCallId")!!
    val reducer = j3.threads.TranscriptReducer(1) { 1_000 }
    var call: TranscriptItem? = null
    val seen = lines.filter { text(it, "toolCallId") == id }.map { line ->
      val command = (line["rawInput"] as? kotlinx.serialization.json.JsonObject)?.let { text(it, "command") }
      call = reducer.apply(
        if (text(line, "sessionUpdate") == "tool_call") j3.agents.AgentEvent.ToolCallStarted(id, text(line, "title")!!, text(line, "kind")!!, emptyList(), command = command)
        else j3.agents.AgentEvent.ToolCallUpdated(id, if (text(line, "status") == "completed") ToolStatus.DONE else null, text(line, "title"), null, null, command = command)
      )
      foregroundProcesses(listOf(start, call!!)).singleOrNull()?.line?.command
    }
    assertEquals("sleep 60; echo done", seen[1])
    assertEquals(listOf(false, false, false, false, false, true), seen.map { it == null }, "$seen")
  }

  @Test
  fun `Running now, the row and Details name one command, with its secrets masked`() {
    val thread = j3.threads.J3Thread("t", "T", "/p", "claude", null, j3.threads.ThreadState.WORKING, "s", 0, 0)
    for ((call, want) in listOf(
      process to "npm test", process.copy(command = null, title = "`Run go vet`") to "go vet", process.copy(command = null, title = "Run go vet") to "go vet",
      process.copy(command = "curl -H 'Authorization: Bearer abc123secret' https://example.invalid\necho done") to null,
    )) {
      val now = j3.ui.threadNow(thread, listOf(start, call)) as j3.ui.ThreadNow.Running
      if (want != null) assertEquals(want, now.command)
      assertFalse("abc123secret" in now.command)
      assertEquals(foregroundProcesses(listOf(start, call)).single().line.command, j3.ui.line2OfNow(now, 0)?.code)
    }
  }

  @Test
  fun `the commands of a background subagent are not the current turn's`() {
    val launch = TranscriptItem.ToolCall("agent", "Check the tags", "think", ToolStatus.DONE, toolName = "Task")
    val behind = TranscriptItem.Background("bg", "a1", "agent", "Check the tags", "", 1000, kind = "subagent")
    val inner = process.copy(key = "inner", parent = "agent")
    val deeper = process.copy(key = "deeper", parent = "step")
    val step = TranscriptItem.ToolCall("step", "Look", "think", ToolStatus.RUNNING, parent = "agent")
    assertEquals(listOf("one"), foregroundProcesses(listOf(start, launch, behind, inner, step, deeper, process)).map { it.key })
    // The thread's row says the same command, and none of the subagent's.
    val thread = j3.threads.J3Thread("t", "T", "/p", "claude", null, j3.threads.ThreadState.WORKING, "s", 0, 0)
    assertEquals(j3.ui.ThreadNow.Running("npm test", 1000), j3.ui.threadNow(thread, listOf(start, launch, behind, process, inner)))
    assertNull(j3.ui.threadNow(thread, listOf(start, launch, behind, inner)))
    // One that runs in the turn itself is.
    assertEquals(listOf("inner"), foregroundProcesses(listOf(start, launch.copy(status = ToolStatus.RUNNING), inner)).map { it.key })
  }

  private fun row(id: String, command: String, startedAt: Long = 5_000) =
    BackgroundRow(id, command, startedAt, BackgroundState.RUNNING, null, null, "/tmp/p/s/tasks/$id.output", "s")

  private val suite = row("bii5195wh", "./gradlew test --tests 'app.*'")
  private val server = row("c7k2m9xqa", "npm run dev", startedAt = 9_000)

  @Test
  fun `no running command gives no line`() {
    assertNull(backgroundLine(emptyList()))
  }

  @Test
  fun `one running command gives the word, the command and the start`() {
    assertEquals(LineWords("Running", "./gradlew test --tests 'app.*'", 5_000), backgroundLine(listOf(suite)))
  }

  @Test
  fun `more than one running command gives the count, with no command and no time`() {
    assertEquals(LineWords("Running 2 commands", null, null), backgroundLine(listOf(suite, server)))
    assertEquals(LineWords("Running 3 commands", null, null), backgroundLine(listOf(suite, server, row("x", "sleep 9"))))
  }

  private fun agent(id: String, description: String, startedAt: Long = 7_000) =
    BackgroundRow(id, description, startedAt, BackgroundState.RUNNING, null, null, "/tmp/p/s/tasks/$id.output", "s", j3.threads.BackgroundKind.SUBAGENT, "t1-tool-$id")

  private val waiter = agent("a2c56e17aeb4150b0", "Wait and say ok")
  private val builder = agent("b1", "Build the parser", startedAt = 8_000)

  @Test
  fun `one running subagent gives the word, the description and the start, with the dashed circle and no code font`() {
    assertEquals(LineWords("Running", "Wait and say ok", 7_000, dashed = true, code = false), backgroundLine(listOf(waiter)))
    // One command is as it was: the terminal, and the command as code.
    assertEquals(LineWords("Running", "./gradlew test --tests 'app.*'", 5_000, dashed = false, code = true), backgroundLine(listOf(suite)))
  }

  @Test
  fun `more than one gives the count of each kind, and the dashed circle when a subagent runs`() {
    assertEquals(LineWords("Running 2 subagents", null, null, dashed = true), backgroundLine(listOf(waiter, builder)))
    assertEquals(LineWords("Running 3 subagents", null, null, dashed = true), backgroundLine(listOf(waiter, builder, agent("c1", "Read the logs"))))
    assertEquals(LineWords("Running 1 command and 1 subagent", null, null, dashed = true), backgroundLine(listOf(suite, waiter)))
    assertEquals(LineWords("Running 2 commands and 1 subagent", null, null, dashed = true), backgroundLine(listOf(suite, waiter, server)))
    assertEquals(LineWords("Running 1 command and 2 subagents", null, null, dashed = true), backgroundLine(listOf(waiter, suite, builder)))
    assertEquals(LineWords("Running 2 commands and 2 subagents", null, null, dashed = true), backgroundLine(listOf(waiter, suite, builder, server)))
    // Commands only: the terminal, as before.
    assertEquals(LineWords("Running 2 commands", null, null, dashed = false), backgroundLine(listOf(suite, server)))
  }

  @Test
  fun `a screen reader says the description of one subagent, and the counts of a mix`() {
    assertEquals("Running, Wait and say ok", backgroundSpoken(backgroundLine(listOf(waiter))!!))
    assertEquals("Running 1 command and 1 subagent", backgroundSpoken(backgroundLine(listOf(suite, waiter))!!))
    assertEquals("Running 2 subagents", backgroundSpoken(backgroundLine(listOf(waiter, builder))!!))
  }

  @Test
  fun `the rows have the kind and the key of the call of each item`() {
    val items = listOf(
      j3.threads.TranscriptItem.Background("bg-t1-tool-1", "b1", "t1-tool-1", "npm test", "/p", startedAt = 1),
      j3.threads.TranscriptItem.Background("bg-t1-tool-a", "a1", "t1-tool-a", "Wait and say ok", "", startedAt = 2, kind = "subagent", callId = "a"),
      j3.threads.TranscriptItem.Background("bg-t1-tool-m", "m1", "t1-tool-m", "watch", "/q", startedAt = 3, kind = "monitor"),
    )
    assertEquals(
      listOf(j3.threads.BackgroundKind.COMMAND to "t1-tool-1", j3.threads.BackgroundKind.SUBAGENT to "t1-tool-a", j3.threads.BackgroundKind.COMMAND to "t1-tool-m"),
      backgroundRows(items).map { it.kind to it.toolKey },
    )
  }

  @Test
  fun `a screen reader says the word and the command, and never the time`() {
    assertEquals("Running, ./gradlew test --tests 'app.*'", backgroundSpoken(backgroundLine(listOf(suite))!!))
    assertEquals("Running 2 commands", backgroundSpoken(backgroundLine(listOf(suite, server))!!))
  }

  @Test
  fun `the two buttons have names, and Stop names one command or more`() {
    assertEquals("Details of the background work", DETAILS_NAME)
    assertEquals("Stop the background command", stopName(1, 0))
    assertEquals("Stop the background commands", stopName(2, 0))
    assertEquals("Stop the background agent", stopName(0, 1))
    assertEquals("Stop the background agents", stopName(0, 2))
    assertEquals("Stop the background work", stopName(1, 1))
    assertEquals("Stop the background work", stopName(2, 3))
  }

  @Test
  fun `the command leaves the line in a row that is narrower than 360`() {
    assertEquals(360, COMMAND_MIN_DP)
    assertFalse(commandShown(359))
    assertTrue(commandShown(360))
    assertFalse(commandShown(0))
    assertTrue(commandShown(720))
  }

  @Test
  fun `its background line says 1 command and 1 subagent, from what the live work follows`() {
    val owner = j3.sessions.Owner(1, "s")
    fun entry(id: String, kind: j3.sessions.LiveKind) = j3.sessions.LiveEntry("bg-$id", id, kind, j3.sessions.LiveProvider.CLAUDE, owner, id, id, 0)
    var live = j3.sessions.apply(j3.sessions.LiveWorkState(), j3.sessions.LiveSignal.Started(entry(server.taskId, j3.sessions.LiveKind.COMMAND)))
    live = j3.sessions.apply(live, j3.sessions.LiveSignal.Started(entry(waiter.taskId, j3.sessions.LiveKind.SUBAGENT)))
    // pytest's row still reads running in the transcript, but the live work does not follow it: it is not counted.
    val running = backgroundRunning(listOf(server, waiter, suite), liveFollowed(live))
    assertEquals(2, running.size)
    assertEquals("Background · 1 command and 1 subagent", backgroundLine(running, "Background", " · ")!!.words)
  }

  @Test
  fun `Running now's line masks a secret in the command, as Details does`() {
    val item = j3.threads.TranscriptItem.Background("bg-t1", "b1", "t1", "curl -H 'Authorization: Bearer ghp_abcdefghijklmnopqrstuvwxyz0123456789' https://x", "", 0)
    val row = backgroundRows(listOf(item)).single()
    assertFalse("ghp_abcdefghijklmnopqrstuvwxyz0123456789" in row.command, row.command)
  }
}
