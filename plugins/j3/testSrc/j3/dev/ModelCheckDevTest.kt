package j3.dev

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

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
    assertNull(modelCheckRealArgs("antigravity"))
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
  fun `a long list of names is cut, and says how many more`() {
    assertEquals("[]", cappedNames(emptyList(), 40))
    assertEquals("[a, b]", cappedNames(listOf("a", "b"), 40))
    val names = (1..20).map { "log/file-$it.txt" }
    val cut = cappedNames(names, 60)
    assertTrue(cut.length <= 60 + " +20 more".length, cut)
    assertTrue(Regex("""^\[.*] \+\d+ more$""").matches(cut), cut)
    val shown = cut.substringAfter('[').substringBefore(']').split(", ").size
    assertTrue(cut.endsWith("] +${20 - shown} more"), cut)
    // A single name longer than the room is still named, cut.
    assertEquals("[aaaaaaaaa…] +1 more", cappedNames(listOf("a".repeat(30), "b"), 10))
  }
}
