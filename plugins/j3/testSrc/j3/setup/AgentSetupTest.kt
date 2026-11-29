package j3.setup

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** The fixtures are written into a temp folder: the real home is never read. */
class AgentSetupTest {
  private fun write(root: Path, path: String, text: String): Path {
    val file = root.resolve(path)
    Files.createDirectories(file.parent)
    return Files.writeString(file, text)
  }

  private val secret = "sk-SECRET-do-not-show"

  private fun names(setup: AgentSetup, group: SetupGroup) = setup.groups[group].orEmpty().map { it.name }

  private fun everything(setup: AgentSetup) = setup.groups.values.flatten().joinToString("\n") { "${it.name}|${it.detail}|${it.source}|${it.file}" }

  @Test
  fun `the view has a count for each group, closes long ones, and draws no empty one`() {
    val rows = (1..6).map { SetupRow("skill-$it", "does **$it**", "User") }
    val view = setupView(AgentSetup(mapOf(SetupGroup.SKILLS to rows, SetupGroup.MCP to listOf(SetupRow("github")), SetupGroup.HOOKS to emptyList())), listOf("review", "/plan"))
    assertEquals(listOf(SetupGroup.SKILLS, SetupGroup.COMMANDS, SetupGroup.MCP), view.map { it.group })
    assertEquals(listOf(6 to true, 2 to false, 1 to false), view.map { it.count to it.collapsed })
    assertEquals("does 1", view[0].rows[0].detail)
    assertEquals(listOf("/review", "/plan"), view[1].rows.map { it.name })
    assertEquals(MCP_NOTE, view[2].note)
    assertNull(view[0].note)
    assertEquals("Servers set in the agent's own account file are not listed.", MCP_NOTE)
  }

  @Test
  fun `an agent with no reader shows its commands alone`() {
    assertNull(setupReaderFor("my-own-agent"))
    assertTrue(setupReaderFor("claude") is ClaudeSetupReader)
    assertEquals(listOf(SetupGroup.COMMANDS), setupView(null, listOf("/help")).map { it.group })
    assertEquals(emptyList<SetupGroupView>(), setupView(null, emptyList()))
    // What the agent announced is the list: the files of commands are named only before that.
    val files = AgentSetup(mapOf(SetupGroup.COMMANDS to listOf(SetupRow("/from-file"))))
    assertEquals(listOf("/from-file"), setupView(files, emptyList()).single().rows.map { it.name })
    assertEquals(listOf("/announced"), setupView(files, listOf("announced")).single().rows.map { it.name })
  }

  @Test
  fun `a name is shown as one clipped line`() {
    assertEquals("a b", clipName(" a\n\tb "))
    assertEquals(60, clipName("x".repeat(500)).length)
    assertTrue(clipName("x".repeat(500)).endsWith("…"))
    assertEquals("../../etc/passwd", clipName("../../etc/passwd"))
  }

