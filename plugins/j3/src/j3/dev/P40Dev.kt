package j3.dev

import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import j3.ui.right.FilesTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path

/** The tree of the board `Files` (part 40), as files of [folder]: written and committed before the thread starts. */
internal fun boardFiles(folder: Path) {
  val files = listOf(
    "cmd/main.go", "internal/pricing/book.go", "internal/pricing/feed.go", "internal/pricing/feed_test.go", "internal/pricing/Feed.kt",
    "docs/screen.png", "web/index.html", ".gitignore", "Dockerfile", "config.json", "deploy.yml", "schema.sql", "build.sh", "LICENSE",
  )
  for (name in files) {
    val file = folder.resolve(name)
    Files.createDirectories(file.parent)
    Files.writeString(file, if (name == ".gitignore") ".claude/\n" else "$name\n")
  }
  Files.createDirectories(folder.resolve(".claude"))
  Files.writeString(folder.resolve(".claude/settings.json"), "{}\n")
  for (args in listOf(listOf("add", "-A"), listOf("-c", "user.name=j3", "-c", "user.email=j3@example.invalid", "commit", "-q", "-m", "board files"))) {
    ProcessBuilder(listOf("git") + args).directory(folder.toFile()).redirectErrorStream(true).start().waitFor()
  }
}

/** What the thread changes after its start: a file that is modified, and two that are added. */
internal fun boardChanges(folder: Path) {
  Files.writeString(folder.resolve("internal/pricing/feed.go"), "package pricing\n// changed\n")
  Files.writeString(folder.resolve("internal/pricing/book_test.go"), "package pricing\n")
  Files.writeString(folder.resolve("docs/plan.md"), "# Plan\n")
}

/**
 * `files-shots` (part 40, board `Files`): the tree of the board in the dev repository, drawn in J3 Light and J3 Dark
 * (`dev-frame-files-<scene>-<light|dark>.png`): `tree` with a picked row, a row under the pointer and tests, the
 * focus in the tree; `nofocus` the same with the focus in the tab; `new` the menu of a file with `New` open; `paths`
 * with `Copy Path` open; `folder` the menu of a folder; `narrow` the panel 240 wide; `large` the app at 120 %;
 * `trash` the question before the Trash of `docs` and `rollback` the question before Roll Back of `feed.go`, each
 * closed with Cancel, so nothing is moved or put back; `rename` the field of Rename beside a file that was cut, and
 * `taken` the same with a name that is taken.
 * [start] makes the thread on the dev repository after [boardFiles] and sends it one turn. Says the rows of the menus.
 */
