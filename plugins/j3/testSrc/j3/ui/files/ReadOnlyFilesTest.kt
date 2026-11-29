package j3.ui.files

import j3.threads.J3Thread
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReadOnlyFilesTest {
  @Test
  fun `a file is read-only until it is unlocked, and only that file`() {
    assertTrue(readOnlyHere("/work/a/src/A.kt", emptySet()))
    assertFalse(readOnlyHere("/work/a/src/A.kt", setOf("/work/a/src/A.kt")))
    assertTrue(readOnlyHere("/work/a/src/B.kt", setOf("/work/a/src/A.kt")))
    // Another spelling of the name is another file as far as this rule goes: the path is the real one.
    assertTrue(readOnlyHere("/work/a/src/a.kt", setOf("/work/a/src/A.kt")))
  }

  @Test
  fun `a path that was unlocked is locked again when its last tab closes`() {
    val unlocked = Unlocked()
    assertTrue(readOnlyHere("/work/a/A.kt", unlocked.paths()))
    unlocked.unlock("/work/a/A.kt")
    unlocked.unlock("/work/a/B.kt")
    assertFalse(readOnlyHere("/work/a/A.kt", unlocked.paths()))
    unlocked.closed("/work/a/A.kt")
    assertTrue(readOnlyHere("/work/a/A.kt", unlocked.paths()))
    assertFalse(readOnlyHere("/work/a/B.kt", unlocked.paths()))
    // A file that was never unlocked closes with nothing to forget.
    unlocked.closed("/work/a/C.kt")
    assertEquals(setOf("/work/a/B.kt"), unlocked.paths())
  }

  @Test
  fun `the bar says read-only for a locked file on disk only`() {
    assertEquals("read-only", readOnlyText(localFile = true, path = "/work/a/A.kt", unlocked = emptySet()))
    assertEquals("", readOnlyText(localFile = true, path = "/work/a/A.kt", unlocked = setOf("/work/a/A.kt")))
    assertEquals("", readOnlyText(localFile = false, path = "/work/a/A.kt", unlocked = emptySet()))
    assertEquals("", readOnlyText(localFile = true, path = null, unlocked = emptySet()))
  }

  private fun thread(id: String, project: String, worktree: String? = null) = J3Thread(id, id, project, "replay", null, j3.threads.ThreadState.IDLE, null, 0, 0, worktreePath = worktree)

  @Test
  fun `the owner of a file is the one it was opened for, while that thread exists`() {
    val threads = listOf(thread("A", "/work/a"), thread("B", "/work/a"), thread("C", "/work/c", worktree = "/trees/c"))
    val opened = Owner("B", "/work/a", "/work/a")
    assertEquals(opened, ownerOf("/work/a/src/A.kt", opened, threads))
    // Its thread is gone: the one thread whose folder holds the file, and none when two do.
    assertNull(ownerOf("/work/a/src/A.kt", Owner("Z", "/work/a", "/work/a"), threads))
    assertEquals(Owner("C", "/work/c", "/trees/c"), ownerOf("/trees/c/x.kt", Owner("Z", "/work/c", "/trees/c"), threads))
    assertEquals(Owner("C", "/work/c", "/trees/c"), ownerOf("/trees/c/x.kt", null, threads))
    // A file of a project folder that no thread works in, and a file of nowhere.
    assertNull(ownerOf("/work/c/x.kt", null, threads))
    assertNull(ownerOf("/elsewhere/x.kt", null, threads))
    // A file opened for a project, with no thread: it stays the project's, and has no thread to add to.
    assertEquals(Owner(null, "/work/a", "/work/a"), ownerOf("/work/a/x.kt", Owner(null, "/work/a", "/work/a"), threads))
    // A folder whose name only starts like the thread's is not inside it.
    assertNull(ownerOf("/trees/cc/x.kt", null, threads))
  }

  @Test
  fun `a file is added to the message of its thread, and of no other`() {
    val owner = Owner("B", "/work/a", "/work/a")
    assertEquals(AddToMessage.Ok("B", "src/A.kt"), addFileToMessage("/work/a/src/A.kt", owner))
    assertEquals(AddToMessage.No("This file belongs to no thread: open it from the Files window of a thread."), addFileToMessage("/work/a/src/A.kt", null))
    assertEquals(AddToMessage.No("This file belongs to no thread: open it from the Files window of a thread."), addFileToMessage("/work/a/src/A.kt", Owner(null, "/work/a", "/work/a")))
    assertEquals(AddToMessage.No("This file is not inside the thread's folder."), addFileToMessage("/work/b/src/A.kt", owner))
  }
}
