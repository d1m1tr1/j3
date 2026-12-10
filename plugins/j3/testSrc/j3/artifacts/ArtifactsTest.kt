package j3.artifacts

import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Phase 11 §7b (board `ArtifactsMore`): pages and pictures in the Artifacts window, pins, Details and the hosts. */
class ArtifactsTest {
  private val hosts = listOf("claude.ai")

  @Test
  fun `a page is an https link to a host the user allows, at artifact slash id, without its query and fragment`() {
    assertEquals(listOf("https://claude.ai/artifact/abc"), artifactLinks("see https://claude.ai/artifact/abc?x=1#y", hosts))
    for (other in listOf("https://claude.ai.evil.example/artifact/a", "https://u@claude.ai/artifact/a", "http://claude.ai/artifact/a", "https://claude.ai/other/a", "https://claude.ai:8443/artifact/a")) {
      assertEquals(emptyList<String>(), artifactLinks("look $other here", hosts), other)
    }
    assertEquals(listOf("https://claude.ai/artifact/abc"), artifactLinks("https://claude.ai/artifact/abc and again https://CLAUDE.ai/artifact/abc.", hosts))
    val many = (1..300).joinToString(" ") { "https://claude.ai/artifact/a$it" }
    assertEquals(50, artifactLinks(many, hosts).size)
    assertEquals(250, moreLinks(many, hosts))
    assertEquals(0, moreLinks("https://claude.ai/artifact/abc", hosts))
    assertEquals(emptyList<String>(), artifactLinks("https://claude.ai/artifact/abc", emptyList()))
  }

  @Test
  fun `a page link in turns 1 and 4 is one item of turn 4, called by the words of its link, and a picture outside the folder is not listed`() {
    val items = listOf(
      TranscriptItem.UserMessage("u1", "go"),
      TranscriptItem.AgentMessage("a1", "Made [Release checklist](https://claude.ai/artifact/r1). See screens/paste-before.png and /etc/x.png and ../up.png"),
      TranscriptItem.UserMessage("u2", "more"), TranscriptItem.UserMessage("u3", "more"), TranscriptItem.UserMessage("u4", "more"),
      TranscriptItem.AgentMessage("a4", "Again https://claude.ai/artifact/r1 and /w/proj/screens/paste-after.png"),
    )
    val found = artifactPages(items, hosts)
    assertEquals(listOf(PageFacts("https://claude.ai/artifact/r1", "Release checklist", 4)), found.pages)
    assertEquals(0, found.more)
    assertEquals(listOf("screens/paste-before.png" to 1, "screens/paste-after.png" to 4), picturesOf(items, "/w/proj").map { it.path to it.turn })
  }

  @Test
  fun `pinned rows come first in the order they were pinned, then the newest, a tab and the filter's words narrow them`() {
    val rows = artifactsOf(listOf(ArtifactFacts("t1", "Fix paste into composer",
      pages = listOf(PageFacts("https://claude.ai/artifact/r1", "Release checklist", 4), PageFacts("https://claude.ai/artifact/d1", "Paste flow diagram", 6)),
      pictures = listOf(FileFacts("screens/paste-before.png", "", 5), FileFacts("screens/paste-after.png", "", 6)),
      documents = listOf(FileFacts("docs/paste-flow.md", "Paste flow", 3)),
    )))
    val pins = listOf("t1:doc:docs/paste-flow.md", "t1:page:https://claude.ai/artifact/r1")
    assertEquals(
      listOf("Paste flow", "Release checklist", "Paste flow diagram", "paste-after.png", "paste-before.png"),
      artifactRows(rows, null, "", pins).map { it.title },
    )
    assertEquals(listOf("Release checklist", "Paste flow diagram"), artifactRows(rows, ArtifactKind.PAGE, "", pins).map { it.title })
    assertEquals(listOf("Paste flow diagram", "paste-after.png", "paste-before.png", "Paste flow"), artifactRows(rows, null, "PASTE", emptyList()).map { it.title })
    assertEquals(listOf("Paste flow diagram"), artifactRows(rows, null, "diagram", emptyList()).map { it.title })
    // A pin of a row that is not there any more pins nothing.
    assertEquals(5, artifactRows(rows, null, "", listOf("gone:page:x")).size)
  }

