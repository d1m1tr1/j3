package j3.ui.right

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class KeptFoldersTest {
  private fun list(folder: String) = FolderList(folder, listOf("a"), emptyList(), emptyMap(), emptyMap(), emptyList(), inRepository = true, cutAt = null)
  private fun root(thread: String, folder: String) = FilesRoot(thread, thread, "/w/shop", "shop", folder)
  private val at = TreePlace(emptySet(), null, null, 0)

  @Test
  fun `two threads in one folder are one place, and a worktree is another`() {
    assertEquals(root("a", "/w/shop").place, root("b", "/w/shop/").place)
    assertNotEquals(root("a", "/w/shop").place, root("a", "/trees/shop/fix").place)
    assertEquals("/", root("a", "/").place)
  }

  @Test
  fun `the lists of the last four folders are kept`() {
    val kept = KeptFolders()
    for (n in 1..5) kept.keep("/w/$n", list("/w/$n"), setOf("/w/$n"), readAt = n.toLong())
    assertNull(kept.list("/w/1"))
    assertNull(kept.readAt("/w/1"))
    for (n in 2..5) assertNotNull(kept.list("/w/$n"))
    // Kept again is the newest again.
    kept.keep("/w/2", list("/w/2"), setOf("/w/2"), readAt = 9)
    kept.keep("/w/6", list("/w/6"), setOf("/w/6"))
    assertNull(kept.list("/w/3"))
    assertEquals(9L, kept.readAt("/w/2"))
  }

  @Test
  fun `folders on screen never go`() {
    val kept = KeptFolders()
    val shown = (1..7).mapTo(HashSet()) { "/w/$it" }
    kept.keep("/w/old", list("/w/old"), emptySet())
    for (place in shown) kept.keep(place, list(place), shown)
    for (place in shown) assertNotNull(kept.list(place))
    assertNull(kept.list("/w/old"))
  }

  @Test
  fun `where the user was is kept for each entry of the switch, for the last four`() {
    val kept = KeptFolders()
    kept.keepWhere("/w/1", FilesShow.ALL, at.copy(hidden = 1))
    kept.keepWhere("/w/1", FilesShow.CHANGED, at.copy(hidden = 2))
    assertEquals(1 to 2, kept.where("/w/1", FilesShow.ALL)?.hidden to kept.where("/w/1", FilesShow.CHANGED)?.hidden)
    assertNull(kept.where("/w/1", FilesShow.THREAD))
    for (n in 2..5) kept.keepWhere("/w/$n", FilesShow.ALL, at)
    assertNull(kept.where("/w/1", FilesShow.ALL))
  }

  /** What [reveal] wants on a look, and the row is there: it is picked. */
  private fun Reveal.look(key: String, path: String?, folderChanged: Boolean = false): String? = wanted(key, path, folderChanged)?.also { done(it) }

  @Test
  fun aRequestWaitsForItsProjectAndSelectsOnlyThatTree() {
    val reveal = Reveal()
    val one = root("a", "/one")
    val two = root("b", "/two")
    val roots = listOf(one, two)
    assertEquals(one, reveal.target(listOf(one)))
    assertNull(reveal.target(roots))
    reveal.opened(two.key, "docs/board.html")
    assertNull(reveal.target(emptyList()))
    assertEquals(two, reveal.target(roots))
    assertEquals("docs/board.html", reveal.wanted(two.key, "docs/board.html", folderChanged = true))
    assertEquals(two, reveal.target(roots))
    reveal.done("docs/board.html")
    assertNull(reveal.target(roots))
    reveal.opened(one.key, "docs/board.html")
    reveal.ended()
    assertNull(reveal.target(roots))
  }

  @Test
  fun `a file is picked once when it is opened, however often the tree is looked at`() {
    val reveal = Reveal()
    assertNull(reveal.look("t", null, folderChanged = true))
    assertEquals("a/b.kt", reveal.look("t", "a/b.kt"))
    // The user closes the folder: it stays closed.
    repeat(10) { assertNull(reveal.look("t", "a/b.kt")) }
    assertEquals("c.kt", reveal.look("t", "c.kt"))
    // The same file is opened again, while it is the last one.
    reveal.opened("t", "c.kt")
    assertEquals("c.kt", reveal.look("t", "c.kt"))
    assertNull(reveal.look("t", "c.kt"))
  }

  @Test
  fun `the first look at a folder picks its last opened file`() {
    val reveal = Reveal()
    assertEquals("a.kt", reveal.look("t", "a.kt", folderChanged = true))
    assertNull(reveal.look("t", "a.kt"))
  }

  @Test
  fun `another thread in the same folder picks nothing, and its next opened file does`() {
    val reveal = Reveal()
    reveal.look("one", "a.kt", folderChanged = true)
    assertNull(reveal.look("two", "b.kt"))
    assertNull(reveal.look("two", "b.kt"))
    assertEquals("c.kt", reveal.look("two", "c.kt"))
    assertNull(reveal.look("one", "a.kt"))
  }

  @Test
  fun `a file with no row yet is picked when the row comes, unless another row was picked`() {
    val reveal = Reveal()
    reveal.look("t", null, folderChanged = true)
    reveal.opened("t", "new.kt")
    repeat(3) { assertEquals("new.kt", reveal.wanted("t", "new.kt", false)) }
    reveal.done("new.kt")
    assertNull(reveal.wanted("t", "new.kt", false))
    reveal.opened("t", "later.kt")
    assertEquals("later.kt", reveal.wanted("t", "later.kt", false))
    // The user picks a folder meanwhile: it stays picked.
    reveal.ended()
    repeat(3) { assertNull(reveal.wanted("t", "later.kt", false)) }
  }

  @Test
  fun `a folder that j3 made stays a row while it is on the disk and empty`() {
    val kept = KeptFolders()
    kept.made("/w/shop", "docs/new")
    kept.made("/w/shop", "notes")
    assertEquals(setOf("docs/new", "notes"), kept.madeShown("/w/shop", listOf("README.md")) { true })
    // A file comes into it: git lists it, and the folder is a row by its file.
    assertEquals(setOf("notes"), kept.madeShown("/w/shop", listOf("docs/new/a.md")) { true })
    assertEquals(setOf("notes"), kept.madeShown("/w/shop", emptyList()) { true })
    // It goes from the disk, or is not empty there.
    assertEquals(emptySet<String>(), kept.madeShown("/w/shop", emptyList()) { it != "notes" })
    assertEquals(emptySet<String>(), kept.madeShown("/w/shop", emptyList()) { true })
    // Another folder has none; j3 that starts again keeps nothing.
    kept.made("/w/shop", "again")
    assertEquals(emptySet<String>(), kept.madeShown("/w/other", emptyList()) { true })
    assertEquals(emptySet<String>(), KeptFolders().madeShown("/w/shop", emptyList()) { true })
  }

  @Test
  fun `a look at the made folders lets go only of those it found gone`() {
    val kept = KeptFolders()
    kept.made("/w/shop", "old")
    // The look began with "old" alone; "new" came while it ran.
    val looked = kept.madeIn("/w/shop")
    kept.made("/w/shop", "new")
    kept.letGoMade("/w/shop", looked)
    assertEquals(setOf("new"), kept.madeIn("/w/shop"))
  }
}
