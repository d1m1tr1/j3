package j3.dev

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import j3.sessions.ThreadSessions
import j3.threads.J3Thread
import j3.threads.TranscriptItem
import j3.ui.DropDev
import j3.ui.ThreadsController
import j3.ui.chat.ComposerDev
import j3.ui.chat.Drafts
import j3.ui.droppedPaths
import j3.ui.right.FilesTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path

/**
 * `drop-shots`: the targets of a drag (issue #34) as they look while files are over them, in J3 Light and J3 Dark
 * (`dev-frame-drop-<box|row|folder>-<theme>.png`). Then the rows of Files are taken as a drag takes them, and go to a
 * thread's row and to a folder. The line says what each box and folder holds after. No pointer moves, nothing is sent
 * but the first message of the two Replay threads.
 */
internal suspend fun dropShots(project: Project, thread: suspend (String) -> J3Thread, filesTab: suspend () -> FilesTab?, frame: suspend (String) -> Unit): String {
  suspend fun <T> ui(block: () -> T): T = withContext(Dispatchers.EDT) { block() }
  val sessions = ThreadSessions.getInstance()
  val other = thread("Release notes for the feed")
  sessions.get(other.id).send("pwd")
  delay(2500)
  val front = thread("Feed skips the last row")
  val folder = Path.of(front.projectPath)
  withContext(Dispatchers.IO) { boardFiles(folder) }
  sessions.get(front.id).send("pwd")
  j3.changes.FolderAsks.getInstance().ask(folder.toString(), j3.changes.AskWhy.J3_WROTE)
  // The first message named them after itself.
  withContext(Dispatchers.IO) {
    sessions.store.update(other.id) { it.copy(title = "Release notes for the feed") }
    sessions.store.update(front.id) { it.copy(title = "Feed skips the last row") }
  }
  for (window in listOf("Threads", "Files")) ui { ToolWindowManager.getInstance(project).getToolWindow(window)?.show() }
  delay(4000)
  val tab = filesTab() ?: return "no window"
  ui { tab.placeForDev(open = listOf("internal/pricing", "docs"), picked = "internal/pricing/feed.go", top = null) }
  try {
    inBothThemes { theme ->
      for ((name, shown) in listOf("box" to "box:${front.id}", "row" to "row:${other.id}")) {
        // The thread list and Files stand in one place: the one with the target is in front.
        ui { ToolWindowManager.getInstance(project).getToolWindow(if (name == "row") "Threads" else "Files")?.show() }
        DropDev.shown.value = shown
        delay(900)
        frame("drop-$name-$theme")
      }
      DropDev.shown.value = null
      ui { ToolWindowManager.getInstance(project).getToolWindow("Files")?.show() }
      delay(900)
      ui { tab.dropForDev("docs") }
      delay(700)
      frame("drop-folder-$theme")
      ui { tab.dropForDev(null) }
    }
  }
  finally {
    DropDev.shown.value = null
  }
  val outside = withContext(Dispatchers.IO) { Files.writeString(Files.createTempDirectory("j3-drop").resolve("notes.txt"), "from another app\n") }
  // As a drag of Files gives them: a folder, a file, and beside them one of another app.
  val rows = ui { tab.dragForDev(listOf("docs", "internal/pricing/feed.go")) } ?: return "no drag"
  val messages = { sessions.store.transcript(other.id).count { it is TranscriptItem.UserMessage } }
  val before = messages()
  ui { project.service<ThreadsController>().actions.drop(other.id, droppedPaths(rows).plusElement(outside)) }
  delay(3000)
  frame("drop-after")
  val box = "draft='${Drafts().read(other.id)}' chips=${ComposerDev.chips[other.id]} sent=${messages() - before}"
  ui { tab.dragForDev(listOf("LICENSE")) }
  val same = ui { tab.dropForDev("docs", tab.dragForDev(listOf("LICENSE"))) }
  delay(1500)
  ui { tab.dropForDev("docs", tab.dragForDev(listOf("LICENSE"))) }
  delay(1500)
  ui { tab.dropForDev(null) }
  val docs = withContext(Dispatchers.IO) { Files.list(folder.resolve("docs")).use { all -> all.map { it.fileName.toString() }.sorted().toList() } }
  val typed = terminalDrop(project, other.id, listOf(folder.resolve("docs/screen.png"), Path.of("/tmp/it's a file")), frame)
  return "$box drop=$same docs=$docs original=${Files.exists(folder.resolve("LICENSE"))} $typed"
}

/** Opens a terminal of the thread [id], draws it as a target, types [paths] there as a drop does, and says what it shows. */
private suspend fun terminalDrop(project: Project, id: String, paths: List<Path>, frame: suspend (String) -> Unit): String {
  val opened = kotlinx.coroutines.CompletableDeferred<j3.ui.panel.TerminalEntry<j3.ui.panel.RunningTerminal>?>()
  withContext(Dispatchers.EDT) {
    ToolWindowManager.getInstance(project).getToolWindow(j3.ui.windows.J3Window.TERMINAL.id)?.show()
    project.service<j3.ui.panel.ThreadTerminals>().open(id) { opened.complete(it) }
  }
  val widget = opened.await()?.widget?.widget ?: return "terminal=none"
  delay(5000)
  return withContext(Dispatchers.EDT) {
    val jedi = com.intellij.terminal.JBTerminalWidget.asJediTermWidget(widget) ?: return@withContext "terminal=other"
    val ring = jedi.terminalPanel.getClientProperty(j3.ui.panel.DropRing::class.java) as? j3.ui.panel.DropRing
    inBothThemes { theme ->
      ring?.show(true)
      delay(600)
      frame("drop-terminal-$theme")
      ring?.show(false)
    }
    var refused = 0
    val done = j3.ui.panel.typePaths(jedi, paths) { refused++ }
    val bad = j3.ui.panel.typePaths(jedi, listOf(Path.of("/tmp/a\nrm"))) { refused++ }
    // Behind an open quote nothing is typed. The keys go to the widget, as the user's do: the line is read off them.
    val panel = jedi.terminalPanel
    for (c in " \"") for (id in listOf(java.awt.event.KeyEvent.KEY_PRESSED, java.awt.event.KeyEvent.KEY_TYPED)) {
      val code = if (id == java.awt.event.KeyEvent.KEY_TYPED) java.awt.event.KeyEvent.VK_UNDEFINED else java.awt.event.KeyEvent.getExtendedKeyCodeForChar(c.code)
      panel.dispatchEvent(java.awt.event.KeyEvent(panel, id, System.currentTimeMillis(), 0, code, c))
    }
    delay(1500)
    val quoted = j3.ui.panel.typePaths(jedi, paths) { refused++ }
    delay(1500)
    "typed=$done bad=$bad quoted=$quoted refused=$refused shows=${jedi.text.trim().lines().takeLast(2)}"
  }
}
