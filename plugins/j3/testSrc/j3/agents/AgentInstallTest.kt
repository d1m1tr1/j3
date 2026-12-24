package j3.agents

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class AgentInstallTest {
  private val home = "/Users/me"

  private fun mac(agentId: String, path: String, brewPrefix: String? = null) = installOf(agentId, path, home, brewPrefix, windows = false)

  @Test
  fun `Claude's own installer is known by its versions folder`() {
    assertEquals(Install(InstallWay.CLAUDE_INSTALLER), mac("claude", "/Users/me/.local/share/claude/versions/2.1.345"))
    assertEquals(Install(InstallWay.CLAUDE_INSTALLER), installOf("claude", "/Users/me/.local/share/claude/versions/2.1.345", "/Users/me/", brewPrefix = null, windows = false))
  }

  @Test
  fun `a near miss of the installer's folder is not known`() {
    assertNull(mac("claude", "/Users/me/.local/share/claude/versionsX/2.1.345"))
    assertNull(mac("claude", "/Users/me/.local/share/claude/versions"))
    assertNull(mac("claude", "/a/.local/share/claude/versions/2.1.345"))
    assertNull(mac("claude", "/Users/other/.local/share/claude/versions/2.1.345"))
    assertNull(mac("claude", "/Users/meX/.local/share/claude/versions/2.1.345"))
    assertNull(mac("claude", "/Users/me/.local/share/claude/versions/../../../bin/claude"))
  }

  @Test
  fun `only Claude comes from Claude's installer`() {
    assertNull(mac("codex", "/Users/me/.local/share/claude/versions/2.1.345"))
  }

  @Test
  fun `Homebrew casks are known by their Caskroom folder`() {
    assertEquals(Install(InstallWay.HOMEBREW, "claude-code"), mac("claude", "/opt/homebrew/Caskroom/claude-code/2.1.332/claude"))
    assertEquals(Install(InstallWay.HOMEBREW, "claude-code@latest"), mac("claude", "/usr/local/Caskroom/claude-code@latest/2.1.345/claude"))
    assertEquals(Install(InstallWay.HOMEBREW, "codex"), mac("codex", "/opt/homebrew/Caskroom/codex/0.177.1/codex-aarch64-apple-darwin"))
    assertEquals(Install(InstallWay.HOMEBREW, "codex"), mac("codex", "/home/linuxbrew/.linuxbrew/Caskroom/codex/0.1/codex", brewPrefix = "/home/linuxbrew/.linuxbrew"))
  }

  @Test
  fun `a near miss of a cask is not known`() {
    assertNull(mac("claude", "/opt/homebrew/Caskroom/claude-code-old/2.1.332/claude"))
    assertNull(mac("codex", "/opt/homebrew/Cellar/codex/0.177.1/bin/codex"))
    assertNull(mac("codex", "/opt/homebrew/Cellar/codex/0.177.1/lib/node_modules/@openai/codex/bin/codex.js"))
    assertNull(mac("claude", "/usr/local/Cellar/claude-code/2.1.3/libexec/lib/node_modules/@anthropic-ai/claude-code/cli.js"))
    assertNull(mac("codex", "/opt/homebrew/Caskroom/claude-code/2.1.332/claude"))
    assertNull(mac("claude", "/opt/homebrew/Caskroom/codex/0.1/codex"))
    assertNull(mac("claude", "/elsewhere/Caskroom/claude-code/2.1.332/claude"))
    assertNull(mac("claude", "/opt/homebrew/Caskroom/claude-code"))
  }

  @Test
  fun `npm packages are known by their node_modules folder`() {
    assertEquals(Install(InstallWay.NPM, "@anthropic-ai/claude-code"), mac("claude", "/usr/local/lib/node_modules/@anthropic-ai/claude-code/cli.js"))
    assertEquals(Install(InstallWay.NPM, "@openai/codex"), mac("codex", "/Users/me/.nvm/versions/node/v22.1.0/lib/node_modules/@openai/codex/bin/codex.js"))
  }

  @Test
  fun `a near miss of an npm package is not known`() {
    assertNull(mac("codex", "/usr/local/lib/node_modules/@openai/codex-other/bin/codex.js"))
    assertNull(mac("claude", "/usr/local/lib/node_modules/@openai/codex/bin/codex.js"))
    assertNull(mac("codex", "/usr/local/node_modules/@openai/codex/bin/codex.js"))
    assertNull(mac("claude", "/Users/me/Library/pnpm/global/5/node_modules/.pnpm/@anthropic-ai+claude-code@2.1.3/node_modules/@anthropic-ai/claude-code/cli.js"))
    assertNull(mac("claude", "/Users/me/x/.pnpm/lib/node_modules/@anthropic-ai/claude-code/cli.js"))
    assertNull(mac("claude", "/Users/me/.bun/install/global/lib/node_modules/@anthropic-ai/claude-code/cli.js"))
    assertNull(mac("claude", "/Users/me/.volta/tools/image/packages/@anthropic-ai/claude-code/lib/node_modules/@anthropic-ai/claude-code/cli.js"))
  }

  @Test
  fun `Codex by its own installer and other agents are not known`() {
    assertNull(mac("codex", "/Users/me/.codex/bin/codex"))
    assertNull(mac("codex", "/usr/local/bin/codex"))
    assertNull(mac("antigravity", "/Users/me/.local/share/claude/versions/1.0"))
    assertNull(mac("antigravity", "/usr/local/lib/node_modules/@anthropic-ai/claude-code/cli.js"))
    assertNull(mac("antigravity", "/opt/homebrew/Caskroom/codex/1/codex"))
    assertNull(mac("claude", ""))
    assertNull(mac("claude", "relative/lib/node_modules/@anthropic-ai/claude-code/cli.js"))
  }

  @Test
  fun `Windows paths are read with back slashes`() {
    val home = "C:\\Users\\me"
    assertEquals(Install(InstallWay.NPM, "@anthropic-ai/claude-code"),
                 installOf("claude", "C:\\Users\\me\\AppData\\Roaming\\npm\\node_modules\\@anthropic-ai\\claude-code\\cli.js", home, brewPrefix = null, windows = true))
    assertEquals(Install(InstallWay.CLAUDE_INSTALLER), installOf("claude", "C:\\Users\\me\\.local\\share\\claude\\versions\\2.1.345", home, brewPrefix = null, windows = true))
    assertNull(installOf("claude", "C:\\Users\\me\\AppData\\Roaming\\npm\\node_modules\\@anthropic-ai\\claude-code-x\\cli.js", home, brewPrefix = null, windows = true))
    assertNull(installOf("codex", "C:\\Program Files\\Caskroom\\codex\\1\\codex.exe", home, brewPrefix = null, windows = true))
  }

  @Test
  fun `the words of each way`() {
    assertEquals("Installed by its own installer", installWords(Install(InstallWay.CLAUDE_INSTALLER)))
    assertEquals("Installed with npm", installWords(Install(InstallWay.NPM, "@openai/codex")))
    assertEquals("Installed with Homebrew", installWords(Install(InstallWay.HOMEBREW, "codex")))
  }

  @Test
  fun `the real program follows each link`(@TempDir dir: Path) {
    val file = Files.writeString(dir.resolve("claude-2.1.345"), "#!/bin/sh\n")
    val first = Files.createSymbolicLink(dir.resolve("first"), file)
    val second = Files.createSymbolicLink(dir.resolve("second"), first)
    assertEquals(file.toRealPath().toString(), realProgram(second.toString()))
    assertEquals(file.toRealPath().toString(), realProgram(file.toString()))
  }

  @Test
  fun `a link that leads nowhere has no real program`(@TempDir dir: Path) {
    val link = Files.createSymbolicLink(dir.resolve("gone"), dir.resolve("nothing"))
    assertNull(realProgram(link.toString()))
    assertNull(realProgram(dir.toString()))
    assertNull(realProgram(""))
  }
}
