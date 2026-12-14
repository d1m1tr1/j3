package j3.dev

import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import j3.ui.right.FileAct
import j3.ui.right.FilesTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.nio.file.Path

/**
 * The refs of board `FilesGit` frame 4 in the dev repository [folder]: the branches `j3/paste-fix`, `origin/main` and
 * `origin/release-0.1` (by `update-ref`, no fetch) and the tags `v0.1.2` and, newer, `v0.1.3`. `dev-clean` removes the
 * dev repository with them. Only ever the dev repository.
 */
internal fun boardRefs(folder: Path) {
  val identity = listOf("-c", "user.name=j3", "-c", "user.email=j3@example.invalid")
  for (args in listOf(
    listOf("update-ref", "refs/heads/j3/paste-fix", "HEAD"), listOf("update-ref", "refs/remotes/origin/main", "HEAD"),
    listOf("update-ref", "refs/remotes/origin/release-0.1", "HEAD"),
    // v0.1.2 a day older than v0.1.3, so that the tags stand newest first as on the board.
    identity + listOf("tag", "-f", "-a", "v0.1.2", "-m", "v0.1.2"), identity + listOf("tag", "-f", "-a", "v0.1.3", "-m", "v0.1.3"),
  )) {
    val builder = ProcessBuilder(listOf("git") + args).directory(folder.toFile()).redirectErrorStream(true)
    if ("v0.1.2" in args) builder.environment()["GIT_COMMITTER_DATE"] = java.time.Instant.now().minusSeconds(86_400).toString()
    builder.start().waitFor()
  }
}

/**
 * `files-git` (issue #46, board `FilesGit`): the tree of the board in the dev repository with a changed `feed.go`
 * and a new `docs/plan.md`, drawn in J3 Light and J3 Dark: frame 1 (the menu of a tracked file), 2 (of a new file), 3
 * (of a folder), 4 (the picker of Compare with Branch…, then the diff against `main`) and 5 (Changes after Commit
 * File…). Pictures `dev-frame-files-git-<n>-<theme>.png`. The line says each menu's rows, as `files-shots` does.
 * Nothing is committed, added or rolled back.
 */
internal suspend fun filesGit(project: Project, start: suspend () -> String, filesTab: suspend () -> FilesTab?, frame: suspend (String) -> Unit): String {
  val folder = Path.of(start())
  withContext(Dispatchers.IO) { boardChanges(folder) }
  j3.changes.FolderAsks.getInstance().ask(folder.toString(), j3.changes.AskWhy.J3_WROTE)
  withContext(Dispatchers.EDT) { ToolWindowManager.getInstance(project).getToolWindow("Files")?.show() }
  delay(4000)
  val tab = filesTab() ?: return "no window"
  suspend fun <T> ui(block: () -> T): T = withContext(Dispatchers.EDT) { block() }
  fun closePopups() { repeat(3) { com.intellij.openapi.ui.popup.StackingPopupDispatcher.getInstance().closeActivePopup() } }
  val said = ArrayList<String>()
  inBothThemes { theme ->
    for ((n, path, folderRow) in listOf(Triple(1, "internal/pricing/feed.go", false), Triple(2, "docs/plan.md", false), Triple(3, "docs", true))) {
      ui { tab.placeForDev(open = listOf("internal/pricing", "docs"), picked = path, top = null) }
      delay(600)
      val rows = ui { tab.menuForDev(path, folder = folderRow, sub = null) }
      delay(900)
      val drawn = ui { drawWithPopups(project, "files-git-$n-$theme") }
      if (theme == "light") said += "frame$n=$rows windows=$drawn"
      ui { closePopups() }
      delay(400)
    }
    // Frame 4: the picker, as the entry opens it, then the diff that a pick of `main` opens.
    ui { tab.actForDev(FileAct.COMPARE_BRANCH, "internal/pricing/feed.go") }
    delay(2500)
    val picker = ui { drawWithPopups(project, "files-git-4-$theme") }
    if (theme == "light") said += "picker-windows=$picker"
    ui { closePopups() }
    delay(400)
    ui { tab.compareDiffForDev("internal/pricing/feed.go", "refs/heads/main") }
    delay(2500)
    frame("files-git-4diff-$theme")
    if (theme == "light") said += "diff-tabs=${ui { com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).openFiles.map { it.name } }}"
    // Frame 5: Commit File… opens Changes with the file alone and the focus in the message box.
    ui { tab.actForDev(FileAct.COMMIT, "internal/pricing/feed.go") }
    // Uncommitted is read after the scope changes: the picture waits for the list.
    delay(8000)
    frame("files-git-5-$theme")
    if (theme == "light") said += "changes=${ui { com.intellij.util.ui.UIUtil.findComponentOfType(ToolWindowManager.getInstance(project).getToolWindow("Changes")?.component, j3.ui.right.ChangesTab::class.java)?.describeFilter() }}"
  }
  return said.joinToString(" ")
}
