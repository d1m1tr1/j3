package j3

import com.agentclientprotocol.model.ToolCallContent
import com.agentclientprotocol.model.ToolCallLocation
import j3.agents.acp.toolDiff
import j3.agents.acp.toolPaths
import j3.agents.customAgentProblem
import j3.projects.Broad
import j3.projects.J3Projects
import j3.projects.broadFolder
import j3.projects.homeAsTilde
import j3.settings.resolvedFolder
import j3.settings.rootProblem
import j3.settings.worktreeFolderProblem
import j3.threads.ThreadStore
import j3.threads.TurnDocument
import j3.threads.documentPaths
import j3.ui.chat.shownPath
import j3.ui.right.FileAct
import j3.ui.right.copiedPath
import j3.ui.right.relativeInFolder
import j3.ui.right.rootRow
import j3.worktrees.CleanupCause
import j3.worktrees.MadeWorktree
import j3.worktrees.WorktreeCleanup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

private const val SHOP = "C:/Users/test/work/shop"
private const val SHOP_NATIVE = "C:\\Users\\test\\work\\shop"
private const val HOME = "C:/Users/test"

/** Where paths come into j3 and where they are read, with Windows given as the system: these run on any system. */
class WindowsPathsTest {
  @Test
  fun `a project has one path however it is written`() {
    for (path in listOf(SHOP_NATIVE, "c:/Users/test/work/shop/", "$SHOP/../shop")) assertEquals(SHOP, J3Projects.normalise(path, windows = true))
  }

  @Test
  fun `projects written with backslashes are read in the form of j3 and each once`(@TempDir dir: Path) = withHome(dir.toString()) {
    val file = dir.resolve("projects.json")
    Files.writeString(file, """["C:\\Users\\test\\work\\shop","C:/Users/test/work/shop","D:\\"]""")
    val projects = J3Projects(file, windows = true)
    assertEquals(listOf(SHOP, "D:/"), projects.list())
    assertEquals(false, projects.add(SHOP_NATIVE))
    projects.remove(SHOP_NATIVE)
    assertEquals(listOf("D:/"), projects.list())
  }

  @Test
  fun `a share of an older list is there once, also with its last slash`(@TempDir dir: Path) = withHome(dir.toString()) {
    val file = dir.resolve("projects.json")
    Files.writeString(file, """["\\\\server\\share\\"]""")
    val projects = J3Projects(file, windows = true)
    assertEquals(listOf("//server/share"), projects.list())
    projects.remove("\\\\server\\share")
    assertEquals(emptyList<String>(), projects.list())
  }

  @Test
  fun `a thread keeps its project in the form of j3`() = withTempHome {
    val made = ThreadStore(windows = true).create(SHOP_NATIVE, "claude", null, "T")
    assertEquals(SHOP, made.projectPath)
    assertEquals(SHOP, ThreadStore(windows = true).get(made.id)?.projectPath)
  }

  @Test
  fun `a thread that was written with backslashes is read in the form of j3`() = withTempHome {
    val old = ThreadStore(windows = false)
    val id = old.create(SHOP_NATIVE, "claude", null, "T").id
    old.update(id) { it.copy(worktreePath = "C:\\Users\\test\\.j3\\worktrees\\shop\\fix") }
    val store = ThreadStore(windows = true)
    assertEquals(SHOP, store.get(id)?.projectPath)
    assertEquals("C:/Users/test/.j3/worktrees/shop/fix", store.get(id)?.worktreePath)
    // A later change puts a worktree given with backslashes into the form too.
    assertEquals("C:/w/a", store.update(id) { it.copy(worktreePath = "C:\\w\\a") }.worktreePath)
    assertEquals("C:/w/a", ThreadStore(windows = true).get(id)?.worktreePath)
  }

  @Test
  fun `a thread of another system keeps a backslash in its path`() = withTempHome {
    val id = ThreadStore(windows = false).create("/work/a\\b", "claude", null, "T").id
    assertEquals("/work/a\\b", ThreadStore(windows = false).get(id)?.projectPath)
  }

  @Test
  fun `files an agent names are in the form of j3`() {
    val diff = ToolCallContent.Diff("$SHOP_NATIVE\\src\\a.kt", "new", "old")
    assertEquals(listOf("$SHOP/src/a.kt"), toolPaths(listOf(ToolCallLocation("$SHOP/src/a.kt")), listOf(diff), windows = true))
    assertEquals("$SHOP/src/a.kt", toolDiff(listOf(diff), windows = true)?.path)
    assertEquals(listOf("/w/a\\b"), toolPaths(listOf(ToolCallLocation("/w/a\\b")), null, windows = false))
  }

  @Test
  fun `a drive, the home and the folders above it are too large for a project`() {
    assertEquals(Broad.ROOT, broadFolder("C:\\", HOME, windows = true))
    assertEquals(Broad.VOLUME, broadFolder("D:/", HOME, windows = true))
    assertEquals(Broad.HOME, broadFolder("C:\\Users\\test", "C:\\Users\\test", windows = true))
    assertEquals(Broad.ABOVE_HOME, broadFolder("C:/Users", HOME, windows = true))
    assertNull(broadFolder(SHOP_NATIVE, HOME, windows = true))
  }

