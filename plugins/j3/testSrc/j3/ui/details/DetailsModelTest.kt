package j3.ui.details

import j3.agents.FileDiff
import j3.agents.ToolStatus
import j3.setup.SetupGroup
import j3.setup.SetupGroupView
import j3.setup.SetupRow
import j3.threads.DocState
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.ui.panel.threadPanelState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class DetailsModelTest {
  private fun <T> inFolder(block: (Path) -> T): T {
    val root = Files.createTempDirectory("j3-details").toRealPath()
    try {
      return block(root)
    }
    finally {
      root.toFile().deleteRecursively()
    }
  }

  private fun thread(id: String, project: Path, worktree: Path? = null, state: ThreadState = ThreadState.IDLE) =
    J3Thread(id, "Thread $id", project.toString(), "replay", null, state, "s", 0, 0, worktreePath = worktree?.toString(), branch = worktree?.let { "j3/x" })

  private fun model(threads: List<J3Thread>, items: Map<String, List<TranscriptItem>> = emptyMap(), projects: List<String> = emptyList()) =
    DetailsModel(thread = { id -> threads.firstOrNull { it.id == id } }, threads = { threads }, transcript = { items[it].orEmpty() }, projects = { projects }, repos = { emptyList() }, home = "/home/u")

  private val setup = listOf(SetupGroupView(SetupGroup.SKILLS, "Skills", 1, listOf(SetupRow("tdd", source = "User")), collapsed = false))

  private fun wrote(key: String, path: String) = TranscriptItem.ToolCall(key, "Write $path", "edit", ToolStatus.DONE, diff = FileDiff(path, null, "# Title of $path\n"), paths = listOf(path))

  @Test
  fun `Details lists an HTML document in the thread folder`() = inFolder { root ->
    val project = Files.createDirectories(root.resolve("project"))
    Files.writeString(project.resolve("page.HTML"), "<title>Page</title>")
    val shown = thread("a", project)
    val items = listOf(TranscriptItem.UserMessage("t1-u", "go"), wrote("t1-a", "page.HTML"))
    val facts = model(listOf(shown), mapOf("a" to items)).facts(DetailsAsk(threadPanelState(shown, null, null), emptyList(), null, null))
    assertEquals("page.HTML", facts.documents.single().path)
    assertEquals(DocState.THERE, facts.documents.single().state)
  }

  @Test
  fun `the documents of a thread say whether each can still be opened`() = inFolder { root ->
    val project = Files.createDirectories(root.resolve("project"))
    Files.createDirectories(project.resolve("docs"))
    Files.writeString(project.resolve("docs/plan.md"), "# Plan\n")
    Files.writeString(root.resolve("secret.md"), "# Outside\n")
    val shown = thread("a", project)
    val items = listOf(TranscriptItem.UserMessage("t1-u", "go"), wrote("t1-a", "docs/plan.md"), wrote("t1-b", "docs/gone.md"), wrote("t1-c", root.resolve("secret.md").toString()))
    val facts = model(listOf(shown), mapOf("a" to items)).facts(DetailsAsk(threadPanelState(shown, null, null), emptyList(), null, null))
    // The file outside the folder is no document of the thread: it is not listed.
    assertEquals(listOf(DocState.REMOVED, DocState.THERE), facts.documents.map { it.state })
    assertEquals("docs/plan.md", facts.documents.last().path)
    assertEquals("a", facts.threadId)
    // No setup was read for the thread: no block of it, and nothing said about files of it.
    assertNull(facts.setup)
  }

  @Test
  fun `a snapshot says the message of its turn, also after a message from another thread`() = inFolder { root ->
    val project = Files.createDirectories(root.resolve("project"))
    val shown = thread("a", project)
    val items = listOf(TranscriptItem.UserMessage("t1-u", "go"), TranscriptItem.FromThread("t2-u", "other", "Tidy routes", "claude", "Which file?"), TranscriptItem.UserMessage("t3-u", "add the test"))
    val taken = j3.ui.panel.SnapshotsSection(listOf(3, 2).map { j3.ui.panel.SnapshotRow(it, "", "", label = "before turn $it", age = "1m") })
    val facts = model(listOf(shown), mapOf("a" to items)).facts(DetailsAsk(threadPanelState(shown, null, null)!!.copy(snapshots = taken), emptyList(), null, null))
    assertEquals(listOf("before “add the test”", "before “Which file?”"), facts.snapshots!!.rows.map { it.what })
    // Turn 2 was cut away: the snapshot before turn 3 is still of the message of turn 3.
    val cut = listOf(items[0], items[2])
    val after = model(listOf(shown), mapOf("a" to cut)).facts(DetailsAsk(threadPanelState(shown, null, null)!!.copy(snapshots = taken), emptyList(), null, null))
    assertEquals(listOf("before “add the test”", "before the turn"), after.snapshots!!.rows.map { it.what })
  }

  @Test
  fun `a file that the agent named in two ways is one document, as its latest turn wrote it`() = inFolder { root ->
    val project = Files.createDirectories(root.resolve("project"))
    Files.createDirectories(project.resolve("docs"))
    Files.writeString(project.resolve("docs/plan.md"), "# Plan\n")
    val shown = thread("a", project)
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "go"), wrote("t1-a", project.resolve("docs/plan.md").toString()), wrote("t1-b", "docs/gone.md"),
      TranscriptItem.UserMessage("t2-u", "again"), wrote("t2-a", "docs/plan.md"), wrote("t2-b", "./docs/gone.md"),
    )
    val facts = model(listOf(shown), mapOf("a" to items)).facts(DetailsAsk(threadPanelState(shown, null, null), emptyList(), null, null))
    assertEquals(listOf(Triple("docs/gone.md", 2, DocState.REMOVED), Triple("docs/plan.md", 2, DocState.THERE)), facts.documents.map { Triple(it.path, it.turn, it.state) })
    // Many spellings of one file take the place of no other document: the file is one row, and the older document is listed.
    Files.writeString(project.resolve("docs/old.md"), "# Old\n")
    val spelled = listOf(TranscriptItem.UserMessage("t1-u", "go"), wrote("t1-a", "docs/old.md"), TranscriptItem.UserMessage("t2-u", "again")) +
                  (1..60).map { wrote("t2-a$it", "./".repeat(it) + "docs/plan.md") }
    val many = model(listOf(shown), mapOf("a" to spelled)).facts(DetailsAsk(threadPanelState(shown, null, null), emptyList(), null, null))
    assertEquals(listOf("docs/plan.md" to 2, "docs/old.md" to 1), many.documents.map { it.path to it.turn })
    // An inside path of 200 and more characters, spelled in several ways, is one row: it is one file on the disk.
    val deep = "d".repeat(120) + "/" + "e".repeat(120)
    Files.createDirectories(project.resolve(deep))
    Files.writeString(project.resolve("$deep/long.md"), "# Long\n")
    val longInside = listOf(TranscriptItem.UserMessage("t1-u", "go"), wrote("t1-a", "$deep/long.md"), wrote("t1-b", "./$deep/long.md"), wrote("t1-c", project.resolve("$deep/long.md").toString()),
                            wrote("t1-d", "$deep/../${"e".repeat(120)}/long.md"))
    assertEquals(listOf("$deep/long.md"), model(listOf(shown), mapOf("a" to longInside)).facts(DetailsAsk(threadPanelState(shown, null, null), emptyList(), null, null)).documents.map { it.path })
    // Files outside the folder are not listed, whatever their paths.
    val long = "/elsewhere/" + "d".repeat(300)
    val cut = listOf(TranscriptItem.UserMessage("t1-u", "go"), wrote("t1-a", "$long/one.md"), wrote("t1-b", "$long/two.md"))
    assertEquals(0, model(listOf(shown), mapOf("a" to cut)).facts(DetailsAsk(threadPanelState(shown, null, null), emptyList(), null, null)).documents.size)
  }

  @Test
  fun `no facts are made while the folder of the thread and the folder the panel shows are not the same`() = inFolder { root ->
    val project = Files.createDirectories(root.resolve("project"))
    val worktree = Files.createDirectories(root.resolve("worktree"))
    Files.createDirectories(worktree.resolve("docs"))
    Files.writeString(worktree.resolve("docs/plan.md"), "# Plan\n")
    val before = thread("a", project)
    // The thread got its worktree; the panel still shows the project folder.
    val now = thread("a", project, worktree)
    val items = listOf(TranscriptItem.UserMessage("t1-u", "go"), wrote("t1-a", "docs/plan.md"))
    val stale = model(listOf(now), mapOf("a" to items)).facts(DetailsAsk(threadPanelState(before, null, null), setup, null, null))
    assertEquals(DetailsFacts(title = "Thread a", threadId = "a"), stale)
    // With the panel on the same folder the facts are made.
    val fresh = model(listOf(now), mapOf("a" to items)).facts(DetailsAsk(threadPanelState(now, null, null), setup, null, null))
    assertEquals(listOf(DocState.THERE), fresh.documents.map { it.state })
  }

  @Test
  fun `setup files that only the project folder has are named for a thread in a worktree`() = inFolder { root ->
    val project = Files.createDirectories(root.resolve("project"))
    val worktree = Files.createDirectories(root.resolve("worktree"))
    Files.createDirectories(project.resolve(".claude"))
    Files.writeString(project.resolve(".claude/settings.local.json"), "{\"env\": {\"KEY\": \"fixture-secret-value\"}}")
    Files.writeString(project.resolve("CLAUDE.local.md"), "fixture-secret-value")
    Files.writeString(project.resolve(".mcp.json"), "{}")
    Files.writeString(worktree.resolve(".mcp.json"), "{}")
    val shown = thread("a", project, worktree)
    val facts = model(listOf(shown)).facts(DetailsAsk(threadPanelState(shown, null, null), setup, null, null))
    assertEquals(listOf(".claude/settings.local.json", "CLAUDE.local.md"), facts.setup!!.missing)
    // Names only: nothing of a file is anywhere in what the window shows.
    assertTrue("fixture-secret-value" !in facts.toString())
    // In the project folder itself nothing is missing, and a project folder that cannot be asked says nothing.
    assertEquals(emptyList<String>(), model(listOf(thread("b", project))).facts(DetailsAsk(threadPanelState(thread("b", project), null, null), setup, null, null)).setup!!.missing)
    val lost = thread("c", root.resolve("no-such-folder"), worktree)
    assertEquals(emptyList<String>(), model(listOf(lost)).facts(DetailsAsk(threadPanelState(lost, null, null), setup, null, null)).setup!!.missing)
    assertNull(setupFilesIn(root.resolve("no-such-folder").toString()))
  }

  @Test
  fun `a link in place of a setup file is not a setup file`() = inFolder { root ->
    val project = Files.createDirectories(root.resolve("project"))
    Files.writeString(root.resolve("elsewhere.md"), "x")
    Files.createSymbolicLink(project.resolve("CLAUDE.local.md"), root.resolve("elsewhere.md"))
    assertEquals(emptySet<String>(), setupFilesIn(project.toString()))
  }

  @Test
  fun `with no thread in front the window is about one project, or lists them`() = inFolder { root ->
    val a = Files.createDirectories(root.resolve("alpha")).toString()
    val b = Files.createDirectories(root.resolve("beta")).toString()
    val threads = listOf(thread("1", Path.of(a), state = ThreadState.WORKING), thread("2", Path.of(b), state = ThreadState.WAITING))
    val both = model(threads, projects = listOf(a, b))
    // No project chosen: one row for each.
    val listed = both.facts(DetailsAsk(null, emptyList(), null, null))
    assertEquals(listOf("alpha" to "1 working", "beta" to "1 needs you"), listed.projects.map { it.name to it.threads })
    assertEquals("2 projects", listed.title)
    assertNull(listed.project)
    // The project of the chooser. One picked in this window before does not go before it: the chooser is an act.
    assertEquals("alpha", both.facts(DetailsAsk(null, emptyList(), a, null)).project!!.name)
    assertEquals("alpha", both.facts(DetailsAsk(null, emptyList(), a, b)).project!!.name)
    // With all projects chosen, the project picked in the list of this window is shown.
    assertEquals("beta", both.facts(DetailsAsk(null, emptyList(), null, b)).project!!.name)
    // A project that is not known is not shown: the list is.
    assertNull(both.facts(DetailsAsk(null, emptyList(), "/no/such/project", null)).project)
    // The only project there is needs no choosing.
    val one = model(threads, projects = listOf(a)).facts(DetailsAsk(null, emptyList(), null, null))
    assertEquals("alpha" to NONE_FOOTER, one.project!!.name to one.footer)
    assertEquals("1 working", one.project!!.threads)
    // The chooser on the threads with no project: the only project there is does not stand in for it.
    assertNull(model(threads, projects = listOf(a)).facts(DetailsAsk(null, emptyList(), j3.repos.NO_PROJECT_FILTER, null)).project)
    // No project at all: nothing to show.
    assertEquals(DetailsFacts(title = ""), model(emptyList()).facts(DetailsAsk(null, emptyList(), null, null)))
  }

  @Test
  fun `what was made for another thread is not shown for the thread in front`() {
    val made = DetailsFacts(title = "A", threadId = "a", thread = listOf(FactRow("Agent", "Claude")))
    assertEquals(made, shownFacts(made, "a", "A"))
    assertEquals(DetailsFacts(title = "B", threadId = "b"), shownFacts(made, "b", "B"))
    // The facts of a thread are not shown once no thread is in front, and those of a project not for a thread.
    assertEquals(DetailsFacts(title = ""), shownFacts(made, null, ""))
    assertEquals(DetailsFacts(title = "A", threadId = "a"), shownFacts(DetailsFacts(title = "p", project = null, footer = NONE_FOOTER), "a", "A"))
  }

  @Test
  fun `a folder of setup files that cannot be looked into says nothing is known, not that a file is missing`() = inFolder { root ->
    val project = Files.createDirectories(root.resolve("project"))
    val closed = Files.createDirectories(project.resolve(".claude"))
    Files.writeString(closed.resolve("settings.local.json"), "{}")
    val rights = Files.getPosixFilePermissions(closed)
    Files.setPosixFilePermissions(closed, emptySet())
    try {
      assertNull(setupFilesIn(project.toString()))
    }
    finally {
      Files.setPosixFilePermissions(closed, rights)
    }
    assertEquals(setOf(".claude/settings.local.json"), setupFilesIn(project.toString()))
  }

  @Test
  fun titleFollowsTheCurrentPanelWhileFactsLoad() {
    assertNull(detailsHeader("b", "a", "A", "Project"))
    assertNull(detailsHeader(null, "a", "A", "Project"))
    assertNull(detailsHeader("b", null, null, "Project"))
    assertEquals("Project", detailsHeader(null, null, null, "Project"))
    assertEquals("B", detailsHeader("b", "b", "B", "Project"))
    val before = DetailsFacts(title = "B", threadId = "b", thread = listOf(FactRow("Agent", "Codex")))
    assertEquals(before.copy(title = "Renamed"), shownFacts(before, "b", "Renamed"))
  }

  @Test
  fun `a draft whose agent only stands in says that there is none`() {
    val none = J3Thread("a", "New thread", "/x", "claude", null, j3.threads.ThreadState.IDLE, null, 0, 0, agentStandIn = true)
    fun of(thread: J3Thread) = model(listOf(thread)).facts(DetailsAsk(threadPanelState(thread, null, null), emptyList(), null, null))
    assertEquals("" to "No agent", of(none).let { it.agentId to it.agentName })
    assertEquals("claude", of(none.copy(agentStandIn = false)).agentId)
  }
}
