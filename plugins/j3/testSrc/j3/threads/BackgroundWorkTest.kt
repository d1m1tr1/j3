package j3.threads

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
}
