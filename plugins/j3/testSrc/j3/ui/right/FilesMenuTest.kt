package j3.ui.right

import j3.changes.ChangeKind
import j3.changes.FileChange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Part 40, Task 10: the menu of Files, as the board `Files` draws it in frames 2 and 3. */
class FilesMenuTest {
  private val root = FilesRoot("k", "t1", "shop", "shop", "/work/shop")
  private val all = FileAct.entries.toSet()
  private fun facts(built: Set<FileAct> = all, repository: Boolean = true, thread: Boolean = true, clipboard: Boolean = true) =
    MenuFacts(repository = repository, thread = thread, change = FileChange("internal/pricing/feed.go", ChangeKind.MODIFIED, 1, 0, binary = false, committed = false),
              changesKnown = true, ownTab = false, clipboard = clipboard, built = built)
  private fun file(path: String = "internal/pricing/feed.go") = FileTarget(root, path, RowKind.FILE, ignored = false)
  private fun folder(path: String = "docs", ignored: Boolean = false) = FileTarget(root, path, RowKind.FOLDER, ignored)

  /** A menu as `generate.py` writes it: `-` for a line, `>` after an entry with a submenu, the picture and the key in brackets. */
  private fun said(entries: List<FileEntry>, mac: Boolean = true): List<String> = entries.flatMap { entry ->
    listOfNotNull("-".takeIf { entry.lineAbove }, "${entry.text}${if (entry.sub.isNotEmpty()) " >" else ""} [${entry.icon.orEmpty()}] [${keyOf(entry.act, mac).orEmpty()}]")
  }

  @Test
  fun `the menu of a file has the board's entries, order, lines, pictures and keys`() {
    assertEquals(
      listOf(
        "Open [page] [↩]", "Open to the Right [split] [⇧↩]", "Edit File [edit] [F4]", "-", "Add to Message [message] []", "-", "New > [plus] []", "-",
        "Cut [cut] [⌘X]", "Copy [copy] [⌘C]", "Paste [paste] [⌘V]", "Copy Path > [] []", "-", "Rename [renameRow] [⇧F6]", "Move to Trash… [trash] [⌫]", "-",
        "Commit File… [commit] []", "-", "Show Changes [diff] [⌘D]", "Compare with Branch… [branch] []", "History [history] []", "Roll Back… [undo] []", "-",
        "Open In > [folder] []", "Reload from Disk [reload] []",
      ),
      said(filesMenu(file(), facts())),
    )
    val menu = filesMenu(file(), facts()).associateBy { it.act }
    assertEquals(listOf("File [page] [⌘N]", "Folder [folder] []"), said(menu.getValue(FileAct.NEW).sub))
    assertEquals(listOf("Whole path [] [⇧⌘C]", "Path in the project [] []", "File name [] []"), said(menu.getValue(FileAct.COPY_PATH).sub))
    assertEquals(listOf("Finder [folder] []", "Terminal [terminal] []", "Default app [page] []"), said(menu.getValue(FileAct.OPEN_IN).sub))
    assertTrue(menu.values.all { it.why == null }, menu.values.filter { it.why != null }.toString())
  }

  @Test
  fun `the menu of a folder has the board's entries`() {
    assertEquals(
      listOf(
        "New > [plus] []", "-", "Add to Message [message] []", "-", "Cut [cut] [⌘X]", "Copy [copy] [⌘C]", "Paste [paste] [⌘V]", "Copy Path > [] []", "-",
        "Rename [renameRow] [⇧F6]", "Move to Trash… [trash] [⌫]", "-", "Commit Folder… [commit] []", "-", "Show Changes [diff] [⌘D]", "History [history] []",
        "Roll Back… [undo] []", "-", "Expand All Below [expand] []", "Open In > [folder] []", "Reload from Disk [reload] []",
      ),
      said(filesMenu(folder(), facts())),
    )
  }

  @Test
  fun `a picture and a PDF have no text to edit, and say so`() {
    for (name in listOf("screen.png", "doc.pdf")) {
      val edit = filesMenu(file("docs/$name"), facts()).first { it.act == FileAct.EDIT }
      assertEquals(WHY_NO_TEXT, edit.why, name)
      assertEquals("This file has no text to edit.", edit.why)
    }
    assertNull(filesMenu(file("a.kt"), facts()).first { it.act == FileAct.EDIT }.why)
  }