  @Test
  fun `P1 - the filter finds a row by its name and by its path`() {
    val rows = artifactsOf(listOf(ArtifactFacts("t1", "T", documents = listOf(FileFacts("docs/superpowers/specs/design.md", "Message design", 1)))))
    assertEquals(listOf("Message design"), artifactRows(rows, null, "superpowers", emptyList()).map { it.title })
    assertEquals(listOf("Message design"), artifactRows(rows, null, "MESSAGE", emptyList()).map { it.title })
    assertEquals(emptyList<String>(), artifactRows(rows, null, "nothing", emptyList()).map { it.title })
  }

  @Test
  fun `final review 8 - the filter finds the words of the detail and of the fact too`() {
    val rows = artifactsOf(listOf(ArtifactFacts("t1", "T", checks = listOf(CheckFacts("Codex", 2, 2), CheckFacts("Claude", 0, 1)),
                                                tests = listOf(TestFacts(1, 0, "./gradlew test", 1, null)),
                                                pictures = listOf(FileFacts("shots/gone.png", "", 1, removed = true), FileFacts("shots/here.png", "", 1)))))
    assertEquals(listOf("Codex check"), artifactRows(rows, null, "2 findings", emptyList()).map { it.title })
    assertEquals(listOf("gone.png"), artifactRows(rows, null, "REMOVED", emptyList()).map { it.title })
    assertEquals(listOf("1 passing · 0 failing"), artifactRows(rows, null, "gradlew", emptyList()).map { it.title })
    assertEquals(listOf("gone.png", "here.png"), artifactRows(rows, null, "shots", emptyList()).map { it.title })
  }

  @Test
  fun `a page row says its host, a picture row its path, the tabs are all there, each row has the board's menu`() {
    val rows = artifactsOf(listOf(ArtifactFacts("t1", "Fix paste", pages = listOf(PageFacts("https://claude.ai/artifact/r1", "Release checklist", 4), PageFacts("https://claude.ai/artifact/x", null, 2)),
      pictures = listOf(FileFacts("screens/a.png", "", 5), FileFacts("screens/gone.png", "", 1, removed = true)))))
    val page = rows.first { it.kind == ArtifactKind.PAGE }
    assertEquals(Triple("Release checklist", "claude.ai", "turn 4"), Triple(page.title, page.detail, page.tail))
    assertEquals("https://claude.ai/artifact/r1", page.link)
    assertEquals("claude.ai/artifact/x", rows.first { it.link == "https://claude.ai/artifact/x" }.title, "a link with no words goes by its address")
    val picture = rows.first { it.kind == ArtifactKind.PICTURE && !it.dim }
    assertEquals(Triple("a.png", "screens", "screens/a.png"), Triple(picture.title, picture.detail, picture.path))
    assertEquals(Triple("gone.png", "screens", "removed"), rows.first { it.dim }.let { Triple(it.title, it.detail, it.fact) })
    assertEquals(listOf("All", "Pages", "Pictures"), artifactChips(rows).map { it.label })
    assertEquals(listOf("Open", "Open the thread", "Pin", "Copy link"), artifactActions(page, pinned = false))
    assertEquals(listOf("Open", "Open the thread", "Unpin", "Copy link"), artifactActions(page, pinned = true))
    assertEquals(listOf("Open the thread", "Pin", "Copy Path"), artifactActions(rows.first { it.dim }, pinned = false), "what is gone is not opened")
  }

  @Test
  fun `Details lists the three newest of a thread, and the more line names the thread and how many links were left out`() {
    val rows = artifactsOf(listOf(ArtifactFacts("t1", "Fix paste", pages = listOf(PageFacts("https://claude.ai/artifact/a", "A", 1), PageFacts("https://claude.ai/artifact/b", "B", 6)),
      pictures = listOf(FileFacts("p.png", "", 6)), documents = listOf(FileFacts("d.md", "D", 4)), moreLinks = 250)))
    assertEquals(listOf("B", "p.png", "D"), newestArtifacts(rows, 3).map { it.title })
    assertEquals("and 250 more links in «Fix paste»", moreLine(ArtifactFacts("t1", "Fix paste", moreLinks = 250)))
    assertEquals(null, moreLine(ArtifactFacts("t1", "Fix paste")))
    assertEquals("and 1 more link in «Fix paste»", moreLine(ArtifactFacts("t1", "Fix paste", moreLinks = 1)))
  }

