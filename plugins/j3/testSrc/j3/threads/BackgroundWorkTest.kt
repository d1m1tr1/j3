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

class BackgroundWorkTest {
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
}