  @Test
  fun `the project's own folder is not cut, renamed or moved, and an ignored folder gets nothing new`() {
    val top = filesMenu(FileTarget(root, "", RowKind.TOP, ignored = false), facts()).associateBy { it.act }
    for (act in listOf(FileAct.CUT, FileAct.RENAME, FileAct.TRASH)) assertEquals("The project's own folder stays where it is.", top.getValue(act).why, act.name)
    assertNull(top.getValue(FileAct.COPY).why)
    assertFalse(filesMenu(folder(".claude", ignored = true), facts()).any { it.act == FileAct.NEW })
  }

  @Test
  fun `with no repository there are no changes, history or roll back, and with no thread nothing is added to a message`() {
    val acts = filesMenu(file(), facts(repository = false)).map { it.act }
    for (act in listOf(FileAct.CHANGES, FileAct.HISTORY, FileAct.ROLL_BACK, FileAct.COMMIT, FileAct.COMPARE_BRANCH)) assertFalse(act in acts, act.name)
    assertEquals("Open a thread to add a file to its message.", filesMenu(file(), facts(thread = false)).first { it.act == FileAct.ADD }.why)
  }

  @Test
  fun `a line never stands first, last or twice, whatever is left out`() {
    val acts = FileAct.entries
    val random = java.util.Random(40)
    repeat(400) {
      val built = acts.filter { random.nextBoolean() }.toSet()
      for (target in listOf(file(), folder(), folder(ignored = true), FileTarget(root, "", RowKind.TOP, false), file("a.png"))) {
        val menu = filesMenu(target, facts(built, repository = random.nextBoolean(), thread = random.nextBoolean()))
        if (menu.isEmpty()) continue
        assertFalse(menu.first().lineAbove, "$built $target")
        // A line stands above an entry: two lines in a row would be an entry with nothing between.
        for (entry in menu) assertTrue(entry.sub.none { it.lineAbove })
        for (entry in menu) if (entry.act in setOf(FileAct.NEW, FileAct.COPY_PATH, FileAct.OPEN_IN)) assertTrue(entry.sub.isNotEmpty(), entry.toString())
      }
    }
    // Only what is built has an entry.
    assertEquals(listOf(FileAct.OPEN), filesMenu(file(), facts(setOf(FileAct.OPEN))).map { it.act })
    assertEquals(emptyList<FileEntry>(), filesMenu(file(), facts(setOf(FileAct.NEW))))
  }

  @Test
  fun `on Linux and Windows the keys use Ctrl, and the file manager has its own name`() {
    assertEquals("Ctrl+N", keyOf(FileAct.NEW_FILE, mac = false))
    assertEquals("Ctrl+Shift+C", keyOf(FileAct.PATH_WHOLE, mac = false))
    assertEquals("Ctrl+D", keyOf(FileAct.CHANGES, mac = false))
    assertEquals("Shift+F6", keyOf(FileAct.RENAME, mac = false))
    val finder = filesMenu(file(), facts(), fileManager = "Files").first { it.act == FileAct.OPEN_IN }.sub.first()
    assertEquals("Files", finder.text)
    for (act in FileAct.entries) assertEquals(keyOf(act, true) == null, keyStrokeOf(act, true) == null, act.name)
    assertNotNull(keyStrokeOf(FileAct.NEW_FILE, mac = false))
    assertEquals(java.awt.event.InputEvent.CTRL_DOWN_MASK, keyStrokeOf(FileAct.NEW_FILE, mac = false)!!.modifiers and java.awt.event.InputEvent.CTRL_DOWN_MASK)
  }