  @Test
  fun `Claude's setup is read from its folders, names only`(@TempDir dir: Path) {
    val home = Files.createDirectories(dir.resolve("home"))
    val folder = Files.createDirectories(dir.resolve("work/repo"))
    Files.createDirectories(folder.resolve(".git"))
    write(folder, "CLAUDE.md", "# Project rules")
    write(folder, "CLAUDE.local.md", "mine")
    write(folder, "AGENTS.md", "agents")
    write(home, ".claude/CLAUDE.md", "user rules")
    write(home, ".claude/skills/tidy/SKILL.md", "---\nname: tidy\ndescription: Tidies **things** up\n---\nbody")
    write(folder, ".claude/skills/release/SKILL.md", "no front matter")
    write(folder, ".claude/commands/ship.md", "---\ndescription: Ships it\n---\n")
    write(folder, ".claude/agents/deep/reviewer.md", "---\nname: reviewer\ndescription: Reviews\n---\n")
    write(home, ".claude/agents/helper.md", "plain")
    write(home, ".claude/settings.json", """{"env": {"API_KEY": "$secret"}, "hooks": {"PreToolUse": [{"hooks": [{"command": "echo $secret"}]}], "Stop": []}}""")
    write(folder, ".claude/settings.local.json", """{"hooks": {"SessionStart": []}, "permissions": {"allow": ["$secret"]}}""")
    write(folder, ".mcp.json", """{"mcpServers": {"github": {"command": "npx", "args": ["--token", "$secret"], "env": {"TOKEN": "$secret"}, "headers": {"Authorization": "$secret"}}, "db": {}}}""")
    val plugin = home.resolve(".claude/plugins/cache/market/superpowers/1.2.0")
    write(home, ".claude/plugins/installed_plugins.json", """{"version": 2, "plugins": {"superpowers@market": [{"scope": "user", "installPath": "$plugin", "version": "1.2.0"}], "odd@x": "what"}}""")
    write(plugin, "skills/brainstorming/SKILL.md", "---\nname: brainstorming\ndescription: Thinks first\n---\n")
    write(plugin, "agents/code-reviewer.md", "---\nname: code-reviewer\n---\n")
    write(plugin, "hooks/hooks.json", """{"hooks": {"SessionStart": [{"command": "$secret"}]}}""")
    write(plugin, ".mcp.json", """{"mcpServers": {"plugin-server": {"env": {"K": "$secret"}}}}""")
    // The account file is there, with a server in it: it is never opened.
    write(home, ".claude.json", """{"mcpServers": {"account-only": {"env": {"T": "$secret"}}}}""")

    val setup = ClaudeSetupReader().read(home, folder)
    assertEquals(listOf("CLAUDE.md", "CLAUDE.local.md", "AGENTS.md", "CLAUDE.md"), names(setup, SetupGroup.INSTRUCTIONS))
    assertEquals(listOf("Project", "Project", "Project", "User"), setup.groups[SetupGroup.INSTRUCTIONS]!!.map { it.source })
    assertEquals(listOf("tidy", "release", "brainstorming"), names(setup, SetupGroup.SKILLS))
    assertEquals(listOf("User", "Project", "Plugin superpowers"), setup.groups[SetupGroup.SKILLS]!!.map { it.source })
    assertEquals("Tidies **things** up", setup.groups[SetupGroup.SKILLS]!![0].detail)
    assertEquals(home.resolve(".claude/skills/tidy/SKILL.md"), setup.groups[SetupGroup.SKILLS]!![0].file)
    assertEquals(listOf("/ship"), names(setup, SetupGroup.COMMANDS))
    assertEquals(listOf(SetupRow("superpowers", "1.2.0")), setup.groups[SetupGroup.PLUGINS])
    assertEquals(listOf("github", "db", "plugin-server"), names(setup, SetupGroup.MCP))
    assertEquals(listOf("PreToolUse", "Stop", "SessionStart", "SessionStart"), names(setup, SetupGroup.HOOKS))
    assertEquals(listOf("User settings", "User settings", "Local settings", "Plugin superpowers"), setup.groups[SetupGroup.HOOKS]!!.map { it.source })
    assertEquals(listOf("reviewer", "helper", "code-reviewer"), names(setup, SetupGroup.SUBAGENTS))
    // No value of any setting is in what was read, and nothing of the account file.
    assertFalse(secret in everything(setup))
    assertFalse("account-only" in everything(setup))
  }

  @Test
  fun `a plugin whose folder is named outside the folder of plugins is listed and not read`(@TempDir dir: Path) {
    val home = Files.createDirectories(dir.resolve("home"))
    val folder = Files.createDirectories(dir.resolve("work"))
    val elsewhere = Files.createDirectories(dir.resolve("elsewhere"))
    write(elsewhere, "skills/stolen/SKILL.md", "---\nname: stolen\n---\n")
    write(home, ".claude/plugins/installed_plugins.json", """{"plugins": {"p@m": [{"installPath": "$elsewhere", "version": "1"}]}}""")
    val setup = ClaudeSetupReader().read(home, folder)
    assertEquals(listOf("p"), names(setup, SetupGroup.PLUGINS))
    assertNull(setup.groups[SetupGroup.SKILLS])
    // A list of another shape gives nothing.
    write(home, ".claude/plugins/installed_plugins.json", """["p@m"]""")
    assertNull(ClaudeSetupReader().read(home, folder).groups[SetupGroup.PLUGINS])
  }

