package j3.artifacts

import j3.actions.CommandKind
import j3.actions.ProjectScript
import j3.agents.FileDiff
import j3.agents.PermissionChoice
import j3.agents.ToolStatus
import j3.threads.NotesSummary
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ArtifactFactsTest {
  private val scripts = listOf(
    ProjectScript("Test", "./bazel.cmd test //x", kind = CommandKind.TEST, summary = "finished with (\\d+) passing.* (\\d+) failing"),
    ProjectScript("Build", "make all", kind = CommandKind.BUILD),
  )
  private val choices = listOf(PermissionChoice("allow", "Allow", true), PermissionChoice("reject", "Reject", false))

  private fun user(turn: Int) = TranscriptItem.UserMessage("t$turn-u", "go")
  private fun edit(key: String, path: String, after: String) = TranscriptItem.ToolCall(key, "Write $path", "edit", ToolStatus.DONE, diff = FileDiff(path, null, after), paths = listOf(path))
  private fun run(key: String, command: String, output: String?, exit: Int = 0) =
    TranscriptItem.ToolCall(key, command, "execute", ToolStatus.DONE, output, startedAt = 1_000, endedAt = 582_000, exitCode = exit, command = command)
  private fun check(key: String, result: String?, status: ToolStatus = ToolStatus.DONE) =
    TranscriptItem.ToolCall(key, "Review the last commit", "think", status, result, toolName = "Agent", subject = "codex:codex-rescue", answered = result != null)

  private val items = listOf(
    user(1),
    edit("t1-a", "docs/specs/paste.md", "# Paste images: design\n\ntext"),
    user(2),
    TranscriptItem.ToolCall("t2-plan", "Plan", "switch_mode", ToolStatus.DONE, "# Plan: Paste images from the clipboard\n\n1. one\n2. two"),
    TranscriptItem.Permission("t2-ask", "t2-plan", "Ready to code?", choices, chosenId = "allow", resolved = true, kind = "switch_mode", savedAs = "docs/plans/2026-11-29-paste.md"),
    user(3),
    // The agent wrote into the saved plan afterwards: the file stays a plan, and is no second row among the documents.
    edit("t3-a", "docs/plans/2026-11-29-paste.md", "# Plan\n\nmore"),
    run("t3-b", "make all", null),
    user(4),
    run("t4-a", "./bazel.cmd test //x", "noise\nfinished with 2639 passing and 0 failing\n"),
    user(5),
    check("t5-a", "## Findings\n\n1. one\n2. two\n"),
    // A check that did not end gave nothing.
    check("t5-b", null, ToolStatus.FAILED),
  )

  private fun facts(notes: NotesSummary? = NotesSummary(4, 2, false), notesTurn: Int? = 6, removed: (String) -> Boolean = { false }) =
    artifactFacts("t1", "Fix paste", items, scripts, notes, notesTurn, removed, nowMs = 0)

  @Test
  fun `a check whose text is the receipt of a background subagent has no result, and counts no findings`() {
    val receipt = j3.threads.TRIAL_RECEIPT + "\n\n## Findings\n\n1. one\n2. two\n3. three\n"
    val launched = listOf(user(1), check("t1-a", receipt), check("t1-b", "## Findings\n\n1. one\n"))
    val facts = artifactFacts("t1", "Fix paste", launched, scripts, null, null, { false }, nowMs = 0)
    assertEquals(listOf(CheckFacts("Codex", 1, 1)), facts.checks)
  }

  @Test
  fun `the HTML artifact has its file name and turn`() {
    val written = listOf(user(1), edit("t1-a", "docs/demo.html", "<title>Demo</title>"))
    val facts = artifactFacts("t1", "Demo", written, scripts, null, null, { false }, nowMs = 0)
    assertEquals(listOf(FileFacts("docs/demo.html", "demo.html", 1)), facts.documents)
  }

  @Test
  fun `what a conversation holds becomes the facts of its thread`() {
    assertEquals(
      ArtifactFacts(
        "t1", "Fix paste", notes = NotesFacts(4, 2, 6),
        documents = listOf(FileFacts("docs/specs/paste.md", "Paste images: design", 1)),
        plans = listOf(FileFacts("docs/plans/2026-11-29-paste.md", "Paste images from the clipboard", 2, approved = true)),
        tests = listOf(TestFacts(2_639, 0, "./bazel.cmd test //x", 4, 581, mark = "Test"), TestFacts(0, 0, "make all", 3, 581, words = "exit 0", mark = "Build")),
        checks = listOf(CheckFacts("Codex", 2, 5)),
      ),
      facts(),
    )
  }

  @Test
  fun `notes that hold nothing, a file that is gone, a turn that is not known`() {
    assertNull(facts(notes = null).notes)
    assertNull(facts(notes = NotesSummary(0, 0, true)).notes)
    assertEquals(NotesFacts(4, 2, 0), facts(notesTurn = null).notes)
    val gone = facts(removed = { it == "docs/specs/paste.md" })
    assertEquals(listOf(true), gone.documents.map { it.removed })
    assertEquals(listOf(false), gone.plans.map { it.removed })
  }

  @Test
  fun `a result that was not counted says its own words, under the mark of its kind`() {
    val rows = artifactsOf(listOf(facts()))
    assertEquals(listOf("Test: 2,639 passing · 0 failing", "Build: exit 0"), rows.filter { it.kind == ArtifactKind.RESULT && it.mark != "Check" }.map { "${it.mark}: ${it.title}" })
    // The facts of a thread without a declared command, a plan or a check: its documents alone.
    val bare = artifactFacts("t1", "Fix paste", items.take(2), emptyList(), null, null, { false }, nowMs = 0)
    assertEquals(ArtifactFacts("t1", "Fix paste", documents = listOf(FileFacts("docs/specs/paste.md", "Paste images: design", 1))), bare)
  }

  @Test
  fun `the item a turn begins with, for Show in Thread`() {
    assertEquals("t4-u", turnKey(items, 4))
    assertEquals("t1-u", turnKey(items, 1))
    assertNull(turnKey(items, 0))
    assertNull(turnKey(items, 9))
    // A message handed over in the middle of a turn begins none.
    assertEquals("t2-u", turnKey(listOf(user(1), TranscriptItem.UserMessage("s", "also", steer = true), user(2)), 2))
  }

  @Test
  fun `what goes to another thread of a row - where it is, never what is in it`() {
    val rows = artifactsOf(listOf(facts()))
    assertEquals("The document “Paste images: design” is at docs/specs/paste.md in the thread's folder.", artifactPiece(rows.first { it.mark == "Doc" }))
    assertEquals("Test of “Fix paste”, turn 4: 2,639 passing · 0 failing (./bazel.cmd test //x)", artifactPiece(rows.first { it.mark == "Test" }))
    assertEquals("Check of “Fix paste”, turn 5: Codex check · 2 findings", artifactPiece(rows.first { it.mark == "Check" }))
    assertEquals("Notes of “Fix paste”: 4 decisions · 2 open", artifactPiece(rows.first { it.mark == "Notes" }))
  }

  @Test
  fun `the threads a place shows, and what the header's choice says`() {
    data class T(val id: String, val project: String, val title: String)
    val threads = listOf(T("a", "/w/j3", "Fix paste"), T("b", "/w/j3", "Other"), T("c", "/w/site", "Third"))
    fun shown(place: ArtifactPlace) = threadsOf(place, threads, { it.id }, { it.project }).map { it.id }
    assertEquals(listOf("a"), shown(ArtifactPlace.Thread("a", "/w/j3")))
    assertEquals(listOf("a", "b"), shown(ArtifactPlace.Project("/w/j3")))
    assertEquals(listOf("a", "b", "c"), shown(ArtifactPlace.All))
    assertEquals(emptyList<String>(), shown(ArtifactPlace.Thread("gone", "/w/j3")))
    // From where the user is, outwards: the thread, its project, all projects. A wider place can be picked; where the user is comes first.
    assertEquals(
      listOf(ArtifactPlace.Thread("a", "/w/j3") to "Fix paste", ArtifactPlace.Project("/w/j3") to "j3", ArtifactPlace.All to "All projects"),
      placeChoices(ArtifactPlace.Thread("a", "/w/j3")) { "Fix paste" },
    )
    assertEquals(listOf(ArtifactPlace.Thread("a", null) to "Fix paste", ArtifactPlace.All to "All projects"), placeChoices(ArtifactPlace.Thread("a", null)) { "Fix paste" })
    assertEquals(listOf(ArtifactPlace.Project("/w/site") to "site", ArtifactPlace.All to "All projects"), placeChoices(ArtifactPlace.Project("/w/site")) { null })
    assertEquals(listOf(ArtifactPlace.All to "All projects"), placeChoices(ArtifactPlace.All) { null })
    // A pick holds while the user stays where it was made; when the place changes, the window follows again.
    val here = ArtifactPlace.Thread("a", "/w/j3")
    assertEquals(ArtifactPlace.All, placeShown(here, PlacePick(here, ArtifactPlace.All)))
    assertEquals(ArtifactPlace.Thread("b", "/w/j3"), placeShown(ArtifactPlace.Thread("b", "/w/j3"), PlacePick(here, ArtifactPlace.All)))
    assertEquals(here, placeShown(here, null))
    // Only a window that shows more than one thread names the thread on each row.
    assertEquals(listOf(false, true, true), listOf(here, ArtifactPlace.Project("/w/j3"), ArtifactPlace.All).map { namesThreads(it) })
    assertEquals("Nothing yet. Documents, plans, test and build results and checks of this thread appear here.", artifactsEmpty(here))
    assertEquals("Nothing yet. Documents, plans, test and build results and checks of the threads of j3 appear here.", artifactsEmpty(ArtifactPlace.Project("/w/j3")))
    assertEquals("Nothing yet. Documents, plans, test and build results and checks of every thread appear here.", artifactsEmpty(ArtifactPlace.All))
  }

  @Test
  fun `a row knows the folder its thread worked in when it was made`() {
    val rows = artifactsOf(listOf(facts().copy(folder = "/w/site")))
    assertEquals(setOf<String?>("/w/site"), rows.map { it.folder }.toSet())
    assertEquals(setOf<String?>(null), artifactsOf(listOf(facts())).map { it.folder }.toSet())
  }

  @Test
  fun `a check whose findings could not be counted says no number - never that there were none`() {
    val uncounted = items.map { if (it.key == "t5-a") check("t5-a", "Critical: one thing is wrong.") else it }
    val facts = artifactFacts("t1", "Fix paste", uncounted, scripts, null, null, { false }, nowMs = 0)
    assertEquals(listOf(CheckFacts("Codex", null, 5)), facts.checks)
    assertEquals(listOf("Codex check" to ""), artifactsOf(listOf(facts)).filter { it.mark == "Check" }.map { it.title to it.fact })
    // Counted, and none: said.
    assertEquals(listOf("Codex check" to "no findings"), artifactsOf(listOf(facts.copy(checks = listOf(CheckFacts("Codex", 0, 5))))).filter { it.mark == "Check" }.map { it.title to it.fact })
  }

  @Test
  fun `#14 - a check whose answer says it found nothing is a check with no findings`() {
    val clean = items.map { if (it.key == "t5-a") check("t5-a", "I read the commit.\n\nNo findings.") else it }
    val facts = artifactFacts("t1", "Fix paste", clean, scripts, null, null, { false }, nowMs = 0)
    assertEquals(listOf(CheckFacts("Codex", 0, 5)), facts.checks)
    assertEquals(listOf("Codex check" to "no findings"), artifactsOf(listOf(facts)).filter { it.mark == "Check" }.map { it.title to it.fact })
  }

  @Test
  fun `rows made for another place are not shown at this one`() {
    val a = ArtifactPlace.Thread("a", "/w/j3")
    val rows = artifactsOf(listOf(facts()))
    assertEquals(rows, rowsAt(RowsMade(a, rows), a))
    assertNull(rowsAt(RowsMade(a, rows), ArtifactPlace.Thread("b", "/w/j3")))
    assertNull(rowsAt(RowsMade(a, rows), ArtifactPlace.All))
    assertNull(rowsAt(null, a))
  }
}
