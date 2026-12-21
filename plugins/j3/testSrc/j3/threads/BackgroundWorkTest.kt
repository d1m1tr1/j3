package j3.threads

import j3.agents.ToolStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The path of the output file in the trial of 2026-12-10. */
internal const val TRIAL_PATH = "/private/tmp/claude-501/-private-tmp-j3-spike-work/406ae945-834c-41fb-8951-8ed0d0d8dd48/tasks/bii5195wh.output"

/** The raw output of the tool call in the trial of 2026-12-10, as the adapter sent it. */
internal const val TRIAL_OUTPUT =
  "Command running in background with ID: bii5195wh. Output is being written to: $TRIAL_PATH. " +
  "You will be notified when it completes. To check interim output, use Read on that file path."

/** The agent's id of the background subagent in the trial of 2026-12-10 (`subagent.jsonl`). */
internal const val TRIAL_AGENT = "a2c56e17aeb4150b0"

/** The path of the output file of that subagent. */
internal const val TRIAL_AGENT_PATH = "/private/tmp/claude-501/-private-tmp-j3-spike-work/7fe19570-f72a-4562-a388-35e6101bec79/tasks/a2c56e17aeb4150b0.output"

/** The content text of the tool call that started that subagent, as the adapter sent it (`subagent.jsonl` line 23). */
internal const val TRIAL_RECEIPT =
  "Async agent launched successfully. (This tool result is internal metadata \u2014 never quote or paste any part of it, including the agentId below, into a user-facing reply.)\n" +
  "agentId: a2c56e17aeb4150b0 (internal ID - do not mention to user. Use SendMessage with to: 'a2c56e17aeb4150b0', summary: '<5-10 word recap>' to continue this agent.)\n" +
  "The agent is working in the background. You will be notified automatically when it completes. You know nothing about its results until that notification arrives \u2014 " +
  "do not report, assume, or predict them; continue other work or respond to the user in the meantime.\n" +
  "Do not duplicate this agent's work \u2014 avoid working with the same files or topics it is using.\n" +
  "output_file: /private/tmp/claude-501/-private-tmp-j3-spike-work/7fe19570-f72a-4562-a388-35e6101bec79/tasks/a2c56e17aeb4150b0.output\n" +
  "Do NOT Read or tail this file via the shell tool \u2014 it is the full subagent JSONL transcript and reading it will overflow your context. " +
  "If the user asks for progress, say the agent is still running; you'll get a completion notification."

class BackgroundWorkTest {
  @Test
  fun `the receipt of the trial gives the id of the subagent, its output path and the kind`() {
    assertEquals(BackgroundStart(TRIAL_AGENT, TRIAL_AGENT_PATH, BackgroundKind.SUBAGENT), parseSubagentStart(TRIAL_RECEIPT))
  }

  @Test
  fun `a receipt with no output file gives the id and an empty path`() {
    val text = TRIAL_RECEIPT.lines().filterNot { it.startsWith("output_file:") }.joinToString("\n")
    assertEquals(BackgroundStart(TRIAL_AGENT, "", BackgroundKind.SUBAGENT), parseSubagentStart(text))
    // A path that is not absolute, and one that is too long, are not kept.
    assertEquals(BackgroundStart("a1", "", BackgroundKind.SUBAGENT), parseSubagentStart("$LAUNCH_RECEIPT.\nagentId: a1\noutput_file: tasks/a1.output"))
    assertEquals(BackgroundStart("a1", "", BackgroundKind.SUBAGENT), parseSubagentStart("$LAUNCH_RECEIPT.\nagentId: a1\noutput_file: /" + "p".repeat(1024)))
    val longest = "/" + "p".repeat(1023)
    assertEquals(BackgroundStart("a1", longest, BackgroundKind.SUBAGENT), parseSubagentStart("$LAUNCH_RECEIPT.\nagentId: a1\noutput_file: $longest"))
  }

