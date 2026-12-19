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
    assertEquals("show name", clipName("show\u202e\u0000name"))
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
    // The version of a plugin is a value of its list: it is not shown.
    assertEquals(listOf(SetupRow("superpowers")), setup.groups[SetupGroup.PLUGINS])
    assertEquals(listOf("github", "db", "plugin-server"), names(setup, SetupGroup.MCP))
    assertEquals(listOf("PreToolUse", "Stop", "SessionStart", "SessionStart"), names(setup, SetupGroup.HOOKS))
    assertEquals(listOf("User settings", "User settings", "Local settings", "Plugin superpowers"), setup.groups[SetupGroup.HOOKS]!!.map { it.source })
    assertEquals(listOf("reviewer", "helper", "code-reviewer"), names(setup, SetupGroup.SUBAGENTS))
    // No value of any setting is in what was read, and nothing of the account file.
    assertFalse(secret in everything(setup))
    assertFalse("account-only" in everything(setup))
    // A row read from a settings file keeps no file: only a prose file is kept, to be opened.
    for (group in listOf(SetupGroup.PLUGINS, SetupGroup.MCP, SetupGroup.HOOKS)) assertEquals(emptyList<Path>(), setup.groups[group]!!.mapNotNull { it.file }, group.title)
    for ((group, rows) in setup.groups) for (row in rows) row.file?.let { assertTrue(opens(group, it), "$group $it") }
    assertEquals(listOf(home.resolve(".claude").toRealPath(), folder.toRealPath(), plugin.toRealPath()), setup.roots)
    val view = setupView(setup, emptyList())
    assertEquals(listOf("Instructions", "Skills", "Commands", "Subagents"), view.filter { shown -> shown.rows.any { it.file != null } }.map { it.title })
    assertEquals(setup.roots, view.first().roots)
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
      assertNull(readInScan(file, dir.toRealPath(), SetupBudget()), name)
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
    assertEquals(listOf("github", "(unnamed)", "local"), names(setup, SetupGroup.MCP))
    assertEquals(listOf("helper"), names(setup, SetupGroup.PLUGINS))
    assertEquals(listOf("reviewer"), names(setup, SetupGroup.SUBAGENTS))
    assertEquals(listOf("hooks are set"), names(setup, SetupGroup.HOOKS))
    assertNull(setup.groups[SetupGroup.COMMANDS])
    assertFalse(secret in everything(setup))
    assertTrue(setupReaderFor("codex") is CodexSetupReader)
    for (group in listOf(SetupGroup.PLUGINS, SetupGroup.MCP, SetupGroup.HOOKS, SetupGroup.SUBAGENTS)) assertEquals(emptyList<Path>(), setup.groups[group]!!.mapNotNull { it.file }, group.title)
    assertEquals(listOf(home.resolve(".codex").toRealPath(), home.resolve(".agents").toRealPath(), repo.toRealPath()), setup.roots)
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
    val roots = listOf(folder.toRealPath(), home.toRealPath().resolve(".claude"))
    assertNull(fileToOpen(SetupFile(SetupGroup.INSTRUCTIONS, folder.resolve("CLAUDE.md"), roots)))
    assertNull(fileToOpen(SetupFile(SetupGroup.INSTRUCTIONS, account, roots + home.toRealPath())))
    assertNull(fileToOpen(SetupFile(SetupGroup.INSTRUCTIONS, folder.resolve("not-there.md"), roots)))
    assertEquals(folder.resolve("CLAUDE.local.md").toRealPath(), fileToOpen(SetupFile(SetupGroup.INSTRUCTIONS, folder.resolve("CLAUDE.local.md"), roots)))
  }

  @Test
  fun `a plugin's folder named through dots is not read`(@TempDir dir: Path) {
    val home = Files.createDirectories(dir.resolve("home"))
    val folder = Files.createDirectories(dir.resolve("work"))
    val elsewhere = Files.createDirectories(dir.resolve("elsewhere"))
    write(elsewhere, "skills/stolen/SKILL.md", "---\nname: stolen\n---\n")
    Files.createDirectories(home.resolve(".claude/plugins"))
    val dotted = home.resolve(".claude/plugins").toString() + "/../../../elsewhere"
    assertEquals(null, pluginFolder(dotted, home.resolve(".claude/plugins").toRealPath()))
    assertEquals(null, pluginFolder("relative/path", home.resolve(".claude/plugins").toRealPath()))
    val inside = Files.createDirectories(home.resolve(".claude/plugins/cache/p"))
    assertEquals(inside.toRealPath(), pluginFolder(inside.toString(), home.resolve(".claude/plugins").toRealPath()))
    write(home, ".claude/plugins/installed_plugins.json", """{"plugins": {"p@m": [{"installPath": "$dotted", "version": "1"}]}}""")
    assertNull(ClaudeSetupReader().read(home, folder).groups[SetupGroup.SKILLS])
  }

  @Test
  fun `a folder of any size costs no more than the budget, and a skill with an empty name is called by its folder`(@TempDir dir: Path) {
    val big = Files.createDirectories(dir.resolve("big"))
    for (i in 1..700) Files.createFile(big.resolve("f$i"))
    val budget = SetupBudget(files = 50)
    assertEquals(50, listInScan(big, dir.toRealPath(), budget).size)
    assertFalse(budget.take())
    val home = Files.createDirectories(dir.resolve("home"))
    write(home, ".claude/skills/quiet/SKILL.md", "---\nname:\ndescription: x\n---\n")
    assertEquals(listOf("quiet"), names(ClaudeSetupReader().read(home, Files.createDirectories(dir.resolve("work"))), SetupGroup.SKILLS))
  }

  @Test
  fun `only a row of a prose file opens`() {
    for (name in listOf("CLAUDE.md", "CLAUDE.local.md", "AGENTS.md", "AGENTS.override.md")) assertTrue(opens(SetupGroup.INSTRUCTIONS, Path.of("/r", name)), name)
    assertTrue(opens(SetupGroup.SKILLS, Path.of("/r/.claude/skills/tidy/SKILL.md")))
    assertTrue(opens(SetupGroup.SUBAGENTS, Path.of("/r/.claude/agents/reviewer.md")))
    assertTrue(opens(SetupGroup.COMMANDS, Path.of("/r/.claude/commands/ship.md")))
    // A kind whose rows come from a settings file opens nothing, whatever the file.
    for (group in listOf(SetupGroup.PLUGINS, SetupGroup.MCP, SetupGroup.HOOKS)) {
      for (name in listOf("x.md", "SKILL.md", "CLAUDE.md", ".mcp.json", "config.toml")) assertFalse(opens(group, Path.of("/r", name)), "$group $name")
    }
    // A settings or config file opens for no kind.
    for (group in SetupGroup.entries) {
      for (name in listOf(".mcp.json", "settings.json", "settings.local.json", "hooks.json", "config.toml", "installed_plugins.json", "plugin.json", ".claude.json", "auth.json")) {
        assertFalse(opens(group, Path.of("/r", name)), "$group $name")
      }
    }
    assertFalse(opens(SetupGroup.INSTRUCTIONS, Path.of("/r/notes.md")))
    assertFalse(opens(SetupGroup.SKILLS, Path.of("/r/skills/tidy/README.md")))
    assertFalse(opens(SetupGroup.SUBAGENTS, Path.of("/r/agents/token.md")))
  }

  @Test
  fun `the view keeps a file only for a row that opens`() {
    val skills = listOf(SetupRow("tidy", file = Path.of("/r/s/SKILL.md")), SetupRow("odd", file = Path.of("/r/s/settings.json")))
    val setup = AgentSetup(mapOf(SetupGroup.MCP to listOf(SetupRow("github", file = Path.of("/r/.mcp.json"))), SetupGroup.SKILLS to skills), listOf(Path.of("/r")))
    val view = setupView(setup, emptyList())
    assertEquals(listOf(Path.of("/r/s/SKILL.md"), null), view[0].rows.map { it.file })
    assertEquals(listOf<Path?>(null), view[1].rows.map { it.file })
  }

  @Test
  fun `a file is opened only while it is a prose file inside a scanned folder, links resolved`(@TempDir dir: Path) {
    val repo = Files.createDirectories(dir.resolve("repo")).toRealPath()
    val outside = Files.createDirectories(dir.resolve("outside")).toRealPath()
    val roots = listOf(repo)
    val plain = write(repo, "AGENTS.md", "rules")
    assertTrue(safeToOpen(plain, roots, SetupGroup.INSTRUCTIONS))
    assertEquals(plain, fileToOpen(SetupFile(SetupGroup.INSTRUCTIONS, plain, roots)))
    // The same file for a kind that opens nothing.
    assertFalse(safeToOpen(plain, roots, SetupGroup.MCP))
    assertNull(fileToOpen(SetupFile(SetupGroup.HOOKS, plain, roots)))

    // The file was replaced by a link out of the scanned folders.
    val target = write(outside, "notes.md", "elsewhere")
    val out = Files.createSymbolicLink(repo.resolve("CLAUDE.md"), target)
    assertFalse(safeToOpen(out.toRealPath(), roots, SetupGroup.INSTRUCTIONS))
    assertFalse(safeToOpen(out, roots, SetupGroup.INSTRUCTIONS), "a link itself is no plain file")
    assertNull(fileToOpen(SetupFile(SetupGroup.INSTRUCTIONS, out, roots)))

    // A link that stays inside leads to a prose file: that file is opened, by its real path.
    val shared = write(repo, "docs/rules.md", "shared")
    val inside = Files.createSymbolicLink(repo.resolve("CLAUDE.local.md"), shared)
    assertTrue(safeToOpen(inside.toRealPath(), roots, SetupGroup.INSTRUCTIONS))
    assertEquals(shared, fileToOpen(SetupFile(SetupGroup.INSTRUCTIONS, inside, roots)))

    // A link that stays inside and leads to a settings file.
    val settings = write(repo, ".claude/settings.json", "{}")
    Files.createDirectories(repo.resolve(".claude/agents"))
    val toSettings = Files.createSymbolicLink(repo.resolve(".claude/agents/reviewer.md"), settings)
    assertFalse(safeToOpen(toSettings.toRealPath(), roots, SetupGroup.SUBAGENTS))
    assertNull(fileToOpen(SetupFile(SetupGroup.SUBAGENTS, toSettings, roots)))

    // The file is gone; a folder stands where the file was; no folder was scanned; the file is in none.
    assertFalse(safeToOpen(null, roots, SetupGroup.INSTRUCTIONS))
    assertNull(fileToOpen(SetupFile(SetupGroup.SKILLS, repo.resolve("skills/gone/SKILL.md"), roots)))
    val folder = Files.createDirectories(repo.resolve("skills/tidy/SKILL.md"))
    assertFalse(safeToOpen(folder, roots, SetupGroup.SKILLS))
    assertNull(fileToOpen(SetupFile(SetupGroup.SKILLS, folder, roots)))
    assertFalse(safeToOpen(plain, emptyList(), SetupGroup.INSTRUCTIONS))
    assertFalse(safeToOpen(target, roots, SetupGroup.INSTRUCTIONS))
  }

  @Test
  fun `a line that looks like a header inside a multi-line string names no server`() {
    val literal = "note = '''\n[mcp_servers.fake]\n'''\n[mcp_servers.real]\n"
    assertEquals(listOf("real"), tomlTables(literal, "mcp_servers"))
    val basic = "[mcp_servers.real]\nenv = \"\"\"\n[mcp_servers.\"$secret\"]\n[mcp_servers.fake]\n\"\"\"\n"
    assertEquals(listOf("real"), tomlTables(basic, "mcp_servers"))
    // Quotes at the end of a multi-line string, an escaped quote, a comment, and a string in a list over lines.
    val odd = listOf(
      "a = \"\"\"x\"\"\"\"\"", "b = \"q \\\" [mcp_servers.fake]\"", "# [mcp_servers.fake]", "c = [", "  \"x\", # [mcp_servers.fake]", "  '[mcp_servers.fake]',",
      "]", "d = { e = \"]\", f = [1, 2] }", "when = 1979-05-27 07:32:00", "[mcp_servers.real] # the one", "",
    ).joinToString("\n")
    assertEquals(listOf("real"), tomlTables(odd, "mcp_servers"))
    assertFalse(tomlHasTable(literal, "hooks"))
    assertFalse(tomlHasTable("x = \"\"\"\n[hooks]\n\"\"\"\n", "hooks"))
  }

  @Test
  fun `the headers of a config are read as headers`() {
    assertEquals(listOf(TomlHeader(listOf("mcp_servers", "my-server", "env"), false)), tomlHeaders("[mcp_servers.\"my-server\".env]\nK = 1\n"))
    assertEquals(listOf("my-server", "lit.eral", "bare"), tomlTables("[mcp_servers.\"my-server\"]\n[ mcp_servers . 'lit.eral' ]\r\n[mcp_servers.bare]", "mcp_servers"))
    // A list of tables has no name of its own: what it holds is not looked at.
    val agents = "[[agents]]\nname = \"$secret\"\n[[agents]]\nname = \"second\"\n"
    assertEquals(listOf(TomlHeader(listOf("agents"), true), TomlHeader(listOf("agents"), true)), tomlHeaders(agents))
    assertEquals(emptyList<String>(), tomlTables(agents, "agents"))
    assertTrue(tomlHasTable(agents, "agents"))
    assertTrue(tomlHasTable("[hooks.stop]\n", "hooks"))
    assertFalse(tomlHasTable("[hooksmith]\n", "hooks"))
    assertEquals(emptyList<TomlHeader>(), tomlHeaders(""))
  }

  @Test
  fun `a config that cannot be followed gives nothing`() {
    // The file ends inside a string: the header before it is not shown either.
    for (text in listOf(
      "[mcp_servers.a]\nx = \"\"\" never closed\n[mcp_servers.b]\n", "[mcp_servers.a]\nx = ''' never closed\n[mcp_servers.b]\n", "[mcp_servers.a]\nx = \"open\n[mcp_servers.b]\n",
      "[mcp_servers.a]\nx = 'open\n", "[mcp_servers.a\n", "[mcp_servers.a]]\n", "[[mcp_servers.a]\n", "[mcp_servers.a]\njust words\n", "[mcp_servers.a] x = 1\n", "[mcp_servers.a]\nx = [1, 2\n",
      "[mcp_servers.a]\nx = \n", "[mcp_servers.]\n", "[mcp_servers.a]\nx = \"\\",
    )) {
      assertNull(tomlHeaders(text), text)
      assertEquals(emptyList<String>(), tomlTables(text, "mcp_servers"), text)
      assertFalse(tomlHasTable(text, "mcp_servers"), text)
    }
    assertNull(tomlHeaders(null))
    assertNull(tomlHeaders("x = " + "[".repeat(5000)))
  }

  @Test
  fun `a name that is no plain name is shown as unnamed`() {
    for (name in listOf("github", "my-server_2", "a.b", "x".repeat(31), "A".repeat(20) + "-" + "b".repeat(20))) assertEquals(name, shownName(name), name)
    val token = "sk-" + "a1B2c3D4e5".repeat(4)
    assertEquals(43, token.length)
    for (name in listOf("my server", "x".repeat(300), "y-".repeat(40), token, "", "a/b", "ключ", "a\nb", "ghp_" + "Ab1".repeat(8), "0123456789abcdef".repeat(2), "sk-proj-abcdefghijklmnop")) {
      assertEquals("(unnamed)", shownName(name), name)
    }
    // The same rule for a name taken from a config and from a JSON file.
    assertEquals(listOf("(unnamed)", "(unnamed)", "ok"), tomlTables("[mcp_servers.\"my server\"]\n[mcp_servers.$token]\n[mcp_servers.ok]\n", "mcp_servers"))
    assertEquals(listOf("(unnamed)", "db", "(unnamed)"), jsonNames("""{"mcpServers": {"$token": {}, "db": {}, "my server": {}}}""", "mcpServers"))
    val plugins = installedPlugins("""{"plugins": {"$token@m": {"version": "$token"}, "p@m": {"version": "private-password-123"}}}""")
    assertEquals(listOf(InstalledPlugin("(unnamed)", null), InstalledPlugin("p", null)), plugins)
  }

  @Test
  fun `the version of a plugin is not shown`(@TempDir dir: Path) {
    val home = Files.createDirectories(dir.resolve("home"))
    write(home, ".claude/plugins/installed_plugins.json", """{"plugins": {"p@m": [{"version": "private-password-123"}]}}""")
    val setup = ClaudeSetupReader().read(home, Files.createDirectories(dir.resolve("work")))
    assertEquals(listOf(SetupRow("p")), setup.groups[SetupGroup.PLUGINS])
    assertFalse("private-password-123" in everything(setup))
  }

  @Test
  fun `a scanned folder that leads elsewhere at the click opens nothing`(@TempDir dir: Path) {
    val home = Files.createDirectories(dir.resolve("home"))
    val safe = Files.createDirectories(dir.resolve("safe"))
    val outside = Files.createDirectories(dir.resolve("outside"))
    Files.createDirectories(safe.resolve(".git"))
    write(safe, "AGENTS.md", "safe rules")
    write(outside, "AGENTS.md", "never scanned")
    val work = Files.createSymbolicLink(dir.resolve("work"), safe)
    val setup = ClaudeSetupReader().read(home, work)
    val row = setup.groups[SetupGroup.INSTRUCTIONS]!!.single()
    // The folders are kept as they were when they were scanned, links resolved.
    assertEquals(listOf(safe.toRealPath()), setup.roots)
    val asked = SetupFile(SetupGroup.INSTRUCTIONS, row.file!!, setup.roots)
    assertEquals(safe.toRealPath().resolve("AGENTS.md"), fileToOpen(asked))
    assertEquals(SetupText("AGENTS.md", "safe rules"), textToOpen(asked))
    // The link is turned to a folder that was never scanned.
    Files.delete(work)
    Files.createSymbolicLink(work, outside)
    assertNull(fileToOpen(asked))
    assertNull(textToOpen(asked))
  }

  @Test
  fun `a row opens the text of a prose file, under the name of the file it leads to`(@TempDir dir: Path) {
    val repo = Files.createDirectories(dir.resolve("repo")).toRealPath()
    val roots = listOf(repo)
    val skill = write(repo, ".claude/skills/tidy/SKILL.md", "---\nname: tidy\n---\nbody")
    assertEquals(SetupText("SKILL.md", "---\nname: tidy\n---\nbody"), textToOpen(SetupFile(SetupGroup.SKILLS, skill, roots)))
    // A link that stays inside: the text of the file it leads to, under that file's name.
    val shared = write(repo, "docs/rules.md", "shared")
    val link = Files.createSymbolicLink(repo.resolve("CLAUDE.md"), shared)
    assertEquals(SetupText("rules.md", "shared"), textToOpen(SetupFile(SetupGroup.INSTRUCTIONS, link, roots)))
    // A file that is no text, one that is too large, one that is gone, and a kind that opens nothing.
    Files.write(repo.resolve("AGENTS.md"), byteArrayOf(1, 0, 2))
    assertNull(textToOpen(SetupFile(SetupGroup.INSTRUCTIONS, repo.resolve("AGENTS.md"), roots)))
    val big = write(repo, ".claude/agents/big.md", "x".repeat(1_100_000))
    assertNull(textToOpen(SetupFile(SetupGroup.SUBAGENTS, big, roots)))
    assertNull(textToOpen(SetupFile(SetupGroup.SUBAGENTS, repo.resolve(".claude/agents/gone.md"), roots)))
    assertNull(textToOpen(SetupFile(SetupGroup.MCP, skill, roots)))
    assertNull(textToOpen(SetupFile(SetupGroup.SKILLS, skill, emptyList())))
  }

  @Test
  fun `a config with an escape that TOML does not have gives nothing`() {
    for (text in listOf(
      "x = \"\\u\"\n[mcp_servers.fake]\n", "x = \"\\u12G4\"\n[mcp_servers.fake]\n", "x = \"\\U0001F60\"\n[mcp_servers.fake]\n", "x = \"\\q\"\n[mcp_servers.fake]\n",
      "x = \"\\uD800\"\n[mcp_servers.fake]\n", "x = \"\\uDFFF\"\n[mcp_servers.fake]\n", "x = \"\\U00110000\"\n[mcp_servers.fake]\n", "x = \"\"\"\\UFFFFFFFF\"\"\"\n[mcp_servers.fake]\n",
      "x = \"\"\"a \\q b\"\"\"\n[mcp_servers.fake]\n", "x = \"\"\"a \\ b\"\"\"\n[mcp_servers.fake]\n", "[mcp_servers.\"a\\qb\"]\n",
    )) {
      assertNull(tomlHeaders(text), text)
      assertEquals(emptyList<String>(), tomlTables(text, "mcp_servers"), text)
    }
    // The escapes that TOML has, and a line that ends in a backslash inside a multi-line string.
    val fine = "a = \"\\b\\t\\n\\f\\r\\\"\\\\ \\u00e9 \\U0001F600 \\uD7FF \\uE000 \\U0010FFFF\"\nb = \"\"\"one \\\n   two \\  \n three \\\" \\\\\"\"\"\n[mcp_servers.real]\n"
    assertEquals(listOf("real"), tomlTables(fine, "mcp_servers"))
  }

  @Test
  fun `a file of the setup is read with no link followed on the whole way to it`(@TempDir dir: Path) {
    val real = Files.createDirectories(dir.resolve("real")).toRealPath()
    val file = write(real, "docs/AGENTS.md", "text")
    assertEquals("text", readNoLink(file, 100)?.decodeToString())
    // A link above the file, a link at the file, a folder, a larger file, a file that is gone, and a path that is not whole.
    val link = Files.createSymbolicLink(real.resolveSibling("link"), real)
    assertEquals("text", Files.readString(link.resolve("docs/AGENTS.md")))
    assertNull(readNoLink(link.resolve("docs/AGENTS.md"), 100))
    assertNull(readNoLink(Files.createSymbolicLink(real.resolve("docs/LINK.md"), file), 100))
    assertNull(readNoLink(real.resolve("docs"), 100))
    assertNull(readNoLink(file, 3))
    assertNull(readNoLink(real.resolve("docs/gone.md"), 100))
    assertNull(readNoLink(Path.of("docs/AGENTS.md"), 100))
  }

  @Test
  fun `a scanned folder that leads elsewhere while it is scanned is read no further`(@TempDir dir: Path) {
    val top = dir.toRealPath()
    val safe = Files.createDirectories(top.resolve("safe"))
    val outside = Files.createDirectories(top.resolve("outside"))
    write(safe, "skills/a/SKILL.md", "---\nname: a\n---\n")
    write(outside, "skills/stolen/SKILL.md", "---\nname: stolen\n---\n")
    write(outside, "cache/p/skills/stolen/SKILL.md", "---\nname: stolen\n---\n")
    assertEquals(listOf("a"), skillsIn(safe.resolve("skills"), safe, "User", SetupBudget()).map { it.name })
    assertEquals(safe.resolve("skills/a").toRealPath(), pluginFolder(safe.resolve("skills/a").toString(), safe))
    // The folder is moved away, and a link to another folder stands at its path. The path that was kept is the boundary still.
    Files.move(safe, top.resolve("moved"))
    Files.createSymbolicLink(safe, outside)
    assertNull(readInScan(safe.resolve("skills/stolen/SKILL.md"), safe, SetupBudget()))
    assertEquals(emptyList<Path>(), listInScan(safe.resolve("skills"), safe, SetupBudget()))
    assertEquals(emptyList<String>(), skillsIn(safe.resolve("skills"), safe, "User", SetupBudget()).map { it.name })
    assertNull(pluginFolder(safe.resolve("cache/p").toString(), safe))
    // A folder that was not there when the scan began has nothing to read.
    assertNull(readInScan(outside.resolve("skills/stolen/SKILL.md"), null, SetupBudget()))
    assertEquals(emptyList<Path>(), listInScan(outside.resolve("skills"), null, SetupBudget()))
    assertNull(pluginFolder(outside.resolve("cache/p").toString(), null))
  }

  @Test
  fun qualifiedPluginNamesUseOnlySafeKeys() {
    val text = """
      [plugins."documents@openai-primary-runtime"]
      enabled = true
      [plugins."pages@openai-curated-remote"]
      [plugins."$secret@market"]
      [plugins."test@$secret"]
      [plugins."odd@address@host"]
      [plugins."person@example.org"]
      [mcp_servers."documents@openai-primary-runtime"]
    """.trimIndent()
    assertEquals(listOf("documents", "pages", UNNAMED, UNNAMED, UNNAMED, UNNAMED), tomlTables(text, "plugins"))
    assertEquals(listOf(UNNAMED), tomlTables(text, "mcp_servers"))
  }

  @Test
  fun announcedCommandsKeepTheirDescriptionsOrHints() {
    val rows = announcedSetup(null, listOf(
      j3.agents.AgentCommand("plan", "Make a **plan**", "ignored"),
      j3.agents.AgentCommand("/review", "", "Choose a change"),
      j3.agents.AgentCommand("/help", ""),
    )).single().rows
    assertEquals(listOf(SetupRow("/plan", "Make a plan"), SetupRow("/review", "Choose a change"), SetupRow("/help")), rows)
  }
}
