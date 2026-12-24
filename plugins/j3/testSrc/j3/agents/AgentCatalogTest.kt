package j3.agents

import j3.settings.AgentMark
import j3.settings.CustomAgent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AgentCatalogTest {
  private fun entry(id: String) = AGENT_CATALOG.first { it.id == id }
  private val opencode = entry("opencode")
  private val cursor = entry("cursor")

  @Test
  fun `the catalogue is the board's eight, each with its letter and colour, and a command only with the vendor's page and the day it was read`() {
    assertEquals(
      listOf(
        Triple("Claude", "C", 0xE08855), Triple("Codex", "X", 0x6B9BFA), Triple("OpenCode", "O", 0x5FAD65), Triple("Cursor", "U", 0xC8CCD4),
        Triple("Gemini CLI", "G", 0x4FB3A9), Triple("GitHub Copilot CLI", "P", 0xA571E6), Triple("Grok Build", "K", 0xD6AE58), Triple("Antigravity", "A", 0xD571B5),
      ),
      AGENT_CATALOG.map { Triple(it.name, it.mark, it.colour) },
    )
    assertEquals(listOf("claude", "codex", "opencode", "cursor", "gemini", "copilot", "grok", "antigravity"), AGENT_CATALOG.map { it.id })
    assertEquals(listOf("claude", "codex"), AGENT_CATALOG.filter { it.builtIn }.map { it.id })
    assertEquals(
      mapOf(
        "opencode" to listOf(listOf("opencode", "acp")), "gemini" to listOf(listOf("gemini", "--acp")), "copilot" to listOf(listOf("copilot", "--acp", "--stdio")),
        "antigravity" to listOf(listOf("agy", "acp")),
      ),
      AGENT_CATALOG.filter { it.commands.isNotEmpty() }.associate { it.id to it.commands },
    )
    assertEquals(
      mapOf("opencode" to listOf("opencode", "auth", "login"), "antigravity" to listOf("agy", "acp", "--login")),
      AGENT_CATALOG.filter { it.loginCommand != null }.associate { it.id to it.loginCommand },
    )
    for (it in AGENT_CATALOG) {
      if (it.commands.isNotEmpty()) {
        assertTrue(it.docsSource.startsWith("https://") && it.checkedOn == "2026-12-01", it.id)
        assertTrue(it.installUrl.startsWith("https://"), it.id)
        assertFalse(it.builtIn, it.id)
        // Nothing a shell would read, no key, no path of this machine.
        assertTrue(it.commands.flatten().all { word -> Regex("[a-z-]+").matches(word) }, it.id)
        assertFalse(carriesSecret(it.commands.first()), it.id)
      }
      else if (!it.builtIn) assertNull(it.loginCommand, "no sign-in is offered for an agent that cannot be started: ${it.id}")
      // The numbers that the pinned adapters name; no vendor's page names one for another agent.
      assertEquals(mapOf("claude" to "2.1.327", "codex" to "0.166.0")[it.id], it.minVersion, it.id)
      assertTrue(Regex("\\d{4}-\\d{2}-\\d{2}").matches(it.checkedOn), it.id)
    }
    assertEquals(AgentMark("O", 0x5FAD65, 0x1E1F22), catalogMark(opencode))
  }

  @Test
  fun catalogState() {
    assertEquals(AgentRowState.NotInstalled, catalogState(opencode, null, null))
    assertEquals(AgentRowState.NotInstalled, catalogState(opencode, null, AgentState(true, "1.2.0", true, "")), "what is not there did not answer")
    assertEquals(AgentRowState.Ready("1.2.0"), catalogState(opencode, "/usr/local/bin/opencode", AgentState(true, "1.2.0", true, "")))
    assertEquals(AgentRowState.NeedsSignIn, catalogState(opencode, "/usr/local/bin/opencode", AgentState(true, "1.2.0", false, "")))
    assertEquals(AgentRowState.Found("1.2.0"), catalogState(opencode, "/usr/local/bin/opencode", AgentState(true, "1.2.0", null, "")))
    assertEquals(AgentRowState.Found(null), catalogState(opencode, "/usr/local/bin/opencode", null), "found, not asked yet")
    val needs = opencode.copy(minVersion = "0.4")
    assertEquals(AgentRowState.TooOld("0.3.1", "0.4"), catalogState(needs, "/x/opencode", AgentState(true, "0.3.1", true, "")))
    assertEquals(AgentRowState.TooOld("0.3.1", "0.4"), catalogState(needs, "/x/opencode", AgentState(true, "0.3.1", false, "")), "update first")
    assertEquals(AgentRowState.Ready("0.4.0"), catalogState(needs, "/x/opencode", AgentState(true, "0.4.0", true, "")))
    assertEquals(AgentRowState.Ready(null), catalogState(needs, "/x/opencode", AgentState(true, null, true, "")), "a version that is not known is not too old")
    assertEquals(AgentRowState.Ready(null), catalogState(needs, "/x/opencode", AgentState(true, "token=abc", true, "")), "a word that is no version is not kept")
    assertEquals(AgentRowState.Failed("did not answer as an agent does"), catalogState(opencode, "/x/opencode", AgentState(false, null, null, "did not answer as an agent does")))
    assertEquals(AgentRowState.NotSupported("2026-12-01"), catalogState(cursor, "/x/cursor-agent", AgentState(true, "1.0", true, "")))
    assertEquals(AgentRowState.NotSupported("2026-12-01"), catalogState(cursor, null, null))
    assertEquals(AgentRowState.NotSupported("2026-12-01"), catalogState(entry("grok"), "/x/grok", AgentState(true, "1.0", true, "")), "the user's word: Grok Build is not supported")
    assertEquals("antigravity", AGENT_CATALOG.filter { it.commands.isNotEmpty() }.last().id, "Antigravity, nice to have, comes last")
    assertEquals(AgentRowState.Ready("2.1.352"), catalogState(entry("claude"), "/x/claude", AgentState(true, "2.1.352", true, "")), "a built-in agent has j3's own way to start it")
    assertEquals(AgentRowState.TooOld("2.1.4", "2.1.327"), catalogState(entry("claude"), "/x/claude", AgentState(true, "2.1.4", true, "")))
  }

  @Test
  fun `P15D Codex - a failed check of the help is said as one, with Try again`() {
    val agy = AGENT_CATALOG.first { it.id == "antigravity" }
    val state = catalogState(agy, "/x/agy", AgentState(true, "1.2.6", null, HELP_CHECK_FAILED))
    assertEquals(AgentRowState.HelpCheckFailed("1.2.6"), state)
    assertEquals("Installed 1.2.6 · the check of its help failed", rowWords(state, "Antigravity"))
    assertEquals(RowTone.BAD, rowTone(state))
    assertEquals(listOf(RowControl.RETRY), rowControls(state, canSignIn = true))
    assertFalse("adds it" in rowWords(state, "Antigravity"))
  }

  @Test
  fun rowWords() {
    assertEquals("Ready · 2.1.4 · signed in", rowWords(AgentRowState.Ready("2.1.4")))
    assertEquals("Ready · signed in", rowWords(AgentRowState.Ready(null)))
    assertEquals("Needs sign-in", rowWords(AgentRowState.NeedsSignIn))
    assertEquals("Too old: 0.3.1, needs 0.4", rowWords(AgentRowState.TooOld("0.3.1", "0.4")))
    assertEquals("Not found on PATH", rowWords(AgentRowState.NotInstalled))
    assertEquals("Did not answer as an agent does", rowWords(AgentRowState.Failed("did not answer as an agent does")))
    assertEquals("Did not answer as an agent does", rowWords(AgentRowState.Failed("error: token=abc123 for someone@example.com")), "the row never shows what a program said")
    assertEquals("Not supported yet: has no ACP mode · checked 2026-12-01", rowWords(AgentRowState.NotSupported("2026-12-01")))
    assertEquals("Ready · 1.2.0 · sign-in not checked", rowWords(AgentRowState.Found("1.2.0")), "the Update board writes a found agent Ready")
    assertEquals("Ready · sign-in not checked", rowWords(AgentRowState.Found(null)))
    assertEquals("Ready · signed in", rowWords(AgentRowState.Ready("token=abc\nsigned in as someone")), "only a version is shown as one")
    assertEquals("Too old, needs 0.4", rowWords(AgentRowState.TooOld("a b", "0.4")))
  }

  @Test
  fun `the row's controls, its tone and its switch are the board's`() {
    fun labels(state: AgentRowState, signIn: Boolean = true) = rowControls(state, signIn).map { it.label to it.link }
    assertEquals(listOf("Configure" to false), labels(AgentRowState.Ready("1")))
    assertEquals(listOf("Configure" to false), labels(AgentRowState.Found("1")))
    assertEquals(listOf("Sign in in terminal" to false), labels(AgentRowState.NeedsSignIn))
    assertEquals(emptyList<Pair<String, Boolean>>(), labels(AgentRowState.NeedsSignIn, signIn = false), "drawn only once the sign-in command is confirmed")
    assertEquals(listOf("How to update" to true), labels(AgentRowState.TooOld("0.3.1", "0.4")))
    assertEquals(listOf("Locate…" to false, "How to install" to true), labels(AgentRowState.NotInstalled))
    assertEquals(listOf("Try again" to false), labels(AgentRowState.Failed("x")))
    assertEquals(emptyList<Pair<String, Boolean>>(), labels(AgentRowState.NotSupported("2026-12-01")))
    assertEquals(
      listOf(RowTone.GOOD, RowTone.GOOD, RowTone.ATTENTION, RowTone.ATTENTION, RowTone.DIM, RowTone.BAD, RowTone.DIM),
      listOf(AgentRowState.Ready("1"), AgentRowState.Found("1"), AgentRowState.NeedsSignIn, AgentRowState.TooOld("1", "2"), AgentRowState.NotInstalled, AgentRowState.Failed("x"), AgentRowState.NotSupported("d")).map { rowTone(it) },
    )
    assertTrue(hasSwitch(opencode) && hasSwitch(entry("claude")))
    assertFalse(hasSwitch(cursor), "the switch is there only for an agent that could run")
    assertEquals("Show in pickers", SHOW_IN_PICKERS)
  }

  @Test
  fun asBuiltIn() {
    assertEquals(opencode, asBuiltIn(CustomAgent("custom:1", "My OpenCode", listOf("opencode", "acp")), AGENT_CATALOG))
    assertEquals(opencode, asBuiltIn(CustomAgent("custom:1", "My OpenCode", listOf("/opt/homebrew/bin/opencode", "acp")), AGENT_CATALOG), "the program by its name")
    assertNull(asBuiltIn(CustomAgent("custom:1", "My OpenCode", listOf("opencode", "acp", "--x")), AGENT_CATALOG))
    assertNull(asBuiltIn(CustomAgent("custom:1", "My OpenCode", listOf("opencode")), AGENT_CATALOG))
    assertNull(asBuiltIn(CustomAgent("custom:1", "x", emptyList()), AGENT_CATALOG))
    assertNull(asBuiltIn(CustomAgent("custom:1", "x", listOf("opencode/", "acp")), AGENT_CATALOG))
    assertNull(asBuiltIn(CustomAgent("custom:1", "Cursor", listOf("cursor-agent", "acp")), AGENT_CATALOG), "an entry without a command stands for no one's agent")
    assertNull(asBuiltIn(CustomAgent("custom:1", "x", listOf("OpenCode", "acp")), AGENT_CATALOG))
    assertEquals(entry("copilot"), asBuiltIn(CustomAgent("custom:2", "c", listOf("copilot", "--acp", "--stdio")), AGENT_CATALOG))
  }

  @Test
  fun pickerAgents() {
    val order = AGENT_CATALOG.map { it.id }
    val states = mapOf(
      "claude" to AgentRowState.Ready("2.1.4"), "codex" to AgentRowState.Ready("0.48"), "opencode" to AgentRowState.Ready("1.0"),
      "gemini" to AgentRowState.NeedsSignIn, "cursor" to AgentRowState.NotSupported("2026-12-01"),
    )
    assertEquals(listOf("claude", "codex") to true, pickerAgents(states, setOf("claude", "codex"), order))
    assertEquals(listOf("claude", "codex") to true, pickerAgents(states, setOf("codex", "claude", "gemini", "cursor", "nobody"), order), "only a ready one, in the catalogue's order")
    assertEquals(listOf("claude", "codex") to false, pickerAgents(states - "opencode" - "gemini" - "cursor", setOf("claude", "codex"), listOf("claude", "codex")), "nothing is left for More agents…")
    assertEquals(listOf("codex", "claude") to false, pickerAgents(mapOf("claude" to AgentRowState.Found(null), "codex" to AgentRowState.Ready(null)), setOf("claude", "codex"), listOf("codex", "claude", "codex")))
    assertEquals(emptyList<String>() to true, pickerAgents(emptyMap(), setOf("claude"), order))
    assertEquals(emptyList<String>() to false, pickerAgents(emptyMap(), emptySet(), emptyList()))
    assertEquals("More agents…", MORE_AGENTS)
    assertEquals("1 needs sign-in", moreAgentsHint(states))
    assertEquals("2 need sign-in", moreAgentsHint(states + ("opencode" to AgentRowState.NeedsSignIn)))
    assertNull(moreAgentsHint(states - "gemini"))
  }

  @Test
  fun cannotResumeNotice() {
    assertEquals("OpenCode cannot resume a session; the next message starts a fresh one.", cannotResumeNotice("OpenCode"))
    assertEquals("My agent cannot resume a session; the next message starts a fresh one.", cannotResumeNotice(" My\nagent "))
    assertTrue(cannotResumeNotice("x".repeat(1_000_000)).length < 200)
  }

  @Test
  fun `P15C - after a restart, a catalogue agent's thread says it cannot resume, any other the sentence it had`() {
    assertEquals("OpenCode cannot resume a session; the next message starts a fresh one.", restartNotice("opencode", "OpenCode"))
    assertEquals(RESTARTED_NOTICE, restartNotice("claude", "Claude Code"))
    assertEquals(RESTARTED_NOTICE, restartNotice("custom:mine", "Mine"))
    assertEquals("The agent was restarted and does not remember the earlier messages in this thread.", RESTARTED_NOTICE)
  }

  @Test
  fun catalogDefinition() {
    val made = catalogDefinition(opencode)
    assertNotNull(made)
    assertEquals(Triple("opencode", "OpenCode", true), Triple(made!!.id, made.name, made.learnsModes))
    // An agent of j3's, not of the user's: no Remove button, and its modes come from its session.
    assertNull(made.custom)
    val way = made.probe as ProbeWay.Handshake
    assertNotNull(way.offers, "its --help is read before any handshake")
    assertNull(catalogDefinition(cursor), "no command, no agent")
    assertNull(catalogDefinition(entry("grok")), "Grok Build is not supported")
    assertNull(catalogDefinition(entry("claude")), "a built-in agent is j3's own definition")
  }

  @Test
  fun `P15C - an agent is asked for its handshake only when its --help names every word of its ACP command`() {
    // agy 1.2.6 lists its subcommands, and acp is not among them: `agy acp` could be taken as a prompt.
    val agy126 = "Usage of agy:\n  --print   Run a single prompt\nAvailable subcommands:\n  agent   List available agents\n  models  List available models\n"
    assertFalse(offersAcp(listOf("agy", "acp"), agy126))
    assertTrue(offersAcp(listOf("agy", "acp"), agy126 + "  agy acp   Run as an ACP agent\n"))
    // What `agy acp --help` prints: 1.5.22 names its ACP server; 1.2.6 prints its generic usage.
    assertTrue(offersAcp(listOf("agy", "acp"), "Usage: agy acp [flags]\n\nStart the Agent Client Protocol (ACP) stdio server\n"))
    assertFalse(offersAcp(listOf("agy", "acp"), "Usage of agy:\n  --add-dir   Add a directory to the workspace (repeatable) (default [])\n  --print   Run a single prompt non-interactively and print the response\nAvailable subcommands:\n  agent   List available agents\n  update  Update CLI\n"))
    val gemini = "      --acp                       Starts the agent in ACP mode  [boolean]\n"
    assertTrue(offersAcp(listOf("gemini", "--acp"), gemini))
    // A longer flag, or the word in capitals, is not the word.
    assertFalse(offersAcp(listOf("gemini", "--acp"), "      --experimental-acp   Starts the agent in ACP mode\n"))
    assertFalse(offersAcp(listOf("opencode", "acp"), "Runs ACP servers"))
    // Every word is needed.
    assertFalse(offersAcp(listOf("copilot", "--acp", "--stdio"), "  --acp  Start as an ACP server\n"))
    assertTrue(offersAcp(listOf("copilot", "--acp", "--stdio"), "  --acp  Start as an ACP server\n  --stdio  Over stdio\n"))
    assertTrue(offersAcp(listOf("opencode", "acp"), "Commands:\n  opencode acp   start ACP (Agent Client Protocol) server\n"))
    // A help that rejects the words names them too, but not as the command's own.
    assertFalse(offersAcp(listOf("agy", "acp"), "Unknown command: acp\nUsage of agy:\n"))
    assertFalse(offersAcp(listOf("agy", "acp"), "acp is not supported"))
    assertFalse(offersAcp(listOf("gemini", "--acp"), "Unknown arguments: --acp\n  --help  Show help\n"))
    assertTrue(offersAcp(listOf("gemini", "--acp"), "  -a, --acp   Starts the agent in ACP mode\n"))
    assertTrue(offersAcp(listOf("/opt/bin/agy", "acp"), "Usage: agy acp [flags]\n"))
    // A command of flags alone is asked with the program's own help; one with a word, with the word's.
    assertEquals(listOf("gemini", "--help"), helpArgv(listOf("gemini", "--acp")))
    assertEquals(listOf("copilot", "--help"), helpArgv(listOf("copilot", "--acp", "--stdio")))
    assertEquals(listOf("/x/agy", "acp", "--help"), helpArgv(listOf("/x/agy", "acp")))
    // No help: not asked.
    assertFalse(offersAcp(listOf("agy", "acp"), null))
    assertFalse(offersAcp(listOf("agy"), "agy"))
  }

  @Test
  fun `P15C - the program of a catalogue agent is the first word of its command, and asked for its version`() {
    assertEquals(listOf("opencode", "gemini", "copilot", "agy", null, null), listOf("opencode", "gemini", "copilot", "antigravity", "cursor", "grok").map { j3.settings.cliName(it) })
  }

  @Test
  fun `P15C - a program whose help names no ACP mode is a row that is not supported yet`() {
    val agy = entry("antigravity")
    // The vendor's page names `agy acp`: the installed version lacks it, and an update adds it.
    assertEquals(AgentRowState.NoAcpMode("1.2.6"), catalogState(agy, "/x/agy", AgentState(true, "1.2.6", null, NO_ACP_MODE)))
    assertEquals("Installed 1.2.6 has no ACP mode · an update of Antigravity adds it", rowWords(AgentRowState.NoAcpMode("1.2.6"), "Antigravity"))
    assertEquals("Installed version has no ACP mode · an update of Antigravity adds it", rowWords(AgentRowState.NoAcpMode(null), "Antigravity"))
    assertEquals(RowTone.ATTENTION, rowTone(AgentRowState.NoAcpMode("1.2.6")))
    assertEquals(listOf(RowControl.UPDATE), rowControls(AgentRowState.NoAcpMode("1.2.6"), canSignIn = true))
    assertTrue(handshakeFailed(AgentState(true, null, null, NO_ACP_MODE)), "no Use on the welcome page, no Ready")
  }

  @Test
  fun `restartNotice uses canResume when known and Antigravity sets usageCommand`() {
    assertEquals(RESTARTED_NOTICE, restartNotice("antigravity", "Antigravity", canResume = true))
    assertEquals(cannotResumeNotice("Antigravity"), restartNotice("antigravity", "Antigravity", canResume = false))
    // Fallback when canResume is unknown keeps previous catalogue rule.
    assertEquals(cannotResumeNotice("OpenCode"), restartNotice("opencode", "OpenCode"))
    assertEquals(RESTARTED_NOTICE, restartNotice("claude", "Claude Code"))

    val agyEntry = entry("antigravity")
    assertEquals("/usage", agyEntry.usageCommand)
    assertEquals("/usage", catalogDefinition(agyEntry)?.usageCommand)
  }
}