  @Test
  fun `a text that is no receipt with an agent id gives no subagent`() {
    assertNull(parseSubagentStart(null))
    assertNull(parseSubagentStart(""))
    assertNull(parseSubagentStart("Async agent launched successfully."))
    assertNull(parseSubagentStart("$LAUNCH_RECEIPT.\nagentId: " + "x".repeat(65) + "\n"))
    assertEquals("x".repeat(64), parseSubagentStart("$LAUNCH_RECEIPT.\nagentId: " + "x".repeat(64) + "\n")?.taskId)
    // The receipt is not at the start: the agent quotes it.
    assertNull(parseSubagentStart("Here is what the tool said.\n\n$TRIAL_RECEIPT"))
    // The start text of a command.
    assertNull(parseSubagentStart(TRIAL_OUTPUT))
    assertNull(parseSubagentStart("```console\n$TRIAL_OUTPUT\n```"))
    // An id that stands after the first 4 000 characters is not read.
    assertNull(parseSubagentStart("$LAUNCH_RECEIPT.\n" + "x".repeat(4_000) + "\nagentId: a1\n"))
  }

  @Test
  fun `Codex on 9a632865e41a - an id or a path that the limit of 4 000 characters cuts is not read`() {
    val head = "$LAUNCH_RECEIPT.\n"
    // The id has 65 characters. The limit cuts it after 64.
    val beforeId = head + "x".repeat(4_000 - head.length - "\nagentId: ".length - 64) + "\nagentId: "
    assertEquals(4_000 - 64, beforeId.length)
    assertNull(parseSubagentStart(beforeId + "a".repeat(65) + "\n"))
    // An id that ends at the limit is whole.
    assertEquals("a".repeat(64), parseSubagentStart(beforeId + "a".repeat(64))?.taskId)
    assertEquals("a".repeat(64), parseSubagentStart(beforeId + "a".repeat(64) + "\nmore")?.taskId)
    // The path goes on after the limit. It is not kept.
    val beforePath = head + "agentId: a1\n" + "x".repeat(4_000 - head.length - "agentId: a1\n".length - "\noutput_file: ".length - 10) + "\noutput_file: "
    assertEquals(BackgroundStart("a1", "", BackgroundKind.SUBAGENT), parseSubagentStart(beforePath + "/tmp/a/b/c/d/e/f.output"))
    assertEquals(BackgroundStart("a1", "/tmp/a.out", BackgroundKind.SUBAGENT), parseSubagentStart(beforePath + "/tmp/a.out"))
    assertEquals(BackgroundStart("a1", "/tmp/a.out", BackgroundKind.SUBAGENT), parseSubagentStart(beforePath + "/tmp/a.out\nmore"))
  }

  @Test
  fun `a launch receipt is a text that begins with the words of the tool`() {
    assertEquals(true, isLaunchReceipt(TRIAL_RECEIPT))
    assertEquals(true, isLaunchReceipt("\n\n$TRIAL_RECEIPT"))
    assertEquals(true, isLaunchReceipt("```\n$TRIAL_RECEIPT\n```"))
    assertEquals(true, isLaunchReceipt("```console\n$TRIAL_RECEIPT\n```"))
    assertEquals(false, isLaunchReceipt(null))
    assertEquals(false, isLaunchReceipt(""))
    assertEquals(false, isLaunchReceipt("ok"))
    assertEquals(false, isLaunchReceipt("The log says: Async agent launched successfully"))
    // Only the first 200 characters are looked at.
    assertEquals(false, isLaunchReceipt(" ".repeat(200) + TRIAL_RECEIPT))
    assertEquals(false, isLaunchReceipt("```\n```\n$TRIAL_RECEIPT"))
  }

  @Test
  fun `the start of a command has the kind command, and a kind word that is not known is a command`() {
    assertEquals(BackgroundKind.COMMAND, parseBackgroundStart(TRIAL_OUTPUT)?.kind)
    assertEquals(BackgroundKind.COMMAND, BackgroundStart("a", "/p").kind)
    assertEquals(BackgroundKind.SUBAGENT, backgroundKind("subagent"))
    assertEquals(BackgroundKind.COMMAND, backgroundKind("command"))
    assertEquals(BackgroundKind.COMMAND, backgroundKind(null))
    assertEquals(BackgroundKind.COMMAND, backgroundKind("monitor"))
    assertEquals(listOf("command", "subagent"), BackgroundKind.entries.map { it.word })
  }

