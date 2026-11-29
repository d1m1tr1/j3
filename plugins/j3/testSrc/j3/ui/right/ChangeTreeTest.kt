package j3.ui.right

import j3.changes.ChangeKind
import j3.changes.FileChange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ChangeTreeTest {
  private fun change(path: String, added: Int = 1, removed: Int = 0, kind: ChangeKind = ChangeKind.MODIFIED, binary: Boolean = false) =
    FileChange(path, kind, added, removed, binary, committed = true)

  /** A row as one word: a group as `[label count open]`, a file as its name, with a tick when it is viewed. */
  private fun shape(rows: List<ChangeRow>): List<String> = rows.map {
    when (it) {
      is ChangeRow.Folder -> "[${it.label} ${it.count} ${if (it.open) "open" else "closed"}]"
      is ChangeRow.File -> it.name + (if (it.folder.isEmpty()) "" else " (${it.folder})") + if (it.viewed) " ✓" else ""
    }
  }

  private val board = listOf(
    "tools/dev-app.sh", "src/j3/ui/chat/Composer.kt", "testSrc/j3/ui/chat/ComposerPasteTest.kt", "src/j3/ui/ClipboardImage.kt",
    "docs/superpowers/plans/a.md", "docs/superpowers/specs/b.md",
  ).map { change(it) }

  @Test
  fun `the files of board 2 make its groups, each named by the longest folder its files share`() {
    val rows = changeTree(board, grouped = true, collapsed = setOf("docs", "tools"), viewed = setOf("src/j3/ui/ClipboardImage.kt", "testSrc/j3/ui/chat/ComposerPasteTest.kt"))
    assertEquals(
      listOf("[docs/superpowers 2 closed]", "[src/j3/ui 2 open]", "chat/Composer.kt", "ClipboardImage.kt ✓", "[testSrc/j3/ui/chat 1 open]", "ComposerPasteTest.kt ✓", "[tools 1 closed]"),
      shape(rows),
    )
    // A group is known by its first folder, whatever its label becomes when files come and go.
    assertEquals(listOf("docs", "src", "testSrc", "tools"), rows.filterIsInstance<ChangeRow.Folder>().map { it.key })
    assertEquals("src/j3/ui/chat/Composer.kt", (rows[2] as ChangeRow.File).change.path)
  }

  @Test
  fun `a group of one file is named by the folder of that file`() {
    assertEquals(listOf("[testSrc/j3/ui/chat 1 open]", "ComposerPasteTest.kt"), shape(changeTree(listOf(change("testSrc/j3/ui/chat/ComposerPasteTest.kt")), true, emptySet(), emptySet())))
  }

  @Test
  fun `a file at the top of the folder stands after the groups, in no group`() {
    val rows = changeTree(listOf(change("README.md"), change("src/a.kt"), change(".gitignore")), true, emptySet(), emptySet())
    assertEquals(listOf("[src 1 open]", "a.kt", ".gitignore", "README.md"), shape(rows))
  }

  @Test
  fun `a closed group is its row alone, and keeps its count`() {
    val rows = changeTree(board, grouped = true, collapsed = setOf("src"), viewed = emptySet())
    assertEquals(listOf("[docs/superpowers 2 open]", "plans/a.md", "specs/b.md", "[src/j3/ui 2 closed]", "[testSrc/j3/ui/chat 1 open]", "ComposerPasteTest.kt", "[tools 1 open]", "dev-app.sh"), shape(rows))
    // A name that is no group closes nothing.
    assertEquals(shape(changeTree(board, true, emptySet(), emptySet())), shape(changeTree(board, true, setOf("nothing", "src/j3"), emptySet())))
  }

  @Test
  fun `groups and files are in the order of the alphabet, whatever the case of their letters`() {
    val rows = changeTree(listOf(change("b/Zeta.kt"), change("b/alpha.kt"), change("A/x.kt"), change("b/Beta.kt")), true, emptySet(), emptySet())
    assertEquals(listOf("[A 1 open]", "x.kt", "[b 3 open]", "alpha.kt", "Beta.kt", "Zeta.kt"), shape(rows))
  }

  @Test
  fun `not grouped, the files are one list by their names, each with its folder beside it`() {
    val rows = changeTree(board, grouped = false, collapsed = setOf("src"), viewed = setOf("tools/dev-app.sh"))
    assertEquals(
      listOf("a.md (docs/superpowers/plans)", "b.md (docs/superpowers/specs)", "ClipboardImage.kt (src/j3/ui)", "Composer.kt (src/j3/ui/chat)", "ComposerPasteTest.kt (testSrc/j3/ui/chat)", "dev-app.sh (tools) ✓"),
      shape(rows),
    )
    assertEquals(emptyList<ChangeRow>(), changeTree(emptyList(), true, emptySet(), emptySet()))
  }

  @Test
  fun `the counts of a file are said by the kind of its change`() {
    assertEquals("+16" to "−2", changeCounts(change("a", 16, 2)))
    assertEquals("+16" to "−0", changeCounts(change("a", 16, 0)))
    assertEquals("+41" to null, changeCounts(change("a", 41, 0, ChangeKind.ADDED)))
    assertEquals(null to "−5", changeCounts(change("a", 0, 5, ChangeKind.DELETED)))
    // A binary file has no lines: the word says so, and no count is drawn.
    assertEquals(null to null, changeCounts(change("a", 0, 0, binary = true)))
    assertEquals("binary", changeWord(change("a", 0, 0, binary = true)))
    assertNull(changeWord(change("a", 16, 2)))
  }

  @Test
  fun `the groups that are open and closed after Expand all, Collapse all and a click`() {
    assertEquals(setOf("docs", "src", "testSrc", "tools"), groupKeys(board))
    assertEquals(setOf("src"), toggled(emptySet(), "src"))
    assertEquals(emptySet<String>(), toggled(setOf("src"), "src"))
    // The group of a file, to open it when the file is asked for.
    assertEquals("src", groupOf("src/j3/ui/chat/Composer.kt"))
    assertNull(groupOf("README.md"))
  }

  @Test
  fun `the row the user stands on stays picked while the list is read again, and gives way when a file is asked for`() {
    val rows = changeTree(board, grouped = true, collapsed = emptySet(), viewed = emptySet())
    val composer = "src/j3/ui/chat/Composer.kt"
    val file = rows.indexOfFirst { it is ChangeRow.File && it.change.path == composer }
    val group = rows.indexOfFirst { it is ChangeRow.Folder && it.key == "docs" }
    val other = rows.indexOfFirst { it is ChangeRow.File && it.change.path == "tools/dev-app.sh" }
    // The user stands on no row: the row of the file that is shown.
    assertEquals(file, pickedRow(rows, standing = null, selected = composer, navigated = false))
    // The list was read again: the group the user stands on stays, and so does a file reached with the arrows.
    assertEquals(group, pickedRow(rows, standing = rows[group], selected = composer, navigated = false))
    assertEquals(other, pickedRow(rows, standing = rows[other], selected = composer, navigated = false))
    // The same file with other counts and a tick is still that row.
    val read = changeTree(board.map { it.copy(added = 99) }, true, emptySet(), setOf("tools/dev-app.sh"))
    assertEquals(other, pickedRow(read, standing = rows[other], selected = composer, navigated = false))
    // Another file was asked for, or another thread is shown: its row is picked, not the row of before.
    assertEquals(file, pickedRow(rows, standing = rows[group], selected = composer, navigated = true))
    assertEquals(file, pickedRow(rows, standing = rows[other], selected = composer, navigated = true))
    // The row is gone: the file. The file is in a closed group, or is gone: nothing.
    assertEquals(file, pickedRow(rows, standing = ChangeRow.Folder("gone", "gone", 1, true), selected = composer, navigated = false))
    assertEquals(-1, pickedRow(changeTree(board, true, setOf("src"), emptySet()), null, composer, false))
    assertEquals(-1, pickedRow(rows, null, null, true))
  }

  @Test
  fun `the buttons of the header say what they do, and why they cannot`() {
    fun hover(grouped: Boolean, groups: Int = 2) = changesHeaderActions(thread = true, grouped = grouped, groups = groups).map { "${it.id.removePrefix("j3.Changes.")}: ${it.hover}${if (it.enabled) "" else " (off)"}" }
    assertEquals(listOf("Refresh: Refresh", "GroupByFolder: Group by Folder", "ExpandAll: Expand All", "CollapseAll: Collapse All"), hover(grouped = true))
    assertEquals(
      listOf("Refresh: Refresh", "GroupByFolder: Group by Folder", "ExpandAll: Expand all: group the files by folder first (off)", "CollapseAll: Collapse all: group the files by folder first (off)"),
      hover(grouped = false),
    )
    assertEquals(
      listOf("Refresh: Refresh", "GroupByFolder: Group by Folder", "ExpandAll: Expand all: no changed file is in a folder (off)", "CollapseAll: Collapse all: no changed file is in a folder (off)"),
      hover(grouped = true, groups = 0),
    )
    // With no thread of a project in front nothing can be read or grouped: the buttons are not drawn.
    assertEquals(emptyList<ActionView>(), changesHeaderActions(thread = false, grouped = true, groups = 0))
    assertEquals(listOf("refresh", "group", "expandAll", "collapseAll"), changesHeaderActions(true, true, 1).map { it.icon })
    assertEquals("Refresh  ⌘R", changesHeaderActions(true, true, 1, mapOf(CHANGES_REFRESH to "⌘R")).first().hover)
  }

  @Test
  fun `the icons of the header go into its menu before the scope loses a letter`() {
    val icons = CHANGES_HEADER_IDS.size * HEADER_ICON
    // Room for the title, the label, the four icons and the two buttons of the window: the icons are drawn.
    assertEquals(HeaderShown.ICONS, headerFits(HEADER_FIXED + 118 + icons, 118))
    assertEquals(HeaderShown.ICONS, headerFits(600, 118))
    // One pixel less: the label would be cut, so the icons go.
    assertEquals(HeaderShown.MENU, headerFits(HEADER_FIXED + 118 + icons - 1, 118))
    // The window of the board at its narrowest, with `Branch vs main`: the label is whole, and the icons are in the menu.
    assertEquals(HeaderShown.MENU, headerFits(345, 118))
    // A short label leaves room at the same width.
    assertEquals(HeaderShown.ICONS, headerFits(345, 70))
    // A window that is not laid out yet says nothing about room.
    assertEquals(HeaderShown.ICONS, headerFits(0, 118))
  }

  @Test
  fun `a folder of sources is blue, a folder of tests is green, and any other is grey`() {
    // The folders of the boards.
    assertEquals(FolderTone.SOURCE, folderTone("src/j3/ui/chat"))
    assertEquals(FolderTone.TEST, folderTone("testSrc/j3/ui/chat"))
    assertEquals(FolderTone.OTHER, folderTone("docs/superpowers"))
    assertEquals(FolderTone.OTHER, folderTone("tools"))
    // A folder of tests inside the sources is a folder of tests.
    assertEquals(FolderTone.TEST, folderTone("src/test/kotlin"))
    assertEquals(FolderTone.TEST, folderTone("app/__tests__"))
    assertEquals(FolderTone.TEST, folderTone("tests"))
    assertEquals(FolderTone.TEST, folderTone("spec/models"))
    assertEquals(FolderTone.TEST, folderTone("testData"))
    // The source sets of tests that a build names after their kind.
    assertEquals(FolderTone.TEST, folderTone("src/androidTest/java"))
    assertEquals(FolderTone.TEST, folderTone("src/commonTest/kotlin"))
    assertEquals(FolderTone.TEST, folderTone("src/integrationTests"))
    assertEquals(FolderTone.SOURCE, folderTone("src/latest"))
    assertEquals(FolderTone.SOURCE, folderTone("plugins/j3/src"))
    assertEquals(FolderTone.SOURCE, folderTone("lib"))
    assertEquals(FolderTone.SOURCE, folderTone("Sources/App"))
    // A name that only begins or ends like one of these is neither.
    assertEquals(FolderTone.OTHER, folderTone("latest/contest"))
    assertEquals(FolderTone.OTHER, folderTone("testimonials"))
    assertEquals(FolderTone.OTHER, folderTone("library"))
    assertEquals(FolderTone.OTHER, folderTone(""))
  }
}
