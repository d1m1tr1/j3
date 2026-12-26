package j3.agents

import j3.VERSION_FILE
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** The makers' install commands (#90, Task 11a). None is run here: they are compared as texts. */
class MakerCommandsTest {
  private val windows = ToolsHere("windows", curl = true, shells = emptySet(), brew = false, npm = true, node = 24, powershell = true, winget = true)
  private val all = ToolsHere("mac", curl = true, shells = setOf("bash", "sh"), brew = true, npm = true, node = 24)
  private fun ways(agentId: String, tools: ToolsHere) = waysFor(agentId, tools).let { w -> w.offered.map { it.way } to w.left.associate { it.first.way to it.second } }

  @Test
  fun `each command is the text of Words md`() {
    val claude = "https://code.claude.com/docs/en/setup"
    val codex = "https://github.com/openai/codex"
    val gemini = "https://geminicli.com/docs/get-started/installation/"
    val opencode = "https://opencode.ai/docs/"
    val copilot = "https://docs.github.com/en/copilot/how-tos/copilot-cli/set-up-copilot-cli/install-copilot-cli"
    assertEquals(
      listOf(
        listOf("claude", MakerWay.INSTALLER, "curl -fsSL https://claude.ai/install.sh | bash", "bash", null, claude),
        listOf("claude", MakerWay.HOMEBREW, "brew install --cask claude-code", null, null, claude),
        listOf("claude", MakerWay.INSTALLER, "irm https://claude.ai/install.ps1 | iex", "iex", null, claude),
        listOf("claude", MakerWay.WINGET, "winget install Anthropic.ClaudeCode", null, null, claude),
        listOf("claude", MakerWay.NPM, "npm install -g @anthropic-ai/claude-code@latest", null, 18, claude),
        listOf("codex", MakerWay.INSTALLER, "curl -fsSL https://chatgpt.com/codex/install.sh | sh", "sh", null, codex),
        listOf("codex", MakerWay.INSTALLER, "powershell -ExecutionPolicy ByPass -c \"irm https://chatgpt.com/codex/install.ps1 | iex\"", "iex", null, codex),
        listOf("codex", MakerWay.NPM, "npm install -g @openai/codex", null, 16, codex),
        listOf("codex", MakerWay.HOMEBREW, "brew install --cask codex", null, null, codex),
        listOf("antigravity", MakerWay.INSTALLER, "curl -fsSL https://antigravity.google/cli/install.sh | bash", "bash", null, "https://antigravity.google/docs/getting-started?tab=cli"),
        listOf("antigravity", MakerWay.INSTALLER, "irm https://antigravity.google/cli/install.ps1 | iex", "iex", null, "https://antigravity.google/docs/getting-started?tab=cli"),
        listOf("gemini", MakerWay.NPM, "npm install -g @google/gemini-cli", null, 20, gemini),
        listOf("gemini", MakerWay.HOMEBREW, "brew install gemini-cli", null, null, gemini),
        listOf("opencode", MakerWay.INSTALLER, "curl -fsSL https://opencode.ai/v2/install | bash", "bash", null, opencode),
        listOf("opencode", MakerWay.HOMEBREW, "brew install anomalyco/tap/opencode-v2", null, null, opencode),
        listOf("opencode", MakerWay.NPM, "npm install -g @opencode/cli", null, null, opencode),
        listOf("copilot", MakerWay.NPM, "npm install -g @github/copilot", null, 22, copilot),
        listOf("copilot", MakerWay.HOMEBREW, "brew install --cask copilot-cli", null, null, copilot),
        listOf("copilot", MakerWay.INSTALLER, "curl -fsSL https://gh.io/copilot-install | bash", "bash", null, copilot),
      ),
      MAKER_COMMANDS.flatMap { (id, commands) -> commands.map { listOf(id, it.way, it.command, it.pipedTo, it.node, it.page) } },
    )
  }

