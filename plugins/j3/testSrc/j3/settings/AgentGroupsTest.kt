package j3.settings

import j3.agents.AGENT_CATALOG
import j3.agents.AgentState
import j3.agents.FileMark
import j3.agents.InstalledProgram
import j3.agents.RowTone
import j3.agents.canInstallHere
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Installed agents first in Settings › Agents, and the others with Install… (#90, Task 11d; board V11). */
class AgentGroupsTest {
  private fun row(id: String, version: String? = null, signedIn: Boolean? = null, hidden: Set<String> = emptySet(), installs: Boolean = true, install: InstallRun? = null, gone: Boolean = false): AgentsPageRow {
    val entry = AGENT_CATALOG.first { it.id == id }
    val there = version != null
    val path = "/bin/$id"
    val cli = if (gone) CliInfo("/old/$id", null, true, gone = true) else if (!there) CliInfo(null, null, false)
              else CliInfo(path, version, false, updates = true, program = InstalledProgram(id, path, path, FileMark(path, 1, 1), located = false, script = false))
    val check = AgentCheck.Known(if (there) AgentState(true, null, signedIn, "") else AgentState(false, null, null, "not found"))
    return catalogPageRow(entry, entry.name, check, cli, hidden, installs = installs, install = install)
  }
  private fun AgentsPageRow.buttons() = actions.map { it.button }

  @Test
  fun `an agent that is not there has Install, or the page of its maker, and a switch that says why it is off`() {
    val gone = row("antigravity")
    assertEquals("Not found on PATH", gone.words)
    assertEquals(listOf(AgentButton.LOCATE, AgentButton.INSTALL_HERE), gone.buttons())
    assertEquals(RowAction(AgentButton.INSTALL_HERE, "Install…", link = false), gone.actions.last())
    assertEquals(PickerSwitch(on = false, enabled = false, tip = "Install Antigravity first."), gone.switch)
    assertEquals(AgentGroup.OTHERS, gone.group)
    // Where j3 knows no command.
    assertEquals(listOf(AgentButton.LOCATE, AgentButton.INSTALL), row("antigravity", installs = false).buttons())
    assertEquals(AgentGroup.OTHERS, row("codex", gone = true).group)
    assertEquals("Install Codex first.", row("codex", gone = true).switch?.tip)
  }

  @Test
  fun `a program that is too old is installed, off, and says that it needs an update`() {
    val old = row("codex", "0.160.0")
    assertEquals("Too old: 0.160.0, needs 0.166.0", old.words)
    assertEquals(PickerSwitch(on = false, enabled = false, tip = "Update Codex first."), old.switch)
    assertEquals(AgentGroup.INSTALLED, old.group)
    assertEquals(listOf(AgentButton.RUN_UPDATE), old.buttons())
  }

  @Test
  fun `an agent that is there is on, one that the user turned off is off, and neither switch says why`() {
    assertEquals(PickerSwitch(on = true, enabled = true), row("claude", "2.1.357", signedIn = true).switch)
    assertEquals(PickerSwitch(on = true, enabled = true), row("opencode", "2.6.7", signedIn = false).switch)
    assertEquals(PickerSwitch(on = false, enabled = true), row("gemini", "0.74.1", hidden = setOf("gemini")).switch)
  }

  @Test
  fun `installed agents come first in their order, the others by the alphabet, and those that j3 cannot run last`() {
    val rows = pageRows(emptyList(), AGENT_CATALOG) { row(it.id, "9.9.9".takeIf { _ -> it.id in setOf("claude", "opencode") }) }
    val (installed, others) = grouped(rows)
    assertEquals(listOf("claude", "opencode"), installed.map { it.id })
    assertEquals(listOf("antigravity", "codex", "gemini", "copilot", "cursor", "grok"), others.map { it.id })
    assertNull(others.last().switch)
    assertTrue(others.last().actions.isEmpty())
  }

  @Test
  fun `an install that runs is said, also while the agent is looked for`() {
    val shown = row("antigravity", install = InstallRun.Running(terminalShown = true))
    assertEquals("Installing… · in the terminal «Install Antigravity»", shown.words)
    assertEquals(RowTone.DIM, shown.tone)
    assertEquals(emptyList<AgentButton>(), shown.buttons())
    assertFalse(shown.switch!!.enabled)
    assertEquals(listOf(AgentButton.OPEN_TERMINAL), row("antigravity", install = InstallRun.Running(terminalShown = false)).buttons())
    val unseen = row("antigravity", install = InstallRun.Unseen(terminalShown = false))
    assertEquals("j3 cannot see whether the installation has ended.", unseen.words)
    assertEquals(listOf(AgentButton.OPEN_TERMINAL, AgentButton.HAS_ENDED), unseen.buttons())
    val entry = AGENT_CATALOG.first { it.id == "codex" }
    assertEquals("Installing… · in the terminal «Install Codex»", catalogPageRow(entry, "Codex", AgentCheck.Checking, null, emptySet(), install = InstallRun.Running(true)).words)
  }

  @Test
  fun `an install that failed is said with its terminal, and one that worked is the row of the agent`() {
    val failed = row("antigravity", install = InstallRun.NotThere(1))
    assertEquals("The installation did not finish (exit 1) · see the terminal" to RowTone.BAD, failed.words to failed.tone)
    assertEquals(listOf(AgentButton.OPEN_TERMINAL, AgentButton.LOCATE, AgentButton.INSTALL_HERE), failed.buttons())
    // Its terminal is the install's; that of a row about anything else is the update's.
    assertTrue(failed.ofInstall && row("antigravity", install = InstallRun.Unseen(false)).ofInstall)
    assertFalse(row("antigravity", "1.6.3", install = InstallRun.Installed("1.6.3", false, true, 0)).ofInstall)
    assertEquals("The installation did not finish · see the terminal", row("antigravity", install = InstallRun.NotThere(null)).words)
    assertEquals("Not found on PATH", row("antigravity", install = InstallRun.NotThere(0)).words)
    // It was installed in another way since.
    assertEquals("Ready · 1.6.3 · sign-in not checked", row("antigravity", "1.6.3", install = InstallRun.NotThere(1)).words)
    assertEquals("Ready · 1.6.3 · sign-in not checked", row("antigravity", "1.6.3", install = InstallRun.Installed("1.6.3", false, true, 0)).words)
  }

  @Test
  fun `j3 helps to install the agents whose commands it knows, on a Mac and on Linux`() {
    val ids = AGENT_CATALOG.map { it.id }
    for (system in listOf("mac", "linux")) assertEquals(listOf("claude", "codex", "opencode", "gemini", "copilot", "antigravity"), ids.filter { canInstallHere(it, system) })
    assertEquals(emptyList<String>(), ids.filter { canInstallHere(it, "windows 11") })
  }
}
