package j3.ui

import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.project.Project
import j3.ui.chat.ThreadVirtualFile

/** The id of the window with the thread list. */
private const val THREADS_WINDOW = "Threads"

/**
 * Rename Thread (board `ThreadName`, N1): the row that has the focus of the list, or else the thread in front, on its tab. In the menu of a
 * tab it is that tab's thread. Not in a file and not on the tab of one: there the key is the file's.
 */
internal class RenameThreadAction : J3WindowAction() {
  private fun fileOf(e: AnActionEvent): ThreadVirtualFile? = e.getData(CommonDataKeys.VIRTUAL_FILE) as? ThreadVirtualFile

  /** The row to rename when the event is of the list; null for any other place. */
  private fun rowOf(e: AnActionEvent): String? =
    e.project?.takeIf { e.getData(PlatformDataKeys.TOOL_WINDOW)?.id == THREADS_WINDOW }?.let { controller(e)?.focusedRow }

  /** The thread in front, for a press in the list with the focus on no row. */
  private fun frontOf(e: AnActionEvent): String? =
    fileOf(e)?.threadId ?: controller(e)?.takeIf { e.getData(PlatformDataKeys.TOOL_WINDOW)?.id == THREADS_WINDOW }?.visibleId()

  override fun here(e: AnActionEvent): Boolean = (rowOf(e) ?: frontOf(e)) != null

  override fun shown(e: AnActionEvent): Boolean = !ActionPlaces.isPopupPlace(e.place) || fileOf(e) != null

  override fun look(e: AnActionEvent) {
    // In a menu the row says what it is about; elsewhere the action needs its whole name.
    val menu = ActionPlaces.isPopupPlace(e.place)
    e.presentation.text = renameWord(if (menu) "rename.action" else "rename.action.full")
    e.presentation.icon = if (menu) MenuIcons.of("rename") else null
  }

  override fun perform(e: AnActionEvent, project: Project, controller: ThreadsController) {
    val row = rowOf(e)
    if (row != null) controller.renames.begin(row, RenamePlace.ROW)
    else frontOf(e)?.let { controller.renameOnTab(it, e.getData(EditorWindow.DATA_KEY)) }
  }

  override fun perform(project: Project, controller: ThreadsController) {}
}
