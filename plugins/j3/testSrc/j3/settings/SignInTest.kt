package j3.settings

import j3.agents.AgentState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

class SignInTest {
  @Test
  fun `the sign-in argv is the agent's own, from its definition, and none means no button`() {
    assertEquals(listOf("claude"), signInArgv("claude", null))
    assertEquals(listOf("codex", "login"), signInArgv("codex", null))
    // From the catalogue's `loginCommand`.
    assertEquals(listOf("opencode", "auth", "login"), signInArgv("opencode", null))
    assertNull(signInArgv("gemini", null), "the vendor names no sign-in command")
    assertNull(signInArgv("copilot", null), "a sign-in inside the program is no argv")
    assertNull(signInArgv("custom:mine", null))
    assertNull(signInArgv("replay", null))
    // A program the user located stands in the first word's place, as one word whatever it holds.
    assertEquals(listOf("/opt/my tools/co'dex; rm -rf ~", "login"), signInArgv("codex", "/opt/my tools/co'dex; rm -rf ~"))
  }

  @Test
  fun `a row that is not signed in offers the sign-in, and after it the row says what the handshake says`() {
    val home = "/Users/someone"
    val cli = CliInfo("/usr/local/bin/codex", "0.71.0", located = false)
    fun known(signedIn: Boolean?) = AgentCheck.Known(AgentState(true, "1.0", signedIn, ""))
    val codex = AgentShown("codex", "Codex")
    val notSigned = agentRow(codex, known(false), cli, home)
    assertEquals("0.71.0 · /usr/local/bin/codex · not signed in", notSigned.line)
    assertEquals(listOf(AgentButton.SIGN_IN, AgentButton.CONFIGURE), notSigned.buttons)
    // Signed in, or not checked: no sign-in button.
    assertEquals(listOf(AgentButton.CONFIGURE), agentRow(codex, known(true), cli, home).buttons)
    assertEquals(listOf(AgentButton.CONFIGURE), agentRow(codex, known(null), cli, home).buttons)
    // After the tab closed: still not signed in, with Try again in place of the first button.
    val still = agentRow(codex, known(false), cli, home, after = SignedIn.NO)
    assertEquals("0.71.0 · /usr/local/bin/codex · still not signed in", still.line)
    assertEquals(listOf(AgentButton.TRY_AGAIN, AgentButton.CONFIGURE), still.buttons)
    // Signed in now: the row says so and offers nothing more.
    val done = agentRow(codex, known(true), cli, home, after = SignedIn.NO)
    assertEquals("0.71.0 · /usr/local/bin/codex · signed in", done.line)
    assertEquals(listOf(AgentButton.CONFIGURE), done.buttons)
    assertEquals("Sign in in a terminal", AgentButton.SIGN_IN.label)
    assertEquals("Try again", AgentButton.TRY_AGAIN.label)
  }

  @Test
  fun `the sign-in runs the argv itself, never a line of a shell, shown with a stand-in program on the test's own PATH`(@TempDir dir: Path) {
    val bin = Files.createDirectories(dir.resolve("bin"))
    val said = dir.resolve("said.txt")
    // The stand-in writes each word it was given on a line of its own.
    Files.writeString(bin.resolve("codex"), "#!/bin/sh\nfor a in \"\$@\"; do printf '%s\\n' \"\$a\"; done > '$said'\n")
    bin.resolve("codex").toFile().setExecutable(true)
    val env = mapOf("PATH" to "$bin:/usr/bin:/bin")
    // The program is found on the PATH the agent is run with, not on j3's own.
    val start = signInStart(signInArgv("codex", null)!!, env, dir.toString())!!
    assertEquals(listOf(bin.resolve("codex").toString(), "login"), start.argv)
    assertEquals(dir.toString(), start.folder)
    assertEquals(env, start.env)
    fun run(argv: List<String>) {
      val process = ProcessBuilder(argv).directory(dir.toFile()).apply { environment().clear(); environment().putAll(env) }.start()
      assertTrue(process.waitFor(10, TimeUnit.SECONDS))
    }
    run(start.argv)
    assertEquals(listOf("login"), Files.readAllLines(said))
    // With words a shell would read: they reach the program as they are.
    val odd = signInStart(listOf("codex", "a b", "\$(touch x)", "'q'"), env, dir.toString())!!
    run(odd.argv)
    assertEquals(listOf("a b", "\$(touch x)", "'q'"), Files.readAllLines(said))
    // A program that is on no folder of that PATH: nothing starts.
    assertNull(signInStart(listOf("codex", "login"), mapOf("PATH" to "/usr/bin:/bin"), dir.toString()))
    assertNull(signInStart(emptyList(), env, dir.toString()))
    // A whole path is taken as it is, when it is a program.
    assertEquals(start.argv, signInStart(listOf(bin.resolve("codex").toString(), "login"), mapOf("PATH" to "/usr/bin"), dir.toString())!!.argv)
    assertTrue(Files.notExists(dir.resolve("x")))
  }

  @Test
  fun `the agent is asked again only once the sign-in program has ended, or after a wait`() {
    var checks = 0
    val running = ArrayDeque(listOf(true, true, false))
    assertTrue(awaitEnd({ checks++; running.removeFirstOrNull() ?: false }, timeoutMs = 5_000, stepMs = 1))
    assertEquals(3, checks)
    // A program that does not end: given up after the wait, and the agent is asked all the same.
    assertEquals(false, awaitEnd({ true }, timeoutMs = 30, stepMs = 5))
  }

  @Test
  fun `the platform does not write the start of a sign-in terminal, its words and environment, to the log`() {
    quietTerminalStarts()
    val logger = java.util.logging.Logger.getLogger(TERMINAL_START_LOGGER)
    assertTrue(!logger.isLoggable(java.util.logging.Level.INFO))
    assertTrue(logger.isLoggable(java.util.logging.Level.WARNING))
  }
}