  @Test
  fun `no command holds sudo, a placeholder or a line break, and each address is https`() {
    val commands = MAKER_COMMANDS.values.flatten()
    assertEquals(19, commands.size)
    for (each in commands) {
      assertTrue(Regex("[a-zA-Z0-9 @/:.|\"-]+").matches(each.command), each.command)
      assertTrue("sudo" !in each.command, each.command)
      assertEquals(each.pipedTo, each.command.substringAfter(" | ", "").trimEnd('"').ifEmpty { null }, each.command)
      // The page that the window names is where the script comes from, or the command downloads by a tool of its own.
      assertEquals(each.from, Regex("https://([^/ ]+)/").find(each.command)?.groupValues?.get(1).orEmpty(), each.command)
      for (address in Regex("\\w+://").findAll(each.command + " " + each.page)) assertEquals("https://", address.value)
      assertTrue(each.page.startsWith("https://"), each.page)
      assertEquals("--cask" in each.command, each.cask, each.command)
      each.note?.let { assertTrue(versionWord(it).isNotBlank()) }
    }
  }

  @Test
  fun `the pages were read for this version of j3`() {
    val now = javaClass.classLoader.getResourceAsStream(VERSION_FILE)!!.use { it.readAllBytes().decodeToString().trim() }
    val pages = MAKER_COMMANDS.values.flatten().map { it.page }.distinct()
    assertEquals(now, COMMANDS_CHECKED_FOR, "j3 has a new version. Read these pages again, compare each command with MAKER_COMMANDS, then set COMMANDS_READ_ON and COMMANDS_CHECKED_FOR:\n" + pages.joinToString("\n") + "\n")
  }

  @Test
  fun `only Anthropic recommends a way, and it stands first`() {
    val recommended = MAKER_COMMANDS.mapValues { (_, commands) -> commands.filter { it.recommended }.map { it.way } }.filterValues { it.isNotEmpty() }
    // One for Mac and Linux, one for Windows.
    assertEquals(mapOf("claude" to listOf(MakerWay.INSTALLER, MakerWay.INSTALLER)), recommended)
    for (tools in listOf(all, windows)) assertTrue(waysFor("claude", tools).offered.first().recommended)
  }

  @Test
  fun `a tool that is missing leaves its way out, with the reason`() {
    assertEquals(listOf(MakerWay.INSTALLER, MakerWay.HOMEBREW, MakerWay.NPM) to emptyMap<MakerWay, NotOffered>(), ways("claude", all))
    assertEquals(listOf(MakerWay.INSTALLER, MakerWay.HOMEBREW) to mapOf(MakerWay.NPM to NotOffered.Missing("npm")), ways("codex", all.copy(npm = false, node = null)))
    assertEquals(listOf(MakerWay.HOMEBREW, MakerWay.NPM) to mapOf(MakerWay.INSTALLER to NotOffered.Missing("curl")), ways("claude", all.copy(curl = false)))
    // The shell that the command names, and no other.
    assertEquals(mapOf(MakerWay.INSTALLER to NotOffered.Missing("bash")), ways("claude", all.copy(shells = setOf("sh"))).second)
    assertEquals(emptyMap<MakerWay, NotOffered>(), ways("codex", all.copy(shells = setOf("sh"))).second)
    assertEquals(mapOf(MakerWay.HOMEBREW to NotOffered.Missing("brew")), ways("claude", all.copy(brew = false)).second)
  }

  @Test
  fun `a Node js that is too old or says no version leaves npm out`() {
    assertEquals(mapOf(MakerWay.NPM to NotOffered.NodeTooOld(18, 22)), ways("copilot", all.copy(node = 18)).second)
    assertEquals(emptyMap<MakerWay, NotOffered>(), ways("copilot", all.copy(node = 22)).second)
    assertEquals(mapOf(MakerWay.NPM to NotOffered.NodeTooOld(null, 22)), ways("copilot", all.copy(node = null)).second)
    // Its maker names no version: any that runs will do, and one that says nothing does not count.
    assertEquals(emptyMap<MakerWay, NotOffered>(), ways("opencode", all.copy(node = 12)).second)
    assertEquals(setOf(MakerWay.NPM), ways("opencode", all.copy(node = null)).second.keys)
  }