  @Test
  fun `each picture of the menu is a file in both themes`() {
    val loader = javaClass.classLoader
    val untracked = facts().copy(tracked = Known.NO)
    val pictures = (filesMenu(file(), facts()) + filesMenu(folder(), facts()) + filesMenu(file(), untracked)).flatMap { listOf(it) + it.sub }.mapNotNull { it.icon }.toSet()
    assertTrue(pictures.containsAll(setOf("commit", "gitadd", "ignore", "branch")), pictures.toString())
    for (name in pictures + "tag") for (suffix in listOf("", "_dark")) assertNotNull(loader.getResource("icons/j3/menu/$name$suffix.svg"), "$name$suffix")
  }

  @Test
  fun `the three paths of a row, and a mention of a folder`() {
    assertEquals("/work/shop/internal/pricing/feed.go", copiedPath(FileAct.PATH_WHOLE, "/work/shop", "internal/pricing/feed.go"))
    assertEquals("internal/pricing/feed.go", copiedPath(FileAct.PATH_INSIDE, "/work/shop/", "internal/pricing/feed.go"))
    assertEquals("feed.go", copiedPath(FileAct.PATH_NAME, "/work/shop", "internal/pricing/feed.go"))
    assertEquals("a.md", copiedPath(FileAct.PATH_NAME, "/work/shop", "a.md"))
    // The top row: the folder itself.
    assertEquals("/work/shop", copiedPath(FileAct.PATH_WHOLE, "/work/shop/", ""))
    assertEquals(".", copiedPath(FileAct.PATH_INSIDE, "/work/shop", ""))
    assertEquals("shop", copiedPath(FileAct.PATH_NAME, "/work/shop/", ""))
    assertEquals("/work/shop/my notes/a b.md", copiedPath(FileAct.PATH_WHOLE, "/work/shop", "my notes/a b.md"))
    assertEquals("@src/share/", folderMention("src/share"))
    assertEquals("@`my notes/`", folderMention("my notes"))
  }

  @Test
  fun `a terminal of a settled thread is dim and says why`() {
    val settled = facts().copy(terminal = false)
    val terminal = filesMenu(file(), settled).first { it.act == FileAct.OPEN_IN }.sub.first { it.act == FileAct.TERMINAL }
    assertEquals("This thread is settled.", terminal.why)
    assertNull(filesMenu(file(), facts()).first { it.act == FileAct.OPEN_IN }.sub.first { it.act == FileAct.TERMINAL }.why)
  }

  @Test
  fun `what Git keeps for itself takes no act, at any depth and in any case`() {
    for (path in listOf(".git", ".git/config", "nested/.GIT/config", "a/.Git")) {
      assertTrue(touchesGit(path), path)
      val menu = filesMenu(file(path), facts())
      assertTrue(menu.flatMap { listOf(it) + it.sub }.all { it.why == "Git keeps this folder for itself." }, path)
    }
    for (path in listOf("", ".github/x", "a.git", "git/x", ".gitignore")) assertFalse(touchesGit(path), path)
  }

  @Test
  fun `a row is opened outside j3 only when it is still what it was, and never through a link`() {
    assertNull(outsideRefusal(RowKind.FILE, exists = true, link = false, folder = false))
    assertNull(outsideRefusal(RowKind.FOLDER, exists = true, link = false, folder = true))
    assertNull(outsideRefusal(RowKind.TOP, exists = true, link = false, folder = true))
    assertEquals("It is gone.", outsideRefusal(RowKind.FILE, exists = false, link = false, folder = false))
    assertEquals("It is a link now, and j3 does not follow it out.", outsideRefusal(RowKind.FILE, exists = true, link = true, folder = false))
    assertEquals("It is a link now, and j3 does not follow it out.", outsideRefusal(RowKind.LINK, exists = true, link = true, folder = false))
    assertEquals("It is another kind of file now.", outsideRefusal(RowKind.FILE, exists = true, link = false, folder = true))
    assertEquals("It is another kind of file now.", outsideRefusal(RowKind.FOLDER, exists = true, link = false, folder = false))
  }

  @Test
  fun `Show Changes is dim with no thread, before the changes are read, and for a file with no changes`() {
    val change = FileChange("a.kt", ChangeKind.MODIFIED, 1, 0, binary = false, committed = false)
    val base = facts().copy(change = change)
    assertNull(changesOffer(base))
    assertEquals("Open a thread to see its changes.", changesOffer(base.copy(thread = false)))
    assertEquals("The changes are being read.", changesOffer(base.copy(changesKnown = false)))
    assertEquals("This file has no changes.", changesOffer(base.copy(change = null)))
    assertEquals("This file has no changes.", filesMenu(file(), base.copy(change = null)).first { it.act == FileAct.CHANGES }.why)
  }