  private fun text(id: String, path: String) = "Command running in background with ID: $id. Output is being written to: $path. You will be notified."

  @Test
  fun `the recorded output gives the task id and the output path`() {
    assertEquals(BackgroundStart("bii5195wh", TRIAL_PATH), parseBackgroundStart(TRIAL_OUTPUT))
  }

  @Test
  fun `the same text inside a console fence gives the same`() {
    assertEquals(BackgroundStart("bii5195wh", TRIAL_PATH), parseBackgroundStart("```console\n$TRIAL_OUTPUT\n```"))
  }

  @Test
  fun `the path can end the text or its line`() {
    assertEquals(BackgroundStart("a_b-1", "/tmp/x/a.output"), parseBackgroundStart(text("a_b-1", "/tmp/x/a.output").substringBefore(" You")))
    assertEquals(BackgroundStart("a", "/tmp/x/a.output"), parseBackgroundStart("Command running in background with ID: a. Output is being written to: /tmp/x/a.output.\nmore"))
  }

  @Test
  fun `a text that does not name a task and an absolute path gives nothing`() {
    assertNull(parseBackgroundStart(null))
    assertNull(parseBackgroundStart(""))
    assertNull(parseBackgroundStart("Command failed"))
    assertNull(parseBackgroundStart("Command running in background with ID: bii5195wh. You will be notified when it completes."))
    assertNull(parseBackgroundStart(text("bii5195wh", "tmp/tasks/bii5195wh.output")))
    assertNull(parseBackgroundStart(text("x".repeat(65), "/tmp/tasks/x.output")))
    assertNull(parseBackgroundStart(text("x", "/" + "p".repeat(1024))))
    assertNull(parseBackgroundStart(text("x", "/tmp/a\n/b.output")))
  }

  @Test
  fun `the longest id and the longest path are read`() {
    val id = "x".repeat(64)
    val path = "/" + "p".repeat(1023)
    assertEquals(BackgroundStart(id, path), parseBackgroundStart(text(id, path)))
  }

  private val start = BackgroundStart("bii5195wh", TRIAL_PATH)

  private fun call(key: String = "t3-tool-x", command: String? = "npm run build", title: String = "Terminal", endedAt: Long? = 5_000) =
    TranscriptItem.ToolCall(key, title, "execute", ToolStatus.DONE, startedAt = 1_000, endedAt = endedAt, command = command)

  @Test
  fun `the three updates of the trial give the start at the third, and nothing after`() {
    val starts = BackgroundStarts()
    assertNull(starts.note("c", asked = true, start = null))
    assertNull(starts.note("c", asked = true, start = null))
    assertEquals(start, starts.note("c", asked = false, start = start))
    assertNull(starts.note("c", asked = false, start = start))
    assertNull(starts.note("c", asked = true, start = start))
  }

  @Test
  fun `the ask and the text in one update give the start at once`() {
    val starts = BackgroundStarts()
    assertEquals(start, starts.note("c", asked = true, start = start))
    assertNull(starts.note("c", asked = true, start = start))
  }

  @Test
  fun `the text first and the ask later give the start at the ask`() {
    val starts = BackgroundStarts()
    assertNull(starts.note("c", asked = false, start = start))
    assertEquals(start, starts.note("c", asked = true, start = null))
  }

  @Test
  fun `the text with no ask gives nothing`() {
    val starts = BackgroundStarts()
    assertNull(starts.note("c", asked = false, start = start))
    assertNull(starts.note("c", asked = false, start = null))
  }

  @Test
  fun `two calls do not mix`() {
    val starts = BackgroundStarts()
    val other = BackgroundStart("c7k2m9xqa", "/tmp/p/s/tasks/c7k2m9xqa.output")
    assertNull(starts.note("a", asked = true, start = null))
    assertNull(starts.note("b", asked = false, start = other))
    assertEquals(start, starts.note("a", asked = false, start = start))
    assertEquals(other, starts.note("b", asked = true, start = null))
  }

