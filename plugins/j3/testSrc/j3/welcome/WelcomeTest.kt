package j3.welcome

import j3.agents.AgentState
import j3.settings.AgentCheck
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
    assertNull(signInOf("custom:mine"))
    assertNull(signInOf("replay"))
  }

  @Test
  fun `a row offers nothing while it is checked, sign-in when the agent did not say it is signed in, and use`() {
    fun known(found: Boolean, signedIn: Boolean?) = AgentCheck.Known(AgentState(found, null, signedIn, ""))
    assertEquals(emptyList<WelcomeAction>(), welcomeActions("codex", null))
    assertEquals(emptyList<WelcomeAction>(), welcomeActions("codex", AgentCheck.Checking))
    assertEquals(listOf(WelcomeAction.USE), welcomeActions("codex", known(true, true)))
    assertEquals(listOf(WelcomeAction.SIGN_IN, WelcomeAction.USE), welcomeActions("codex", known(true, false)))
    assertEquals(listOf(WelcomeAction.SIGN_IN, WelcomeAction.USE), welcomeActions("claude", known(true, null)))
    // Not found: there is nothing to sign in to yet.
    assertEquals(listOf(WelcomeAction.USE), welcomeActions("claude", known(false, null)))
    assertEquals(listOf(WelcomeAction.USE), welcomeActions("custom:mine", known(true, null)))
  }

  @Test
  fun `the page lists the user's agents and not the one that plays recorded turns`() {
    assertEquals(listOf("claude" to "Claude Code", "custom:a" to "A"), welcomeAgents(listOf("claude" to "Claude Code", "replay" to "Replay", "custom:a" to "A")))
  }
}
