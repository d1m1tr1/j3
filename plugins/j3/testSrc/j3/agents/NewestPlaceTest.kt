package j3.agents

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NewestPlaceTest {
  private val mac = Machine("darwin", "arm64")
  private fun place(agentId: String, install: Install?, channel: Channel?, installed: String? = null, machine: Machine? = mac) = placeOf(agentId, install, channel, installed, machine)

  @Test
  fun `each way of each agent has its address`() {
    val npm = "registry.npmjs.org"
    val brew = "formulae.brew.sh"
    val vendor = Install(InstallWay.VENDOR)
    for ((id, install, place) in listOf(
      Triple("codex", vendor, Place("https://releases.openai.com/codex/channels/latest", "releases.openai.com", AnswerKind.JSON_TAG, null)),
      Triple("gemini", Install(InstallWay.NPM, "@google/gemini-cli"), Place("https://registry.npmjs.org/@google/gemini-cli/latest", npm, AnswerKind.JSON_VERSION, null)),
      Triple("gemini", Install(InstallWay.HOMEBREW, "gemini-cli", formula = true), Place("https://formulae.brew.sh/api/formula/gemini-cli.json", brew, AnswerKind.JSON_FORMULA, null)),
      // Two packages, each with its own address.
      Triple("opencode", Install(InstallWay.NPM, "@opencode/cli"), Place("https://registry.npmjs.org/@opencode/cli/latest", npm, AnswerKind.JSON_VERSION, null)),
      Triple("opencode", Install(InstallWay.NPM, "opencode-ai"), Place("https://registry.npmjs.org/opencode-ai/latest", npm, AnswerKind.JSON_VERSION, null)),
      Triple("opencode", Install(InstallWay.HOMEBREW, "opencode", formula = true), Place("https://formulae.brew.sh/api/formula/opencode.json", brew, AnswerKind.JSON_FORMULA, null)),
      Triple("copilot", Install(InstallWay.NPM, "@github/copilot"), Place("https://registry.npmjs.org/@github/copilot/latest", npm, AnswerKind.JSON_VERSION, null)),
      Triple("copilot", Install(InstallWay.HOMEBREW, "copilot-cli"), Place("https://formulae.brew.sh/api/cask/copilot-cli.json", brew, AnswerKind.JSON_VERSION, null)),
      Triple("antigravity", Install(InstallWay.HOMEBREW, "antigravity-cli"), Place("https://formulae.brew.sh/api/cask/antigravity-cli.json", brew, AnswerKind.JSON_VERSION, null)),
    )) assertEquals(place, place(id, install, null))
    // A cask is no formula of the same name, and an agent has only its own.
    assertNull(place("gemini", Install(InstallWay.HOMEBREW, "gemini-cli"), null))
    assertNull(place("copilot", Install(InstallWay.HOMEBREW, "copilot-cli", formula = true), null))
    assertNull(place("copilot", vendor, null))
    assertNull(place("claude", vendor, Channel.LATEST))
  }

  @Test
  fun `OpenCode 1 from the installer has no place, OpenCode 2 has, and one whose version is not known has none`() {
    val vendor = Install(InstallWay.VENDOR)
    for (version in listOf("2.6.7", "v2.0.0", "10.1")) {
      assertEquals(Place("https://opencode.ai/update/api/latest/cli/npm", "opencode.ai", AnswerKind.JSON_VERSION, null), place("opencode", vendor, null, version), version)
    }
    for (version in listOf("1.17.9", "0.3", null, "", "two", "2x")) assertNull(place("opencode", vendor, null, version), "$version")
  }

  @Test
  fun `Antigravity's place is one for each kind of computer`() {
    val vendor = Install(InstallWay.VENDOR)
    fun address(system: String, processor: String) = place("antigravity", vendor, null, machine = machineOf(system, processor))?.address
    val top = "https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests"
    assertEquals("$top/darwin_arm64.json", address("Mac OS X", "aarch64"))
    assertEquals("$top/darwin_amd64.json", address("Mac OS X", "x86_64"))
    assertEquals("$top/linux_amd64.json", address("Linux", "amd64"))
    for ((system, processor) in listOf("Windows 11" to "amd64", "Linux" to "riscv64", "FreeBSD" to "amd64", "" to "")) assertNull(address(system, processor), "$system $processor")
  }

  @Test
  fun `the version of a formula and of a tag`() {
    assertEquals("0.74.1", versionOfAnswer("""{"name":"gemini-cli","version":"9.9.9","versions":{"stable":"0.74.1","head":"HEAD","bottle":true}}""", AnswerKind.JSON_FORMULA))
    for (body in listOf("{}", """{"versions":{}}""", """{"versions":"0.74.1"}""", """{"versions":{"stable":null}}""", """{"version":"0.74.1"}""", "<html></html>", "")) assertNull(versionOfAnswer(body, AnswerKind.JSON_FORMULA), body)
    fun tag(tag: String) = versionOfAnswer("""{"tag_name":"$tag"}""", AnswerKind.JSON_TAG)
    assertEquals("0.180.0", tag("rust-v0.180.0"))
    for (other in listOf("codex-v1", "rust-v0.180.0-alpha.1", "rust-v0.180.0b", "rust-v", "rust-v1", "v0.180.0", "0.180.0", " rust-v0.180.0", "rust-v0.180.0\\n", "rust-v1234567.1.1")) assertNull(tag(other), other)
    for (body in listOf("{}", """{"tag_name":180}""", "rust-v0.180.0")) assertNull(versionOfAnswer(body, AnswerKind.JSON_TAG), body)
  }

  @Test
  fun `Antigravity's answer names a download, and only the version is read`() {
    val body = """{"version":"1.6.3","url":"https://storage.example/agy-9.9.9.tar.gz","sha512":"00","releaseDate":"2026-12-20"}"""
    assertEquals("1.6.3", versionOfAnswer(body, AnswerKind.JSON_VERSION))
    assertEquals("1.6.3", versionOfAnswer("""{"token":"antigravity-cli","version":"1.6.3,6436119837573120"}""", AnswerKind.JSON_VERSION))
    assertNull(versionOfAnswer("""{"url":"https://storage.example/agy-9.9.9.tar.gz"}""", AnswerKind.JSON_VERSION))
  }

  @Test
  fun `an answer of 58 KB is read`() {
    val assets = (1..400).joinToString(",") { """{"name":"codex-$it.tar.gz","url":"https://releases.example/${"x".repeat(100)}/$it"}""" }
    val body = """{"assets":[$assets],"tag_name":"rust-v0.180.0"}"""
    assertTrue(body.length > 58_000)
    assertEquals("0.180.0", versionOfAnswer(body, AnswerKind.JSON_TAG))
  }
  @Test
  fun `Claude's own installer is asked on its channel`() {
    val installer = Install(InstallWay.CLAUDE_INSTALLER)
    assertEquals(Place("https://downloads.claude.ai/claude-code-releases/latest", "downloads.claude.ai", AnswerKind.PLAIN, Channel.LATEST), place("claude", installer, Channel.LATEST))
    assertEquals(Place("https://downloads.claude.ai/claude-code-releases/stable", "downloads.claude.ai", AnswerKind.PLAIN, Channel.STABLE), place("claude", installer, Channel.STABLE))
    assertNull(place("claude", installer, null))
    assertNull(place("codex", installer, Channel.LATEST))
  }

  @Test
  fun `Homebrew and npm have no channel`() {
    for (channel in listOf(Channel.LATEST, Channel.STABLE, null)) {
      assertEquals(Place("https://formulae.brew.sh/api/cask/claude-code.json", "formulae.brew.sh", AnswerKind.JSON_VERSION, null), place("claude", Install(InstallWay.HOMEBREW, "claude-code"), channel))
      assertEquals("https://formulae.brew.sh/api/cask/claude-code@latest.json", place("claude", Install(InstallWay.HOMEBREW, "claude-code@latest"), channel)?.address)
      assertEquals(Place("https://registry.npmjs.org/@anthropic-ai/claude-code/latest", "registry.npmjs.org", AnswerKind.JSON_VERSION, null), place("claude", Install(InstallWay.NPM, "@anthropic-ai/claude-code"), channel))
    }
    assertEquals("https://registry.npmjs.org/@openai/codex/latest", place("codex", Install(InstallWay.NPM, "@openai/codex"), null)?.address)
    assertEquals("https://formulae.brew.sh/api/cask/codex.json", place("codex", Install(InstallWay.HOMEBREW, "codex"), null)?.address)
  }

  @Test
  fun `no place without an install, for another agent, or for a name j3 does not know`() {
    assertNull(place("codex", null, null))
    assertNull(place("antigravity", Install(InstallWay.NPM, "@anthropic-ai/claude-code"), Channel.LATEST))
    assertNull(place("antigravity", null, null))
    assertNull(place("codex", Install(InstallWay.NPM, "@anthropic-ai/claude-code"), null))
    assertNull(place("claude", Install(InstallWay.HOMEBREW, "../../evil"), null))
    assertNull(place("claude", Install(InstallWay.NPM, null), null))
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
    assertEquals(listOf("downloads.claude.ai", "releases.openai.com", "opencode.ai", "registry.npmjs.org", "formulae.brew.sh"), NEWEST_HOSTS)
  }
}