  @Test
  fun `a host the user adds is a plain host name, kept once, in small letters`() {
    assertEquals(listOf("claude.ai", "example.com"), withHost(listOf("claude.ai"), " Example.COM "))
    assertEquals(listOf("claude.ai"), withHost(listOf("claude.ai"), "claude.ai"))
    for (bad in listOf("", "https://x.com", "x.com/path", "user@x.com", "x..com", ".x.com", "x com", "x.com:443")) assertEquals(listOf("claude.ai"), withHost(listOf("claude.ai"), bad), bad)
    assertEquals(listOf("claude.ai"), DEFAULT_PAGE_HOSTS)
  }

  @Test
  fun `a pin goes last and is kept once, and unpinning takes it out`() {
    assertEquals(listOf("a", "b"), pinsAfter(listOf("a"), "b", pin = true))
    assertEquals(listOf("b", "a"), pinsAfter(listOf("a", "b"), "a", pin = true))
    assertEquals(listOf("b"), pinsAfter(listOf("a", "b"), "a", pin = false))
  }

  @Test
  fun `Codex on 7b - pictures are read in time and within the limit, from whole path words only`() {
    val many = TranscriptItem.AgentMessage("m", (1..100_000).joinToString(" ") { "p$it.png" })
    val began = System.nanoTime()
    assertTrue(picturesOf(listOf(TranscriptItem.UserMessage("u", "go"), many), "/w").size <= PICTURES_MAX)
    val deep = TranscriptItem.AgentMessage("d", "a/".repeat(100_000) + "x.png")
    assertTrue(picturesOf(listOf(deep), "/w").size <= 1)
    assertTrue((System.nanoTime() - began) / 1_000_000 < 3_000)
    // A path with a backslash or a percent sign is no path here, not even its tail.
    assertEquals(emptyList<String>(), picturesOf(listOf(TranscriptItem.AgentMessage("w", "C:\\outside\\secret.png and %2e%2e/secret.png")), "/w").map { it.path })
    assertEquals(listOf("shots/a.png"), picturesOf(listOf(TranscriptItem.AgentMessage("k", "See (shots/a.png), done.")), "/w").map { it.path })
  }

  @Test
  fun `Codex on 7b - an id that ends in an underscore keeps it, and a host is a proper host name`() {
    assertEquals(listOf("https://claude.ai/artifact/report_"), artifactLinks("https://claude.ai/artifact/report_ and", hosts))
    for (bad in listOf("-bad.com", "bad-.com", "a".repeat(64) + ".com")) assertEquals(listOf("claude.ai"), withHost(listOf("claude.ai"), bad), bad)
    assertEquals(listOf("claude.ai", "my-host.example"), withHost(listOf("claude.ai"), "my-host.example"))
  }

  @Test
  fun `Codex on 7b - pins of a deleted thread go, and pins are kept to a bounded number`() {
    assertEquals(listOf("t2:page:x"), pinsWithout(listOf("t1:page:a", "t2:page:x", "t1:doc:b"), "t1"))
    val full = (1..PINS_MAX).map { "t:$it" }
    val after = pinsAfter(full, "t:new", pin = true)
    assertEquals(PINS_MAX, after.size)
    assertEquals("t:new", after.last())
    assertEquals("t:2", after.first(), "the oldest pin goes")
  }

  @Test
  fun `a document with no title goes by its path once, as the board draws it, a removed one says so in its fact, and a titled one keeps its title`() {
    val rows = artifactsOf(listOf(ArtifactFacts("t", "T", documents = listOf(FileFacts("docs/paste-flow.md", "", 3), FileFacts("docs/old-notes.md", "docs/old-notes.md", 2, removed = true), FileFacts("docs/a.md", "A heading", 1)))))
    assertEquals(listOf("paste-flow.md|docs|", "old-notes.md|docs|removed", "A heading||"), rows.map { "${it.title}|${it.detail}|${it.fact}" })
  }