  @Test
  fun `a cask is offered on a Mac only, and a formula on Linux too`() {
    val linux = all.copy(system = "linux")
    assertEquals(mapOf(MakerWay.HOMEBREW to NotOffered.OtherSystem), ways("claude", linux).second)
    assertEquals(listOf(MakerWay.NPM, MakerWay.HOMEBREW), ways("gemini", linux).first)
    for (id in MAKER_COMMANDS.keys) assertEquals(InstallOffer.PageOnly, installOffer(id, all.copy(system = "freebsd")))
  }

  @Test
  fun `on Windows three agents have their makers' commands for it, and the others their page`() {
    fun commands(id: String, tools: ToolsHere = windows) = waysFor(id, tools).offered.map { it.command }
    assertEquals(listOf("irm https://claude.ai/install.ps1 | iex", "winget install Anthropic.ClaudeCode", "npm install -g @anthropic-ai/claude-code@latest"), commands("claude"))
    assertEquals(listOf("powershell -ExecutionPolicy ByPass -c \"irm https://chatgpt.com/codex/install.ps1 | iex\"", "npm install -g @openai/codex"), commands("codex"))
    assertEquals(listOf("irm https://antigravity.google/cli/install.ps1 | iex"), commands("antigravity"))
    for (id in listOf("gemini", "opencode", "copilot")) assertEquals(InstallOffer.PageOnly, installOffer(id, windows), id)
    assertEquals(setOf("claude", "codex", "antigravity"), MAKER_COMMANDS.keys.filterTo(HashSet()) { canInstallHere(it, "windows") })
    // What is missing there is said, and a command of the other systems is not spoken of. The other way round too.
    val bare = windows.copy(npm = false, node = null, winget = false)
    assertEquals(mapOf(MakerWay.WINGET to NotOffered.Missing("winget"), MakerWay.NPM to NotOffered.Missing("npm")), ways("claude", bare).second)
    assertEquals(mapOf(MakerWay.INSTALLER to NotOffered.Missing("PowerShell")), ways("antigravity", bare.copy(powershell = false)).second)
    assertTrue(waysFor("claude", all.copy(curl = false)).let { it.offered + it.left.map { left -> left.first } }.none { it.system == MakerSystem.WINDOWS })
    assertEquals(setOf("2026-12-25"), MAKER_COMMANDS.values.flatten().filter { it.system == MakerSystem.WINDOWS }.map { it.readOn }.toSet())
  }

  @Test
  fun `what a place offers - the window, the page alone, or nothing`() {
    assertEquals(InstallOffer.Can(waysFor("claude", all)), installOffer("claude", all))
    val none = all.copy(brew = false, npm = false, node = null)
    assertEquals(InstallOffer.ToolsMissing(waysFor("gemini", none).left), installOffer("gemini", none))
    assertEquals(listOf(NotOffered.Missing("npm"), NotOffered.Missing("brew")), waysFor("gemini", none).left.map { it.second })
    // Known by j3, and with no command: Grok Build has a page, Cursor has none. An agent of the user's own has neither.
    assertEquals(InstallOffer.PageOnly, installOffer("grok", all))
    assertEquals(InstallOffer.Nothing, installOffer("cursor", all))
    assertEquals(InstallOffer.Nothing, installOffer("custom-1", all))
  }

  @Test
  fun `the tools are looked for on the PATH that is given, and only node is started`(@TempDir dir: Path) = runBlocking {
    fun tool(name: String, body: String = "exit 9") = dir.resolve(name).also {
      Files.writeString(it, "#!/bin/sh\necho \"$name \$*\" >> '$dir/calls'\n$body\n")
      it.toFile().setExecutable(true)
    }
    for (name in listOf("curl", "bash", "brew", "npm")) tool(name)
    tool("node", "echo v22.11.0")
    val here = toolsHere(mapOf("PATH" to "$dir"))
    assertEquals(listOf(true, setOf("bash"), true, true, 22), listOf(here.curl, here.shells, here.brew, here.npm, here.node))
    assertEquals(listOf("node --version"), Files.readAllLines(dir.resolve("calls")))
    tool("node", "echo soon")
    assertEquals(null, toolsHere(mapOf("PATH" to "$dir")).node)
    assertEquals(false, toolsHere(mapOf("PATH" to "$dir/none")).npm)
  }
}
