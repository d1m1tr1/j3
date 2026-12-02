package j3.settings

import j3.agents.AgentState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

class AgentFactsTest {
  private fun program(dir: Path, name: String = "claude"): Path =
    Files.createFile(dir.resolve(name), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwxr-xr-x")))

  @Test
  fun versionIn() {
    assertEquals("2.4.1", versionIn("2.4.1 (Claude Code)"))
    assertEquals("0.71.0", versionIn("codex-cli 0.71.0"))
    assertEquals("2.12.1-beta.3", versionIn("tool v2.12.1-beta.3\n"))
    assertNull(versionIn("no version here"))
    assertNull(versionIn("sk-0123456789abcdef0123456789abcdef01234567"), "a 40-character token")
    assertNull(versionIn("0123456789012345678901234567890123456789"))
    assertNull(versionIn("1.2.3.4.5 1234567.1 1.2.3-BETA key=1.2.3"), "a word that only holds a version is none")
    assertNull(versionIn(""))
    assertNull(versionIn(" ".repeat(5_000) + "1.2.3"), "only the first 4 KiB are looked at")
    assertEquals("1.0", versionIn("Signed in as someone@example.com\n1.0"), "the version, and nothing else of the line")
    val began = System.nanoTime()
    for (hostile in listOf("1.".repeat(2_000_000), "\n".repeat(3_000_000), "9".repeat(3_000_000), ("1.2.3-" + "a".repeat(20) + " ").repeat(100_000), "\u0000".repeat(1_000_000))) assertNull(versionIn(hostile))
    assertTrue((System.nanoTime() - began) / 1_000_000 < 2_000)
  }

  @Test
  fun programProblem(@TempDir dir: Path) {
    assertNull(programProblem(program(dir).toString()))
    for (bad in listOf("claude", "bin/claude", "", "  ", "~/bin/claude", "/a\u0000b", "/a\nb", "/" + "x".repeat(5_000))) assertEquals("Give the whole path of the program.", programProblem(bad), bad.take(20))
    val gone = dir.resolve("gone").toString()
    assertEquals("$gone was not found.", programProblem(gone))
    val plain = Files.createFile(dir.resolve("notes.txt"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-r--r--"))).toString()
    assertEquals("$plain cannot be started: it is not an executable file.", programProblem(plain))
    assertEquals("$dir cannot be started: it is not an executable file.", programProblem(dir.toString()), "a folder")
  }

  @Test
  fun shortPath() {
    assertEquals("~/.local/bin/claude", shortPath("/Users/x/.local/bin/claude", "/Users/x"))
    assertEquals("~/.local/bin/claude", shortPath("/Users/x/.local/bin/claude", "/Users/x/"))
    assertEquals("/usr/local/bin/claude", shortPath("/usr/local/bin/claude", "/Users/x"))
    assertEquals("/Users/xy/bin/claude", shortPath("/Users/xy/bin/claude", "/Users/x"), "another folder that begins the same")
    assertEquals("~", shortPath("/Users/x", "/Users/x"))
    assertEquals("/a/b", shortPath("/a/b", ""))
    assertEquals("/a/b", shortPath("/a/b", "/"))
    assertEquals("/a b", shortPath("/a\nb", "/Users/x"))
    assertTrue(shortPath("/Users/x/" + "p".repeat(100_000), "/Users/x").length <= 500)
  }

  @Test
  fun agentMark() {
    assertEquals(AgentMark("C", 0x3A2A22, 0xE8A25C), agentMark("claude", "Claude"))
    assertEquals(AgentMark("X", 0x22303A, 0x8FC4E8), agentMark("codex", "Codex"))
    assertEquals(AgentMark("O", 0x2B2D30, 0xB4B8BF), agentMark("custom-1", " opencode"))
    assertEquals(AgentMark("?", 0x2B2D30, 0xB4B8BF), agentMark("custom-2", " \n"))
  }

  @Test
  fun `Codex on b0788fc268 - a word that is cut where the reading stopped is no word of the output`() {
    val cut = (" ".repeat(4_091) + "1.2.3-secretvalue").toByteArray()
    // 4,096 bytes are kept of 4,097 read: the last word goes on past them, and is dropped whole.
    assertEquals("", wholeWords(cut.copyOf(4_097), 4_096).trim())
    assertNull(versionIn(wholeWords(cut.copyOf(4_097), 4_096)))
    // Output that ends within what is read is whole, and so is one that ends in a blank where the reading stopped.
    assertEquals("claude 2.4.1\n", wholeWords("claude 2.4.1\n".toByteArray(), 4_096))
    assertEquals("2.4.1", versionIn(wholeWords(("2.4.1 " + "x".repeat(5_000)).toByteArray().copyOf(4_097), 4_096)))
    assertEquals("ab ", wholeWords("ab cd".toByteArray(), 3))
    assertEquals("ab", wholeWords("ab cd".toByteArray(), 2).trim())
    assertEquals("", wholeWords("abcdef".toByteArray(), 3))
  }

  @Test
  fun `the row of a built-in agent`(@TempDir dir: Path) {
    val home = dir.toString()
    val path = program(Files.createDirectories(dir.resolve(".local/bin"))).toString()
    val configure = listOf(AgentButton.CONFIGURE)
    val locate = listOf(AgentButton.LOCATE, AgentButton.INSTALL)
    assertEquals(AgentRowFacts("Checking…", null, emptyList()), agentRowFacts(null, null, home))
    assertEquals(AgentRowFacts("2.4.1 · ~/.local/bin/claude · signed in", AgentDot.READY, configure), agentRowFacts(CliInfo(path, "2.4.1", false), AgentState(true, "1.0", true, ""), home))
    assertEquals(AgentRowFacts("2.4.1 · ~/.local/bin/claude · not signed in", AgentDot.ATTENTION, configure), agentRowFacts(CliInfo(path, "2.4.1", false), AgentState(true, null, false, ""), home))
    assertEquals(AgentRowFacts("~/.local/bin/claude · sign-in not checked", AgentDot.READY, configure), agentRowFacts(CliInfo(path, null, true), AgentState(true, null, null, "x"), home))
    assertEquals(AgentRowFacts("2.4.1 · ~/.local/bin/claude", AgentDot.READY, configure), agentRowFacts(CliInfo(path, "2.4.1", false), null, home), "the handshake still runs")
    assertEquals(AgentRowFacts("~/.local/bin/claude · signed in", AgentDot.READY, configure), agentRowFacts(CliInfo(path, "not-a-version token", false), AgentState(true, null, true, ""), home), "only a word that is a version is shown")
    assertEquals(AgentRowFacts("Not found on PATH", null, locate), agentRowFacts(CliInfo(null, null, false), AgentState(true, null, true, ""), home))
    assertEquals(AgentRowFacts("Not found at ~/gone/claude", null, locate), agentRowFacts(CliInfo("$home/gone/claude", null, true), null, home), "a located program that has since gone")
    assertEquals(listOf("Sign in in a terminal", "Try again", "Configure", "Locate…", "How to install", "Remove", "How to update", "Update", "Open terminal", "Try again"), AgentButton.entries.map { it.label })
    assertEquals(AgentRowFacts("opencode acp", AgentDot.READY, listOf(AgentButton.CONFIGURE, AgentButton.REMOVE)), customRowFacts(listOf("opencode", "acp"), null))
    assertEquals(AgentRowFacts("opencode was not found on PATH.", null, listOf(AgentButton.CONFIGURE, AgentButton.REMOVE)), customRowFacts(listOf("opencode", "acp"), "opencode was not found on PATH."))
    assertEquals("signed in", signInPhrase(AgentState(true, null, true, "an account's name would stand here")), "never the handshake's text for an agent that answered")
  }

  @Test
  fun `where to install, and the program's name`() {
    assertEquals("https://code.claude.com/docs", installPage("claude"))
    assertEquals("https://github.com/openai/codex#readme", installPage("codex"))
    assertNull(installPage("custom-1"))
    assertEquals("claude", cliName("claude"))
    assertEquals("codex", cliName("codex"))
    assertNull(cliName("replay"))
  }

  @Test
  fun withProgram(@TempDir dir: Path) {
    val bin = Files.createDirectories(dir.resolve("bin"))
    val path = program(bin).toString()
    assertEquals(mapOf("PATH" to "$bin:/usr/bin:/bin", "A" to "1"), withProgram(mapOf("PATH" to "/usr/bin:/bin", "A" to "1"), path))
    assertEquals(mapOf("PATH" to "$bin:/usr/bin"), withProgram(mapOf("PATH" to "/usr/bin:$bin:"), path), "once, and first")
    assertEquals(mapOf("PATH" to "$bin"), withProgram(emptyMap(), path))
    val env = mapOf("PATH" to "/usr/bin")
    assertSame(env, withProgram(env, null))
    assertSame(env, withProgram(env, dir.resolve("gone").toString()), "nothing is put on the PATH for a program that is gone")
    assertSame(env, withProgram(env, "relative/claude"))
  }

  @Test
  fun `Codex on 6c87ccf - nothing a handshake or a program printed is shown but a version with a dot in it`(@TempDir dir: Path) {
    val home = dir.toString()
    val path = program(Files.createDirectories(dir.resolve("bin"))).toString()
    val row = agentRowFacts(CliInfo(path, "2.4.1", false), AgentState(false, null, null, "Account: alice@example.com"), home)
    assertEquals(AgentRowFacts("2.4.1 · ~/bin/claude · the adapter did not start", null, listOf(AgentButton.CONFIGURE)), row, "and it is not called ready")
    assertEquals("the adapter did not start", signInPhrase(AgentState(false, null, null, "")))
    assertNull(versionIn("Verification code: 123456"), "a number alone can be a code")
    assertNull(versionIn("7"))
    assertNull(versionIn(" ".repeat(4_091) + "1.2.3-secretvalue"), "a word that goes on past what is read is not a version")
    assertNull(versionIn("x".repeat(4_090) + " 1.2.34"))
    assertEquals("1.2.3", versionIn(" ".repeat(4_090) + "1.2.3"))
    assertEquals("1.2.3", versionIn("v1.2.3,"))
    assertEquals("2.4.1", versionIn("claude (2.4.1)"))
    assertEquals("1.2.3", versionIn("[1.2.3],"))
    assertEquals("0.71.0", versionIn("codex-cli 0.71.0;"))
    val odd = program(Files.createDirectories(dir.resolve("a:b"))).toString()
    val env = mapOf("PATH" to "/usr/bin")
    assertSame(env, withProgram(env, odd), "a folder that would be read as two entries is put on no PATH")
  }

  @Test
  fun `AG1 - a program that is there and did not answer the handshake is not ready, and its rows say so`() {
    val home = "/Users/me"
    val path = "$home/.local/bin/agy"
    val exited = AgentState(true, null, null, "exited before it answered (code 2)")
    assertEquals(true, j3.agents.handshakeFailed(exited))
    assertEquals(true, j3.agents.handshakeFailed(AgentState(true, null, null, "did not answer in time")))
    assertEquals(false, j3.agents.handshakeFailed(AgentState(true, "1.0", null, "sign-in not checked")))
    assertEquals(false, j3.agents.handshakeFailed(AgentState(true, null, null, "its adapter is downloaded when the first thread starts")))
    assertEquals(false, j3.agents.handshakeFailed(AgentState(false, null, null, "did not answer in time")))
    assertEquals(AgentRowFacts("1.2.6 · ~/.local/bin/agy · did not answer as an agent does", null, listOf(AgentButton.CONFIGURE)),
                 agentRowFacts(CliInfo(path, "1.2.6", false), exited, home))
    assertEquals(WelcomeAgentRow("antigravity", "Antigravity", AgentDot.OFF, "Found · exited before it answered (code 2)"),
                 welcomeAgentRow("antigravity", "Antigravity", AgentCheck.Known(exited)))
    assertEquals(emptyList<j3.welcome.WelcomeAction>(), j3.welcome.welcomeActions("antigravity", AgentCheck.Known(exited)))
  }

  private fun entry(id: String) = j3.agents.AGENT_CATALOG.first { it.id == id }
  private fun known(found: Boolean, version: String?, signedIn: Boolean?, detail: String = "") = AgentCheck.Known(AgentState(found, version, signedIn, detail))

  @Test
  fun `P15C - each catalogue row says what the Agents board says, with its controls and its switch`() {
    val cli = CliInfo("/x/bin/claude", "2.1.4", located = false)
    // Ready: the program's version, signed in, Configure, the switch on.
    assertEquals(
      AgentsPageRow("claude", "Claude Code", j3.agents.catalogMark(entry("claude")), "Ready · 2.1.4 · signed in", j3.agents.RowTone.GOOD,
                    listOf(RowAction(AgentButton.CONFIGURE, "Configure", false)), PickerSwitch(on = true, enabled = true)),
      catalogPageRow(entry("claude"), "Claude Code", known(true, "0.112.0", true), cli, hidden = emptySet()),
    )
    // Hidden by the user: the switch is off, and still can be pressed.
    assertEquals(PickerSwitch(on = false, enabled = true), catalogPageRow(entry("claude"), "Claude Code", known(true, null, true), cli, hidden = setOf("claude")).switch)
    // Needs sign-in, with a confirmed sign-in command.
    val opencode = catalogPageRow(entry("opencode"), "OpenCode", known(true, null, false), CliInfo("/x/opencode", null, false), emptySet())
    assertEquals("Needs sign-in" to j3.agents.RowTone.ATTENTION, opencode.words to opencode.tone)
    assertEquals(listOf(RowAction(AgentButton.SIGN_IN, "Sign in in terminal", false)), opencode.actions)
    // Not found: Locate… and the link How to install; the switch is off and cannot be pressed.
    val gone = catalogPageRow(entry("gemini"), "Gemini CLI", known(false, null, null, "Gemini CLI was not found on your PATH."), CliInfo(null, null, false), emptySet())
    assertEquals("Not found on PATH", gone.words)
    assertEquals(listOf(RowAction(AgentButton.LOCATE, "Locate…", false), RowAction(AgentButton.INSTALL, "How to install", true)), gone.actions)
    assertEquals(PickerSwitch(on = false, enabled = false), gone.switch)
    // Failed: the one sentence and Try again, which checks again.
    val failed = catalogPageRow(entry("copilot"), "GitHub Copilot CLI", known(true, null, null, "did not answer in time"), CliInfo("/x/copilot", "1.0.2", false), emptySet())
    assertEquals(Triple("Did not answer as an agent does", j3.agents.RowTone.BAD, listOf(RowAction(AgentButton.RETRY, "Try again", false))), Triple(failed.words, failed.tone, failed.actions))
    // An entry with no command, and a program whose help names no ACP mode: not supported, no switch.
    val grok = catalogPageRow(entry("grok"), "Grok Build", null, null, emptySet())
    assertEquals("Not supported yet: has no ACP mode · checked 2026-12-01", grok.words)
    assertEquals(emptyList<RowAction>() to null, grok.actions to grok.switch)
    val agy = catalogPageRow(entry("antigravity"), "Antigravity", known(true, null, null, j3.agents.NO_ACP_MODE), CliInfo("/x/agy", "1.2.6", false), emptySet())
    assertEquals("Installed 1.2.6 has no ACP mode · an update of Antigravity adds it", agy.words)
    assertEquals(listOf(RowAction(AgentButton.UPDATE, "How to update", true)), agy.actions)
    assertEquals(PickerSwitch(on = false, enabled = false), agy.switch)
    // While it is asked: Checking…, dim, nothing to press.
    val asking = catalogPageRow(entry("codex"), "Codex", AgentCheck.Checking, null, emptySet())
    assertEquals(Triple(AGENT_CHECKING, j3.agents.RowTone.DIM, emptyList<RowAction>()), Triple(asking.words, asking.tone, asking.actions))
    // Found, its sign-in not checked: green, Configure.
    val found = catalogPageRow(entry("codex"), "Codex", known(true, null, null, "sign-in not checked"), CliInfo("/x/codex", "0.160.0", false), emptySet())
    assertEquals("Ready · 0.160.0 · sign-in not checked" to j3.agents.RowTone.GOOD, found.words to found.tone)
  }

  private val update = RowAction(AgentButton.RUN_UPDATE, "Update", false, tip = "Runs: claude update")

  @Test
  fun `P15D - Update stands first on the row of a CLI whose help lists it, and its tip names the command`() {
    val cli = CliInfo("/x/bin/claude", "2.1.334", located = false, updates = true)
    val ready = catalogPageRow(entry("claude"), "Claude Code", known(true, null, true), cli, emptySet())
    assertEquals("Ready · 2.1.334 · signed in", ready.words)
    assertEquals(listOf(update, RowAction(AgentButton.CONFIGURE, "Configure", false)), ready.actions)
    // A located program: the tip names it as the row would, with ~ for the home folder.
    val agy = catalogPageRow(entry("antigravity"), "Antigravity", known(true, null, null), CliInfo("/Users/u/.j3-dev/fake-agy/agy", "1.5.22", located = true, updates = true), emptySet(), home = "/Users/u")
    assertEquals("Runs: ~/.j3-dev/fake-agy/agy update", agy.actions.first().tip)
    // No update in its help: no button, never a guessed command.
    assertEquals(listOf(RowAction(AgentButton.CONFIGURE, "Configure", false)), catalogPageRow(entry("claude"), "Claude Code", known(true, null, true), cli.copy(updates = false), emptySet()).actions)
    // Too old, with an update in its help: the board's blue Update in place of the link.
    val old = catalogPageRow(entry("antigravity"), "Antigravity", known(true, null, null, j3.agents.NO_ACP_MODE), CliInfo("/x/agy", "1.2.6", false, updates = true), emptySet())
    assertEquals(listOf(RowAction(AgentButton.RUN_UPDATE, "Update", false, tip = "Runs: agy update", primary = true)), old.actions)
    // Not found: no program, so no Update.
    assertEquals(listOf(AgentButton.LOCATE, AgentButton.INSTALL), catalogPageRow(entry("claude"), "Claude Code", known(false, null, null, "x"), CliInfo(null, null, false, updates = true), emptySet()).actions.map { it.button })
  }

  @Test
  fun `P15D - while the update runs the row waits, and after it the row says what changed`() {
    val cli = CliInfo("/x/bin/agy", "1.5.22", located = false, updates = true)
    val running = catalogPageRow(entry("antigravity"), "Antigravity", known(true, null, null), cli, emptySet(), update = UpdateRun.Running(terminalShown = true))
    assertEquals("Updating… · in the terminal «Update Antigravity»" to j3.agents.RowTone.DIM, running.words to running.tone)
    assertEquals(listOf(RowAction(AgentButton.RUN_UPDATE, "Update", false, tip = "Runs: agy update", enabled = false), RowAction(AgentButton.CONFIGURE, "Configure", false)), running.actions)
    // The terminal was closed while the command runs: the row offers it back.
    val hidden = catalogPageRow(entry("antigravity"), "Antigravity", known(true, null, null), cli, emptySet(), update = UpdateRun.Running(terminalShown = false))
    assertTrue(RowAction(AgentButton.OPEN_TERMINAL, "Open terminal", true) in hidden.actions)
    // Ended: checked again, with the version it reports now.
    val updated = catalogPageRow(entry("antigravity"), "Antigravity", known(true, null, null), cli.copy(version = "1.5.23"), emptySet(), update = UpdateRun.Ended("1.5.22", 0))
    assertEquals("Updated: 1.5.22 → 1.5.23 · Ready" to j3.agents.RowTone.GOOD, updated.words to updated.tone)
    assertEquals(listOf(AgentButton.RUN_UPDATE, AgentButton.CONFIGURE), updated.actions.map { it.button })
    val same = catalogPageRow(entry("codex"), "Codex", known(true, null, true), CliInfo("/x/codex", "0.48", false, updates = true), emptySet(), update = UpdateRun.Ended("0.48", 0))
    assertEquals("Already the newest it knows of · 0.48" to j3.agents.RowTone.GOOD, same.words to same.tone)
    val failed = catalogPageRow(entry("claude"), "Claude Code", known(true, null, true), CliInfo("/x/claude", "2.1.334", false, updates = true), emptySet(), update = UpdateRun.Ended("2.1.334", 1))
    assertEquals("The update did not finish (exit 1) · see the terminal" to j3.agents.RowTone.BAD, failed.words to failed.tone)
    assertEquals(listOf(update, RowAction(AgentButton.OPEN_TERMINAL, "Open terminal", true)), failed.actions)
    // A failed update whose program is gone after it still says so, with its terminal (Codex).
    val gone = catalogPageRow(entry("claude"), "Claude Code", known(false, null, null, "x"), CliInfo(null, null, false), emptySet(), update = UpdateRun.Ended("2.1.334", 1))
    assertEquals("The update did not finish (exit 1) · see the terminal", gone.words)
    assertTrue(gone.actions.any { it.button == AgentButton.OPEN_TERMINAL })
    // Asked again: Checking… until the check answers.
    assertEquals(AGENT_CHECKING, catalogPageRow(entry("claude"), "Claude Code", AgentCheck.Checking, null, emptySet(), update = UpdateRun.Ended("2.1.334", 0)).words)
  }

  @Test
  fun `P15D - Update is off while threads of that agent are working, with the board's tooltip`() {
    val cli = CliInfo("/x/bin/claude", "2.1.334", located = false, updates = true)
    val row = catalogPageRow(entry("claude"), "Claude Code", known(true, null, true), cli, emptySet(), working = 2)
    assertEquals(
      RowAction(AgentButton.RUN_UPDATE, "Update", false, tip = "2 Claude Code threads are working. Update when they have finished, so no turn loses its agent midway.", enabled = false),
      row.actions.first(),
    )
  }

  @Test
  fun `P15C - the pickers list the agents that can run and are shown, then More agents…`() {
    val ids = listOf("claude" to "Claude Code", "codex" to "Codex", "opencode" to "OpenCode", "gemini" to "Gemini CLI", "replay" to "Replay")
    val checks = mapOf(
      "claude" to known(true, null, true), "codex" to known(true, null, null), "opencode" to known(true, null, false),
      "gemini" to known(false, null, null, "not found"),
    )
    // Ready or found and shown, in the order of the agents; Replay is j3's own and always can run.
    assertEquals(listOf("claude", "codex", "replay") to true, pickerChoices(ids, checks, hidden = emptySet(), chosen = "claude").let { it.first.map { a -> a.first } to it.second })
    // Hidden: not listed. The chosen agent is listed whatever it is.
    assertEquals(listOf("claude", "opencode", "replay"), pickerChoices(ids, checks, hidden = setOf("codex"), chosen = "opencode").first.map { it.first })
    // Nothing asked yet: Claude and Codex are listed, the others wait for their check.
    assertEquals(listOf("claude", "codex", "replay"), pickerChoices(ids, emptyMap(), emptySet(), chosen = "claude").first.map { it.first })
    // The hint beside More agents…
    assertEquals("1 needs sign-in", pickerHint(ids.map { it.first }, checks))
    assertNull(pickerHint(ids.map { it.first }, emptyMap()))
  }

  @Test
  fun `P15C - the page lists the catalogue in the Agents board's order, then Replay and the user's agents, and the switch flips one id`() {
    val shown = listOf(AgentShown("claude", "Claude Code"), AgentShown("codex", "Codex"), AgentShown("opencode", "OpenCode"), AgentShown("replay", "Replay"),
                       AgentShown("custom:mine", "Mine", listOf("mine")))
    // The board: Claude, Codex, OpenCode, Gemini CLI, Cursor, GitHub Copilot CLI, Grok Build, Antigravity.
    assertEquals(listOf("claude", "codex", "opencode", "gemini", "cursor", "copilot", "grok", "antigravity", "replay", "custom:mine"), pageRows(shown, j3.agents.AGENT_CATALOG) { it.id })
    assertEquals("Claude Code", pageRows(shown, j3.agents.AGENT_CATALOG) { it.name }.first(), "an agent j3 has keeps its own name")
    assertEquals(listOf("codex"), flipped(emptyList(), "codex"))
    assertEquals(listOf("claude"), flipped(listOf("claude", "codex"), "codex"))
  }

  @Test
  fun `P15C Codex - an agent the user added that is not found is not in the pickers, and a chosen one that failed says set up`() {
    val ids = listOf("claude" to "Claude Code", "custom:gone" to "Gone", "custom:here" to "Here")
    val checks = mapOf("claude" to known(true, null, true), "custom:gone" to known(false, null, null, "not found"), "custom:here" to known(true, null, null, "not started"))
    assertEquals(listOf("claude", "custom:here"), pickerChoices(ids, checks, emptySet(), chosen = "claude").first.map { it.first })
    assertEquals(j3.ui.chat.SET_UP, j3.ui.chat.signInText(known(true, null, null, j3.agents.NO_ACP_MODE)))
    assertEquals(j3.ui.chat.SET_UP, j3.ui.chat.signInText(known(true, null, null, "did not answer in time")))
  }
}
