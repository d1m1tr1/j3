package j3.agents

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class AgentUpdateTest {
  /** The command lists of the three CLIs on the user's Mac, as their `--help` printed them on 2026-12-02. */
  private val claudeHelp = """
    Usage: claude [options] [command] [prompt]

    Commands:
      doctor                                Check the health of your Claude Code
                                            installation.
      install [options] [target]            Install the Claude Code native build.
      update|upgrade                        Check for updates and install if
                                            available; package-manager installs
                                            update through the package manager
  """.trimIndent()
  private val codexHelp = """
    Usage: codex [OPTIONS] [PROMPT]

    Commands:
      exec              Run Codex non-interactively [aliases: e]
      update            Update Codex to the latest version
      doctor            Diagnose local Codex installation
  """.trimIndent()
  private val agyHelp = """
    Available subcommands:
      acp             Start the Agent Client Protocol (ACP) stdio server
      install         Configure environment paths and shell settings
      update          Update CLI
      usage           Show account quota usage
  """.trimIndent()

  @Test
  fun `the help of claude, codex and agy each lists update`() {
    assertTrue(offersUpdate(claudeHelp))
    assertTrue(offersUpdate(codexHelp))
    assertTrue(offersUpdate(agyHelp))
  }

  @Test
  fun `a help that only mentions update in prose, in a flag or in a longer word offers none`() {
    assertFalse(offersUpdate(null))
    assertFalse(offersUpdate(""))
    assertFalse(offersUpdate("Usage: gemini [options]\n\nRun gemini update to get a newer version.\n"), "prose")
    assertFalse(offersUpdate("Commands:\n  doctor   Check\n                                  update through the package manager\n"), "a line that goes on under a description")
    assertFalse(offersUpdate("Options:\n  --update   Check for updates\n"), "a flag is no command")
    assertFalse(offersUpdate("Commands:\n  updates   List updates\n  self-update   Update\n"), "another word")
    assertFalse(offersUpdate("update   Update CLI\n"), "a line that is not indented is no list of commands")
    assertFalse(offersUpdate("Commands:\n  update the cache\n"), "one space after the word: prose")
    assertTrue(offersUpdate("Commands:\n  upgrade|update   Upgrade\n"), "an alias")
    assertTrue(offersUpdate("Commands:\n  update\n"), "a command without a description")
    assertTrue(offersUpdate("Commands:\n  update [options]   Update\n"), "a command with its options")
  }

  @Test
  fun `the button runs the program with the one word update, and its words name that command`() {
    assertEquals(listOf("/Users/u/.local/bin/agy", "update"), updateArgv("/Users/u/.local/bin/agy"))
    assertEquals("Runs: agy update", updateTip("agy"))
    assertEquals("Update Antigravity", updateTab("Antigravity"))
    assertEquals("Updating… · in the terminal «Update Antigravity»", updatingWords("Antigravity"))
    assertEquals("Updating Claude Code…", updatingNotice("Claude Code"))
  }

  @Test
  fun `the row after the terminal ended says what changed, as the board writes it`() {
    assertEquals("Updated: 1.5.22 → 1.5.23 · Ready", updateEndWords("1.5.22", "1.5.23", 0, "Ready"))
    assertEquals("Already the newest it knows of · 0.48", updateEndWords("0.48", "0.48", 0, "Ready"))
    assertEquals("The update did not finish (exit 1) · see the terminal", updateEndWords("2.1.334", "2.1.334", 1, "Ready"))
    assertEquals("The update did not finish (exit 1) · see the terminal", updateEndWords("2.1.334", "2.1.335", 1, "Ready"), "a failed exit counts whatever the version says")
    assertEquals("The update did not finish · see the terminal", updateEndWords("1.0", "1.0", null, "Ready"), "no exit code was known")
    assertEquals("Updated to 1.5.23 · Ready", updateEndWords(null, "1.5.23", 0, "Ready"))
    assertNull(updateEndWords("1.5.22", null, 0, "Ready"), "no version after it: the row says what its check says")
    assertNull(updateEndWords(null, null, 0, "Ready"), "no version before or after it")
  }

  @Test
  fun `Update waits for the working threads of that agent, as the board's tooltip says`() {
    assertEquals("2 Claude Code threads are working. Update when they have finished, so no turn loses its agent midway.", updateWaitsTip(2, "Claude Code"))
    assertEquals("1 Codex thread is working. Update when it has finished, so no turn loses its agent midway.", updateWaitsTip(1, "Codex"))
  }

  @Test
  fun `a thread that starts while its agent updates waits for the end, and says so once`() = agentTest { _ ->
    val gate = AgentUpdateGate()
    assertFalse(gate.running("claude"))
    gate.begin("claude")
    assertTrue(gate.running("claude"))
    val said = ArrayList<String>()
    val waiting = async { gate.awaitEnd("claude") { said += "waits" }; "went on" }
    delay(200)
    assertFalse(waiting.isCompleted)
    // Another agent does not wait.
    gate.awaitEnd("codex") { said += "codex waits" }
    gate.end("claude")
    assertEquals("went on", waiting.await())
    assertEquals(listOf("waits"), said)
  }

  @Test
  fun `Codex - an update and a thread's start never run together, and stop ends the wait`() = agentTest { _ ->
    val gate = AgentUpdateGate()
    // A thread is starting the agent: no update begins.
    assertTrue(gate.admit("claude", waits = {}))
    assertFalse(gate.tryBegin("claude") { 0 })
    gate.done("claude")
    // Threads are working: none begins either; else it does, once.
    assertFalse(gate.tryBegin("claude") { 2 })
    assertTrue(gate.tryBegin("claude") { 0 })
    assertFalse(gate.tryBegin("claude") { 0 })
    // A start meanwhile waits; stopped, it gives up.
    var stop = false
    val waiting = async { gate.admit("claude", waits = {}, stop = { stop }) }
    delay(300)
    assertFalse(waiting.isCompleted)
    stop = true
    assertFalse(waiting.await())
    assertEquals(0, gate.generation("claude"))
    gate.end("claude")
    assertEquals(1, gate.generation("claude"), "a connection made before this runs the old program")
  }

  @Test
  fun `the version a fake CLI reports changes with its own update, and help lists it`(@TempDir dir: Path) = agentTest { _ ->
    val fake = fakeCli(dir, "agy", before = "1.5.22", after = "1.5.23", exit = 0)
    val probe = AgentProbe()
    val env = mapOf("PATH" to "$dir:/usr/bin:/bin")
    val first = probe.cli("antigravity", env, fake.toString())!!
    assertEquals("1.5.22" to true, first.version to first.updates)
    val process = ProcessBuilder(updateArgv(fake.toString())).redirectErrorStream(true).start()
    process.inputStream.readAllBytes()
    assertEquals(0, process.waitFor())
    assertEquals("1.5.23", probe.cli("antigravity", env, fake.toString())!!.version)
    // A program whose help lists no update has no button.
    val plain = dir.resolve("plain").also { Files.createDirectories(it) }.resolve("agy")
    Files.writeString(plain, "#!/bin/sh\ncase \"$1\" in --version) echo 1.0.0;; --help) echo 'Usage: agy';; esac\n")
    plain.toFile().setExecutable(true)
    assertEquals("1.0.0" to false, probe.cli("antigravity", env, plain.toString())!!.let { it.version to it.updates })
  }
  private val latest = Place("https://downloads.claude.ai/claude-code-releases/latest", "downloads.claude.ai", AnswerKind.PLAIN, Channel.LATEST)
  private val stable = latest.copy(address = "https://downloads.claude.ai/claude-code-releases/stable", channel = Channel.STABLE)
  private val npm = Place("https://registry.npmjs.org/@openai/codex/latest", "registry.npmjs.org", AnswerKind.JSON_VERSION, null)
  private fun newest(place: Place?, version: String?) = j3.settings.Newest(place, null, version, false, 1L, null, "/p")

  @Test
  fun `9 - the facts over the terminal say what runs, from where, and who downloads`() {
    assertEquals(listOf(
      "Command" to "claude update", "Program" to "~/.local/bin/claude", "Version" to "2.1.341 → 2.1.345 · channel: latest",
      "Found at" to latest.address, "Who downloads" to "Claude Code itself. j3 starts the command and downloads nothing.",
    ), updateFacts("Claude Code", "/Users/u/.local/bin/claude", "/Users/u", "2.1.341", newest(latest, "2.1.345")))
    assertEquals("2.1.345 · stable channel: 2.1.341", updateFacts("Claude Code", "/Users/u/.local/bin/claude", "/Users/u", "2.1.345", newest(stable, "2.1.341")).toMap()["Version"])
    assertEquals("0.170.0 → 0.177.1 · registry.npmjs.org", updateFacts("Codex", "/usr/local/bin/codex", "/Users/u", "0.170.0", newest(npm, "0.177.1")).toMap()["Version"])
    assertEquals("/usr/local/bin/codex", updateFacts("Codex", "/usr/local/bin/codex", "/Users/u", "0.170.0", newest(npm, "0.177.1")).toMap()["Program"])
    val agy = updateFacts("Antigravity", "/Users/u/.local/bin/agy", "/Users/u", "1.5.27", null)
    assertEquals(listOf("Command", "Program", "Version", "Who downloads"), agy.map { it.first })
    assertEquals("1.5.27 · newest not known", agy.toMap()["Version"])
    assertEquals("not known · newest not known", updateFacts("Antigravity", "/x/agy", "/Users/u", null, null).toMap()["Version"])
    val long = updateFacts("A".repeat(500), "/x/agy", "/Users/u", null, null).toMap()["Who downloads"]!!
    assertTrue(long.length < 200, long)
  }

  @Test
  fun `9 - the result in words`() {
    val name = "Claude Code"
    val more = "Other messages above come from Claude Code or its hooks, not from j3."
    assertEquals(Outcome("Claude Code is now 2.1.345 (it was 2.1.341).", more, OutcomeTone.GOOD), updateOutcome(name, 0, "2.1.341", "2.1.345", "2.1.345"))
    assertEquals(Outcome("Claude Code is up to date (2.1.345).", more, OutcomeTone.GOOD), updateOutcome(name, 0, "2.1.345", "2.1.345", "2.1.345"))
    assertEquals(Outcome("The command ended, but Claude Code is still 2.1.341, not 2.1.345.", more, OutcomeTone.WARN), updateOutcome(name, 0, "2.1.341", "2.1.341", "2.1.345"))
    assertEquals(Outcome("The command ended, but j3 could not read the version of Claude Code.", more, OutcomeTone.WARN), updateOutcome(name, 0, "2.1.341", null, "2.1.345"))
    assertEquals(Outcome("The update did not finish (exit 1).", "The text above says why.", OutcomeTone.BAD), updateOutcome(name, 1, "2.1.341", "2.1.341", "2.1.345"))
    assertEquals(Outcome("The update did not finish.", "The text above says why.", OutcomeTone.BAD), updateOutcome(name, null, "2.1.341", "2.1.345", "2.1.345"))
    assertEquals(Outcome("Claude Code is still 2.1.345. The text above says whether there was a newer one.", more, OutcomeTone.PLAIN), updateOutcome(name, 0, "2.1.345", "2.1.345", null))
    // The channel's version is lower than the installed one, and the version did not change (Call 11).
    assertEquals(Outcome("Claude Code is still 2.1.345. The text above says whether there was a newer one.", more, OutcomeTone.PLAIN), updateOutcome(name, 0, "2.1.345", "2.1.345", "2.1.341"))
    // Lower after than before: the stable channel moved it back. Said as it is, not as an update.
    assertEquals(Outcome("Claude Code is now 2.1.341 (it was 2.1.345).", more, OutcomeTone.PLAIN), updateOutcome(name, 0, "2.1.345", "2.1.341", "2.1.341"))
    // Up to date only after a good end, a version read, the same as before and the one wanted.
    for (exit in listOf(0, 1, null)) for (after in listOf("2.1.345", null)) for (wanted in listOf("2.1.345", "2.1.346", null)) {
      val said = updateOutcome(name, exit, "2.1.345", after, wanted).line
      if ("up to date" in said) assertTrue(exit == 0 && after == "2.1.345" && wanted == "2.1.345", said)
    }
  }
}

/**
 * A fake CLI named [name] in [dir] for tests: its `--help` lists `update`, its `--version` says the version in a
 * file beside it, and `update` writes [after] there and exits with [exit]. It runs nothing else.
 */
internal fun fakeCli(dir: Path, name: String, before: String, after: String, exit: Int): Path {
  val version = dir.resolve("$name.version")
  Files.writeString(version, before + "\n")
  val program = dir.resolve(name)
  Files.writeString(program, """
    #!/bin/sh
    case "$1" in
      --version) cat '$version';;
      --help) printf 'Usage: $name [command]\n\nCommands:\n  update    Update the CLI\n';;
      update) echo 'Checking for updates…'; ${if (exit == 0) "echo '$after' > '$version'; echo 'Installed $after.'" else "echo 'Could not update.'"}; exit $exit;;
    esac
  """.trimIndent() + "\n")
  program.toFile().setExecutable(true)
  return program
}
