package j3.threads

import j3.agents.FileDiff
import j3.agents.PermissionChoice
import j3.agents.ToolStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class DocumentsTest {
  private fun edit(key: String, path: String, after: String? = null, status: ToolStatus = ToolStatus.DONE, kind: String = "edit") =
    TranscriptItem.ToolCall(key, "Write $path", kind, status, diff = after?.let { FileDiff(path, null, it) }, paths = listOf(path))

  @Test
  fun `the Markdown files a turn wrote, each once, with its heading as the title`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "design it"),
      edit("t1-a", "/w/docs/specs/paste.md", "intro\n\n# Paste images: design\n\ntext"),
      edit("t1-b", "/w/src/Paste.kt", "class Paste"),
      TranscriptItem.UserMessage("t2-u", "plan it"),
      edit("t2-a", "/w/docs/plans/paste.md", "## Paste images from the clipboard: **plan**\n"),
      edit("t2-b", "/w/docs/plans/paste.md", "# Second title\n"),
      edit("t2-c", "/w/NOTES.MD"),
      TranscriptItem.UserMessage("t2-s", "also this", steer = true),
      edit("t2-d", "/w/docs/more.markdown", "no heading here"),
    )
    assertEquals(listOf(
      TurnDocument("/w/docs/specs/paste.md", "Paste images: design", 1),
      // The last write of a file in a turn names it.
      TurnDocument("/w/docs/plans/paste.md", "Second title", 2),
      TurnDocument("/w/NOTES.MD", "NOTES.MD", 2),
      // A steered message starts no turn.
      TurnDocument("/w/docs/more.markdown", "more.markdown", 2),
    ), documentsOf(items))
  }

  @Test
  fun `HTML writes use the file name even with heading text and count only inside the thread folder`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "design it"),
      edit("t1-a", "docs/demo.dc.HtMl", "<!--\n# Ignore this\n-->"),
      edit("t1-b", "docs/demo.dc.HtMl"),
      edit("t1-c", "/w/index.HTM"),
      edit("t1-d", "../other/index.html"),
      edit("t1-e", "failed.html", status = ToolStatus.FAILED),
    )
    assertEquals(listOf(
      TurnDocument("docs/demo.dc.HtMl", "demo.dc.HtMl", 1),
      TurnDocument("/w/index.HTM", "index.HTM", 1),
    ), documentsOf(items, "/w"))
  }

  @Test
  fun `only HTML extensions on bounded paths count and Markdown stays separate`() {
    for (path in listOf("a.htm", "a.html", "page.HTML", "x".repeat(4091) + ".html")) {
      assertTrue(isHtmlPath(path))
      assertEquals(false, isMarkdownPath(path))
    }
    for (path in listOf("a.xhtml", "a.html.bak", "a.md", "a.markdown", "x".repeat(4092) + ".html")) {
      assertEquals(false, isHtmlPath(path))
    }
  }

  @Test
  fun `a file outside the thread's folder is no document of the thread`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "go"),
      edit("t1-a", "/w/docs/a.md", "# A"),
      edit("t1-n", "/home/.j3/threads/t/notes.md", "## Done"),
      edit("t1-r", "docs/b.md", "# B"),
      edit("t1-o", "../other/c.md", "# C"),
    )
    assertEquals(listOf(TurnDocument("/w/docs/a.md", "A", 1), TurnDocument("docs/b.md", "B", 1)), documentsOf(items, "/w"))
    // With no folder known every Markdown file counts.
    assertEquals(4, documentsOf(items).size)
  }

  @Test
  fun `a folder reached through a link holds the files that the agent names by their real path`() {
    val real = java.nio.file.Files.createTempDirectory("j3-inside").toRealPath()
    try {
      val folder = java.nio.file.Files.createDirectories(real.resolve("w"))
      val link = java.nio.file.Files.createSymbolicLink(real.resolve("link"), folder)
      assertEquals(true, insideFolder(folder.resolve("docs/a.md").toString(), link.toString()))
      assertEquals(true, insideFolder(link.resolve("docs/a.md").toString(), folder.toString()))
      assertEquals(true, insideFolder("docs/a.md", link.toString()))
      assertEquals(false, insideFolder(real.resolve("other/a.md").toString(), link.toString()))
      assertEquals(false, insideFolder(real.resolve("w-other/a.md").toString(), link.toString()))
      // The filter of Changes names such a file from the top of the folder too.
      val named = listOf(TurnDocument(folder.resolve("docs/a.md").toString(), "A", 1), TurnDocument(real.resolve("other/b.md").toString(), "B", 1))
      assertEquals(setOf("docs/a.md"), documentPaths(named, link.toString()))
    }
    finally {
      real.toFile().deleteRecursively()
    }
  }

  @Test
  fun `a write that did not happen wrote no document`() {
    val refused = listOf(PermissionChoice("allow", "Allow", true), PermissionChoice("reject", "Reject", false))
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "go"),
      edit("t1-a", "/w/a.md", "# A", status = ToolStatus.FAILED),
      edit("t1-b", "/w/b.md", "# B", status = ToolStatus.RUNNING),
      edit("t1-c", "/w/c.md", "# C"),
      TranscriptItem.Permission("t1-p", "t1-c", "Edit?", refused, chosenId = "reject", resolved = true),
      // Reading a document does not write it.
      edit("t1-d", "/w/d.md", kind = "read"),
      edit("t1-e", "/w/e.md").copy(interrupted = true, status = ToolStatus.FAILED),
    )
    assertEquals(emptyList<TurnDocument>(), documentsOf(items))
  }

  @Test
  fun `a title is one plain line, and a long file is not read through`() {
    assertEquals("Paste images", documentTitle("# Paste **images**\n", "/w/a.md"))
    assertEquals("a.md", documentTitle("```\n# not a heading\n```\n", "/w/a.md"))
    assertEquals("a.md", documentTitle("x".repeat(100_000) + "\n# Far away\n", "/w/a.md"))
    assertEquals("a.md", documentTitle(null, "/w/a.md"))
    assertTrue(documentTitle("# " + "t".repeat(500), "/w/a.md").length <= 80)
    // Characters that turn the writing round are not shown.
    assertEquals("Plan", documentTitle("# Plan‮\n", "/w/a.md"))
  }

  @Test
  fun `the card of a turn lists up to three documents, and counts more in one line that names two folders`() {
    fun docs(n: Int) = (1..n).map { TurnDocument("/w/docs/$it.md", "Doc $it", 1) }
    assertNull(documentCard(emptyList()))
    assertEquals(DocumentCard(docs(1), null), documentCard(docs(1)))
    assertEquals(DocumentCard(docs(3), null), documentCard(docs(3)))
    // A formatter over a folder: one line. The documents stay known, for Changes.
    assertEquals(DocumentCard(emptyList(), "4 documents changed", docs(4)), documentCard(docs(4)))
    assertEquals(DocumentCard(emptyList(), "12 documents changed", docs(12)), documentCard(docs(12)))
    assertEquals(docs(2), documentCard(docs(2))!!.all)
  }

  @Test
  fun `the folders of a card are those with the most documents, two at most, from the top of the thread's folder`() {
    val docs = listOf("/w/docs/specs/a.md", "/w/docs/plans/b.md", "/w/docs/specs/c.md", "/w/README.md", "notes/d.md", "/w/docs/plans/e.md", "/w/docs/specs/f.md").map { TurnDocument(it, "T", 4) }
    assertEquals("docs/specs, docs/plans", cardFolders(docs, "/w"))
    assertEquals("docs/specs, docs/plans", cardFolders(docs, "/w/"))
    // Without the folder of the thread a path is said as the agent gave it.
    assertEquals("/w/docs/specs, /w/docs/plans", cardFolders(docs, null))
    // Files at the top are in no folder to name.
    assertEquals("", cardFolders(listOf(TurnDocument("/w/a.md", "A", 1), TurnDocument("b.md", "B", 1)), "/w"))
    // A name of the agent's is one plain line, cut.
    assertEquals(true, cardFolders(listOf(TurnDocument("/w/" + "d".repeat(300) + "/a.md", "A", 1)), "/w").length <= 61)
    assertEquals("a?b", cardFolders(listOf(TurnDocument("/w/a\nb/a.md", "A", 1)), "/w").replace(Regex("[^ab]"), "?"))
  }

  @Test
  fun `the documents of a turn as paths from the top of the thread's folder, for the filter of Changes`() {
    val docs = listOf("/w/docs/a.md", "docs/b.md", "./docs/c.md", "/w/docs/./d.md", "/w/docs/x/../e.md", "/elsewhere/f.md", "../g.md", "/w", "").map { TurnDocument(it, "T", 4) }
    assertEquals(setOf("docs/a.md", "docs/b.md", "docs/c.md", "docs/d.md", "docs/e.md"), documentPaths(docs, "/w"))
    assertEquals(setOf("docs/a.md"), documentPaths(listOf(TurnDocument("/w/docs/a.md", "T", 1)), "/w/"))
    // Spelled out of the folder and back into it: the same file.
    assertEquals(setOf("docs/a.md", "docs/b.md"), documentPaths(listOf(TurnDocument("/w/../w/docs/a.md", "T", 1), TurnDocument("../w/docs/b.md", "T", 1), TurnDocument("/w/../x/c.md", "T", 1)), "/w"))
  }

  @Test
  fun `the documents of a thread, newest first, each file once`() {
    val docs = listOf(TurnDocument("/w/a.md", "A", 1), TurnDocument("/w/b.md", "B", 1), TurnDocument("/w/a.md", "A again", 3))
    assertEquals(listOf(TurnDocument("/w/a.md", "A again", 3), TurnDocument("/w/b.md", "B", 1)), threadDocuments(docs))
    assertEquals(DOCUMENTS_LISTED, threadDocuments((1..200).map { TurnDocument("/w/$it.md", "$it", it) }).size)
  }

  @Test
  fun `a document that is gone or outside the folder is not opened`() {
    val root = Files.createTempDirectory("j3-docs")
    try {
      val folder = Files.createDirectories(root.resolve("work"))
      Files.createDirectories(folder.resolve("docs"))
      Files.writeString(folder.resolve("docs/plan.md"), "# Plan\n")
      Files.writeString(root.resolve("outside.md"), "# Out\n")
      Files.createSymbolicLink(folder.resolve("docs/link.md"), root.resolve("outside.md"))
      assertEquals(DocLook(DocState.THERE, "docs/plan.md"), lookAt(folder, folder.resolve("docs/plan.md").toString()))
      assertEquals(DocLook(DocState.THERE, "docs/plan.md"), lookAt(folder, "docs/plan.md"))
      assertEquals(DocState.REMOVED, lookAt(folder, "docs/gone.md").state)
      assertEquals(DocState.REMOVED, lookAt(folder, root.resolve("outside.md").toString()).state)
      assertEquals(DocState.REMOVED, lookAt(folder, "../outside.md").state)
      // A link that leads out of the folder is not followed.
      assertEquals(DocState.REMOVED, lookAt(folder, "docs/link.md").state)
      assertEquals(DocState.REMOVED, lookAt(folder, "docs").state)
      // A document in a folder that cannot be looked into: not known, and not called removed.
      val closed = Files.createDirectories(folder.resolve("closed"))
      Files.writeString(closed.resolve("a.md"), "# A\n")
      val rights = Files.getPosixFilePermissions(closed)
      Files.setPosixFilePermissions(closed, emptySet())
      try {
        assertEquals(DocState.UNKNOWN, lookAt(folder, "closed/a.md").state)
      }
      finally {
        Files.setPosixFilePermissions(closed, rights)
      }
      // A path whose look fails, here on a link that leads to itself: not known, and not called removed.
      Files.createSymbolicLink(folder.resolve("docs/loop.md"), folder.resolve("docs/loop.md"))
      assertEquals(DocState.UNKNOWN, lookAt(folder, "docs/loop.md").state)
      // A link that leads nowhere names no file: that is an absence.
      Files.createSymbolicLink(folder.resolve("docs/nowhere.md"), folder.resolve("docs/not-there.md"))
      assertEquals(DocState.REMOVED, lookAt(folder, "docs/nowhere.md").state)
      // A folder that cannot be asked: not known, and nothing is opened.
      assertEquals(DocState.UNKNOWN, lookAt(root.resolve("no-such-folder"), "docs/plan.md").state)
    }
    finally {
      root.toFile().deleteRecursively()
    }
  }
}