internal suspend fun filesShots(project: Project, start: suspend () -> String, filesTab: suspend () -> FilesTab?, frame: suspend (String) -> Unit): String {
  val folder = Path.of(start())
  withContext(Dispatchers.IO) { boardChanges(folder) }
  j3.changes.FolderAsks.getInstance().ask(folder.toString(), j3.changes.AskWhy.J3_WROTE)
  withContext(Dispatchers.EDT) { ToolWindowManager.getInstance(project).getToolWindow("Files")?.show() }
  delay(4000)
  val tab = filesTab() ?: return "no window"
  suspend fun <T> ui(block: () -> T): T = withContext(Dispatchers.EDT) { block() }
  val said = ArrayList<String>()
  fun closePopups() { repeat(3) { com.intellij.openapi.ui.popup.StackingPopupDispatcher.getInstance().closeActivePopup() } }
  suspend fun scene() {
    ui { tab.placeForDev(open = listOf("internal/pricing", "docs"), picked = "internal/pricing/feed.go", top = null) }
    delay(600)
  }
  val window = ui { ToolWindowManager.getInstance(project).getToolWindow("Files") as? com.intellij.openapi.wm.ex.ToolWindowEx }
  val width = ui { tab.width }
  inBothThemes { theme ->
    scene()
    ui { tab.focusForDev(true) }
    delay(400)
    ui { tab.hoverForDev("web") }
    delay(800)
    frame("files-tree-$theme")
    ui { tab.focusForDev(false) }
    delay(600)
    frame("files-nofocus-$theme")
    ui { tab.focusForDev(true) }
    for ((name, path, sub) in listOf(Triple("new", "internal/pricing/feed.go", "New"), Triple("paths", "internal/pricing/feed.go", "Copy Path"), Triple("folder", "docs", null))) {
      val rows = ui { tab.menuForDev(path, folder = name == "folder", sub = sub) }
      delay(900)
      if (theme == "light") said += "$name=$rows"
      if (theme == "light") said += "$name-windows=${ui { drawWithPopups(project, "files-$name-$theme") }}" else ui { drawWithPopups(project, "files-$name-$theme") }
      ui { closePopups() }
      delay(400)
    }
    ui { window?.stretchWidth(240 - tab.width) }
    delay(900)
    frame("files-narrow-$theme")
    ui { window?.stretchWidth(width - tab.width) }
    delay(500)
    // Frame 3 and the question of Roll Back: shown with no wait and closed with Cancel. Nothing acts on them.
    for ((name, act, path) in listOf(Triple("trash", j3.ui.right.FileAct.TRASH, "docs"), Triple("rollback", j3.ui.right.FileAct.ROLL_BACK, "internal/pricing/feed.go"))) {
      scene()
      val asked = withContext(Dispatchers.EDT) { tab.questionForDev(act, path, folder = name == "trash") }
      delay(900)
      val drawn = ui { drawWithPopups(project, "files-$name-$theme") }
      if (theme == "light") said += "$name=${asked?.title} $name-windows=$drawn"
      ui { asked?.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE) }
      delay(400)
    }
    // Frame 4: the field of Rename with the part before the ending picked, then with a taken name, beside a file that was cut.
    scene()
    ui { tab.cutForDev("internal/pricing/book.go") }
    val picked = ui { tab.renameForDev("internal/pricing/feed.go", typed = null) }
    delay(700)
    frame("files-rename-$theme")
    val taken = ui { tab.renameForDev("internal/pricing/feed.go", typed = "feed_test.go") }
    delay(700)
    frame("files-taken-$theme")
    if (theme == "light") said += "rename=[$picked] taken=[$taken]"
    ui {
      tab.endRenameForDev()
      tab.cutForDev(null)
    }
    delay(400)
  }
  // Open, as its entry does: the row is looked at again, then the tab opens.
  ui { tab.actForDev(j3.ui.right.FileAct.OPEN, "internal/pricing/book.go") }
  delay(2000)
  said += "open=${ui { com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).openFiles.map { it.name } }}"
  // Show Changes and History of a changed file, as their entries do.
  val changed = ui { tab.actForDev(j3.ui.right.FileAct.CHANGES, "internal/pricing/feed.go") }
  delay(2500)
  val changes = ui {
    val window = ToolWindowManager.getInstance(project).getToolWindow("Changes")
    val changesTab = window?.component?.let { com.intellij.util.ui.UIUtil.findComponentOfType(it, j3.ui.right.ChangesTab::class.java) }
    "visible=${window?.isVisible} tabs=${com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).openFiles.map { it.name }} rows=${changesTab?.describeRows()}"
  }
  // The Git log of a new repository is read a while after it is attached: asked again for up to 40 s.
  var history = false
  var waited = 0
  while (waited < 40) {
    history = ui { tab.actForDev(j3.ui.right.FileAct.HISTORY, "internal/pricing/feed.go") }
    delay(2000)
    waited += 2
    if (ui { ToolWindowManager.getInstance(project).getToolWindow(com.intellij.openapi.wm.ToolWindowId.VCS)?.isVisible == true }) break
  }
  delay(1500)
  val log = ui {
    val window = ToolWindowManager.getInstance(project).getToolWindow(com.intellij.openapi.wm.ToolWindowId.VCS)
    "visible=${window?.isVisible} contents=${window?.contentManager?.contents?.map { it.displayName }} line='${tab.describe().substringAfter("status=")}'"
  }
  ui { drawWithPopups(project, "files-history") }
  said += "changes=[$changed $changes] history=[$history after ${waited}s $log]"
  // The app at 120 %: rows, marks and grounds still fit.
  val settings = com.intellij.ide.ui.UISettings.getInstance()
  val scale = settings.ideScale
  try {
    ui { settings.ideScale = 1.2f; settings.fireUISettingsChanged() }
    delay(3000)
    scene()
    frame("files-large")
  }
  finally {
    ui { settings.ideScale = scale; settings.fireUISettingsChanged() }
  }
  return "widths=$width->240 ${said.joinToString(" ")} tab=[${ui { tab.describe() }}]"
}

/**
 * Draws the window of [project] with every other window of the app that is on screen and smaller than it, each where
 * it stands: the menus of Files, whatever their owner is. Writes `dev-frame-<name>.png`. Says what it drew.
 */
internal fun drawWithPopups(project: Project, name: String): String {
  val frame = com.intellij.openapi.wm.WindowManager.getInstance().getFrame(project) ?: return "no frame"
  val others = java.awt.Window.getWindows().filter { it !== frame && it.isShowing && it.width < frame.width && it.height < frame.height && it.width > 0 }
  val box = others.fold(java.awt.Rectangle(frame.x, frame.y, frame.width, frame.height)) { acc, w -> acc.union(w.bounds) }
  val image = java.awt.image.BufferedImage(box.width, box.height, java.awt.image.BufferedImage.TYPE_INT_RGB)
  val g = image.createGraphics()
  g.translate(frame.x - box.x, frame.y - box.y)
  frame.paint(g)
  for (w in others) {
    val at = g.create(w.x - frame.x, w.y - frame.y, w.width, w.height)
    w.paint(at)
    at.dispose()
  }
  g.dispose()
  javax.imageio.ImageIO.write(image, "png", j3.J3Paths.home().resolve("dev-frame-$name.png").toFile())
  return others.map { "${it.javaClass.simpleName}@${it.x - frame.x},${it.y - frame.y} ${it.width}x${it.height}" }.toString()
}
