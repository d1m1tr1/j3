package j3.dev

import com.intellij.ide.ui.LafManager
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.UIUtil
import j3.J3Paths
import j3.agents.AgentDefinitions
import j3.sessions.ThreadSessions
import j3.ui.J3_DARK
import j3.ui.J3_LIGHT
import j3.ui.RenamePlace
import j3.ui.ThreadsController
import j3.ui.chat.ThreadFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent
import javax.swing.JFrame

private const val NAME = "Round the totals per order, not per line"
private const val LONG = "Round the totals per order and keep the exact line prices for the three tax rates"

/**
 * `rename-shots` (#99): the field for the name of a thread in the running app, light and dark, on its tab and in its row, by the action
 * and by keys as the user presses them: opened, typed over, empty, long, kept, left, and with its tab closed. Each picture is drawn by
 * [frame] as `rename-<theme>-<what>`. Two Replay threads that send nothing; [remember]ed for `dev-clean`.
 */
internal suspend fun renameShots(project: Project, remember: (String) -> Unit, frame: suspend (String) -> Unit): String {
  devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home"))?.let { return "not run: $it" }
  val store = ThreadSessions.getInstance().store
  val controller = project.service<ThreadsController>()
  val files = project.service<ThreadFiles>()
  val editors = FileEditorManager.getInstance(project)
  val said = ArrayList<String>()
  fun owner() = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
  fun title(id: String) = store.get(id)?.title
  suspend fun <T> ui(act: () -> T): T = withContext(Dispatchers.EDT) { act() }
  suspend fun press(code: Int, char: Char = KeyEvent.CHAR_UNDEFINED) = ui {
    val to = owner()
    if (to == null) said += "NO FOCUS for a key"
    else for (type in listOf(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED)) to.dispatchEvent(KeyEvent(to, type, System.currentTimeMillis(), 0, code, char))
  }
  suspend fun type(words: String) = ui {
    val to = owner() ?: return@ui
    for (c in words) to.dispatchEvent(KeyEvent(to, KeyEvent.KEY_TYPED, System.currentTimeMillis(), 0, KeyEvent.VK_UNDEFINED, c))
  }
  suspend fun rename() {
    ui {
      val action = ActionManager.getInstance().getAction("j3.RenameThread")
      ActionManager.getInstance().tryToExecute(action, null, owner(), null, true)
    }
    delay(900)
  }
  /** The fields that stand over the window: only one on a tab may be there, and none after its end. */
  suspend fun over() = ui { UIUtil.findComponentsOfType((WindowManager.getInstance().getFrame(project) as JFrame).layeredPane, JBTextField::class.java).count { it.parent === (WindowManager.getInstance().getFrame(project) as JFrame).layeredPane } }

  val one = store.create(J3Paths.workspace().toString(), AgentDefinitions.replay.id, null, NAME).id.also(remember)
  val two = store.create(J3Paths.workspace().toString(), AgentDefinitions.replay.id, null, "Plan the release").id.also(remember)
  store.append(one, j3.threads.TranscriptItem.UserMessage("dev-rename", NAME))
  store.update(one) { it.copy(firstPrompt = NAME, finishedAt = System.currentTimeMillis()) }
  // The menu of a tab begins with Rename and a line (N1).
  val actions = ActionManager.getInstance()
  val menu = (actions.getAction("EditorTabPopupMenu") as com.intellij.openapi.actionSystem.DefaultActionGroup).getChildren(actions).take(3)
  said += "tab menu: " + menu.joinToString { (it as? com.intellij.openapi.actionSystem.DefaultActionGroup)?.takeIf { group -> actions.getId(group) == "j3.ThreadTab" }?.getChildren(actions)?.joinToString("+", "[", "]") { child -> actions.getId(child) ?: "line" } ?: actions.getId(it) ?: "line" }
  val laf = LafManager.getInstance()
  val was = ui { laf.currentUIThemeLookAndFeel }
  try {
    for ((theme, name) in listOf(J3_LIGHT to "light", J3_DARK to "dark")) {
      ui { laf.setCurrentLookAndFeel(laf.installedThemes.first { it.id == theme }, false); laf.updateUI() }
      ui { editors.openFile(files.file(one), true); editors.openFile(files.file(two), true); editors.openFile(files.file(one), true) }
      delay(2_500)
      val before = ui { owner()?.javaClass?.simpleName }
      rename()
      said += "$name tab: over=${over()} picked=${ui { (owner() as? JBTextField)?.selectedText }}"
      frame("rename-$name-tab")
      type("Cart totals")
      frame("rename-$name-tab-typed")
      press(KeyEvent.VK_ENTER, '\n')
      delay(1_200)
      said += "enter: title=${title(one)} over=${over()} focus=$before>${ui { owner()?.javaClass?.simpleName }}"
      frame("rename-$name-tab-kept")
      rename()
      press(KeyEvent.VK_BACK_SPACE, '\b')
      frame("rename-$name-tab-empty")
      press(KeyEvent.VK_ESCAPE)
      delay(400)
      said += "esc: title=${title(one)} over=${over()} focus=${ui { owner()?.javaClass?.simpleName }}"
      // The list, on the row of the thread in front.
      ui { ToolWindowManager.getInstance(project).getToolWindow("Threads")?.activate(null, true) }
      delay(1_200)
      ui { controller.renames.begin(one, RenamePlace.ROW) }
      delay(900)
      frame("rename-$name-row")
      type(LONG)
      delay(400)
      frame("rename-$name-row-long")
      press(KeyEvent.VK_ESCAPE)
      delay(600)
      said += "row esc: title=${title(one)} open=${controller.renames.now.value} row=${ui { controller.focusedRow == one }}"
      // By the action, on the row that has the focus.
      rename()
      said += "row by key: ${controller.renames.now.value?.place} mine=${controller.renames.now.value?.threadId == one}"
      press(KeyEvent.VK_BACK_SPACE, '\b')
      delay(300)
      frame("rename-$name-row-empty")
      press(KeyEvent.VK_ENTER, '\n')
      delay(1_200)
      said += "row empty: title=${title(one)} front=${controller.visibleId() == one}"
      // The focus goes to another part of the window.
      ui { controller.renames.begin(one, RenamePlace.ROW) }
      delay(700)
      type("not this")
      ui { editors.openFile(files.file(one), true) }
      delay(1_200)
      said += "row left: title=${title(one)} open=${controller.renames.now.value}"
      rename()
      type("nor this")
      ui { editors.closeFile(files.file(one)) }
      delay(900)
      said += "tab closed: title=${title(one)} over=${over()} open=${controller.renames.now.value}"
    }
  }
  finally {
    ui { if (was != null) { laf.setCurrentLookAndFeel(was, false); laf.updateUI() } }
  }
  return said.joinToString(" | ")
}
