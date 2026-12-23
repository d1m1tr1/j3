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
}
