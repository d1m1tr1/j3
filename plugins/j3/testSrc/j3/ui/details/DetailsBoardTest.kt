package j3.ui.details

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.ui.WaitingLine
import j3.ui.panel.threadPanelState
import j3.workspaces.Workspace as Space
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Files

/** Details against its board (`docs/design/2026-11-29-details-window/`, version 9): D.1–D.6. */
class DetailsBoardTest {
  private fun thread(worktree: String? = null, project: String = "/x/j3") =
    J3Thread("id", "Fix paste into the composer", project, "claude", "Opus", ThreadState.WAITING, null, 0, 0, worktreePath = worktree, branch = worktree?.let { "j3/paste-fix" })

  private val now = Now("turn 3 · 6m", null, emptyList(), 0, emptyList(), "turn 3 · 6m", waiting = WaitingLine("Waiting for you", " · an approval", forUser = true))
  private val card = NeedsYou("p1", "Run", "./gradlew test", "in the worktree", "2m", "allow", "reject")

  @Test
  fun `D1 - Now does not repeat the wait that the Needs-you card above it shows`() {
    assertNull(nowBesideCard(now, card)?.waiting)
    // No card: the line stays. A wait for something else than the user stays too.
    assertEquals(now, nowBesideCard(now, null))
    val other = now.copy(waiting = WaitingLine("Waiting for ", "./gradlew test", forUser = false))
    assertEquals(other, nowBesideCard(other, card))
    assertNull(nowBesideCard(null, card))
  }

  @Test
  fun `D3 - Agent setup and the Thread block name the agent as the board does`() {
    assertEquals("Claude", detailsAgentName("claude", "Claude Code"))
    assertEquals("Codex", detailsAgentName("codex", "Codex"))
    assertEquals("Antigravity", detailsAgentName("antigravity", "Antigravity"))
    assertEquals("My agent", detailsAgentName("custom:a", "My agent"))
  }

  @Test
  fun `D4 - a path on one line is cut in the middle, and whole when it fits`() {
    val path = "~/.j3/worktrees/j3/paste-fix"
    assertEquals(path, middleCut(path, 100) { it.length })
    val cut = middleCut(path, 15) { it.length }
    assertEquals("~/.j3/w…ste-fix", cut)
    assertEquals(15, cut.length)
    // The Folder row has the whole path as its tooltip.
    val state = threadPanelState(thread(worktree = "/home/u/.j3/worktrees/j3/paste-fix"), null, null)!!
    val folder = workspace(state, "/home/u", emptyList()).rows.first { it.name == "Folder" }
    assertEquals("/home/u/.j3/worktrees/j3/paste-fix", folder.tip)
    assertEquals(FactStyle.PATH, folder.style)
  }

  @Test
  fun `D5 - the count of uncommitted files is not under Works in, a worktree that is gone is`() {
    val state = threadPanelState(thread(worktree = "/w/x"), null, null)!!
    assertNull(workspace(state.copy(worktreeNote = "2 uncommitted files"), "/h", emptyList()).note)
    assertNull(workspace(state.copy(worktreeNote = "2 uncommitted files · 1 commit not saved elsewhere"), "/h", emptyList()).note)
    assertEquals("The worktree folder is gone.", workspace(state.copy(worktreeNote = "The worktree folder is gone."), "/h", emptyList()).note)
  }

  @Test
  fun `Panels 6 - the menu of a document holds Open and the two that go to another thread`() {
    assertEquals(listOf("Open" to true, "Send to thread…" to true, "Ask another thread…" to true), documentMenuEntries(canOpen = true))
    // A document that cannot be opened lists Open, not enabled, and keeps the two that go to another thread.
    assertEquals(listOf("Open" to false, "Send to thread…" to true, "Ask another thread…" to true), documentMenuEntries(canOpen = false))
    // A choice acts only while the window shows that thread and that document.
    assertEquals(true, documentStillShown("t1", listOf("docs/a.md", "docs/b.md"), "t1", "docs/b.md"))
    assertEquals(false, documentStillShown("t2", listOf("docs/b.md"), "t1", "docs/b.md"))
    assertEquals(false, documentStillShown("t1", listOf("docs/a.md"), "t1", "docs/b.md"))
    assertEquals(false, documentStillShown(null, listOf("docs/b.md"), "t1", "docs/b.md"))
    // A document with no title is named by its file name.
    assertEquals("plan.md", documentTitle("", "docs/superpowers/plan.md"))
    assertEquals("plan.md", documentTitle("  ", "plan.md"))
    assertEquals("The plan", documentTitle("The plan", "docs/plan.md"))
    // Final review 3: a path with no file name still gives a name.
    assertEquals("plan.md", documentTitle("", "docs/plan.md/"))
    assertEquals("/", documentTitle("", "/"))
    assertEquals("Untitled", documentTitle("", ""))
    // A document that can be opened says its turn; one that cannot says why, in its place.
    assertEquals(listOf("turn 2", "removed", "not checked"), listOf(j3.threads.DocState.THERE, j3.threads.DocState.REMOVED, j3.threads.DocState.UNKNOWN).map { documentFact(DocumentRow("P", "p.md", 2, it)) })
  }

  private val work = Space("work", "Work", listOf("/x/j3", "/x/sintick"), null)
  private val home = Space("home", "Home", listOf("/x/j3/"), null)
  private val play = Space("play", "Play", listOf("/x/other"), null)

