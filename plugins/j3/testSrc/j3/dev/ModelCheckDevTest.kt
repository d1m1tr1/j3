package j3.dev

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ModelCheckDevTest {
  @Test
  fun `changed paths are listed by name relative to the home`() {
    val before = mapOf("models_cache.json" to (10L to 100L), "config.toml" to (5L to 50L), "log/codex.log" to (7L to 70L), "old.txt" to (1L to 1L))
    val after = mapOf("models_cache.json" to (10L to 200L), "config.toml" to (5L to 50L), "log/codex.log" to (9L to 70L), "state_5.sqlite" to (3L to 300L))
    assertEquals(listOf("log/codex.log", "models_cache.json", "state_5.sqlite"), changedPaths(before, after))
    assertEquals(emptyList<String>(), changedPaths(before, before))
  }

  @Test
  fun `new session files are counted apart`() {
    val before = mapOf("sessions/2026/12/14/rollout-a.jsonl" to (1L to 1L), "models_cache.json" to (1L to 1L))
    val after = before + mapOf(
      "sessions/2026/12/14/rollout-a.jsonl" to (2L to 2L), // changed, not new
      "sessions/2026/12/15/rollout-b.jsonl" to (1L to 3L),
      "archived_sessions/rollout-c.jsonl" to (1L to 3L),
      "sessions_index.jsonl" to (1L to 3L), // not under sessions/
      "models_cache.json" to (2L to 2L),
    )
    assertEquals(2, newSessionFiles(before, after))
    assertEquals(0, newSessionFiles(before, before))
  }

  @Test
  fun `the hooks settings file is the one the proof needs`() {
    assertEquals("""{"hooks":{"SessionStart":[{"hooks":[{"type":"command","command":"touch /tmp/j3-51-hook-ran"}]}]}}""", MODEL_CHECK_HOOKS_SETTINGS)
    assertEquals("/tmp/j3-51-hook-ran", MODEL_CHECK_HOOK_MARKER)
  }

  @Test
  fun `the command is read with its two words`() {
    assertEquals(ModelCheckRealArgs("codex", hooksKept = false, hooksFolder = false), modelCheckRealArgs("codex"))
    assertEquals(ModelCheckRealArgs("claude", hooksKept = true, hooksFolder = true), modelCheckRealArgs("claude folder=hooks hooks=kept"))
    assertEquals(ModelCheckRealArgs("claude", hooksKept = false, hooksFolder = true), modelCheckRealArgs(" claude  folder=hooks "))
    assertNull(modelCheckRealArgs(""))
    assertEquals(ModelCheckRealArgs("antigravity", hooksKept = false, hooksFolder = false), modelCheckRealArgs(" antigravity "))
    // Antigravity runs no hooks and has no hooks folder: the two words are not for it.
    assertNull(modelCheckRealArgs("antigravity hooks=kept"))
    assertNull(modelCheckRealArgs("antigravity folder=hooks"))
    assertNull(modelCheckRealArgs("gemini"))
    assertNull(modelCheckRealArgs("claude hooks=off"))
  }

  @Test
  fun `it does not run in the user's home`() {
    val same: (String) -> String = { it }
    assertEquals("the j3 home is the user's .j3", devOnlyProblem("model-check-real codex", "/Users/u/.j3", "/Users/u", same))
    assertNotNull(devOnlyProblem("model-check-real claude", null, "/Users/u", same))
    assertNull(devOnlyProblem("model-check-real codex", "/Users/u/.j3-dev", "/Users/u", same))
    // Two ways of 20 s each, their closes and the looks do not fit in the minute of a dev command.
    assertEquals(120_000L, devLimitMs("model-check-real codex"))
  }

  @Test
  fun `the project entry of Claude Code is named after the folder`() {
    assertEquals("-Users-u--j3-dev-model-check-hooks", claudeProjectEntryName("/Users/u/.j3-dev/model-check-hooks"))
    assertEquals("new", projectEntryWord(before = false, after = true))
    assertEquals("was-there", projectEntryWord(before = true, after = true))
    assertEquals("was-there", projectEntryWord(before = true, after = false))
    assertEquals("none", projectEntryWord(before = false, after = false))
  }

  @Test
  fun `every changed path is named, over lines that fit the cut of the log`() {
    val names = (1..40).map { "sessions/2026/12/15/rollout-2026-12-15T10-00-$it-0199aaaa-bbbb-cccc-dddd-eeeeffff0000.jsonl" }
    val lines = changedLines(names, 200)
    assertTrue(lines.size > 1, "$lines")
    lines.forEach { assertTrue(it.length <= 230, it) }
    assertEquals(names, lines.flatMap { it.substringAfter(": ").split(", ") })
    assertEquals(listOf("codex changed 1/1: a, b"), changedLines(listOf("a", "b"), 200))
    assertEquals(emptyList<String>(), changedLines(emptyList(), 200))
    // A name longer than the room has a line of its own, whole.
    val long = "sessions/" + "x".repeat(250) + ".jsonl"
    val withLong = changedLines(listOf("a", long, "b"), 200)
    assertEquals(listOf("codex changed 1/3: a", "codex changed 2/3: $long", "codex changed 3/3: b"), withLong)
  }

  @Test
  fun `a home read that failed before or after makes the Codex line inconclusive`() {
    val before = HomeLook(mapOf("models_cache.json" to (1L to 1L)), unread = 0)
    val after = HomeLook(mapOf("models_cache.json" to (1L to 2L), "sessions/2026/12/15/r.jsonl" to (1L to 2L)), unread = 0)
    assertEquals("codex sessions=new:1 gone=0 unread=0 changed=2", codexSummary(before, after))
    // A sessions folder that could not be read before can look new after: no count is given.
    assertEquals("codex inconclusive unreadBefore=1 unreadAfter=0 changed=2", codexSummary(HomeLook(before.files, unread = 1), after))
    assertEquals("codex inconclusive unreadBefore=0 unreadAfter=3 changed=2", codexSummary(before, HomeLook(after.files, unread = 3)))
  }

  @Test
  fun `the hooks settings are written in the hooks folder only`(@TempDir temp: Path) {
    val folder = Files.createDirectories(temp.resolve("model-check-hooks"))
    assertNull(writeHooksSettings(folder))
    assertEquals(MODEL_CHECK_HOOKS_SETTINGS, Files.readString(folder.resolve(".claude/settings.json")))
    // Written again over the file of the last run.
    assertNull(writeHooksSettings(folder))
    assertEquals(MODEL_CHECK_HOOKS_SETTINGS, Files.readString(folder.resolve(".claude/settings.json")))
  }

  @Test
  fun `a linked claude folder is refused and nothing is written outside`(@TempDir temp: Path) {
    val outside = Files.createDirectories(temp.resolve("outside"))
    val folder = Files.createDirectories(temp.resolve("model-check-hooks"))
    Files.createSymbolicLink(folder.resolve(".claude"), outside)
    assertNotNull(writeHooksSettings(folder))
    assertEquals(emptyList<Path>(), Files.list(outside).use { it.toList() })
  }

  @Test
  fun `a linked settings file is refused and nothing is written outside`(@TempDir temp: Path) {
    val target = Files.writeString(Files.createDirectories(temp.resolve("outside")).resolve("settings.json"), "theirs")
    val folder = Files.createDirectories(temp.resolve("model-check-hooks"))
    Files.createSymbolicLink(Files.createDirectories(folder.resolve(".claude")).resolve("settings.json"), target)
    assertNotNull(writeHooksSettings(folder))
    assertEquals("theirs", Files.readString(target))
    assertTrue(Files.isSymbolicLink(folder.resolve(".claude/settings.json")))
  }

  @Test
  fun `a link at the name of the temporary file is not written through`(@TempDir temp: Path) {
    val target = Files.writeString(Files.createDirectories(temp.resolve("outside")).resolve("target.json"), "theirs")
    val folder = Files.createDirectories(temp.resolve("model-check-hooks"))
    Files.createSymbolicLink(Files.createDirectories(folder.resolve(".claude")).resolve("settings-fixed.json"), target)
    val said = writeHooksSettings(folder, tempName = "settings-fixed.json")
    assertNotNull(said)
    assertTrue(said!!.contains("nothing was written"), said)
    assertEquals("theirs", Files.readString(target))
    assertTrue(Files.notExists(folder.resolve(".claude/settings.json")))
  }

  @Test
  fun `the conversation lists are compared by count and digest only`() {
    val before = "Fix the parser\tabc-123\nPlan the release\tdef-456\n"
    assertEquals("conversations before=2 after=2 same=true", conversationsLine(before, before))
    // The order of the lines does not count, and blank lines are no conversations.
    assertEquals("conversations before=2 after=2 same=true", conversationsLine(before, "\nPlan the release\tdef-456\nFix the parser\tabc-123\n\n"))
    val after = before + "Secret title\tghi-789\n"
    val line = conversationsLine(before, after)
    assertEquals("conversations before=2 after=3 same=false", line)
    // A changed line with the same count is not the same.
    assertEquals("conversations before=2 after=2 same=false", conversationsLine(before, "Fix the parser\tabc-123\nPlan the release\tdef-457\n"))
    for (word in listOf("Fix", "parser", "abc", "Plan", "def", "Secret", "ghi")) assertTrue(word !in line, line)
    // A list that could not be read before or after is not known: no count, no `same`.
    assertEquals("conversations unknown", conversationsLine(null, after))
    assertEquals("conversations unknown", conversationsLine(before, null))
    assertEquals("conversations before=0 after=0 same=true", conversationsLine("", "\n"))
  }
}