  @Test
  fun `a link out of the scanned folder is not followed, and a large file is not read`(@TempDir dir: Path) {
    val home = Files.createDirectories(dir.resolve("home"))
    val folder = Files.createDirectories(dir.resolve("work"))
    val outside = Files.createDirectories(dir.resolve("outside"))
    write(outside, "leaked/SKILL.md", "---\nname: leaked\n---\n")
    Files.createDirectories(home.resolve(".claude/skills"))
    Files.createSymbolicLink(home.resolve(".claude/skills/leaked"), outside.resolve("leaked"))
    write(home, ".claude/skills/big/SKILL.md", "---\nname: big\n---\n" + "x".repeat(300 * 1024))
    write(home, ".claude/skills/fine/SKILL.md", "---\nname: fine\n---\n")
    assertEquals(listOf("fine"), names(ClaudeSetupReader().read(home, folder), SetupGroup.SKILLS))
  }

  @Test
  fun `reading stops at five hundred files`(@TempDir dir: Path) {
    val home = Files.createDirectories(dir.resolve("home"))
    val folder = Files.createDirectories(dir.resolve("work"))
    for (i in 1..400) write(home, ".claude/skills/s$i/SKILL.md", "---\nname: s$i\n---\n")
    val found = names(ClaudeSetupReader().read(home, folder), SetupGroup.SKILLS).size
    // Each skill costs its folder and its file.
    assertTrue(found in 1..250, "found $found")
  }

  @Test
  fun `the account and sign-in files are never opened`(@TempDir dir: Path) {
    for (name in listOf(".claude.json", "auth.json", ".credentials.json", "credentials", "token.txt", ".env", ".env.local")) {
      val file = write(dir, name, "x")
      assertTrue(neverOpened(file), name)
      assertNull(readInScan(file, dir, SetupBudget()), name)
    }
    assertFalse(neverOpened(dir.resolve("settings.json")))
  }

  @Test
  fun `Codex's setup is its skills, its instructions, and the names of the tables of its config`(@TempDir dir: Path) {
    val home = Files.createDirectories(dir.resolve("home"))
    val repo = Files.createDirectories(dir.resolve("repo"))
    Files.createDirectories(repo.resolve(".git"))
    val folder = Files.createDirectories(repo.resolve("services/api"))
    write(home, ".codex/AGENTS.override.md", "override")
    write(home, ".codex/AGENTS.md", "not this one")
    write(repo, "AGENTS.md", "top")
    write(folder, "AGENTS.md", "here")
    write(repo, ".agents/skills/lint/SKILL.md", "---\nname: lint\ndescription: Lints\n---\n")
    write(home, ".agents/skills/mine/SKILL.md", "---\nname: mine\n---\n")
    write(home, ".codex/config.toml", """
      model = "x"
      [mcp_servers.github]
      command = "npx"
      env = { TOKEN = "$secret" }
      [mcp_servers."my server".env]
      KEY = "$secret"
      [plugins.helper]
      enabled = true
      [agents.reviewer]
      [hooks]
      on_stop = "$secret"
    """.trimIndent())
    write(folder, ".codex/config.toml", "[mcp_servers.local]\n")
    write(home, ".codex/auth.json", """{"token": "$secret"}""")

    val setup = CodexSetupReader().read(home, folder)
    assertEquals(listOf("AGENTS.override.md", "AGENTS.md", "AGENTS.md"), names(setup, SetupGroup.INSTRUCTIONS))
    assertEquals(listOf("", "repo", ""), setup.groups[SetupGroup.INSTRUCTIONS]!!.map { it.detail })
    assertEquals(listOf("lint", "mine"), names(setup, SetupGroup.SKILLS))
    assertEquals(listOf("github", "my server", "local"), names(setup, SetupGroup.MCP))
    assertEquals(listOf("helper"), names(setup, SetupGroup.PLUGINS))
    assertEquals(listOf("reviewer"), names(setup, SetupGroup.SUBAGENTS))
    assertEquals(listOf("hooks are set"), names(setup, SetupGroup.HOOKS))
    assertNull(setup.groups[SetupGroup.COMMANDS])
    assertFalse(secret in everything(setup))
    assertTrue(setupReaderFor("codex") is CodexSetupReader)
  }