  @Test
  fun `D6 - Works in starts with the workspace of this window, and where else the project is`() {
    val state = threadPanelState(thread(), null, null)!!
    assertEquals("Home", alsoIn("/x/j3", "work", listOf(work, home, play)))
    assertEquals("", alsoIn("/x/other", "play", listOf(work, play)))
    assertEquals("Home, Play", alsoIn("/x/a", "work", listOf(work, home.copy(projects = listOf("/x/a")), play.copy(projects = listOf("/x/a/")))))
    val rows = workspace(state, "/h", emptyList(), SpacePlace("Work", "Home")).rows
    assertEquals(FactRow("Workspace", "Work", "· also in Home", icon = STACK_ICON), rows.first())
    assertEquals("Project", rows[1].name)
    assertEquals(FactRow("Workspace", "Play", icon = STACK_ICON), workspace(state, "/h", emptyList(), SpacePlace("Play", "")).rows.first())
    // Without a window's workspace: no row.
    assertEquals("Project", workspace(state, "/h", emptyList()).rows.first().name)
    // The model gives the row from the window's workspace and the thread's project.
    val shown = thread()
    val model = DetailsModel(thread = { shown }, threads = { listOf(shown) }, transcript = { emptyList() }, projects = { emptyList() }, repos = { emptyList() }, home = "/h")
    val facts = model.facts(DetailsAsk(state, emptyList(), null, null, WindowSpace("work", "Work", listOf(work, home, play))))
    assertEquals(FactRow("Workspace", "Work", "· also in Home", icon = STACK_ICON), facts.workspace?.rows?.first())
  }

  @Test
  fun `D6 - with no thread in front a Workspace block comes first, its chosen project filled, and the head says workspace and project`() {
    val root = Files.createTempDirectory("j3-details-space").toRealPath()
    try {
      val a = Files.createDirectories(root.resolve("sintick")).toString()
      val b = Files.createDirectories(root.resolve("billing")).toString()
      val elsewhere = Files.createDirectories(root.resolve("elsewhere")).toString()
      val threads = listOf(J3Thread("t1", "T", a, "replay", null, ThreadState.WORKING, null, 0, 0))
      val model = DetailsModel(thread = { null }, threads = { threads }, transcript = { emptyList() }, projects = { listOf(a, b, elsewhere) }, repos = { emptyList() }, home = "/home/u")
      val space = WindowSpace("work", "Work", listOf(Space("work", "Work", listOf(a, b), null)), projects = listOf(a, b))
      val chosen = model.facts(DetailsAsk(null, emptyList(), a, null, space))
      assertEquals("Work · sintick", chosen.title)
      assertEquals(listOf(BlockId.SPACE, BlockId.PROJECT, BlockId.COMMANDS), detailsBlocks(chosen, emptySet()).map { it.id })
      assertEquals("Work", chosen.space?.name)
      assertEquals(listOf("sintick" to true, "billing" to false), chosen.space?.rows?.map { it.name to it.chosen })
      // All projects: the block alone, no row filled, and no Project block.
      val all = model.facts(DetailsAsk(null, emptyList(), null, null, space))
      assertEquals("Work · All projects", all.title)
      assertEquals(listOf(BlockId.SPACE), detailsBlocks(all, emptySet()).map { it.id })
      assertEquals(listOf(false, false), all.space?.rows?.map { it.chosen })
    }
    finally {
      root.toFile().deleteRecursively()
    }
  }

  @Test
  fun `D6 Codex - in a workspace the title bar alone chooses the project, a workspace that is gone lists none, and a row says done only when nothing runs`() {
    val root = Files.createTempDirectory("j3-details-space2").toRealPath()
    try {
      val a = Files.createDirectories(root.resolve("a")).toString()
      val b = Files.createDirectories(root.resolve("b")).toString()
      val model = DetailsModel(thread = { null }, threads = { emptyList() }, transcript = { emptyList() }, projects = { listOf(a, b) }, repos = { emptyList() }, home = "/home/u")
      val space = WindowSpace("work", "Work", emptyList(), projects = listOf(a, b))
      // A project picked in this window earlier does not stand in for `All projects` of the title bar.
      val all = model.facts(DetailsAsk(null, emptyList(), null, a, space))
      assertEquals("Work · All projects", all.title)
      assertEquals(listOf(false, false), all.space?.rows?.map { it.chosen })
      // The window's workspace is no longer in the store: no project of another workspace is listed.
      val gone = windowSpaceOf("work", emptyList()) { listOf(a) }
      assertEquals(emptyList<String>(), gone.projects)
      assertEquals(emptyList<ProjectRow>(), model.facts(DetailsAsk(null, emptyList(), null, null, gone)).space?.rows)
      assertEquals(listOf(a), windowSpaceOf("work", listOf(work)) { listOf(a) }.projects)
    }
    finally {
      root.toFile().deleteRecursively()
    }
    fun t(state: ThreadState) = J3Thread("t", "T", "/p", "replay", null, state, null, 0, 0).copy(outcome = j3.threads.TurnOutcome.DONE)
    assertEquals("2 working · 1 needs you", spaceRowWords(listOf(t(ThreadState.WORKING), t(ThreadState.WORKING), t(ThreadState.WAITING), t(ThreadState.IDLE))))
    assertEquals("1 done", spaceRowWords(listOf(t(ThreadState.IDLE))))
    assertEquals("no threads", spaceRowWords(emptyList()))
  }
}