  @Test
  fun `the scope that Changes shows stays when it has the file, and a committed change is not in Uncommitted`() {
    val uncommitted = FileChange("a.kt", ChangeKind.MODIFIED, 1, 0, binary = false, committed = false)
    val committed = uncommitted.copy(committed = true)
    assertEquals(ChangeScope.SINCE_START, scopeFor(committed, ChangeScope.SINCE_START))
    assertEquals(ChangeScope.SINCE_START, scopeFor(uncommitted, ChangeScope.SINCE_START))
    assertEquals(ChangeScope.UNCOMMITTED, scopeFor(uncommitted, ChangeScope.UNCOMMITTED))
    assertEquals(ChangeScope.SINCE_START, scopeFor(committed, ChangeScope.UNCOMMITTED))
    assertEquals(ChangeScope.BRANCH, scopeFor(committed, ChangeScope.BRANCH))
    assertEquals(ChangeScope.BRANCH, scopeFor(uncommitted, ChangeScope.BRANCH))
    // What this turn changed is not known from memory: Since start has every change of the thread.
    assertEquals(ChangeScope.SINCE_START, scopeFor(committed, ChangeScope.THIS_TURN))
    assertEquals(ChangeScope.SINCE_START, scopeFor(uncommitted, ChangeScope.THIS_TURN))
  }

  @Test
  fun `the change of a row is found by its path, also in another repository of the place`() {
    val changes = listOf(FileChange("api/src/a.kt", ChangeKind.ADDED, 1, 0, binary = false, committed = false), FileChange("b.kt", ChangeKind.MODIFIED, 1, 0, binary = false, committed = false))
    assertEquals("api/src/a.kt", changeOf("api/src/a.kt", changes)?.path)
    assertNull(changeOf("api/src", changes))
    assertNull(changeOf("c.kt", changes))
  }

  @Test
  fun `History says when Git has not read the folder yet, and when the file is not in Git`() {
    assertNull(filesMenu(file(), facts()).first { it.act == FileAct.HISTORY }.why)
    assertEquals("Git has not read this folder yet.", filesMenu(file(), facts().copy(history = false)).first { it.act == FileAct.HISTORY }.why)
    val untracked = FileChange("internal/pricing/feed.go", ChangeKind.ADDED, 1, 0, binary = false, committed = false, untracked = true)
    assertEquals("This file is not in Git.", filesMenu(file(), facts().copy(change = untracked)).first { it.act == FileAct.HISTORY }.why)
  }

  @Test
  fun `changes that could not be read are not "no changes"`() {
    assertEquals("The changes could not be read.", changesOffer(facts().copy(change = null, changesProblem = true)))
  }

  @Test
  fun `the diff of a row is shown only for the folder and the file the menu saw`() {
    assertNull(changeTargetRefusal("/w/shop/", "/w/shop", "a/b.kt", "a/b.kt"))
    assertEquals("The thread works in another folder now.", changeTargetRefusal("/trees/shop/fix", "/w/shop", "a/b.kt", "a/b.kt"))
    assertEquals("a/b.kt is not inside the thread's folder, so it is not shown.", changeTargetRefusal("/w/shop", "/w/shop", null, "a/b.kt"))
    assertEquals("a/b.kt is a link now: its diff is not shown.", changeTargetRefusal("/w/shop", "/w/shop", "a/c.kt", "a/b.kt"))
  }

