package j3.threads

import j3.agents.ToolStatus
import j3.agents.acp.ChildActivity
import j3.agents.acp.ChildSeen
import j3.agents.acp.ChildState
import j3.agents.acp.CollabCall
import j3.agents.acp.codexCall
import j3.agents.acp.codexTrial
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CodexBackgroundTest {
  private val work = CodexBackground()

  private fun activity(id: String, child: String, start: Boolean) = SeenCall(
    id, activity = ChildActivity(child, "Worker", if (start) "start" else "complete", if (start) null else ChildState.COMPLETED),
  )

  private fun spawn(vararg ids: String) = SeenCall(
    "spawn", collab = CollabCall(true, ids.map { ChildSeen(it, ChildState.RUNNING, null) }, "check", "model"),
  )

  private fun state(id: String, value: ChildState, message: String? = null) = SeenCall(
    "wait", collab = CollabCall(false, listOf(ChildSeen(id, value, message)), null, null),
  )

  @Test
  fun aFreshCallOwnsItsMcpMarkerAndKeepsTheUpdateGuardOfALostCommand() {
    val command = SeenCall("a", "mcp.j3.update_notes", "execute", ToolStatus.RUNNING, fresh = true)
    val notes = command.copy(mcp = true)
    work.note(notes, true)
    work.note(SeenCall("a", status = ToolStatus.RUNNING), true)
    assertTrue(work.finish("end_turn").isEmpty())
    assertTrue(work.nothingRuns)
    work.note(command, true)
    assertEquals("a", work.finish("end_turn").single().callId)
    val reused = work.note(notes, true)
    assertEquals(BackgroundState.GONE, reused.ends.single().state)
    assertTrue(work.finish("end_turn").isEmpty())
    assertFalse(work.nothingRuns)
  }

  @Test
  fun aLateMcpFrameCannotFinishACommandThatReusedTheId() {
    work.note(SeenCall("a", "Notes", "execute", ToolStatus.RUNNING, fresh = true, mcp = true), true)
    work.finish("end_turn")
    work.note(SeenCall("a", "Build", "execute", ToolStatus.RUNNING, fresh = true), true)
    work.finish("end_turn")
    assertTrue(work.note(SeenCall("a", status = ToolStatus.FAILED, mcp = true), false).ends.isEmpty())
    assertFalse(work.nothingRuns)
    assertEquals(BackgroundState.FINISHED, work.note(SeenCall("a", status = ToolStatus.DONE), false).ends.single().state)
  }

  @Test
  fun onlyTheFirstStartAndMatchingCompletionChangeTheLiveChild() {
    val launch = work.note(activity("first", "a", true), true)
    assertEquals("Worker", launch.live?.starts?.single()?.words)
    assertEquals(null, work.note(activity("second", "a", true), true).live)
    assertEquals(null, work.note(SeenCall("first", status = ToolStatus.DONE), true).live)
    val done = work.note(state("a", ChildState.COMPLETED, "the answer"), true)
    assertEquals(CodexEnd("a", BackgroundState.FINISHED, "the answer"), done.live?.ends?.single())
    assertEquals(null, work.note(activity("third", "a", false), true).live)
    assertTrue(work.finish("end_turn").isEmpty())
  }

  @Test
  fun theTrialEndsBothTasksWithoutAnotherTurn() {
    var prompt = true
    val ends = mutableListOf<CodexEnd>()
    for (line in codexTrial()) {
      fun word(key: String) = line[key]?.jsonPrimitive?.content
      if (word("stopReason") != null) {
        assertEquals(listOf(
          CodexStart("activity-1", BackgroundStart("child-1", "", BackgroundKind.SUBAGENT), "Worker"),
          CodexStart("command-1", BackgroundStart("command-1", ""), "sleep 30; echo done"),
        ), work.finish("end_turn"))
        prompt = false
        continue
      }
      val status = when (word("status")) {
        "completed" -> ToolStatus.DONE
        "in_progress" -> ToolStatus.RUNNING
        else -> null
      }
      val call = codexCall(checkNotNull(word("toolCallId")), word("title"), word("kind"), status, line["rawInput"])
      val route = work.note(call, prompt)
      assertEquals(!prompt, route.consume)
      ends += route.ends
    }
    assertEquals(listOf(
      CodexEnd("command-1", BackgroundState.FINISHED, kind = BackgroundKind.COMMAND),
      CodexEnd("child-1", BackgroundState.FINISHED),
    ), ends)
  }

  @Test
  fun endInsideTheTurnAndRepeatedStarts() {
    work.note(state("a", ChildState.COMPLETED), true)
    work.note(spawn("a", "b"), true)
    work.note(activity("name", "a", true), true)
    work.note(activity("done", "b", false), true)
    work.note(spawn("a", "b"), true)
    assertEquals(listOf(CodexStart("spawn", BackgroundStart("a", "", BackgroundKind.SUBAGENT, "model"), "Worker")), work.finish("cancelled"))
    work.note(spawn("a"), true)
    assertTrue(work.finish("end_turn").isEmpty())
    assertFalse(work.note(activity("other", "new", false), false).consume)
    assertEquals(listOf(CodexEnd("a", BackgroundState.FINISHED)), work.note(activity("end", "a", false), true).ends)
    assertTrue(work.note(activity("end", "a", false), false).ends.isEmpty())
    assertTrue(work.note(SeenCall("end", status = ToolStatus.DONE), true).consume)
  }

  @Test
  fun onlyARealAnswerAndOneTerminalState() {
    val expected = mapOf(
      ChildState.COMPLETED to BackgroundState.FINISHED, ChildState.INTERRUPTED to BackgroundState.STOPPED,
      ChildState.ERRORED to BackgroundState.FAILED, ChildState.SHUTDOWN to BackgroundState.FAILED, ChildState.NOT_FOUND to BackgroundState.FAILED,
    )
    for ((value, result) in expected) {
      val id = value.name
      work.note(spawn(id), true)
      work.finish("end_turn")
      val route = work.note(state(id, value, LAUNCH_RECEIPT), false)
      assertFalse(route.consume)
      assertEquals(listOf(CodexEnd(id, result)), route.ends)
      assertTrue(work.note(state(id, value), false).ends.isEmpty())
    }
    work.note(spawn("answer"), true)
    work.finish("end_turn")
    assertEquals(100_000, work.note(state("answer", ChildState.COMPLETED, "x".repeat(100_001)), true).ends.single().answer?.length)
  }

  @Test
  fun commandsKeepTheirOwnIdSpaceAndUseChangesInOrder() {
    val start = SeenCall("a", "title", "execute", ToolStatus.RUNNING, command = "run")
    val stop = SeenCall("a", status = ToolStatus.FAILED)
    work.note(start, true)
    work.note(stop, true)
    assertTrue(work.finish("end_turn").isEmpty())
    work.note(start, true)
    assertTrue(work.finish("cancelled").isEmpty())
    work.note(start, true)
    assertTrue(work.finish("end_turn", commands = false).isEmpty())
    work.note(start, true)
    work.resetTurn()
    assertTrue(work.finish("end_turn").isEmpty())
    work.note(spawn("a"), true)
    work.note(start.copy(status = null), true)
    work.note(SeenCall("a", status = ToolStatus.RUNNING), true)
    assertEquals(listOf("check", "run"), work.finish("end_turn").map { it.words })
    assertEquals("a", work.note(SeenCall("a"), true).commandId)
    assertEquals(listOf(CodexEnd("a", BackgroundState.FAILED, kind = BackgroundKind.COMMAND)), work.note(stop, true).ends)
    assertEquals(listOf(CodexEnd("a", BackgroundState.FINISHED)), work.note(activity("end", "a", false), true).ends)
    assertTrue(work.finish("end_turn").isEmpty())
  }

  @Test
  fun commandIdsMustBeSafeInTheStopMessage() {
    for (id in listOf("", "a/b", "..", "a\\b", "x".repeat(257), "a\r\nb", "a\u202eb", "a;echo", "a b")) {
      work.note(SeenCall(id, "execute", "execute", ToolStatus.RUNNING), true)
    }
    assertTrue(work.finish("end_turn").isEmpty())
  }

  @Test
  fun anExecuteCallCannotCompleteAChildAndAnUnnamedChildGetsAWording() {
    work.note(SeenCall("spawn", collab = CollabCall(true, listOf(ChildSeen("child-1", ChildState.PENDING, null)), null, null)), true)
    assertEquals("Subagent", work.finish("end_turn").single().words)
    val execute = codexCall("c", "Complete subagent Worker", "execute", ToolStatus.DONE, codexTrial()[5]["rawInput"])
    assertTrue(work.note(execute, true).ends.isEmpty())
    assertEquals(1, work.note(activity("done", "child-1", false), false).ends.size)
  }

  @Test
  fun aFreshCallCanReuseTheIdOfAnEndedActivity() {
    work.note(spawn("a"), true)
    work.finish("end_turn")
    work.note(activity("done", "a", false), false)
    assertTrue(work.note(SeenCall("done", status = ToolStatus.DONE), false).consume)
    val fresh = codexCall("done", "run", "execute", ToolStatus.RUNNING, null, fresh = true)
    assertFalse(work.note(fresh, true).consume)
    assertEquals("done", work.finish("end_turn").single().callId)
  }

  @Test
  fun aFreshReadClearsAnExecuteCandidateBeforeTheResult() {
    work.note(SeenCall("x", "old", "execute", ToolStatus.RUNNING, fresh = true), true)
    work.note(SeenCall("x", "read", "read", ToolStatus.RUNNING, fresh = true), true)
    assertTrue(work.finish("end_turn").isEmpty())
    assertFalse(work.note(SeenCall("x", status = ToolStatus.DONE), false).consume)
  }

  @Test
  fun oversizedActivityCallIdsNeverEnterTheTracker() {
    val large = "a".repeat(257)
    work.note(activity(large, "child", true), true)
    assertTrue(work.finish("end_turn").isEmpty())
    work.note(spawn("child"), true)
    work.finish("end_turn")
    assertFalse(work.note(activity(large, "child", false), false).consume)
    assertEquals(1, work.note(activity("end", "child", false), false).ends.size)
  }

  @Test
  fun theFallbackCommandTitleIsBoundedBeforeItReachesTheTranscript() {
    work.note(SeenCall("x", "run " + "x".repeat(5000), "execute", ToolStatus.RUNNING), true)
    assertEquals("run", work.finish("end_turn").single().words)
  }

  @Test
  fun aFreshToolRetiresAnOlderCommandWithTheSameIdOnceAndKeepsItsOwnUpdates() {
    work.note(SeenCall("a", "test", "execute", ToolStatus.RUNNING, fresh = true), true)
    assertEquals("a", work.finish("end_turn").single().task.taskId)
    val other = SeenCall("a", "inspect", "read", ToolStatus.DONE, fresh = true)
    val lost = CodexEnd("a", BackgroundState.GONE, kind = BackgroundKind.COMMAND)
    assertEquals(CodexRoute(ends = listOf(lost)), work.note(other, true))
    assertEquals(CodexRoute(), work.note(SeenCall("a", status = ToolStatus.DONE), true))
    assertTrue(work.finish("end_turn").isEmpty())
  }

  @Test
  fun aCommandLostToAReusedIdIsNeverTakenForEnded() {
    work.note(SeenCall("a", "test", "execute", ToolStatus.RUNNING, fresh = true), true)
    work.finish("end_turn")
    assertFalse(work.nothingRuns)
    work.note(SeenCall("a", "inspect", "read", ToolStatus.DONE, fresh = true), true)
    work.finish("end_turn")
    // Nobody can tell when the first command ends.
    assertFalse(work.nothingRuns)
  }

  @Test
  fun aReusedIdOfAnEndedCommandHidesNothing() {
    work.note(SeenCall("a", "test", "execute", ToolStatus.RUNNING, fresh = true), true)
    work.finish("end_turn")
    work.note(SeenCall("a", status = ToolStatus.DONE), false)
    work.note(SeenCall("a", "inspect", "read", ToolStatus.DONE, fresh = true), true)
    work.finish("end_turn")
    assertTrue(work.nothingRuns)
  }

  @Test
  fun freshCollaborationCanBothRetireAnOlderCommandAndFinishItsChild() {
    work.note(spawn("child"), true)
    work.note(SeenCall("wait", "run", "execute", ToolStatus.RUNNING, fresh = true), true)
    work.finish("end_turn")
    val update = work.note(state("child", ChildState.COMPLETED).copy(fresh = true), true)
    assertEquals(CodexRoute(ends = listOf(
      CodexEnd("wait", BackgroundState.GONE, kind = BackgroundKind.COMMAND),
      CodexEnd("child", BackgroundState.FINISHED),
    )), update)
  }

  @Test
  fun lateDataBelongsToTheEndedCommandUntilTheNextFreshCall() {
    work.note(SeenCall("a", "test", "execute", ToolStatus.RUNNING, fresh = true), true)
    work.finish("end_turn")
    assertEquals(1, work.note(SeenCall("a", status = ToolStatus.DONE), false).ends.size)
    assertEquals(CodexRoute(true, commandId = "a"), work.note(SeenCall("a"), false))
    assertEquals(CodexRoute(), work.note(SeenCall("a", "inspect", "read", fresh = true), true))
    assertEquals(CodexRoute(), work.note(SeenCall("a"), true))
  }

  @Test
  fun neverAdvertiseMoreWorkThanTheConnectionCanFollow() {
    repeat(201) { work.note(activity("start$it", "child$it", true), true) }
    assertEquals(200, work.finish("end_turn").size)
    repeat(200) { assertEquals(1, work.note(activity("end$it", "child$it", false), false).ends.size) }
    assertFalse(work.note(activity("end200", "child200", false), false).consume)
  }
}
