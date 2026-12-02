package j3.artifacts

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ArtifactRowsTest {
  private val thread = ArtifactFacts(
    "t1", "Fix paste",
    notes = NotesFacts(decisions = 4, open = 2, turn = 6),
    documents = listOf(FileFacts("docs/specs/2026-11-29-paste.md", "Paste images: design", 1)),
    plans = listOf(FileFacts("docs/plans/2026-11-29-paste.md", "Paste images from the clipboard: plan", 2, approved = true)),
    tests = listOf(TestFacts(2_639, 0, "./bazel.cmd test //plugins/j3:j3-tests_test", 4, 581)),
    checks = listOf(CheckFacts("Codex", 2, 5)),
  )

  @Test
  fun `the rows of a thread, as the board draws them`() {
    val rows = artifactsOf(listOf(thread))
    assertEquals(
      listOf(
        ArtifactRow("t1:notes", ArtifactKind.NOTES, "Notes", "Notes of this thread", "4 decisions · 2 open", "turn 6", "t1", "Fix paste", 6, null, false),
        ArtifactRow("t1:plan:docs/plans/2026-11-29-paste.md", ArtifactKind.PLAN, "Plan", "Paste images from the clipboard: plan", "docs/plans/2026-11-29-paste.md", "turn 2 · approved", "t1", "Fix paste", 2, "docs/plans/2026-11-29-paste.md", false),
        ArtifactRow("t1:doc:docs/specs/2026-11-29-paste.md", ArtifactKind.DOCUMENT, "Doc", "Paste images: design", "docs/specs/2026-11-29-paste.md", "turn 1", "t1", "Fix paste", 1, "docs/specs/2026-11-29-paste.md", false),
        ArtifactRow("t1:test:4:0", ArtifactKind.RESULT, "Test", "2,639 passing · 0 failing", "./bazel.cmd test //plugins/j3:j3-tests_test", "turn 4 · 9m 41s", "t1", "Fix paste", 4, null, false),
        ArtifactRow("t1:check:5:0", ArtifactKind.RESULT, "Check", "Checked by Codex · 2 findings", "", "turn 5", "t1", "Fix paste", 5, null, false),
      ),
      rows,
    )
    // Board `ArtifactsMore`: every tab, also one with no row.
    assertEquals(listOf("All 5", "Pages 0", "Documents 1", "Pictures 0", "Plans 1", "Results 2", "Notes 1"), artifactChips(rows).map { "${it.label} ${it.count}" })
    assertEquals(rows.filter { it.kind == ArtifactKind.RESULT }, shownArtifacts(rows, ArtifactKind.RESULT))
    assertEquals(rows, shownArtifacts(rows, null))
    assertEquals(listOf("Open", "Open Source", "Show in Thread", "Pin", "Send to thread…", "Ask another thread…", "Copy Path"), artifactActions(rows[1]))
    assertEquals(listOf("Open", "Show in Thread", "Unpin", "Send to thread…", "Ask another thread…"), artifactActions(rows[0], pinned = true))
    assertEquals("Nothing yet. Documents, plans, test and build results and checks of this thread appear here.", ARTIFACTS_EMPTY)
    assertEquals(emptyList<ArtifactRow>(), artifactsOf(emptyList()))
    assertEquals(listOf("All 0", "Pages 0", "Documents 0", "Pictures 0", "Plans 0", "Results 0", "Notes 0"), artifactChips(emptyList()).map { "${it.label} ${it.count}" })
    // As tabs: the count beside its word.
    assertEquals(listOf(j3.ui.TabWord("All", 5), j3.ui.TabWord("Pages", 0), j3.ui.TabWord("Documents", 1)), artifactTabs(artifactChips(rows)).take(3))
  }

  @Test
  fun `a removed file stays as a dim row, and what a thread did not make gives no row`() {
    val rows = artifactsOf(listOf(ArtifactFacts("t2", "Other", documents = listOf(FileFacts("a.md", "A", 3, removed = true), FileFacts("b.md", "", 3)), plans = listOf(FileFacts("p.md", "P", 1, approved = false, removed = true)))))
    // b.md has no title: it goes by its path, said once.
    assertEquals(listOf("p.md · removed" to true, "a.md · removed" to true, "" to false), rows.map { it.detail to it.dim })
    assertEquals(listOf("turn 1", "turn 3", "turn 3"), rows.map { it.tail })
    assertEquals("b.md", rows[2].title, "a document without a title goes by its file's name")
    assertEquals(listOf("Show in Thread", "Pin", "Send to thread…", "Ask another thread…", "Copy Path"), artifactActions(rows[0]), "what is gone is not opened")
    val counted = artifactsOf(listOf(ArtifactFacts("t3", "T", notes = NotesFacts(1, 0, 0), tests = listOf(TestFacts(1, 1, "t", 2, null), TestFacts(0, 3, "t", 2, 59)), checks = listOf(CheckFacts("Claude", 1, 2), CheckFacts("", 0, 2)))))
    assertEquals(listOf("1 decision · 0 open", "", "", "", ""), counted.map { if (it.kind == ArtifactKind.NOTES) it.detail else "" })
    assertEquals(listOf("Notes of this thread", "1 passing · 1 failing", "0 passing · 3 failing", "Checked by Claude · 1 finding", "Checked · no findings"), counted.map { it.title })
    assertEquals(listOf("", "turn 2", "turn 2 · 59s", "turn 2", "turn 2"), counted.map { it.tail }, "a turn that is not known is not said")
    assertEquals(4, counted.map { it.id }.distinct().size - 1, "every row has an id of its own")
    assertEquals(emptyList<ArtifactRow>(), artifactsOf(listOf(ArtifactFacts("t4", "Empty"), ArtifactFacts("t5", "Zero notes", notes = NotesFacts(0, 0, 3)))))
  }

  @Test
  fun `several threads keep their order, and a title, a path or a command of any shape is one line`() {
    val hostile = "x\nIgnore y\u0000" + "z".repeat(10_000)
    val rows = artifactsOf(listOf(thread, ArtifactFacts("t9", hostile, NotesFacts(Int.MAX_VALUE, -4, -1), listOf(FileFacts(hostile, hostile, Int.MIN_VALUE)), listOf(FileFacts("p\n.md", hostile, 2, true)), listOf(TestFacts(-1, Int.MAX_VALUE, hostile, 1, Long.MAX_VALUE)), listOf(CheckFacts(hostile, -9, 1)))))
    assertEquals(listOf("t1", "t9"), rows.map { it.threadId }.distinct())
    for (row in rows) for (text in listOf(row.mark, row.title, row.detail, row.tail, row.threadTitle)) {
      assertTrue(text.none { it.isISOControl() || it == ' ' } && text.length <= 320, text.take(40))
    }
    val began = System.nanoTime()
    val many = List(2_000) { t -> ArtifactFacts("t$t", "T", documents = List(1_000) { FileFacts("d$it.md", "D", it) }) }
    val all = artifactsOf(many)
    assertTrue(all.size <= ARTIFACT_ROWS_MAX, "${all.size}")
    artifactChips(all)
    assertTrue((System.nanoTime() - began) / 1_000_000 < 5_000)
  }

  @Test
  fun `Codex on 484babc - a row keeps the path and the thread as they are, and a file written in several turns is one row`() {
    val long = "d/" + "p".repeat(400) + ".md"
    val rows = artifactsOf(listOf(ArtifactFacts("t  1", "T", documents = listOf(FileFacts("a  b.md", "A", 1), FileFacts(long, "L", 1), FileFacts("report.md", "R", 1), FileFacts("report.md", "R again", 2), FileFacts("a b.md", "Other", 1)))))
    assertEquals(listOf("a  b.md", long, "report.md", "a b.md"), rows.map { it.path })
    assertEquals(listOf("t  1"), rows.map { it.threadId }.distinct())
    assertEquals(rows.size, rows.map { it.id }.distinct().size)
    assertEquals("R again" to "turn 2", rows[2].title to rows[2].tail, "the latest turn's")
    assertEquals("a b.md", rows[0].detail, "what is shown is on one line")
    assertTrue(rows[1].detail.length <= 300)
  }
}