  @Test
  fun `Roll Back is dim for a file that no commit has, and for one whose change is all committed`() {
    fun why(change: FileChange?) = filesMenu(file(), facts().copy(change = change)).first { it.act == FileAct.ROLL_BACK }.why
    assertEquals(WHY_NOT_IN_GIT, why(FileChange("internal/pricing/feed.go", ChangeKind.ADDED, 1, 0, binary = false, committed = false, untracked = true)))
    assertNull(why(FileChange("internal/pricing/feed.go", ChangeKind.ADDED, 1, 0, binary = false, committed = false)))
    assertNull(why(null))
    assertEquals(j3.git.ROLL_BACK_SAME, why(FileChange("internal/pricing/feed.go", ChangeKind.MODIFIED, 1, 0, binary = false, committed = true)))
    assertNull(why(FileChange("internal/pricing/feed.go", ChangeKind.MODIFIED, 1, 0, binary = false, committed = false)))
  }

  @Test
  fun `the question before Roll Back names the file and says what is lost`() {
    assertEquals(Question("Roll back feed.go?", "Its changes since the last commit go. j3 keeps a copy of them first: Undo, under the files, puts them back.", "Roll Back"), rollBackQuestion("feed.go", busy = false))
    assertEquals("Its changes since the last commit go. j3 keeps a copy of them first: Undo, under the files, puts them back. An agent is working in this folder.", rollBackQuestion("feed.go", busy = true).body)
  }

  @Test
  fun `issue 10 - the top row of a project offers Remove from j3 after Move to Trash, and no other row does`() {
    val top = FileTarget(root, "", RowKind.TOP, ignored = false)
    val menu = filesMenu(top, facts())
    val acts = menu.map { it.act }
    assertEquals(1, acts.count { it == FileAct.REMOVE_PROJECT })
    assertEquals(acts.indexOf(FileAct.TRASH) + 1, acts.indexOf(FileAct.REMOVE_PROJECT))
    val entry = menu.first { it.act == FileAct.REMOVE_PROJECT }
    assertEquals("Remove from j3…", entry.text)
    assertEquals("removeProject", entry.icon)
    assertEquals(null, entry.why)
    assertEquals(false, entry.lineAbove)
    for (target in listOf(folder(), file(), FileTarget(root, "link", RowKind.LINK, ignored = false))) {
      assertTrue(filesMenu(target, facts()).none { it.act == FileAct.REMOVE_PROJECT }, target.kind.name)
    }
    // The top row of a folder that is no project of j3 (a scratch folder): none.
    assertTrue(filesMenu(top, facts().copy(removable = false)).none { it.act == FileAct.REMOVE_PROJECT })
  }

  /** The git group of a menu, from the first git entry on: text, a line above, and why it is dim. */
  private fun git(entries: List<FileEntry>): List<String> {
    val acts = setOf(FileAct.COMMIT, FileAct.GIT_ADD, FileAct.GIT_IGNORE, FileAct.CHANGES, FileAct.COMPARE_BRANCH, FileAct.HISTORY, FileAct.ROLL_BACK)
    return entries.filter { it.act in acts }.map { "${if (it.lineAbove) "- " else ""}${it.text}${it.why?.let { why -> " ($why)" }.orEmpty()}" }
  }

  @Test
  fun `issue 46 frame 1 - a tracked file has Commit File, then Show Changes, Compare with Branch, History and Roll Back`() {
    assertEquals(
      listOf("- Commit File…", "- Show Changes", "Compare with Branch…", "History", "Roll Back…"),
      git(filesMenu(file(), facts().copy(tracked = Known.YES))),
    )
    // Not known (a cut or walked list) is drawn as frame 1, and gives no Add entries.
    assertEquals(git(filesMenu(file(), facts().copy(tracked = Known.YES))), git(filesMenu(file(), facts().copy(tracked = Known.UNKNOWN))))
  }

  @Test
  fun `issue 46 frame 2 - a file Git does not track gets the Add entries, and three entries say it is not in Git`() {
    val untracked = FileChange("docs/plan.md", ChangeKind.ADDED, 1, 0, binary = false, committed = false, untracked = true)
    assertEquals(
      listOf(
        "- Commit File…", "Add to Git", "Add to .gitignore", "- Show Changes", "Compare with Branch… (This file is not in Git.)", "History (This file is not in Git.)",
        "Roll Back… (This file is not in Git.)",
      ),
      git(filesMenu(file("docs/plan.md"), facts().copy(tracked = Known.NO, change = untracked))),
    )
    val menu = filesMenu(file("docs/plan.md"), facts().copy(tracked = Known.NO, change = untracked)).associateBy { it.act }
    assertEquals("gitadd", menu.getValue(FileAct.GIT_ADD).icon)
    assertEquals("ignore", menu.getValue(FileAct.GIT_IGNORE).icon)
  }

