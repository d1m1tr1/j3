package j3.dev

import j3.ui.kit.KitColor
import j3.ui.kit.KitSwing
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.WindowManager
import j3.J3Paths
import j3.ui.right.ChangeScope
import j3.ui.right.scopeLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.image.BufferedImage
import javax.imageio.ImageIO

/**
 * The popups that list actions, each shown in the window of the dev app as [j3.ui.selectPopup] makes it, drawn and
 * closed again. The rows are samples with the words of the real lists; the project filter is the real one. Nothing
 * a row stands for is run.
 */
internal object PopupStates {
  private class Sample(val name: String, val title: String?, val multi: Boolean = false, val showDisabled: Boolean = false, val group: () -> ActionGroup)

  private fun act(text: String, enabled: Boolean = true, description: String? = null) = object : DumbAwareAction(text, description, null) {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun update(e: AnActionEvent) {
      e.presentation.isEnabled = enabled
    }

    override fun actionPerformed(e: AnActionEvent) {}
  }

  private fun tick(text: String, on: Boolean) = object : DumbAwareToggleAction(text) {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun isSelected(e: AnActionEvent) = on
    override fun setSelected(e: AnActionEvent, state: Boolean) {}
  }

  private fun group(vararg actions: com.intellij.openapi.actionSystem.AnAction) = DefaultActionGroup(*actions)

  private fun samples(project: Project): List<Sample> {
    val scopes = { group(*ChangeScope.entries.map { tick(scopeLabel(it, "main"), it == ChangeScope.THIS_TURN) }.toTypedArray()) }
    return listOf(
      Sample("changes-scope", null, group = scopes),
      Sample("commit-in", null) { group(act("backend"), act("web"), act("libs/proto")) },
      Sample("commit-more", null) { group(*j3.ui.right.changesMore("j3/paste-fix", grouped = true, amend = false).map<_, com.intellij.openapi.actionSystem.AnAction> { if (it.key == null) com.intellij.openapi.actionSystem.Separator.getInstance() else if (it.checked != null) tick(it.label, it.checked) else act(it.label) }.toTypedArray()) },
      Sample("gitlog-repositories", "Repositories", multi = true, showDisabled = true) {
        group(act("sintick", enabled = false), tick("    backend  ·  main", true), tick("    web  ·  main", true), tick("        libs/proto", false), act("    libs/later  ·  not initialised", enabled = false))
      },
      Sample("diff-scope", null, group = scopes),
      Sample("diff-options", null, multi = true, showDisabled = true) {
        group(tick("Ignore Whitespace", true), com.intellij.openapi.actionSystem.Separator.getInstance(), tick("Collapse Unchanged Fragments", true), tick("Show Line Numbers", false),
              act("Synchronize Scrolling", enabled = false))
      },
      Sample("new-terminal-in", "New Terminal In") { group(act("sintick", description = "~/GolandProjects/sintick"), act("backend"), act("j3/paste-fix")) },
      Sample("project-filter", "Filter by Project") { j3.ui.projectFilterGroup(project.service<j3.ui.ThreadsController>()) },
      Sample("add-project", "Add Project") { group(*j3.projects.ADD_PROJECT_WAYS.map { act(it) }.toTypedArray()) },
      Sample("thread-row", null) {
        DefaultActionGroup().apply {
          add(act("Rename…")); add(act("Mark Unread")); add(act("Copy Branch Name")); addSeparator(); add(act("Settle")); add(act("Delete…"))
        }
      },
      Sample("title-branch", null, showDisabled = true) {
        DefaultActionGroup().apply {
          add(act("~/GolandProjects/sintick", enabled = false)); add(act("j3/paste-fix · from main", enabled = false)); addSeparator(); add(act(j3.ui.COPY_PATH)); add(act(j3.ui.SHOW_GIT_LOG))
        }
      },
      Sample("title-threads", null, showDisabled = true) { group(act("Waiting for you", enabled = false), act("Fix the paste of pictures   needs approval"), act("Bring staging in line   asks a question")) },
      Sample("top-bar-project", null) {
        DefaultActionGroup().apply {
          add(tick("sintick   3 threads", true)); add(tick("notes   1 thread", false)); addSeparator(); add(act("Add Project…"))
          add(DefaultActionGroup("Project Commands", true).apply { add(act("make dev")); add(act("make test")) })
          addSeparator(); add(act("About j3"))
        }
      },
    )
  }

  /**
   * Shows each popup in the window, draws it to `dev-popup-<name>.png`, and closes it. Returns the size of the sheet
   * `dev-states-popups.png`, what each popup listed (`*` a chosen row, `-` one that is off), and the row that the
   * list of a closed select opens at for End.
   */
  suspend fun draw(project: Project): Triple<String, List<String>, Int> {
    val pictures = ArrayList<BufferedImage>()
    val names = ArrayList<String>()
    val said = ArrayList<String>()
    for (sample in samples(project)) {
      val popup = withContext(Dispatchers.EDT) {
        val root = WindowManager.getInstance().getFrame(project)?.rootPane ?: return@withContext null
        j3.ui.selectPopup(sample.title, sample.group(), DataManager.getInstance().getDataContext(root), sample.showDisabled, sample.multi).also { it.showInCenterOf(root) }
      } ?: continue
      // The window of the popup is made and laid out by the platform: drawn when that is over.
      delay(400)
      withContext(Dispatchers.EDT) {
        val content = popup.content
        if (content.isShowing && content.width > 0 && content.height > 0) {
          // The last row as the pointer or the keys have it.
          val list = (popup as? com.intellij.ui.popup.list.ListPopupImpl)?.list
          list?.let { it.selectedIndex = it.model.size - 1 }
          val image = BufferedImage(content.width, content.height, BufferedImage.TYPE_INT_RGB)
          val graphics = image.createGraphics()
          graphics.color = KitSwing.color(KitColor.SurfaceFrame)
          graphics.fillRect(0, 0, image.width, image.height)
          content.paint(graphics)
          graphics.dispose()
          ImageIO.write(image, "png", J3Paths.home().resolve("dev-popup-${sample.name}.png").toFile())
          pictures += image
          names += "${sample.name} · ${content.width}x${content.height}"
          said += "${sample.name}=${j3.ui.popupRowsSaid(popup)}"
        }
        else said += "${sample.name}=not shown"
        popup.cancel()
      }
      delay(150)
    }
    // A closed select that was given End: its list opens at the last row, and is there once it is shown.
    val shown = withContext(Dispatchers.EDT) {
      val root = WindowManager.getInstance().getFrame(project)?.rootPane ?: return@withContext null
      j3.ui.NextOpening.next = j3.ui.OpenHow(j3.ui.ClosedKey.END, null)
      j3.ui.selectPopup(null, samples(project).first().group(), DataManager.getInstance().getDataContext(root)).also { it.showInCenterOf(root) }
    }
    delay(400)
    val atEnd = withContext(Dispatchers.EDT) {
      val at = (shown as? com.intellij.ui.popup.list.ListPopupImpl)?.list?.selectedIndex ?: -2
      shown?.cancel()
      at
    }
    val size = withContext(Dispatchers.EDT) {
      val sheet = StatesSheet.stack(pictures, names)
      ImageIO.write(sheet, "png", J3Paths.home().resolve("dev-states-popups.png").toFile())
      "${sheet.width}x${sheet.height}"
    }
    return Triple(size, said, atEnd)
  }
}
