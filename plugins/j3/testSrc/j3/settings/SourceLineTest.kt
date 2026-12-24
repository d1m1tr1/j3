package j3.settings

import j3.agents.AnswerKind
import j3.agents.Channel
import j3.agents.ClaudeUpdates
import j3.agents.Found
import j3.agents.Install
import j3.agents.InstallWay
import j3.agents.Place
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SourceLineTest {
  private val home = "/Users/u"
  private val now = 10_000_000L
  private val twoMin = now - 2 * 60_000
  private val npm = Place("https://registry.npmjs.org/@openai/codex/latest", "registry.npmjs.org", AnswerKind.JSON_VERSION, null)
  private val latest = Place("https://downloads.claude.ai/claude-code-releases/latest", "downloads.claude.ai", AnswerKind.PLAIN, Channel.LATEST)
  private val stable = latest.copy(address = "https://downloads.claude.ai/claude-code-releases/stable", channel = Channel.STABLE)
  private fun claude(channel: Channel? = Channel.LATEST, from: Found? = null, off: Found? = null, unreadable: List<String> = emptyList()) =
    ClaudeUpdates(channel, from, null, null, off, null, false, unreadable)

  private fun line(newest: Newest?, on: Boolean = true) = sourceLine(newest, on, now, home)

  @Test
  fun `npm - how, where and when`() {
    assertEquals(
      SourceLine("Installed with npm · newest version from ", "registry.npmjs.org", npm.address, " · checked 2m ago"),
      line(Newest(npm, Install(InstallWay.NPM, "@openai/codex"), "0.177.1", false, twoMin, null)),
    )
  }

  @Test
  fun `Claude on stable names the channel and its file, with the home as a tilde`() {
    val file = "/Library/Application Support/ClaudeCode/managed-settings.json"
    assertEquals(
      SourceLine("Installed by its own installer · stable channel, from $file · version from ", "downloads.claude.ai", stable.address, " · checked 2m ago"),
      line(Newest(stable, Install(InstallWay.CLAUDE_INSTALLER), "2.1.341", false, twoMin, claude(Channel.STABLE, Found.File(file)))),
    )
    assertEquals(
      "Installed by its own installer · stable channel, from ~/.claude/settings.json · version from ",
      line(Newest(stable, Install(InstallWay.CLAUDE_INSTALLER), "2.1.341", false, twoMin, claude(Channel.STABLE, Found.File("/Users/u/.claude/settings.json"))))?.before,
    )
    // Latest by default: no file to name.
    assertEquals("Installed by its own installer · newest version from ", line(Newest(latest, Install(InstallWay.CLAUDE_INSTALLER), "2.1.345", false, twoMin, claude()))?.before)
  }

  @Test
  fun `no place, a failure, a strange answer and an unreadable file say so`() {
    assertEquals(SourceLine("j3 knows no public place that names the newest version", null, null, ""), line(Newest(null, null, null, false, null, null)))
    assertEquals(SourceLine("", "downloads.claude.ai", latest.address, " did not answer · checked 2m ago"),
                 line(Newest(latest, Install(InstallWay.CLAUDE_INSTALLER), null, true, twoMin, claude())))
    assertEquals(SourceLine("", "registry.npmjs.org", npm.address, " gave an answer j3 cannot read · checked 2m ago"),
                 line(Newest(npm, Install(InstallWay.NPM, "@openai/codex"), null, false, twoMin, null)))
    assertEquals(SourceLine("Installed by its own installer · j3 could not read ~/.claude/settings.json", null, null, ""),
                 line(Newest(null, Install(InstallWay.CLAUDE_INSTALLER), null, false, null, claude(null, unreadable = listOf("/Users/u/.claude/settings.json")))))
  }

  @Test
  fun `Antigravity's place is named in words, and its link is the whole address`() {
    val install = Install(InstallWay.VENDOR)
    val place = j3.agents.placeOf("antigravity", install, null, "1.5.32", j3.agents.Machine("darwin", "arm64"))!!
    assertEquals(SourceLine("Installed by its own installer · newest version from ", "Antigravity's update server", place.address, " · checked 2m ago"), line(Newest(place, install, "1.6.3", false, twoMin, null)))
    assertEquals(SourceLine("", "Antigravity's update server", place.address, " did not answer · checked 2m ago"), line(Newest(place, install, null, true, twoMin, null)))
    // The window of the update says it too.
    val facts = j3.agents.updateFacts("Antigravity", "/x/agy", home, "1.5.32", Newest(place, install, "1.6.3", false, twoMin, null)).toMap()
    assertEquals("1.5.32 → 1.6.3 · Antigravity's update server", facts["Version"])
    assertEquals(place.address, facts["Found at"])
  }

  @Test
  fun `no line with the switch off, before an answer, or with updates turned off`() {
    assertNull(line(Newest(npm, null, "1.0.0", false, twoMin, null), on = false))
    assertNull(line(null))
    assertNull(line(Newest(null, Install(InstallWay.CLAUDE_INSTALLER), null, false, null, claude(off = Found.Environment))))
  }

  @Test
  fun `a path with a line break is shown on one line`() {
    val odd = "/Users/u/.claude\nx/settings.json"
    assertEquals("Installed by its own installer · j3 could not read ~/.claude x/settings.json",
                 line(Newest(null, Install(InstallWay.CLAUDE_INSTALLER), null, false, null, claude(null, unreadable = listOf(odd))))?.before)
  }

  @Test
  fun `ago in words`() {
    assertEquals("just now", agoWords(0))
    assertEquals("just now", agoWords(59_000))
    assertEquals("1m ago", agoWords(60_000))
    assertEquals("59m ago", agoWords(59 * 60_000))
    assertEquals("2h ago", agoWords(2 * 60 * 60_000))
  }
}
