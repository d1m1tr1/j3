package j3.agents

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class AgentInstallTest {
  private val home = "/Users/me"

  private fun mac(agentId: String, path: String, brewPrefix: String? = null, codexHome: String? = null) = installOf(agentId, path, home, brewPrefix, windows = false, codexHome = codexHome)

  @Test
  fun `Claude's own installer is known by its versions folder`() {
    assertEquals(Install(InstallWay.CLAUDE_INSTALLER), mac("claude", "/Users/me/.local/share/claude/versions/2.1.345"))
    assertEquals(Install(InstallWay.CLAUDE_INSTALLER), installOf("claude", "/Users/me/.local/share/claude/versions/2.1.345", "/Users/me/", brewPrefix = null, windows = false, codexHome = null))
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
  fun `the makers' own installers are known by the files they write`() {
    val vendor = Install(InstallWay.VENDOR)
    assertEquals(vendor, mac("antigravity", "/Users/me/.local/bin/agy"))
    assertEquals(vendor, mac("opencode", "/Users/me/.opencode/bin/opencode"))
    assertEquals(vendor, mac("codex", "/Users/me/.codex/packages/standalone/releases/0.180.0-aarch64-apple-darwin/codex"))
    assertEquals(vendor, mac("codex", "/Users/me/.codex/packages/standalone/releases/0.180.0-aarch64-apple-darwin/bin/codex"))
    for ((id, path) in listOf(
      "antigravity" to "/usr/local/bin/agy", "antigravity" to "/Users/me/bin/agy", "antigravity" to "/Users/other/.local/bin/agy", "antigravity" to "/Users/me/.local/bin/agy2", "antigravity" to "/Users/me/.local/bin/agy/x",
      "opencode" to "/Users/me/.opencode/bin/opencode2", "opencode" to "/Users/me/.opencode/opencode", "opencode" to "/usr/local/bin/opencode",
      "codex" to "/Users/me/.codex/packages/standalone/releases/codex", "codex" to "/Users/me/.codex/packages/standalone/releases/0.180.0/", "codex" to "/Users/me/.codex/packages/standalone/codex",
      // Each installer is of its own agent.
      "claude" to "/Users/me/.local/bin/agy", "copilot" to "/Users/me/.local/bin/copilot", "codex" to "/Users/me/.opencode/bin/opencode",
    )) assertNull(mac(id, path), "$id $path")
  }

  @Test
  fun `Codex's folder is CODEX_HOME of the agent's environment`() {
    val path = "/Users/me/work/codex-home/packages/standalone/releases/0.180.0-x/codex"
    for (folder in listOf("/Users/me/work/codex-home", "/Users/me/work/codex-home/")) assertEquals(Install(InstallWay.VENDOR), mac("codex", path, codexHome = folder))
    for (folder in listOf(null, "", "/Users/me/work/codex", "/Users/me/work/codex-home-2", "work/codex-home")) assertNull(mac("codex", path, codexHome = folder), "$folder")
    // Then nothing is in the usual folder.
    assertNull(mac("codex", "/Users/me/.codex/packages/standalone/releases/0.180.0-x/codex", codexHome = "/Users/me/work/codex-home"))
  }

  @Test
  fun `the casks, formulas and packages of the other agents`() {
    val lib = "/opt/homebrew/lib/node_modules"
    for ((id, path, install) in listOf(
      Triple("gemini", "$lib/@google/gemini-cli/dist/index.js", Install(InstallWay.NPM, "@google/gemini-cli")),
      Triple("gemini", "/opt/homebrew/Cellar/gemini-cli/0.74.1/libexec/lib/node_modules/@google/gemini-cli/dist/index.js", Install(InstallWay.HOMEBREW, "gemini-cli", formula = true)),
      Triple("opencode", "$lib/@opencode/cli/bin/opencode", Install(InstallWay.NPM, "@opencode/cli")),
      Triple("opencode", "$lib/opencode-ai/bin/opencode", Install(InstallWay.NPM, "opencode-ai")),
      Triple("opencode", "/usr/local/Cellar/opencode/1.4.2/bin/opencode", Install(InstallWay.HOMEBREW, "opencode", formula = true)),
      Triple("copilot", "$lib/@github/copilot/index.js", Install(InstallWay.NPM, "@github/copilot")),
      Triple("copilot", "/opt/homebrew/Caskroom/copilot-cli/1.0.72/copilot", Install(InstallWay.HOMEBREW, "copilot-cli")),
      Triple("antigravity", "/opt/homebrew/Caskroom/antigravity-cli/1.6.3,6436/agy", Install(InstallWay.HOMEBREW, "antigravity-cli")),
    )) assertEquals(install, mac(id, path), path)
    for ((id, path) in listOf(
      "gemini" to "$lib/@google/gemini-cli-core/index.js", "gemini" to "$lib/gemini-cli/index.js", "gemini" to "/opt/homebrew/Cellar/gemini/1/bin/gemini", "gemini" to "/opt/homebrew/Caskroom/gemini-cli/1/gemini",
      // The maker's own Homebrew list.
      "opencode" to "/opt/homebrew/Cellar/opencode-v2/2.6.7/bin/opencode", "opencode" to "$lib/@opencode/cli-darwin-arm64/bin/opencode", "opencode" to "$lib/opencode/bin/opencode",
      "copilot" to "$lib/@github/copilot-language-server/index.js", "copilot" to "/opt/homebrew/Cellar/copilot-cli/1/bin/copilot", "antigravity" to "/opt/homebrew/Caskroom/antigravity/1/agy",
      "gemini" to "/Users/me/.bun/install/global/lib/node_modules/@google/gemini-cli/dist/index.js", "opencode" to "/Users/me/Library/pnpm/global/5/lib/node_modules/opencode-ai/bin/opencode",
      "copilot" to "/Users/me/.volta/tools/image/packages/x/lib/node_modules/@github/copilot/index.js",
      "copilot" to "/opt/homebrew/Cellar/other/1/libexec/lib/node_modules/@github/copilot/index.js",
    )) assertNull(mac(id, path), path)
  }

  @Test
  fun `a path outside the known folders is not known`() {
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
                 installOf("claude", "C:\\Users\\me\\AppData\\Roaming\\npm\\node_modules\\@anthropic-ai\\claude-code\\cli.js", home, brewPrefix = null, windows = true, codexHome = null))
    assertEquals(Install(InstallWay.CLAUDE_INSTALLER), installOf("claude", "C:\\Users\\me\\.local\\share\\claude\\versions\\2.1.345", home, brewPrefix = null, windows = true, codexHome = null))
    assertNull(installOf("claude", "C:\\Users\\me\\AppData\\Roaming\\npm\\node_modules\\@anthropic-ai\\claude-code-x\\cli.js", home, brewPrefix = null, windows = true, codexHome = null))
    assertNull(installOf("codex", "C:\\Program Files\\Caskroom\\codex\\1\\codex.exe", home, brewPrefix = null, windows = true, codexHome = null))
  }

  @Test
  fun `Claude Code of WinGet is known by the folder of its package`() {
    val packages = "C:\\Users\\me\\AppData\\Local\\Microsoft\\WinGet\\Packages"
    fun windows(id: String, path: String, windows: Boolean = true) = installOf(id, path, "C:\\Users\\me", brewPrefix = null, windows = windows, codexHome = null)
    assertEquals(Install(InstallWay.WINGET), windows("claude", "$packages\\Anthropic.ClaudeCode_Microsoft.Winget.Source_8wekyb3d8bbwe\\claude.exe"))
    assertNull(windows("claude", "$packages\\Anthropic.Claude_x\\claude.exe"))
    assertNull(windows("codex", "$packages\\Anthropic.ClaudeCode_x\\codex.exe"))
    assertNull(windows("claude", "/Microsoft/WinGet/Packages/Anthropic.ClaudeCode_x/claude", windows = false))
  }

  @Test
  fun `the words of each way`() {
    assertEquals("Installed with WinGet", installWords(Install(InstallWay.WINGET)))
    assertEquals("Installed by its own installer", installWords(Install(InstallWay.CLAUDE_INSTALLER)))
    assertEquals("Installed by its own installer", installWords(Install(InstallWay.VENDOR)))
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
