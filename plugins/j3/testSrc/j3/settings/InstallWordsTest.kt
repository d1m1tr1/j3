package j3.settings

import j3.agents.MAKER_COMMANDS
import j3.agents.MakerWay
import j3.agents.NotOffered
import j3.agents.OutcomeTone
import j3.settings.InstallAction.HAS_ENDED
import j3.settings.InstallAction.HOW_TO_INSTALL
import j3.settings.InstallAction.HOW_TO_UPDATE
import j3.settings.InstallAction.LOCATE
import j3.settings.InstallAction.OPEN_TERMINAL
import j3.settings.InstallAction.SIGN_IN
import j3.settings.InstallAction.TRY_AGAIN
import j3.settings.InstallAction.TURN_ON
import j3.settings.InstallAction.UPDATE
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The words of the window Install (#90, Task 11c), as `Words.md` has them. */
class InstallWordsTest {
  private fun command(id: String, way: MakerWay) = MAKER_COMMANDS.getValue(id).first { it.way == way }

  @Test
  fun `what each command does`() {
    val seen = "Downloads a script from claude.ai and runs it at once. You do not see the script first."
    assertEquals(seen, whatItDoes(command("claude", MakerWay.INSTALLER)))
    for ((id, host) in mapOf("codex" to "chatgpt.com", "opencode" to "opencode.ai", "copilot" to "gh.io", "antigravity" to "antigravity.google")) {
      assertEquals(seen.replace("claude.ai", host) + " It can add a line to your shell's settings.", whatItDoes(command(id, MakerWay.INSTALLER)))
    }
    assertEquals("Homebrew downloads the program and installs it.", whatItDoes(command("claude", MakerWay.HOMEBREW)))
    assertEquals("npm downloads the package and installs it for all your projects.", whatItDoes(command("codex", MakerWay.NPM)))
  }

  @Test
  fun `what each command does on Windows`() {
    fun command(id: String, way: MakerWay) = MAKER_COMMANDS.getValue(id).first { it.way == way && it.system == j3.agents.MakerSystem.WINDOWS }
    val seen = "Downloads a script from claude.ai and runs it in PowerShell at once. You do not see the script first."
    assertEquals(seen, whatItDoes(command("claude", MakerWay.INSTALLER)))
    assertEquals(seen.replace("claude.ai", "antigravity.google"), whatItDoes(command("antigravity", MakerWay.INSTALLER)))
    assertEquals(seen.replace("claude.ai", "chatgpt.com") + " It adds its folder to your PATH.", whatItDoes(command("codex", MakerWay.INSTALLER)))
    assertEquals("WinGet, the package manager of Windows, downloads the program, compares its checksum and installs it.", whatItDoes(command("claude", MakerWay.WINGET)))
    assertEquals("WinGet, because it was not found", notOfferedWords(command("claude", MakerWay.WINGET), NotOffered.Missing("winget"), "Claude Code"))
    assertEquals("Installer, because PowerShell was not found", notOfferedWords(command("claude", MakerWay.INSTALLER), NotOffered.Missing("PowerShell"), "Claude Code"))
  }

  @Test
  fun `why a way is not offered`() {
    val npm = command("copilot", MakerWay.NPM)
    fun words(why: NotOffered) = notOfferedWords(npm, why, "GitHub Copilot CLI")
    assertEquals("npm, because it was not found", words(NotOffered.Missing("npm")))
    assertEquals("npm, because Node.js is 18 and GitHub Copilot CLI needs 22 or newer", words(NotOffered.NodeTooOld(18, 22)))
    assertEquals("npm, because the version of Node.js could not be read", words(NotOffered.NodeTooOld(null, 22)))
    assertEquals("Homebrew, because it was not found", notOfferedWords(command("codex", MakerWay.HOMEBREW), NotOffered.Missing("brew"), "Codex"))
    assertEquals("Installer, because curl was not found", notOfferedWords(command("codex", MakerWay.INSTALLER), NotOffered.Missing("curl"), "Codex"))
    assertEquals("Homebrew, because it has this program for a Mac only", notOfferedWords(command("codex", MakerWay.HOMEBREW), NotOffered.OtherSystem, "Codex"))
  }

  private fun end(run: InstallRun, name: String = "Claude Code", signIn: Boolean = true, canUpdate: Boolean = true, on: Boolean = true) =
    installEnd(run, name, "2.1.327", "/Users/me", signIn, canUpdate, on)!!
  private fun installed(version: String? = "2.1.357", tooOld: Boolean = false, exit: Int? = 0, gone: String? = null, ran: Boolean = true) =
    InstallRun.Installed(version, tooOld, on = true, exit, gone, ran)

  @Test
  fun `it worked`() {
    val next = "Next: sign in. If you did that before, you can close this window."
    assertEquals(InstallEnd("Claude Code 2.1.357 is installed.", OutcomeTone.GOOD, "It is on in the pickers. $next", listOf(SIGN_IN)), end(installed()))
    assertEquals(InstallEnd("Claude Code 2.1.357 is installed.", OutcomeTone.GOOD, "It is off in the pickers, because you turned it off.", listOf(TURN_ON, SIGN_IN)), end(installed(), on = false))
    assertEquals(
      InstallEnd("Gemini CLI 0.74.1 is installed.", OutcomeTone.GOOD, "It is on in the pickers. It asks for the sign-in with your first message.", emptyList()),
      end(installed("0.74.1"), "Gemini CLI", signIn = false),
    )
    assertEquals("Claude Code is installed.", end(installed(version = null)).line)
    assertEquals("The command ended with exit 1: the text above says why. It is on in the pickers. $next", end(installed(exit = 1)).more)
    assertEquals("j3 uses it in place of ~/bin/claude, which is gone. It is on in the pickers. $next", end(installed(gone = "/Users/me/bin/claude")).more)
    assertEquals("Claude Code is installed already (2.1.357). Nothing was run.", end(installed(exit = null, ran = false)).line)
    assertEquals("Claude Code is installed already. Nothing was run.", end(installed(version = null, exit = null, ran = false)).line)
  }

  @Test
  fun `it is there and too old`() {
    val line = "Claude Code 2.1.290 is installed, but too old for j3, which needs 2.1.327."
    assertEquals(InstallEnd(line, OutcomeTone.WARN, "", listOf(UPDATE)), end(installed("2.1.290", tooOld = true)))
    assertEquals(listOf(HOW_TO_UPDATE), end(installed("2.1.290", tooOld = true), canUpdate = false).actions)
  }

  @Test
  fun `it is not there`() {
    assertEquals(
      InstallEnd("The command ended, but j3 did not find Claude Code.", OutcomeTone.WARN, "The text above can say why. j3 also looked in the folders that are new on your PATH.", listOf(LOCATE, HOW_TO_INSTALL)),
      end(InstallRun.NotThere(0)),
    )
    assertEquals(InstallEnd("The installation did not finish (exit 1).", OutcomeTone.BAD, "The text above says why.", listOf(TRY_AGAIN, HOW_TO_INSTALL)), end(InstallRun.NotThere(1)))
    assertEquals(InstallEnd("The installation did not finish.", OutcomeTone.BAD, "The text above says why.", listOf(TRY_AGAIN, HOW_TO_INSTALL)), end(InstallRun.NotThere(null)))
  }

  @Test
  fun `it runs, and j3 can see it or not`() {
    assertNull(installEnd(InstallRun.Running(true), "Claude Code", null, "", true, true, true))
    assertEquals(InstallEnd("j3 cannot see whether the installation has ended.", OutcomeTone.WARN, "", listOf(OPEN_TERMINAL, HAS_ENDED)), end(InstallRun.Unseen(false)))
    assertEquals(listOf(HAS_ENDED), end(InstallRun.Unseen(true)).actions)
  }

  @Test
  fun `Update is for the program and the version that the words name`() {
    fun program(path: String) = j3.agents.InstalledProgram("claude", path, path, j3.agents.FileMark(path, 1, 1), located = false, script = false)
    fun ready(version: String, updates: Boolean = true, path: String = "/x/claude") = j3.agents.Readiness("claude", j3.agents.ProgramFound.There(program(path)), version, "2.1.327", null, updates)
    val old = InstallOf(1, installed("2.1.290", tooOld = true), program = program("/x/claude"))
    val offer = installEndNow("claude", "Claude Code", old, ready("2.1.290"), emptyList())!!
    assertEquals(listOf(UPDATE) to "2.1.290", offer.actions to offer.update?.version)
    // Another one was found since, also with the same version, or it cannot update itself: nothing is run for the words that are on show.
    for (now in listOf(ready("2.1.300"), ready("2.1.290", updates = false), ready("2.1.290", path = "/y/claude"), null)) {
      val end = installEndNow("claude", "Claude Code", old, now, emptyList())!!
      assertEquals(listOf(HOW_TO_UPDATE) to null, end.actions to end.update)
    }
  }
}