  @Test
  fun `the shown command is the first line of the command, else of the title`() {
    assertEquals("Terminal", shownCommand("", "Terminal"))
    assertEquals("t", shownCommand(null, "t"))
    assertEquals("Terminal", shownCommand("  \n", " Terminal \nmore"))
    assertEquals("npm run build", shownCommand(" npm run build \n&& echo done", "Terminal"))
    assertEquals("echo done", shownCommand("\necho done", "Terminal"))
  }

  @Test
  fun `the item takes its key from the call and its start from the end of the call`() {
    val item = backgroundItem(call(), start, "s-1", now = 9_000)
    assertEquals(TranscriptItem.Background("bg-t3-tool-x", "bii5195wh", "t3-tool-x", "npm run build", TRIAL_PATH, startedAt = 5_000, sessionId = "s-1"), item)
    assertEquals("running", item.state)
    assertNull(item.exit)
    assertNull(item.endedAt)
    // A call that does not say when it ended started now. A call with no command shows its title.
    val untimed = backgroundItem(call(command = null, title = "Terminal", endedAt = null), start, null, now = 9_000)
    assertEquals(9_000, untimed.startedAt)
    assertEquals("Terminal", untimed.command)
    assertNull(untimed.sessionId)
  }

  @Test
  fun `#28 - the item of a subagent keeps the model that the agent named, and the row of the chat has it`() {
    val agent = TranscriptItem.ToolCall("t1-tool-toolu_017W", "Wait and say ok", "think", ToolStatus.DONE, startedAt = 1_000, endedAt = 5_000, toolName = "Agent")
    val item = backgroundItem(agent, BackgroundStart(TRIAL_AGENT, TRIAL_AGENT_PATH, BackgroundKind.SUBAGENT, model = "claude-fable-5-2"), "s-1", now = 9_000, callId = "toolu_017W")
    assertEquals("claude-fable-5-2", item.model)
    assertEquals(listOf("claude-fable-5-2"), j3.ui.chat.backgroundRows(listOf(item)).map { it.model })
    assertNull(backgroundItem(call(), start, "s-1", now = 9_000).model)
  }

  @Test
  fun `the item of a subagent has the description of the call, the kind and the id of the call`() {
    val agent = TranscriptItem.ToolCall("t1-tool-toolu_017W", "Wait and say ok", "think", ToolStatus.DONE, startedAt = 1_000, endedAt = 5_000, toolName = "Agent")
    val item = backgroundItem(agent, BackgroundStart(TRIAL_AGENT, TRIAL_AGENT_PATH, BackgroundKind.SUBAGENT), "s-1", now = 9_000, callId = "toolu_017W")
    assertEquals(
      TranscriptItem.Background("bg-t1-tool-toolu_017W", TRIAL_AGENT, "t1-tool-toolu_017W", "Wait and say ok", TRIAL_AGENT_PATH, startedAt = 5_000, sessionId = "s-1",
                                kind = "subagent", callId = "toolu_017W"),
      item,
    )
    // A command keeps no id of its call, also when the caller gives one.
    val command = backgroundItem(call(), start, "s-1", now = 9_000, callId = "toolu_1")
    assertEquals("command", command.kind)
    assertNull(command.callId)
    assertEquals(backgroundItem(call(), start, "s-1", now = 9_000), command)
  }

  @Test
  fun `the notice of the end of a subagent has the kind, and no exit code`() {
    val item = TranscriptItem.Background("bg-t1-tool-a", TRIAL_AGENT, "t1-tool-a", "Wait and say ok", TRIAL_AGENT_PATH, startedAt = 5_000, kind = "subagent", callId = "a")
    val (ended, notice) = backgroundEnd(item, BackgroundState.FINISHED, null, at = 2_105_000)
    assertEquals(item.copy(state = "finished", endedAt = 2_105_000), ended)
    assertEquals(TranscriptItem.CommandEnded("bg-end-t1-tool-a", "Wait and say ok", "finished", null, 2_100, kind = "subagent"), notice)
    // The notice of a command has the kind of a command.
    assertEquals("command", backgroundEnd(item.copy(kind = "command"), BackgroundState.FINISHED, 0, at = 6_000).second.kind)
    // A kind that this build does not know is kept as it is.
    assertEquals("monitor", backgroundEnd(item.copy(kind = "monitor"), BackgroundState.FINISHED, 0, at = 6_000).second.kind)
  }

