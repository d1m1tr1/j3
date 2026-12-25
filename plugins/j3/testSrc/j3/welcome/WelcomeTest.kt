package j3.welcome

import j3.agents.AgentState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WelcomeTest {
  @Test
  fun `the welcome page shows by itself only when j3 never had a thread and the settings were read`() {
    assertTrue(welcomeShown(loaded = true, welcomed = false, threads = 0, forced = false))
    // Not on the defaults: the file may say that the page was left.
    assertFalse(welcomeShown(loaded = false, welcomed = false, threads = 0, forced = false))
    assertFalse(welcomeShown(loaded = true, welcomed = true, threads = 0, forced = false))
    assertFalse(welcomeShown(loaded = true, welcomed = false, threads = 2, forced = false))
    // Asked for from the settings: it shows whatever else holds.
    assertTrue(welcomeShown(loaded = true, welcomed = true, threads = 2, forced = true))
  }

  @Test
  fun `signing in is the agent's own command, and j3 knows none for an agent the user added`() {
    assertEquals("claude", signInOf("claude")?.command)
    assertEquals("codex login", signInOf("codex")?.command)
    assertEquals("agy acp --login", signInOf("antigravity")?.command)
    assertNull(signInOf("custom:mine"))
    assertNull(signInOf("replay"))
  }

  @Test
  fun `a row offers nothing while it is checked, sign-in when the agent did not say it is signed in, and use`() {
    fun known(id: String, found: Boolean, signedIn: Boolean?): j3.agents.Readiness {
      val program = if (j3.settings.cliName(id) == null) null else if (!found) j3.agents.ProgramFound.Missing
                    else j3.agents.ProgramFound.There(j3.agents.InstalledProgram(id, "/x/$id", "/x/$id", j3.agents.FileMark("/x/$id", 1, 1), located = false, script = false))
      return j3.agents.Readiness(id, program, null, null, AgentState(found, null, signedIn, ""))
    }
    assertEquals(emptyList<WelcomeAction>(), welcomeActions("codex", null))
    assertEquals(emptyList<WelcomeAction>(), welcomeActions("codex", j3.agents.Readiness("codex", null, null, null, null)))
    assertEquals(listOf(WelcomeAction.USE), welcomeActions("codex", known("codex", true, true)))
    assertEquals(listOf(WelcomeAction.SIGN_IN, WelcomeAction.USE), welcomeActions("codex", known("codex", true, false)))
    assertEquals(listOf(WelcomeAction.SIGN_IN, WelcomeAction.USE), welcomeActions("claude", known("claude", true, null)))
    // Not found: there is nothing to sign in to yet, and nothing to use: the vendor's page says how to install it.
    assertEquals(listOf(WelcomeAction.INSTALL), welcomeActions("claude", known("claude", false, null)))
    assertEquals(listOf(WelcomeAction.INSTALL), welcomeActions("antigravity", known("antigravity", false, null)))
    assertEquals(listOf(WelcomeAction.SIGN_IN, WelcomeAction.USE), welcomeActions("antigravity", known("antigravity", true, false)))
    assertEquals(listOf(WelcomeAction.USE), welcomeActions("custom:mine", known("custom:mine", true, null)))
  }

  @Test
  fun `the page lists the user's agents and not the one that plays recorded turns`() {
    assertEquals(listOf("claude" to "Claude Code", "custom:a" to "A"), welcomeAgents(listOf("claude" to "Claude Code", "replay" to "Replay", "custom:a" to "A")))
  }

  @Test
  fun `AG1 - Antigravity's row has its letter mark, its program, its page and its sign-in`() {
    assertEquals(j3.settings.AgentMark("A", 0x3A2436, 0xD571B5), j3.settings.agentMark("antigravity", "Antigravity"))
    assertEquals("agy", j3.settings.cliName("antigravity"))
    assertEquals("https://antigravity.google/docs/install?tab=cli", j3.settings.installPage("antigravity"))
    assertEquals(listOf("agy", "acp", "--login"), j3.settings.signInArgv("antigravity", null))
    assertEquals("How to install", WelcomeAction.INSTALL.label)
  }

  private val names = listOf("claude" to "Claude Code", "codex" to "Codex", "opencode" to "OpenCode", "gemini" to "Gemini CLI", "copilot" to "GitHub Copilot CLI", "antigravity" to "Antigravity")

  private fun ready(id: String, version: String?, signedIn: Boolean? = null, updates: Boolean = false, there: Boolean = version != null): j3.agents.Readiness {
    val path = "/x/$id"
    val found = if (there) j3.agents.ProgramFound.There(j3.agents.InstalledProgram(id, path, path, j3.agents.FileMark(path, 1, 1), located = false, script = false)) else j3.agents.ProgramFound.Missing
    return j3.agents.Readiness(id, found, version, j3.agents.minimumOf(id), AgentState(there, null, signedIn, ""), updates)
  }
  private fun groups(ready: List<j3.agents.Readiness>, hidden: Set<String> = emptySet(), chosen: String? = null) = welcomeGroups(names, ready.associateBy { it.agentId }, hidden, chosen) { it != "gemini" }
  private val nothing = names.map { ready(it.first, null) }
  private fun with(vararg found: j3.agents.Readiness) = nothing.filter { n -> found.none { it.agentId == n.agentId } } + found

  @Test
  fun `V10 - nothing was found - every agent with its maker and its account, by the alphabet`() {
    val shown = groups(nothing)
    assertTrue(shown.none)
    assertEquals(listOf("Antigravity", "Claude Code", "Codex", "Gemini CLI", "GitHub Copilot CLI", "OpenCode"), shown.others.map { it.name })
    assertEquals(
      listOf(
        "By Google · free plan with a personal Google account", "By Anthropic · needs a paid Claude plan or a Console account", "By OpenAI · needs a ChatGPT plan or an API key",
        "By Google · needs a Gemini Code Assist licence of a company", "By GitHub · needs a Copilot subscription", "By Anomaly · works with the model service you choose",
      ), shown.others.map { it.line },
    )
    assertEquals(listOf("gemini"), shown.others.filter { !it.installs }.map { it.id })
    assertEquals(listOf("antigravity", "claude", "codex"), shown.others.filter { it.plans != null }.map { it.id })
  }

  @Test
  fun `V10 - those that were found come first, and new threads use the first accepted one that is on`() {
    val found = with(ready("claude", "2.1.357"), ready("opencode", "2.6.7", signedIn = false), ready("codex", "0.160.0", updates = true))
    val shown = groups(found)
    assertEquals(listOf("claude", "codex", "opencode"), shown.installed.map { it.row.id })
    val (claude, codex, opencode) = shown.installed
    assertEquals("Found · 2.1.357 · sign-in not checked", claude.row.line)
    assertEquals(listOf(WelcomeAction.SIGN_IN, WelcomeAction.USE) to true, claude.offers to claude.used)
    assertEquals("Found · 2.6.7 · not signed in", opencode.row.line)
    assertEquals("Too old: 0.160.0, needs 0.166.0", codex.row.line)
    assertEquals(listOf(WelcomeAction.RUN_UPDATE), codex.offers)
    assertEquals(j3.settings.PickerSwitch(false, false, "Update Codex first."), codex.switch)
    assertEquals(listOf("Antigravity", "Gemini CLI", "GitHub Copilot CLI"), shown.others.map { it.name })
    // The user's choice, also when it is not the first; and one that is off is not taken by itself.
    assertEquals(listOf("opencode"), groups(found, chosen = "opencode").installed.filter { it.used }.map { it.row.id })
    val off = groups(found, hidden = setOf("claude"))
    assertEquals(listOf("opencode"), off.installed.filter { it.used }.map { it.row.id })
    assertEquals(j3.settings.PickerSwitch(false, true), off.installed.first().switch)
    // An agent that is off is not one to use.
    assertEquals(listOf(WelcomeAction.SIGN_IN), off.installed.first().offers)
    assertEquals(listOf(WelcomeAction.UPDATE), groups(with(ready("codex", "0.160.0"))).installed.single().offers)
  }

  @Test
  fun `V10 - while j3 looks the page says so, and what was found is there already`() {
    val nobody = groups(emptyList())
    assertTrue(nobody.looking)
    assertFalse(nobody.none)
    assertEquals(listOf("Checking…", "Checking…") to 4, nobody.installed.map { it.row.line } to nobody.more)
    assertTrue(nobody.others.isEmpty())
    val some = groups(listOf(ready("claude", "2.1.357"), ready("codex", null)))
    assertEquals(listOf("Found · 2.1.357 · sign-in not checked", "Checking…") to 3, some.installed.map { it.row.line } to some.more)
    // The program is found, and whether it is an agent is still asked.
    assertTrue(groups(with(ready("claude", "2.1.357").copy(check = null))).looking)
  }

  @Test
  fun `an agent of the user's own stands with the installed ones`() {
    val all = names + ("custom:a" to "A")
    val shown = welcomeGroups(all, (nothing + j3.agents.Readiness("custom:a", null, null, null, AgentState(true, null, null, ""))).associateBy { it.agentId }, emptySet(), null) { true }
    assertEquals(listOf("custom:a"), shown.installed.map { it.row.id })
    assertTrue(shown.installed.single().used)
  }
}
