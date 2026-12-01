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
      assertNull(it.minVersion, "no vendor's page names a version that is needed: ${it.id}")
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
    assertEquals(AgentRowState.Ready("2.1.4"), catalogState(entry("claude"), "/x/claude", AgentState(true, "2.1.4", true, "")), "a built-in agent has j3's own way to start it")
  }

  @Test
  fun versionAtLeast() {
    assertTrue(versionAtLeast("0.10.0", "0.9"))
    assertTrue(versionAtLeast("1.0.0-beta.1", "1.0.0"), "the number decides")
    assertFalse(versionAtLeast("0.3.1", "0.4"))
    assertTrue(versionAtLeast("0.4", "0.4.0"))
    assertTrue(versionAtLeast("v2.1", "2.0.9"))
    assertFalse(versionAtLeast("2", "2.0.1"))
    assertTrue(versionAtLeast("2026.10.08", "2026.9.30"))
    assertFalse(versionAtLeast("", "0.4"))
    assertFalse(versionAtLeast("latest", "0.4"))
    assertTrue(versionAtLeast("0.1", ""), "nothing is asked for")
    assertTrue(versionAtLeast("0.1", "soon"))
    assertFalse(versionAtLeast("99999999999999999999.1", "1"), "a number beyond sense is no version")
    assertFalse(versionAtLeast("1.".repeat(1_000_000), "1"))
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
    assertEquals("Found · 1.2.0 · sign-in not checked", rowWords(AgentRowState.Found("1.2.0")))
    assertEquals("Found · sign-in not checked", rowWords(AgentRowState.Found(null)))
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
  fun catalogDefinition() {
    val made = catalogDefinition(opencode) { mapOf("PATH" to "/nowhere") }
    assertNotNull(made)
    assertEquals(Triple("opencode", "OpenCode", true), Triple(made!!.id, made.name, made.learnsModes))
    assertEquals(listOf("opencode", "acp"), made.custom?.command)
    assertNull(catalogDefinition(cursor) { emptyMap() }, "no command, no agent")
    assertNull(catalogDefinition(entry("claude")) { emptyMap() }, "a built-in agent is j3's own definition")
  }
}