  @Test
  fun `the end of a task gives the item its state and a notice`() {
    val item = backgroundItem(call(), start, "s-1", now = 9_000)
    val (ended, notice) = backgroundEnd(item, BackgroundState.FAILED, 1, at = 46_000)
    assertEquals(item.copy(state = "failed", exit = 1, endedAt = 46_000), ended)
    assertEquals(TranscriptItem.CommandEnded("bg-end-t3-tool-x", "npm run build", "failed", 1, 41), notice)
  }

  @Test
  fun `a task that ended at an unknown time has no seconds, and a time before the start gives 0`() {
    val item = backgroundItem(call(), start, "s-1", now = 9_000)
    val (gone, notice) = backgroundEnd(item, BackgroundState.GONE, null, at = null)
    assertEquals(item.copy(state = "gone"), gone)
    assertEquals(TranscriptItem.CommandEnded("bg-end-t3-tool-x", "npm run build", "gone", null, null), notice)
    assertEquals(0L, backgroundEnd(item, BackgroundState.FINISHED, 0, at = 4_000).second.seconds)
  }

  @Test
  fun `a state word that this build does not know reads as gone`() {
    assertEquals(BackgroundState.GONE, backgroundState("paused"))
    assertEquals(BackgroundState.GONE, backgroundState(""))
    for (state in BackgroundState.entries) assertEquals(state, backgroundState(state.word))
    assertEquals(listOf("running", "finished", "failed", "stopped", "gone"), BackgroundState.entries.map { it.word })
  }

  @Test
  fun `the running background items are those with the state running, in order`() {
    val first = backgroundItem(call("t1-tool-a"), start, "s-1", now = 9_000)
    val second = backgroundItem(call("t1-tool-b"), BackgroundStart("c7k2m9xqa", "/tmp/p/s/tasks/c7k2m9xqa.output"), "s-1", now = 9_000)
    val ended = backgroundItem(call("t1-tool-c"), start, "s-1", now = 9_000).copy(state = "finished")
    val unknown = backgroundItem(call("t1-tool-d"), start, "s-1", now = 9_000).copy(state = "paused")
    val items = listOf(TranscriptItem.UserMessage("u1", "go"), first, call(), ended, second, unknown, TranscriptItem.CommandEnded("bg-end-t1-tool-c", "x", "running"))
    assertEquals(listOf(first, second), runningBackground(items))
    assertEquals(emptyList<TranscriptItem.Background>(), runningBackground(emptyList()))
  }

  @Test
  fun `a stop result names the stop of its own task only`() {
    val recorded = "{\"message\":\"Successfully stopped task: bwe79mgqk (sleep 60; echo done)\",\"task_id\":\"bwe79mgqk\"}"
    assertEquals(true, stopConfirmed(recorded, "bwe79mgqk"))
    assertEquals(false, stopConfirmed(recorded, "bwe79"))
    assertEquals(false, stopConfirmed("Task bwe79mgqk is not running", "bwe79mgqk"))
    assertEquals(false, stopConfirmed(null, "bwe79mgqk"))
    assertEquals(false, stopConfirmed("Successfully stopped task: bwe79mgqkz", "bwe79mgqk"))
    // Codex on eb6755601837: the words inside the echoed command of another task are no stop of this one.
    val other = "{\"message\":\"Successfully stopped task: b2 (echo 'Successfully stopped task: b1 (x)')\",\"task_id\":\"b2\"}"
    assertEquals(false, stopConfirmed(other, "b1"))
    assertEquals(true, stopConfirmed(other, "b2"))
    assertEquals(false, stopConfirmed("{\"message\":\"Successfully stopped task: b1 (x)\",\"task_id\":\"b2\"}", "b1"))
    assertEquals(true, stopConfirmed("Successfully stopped task: b1 (x)", "b1"))
    assertEquals(false, stopConfirmed("Done. Successfully stopped task: b1 (x)", "b1"))
  }
}