  @Test
  fun `Codex r2 on 7b - an edit's own path is taken as it is, a picture seen again past the limit keeps its latest turn, and a host ends in letters`() {
    fun edit(path: String) = TranscriptItem.ToolCall("e-$path", "Write", "edit", j3.agents.ToolStatus.DONE, diff = j3.agents.FileDiff(path, null, "x"), paths = listOf(path))
    assertEquals(listOf("shots/home screen.png", "shots/cafe\u0301.png"), picturesOf(listOf(edit("shots/home screen.png"), edit("/w/shots/cafe\u0301.png")), "/w").map { it.path })
    val first = TranscriptItem.AgentMessage("a", (1..PICTURES_MAX).joinToString(" ") { "p$it.png" })
    val second = TranscriptItem.AgentMessage("b", "p_new.png p1.png")
    val read = picturesOf(listOf(TranscriptItem.UserMessage("u1", "go"), first, TranscriptItem.UserMessage("u2", "more"), second), "/w")
    assertEquals(PICTURES_MAX, read.size)
    assertEquals(2, read.first { it.path == "p1.png" }.turn)
    assertEquals(false, pageHost("example.123"))
    assertEquals(true, pageHost("xn--bcher-kva.example"))
  }

  @Test
  fun `the pins of a deleted thread are dropped by the one step every delete takes, and nothing is written when it had none`() {
    var pins = listOf("t1:page:a", "t10:page:b", "t1:doc:c")
    var writes = 0
    fun change(edit: (List<String>) -> List<String>) { writes++; pins = edit(pins) }
    dropPinsOf("t1", { pins }, ::change)
    assertEquals(listOf("t10:page:b"), pins)
    dropPinsOf("t1", { pins }, ::change)
    assertEquals(1, writes)
  }

  @Test
  fun `Codex on 697facac90 - a hundred thousand different links are read within bounds and counted`() {
    val text = (1..100_000).joinToString(" ") { "https://claude.ai/artifact/x$it" }
    val began = System.nanoTime()
    assertEquals(50, artifactLinks(text, hosts).size)
    // Past the links told apart the count is a floor (follow-up 3): said as "more than".
    assertEquals(10_000, moreLinks(text, hosts))
    val found = artifactPages(listOf(TranscriptItem.UserMessage("u", "go"), TranscriptItem.AgentMessage("m", text)), hosts)
    assertEquals(Triple(50, 10_000, true), Triple(found.pages.size, found.more, found.moreAtLeast))
    assertTrue((System.nanoTime() - began) / 1_000_000 < 5_000)
  }

  @Test
  fun `follow-up 3 - past the links told apart the count says more than, and a host URI parsing would drop is refused`() {
    val many = (1..10_100).joinToString(" ") { "https://claude.ai/artifact/y$it" } + " https://claude.ai/artifact/y10100".repeat(100)
    val found = artifactPages(listOf(TranscriptItem.UserMessage("u", "go"), TranscriptItem.AgentMessage("m", many)), hosts)
    assertEquals(true, found.moreAtLeast)
    assertEquals("and more than 10,000 more links in «T»", moreLine(ArtifactFacts("t", "T", moreLinks = found.more, moreAtLeast = found.moreAtLeast)))
    val few = artifactPages(listOf(TranscriptItem.AgentMessage("m", (1..60).joinToString(" ") { "https://claude.ai/artifact/z$it" })), hosts)
    assertEquals(10 to false, few.more to few.moreAtLeast)
    assertEquals(false, pageHost("example.1a"))
    assertEquals(true, pageHost("example.a1"))
  }

  @Test
  fun `a host is removed at once, in any case, and the last one may go too`() {
    assertEquals(listOf("design.example.com"), withoutHost(listOf("claude.ai", "design.example.com"), "Claude.AI"))
    assertEquals(emptyList<String>(), withoutHost(listOf("claude.ai"), "claude.ai"))
    // With no host, no page is listed.
    assertEquals(emptyList<String>(), artifactLinks("https://claude.ai/artifact/abc", withoutHost(listOf("claude.ai"), "claude.ai")))
    assertEquals("Remove claude.ai", removeHostTip("claude.ai"))
    assertEquals("Only https links of these hosts, whose path is /artifact/…, are listed as pages. j3 never opens or fetches them by itself. × removes a host at once; pages already listed from it leave the list.", j3.settings.ARTIFACTS_PAGE_NOTE)
  }
}
