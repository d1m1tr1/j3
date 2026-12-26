package j3.agents.acp

import com.agentclientprotocol.model.ContentBlock
import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.ToolCallContent
import com.agentclientprotocol.model.ToolCallId
import com.agentclientprotocol.model.ToolCallStatus
import com.agentclientprotocol.model.ToolKind
import com.agentclientprotocol.rpc.JsonRpcError
import com.agentclientprotocol.rpc.JsonRpcErrorResponse
import com.agentclientprotocol.rpc.JsonRpcSuccessResponse
import com.agentclientprotocol.rpc.RequestId
import j3.agents.AgentEvent
import j3.agents.PlanEntry
import j3.threads.BackgroundKind
import j3.threads.BackgroundState
import j3.threads.BackgroundStart
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Plan 2.4: translator interface for Claude, Codex, and Antigravity using real cleaned lines from the Antigravity trial. */
class AgentUpdateTranslatorTest {
  private fun json(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject

  @Test
  fun `translatorFor selects the right translator by implementation name`() {
    assertInstanceOf(AntigravityAgentTranslator::class.java, translatorFor("Antigravity ACP Server" to "1.6.4"))
    assertInstanceOf(CodexAgentTranslator::class.java, translatorFor(CODEX_IMPLEMENTATION to "2.17.0"))
    assertInstanceOf(ClaudeAgentTranslator::class.java, translatorFor("claude-code" to "1.0.0"))
    assertInstanceOf(ClaudeAgentTranslator::class.java, translatorFor(null))
  }

  @Test
  fun `Codex translator strips shell wrapper while Claude keeps raw command`() {
    val input = json("""{"command":"/bin/zsh -lc 'git status'"}""")
    assertEquals("git status", CodexAgentTranslator().commandOf(input))
    assertEquals("/bin/zsh -lc 'git status'", ClaudeAgentTranslator().commandOf(input))
  }

  @Test
  fun `Antigravity update_steps becomes PlanUpdated with no tool call line, and unreadable falls back`() {
    var now = 1_000L
    val ctx = TranslatorContext(nowMs = { now })
    val tr = AntigravityAgentTranslator()

    // Real cleaned trial payload (lines 9 & 11 of 2026-12-25-antigravity-trial/lines.jsonl)
    val raw = json("""{"steps":[{"status":"in_progress","title":"wait"},{"status":"pending","title":"finish"}]}""")
    val start = SessionUpdate.ToolCall(
      toolCallId = ToolCallId("call_steps_1"),
      title = "Run update_steps",
      kind = ToolKind.OTHER,
      status = ToolCallStatus.IN_PROGRESS,
      rawInput = raw,
    )
    val startEvents = tr.map(start, ctx)
    assertEquals(
      listOf(AgentEvent.PlanUpdated(listOf(PlanEntry("wait", done = false, running = true), PlanEntry("finish", done = false, running = false)))),
      startEvents,
    )

    // Matching completed update is swallowed (no "Run update_steps" row in chat).
    val doneUpdate = SessionUpdate.ToolCallUpdate(
      toolCallId = ToolCallId("call_steps_1"),
      title = "Run update_steps",
      kind = ToolKind.OTHER,
      status = ToolCallStatus.COMPLETED,
      rawInput = raw,
    )
    assertEquals(emptyList<AgentEvent>(), tr.map(doneUpdate, ctx))

    // Second update_steps marks both done (line 25 of trial).
    val doneRaw = json("""{"steps":[{"status":"done","title":"wait"},{"status":"done","title":"finish"}]}""")
    val second = SessionUpdate.ToolCall(
      toolCallId = ToolCallId("call_steps_2"),
      title = "Run update_steps",
      kind = ToolKind.OTHER,
      status = ToolCallStatus.IN_PROGRESS,
      rawInput = doneRaw,
    )
    assertEquals(
      listOf(AgentEvent.PlanUpdated(listOf(PlanEntry("wait", done = true, running = false), PlanEntry("finish", done = true, running = false)))),
      tr.map(second, ctx),
    )

    // Unreadable or unknown-status update_steps falls back to a normal tool call.
    val bad = SessionUpdate.ToolCall(
      toolCallId = ToolCallId("call_steps_bad"),
      title = "Run update_steps",
      kind = ToolKind.OTHER,
      status = ToolCallStatus.IN_PROGRESS,
      rawInput = json("""{"steps":"not-an-array"}"""),
    )
    val fallback = tr.map(bad, ctx)
    assertTrue(fallback.any { it is AgentEvent.ToolCallStarted && it.title == "Run update_steps" }, "$fallback")

    val unknownStatus = SessionUpdate.ToolCall(
      toolCallId = ToolCallId("call_steps_unknown"),
      title = "Run update_steps",
      kind = ToolKind.OTHER,
      status = ToolCallStatus.IN_PROGRESS,
      rawInput = json("""{"steps":[{"status":"skipped","title":"wait"}]}"""),
    )
    assertTrue(tr.map(unknownStatus, ctx).any { it is AgentEvent.ToolCallStarted && it.title == "Run update_steps" })
  }

  @Test
  fun `Antigravity run_command promotes strictly after WaitMsBeforeAsync via schedule, not early on another tool or during permission wait`() {
    var now = 80_230L
    val scheduled = ArrayList<Pair<Long, () -> Unit>>()
    val asyncEvents = ArrayList<AgentEvent>()
    val ctx = TranslatorContext(
      nowMs = { now },
      schedule = { delayMs, action ->
        var cancelled = false
        val pair = delayMs to { if (!cancelled) action() }
        scheduled += pair
        val cancel: () -> Unit = { cancelled = true }
        cancel
      },
      emitAsync = { asyncEvents += it; true },
    )
    val tr = AntigravityAgentTranslator()

    // Real trial payload (lines 33, 34, 37, 44 of lines.jsonl)
    val rawIn = json("""{"CommandLine":"sleep 25; echo bg-done","NotificationTimeoutSeconds":120,"WaitMsBeforeAsync":500,"toolSummary":"Sleep and print bg-done"}""")
    val started = tr.map(
      SessionUpdate.ToolCall(
        toolCallId = ToolCallId("call_bg_1"),
        title = "sleep 25; echo bg-done",
        kind = ToolKind.EXECUTE,
        status = ToolCallStatus.IN_PROGRESS,
        rawInput = rawIn,
      ),
      ctx,
    )
    val tc = started.filterIsInstance<AgentEvent.ToolCallStarted>().single()
    assertEquals("sleep 25; echo bg-done", tc.command)
    assertEquals("Sleep and print bg-done", tc.description)
    // Not promoted yet at start.
    assertFalse(started.filterIsInstance<AgentEvent.ToolCallUpdated>().any { it.background != null })

    // Permission PENDING cancels the first scheduled promotion; firing it does nothing.
    tr.map(SessionUpdate.ToolCallUpdate(ToolCallId("call_bg_1"), status = ToolCallStatus.PENDING, rawInput = rawIn), ctx)
    now = 80_800L
    scheduled.first().second.invoke()
    assertTrue(asyncEvents.isEmpty(), "permission wait must not promote: $asyncEvents")

    // Approved -> IN_PROGRESS at t=80_800 restarts timer for 500ms.
    tr.map(SessionUpdate.ToolCallUpdate(ToolCallId("call_bg_1"), status = ToolCallStatus.IN_PROGRESS, rawInput = rawIn), ctx)
    // Another tool starting 100ms later (before WaitMsBeforeAsync=500) must NOT promote call_bg_1!
    now = 80_900L
    val other = tr.map(SessionUpdate.ToolCall(ToolCallId("call_other"), title = "read_file", kind = ToolKind.READ, status = ToolCallStatus.IN_PROGRESS), ctx)
    assertFalse(other.filterIsInstance<AgentEvent.ToolCallUpdated>().any { it.id == "call_bg_1" && it.background != null })

    // 500ms later, even with NO other update arriving, the scheduled timer promotes call_bg_1 via emitAsync!
    assertEquals(500L, scheduled.last().first, "scheduled delay must match WaitMsBeforeAsync")
    now = 81_300L
    scheduled.last().second.invoke()
    val bgUpdate = asyncEvents.filterIsInstance<AgentEvent.ToolCallUpdated>().single { it.id == "call_bg_1" }
    assertTrue(bgUpdate.backgroundAsked)
    assertEquals(BackgroundStart("call_bg_1", "", BackgroundKind.COMMAND), bgUpdate.background)

    // Command finishes later with exit_code 0 -> emits BackgroundEnded(FINISHED, 0).
    now = 105_250L
    val finished = tr.map(
      SessionUpdate.ToolCallUpdate(
        toolCallId = ToolCallId("call_bg_1"),
        status = ToolCallStatus.COMPLETED,
        rawInput = rawIn,
        rawOutput = json("""{"output":"Duration: 25s\nCommand exited with code 0.\n","exit_code":0}"""),
      ),
      ctx,
    )
    assertTrue(finished.contains(AgentEvent.BackgroundEnded("call_bg_1", BackgroundState.FINISHED, exitCode = 0)), "$finished")

    // A second async command whose end never arrives before the turn finishes -> BackgroundEnded(GONE) ("end not known").
    now = 120_000L
    val rawIn2 = json("""{"CommandLine":"tail -f app.log","WaitMsBeforeAsync":500,"toolSummary":"Watch log"}""")
    tr.map(SessionUpdate.ToolCall(ToolCallId("call_bg_2"), title = "tail -f app.log", kind = ToolKind.EXECUTE, status = ToolCallStatus.IN_PROGRESS, rawInput = rawIn2), ctx)
    now = 120_600L
    scheduled.last().second.invoke()
    val endEvents = tr.onPromptResponse(json("""{"stopReason":"end_turn"}"""), final = true, cancelled = false, ctx = ctx)
    assertTrue(endEvents.contains(AgentEvent.BackgroundEnded("call_bg_2", BackgroundState.GONE)), "$endEvents")
  }

  @Test
  fun `A2 and A8 - repeated IN_PROGRESS does not reset timer, unconfirmed call never promotes, and promotion strictly precedes BackgroundEnded`() {
    var now = 1_000L
    val scheduled = ArrayList<Pair<Long, () -> Unit>>()
    val orderedEvents = java.util.concurrent.CopyOnWriteArrayList<AgentEvent>()
    val ctx = TranslatorContext(
      nowMs = { now },
      schedule = { delayMs, action ->
        var cancelled = false
        scheduled += delayMs to { if (!cancelled) action() }
        val cancel: () -> Unit = { cancelled = true }
        cancel
      },
      emitAsync = { orderedEvents += it; true },
    )
    val tr = AntigravityAgentTranslator()

    // 1. Call with status = null (unconfirmed execution) must NEVER promote in fallback even after WaitMsBeforeAsync!
    val unconfirmedIn = json("""{"CommandLine":"sleep 5","WaitMsBeforeAsync":500,"toolSummary":"Unconfirmed"}""")
    tr.map(SessionUpdate.ToolCall(ToolCallId("call_unconf"), title = "sleep 5", kind = ToolKind.EXECUTE, status = null, rawInput = unconfirmedIn), ctx)
    assertTrue(scheduled.isEmpty(), "unconfirmed command must not schedule timer")
    now = 2_000L
    val otherAfter = tr.map(SessionUpdate.ToolCall(ToolCallId("call_x"), title = "read_file", kind = ToolKind.READ, status = ToolCallStatus.IN_PROGRESS), ctx)
    assertFalse(otherAfter.any { it is AgentEvent.ToolCallUpdated && it.id == "call_unconf" && it.background != null }, "unconfirmed command must not promote in fallback: $otherAfter")

    // 2. Repeated IN_PROGRESS updates every 300ms must NOT reset runningSinceMs or restart the 500ms timer!
    now = 10_000L
    val progIn = json("""{"CommandLine":"long-build","WaitMsBeforeAsync":500,"toolSummary":"Build"}""")
    tr.map(SessionUpdate.ToolCall(ToolCallId("call_prog"), title = "long-build", kind = ToolKind.EXECUTE, status = ToolCallStatus.IN_PROGRESS, rawInput = progIn), ctx)
    assertEquals(1, scheduled.size)
    assertEquals(500L, scheduled[0].first)
    now = 10_300L
    tr.map(SessionUpdate.ToolCallUpdate(ToolCallId("call_prog"), status = ToolCallStatus.IN_PROGRESS, rawInput = progIn), ctx)
    assertEquals(1, scheduled.size, "repeated IN_PROGRESS must not restart timer")
    now = 10_600L
    // At t=10_600 (600ms since first IN_PROGRESS, only 300ms since second IN_PROGRESS), fallback sees 600 >= 500 and promotes!
    val promotedOnElapsed = tr.map(SessionUpdate.ToolCall(ToolCallId("call_y"), title = "read_file", kind = ToolKind.READ, status = ToolCallStatus.IN_PROGRESS), ctx)
    assertTrue(
      promotedOnElapsed.any { it is AgentEvent.ToolCallUpdated && it.id == "call_prog" && it.background != null },
      "command must promote 500ms after FIRST IN_PROGRESS despite repeated progress updates: $promotedOnElapsed",
    )

    // 3. Promotion and concurrent completion: emitAsync runs while completion waits, so promotion ALWAYS precedes BackgroundEnded!
    tr.onTurnStart()
    scheduled.clear()
    orderedEvents.clear()
    val inEmit = java.util.concurrent.CountDownLatch(1)
    val releaseEmit = java.util.concurrent.CountDownLatch(1)
    val raceCtx = TranslatorContext(
      nowMs = { now },
      schedule = { delayMs, action ->
        var cancelled = false
        scheduled += delayMs to { if (!cancelled) action() }
        val cancel: () -> Unit = { cancelled = true }
        cancel
      },
      emitAsync = { ev ->
        inEmit.countDown()
        releaseEmit.await(2, java.util.concurrent.TimeUnit.SECONDS)
        orderedEvents += ev
        true
      },
    )
    now = 20_000L
    val raceIn = json("""{"CommandLine":"race-cmd","WaitMsBeforeAsync":500,"toolSummary":"Race"}""")
    tr.map(SessionUpdate.ToolCall(ToolCallId("call_race"), title = "race-cmd", kind = ToolKind.EXECUTE, status = ToolCallStatus.IN_PROGRESS, rawInput = raceIn), raceCtx)
    val timerThread = Thread { scheduled.single().second.invoke() }
    timerThread.start()
    assertTrue(inEmit.await(2, java.util.concurrent.TimeUnit.SECONDS))
    val finishThread = Thread {
      val fin = tr.map(
        SessionUpdate.ToolCallUpdate(
          ToolCallId("call_race"), status = ToolCallStatus.COMPLETED, rawInput = raceIn,
          rawOutput = json("""{"exit_code":0}"""),
        ),
        raceCtx,
      )
      orderedEvents.addAll(fin)
    }
    finishThread.start()
    Thread.sleep(60)
    releaseEmit.countDown()
    timerThread.join(2_000)
    finishThread.join(2_000)
    val promoIdx = orderedEvents.indexOfFirst { it is AgentEvent.ToolCallUpdated && it.id == "call_race" && it.background != null }
    val endIdx = orderedEvents.indexOfFirst { it is AgentEvent.BackgroundEnded && it.taskId == "call_race" }
    assertTrue(promoIdx >= 0 && endIdx > promoIdx, "promotion ($promoIdx) must strictly precede BackgroundEnded ($endIdx): $orderedEvents")
  }

  @Test
  fun `Antigravity invoke_subagent starts on completed update and stands until turn ends`() {
    var now = 80_740L
    val ctx = TranslatorContext(nowMs = { now })
    val tr = AntigravityAgentTranslator()

    // Real trial payload (lines 38-39 of lines.jsonl)
    val raw = json("""{"Prompt":"Answer with the word hello.","Role":"Hello Responder","TypeName":"research"}""")
    val start = tr.map(
      SessionUpdate.ToolCall(
        toolCallId = ToolCallId("call_sub_1"),
        title = "Run invoke_subagent",
        kind = ToolKind.OTHER,
        status = ToolCallStatus.IN_PROGRESS,
        rawInput = raw,
      ),
      ctx,
    )
    val tc = start.filterIsInstance<AgentEvent.ToolCallStarted>().single()
    assertEquals("Agent", tc.toolName)
    assertEquals("Hello Responder", tc.title)
    assertEquals("research", tc.subject)

    // Immediate completed update is the START of the background subagent.
    val launched = tr.map(
      SessionUpdate.ToolCallUpdate(
        toolCallId = ToolCallId("call_sub_1"),
        title = "Run invoke_subagent",
        kind = ToolKind.OTHER,
        status = ToolCallStatus.COMPLETED,
        rawInput = raw,
      ),
      ctx,
    )
    val launchUpdate = launched.filterIsInstance<AgentEvent.ToolCallUpdated>().single()
    assertTrue(launchUpdate.backgroundAsked)
    assertEquals(BackgroundStart("call_sub_1", "", BackgroundKind.SUBAGENT), launchUpdate.background)

    // Stands until the turn ends, then ends cleanly.
    val endEvents = tr.onPromptResponse(json("""{"stopReason":"end_turn"}"""), final = true, cancelled = false, ctx = ctx)
    assertTrue(endEvents.contains(AgentEvent.BackgroundEnded("call_sub_1", BackgroundState.FINISHED)), "$endEvents")

    // Unreadable invoke_subagent falls back to a normal tool call.
    val bad = tr.map(
      SessionUpdate.ToolCall(
        toolCallId = ToolCallId("call_sub_bad"),
        title = "Run invoke_subagent",
        kind = ToolKind.OTHER,
        status = ToolCallStatus.IN_PROGRESS,
        rawInput = json("""{"unrelated":1}"""),
      ),
      ctx,
    )
    assertEquals("Run invoke_subagent", bad.filterIsInstance<AgentEvent.ToolCallStarted>().single().title)
    assertNull(bad.filterIsInstance<AgentEvent.ToolCallStarted>().single().toolName)
  }

  @Test
  fun `tokens are summed across prompts of a steered turn from turnUsage and PromptResponse usage`() {
    val ctx = TranslatorContext(nowMs = { 10_000L })
    val tr = AntigravityAgentTranslator()
    tr.onTurnStart()

    // Prompt 1: usage_update with turnUsage 13345, then intermediate PromptResponse (swallowed when steered).
    val u1 = tr.map(
      SessionUpdate.UsageUpdate(
        used = 13_345, size = 1_048_576,
        _meta = json("""{"antigravity":{"turnUsage":{"inputTokens":12796,"outputTokens":549,"totalTokens":13345}}}"""),
      ),
      ctx,
    ).filterIsInstance<AgentEvent.Usage>().single()
    assertEquals(13_345L, u1.usage.turnTokens)

    val mid = tr.onPromptResponse(
      json("""{"stopReason":"end_turn","usage":{"inputTokens":12796,"outputTokens":549,"totalTokens":13345}}"""),
      final = false, cancelled = false, ctx = ctx,
    )
    assertEquals(emptyList<AgentEvent>(), mid)

    // Prompt 2: turnUsage restarts from 0 (13625 -> 56101); turn total must be 13345 + 56101 = 69446!
    val u2 = tr.map(
      SessionUpdate.UsageUpdate(
        used = 14_326, size = 1_048_576,
        _meta = json("""{"antigravity":{"turnUsage":{"inputTokens":9918,"outputTokens":450,"cachedReadTokens":45733,"totalTokens":56101}}}"""),
      ),
      ctx,
    ).filterIsInstance<AgentEvent.Usage>().single()
    assertEquals(69_446L, u2.usage.turnTokens)

    val finalEvents = tr.onPromptResponse(
      json("""{"stopReason":"end_turn","usage":{"inputTokens":9918,"outputTokens":450,"cachedReadTokens":45733,"totalTokens":56101}}"""),
      final = true, cancelled = false, ctx = ctx,
    )
    val finalUsage = finalEvents.filterIsInstance<AgentEvent.TurnTokens>().single()
    assertEquals(69_446L, finalUsage.tokens)
  }

  @Test
  fun `OpenPrompts distinguishes settled intermediate response from refused second prompt and unknown id`() {
    val open = OpenPrompts()
    val firstId = RequestId.create(1)
    open.opened(firstId)
    val (secondId, _) = open.add()
    val okBody = json("""{"stopReason":"end_turn","usage":{"totalTokens":10000}}""")
    val refused = JsonRpcErrorResponse(id = secondId, error = JsonRpcError(code = -32000, message = "busy"))
    val unknown = JsonRpcSuccessResponse(id = RequestId.create(99), result = okBody)
    val finalBody = json("""{"stopReason":"end_turn","usage":{"totalTokens":12000}}""")
    val finalOk = JsonRpcSuccessResponse(id = firstId, result = finalBody)

    // Refusal of prompt 2 returns Ignored (not Settled), so prompt 1's tokens are NOT double-counted.
    assertEquals(PromptReply.Ignored, open.answered(refused, stopped = false))
    // Unknown late response returns Ignored.
    assertEquals(PromptReply.Ignored, open.answered(unknown, stopped = false))
    // Real final answer of prompt 1 returns Final.
    assertEquals(PromptReply.Final(finalOk), open.answered(finalOk, stopped = false))

    // Two succeeding prompts: the first to finish returns Settled with its result, the last returns Final.
    val open2 = OpenPrompts()
    val p1 = RequestId.create(10)
    open2.opened(p1)
    val (p2, _) = open2.add()
    assertEquals(PromptReply.Settled(okBody), open2.answered(JsonRpcSuccessResponse(id = p1, result = okBody), stopped = false))
    val end2 = open2.answered(JsonRpcSuccessResponse(id = p2, result = finalBody), stopped = false)
    assertEquals(PromptReply.Final(JsonRpcSuccessResponse(id = p1, result = finalBody)), end2)
  }

  @Test
  fun `Details usage displays summed turn tokens in This turn row`() {
    val usage = j3.usage.ThreadUsage(used = 14_326L, size = 1_048_576L, turnTokens = 69_446L)
    val facts = j3.ui.details.usage(usage, nowSeconds = 100L, command = null, turns = 2)!!
    val thisTurn = facts.grid.first { it.name == "This turn" }
    assertEquals("69k", thisTurn.value)
    assertEquals(j3.ui.details.FactStyle.PLAIN, thisTurn.style)
  }

  @Test
  fun `non-Antigravity agent PromptResponse usage emits TurnTokens without zeroing context`() {
    val ctx = TranslatorContext(nowMs = { 5_000L })
    val tr = ClaudeAgentTranslator()
    tr.onTurnStart()
    val end = tr.onPromptResponse(json("""{"stopReason":"end_turn","usage":{"inputTokens":4000,"outputTokens":1000}}"""), final = true, cancelled = false, ctx = ctx)
    assertEquals(listOf(AgentEvent.TurnTokens(5_000L)), end)
  }

  /** An end of a call of Claude's shell tool with [text] as its content, as 0.119.2 of the adapter sends it. */
  private fun shellEnd(text: String, status: ToolCallStatus, tool: String = "Bash", input: String? = null): AgentEvent.ToolCallUpdated =
    ClaudeAgentTranslator().map(
      SessionUpdate.ToolCallUpdate(
        toolCallId = ToolCallId("t1"), status = status, content = listOf(ToolCallContent.Content(ContentBlock.Text(text))),
        rawInput = input?.let { json(it) }, _meta = json("""{"claudeCode":{"toolName":"$tool"}}"""),
      ),
      TranslatorContext(nowMs = { 1_000L }),
    ).filterIsInstance<AgentEvent.ToolCallUpdated>().single()

  @Test
  fun `the output of Claude's shell is what the command printed, without the fence, and a failure has its exit code`() {
    // A real answer of 2026-12-26 on Ubuntu.
    val failed = shellEnd("```\nExit code 2\ntotal 12\nls: cannot access 'no-such-file': No such file or directory\n```", ToolCallStatus.FAILED)
    assertEquals("total 12\nls: cannot access 'no-such-file': No such file or directory", failed.output)
    assertEquals(2, failed.exitCode)
    val done = shellEnd("```console\n  a\n\nExit code 7\n```", ToolCallStatus.COMPLETED)
    assertEquals("  a\n\nExit code 7", done.output)
    assertNull(done.exitCode, "words of the command itself are no exit code")
    assertEquals(1 to "", shellEnd("```\nExit code 1\n```", ToolCallStatus.FAILED).let { it.exitCode to it.output })
    // A fence in the output makes the outer one longer.
    assertEquals("```\nx\n```", shellEnd("````console\n```\nx\n```\n````", ToolCallStatus.COMPLETED).output)
    // What is not one whole fence stays, and so does what another tool says.
    assertEquals("```\na\n```\nb", shellEnd("```\na\n```\nb", ToolCallStatus.COMPLETED).output)
    assertEquals("Exit code x", shellEnd("```\nExit code x\n```", ToolCallStatus.FAILED).output)
    assertEquals("```\nExit code 2\n```", shellEnd("```\nExit code 2\n```", ToolCallStatus.FAILED, tool = "Read").output)
  }

  @Test
  fun `the description of a command is not its output`() {
    val input = """{"command":"date > now.txt","description":"Write the date"}"""
    assertNull(shellEnd("Write the date", ToolCallStatus.PENDING, input = input).output)
    assertEquals("Write the date", shellEnd("```console\nWrite the date\n```", ToolCallStatus.COMPLETED, input = input).output)
  }

  @Test
  fun `the start of a background command is still read from its answer`() {
    val said = "Command running in background with ID: b1. Output is being written to: /tmp/b1.output. You will be notified."
    assertEquals(BackgroundStart("b1", "/tmp/b1.output"), shellEnd("```console\n$said\n```", ToolCallStatus.COMPLETED).background)
  }
}