  @Test
  fun `a step names a file from the folder of its thread`() {
    assertEquals("src/a.kt", shownPath("$SHOP/src/a.kt", SHOP, HOME, windows = true))
    assertEquals("src/a.kt", shownPath("$SHOP_NATIVE\\src\\a.kt", SHOP, HOME, windows = true))
    assertEquals("src/a.kt", shownPath("src/a.kt", SHOP, HOME, windows = true))
    assertEquals("~/notes.md", shownPath("$HOME/notes.md", SHOP, HOME, windows = true))
    assertEquals("D:/notes.md", shownPath("D:/x/../notes.md", SHOP, HOME, windows = true))
    assertEquals("C:/notes.md", shownPath("C:/notes.md", "C:/", "C:/", windows = true))
  }

  @Test
  fun `a path is found below its folder`() {
    assertEquals("src/a.kt", relativeInFolder("$SHOP/src/a.kt", SHOP, windows = true))
    assertEquals("src/a.kt", relativeInFolder("src/a.kt", SHOP, windows = true))
    assertNull(relativeInFolder("C:/Users/test/work/other/a.kt", SHOP, windows = true))
    val documents = listOf(TurnDocument("$SHOP/docs/a.md", "A", 1), TurnDocument("docs/b.md", "B", 1), TurnDocument("../c.md", "C", 1))
    assertEquals(setOf("docs/a.md", "docs/b.md"), documentPaths(documents, SHOP, windows = true))
  }

  @Test
  fun `the folder for worktrees is a whole Windows path`() {
    for (path in listOf("D:\\trees", "D:/trees", "~/trees", "~\\trees", "\\\\server\\share\\trees")) assertNull(rootProblem(path, windows = true), path)
    assertEquals("Give the whole path of a folder, or one that starts with ~/.", rootProblem("/trees", windows = true))
    assertNull(worktreeFolderProblem("D:\\trees", HOME, listOf(SHOP), windows = true) { it == "D:/trees" })
    assertEquals("$SHOP_NATIVE\\trees is inside the repository $SHOP_NATIVE. Worktrees are made outside every project.",
                 worktreeFolderProblem("~\\work\\shop\\trees", HOME, listOf(SHOP_NATIVE), windows = true) { true })
    assertEquals("D:/real/trees/new", resolvedFolder("d:\\link\\trees\\new", windows = true) { if (it == "D:/link") "D:\\real" else null })
    assertEquals("D:/a/b", resolvedFolder("D:/a/b", windows = true) { null })
  }

  @Test
  fun `the user reads full paths with backslashes`() {
    assertEquals("~\\work\\shop", homeAsTilde(SHOP, HOME, windows = true))
    assertEquals("D:\\work", homeAsTilde("D:/work", HOME, windows = true))
    assertEquals("~\\work\\shop", rootRow("shop", SHOP, HOME, windows = true).path)
    assertEquals("~\\work\\shop", j3.ui.panel.shortPath(SHOP, HOME, windows = true))
    assertEquals("~\\.local\\bin\\claude.exe", j3.settings.shortPath("C:\\Users\\test\\.local\\bin\\claude.exe", "C:\\Users\\test", windows = true))
    assertEquals("C:\\Program Files\\x.exe", j3.settings.shortPath("C:\\Program Files\\x.exe", HOME, windows = true))
  }

  @Test
  fun `a copied path is one that Windows takes, and one inside the folder is git's`() {
    assertEquals("$SHOP_NATIVE\\src\\a.kt", copiedPath(FileAct.PATH_WHOLE, SHOP, "src/a.kt", windows = true))
    assertEquals("C:\\", copiedPath(FileAct.PATH_WHOLE, "C:/", "", windows = true))
    assertEquals("src/a.kt", copiedPath(FileAct.PATH_INSIDE, SHOP, "src/a.kt", windows = true))
    assertEquals("shop", copiedPath(FileAct.PATH_NAME, SHOP, "", windows = true))
  }

  @Test
  fun `a worktree with a whole Windows path can be cleaned up`() {
    fun made(path: String) = MadeWorktree("t", "T", SHOP, path, "j3/fix", CleanupCause.DELETED)
    assertNull(WorktreeCleanup.recordReason(made("$HOME/.j3/worktrees/shop/fix"), emptyList(), emptyList(), windows = true))
    assertEquals("Its path is not a whole path.", WorktreeCleanup.recordReason(made("worktrees/fix"), emptyList(), emptyList(), windows = true))
    assertEquals("It lies in the project $SHOP_NATIVE.", WorktreeCleanup.recordReason(made("$SHOP/fix"), emptyList(), emptyList(), windows = true))
  }

  @Test
  fun `a project at the root of a system without drives keeps its documents`() {
    assertEquals(setOf("docs/a.md"), documentPaths(listOf(TurnDocument("/docs/a.md", "T", 1), TurnDocument("docs/a.md", "T", 1)), "/", windows = false))
  }

  @Test
  fun `the program of an agent of the user is whole with its drive and never from the folder of a thread`() {
    for (whole in listOf("C:\\tools\\agent.exe", "C:/tools/agent.exe")) assertNull(customAgentProblem("X", listOf(whole), windows = true), whole)
    for (part in listOf("tools\\agent.exe", ".\\agent.exe", "/tools/agent.exe", "C:agent.exe")) {
      assertEquals(
        "Give the program by its name or with its full path: $part would be looked for in each thread's folder.",
        customAgentProblem("X", listOf(part), windows = true),
      )
    }
  }
}
