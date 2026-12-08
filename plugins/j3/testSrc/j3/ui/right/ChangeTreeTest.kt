package j3.ui.right

import j3.changes.ChangeKind
import j3.changes.FileChange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChangeTreeTest {
  private fun change(path: String, added: Int = 1, removed: Int = 0, kind: ChangeKind = ChangeKind.MODIFIED, binary: Boolean = false) =
    FileChange(path, kind, added, removed, binary, committed = true)

  /** A row as one word: a group as `[label count open]`, a file as its name, with a tick when it is viewed. */
  private fun shape(rows: List<ChangeRow>): List<String> = rows.map {
    when (it) {
      is ChangeRow.Folder -> "[${it.label} ${it.count} ${if (it.open) "open" else "closed"}]"
      is ChangeRow.File -> it.name + (if (it.folder.isEmpty()) "" else " (${it.folder})") + if (it.viewed) " ✓" else ""
      is ChangeRow.Repo -> "<${it.label}${it.note?.let { note -> ": $note" }.orEmpty()}${if (it.open) "" else " closed"}>"
      is ChangeRow.Pointer -> (if (it.ticked) "☑ " else "☐ ") + it.text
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
  fun `the actions of the header say what they do, and why they cannot`() {
    fun hover(grouped: Boolean, groups: Int = 2) = changesHeaderActions(thread = true, grouped = grouped, groups = groups).map { "${it.id.removePrefix("j3.Changes.")}: ${it.hover}${if (it.enabled) "" else " (off)"}" }
    assertEquals(listOf("Refresh: Read again", "GroupByFolder: Group by folder", "ExpandAll: Expand all", "CollapseAll: Collapse all"), hover(grouped = true))
    assertEquals(
      listOf("Refresh: Read again", "GroupByFolder: Group by folder", "ExpandAll: Expand all: group the files by folder first (off)", "CollapseAll: Collapse all: group the files by folder first (off)"),
      hover(grouped = false),
    )
    assertEquals(
      listOf("Refresh: Read again", "GroupByFolder: Group by folder", "ExpandAll: Expand all: no changed file is in a folder (off)", "CollapseAll: Collapse all: no changed file is in a folder (off)"),
      hover(grouped = true, groups = 0),
    )
    // With no thread of a project in front nothing can be read or grouped: nothing is drawn.
    assertEquals(emptyList<ActionView>(), changesHeaderActions(thread = false, grouped = true, groups = 0))
    assertEquals(listOf("refresh", "group", "expandAll", "collapseAll"), changesHeaderActions(true, true, 1).map { it.icon })
    assertEquals("Read again  ⌘R", changesHeaderActions(true, true, 1, mapOf(CHANGES_REFRESH to "⌘R")).first().hover)
  }

  @Test
  fun `the scopes of the header are the select at every width and for every number of scopes`() {
    for (width in listOf(0, 345, 760, 2000)) {
      assertEquals(j3.ui.Control.SELECT, headerControl(count = 1, width = width, tabsWidth = 80), "one scope at $width")
      assertEquals(j3.ui.Control.SELECT, headerControl(count = 2, width = width, tabsWidth = 150), "two scopes at $width")
      assertEquals(j3.ui.Control.SELECT, headerControl(count = 4, width = width, tabsWidth = 330), "four scopes at $width")
      assertEquals(j3.ui.Control.SELECT, headerControl(count = 5, width = width, tabsWidth = 400), "five scopes at $width")
    }
    assertEquals(j3.ui.Control.SELECT, headerControl(count = 3, width = 760, tabsWidth = 290, reviewWidth = 112))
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

  private val backend = j3.repos.Repo("/p/s/backend", "/p/s", "backend", j3.repos.RepoKind.SIBLING)
  private val proto = j3.repos.Repo("/p/s/backend/libs/proto", "/p/s", "backend/libs/proto", j3.repos.RepoKind.SUBMODULE, parent = backend.root)
  private val web = j3.repos.Repo("/p/s/web", "/p/s", "web", j3.repos.RepoKind.SIBLING)
  private fun open(path: String) = FileChange(path, ChangeKind.MODIFIED, 1, 0, binary = false, committed = false)
  private fun read(repo: j3.repos.Repo, branch: String?, vararg paths: String) = j3.changes.RepoChanges(repo, branch, j3.changes.ThreadChanges(paths.map { open(it) }, null, base = "abc"))

  @Test
  fun `a place of several repositories lists a head for each with something to show, and its files under it`() {
    val all = listOf(
      read(backend, "main", "server.kt", "api/a.kt", "api/b.kt").copy(pointers = listOf(j3.changes.PointerMove("libs/proto", "a1b2c3d4", "d4e5f6a7"))),
      read(proto, null, "proto.txt").copy(head = "3f2a9c1"), read(web, "main"),
    )
    val rows = repoRows(all, listOf(backend, proto, web), folder = "/p/s", grouped = true, collapsed = emptySet(), viewed = setOf("backend/server.kt"), pointersOff = emptySet())
    assertEquals(
      listOf(
        "<backend · main · 4 files>", "☑ submodule pointer moved a1b2c3d → d4e5f6a", "[api 2 open]", "a.kt", "b.kt", "server.kt ✓",
        "<backend › libs/proto · detached at 3f2a9c1 · 1 file>", "proto.txt",
      ),
      shape(rows),
    )
    // A file is known by its path in the folder of the thread: it is opened, marked and copied by that path.
    assertEquals(listOf("backend/api/a.kt", "backend/api/b.kt", "backend/server.kt", "backend/libs/proto/proto.txt"), rows.filterIsInstance<ChangeRow.File>().map { it.change.path })
    assertEquals(listOf("/p/s/backend", "/p/s/backend", "/p/s/backend", "/p/s/backend/libs/proto"), rows.filterIsInstance<ChangeRow.File>().map { it.repo })
  }

  @Test
  fun `a head closes with its files, a group closes inside its repository alone, and a pointer can be unticked`() {
    val all = listOf(read(backend, "main", "api/a.kt").copy(pointers = listOf(j3.changes.PointerMove("libs/proto", "", ""))), read(web, "main", "api/x.js"))
    val repos = listOf(backend, proto, web)
    assertEquals(
      listOf("<backend · main · 2 files closed>", "<web · main · 1 file>", "[api 1 open]", "x.js"),
      shape(repoRows(all, repos, "/p/s", grouped = true, collapsed = setOf(repoKey(backend.root)), viewed = emptySet(), pointersOff = emptySet())),
    )
    val oneGroup = repoRows(all, repos, "/p/s", grouped = true, collapsed = setOf("backend/api"), viewed = emptySet(), pointersOff = setOf(pointerKey(backend.root, "libs/proto")))
    assertEquals(listOf("<backend · main · 2 files>", "☐ submodule pointer moved", "[api 1 closed]", "<web · main · 1 file>", "[api 1 open]", "x.js"), shape(oneGroup))
  }

  @Test
  fun `a repository that is not read, or cannot be read, has its head and a line in place of files`() {
    val all = listOf(j3.changes.RepoChanges(web, null, null, notRead = true), j3.changes.RepoChanges(backend, "main", j3.changes.ThreadChanges(emptyList(), "git was not found, so changes cannot be listed.")))
    assertEquals(
      listOf("<web: not read: open this repository's thread>", "<backend · main: git was not found, so changes cannot be listed.>"),
      shape(repoRows(all, listOf(backend, web), "/p/s", grouped = false, collapsed = emptySet(), viewed = emptySet(), pointersOff = emptySet())),
    )
  }

  @Test
  fun `the header shows the select where the tabs fitted before`() {
    // The board's 760 and the dev window's 360: the same answer.
    assertEquals(j3.ui.Control.SELECT, headerControl(3, 760, 290, reviewWidth = 60 + 52))
    assertEquals(j3.ui.Control.SELECT, headerControl(3, 360, 290, reviewWidth = 60 + 52))
  }

  @Test
  fun `a status has a letter and a word, and an untracked file keeps its letter and says so in the word`() {
    val kinds = listOf(ChangeKind.MODIFIED, ChangeKind.ADDED, ChangeKind.DELETED, ChangeKind.RENAMED)
    assertEquals(listOf("M", "A", "D", "R"), kinds.map { statusLetter(it) })
    assertEquals(listOf("Modified", "Added", "Deleted", "Renamed"), kinds.map { statusWord(it) })
    assertEquals("Added, untracked", statusWord(ChangeKind.ADDED, untracked = true))
  }

  @Test
  fun `the list is flat unless the saved choice is true`() {
    assertEquals(false, groupedAtStart(null))
    assertEquals(false, groupedAtStart("false"))
    assertEquals(true, groupedAtStart("true"))
  }

  @Test
  fun `a folder that is too long is cut from the left and keeps its nearest folders`() {
    fun cut(folder: String, room: Int) = cutFolder(folder) { it.length <= room }
    assertEquals("src/j3/ui/chat", cut("src/j3/ui/chat", 14))
    assertEquals("…/ui/chat", cut("src/j3/ui/chat", 9))
    assertEquals("…/chat", cut("src/j3/ui/chat", 8))
    assertEquals("…/chat", cut("src/j3/ui/chat", 6))
    assertEquals("…/ch…", cut("src/j3/ui/chat", 5))
    assertEquals("", cut("", 5))
  }

  @Test
  fun `the whole cut text fits the room at every width, and nothing is drawn under one ellipsis`() {
    val folder = "src/j3/ui/chat"
    for (room in 0..20) {
      val folderCut = cutFolder(folder) { it.length <= room }
      assertTrue(folderCut.length <= room, "folder in $room: '$folderCut'")
      val nameCut = cutEnd("Composer.kt") { it.length <= room }
      assertTrue(nameCut.length <= room, "name in $room: '$nameCut'")
    }
    assertEquals("", cutFolder(folder) { it.length <= 0 })
    assertEquals("", cutEnd("Composer.kt") { it.length <= 0 })
    assertEquals("…", cutEnd("Composer.kt") { it.length <= 1 })
  }

  @Test
  fun `the dim words of a row read at 4 and a half to 1 on the plain, hover and selection grounds`() {
    for (ground in RowGround.values()) for (dark in listOf(false, true)) {
      val back = rowGround(ground)
      val inks = mapOf("dim" to dimInk(ground), "green" to j3.ui.J3Palette.stateGreen, "red" to j3.ui.J3Palette.stateRed)
      for ((name, ink) in inks) {
        val ratio = j3.ui.contrast(if (dark) ink.dark else ink.light, if (dark) back.dark else back.light)
        assertTrue(ratio >= j3.ui.TEXT_CONTRAST, "$name on $ground, dark=$dark: $ratio")
      }
    }
  }
}
