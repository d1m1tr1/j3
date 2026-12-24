package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class StatusBarTextTest {
  @Test
  fun `a thread before its first turn is said by its project and its title`() {
    assertEquals(listOf("j3", "New thread"), breadcrumb(Front.Thread("j3", "New thread", turns = 0, planning = false)))
  }

  @Test
  fun `a thread in its second turn says so`() {
    val parts = breadcrumb(Front.Thread("j3", "Fix paste into composer", turns = 2, planning = false))
    assertEquals(listOf("j3", "Fix paste into composer", "turn 2"), parts)
    assertEquals("j3 › Fix paste into composer › turn 2", breadcrumbText(parts))
  }

  @Test
  fun `a thread in plan mode says planning in place of the turn`() {
    assertEquals(listOf("j3", "Expiring share links", "planning"), breadcrumb(Front.Thread("j3", "Expiring share links", turns = 3, planning = true)))
    assertEquals(listOf("j3", "Expiring share links", "planning"), breadcrumb(Front.Thread("j3", "Expiring share links", turns = 0, planning = true)))
  }

  @Test
  fun `a file three folders deep is said from the project down`() {
    val file = Front.File("j3", "/Users/me/j3", "/Users/me/j3/src/j3/ui/chat/Composer.kt")
    assertEquals("j3 › src › j3 › ui › chat › Composer.kt", breadcrumbText(breadcrumb(file, home = "/Users/me")))
    // The folder as it is written, with or without a slash at its end.
    assertEquals(listOf("j3", "README.md"), breadcrumb(Front.File("j3", "/Users/me/j3/", "/Users/me/j3/README.md"), home = "/Users/me"))
  }

  @Test
  fun `a file of another place is said by its own path`() {
    // A folder whose name only starts like the thread's is another folder.
    assertEquals(listOf("~", "j3-old", "a.kt"), breadcrumb(Front.File("j3", "/Users/me/j3", "/Users/me/j3-old/a.kt"), home = "/Users/me"))
    assertEquals(listOf("etc", "hosts"), breadcrumb(Front.File(null, null, "/etc/hosts"), home = "/Users/me"))
  }

  @Test
  fun `nothing in front gives nothing`() {
    assertEquals(emptyList<String>(), breadcrumb(null))
    assertEquals("", breadcrumbText(emptyList()))
  }

  @Test
  fun `the counts are said for one and for many, and not for none`() {
    assertEquals(listOf("", "1 needs you", "3 need you"), listOf(0, 1, 3).map(::needsYouText))
    assertEquals(listOf("", "1 working", "2 working"), listOf(0, 1, 2).map(::workingText))
    assertEquals("", needsYouText(-1))
  }

  @Test
  fun `the context is said only when the agent reported it`() {
    assertEquals("Context 16%", contextText(16))
    assertEquals("Context 0%", contextText(0))
    assertEquals("", contextText(null))
  }

  @Test
  fun `the bar keeps j3's widgets and the four of a file tab, and no other of the platform`() {
    for (id in listOf("j3.Status", "j3.Usage", "Position", "LineSeparator", "Encoding", "ReadOnlyAttribute", "FatalError")) assertEquals(true, keptWidget(id), id)
    for (id in listOf("git", "CodeStyleStatusBarWidget", "InsertOverwrite", "Memory", "PowerSaveMode", "Notifications")) assertEquals(false, keptWidget(id), id)
  }

  @Test
  fun `the context is of the thread whose conversation is in front, and of no other`() {
    val state = j3.ui.panel.ThreadPanelState(
      threadId = "A", title = "t", folderLabel = "Project folder", folder = "/x", branch = null, scripts = emptyList(), problem = null, worktreeNote = null,
      context = j3.ui.chat.ContextMeter(80, j3.ui.chat.MeterLevel.HIGH, "160k of 200k tokens"),
    )
    assertEquals(80, contextShown("A", state))
    // Another thread came to the front and the windows have not caught up: nothing of the thread before.
    assertEquals(null, contextShown("B", state))
    // A file or nothing in front: the bar says no context, as the boards draw it.
    assertEquals(null, contextShown(null, state))
    assertEquals(null, contextShown("A", null))
    assertEquals(null, contextShown("A", state.copy(context = null)))
  }

  @Test
  fun `on a file tab the bar says what kind of file it is, and on a thread tab nothing`() {
    assertEquals("Markdown", fileTypeText(Front.File("j3", "/x/j3", "/x/j3/notes.md", type = "Markdown")))
    assertEquals("", fileTypeText(Front.File("j3", "/x/j3", "/x/j3/notes", type = null)))
    assertEquals("", fileTypeText(Front.Thread("j3", "Fix paste", 2, false)))
    assertEquals("", fileTypeText(null))
  }

  @Test
  fun `the kind of a file is said by the name of its type, and a type that is not known is not said`() {
    assertEquals("Markdown", typeWord("Markdown", known = true))
    assertEquals(null, typeWord("Unknown", known = false))
    assertEquals(null, typeWord("  ", known = true))
  }

  @Test
  fun `a diff the Git log opened is said by the words of its tab, not by the platform's name for it`() {
    assertEquals("Commit 1a2b3c4 · Parser.go", pageName("Repository Diff", "Commit 1a2b3c4 · Parser.go"))
    // A page j3 has no words for keeps its name.
    assertEquals("Repository Diff", pageName("Repository Diff", null))
    assertEquals("Diff", pageName("Diff", " "))
    // One part of the path, whatever the words hold.
    assertEquals(listOf("j3", "Commit 1a2b3c4 · a∕b.go"),
                 breadcrumb(Front.File("j3", "/work/j3", "/work/j3/" + pageName("Repository Diff", "Commit 1a2b3c4 · a/b.go")), home = "/Users/me"))
  }

  @Test
  fun `a page of the browser is said by its title, under the project of its own thread alone, and never by its number`() {
    val tab = j3.ui.web.BrowserTabFile("t", false, "https://tern.example/coats?token=SECRET")
    val own = pageFront(tab, "t", "shop", "/work/shop/")
    assertEquals(listOf("shop", "tern.example"), breadcrumb(own, home = "/Users/me"))
    tab.caption = "Coats / made to last"
    assertEquals(listOf("shop", "Coats ∕ made to last"), breadcrumb(pageFront(tab, "t", "shop", "/work/shop/"), home = "/Users/me"))
    assertEquals(listOf("Coats ∕ made to last"), breadcrumb(pageFront(tab, "u", "other", "/work/other"), home = "/Users/me"))
    assertEquals(listOf("Coats ∕ made to last"), breadcrumb(pageFront(tab, null, null, null), home = "/Users/me"))
    assertEquals("Coats / made to last", tab.captions.value)
  }

  // --- N0.7 -------------------------------------------------------------------------------------------------------

  @Test
  fun `a file with no thread says its project, also when the windows are about no thread`() {
    val owner = j3.ui.files.Owner(null, "/work/shop/", "/work/shop")
    val path = "/work/shop/store/store.go"
    // Nothing in front but the file of a project that has no thread: the project, not the path from the home.
    assertEquals(Front.File("shop", "/work/shop", path, "Go"), fileFront(path, "Go", null, null, null, aboutThread = false, owner = owner))
    // The windows are about a thread, and the file was opened for the project alone, or for another thread: the file's own.
    assertEquals(Front.File("shop", "/work/shop", path), fileFront(path, null, "t1", "other", "/work/other", aboutThread = true, owner = owner))
    assertEquals(Front.File("shop", "/wt/a", path), fileFront(path, null, "t1", "other", "/work/other", aboutThread = true, owner = j3.ui.files.Owner("t2", "/work/shop", "/wt/a")))
    // The file of the thread the windows are about: that thread's.
    assertEquals(Front.File("shop", "/wt/b", path), fileFront(path, null, "t1", "shop", "/wt/b", aboutThread = true, owner = j3.ui.files.Owner("t1", "/work/shop", "/wt/a")))
    // Nobody's file: what the windows are about, or nothing.
    assertEquals(Front.File("shop", "/wt/b", path), fileFront(path, null, "t1", "shop", "/wt/b", aboutThread = true, owner = null))
    assertEquals(Front.File(null, null, path), fileFront(path, null, null, null, null, aboutThread = false, owner = null))
  }
}