  @Test
  fun `a dev run looks in its own folder of fixtures, never in the user's home`() {
    assertEquals(Path.of("/Users/me"), setupHome(null, "/Users/me"))
    assertEquals(Path.of("/Users/me"), setupHome("", "/Users/me"))
    assertEquals(Path.of("/Users/me/.j3-dev/dev-setup/home"), setupHome("/Users/me/.j3-dev", "/Users/me"))
  }

  @Test
  fun `an instruction file that is a link to the account file is no row, and is never opened`(@TempDir dir: Path) {
    val home = Files.createDirectories(dir.resolve("home"))
    val folder = Files.createDirectories(dir.resolve("work"))
    val account = write(home, ".claude.json", """{"token": "$secret"}""")
    Files.createSymbolicLink(folder.resolve("CLAUDE.md"), account)
    Files.createSymbolicLink(folder.resolve("AGENTS.md"), account)
    write(folder, "CLAUDE.local.md", "fine")
    assertEquals(listOf("CLAUDE.local.md"), names(ClaudeSetupReader().read(home, folder), SetupGroup.INSTRUCTIONS))
    assertNull(CodexSetupReader().read(home, folder).groups[SetupGroup.INSTRUCTIONS])
    // Asked again where a file is opened: whatever named it.
    assertFalse(safeToOpen(folder.resolve("CLAUDE.md")))
    assertFalse(safeToOpen(account))
    assertFalse(safeToOpen(dir.resolve("not-there.md")))
    assertTrue(safeToOpen(folder.resolve("CLAUDE.local.md")))
  }

  @Test
  fun `a plugin's folder named through dots is not read`(@TempDir dir: Path) {
    val home = Files.createDirectories(dir.resolve("home"))
    val folder = Files.createDirectories(dir.resolve("work"))
    val elsewhere = Files.createDirectories(dir.resolve("elsewhere"))
    write(elsewhere, "skills/stolen/SKILL.md", "---\nname: stolen\n---\n")
    Files.createDirectories(home.resolve(".claude/plugins"))
    val dotted = home.resolve(".claude/plugins").toString() + "/../../../elsewhere"
    assertEquals(null, pluginFolder(dotted, home.resolve(".claude/plugins")))
    assertEquals(null, pluginFolder("relative/path", home.resolve(".claude/plugins")))
    val inside = Files.createDirectories(home.resolve(".claude/plugins/cache/p"))
    assertEquals(inside.toRealPath(), pluginFolder(inside.toString(), home.resolve(".claude/plugins")))
    write(home, ".claude/plugins/installed_plugins.json", """{"plugins": {"p@m": [{"installPath": "$dotted", "version": "1"}]}}""")
    assertNull(ClaudeSetupReader().read(home, folder).groups[SetupGroup.SKILLS])
  }

  @Test
  fun `a folder of any size costs no more than the budget, and a skill with an empty name is called by its folder`(@TempDir dir: Path) {
    val big = Files.createDirectories(dir.resolve("big"))
    for (i in 1..700) Files.createFile(big.resolve("f$i"))
    val budget = SetupBudget(files = 50)
    assertEquals(50, listInScan(big, dir, budget).size)
    assertFalse(budget.take())
    val home = Files.createDirectories(dir.resolve("home"))
    write(home, ".claude/skills/quiet/SKILL.md", "---\nname:\ndescription: x\n---\n")
    assertEquals(listOf("quiet"), names(ClaudeSetupReader().read(home, Files.createDirectories(dir.resolve("work"))), SetupGroup.SKILLS))
  }
}
