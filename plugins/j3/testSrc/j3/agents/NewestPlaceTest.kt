package j3.agents

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class NewestPlaceTest {
  @Test
  fun `Claude's own installer is asked on its channel`() {
    val installer = Install(InstallWay.CLAUDE_INSTALLER)
    assertEquals(Place("https://downloads.claude.ai/claude-code-releases/latest", "downloads.claude.ai", AnswerKind.PLAIN, Channel.LATEST), placeOf("claude", installer, Channel.LATEST))
    assertEquals(Place("https://downloads.claude.ai/claude-code-releases/stable", "downloads.claude.ai", AnswerKind.PLAIN, Channel.STABLE), placeOf("claude", installer, Channel.STABLE))
    assertNull(placeOf("claude", installer, null))
    assertNull(placeOf("codex", installer, Channel.LATEST))
  }

  @Test
  fun `Homebrew and npm have no channel`() {
    for (channel in listOf(Channel.LATEST, Channel.STABLE, null)) {
      assertEquals(Place("https://formulae.brew.sh/api/cask/claude-code.json", "formulae.brew.sh", AnswerKind.JSON_VERSION, null), placeOf("claude", Install(InstallWay.HOMEBREW, "claude-code"), channel))
      assertEquals("https://formulae.brew.sh/api/cask/claude-code@latest.json", placeOf("claude", Install(InstallWay.HOMEBREW, "claude-code@latest"), channel)?.address)
      assertEquals(Place("https://registry.npmjs.org/@anthropic-ai/claude-code/latest", "registry.npmjs.org", AnswerKind.JSON_VERSION, null), placeOf("claude", Install(InstallWay.NPM, "@anthropic-ai/claude-code"), channel))
    }
    assertEquals("https://registry.npmjs.org/@openai/codex/latest", placeOf("codex", Install(InstallWay.NPM, "@openai/codex"), null)?.address)
    assertEquals("https://formulae.brew.sh/api/cask/codex.json", placeOf("codex", Install(InstallWay.HOMEBREW, "codex"), null)?.address)
  }

  @Test
  fun `no place without an install, for another agent, or for a name j3 does not know`() {
    assertNull(placeOf("codex", null, null))
    assertNull(placeOf("antigravity", Install(InstallWay.NPM, "@anthropic-ai/claude-code"), Channel.LATEST))
    assertNull(placeOf("antigravity", null, null))
    assertNull(placeOf("codex", Install(InstallWay.NPM, "@anthropic-ai/claude-code"), null))
    assertNull(placeOf("claude", Install(InstallWay.HOMEBREW, "../../evil"), null))
    assertNull(placeOf("claude", Install(InstallWay.NPM, null), null))
  }

  @Test
  fun `the version of a plain answer is its first line`() {
    assertEquals("2.1.345", versionOfAnswer("2.1.345\n", AnswerKind.PLAIN))
    assertEquals("2.1.345", versionOfAnswer("2.1.345\r\n2.1.344", AnswerKind.PLAIN))
    assertNull(versionOfAnswer("", AnswerKind.PLAIN))
    assertNull(versionOfAnswer("<!doctype html><html><body>2.1.345</body></html>", AnswerKind.PLAIN))
    assertNull(versionOfAnswer("123456.123456.123456.123456-abcdefghijkl.1", AnswerKind.PLAIN))
    assertEquals("123456.123456.123456.123456-abcdefghijk", versionOfAnswer("123456.123456.123456.123456-abcdefghijk", AnswerKind.PLAIN))
  }

  @Test
  fun `the version of a JSON answer is its version field`() {
    assertEquals("0.177.1", versionOfAnswer("""{"version":"0.177.1"}""", AnswerKind.JSON_VERSION))
    assertEquals("2.1.332", versionOfAnswer("""{"name":"claude-code","version":"2.1.332,a1b2"}""", AnswerKind.JSON_VERSION))
    assertNull(versionOfAnswer("""{"version":5}""", AnswerKind.JSON_VERSION))
    assertNull(versionOfAnswer("""{"version":"2.1""", AnswerKind.JSON_VERSION))
    assertNull(versionOfAnswer("2.1.345", AnswerKind.JSON_VERSION))
    assertNull(versionOfAnswer("""{"version":"123456.123456.123456.123456-abcdefghijkl.1"}""", AnswerKind.JSON_VERSION))
  }

  @Test
  fun `the hosts under the switch`() {
    assertEquals(listOf("downloads.claude.ai", "registry.npmjs.org", "formulae.brew.sh"), NEWEST_HOSTS)
  }
}
