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
        ArtifactRow("t1:notes", ArtifactKind.NOTES, "Notes", "Notes of this thread", "", "turn 6", "t1", "Fix paste", 6, null, false, fact = "4 decisions · 2 open"),
        ArtifactRow("t1:plan:docs/plans/2026-11-29-paste.md", ArtifactKind.PLAN, "Plan", "Paste images from the clipboard: plan", "", "turn 2 · approved", "t1", "Fix paste", 2, "docs/plans/2026-11-29-paste.md", false),
        ArtifactRow("t1:doc:docs/specs/2026-11-29-paste.md", ArtifactKind.DOCUMENT, "Doc", "Paste images: design", "", "turn 1", "t1", "Fix paste", 1, "docs/specs/2026-11-29-paste.md", false),
        ArtifactRow("t1:test:4:0", ArtifactKind.RESULT, "Test", "2,639 passing · 0 failing", "./bazel.cmd test //plugins/j3:j3-tests_test", "turn 4", "t1", "Fix paste", 4, null, false, fact = "9m 41s"),
        ArtifactRow("t1:check:5:0", ArtifactKind.RESULT, "Check", "Codex check", "", "turn 5", "t1", "Fix paste", 5, null, false, fact = "2 findings", findings = 2, check = true),
      ),
      rows,
    )
    // A kind with no row has no tab.
    assertEquals(listOf("All 5", "Documents 1", "Plans 1", "Results 2", "Notes 1"), artifactChips(rows).map { "${it.label} ${it.count}" })
    assertEquals(rows.filter { it.kind == ArtifactKind.RESULT }, shownArtifacts(rows, ArtifactKind.RESULT))
    assertEquals(rows, shownArtifacts(rows, null))
    assertEquals(listOf("Open", "Open Source", "Show in Thread", "Pin", "Send to thread…", "Ask another thread…", "Copy Path"), artifactActions(rows[1]))
    assertEquals(listOf("Open", "Show in Thread", "Unpin", "Send to thread…", "Ask another thread…"), artifactActions(rows[0], pinned = true))
    assertEquals("Nothing yet. Documents, plans, test and build results and checks of this thread appear here.", ARTIFACTS_EMPTY)
    assertEquals(emptyList<ArtifactRow>(), artifactsOf(emptyList()))
    assertEquals(listOf("All 0"), artifactChips(emptyList()).map { "${it.label} ${it.count}" })
    // As tabs: the count beside its word.
    assertEquals(listOf(j3.ui.TabWord("All", 5), j3.ui.TabWord("Documents", 1), j3.ui.TabWord("Plans", 1)), artifactTabs(artifactChips(rows)).take(3))
  }

  @Test
  fun `a removed file stays as a dim row, and what a thread did not make gives no row`() {
    val rows = artifactsOf(listOf(ArtifactFacts("t2", "Other", documents = listOf(FileFacts("a.md", "A", 3, removed = true), FileFacts("b.md", "", 3)), plans = listOf(FileFacts("p.md", "P", 1, approved = false, removed = true)))))
    // b.md has no title: it goes by its file name.
    assertEquals(listOf("removed" to true, "removed" to true, "" to false), rows.map { it.fact to it.dim })
    assertEquals(listOf("", "", ""), rows.map { it.detail })
    assertEquals(listOf("turn 1", "turn 3", "turn 3"), rows.map { it.tail })
    assertEquals("b.md", rows[2].title, "a document without a title goes by its file's name")
    assertEquals(listOf("Show in Thread", "Pin", "Send to thread…", "Ask another thread…", "Copy Path"), artifactActions(rows[0]), "what is gone is not opened")
    val counted = artifactsOf(listOf(ArtifactFacts("t3", "T", notes = NotesFacts(1, 0, 0), tests = listOf(TestFacts(1, 1, "t", 2, null), TestFacts(0, 3, "t", 2, 59)), checks = listOf(CheckFacts("Claude", 1, 2), CheckFacts("", 0, 2)))))
    assertEquals(listOf("", "", "", "", ""), counted.map { if (it.kind == ArtifactKind.NOTES) it.detail else "" })
    assertEquals(listOf("Notes of this thread", "1 passing · 1 failing", "0 passing · 3 failing", "Claude check", "Check"), counted.map { it.title })
    assertEquals(listOf("", "turn 2", "turn 2", "turn 2", "turn 2"), counted.map { it.tail }, "a turn that is not known is not said")
    assertEquals(listOf("1 decision · 0 open", "", "59s", "1 finding", "no findings"), counted.map { it.fact })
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
    val bare = artifactsOf(listOf(ArtifactFacts("t", "T", documents = listOf(FileFacts("d/a  b.md", "", 1), FileFacts(long, "", 1))))).map { it.title }
    assertEquals("a b.md", bare[0], "what is shown is on one line")
    assertTrue(bare[1].length <= 300)
  }

  private fun one(vararg facts: ArtifactFacts) = artifactsOf(facts.toList())

  @Test
  fun `P1 - a picture is its file name, its folder is the tail`() {
    val base = "docs/design/2026-12-10-message-pictures/Pictures.png"
    val row = one(ArtifactFacts("t", "T", pictures = listOf(FileFacts(base, "", 1)))).single()
    assertEquals(Triple("Pictures.png", "2026-12-10-message-pictures", ""), Triple(row.title, row.detail, row.fact))
    assertEquals("t:picture:$base", row.id)
    val gone = one(ArtifactFacts("t", "T", pictures = listOf(FileFacts(base, "", 1, removed = true)))).single()
    assertEquals(Triple("Pictures.png", "2026-12-10-message-pictures", true), Triple(gone.title, gone.detail, gone.dim))
    assertEquals("removed", gone.fact)
    assertEquals("", one(ArtifactFacts("t", "T", pictures = listOf(FileFacts("Pictures.png", "", 1)))).single().detail)
  }

  @Test
  fun `P1 - a document with a title is its title with no tail, one without is its file name and folder`() {
    val titled = one(ArtifactFacts("t", "T", documents = listOf(FileFacts("docs/a.md", "j3 Mermaid Implementation Plan", 1)))).single()
    assertEquals("j3 Mermaid Implementation Plan" to "", titled.title to titled.detail)
    val gone = one(ArtifactFacts("t", "T", documents = listOf(FileFacts("docs/a.md", "j3 Mermaid Implementation Plan", 1, removed = true)))).single()
    assertEquals("" to "removed", gone.detail to gone.fact)
    val plain = one(ArtifactFacts("t", "T", documents = listOf(FileFacts("docs/old-notes.md", "", 1)))).single()
    assertEquals("old-notes.md" to "docs", plain.title to plain.detail)
  }

  @Test
  fun `P1 - a check says who and what it found`() {
    fun check(by: String, findings: Int?) = one(ArtifactFacts("t", "T", checks = listOf(CheckFacts(by, findings, 1)))).single()
    val none = check("Codex", 0)
    assertEquals(listOf("Codex check", "no findings", "true", "0"), listOf(none.title, none.fact, none.check.toString(), none.findings.toString()))
    assertEquals("1 finding", check("Codex", 1).fact)
    assertEquals("2 findings", check("Codex", 2).fact)
    assertEquals("", check("Codex", null).fact)
    assertEquals("Check", check("", 0).title)
  }

  @Test
  fun `P1 - a test result has its time as the fact, notes their counts, a page its host as the tail`() {
    val rows = one(ArtifactFacts("t", "T", notes = NotesFacts(1, 30, 2), tests = listOf(TestFacts(1, 0, "cmd", 1, 72)), pages = listOf(PageFacts("https://claude.ai/artifact/r1", "R", 1))))
    val result = rows.first { it.kind == ArtifactKind.RESULT }
    assertEquals("turn 1" to "1m 12s", result.tail to result.fact, "the time is said once")
    val notes = rows.first { it.kind == ArtifactKind.NOTES }
    assertEquals(Triple("Notes of this thread", "", "1 decision · 30 open"), Triple(notes.title, notes.detail, notes.fact))
    assertEquals("claude.ai", rows.first { it.kind == ArtifactKind.PAGE }.detail)
  }

  @Test
  fun `P1 - a kind with no row has no chip, All always has one`() {
    val rows = one(ArtifactFacts("t", "T", documents = listOf(FileFacts("a.md", "A", 1)), tests = listOf(TestFacts(1, 0, "c", 1, null))))
    assertEquals(listOf("All", "Documents", "Results"), artifactChips(rows).map { it.label })
    assertEquals(listOf("All"), artifactChips(emptyList()).map { it.label })
  }

  @Test
  fun `P1 - a path of long folders still gives its file name and its parent folder`() {
    val deep = "d".repeat(150) + "/" + "e".repeat(150) + "/" + "f".repeat(100) + "/2026-12-10-message-pictures/"
    val picture = one(ArtifactFacts("t", "T", pictures = listOf(FileFacts(deep + "Pictures.png", "", 1)))).single()
    assertEquals("Pictures.png" to "2026-12-10-message-pictures", picture.title to picture.detail)
    assertEquals(deep + "Pictures.png", picture.path)
    assertEquals("t:picture:" + deep + "Pictures.png", picture.id)
    val document = one(ArtifactFacts("t", "T", documents = listOf(FileFacts(deep + "notes.md", "", 1)))).single()
    assertEquals("notes.md" to "2026-12-10-message-pictures", document.title to document.detail)
    assertEquals(deep + "notes.md", document.path)
  }

  @Test
  fun `final review 3 - a path with no file name still names the row, and actions keep the path as given`() {
    assertEquals("Pictures.png", shownFileName("docs/Pictures.png/"))
    assertEquals("/", shownFileName("/"))
    assertEquals("Untitled", shownFileName(""))
    assertEquals("Untitled", shownFileName("  "))
    val slash = one(ArtifactFacts("t", "T", pictures = listOf(FileFacts("docs/Pictures.png/", "", 1)))).single()
    assertEquals(Triple("Pictures.png", "docs", "docs/Pictures.png/"), Triple(slash.title, slash.detail, slash.path))
    val empty = one(ArtifactFacts("t", "T", documents = listOf(FileFacts("", "", 1)))).single()
    assertEquals(Triple("Untitled", "", ""), Triple(empty.title, empty.detail, empty.path))
    assertEquals("/", one(ArtifactFacts("t", "T", documents = listOf(FileFacts("/", "", 1)))).single().title)
  }

  @Test
  fun `final review 1 - a removed file says removed as its fact, and its detail is its folder alone`() {
    val picture = one(ArtifactFacts("t", "T", pictures = listOf(FileFacts("screens/gone.png", "", 3, removed = true)))).single()
    assertEquals(listOf("gone.png", "screens", "removed", "turn 3"), listOf(picture.title, picture.detail, picture.fact, picture.tail))
    val plain = one(ArtifactFacts("t", "T", documents = listOf(FileFacts("docs/old.md", "", 2, removed = true)))).single()
    assertEquals(listOf("old.md", "docs", "removed"), listOf(plain.title, plain.detail, plain.fact))
    val titled = one(ArtifactFacts("t", "T", documents = listOf(FileFacts("docs/a.md", "A plan", 2, removed = true)))).single()
    assertEquals(listOf("A plan", "", "removed"), listOf(titled.title, titled.detail, titled.fact))
    // What goes to another thread is where the file was, as before.
    assertEquals(j3.sessions.documentPiece("A plan", "docs/a.md"), artifactPiece(titled))
    assertEquals("", one(ArtifactFacts("t", "T", documents = listOf(FileFacts("docs/a.md", "A plan", 2)))).single().fact)
    // Where a row says its turn as the fact (a pinned row, Details › Artifacts), a removed one says `removed`.
    assertEquals("removed", titled.turnFact())
    assertEquals("turn 2 · approved", one(ArtifactFacts("t", "T", plans = listOf(FileFacts("p.md", "P", 2, approved = true)))).single().turnFact())
  }

  @Test
  fun `final review 7 - a removed row and a check with no findings are quiet, the others are not`() {
    val rows = one(ArtifactFacts("t", "T", documents = listOf(FileFacts("a.md", "A", 1, removed = true), FileFacts("b.md", "B", 1)),
                                 checks = listOf(CheckFacts("Codex", 0, 1), CheckFacts("Codex", 2, 1), CheckFacts("Codex", null, 1))))
    assertEquals(listOf(true, false, true, false, false), rows.map { it.quiet() })
  }

  @Test
  fun omitZeroDecisionsForNotesWithOpenItems() {
    val facts = ArtifactFacts("t", "Title", notes = NotesFacts(decisions = 0, open = 2, turn = 1))
    assertEquals("2 open", artifactsOf(listOf(facts)).single().fact)
  }
}
