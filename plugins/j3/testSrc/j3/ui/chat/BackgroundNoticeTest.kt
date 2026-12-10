package j3.ui.chat

import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BackgroundNoticeTest {
  private fun ended(command: String, state: String, exit: Int? = null, seconds: Long? = null) = TranscriptItem.CommandEnded("bg-end-t1-tool-1", command, state, exit, seconds)

  @Test
  fun `the four lines of the spec`() {
    val finished = commandEndedWords(ended("./gradlew test --tests 'app.*'", "finished", 0, 1_000))
    assertEquals("Command ./gradlew test --tests 'app.*' finished (exit 0) · 16m 40s", finished.text)
    assertEquals(NoticeWords("Command ", "./gradlew test --tests 'app.*'", " finished (exit 0) · 16m 40s", failed = false), finished)
    val failed = commandEndedWords(ended("npm run build", "failed", 1, 41))
    assertEquals("Command npm run build failed (exit 1) · 41s", failed.text)
    assertTrue(failed.failed)
    val stopped = commandEndedWords(ended("npm run dev", "stopped", null, 7_500))
    assertEquals("Command npm run dev was stopped · 2h 05m", stopped.text)
    assertFalse(stopped.failed)
    val gone = commandEndedWords(ended("x", "gone", null, 180))
    assertEquals("Command x ended with its session · 3m 00s", gone.text)
    assertFalse(gone.failed)
  }

  private fun agentEnded(description: String, state: String, exit: Int? = null, seconds: Long? = null) =
    TranscriptItem.CommandEnded("bg-end-t1-tool-a", description, state, exit, seconds, kind = "subagent")

  @Test
  fun `the four lines of a subagent`() {
    val finished = commandEndedWords(agentEnded("Wait and say ok", "finished", null, 2_100))
    assertEquals("Subagent Wait and say ok finished · 35m 00s", finished.text)
    assertEquals(NoticeWords("Subagent ", "Wait and say ok", " finished · 35m 00s", failed = false, code = false), finished)
    val failed = commandEndedWords(agentEnded("Build the parser", "failed", null, 120))
    assertEquals("Subagent Build the parser failed · 2m 00s", failed.text)
    assertTrue(failed.failed)
    val stopped = commandEndedWords(agentEnded("Build the parser", "stopped", null, 3_900))
    assertEquals("Subagent Build the parser was stopped · 1h 05m", stopped.text)
    assertFalse(stopped.failed)
    val gone = commandEndedWords(agentEnded("Build the parser", "gone", null, 180))
    assertEquals("Subagent Build the parser ended with its session · 3m 00s", gone.text)
    assertFalse(gone.failed)
    assertEquals("Subagent Build the parser ended with its session", commandEndedWords(agentEnded("Build the parser", "gone")).text)
  }

  @Test
  fun `the notice of a subagent says no exit code, and its description is no code`() {
    assertEquals("Subagent x failed · 41s", commandEndedWords(agentEnded("x", "failed", 1, 41)).text)
    assertEquals("Subagent x finished", commandEndedWords(agentEnded("x", "finished", 0)).text)
    assertFalse(commandEndedWords(agentEnded("x", "finished")).code)
    assertTrue(commandEndedWords(ended("x", "finished")).code)
    // A kind that this build does not know is a command.
    assertEquals("Command x finished (exit 0)", commandEndedWords(agentEnded("x", "finished", 0).copy(kind = "monitor")).text)
    assertTrue(commandEndedWords(agentEnded("x", "finished", 0).copy(kind = "monitor")).code)
    // The description is one line of at most 80 characters.
    val long = commandEndedWords(agentEnded("d".repeat(100), "finished"))
    assertEquals(80, long.command.length)
    assertTrue(long.command.endsWith("…"))
    assertEquals("Subagent first line finished", commandEndedWords(agentEnded("\nfirst line\nsecond line", "finished")).text)
  }

  @Test
  fun `Codex on 968d7598a3ed - a character that changes the direction of the text, or controls a terminal, is a space`() {
    // U+202E turns the text after it. With it in the description, the state and the time would read backwards.
    val turned = commandEndedWords(agentEnded("ok\u202Edehsinif", "failed", null, 41))
    assertEquals("Subagent ok dehsinif failed · 41s", turned.text)
    for (c in listOf('\u202A', '\u202B', '\u202C', '\u202D', '\u202E', '\u2066', '\u2067', '\u2068', '\u2069', '\u200E', '\u200F', '\u061C', '\u0080', '\u009B', '\u009F')) {
      assertEquals("a b", commandEndedWords(agentEnded("a${c}b", "finished")).command, "U+%04X".format(c.code))
      assertEquals("a b", commandEndedWords(ended("a${c}b", "finished")).command, "U+%04X".format(c.code))
    }
    // Letters of each script stay.
    assertEquals("Prüfe die Übersetzung שלום", commandEndedWords(agentEnded("Prüfe die Übersetzung שלום", "finished")).command)
  }

  @Test
  fun `a time and an exit code that are not known are left out`() {
    assertEquals("Command x ended with its session", commandEndedWords(ended("x", "gone")).text)
    assertEquals("Command x finished · 5s", commandEndedWords(ended("x", "finished", null, 5)).text)
    assertEquals("Command x finished", commandEndedWords(ended("x", "finished")).text)
    assertEquals("Command x failed · 41s", commandEndedWords(ended("x", "failed", null, 41)).text)
    assertEquals("Command x failed (exit 137)", commandEndedWords(ended("x", "failed", 137)).text)
    // A stop and a lost session have no exit code to show.
    assertEquals("Command x was stopped", commandEndedWords(ended("x", "stopped", 143)).text)
    assertEquals("Command x ended with its session", commandEndedWords(ended("x", "gone", 1)).text)
  }

  @Test
  fun `a long command is cut at 80 characters`() {
    val words = commandEndedWords(ended("y".repeat(100), "finished", 0, 5))
    assertEquals(80, words.command.length)
    assertEquals("y".repeat(79) + "…", words.command)
    assertEquals("y".repeat(80), commandEndedWords(ended("y".repeat(80), "finished")).command)
    // The notice is one line: only the first line of a command is in it.
    assertEquals("npm run build", commandEndedWords(ended("npm run build\n&& echo done", "finished")).command)
  }

  @Test
  fun `a state word that this build does not know reads as ended with its session`() {
    assertEquals("Command x ended with its session · 5s", commandEndedWords(ended("x", "paused", 0, 5)).text)
    assertFalse(commandEndedWords(ended("x", "paused")).failed)
    // A notice is never written for a running command. Its word reads as running would be wrong: it reads as gone.
    assertEquals("Command x ended with its session", commandEndedWords(ended("x", "running")).text)
  }

  @Test
  fun `Codex on abfee0c9121d - a character that breaks a line or controls a terminal is a space in the notice`() {
    assertEquals("Command echo a b c d finished", commandEndedWords(ended("echo a\u2028b\u2029c\u0085d", "finished")).text)
    assertEquals("Command echo a b finished", commandEndedWords(ended("echo a\u001Bb\u007F", "finished")).text)
    assertEquals("Command a b finished", commandEndedWords(ended("a\tb", "finished")).text)
  }
}