  @Test
  fun `issue 46 frame 3 - a folder has Commit Folder, Show Changes, History and Roll Back, and a new folder the Add entries`() {
    assertEquals(listOf("- Commit Folder…", "- Show Changes", "History", "Roll Back…"), git(filesMenu(folder(), facts().copy(tracked = Known.YES))))
    assertEquals(
      listOf("- Commit Folder…", "Add to Git", "Add to .gitignore", "- Show Changes", "History", "Roll Back…"),
      git(filesMenu(folder(), facts().copy(tracked = Known.NO))),
    )
    // Expand All Below follows the git group, after a line.
    val acts = filesMenu(folder(), facts()).map { it.act }
    assertEquals(acts.indexOf(FileAct.ROLL_BACK) + 1, acts.indexOf(FileAct.EXPAND_BELOW))
    // A folder with no thread: Commit and Show Changes say why; History when Git has not read it; Roll Back never from memory.
    assertEquals(
      listOf("- Commit Folder… (Open a thread to commit this folder.)", "- Show Changes (Open a thread to see its changes.)", "History (Git has not read this folder yet.)", "Roll Back…"),
      git(filesMenu(folder(), facts(thread = false).copy(tracked = Known.YES, history = false))),
    )
  }

  @Test
  fun `issue 46 frame 6 - a file outside any repository has no git entry, and Open In follows Move to Trash`() {
    val menu = filesMenu(file(), facts(repository = false).copy(tracked = Known.NO))
    assertEquals(emptyList<String>(), git(menu))
    val acts = menu.map { it.act }
    assertEquals(acts.indexOf(FileAct.TRASH) + 1, acts.indexOf(FileAct.OPEN_IN))
    assertTrue(menu.first { it.act == FileAct.OPEN_IN }.lineAbove)
    assertEquals(emptyList<String>(), git(filesMenu(folder(), facts(repository = false).copy(tracked = Known.NO))))
  }

  @Test
  fun `issue 46 - the top row has Commit Folder, Show Changes and History, with no Roll Back and no Add`() {
    val top = FileTarget(root, "", RowKind.TOP, ignored = false)
    for (tracked in Known.entries) assertEquals(listOf("- Commit Folder…", "- Show Changes", "History"), git(filesMenu(top, facts().copy(tracked = tracked))), tracked.name)
  }

  @Test
  fun `issue 46 - a row that Git ignores has no Commit and no Add, and the other three say that Git ignores it`() {
    assertEquals(
      listOf("- Show Changes (Git ignores this file.)", "Compare with Branch… (Git ignores this file.)", "History (Git ignores this file.)", "Roll Back… (Git ignores this file.)"),
      git(filesMenu(FileTarget(root, "build/out.log", RowKind.FILE, ignored = true), facts().copy(tracked = Known.NO))),
    )
    assertEquals(
      listOf("- Show Changes (Git ignores this folder.)", "History (Git ignores this folder.)", "Roll Back… (Git ignores this folder.)"),
      git(filesMenu(folder("build", ignored = true), facts().copy(tracked = Known.NO))),
    )
  }

  @Test
  fun `issue 46 - with no thread Commit is dim and says why, for a file and for a folder`() {
    assertEquals("Open a thread to commit this file.", filesMenu(file(), facts(thread = false)).first { it.act == FileAct.COMMIT }.why)
    assertEquals(WHY_NO_THREAD_COMMIT_FILE, "Open a thread to commit this file.")
    assertEquals("Open a thread to commit this folder.", filesMenu(folder(), facts(thread = false)).first { it.act == FileAct.COMMIT }.why)
    assertEquals("Open a thread to commit this folder.", filesMenu(FileTarget(root, "", RowKind.TOP, false), facts(thread = false)).first { it.act == FileAct.COMMIT }.why)
    // Commit is not dim for a file with no change: Changes opens and says it.
    assertNull(filesMenu(file(), facts().copy(change = null)).first { it.act == FileAct.COMMIT }.why)
  }

