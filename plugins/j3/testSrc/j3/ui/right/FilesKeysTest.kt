package j3.ui.right

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Part 40: what a key of the tree does with the row that is picked, or with none. */
class FilesKeysTest {
  private val root = FilesRoot("k", "t1", "shop", "shop", "/work/shop")
  private val facts = MenuFacts(repository = true, thread = true, change = null, changesKnown = true, ownTab = false, clipboard = false, built = FileAct.entries.toSet())
  private val top = FileTarget(root, "", RowKind.TOP, ignored = false)

  @Test
  fun `Cmd+N in the tree makes a file also with no row picked, and never a thread`() {
    // Nothing picked: the file goes to the top of the one folder.
    assertEquals(KeyAct.Run(top, FileAct.NEW_FILE), keyAct(FileAct.NEW_FILE, picked = null, top = top, facts = { facts }))
    // Several folders and nothing picked: the key is the tree's, and says what to do.
    assertEquals(KeyAct.Say("Select a project to make a file in it."), keyAct(FileAct.NEW_FILE, picked = null, top = null, facts = { facts }))
    // An ignored folder has no New: the key says why, and makes no thread.
    val ignored = FileTarget(root, ".claude", RowKind.FOLDER, ignored = true)
    assertEquals(KeyAct.Say("Git ignores this folder: nothing new goes into it."), keyAct(FileAct.NEW_FILE, picked = ignored, top = top, facts = { facts }))
    val file = FileTarget(root, "a/b.kt", RowKind.FILE, ignored = false)
    assertEquals(KeyAct.Run(file, FileAct.NEW_FILE), keyAct(FileAct.NEW_FILE, picked = file, top = top, facts = { facts }))
  }

  @Test
  fun `a key whose entry is dim says why, and a key with no entry for the row is left to others`() {
    val picture = FileTarget(root, "docs/screen.png", RowKind.FILE, ignored = false)
    assertEquals(KeyAct.Say(WHY_NO_TEXT), keyAct(FileAct.EDIT, picked = picture, top = top, facts = { facts }))
    // Enter on a folder: no Open there. The tree's own keys go on.
    assertEquals(KeyAct.Pass, keyAct(FileAct.OPEN, picked = FileTarget(root, "docs", RowKind.FOLDER, false), top = top, facts = { facts }))
    assertEquals(KeyAct.Pass, keyAct(FileAct.EDIT, picked = null, top = top, facts = { facts }))
  }
}
