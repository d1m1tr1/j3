package j3.ui.chat

import j3.projects.Changed
import j3.projects.Commands
import j3.projects.FileCount
import j3.projects.FirstLook
import j3.projects.Found
import j3.setup.SetupGroup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FirstStepsRowsTest {
  private val main = FirstLook(
    repos = Found.Value(listOf("backend", "web", "libs/proto")), notReady = Found.Value(listOf("libs/later")),
    changed = Found.Value(Changed(2, listOf("web"))), setup = Found.Value(mapOf(SetupGroup.INSTRUCTIONS to 3, SetupGroup.SKILLS to 12, SetupGroup.MCP to 2)),
    commands = Found.Value(Commands(false, listOf("make dev", "make test", "make lint"), listOf("Makefile"))), worktrees = Found.Value(true),
    files = Found.Value(FileCount(120, false, "Go")),
  )
  private val plain = FirstLook(
    repos = Found.Value(emptyList()), notReady = Found.Value(emptyList()), changed = Found.Value(Changed(0, emptyList())), setup = Found.Value(emptyMap()),
    commands = Found.Value(Commands(false, emptyList(), emptyList())), worktrees = Found.Value(false), files = Found.Value(FileCount(41, false, "Markdown")),
  )

  @Test
  fun `the board Main, line by line`() {
    assertEquals(
      listOf(
        FoundRow("Repositories", "3 · backend, web, libs/proto", link = FoundLink.DETAILS),
        FoundRow("Not ready", "libs/later", detail = "· submodule not initialised"),
        FoundRow("Changes", "2 files changed in web", link = FoundLink.CHANGES),
        FoundRow("Agent setup", "3 instructions · 12 skills · 2 MCP", link = FoundLink.DETAILS),
        FoundRow("Commands", "none yet", dim = true),
        FoundRow("Worktrees", "ready", detail = "· kept in ~/.j3/worktrees"),
      ),
      foundRows(main, "~/.j3/worktrees"),
    )
    assertEquals(
      listOf(
        StepRow(Step.TOUR, "Get a tour of this project", listOf(StepSpan("Fills the prompt in Plan mode: the agent reads, changes nothing")), "Fills the prompt, in Plan mode. Nothing starts until you press Start."),
        StepRow(Step.COMMANDS, "Set up project commands…", listOf(StepSpan("Found "), StepSpan("make dev", true), StepSpan(", "), StepSpan("make test", true), StepSpan(" in the Makefile")), "Writes j3.json in the project folder and opens it"),
        StepRow(Step.FILES, "Look around in Files", listOf(StepSpan("Read-only until a thread works here")), "Opens the Files window on this project"),
      ),
      firstStepRows(main),
    )
    assertFalse(knownWithoutGit(main))
  }

  @Test
  fun `the board Plain, line by line`() {
    assertEquals(
      listOf(
        FoundRow("Repositories", "none", dim = true),
        FoundRow("Agent setup", "nothing for this folder · yours still applies", dim = true),
        FoundRow("Commands", "none yet", dim = true),
        FoundRow("Worktrees", "need git", dim = true),
      ),
      foundRows(plain, "~/.j3/worktrees"),
    )
    assertEquals(listOf("Get a tour of this folder", "Look around in Files"), firstStepRows(plain).map { it.title })
    assertEquals(listOf(StepSpan("41 files · mostly Markdown")), firstStepRows(plain).last().line)
    assertEquals("Opens the Files window on this folder", firstStepRows(plain).last().tip)
    assertTrue(knownWithoutGit(plain))
  }

  @Test
  fun `a part still looked for says so, and one that could not be read is not checked, never none`() {
    val looking = foundRows(FirstLook(), "~/.j3/worktrees")
    assertEquals(listOf("Repositories", "Agent setup", "Commands", "Worktrees"), looking.map { it.label })
    assertTrue(looking.all { it.text == "Looking…" && it.dim })
    val failed = FirstLook(Found.NotChecked, Found.NotChecked, Found.NotChecked, Found.NotChecked, Found.NotChecked, Found.NotChecked, Found.NotChecked)
    assertTrue(foundRows(failed, "x").all { it.text == "not checked" })
    // A failed read is not a folder without git: no amber line, no "need git".
    assertFalse(knownWithoutGit(failed))
    assertFalse(knownWithoutGit(FirstLook()))
    // Changes that could not be read in a repository that was found.
    val changes = foundRows(main.copy(changed = Found.NotChecked), "x").single { it.label == "Changes" }
    assertEquals(FoundRow("Changes", "not checked", dim = true), changes)
  }

  @Test
  fun `counts and lines for the other cases`() {
    assertEquals("1 file changed", foundRows(main.copy(repos = Found.Value(listOf("app")), changed = Found.Value(Changed(1, listOf("app")))), "x").single { it.label == "Changes" }.text)
    assertEquals("5 files changed in 2 repositories", foundRows(main.copy(changed = Found.Value(Changed(5, listOf("web", "backend")))), "x").single { it.label == "Changes" }.text)
    assertEquals(FoundRow("Changes", "no changes", dim = true), foundRows(main.copy(changed = Found.Value(Changed(0, emptyList()))), "x").single { it.label == "Changes" })
    assertEquals("libs/a, libs/b", foundRows(main.copy(notReady = Found.Value(listOf("libs/a", "libs/b"))), "x").single { it.label == "Not ready" }.text)
    assertEquals(FoundRow("Commands", "in j3.json"), foundRows(main.copy(commands = Found.Value(Commands(true, emptyList(), emptyList()))), "x").single { it.label == "Commands" })
    // With a j3.json there is no step to set the commands up.
    assertFalse(firstStepRows(main.copy(commands = Found.Value(Commands(true, emptyList(), emptyList())))).any { it.step == Step.COMMANDS })
    assertEquals(listOf(StepSpan("No commands found; write your own")), firstStepRows(main.copy(commands = Found.Value(Commands(false, emptyList(), emptyList())))).single { it.step == Step.COMMANDS }.line)
    assertEquals(StepSpan(" in the Makefile and package.json"), firstStepRows(main.copy(commands = Found.Value(Commands(false, listOf("make dev"), listOf("Makefile", "package.json"))))).single { it.step == Step.COMMANDS }.line.last())
    assertEquals("10 000+ files · mostly Kotlin", filesLine(FileCount(10_000, true, "Kotlin")))
    assertEquals("1 file", filesLine(FileCount(1, false, null)))
    assertEquals("1 instruction · 2 commands · 1 subagent · 3 hooks · 1 plugin · 1 MCP",
                 setupCounts(mapOf(SetupGroup.MCP to 1, SetupGroup.INSTRUCTIONS to 1, SetupGroup.COMMANDS to 2, SetupGroup.SUBAGENTS to 1, SetupGroup.HOOKS to 3, SetupGroup.PLUGINS to 1)))
  }

  @Test
  fun `the tour prompt is fixed text that asks to read and change nothing`() {
    assertTrue(TOUR_PROMPT.contains("do not change anything"))
    assertFalse(TOUR_PROMPT.contains("\n"))
  }

  @Test
  fun `every colour of words of the first steps is readable on its ground in both themes`() {
    for (dark in listOf(true, false)) for (ink in firstStepsInks(dark)) assertTrue(ink.readable, ink.line())
  }

  @Test
  fun `the line under the head says what the folder is now, cloning, failed, cancelled or added`() {
    val running = j3.projects.CloneTabState("/p/a", "file:///a")
    assertEquals("Cloning into ", headLead(running, null))
    assertEquals("Clone failed · ", headLead(running.copy(problem = "repository not found"), null))
    assertEquals("Clone cancelled · ", headLead(running.copy(problem = j3.projects.CLONE_CANCELLED), null))
    assertEquals("Added just now · ", headLead(null, "Added just now"))
    assertEquals("", headLead(null, null))
  }

  @Test
  fun `the outline of the box is the accent while the caret is in the prompt, and the strong line otherwise`() {
    assertEquals(j3.ui.J3Palette.accent, boxOutline(focused = true))
    assertEquals(j3.ui.J3Palette.strongLine, boxOutline(focused = false))
  }

  @Test
  fun `after an automatic start the box is emptied only if it still holds what was sent`() {
    assertEquals("", boxAfterSent(box = "count", sent = "count"))
    assertEquals(null, boxAfterSent(box = "count and more", sent = "count"))
    assertEquals(null, boxAfterSent(box = "", sent = "count"))
  }

  @Test
  fun `the box of a new thread is the board's, radius 18, padding 18 14 14 10 and 10 between its rows`() {
    assertEquals(BoxLook(radius = 18, start = 18, end = 14, top = 14, bottom = 10, gap = 10), composerBox(newThread = true))
  }

  @Test
  fun `the box of a started thread has the corners and the padding of the box of a new thread`() {
    assertEquals(BoxLook(radius = 18, start = 18, end = 14, top = 14, bottom = 10, gap = 8), composerBox(newThread = false))
  }

  @Test
  fun `the files step of a broad folder says that the count was not made`() {
    val look = j3.projects.FirstLook(
      repos = Found.Value(emptyList()), notReady = Found.Value(emptyList()), changed = Found.Value(j3.projects.Changed(0, emptyList())), setup = Found.Value(emptyMap()),
      commands = Found.Value(j3.projects.Commands(false, emptyList(), emptyList())), worktrees = Found.Value(false), files = Found.Value(FileCount(0, false, null, broad = true)),
    )
    assertEquals(listOf(StepSpan("Not counted: the folder is too large")), firstStepRows(look).single { it.step == Step.FILES }.line)
  }
}