  @Test
  fun `issue 46 - a row in git's own folder takes no git act either`() {
    val menu = filesMenu(file(".git/config"), facts().copy(tracked = Known.NO))
    assertTrue(git(menu).isNotEmpty())
    assertTrue(menu.filter { it.act in setOf(FileAct.COMMIT, FileAct.GIT_ADD, FileAct.GIT_IGNORE, FileAct.COMPARE_BRANCH) }.all { it.why == WHY_GIT })
  }

  @Test
  fun `issue 46 - an act that is not built has no entry`() {
    val built = all - setOf(FileAct.COMMIT, FileAct.GIT_ADD, FileAct.GIT_IGNORE, FileAct.COMPARE_BRANCH)
    assertEquals(listOf("- Show Changes", "History", "Roll Back…"), git(filesMenu(file(), facts(built).copy(tracked = Known.NO, change = null))).map { it.substringBefore(" (") })
  }
  @Test
  fun `issue 46 - the question of a folder's roll back names the files, what stays, and an agent at work`() {
    val two = folderRollBackQuestion("docs", listOf("docs/a.md", "docs/b.md"), emptyList(), busy = false)
    assertEquals("Roll back 2 files of docs?", two.title)
    assertEquals("a.md and b.md go back to the last commit, and their changes are lost. j3 keeps a copy of them first: Undo, under the files, puts them back. New files stay as they are.", two.body)
    assertEquals("Roll Back", two.button)
    assertEquals("a.md, b.md and c.md go back", folderRollBackQuestion("docs", listOf("a.md", "b.md", "c.md"), emptyList(), false).body.substringBefore(" to the last"))
    assertEquals("a.md, b.md, c.md and 4 more go back", folderRollBackQuestion("docs", listOf("a.md", "b.md", "c.md", "d", "e", "f", "g"), emptyList(), false).body.substringBefore(" to the last"))
    assertEquals("Roll back 1 file of docs?", folderRollBackQuestion("docs", listOf("a.md"), emptyList(), false).title)
    val staged = folderRollBackQuestion("docs", listOf("docs/a.md"), listOf("docs/staged.md"), busy = true).body
    assertTrue(staged.endsWith("New files stay as they are. Stay as they are: staged.md. An agent is working in this folder."), staged)
    assertEquals("Rolled back 5 files of docs.", folderRolledLine("docs", 5, emptyList()))
    assertEquals("Rolled back 1 file of docs.", folderRolledLine("docs", 1, emptyList()))
    assertEquals("Rolled back 4 files of docs. plan.md changed while the question was open, so j3 left it.", folderRolledLine("docs", 4, listOf("docs/plan.md")))
    assertEquals("Rolled back 3 files of docs. a.md and b.md changed while the question was open, so j3 left them.", folderRolledLine("docs", 3, listOf("docs/a.md", "docs/b.md")))
  }

  @Test
  fun `issue 46 - the line after Undo of a folder's roll back names what it could not put back`() {
    assertEquals("Put back the changes of 3 files of docs.", undoneLine("docs", 3, emptyList()))
    assertEquals("Put back 2 of 3 files of docs. j3 could not put back a.md: they changed since.", undoneLine("docs", 3, listOf("docs/a.md")))
  }

  @Test
  fun `Codex on issue 46 - a roll back that stopped half-way says how far it went`() {
    assertEquals("Rolled back 2 of 5 files of docs. Then it stopped: j3 could not keep a copy of c.md: nothing was done.",
                 folderRolledLine("docs", 2, emptyList(), stopped = "j3 could not keep a copy of c.md: nothing was done.", total = 5))
    // A file left before the stop is named too.
    assertEquals("Rolled back 1 of 5 files of docs. a.md changed while the question was open, so j3 left it. Then it stopped: j3 could not keep a copy of c.md: nothing was done.",
                 folderRolledLine("docs", 1, listOf("docs/a.md"), stopped = "j3 could not keep a copy of c.md: nothing was done.", total = 5))
  }
}
