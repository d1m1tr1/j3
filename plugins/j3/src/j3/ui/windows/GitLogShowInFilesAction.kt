package j3.ui.windows

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.VcsDataKeys
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.wm.ToolWindowManager
import j3.ui.right.FilesTab
import j3.workspace.J3Workspace

/** Use the new name after a rename. A deleted file can exist again in the current checkout. */
internal fun logFile(changes: Array<out Change>?): FilePath? {
  val change = changes?.singleOrNull() ?: return null
  val file = (change.afterRevision ?: change.beforeRevision)?.file ?: return null
  return file.takeUnless { it.isDirectory || it.isNonLocal }
}

/** Whether `Show in Files` is seen, and whether it can be pressed. In a menu only where it fits. The button over the changed files keeps its place and is grey. [onDisk] is asked for one file only. */
internal fun showInFiles(workspace: Boolean, inMenu: Boolean, file: FilePath?, onDisk: (FilePath) -> Boolean): Pair<Boolean, Boolean> {
  val shown = workspace && (file != null || !inMenu)
  return shown to (shown && file != null && onDisk(file))
}

internal class GitLogShowInFilesAction : DumbAwareAction(
  bottomWords("log.showInFiles"), bottomWords("log.showInFiles.description"), J3Icons.Locate,
) {
  override fun getActionUpdateThread() = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    val file = logFile(e.getData(VcsDataKeys.SELECTED_CHANGES))
    val (shown, enabled) = showInFiles(e.project?.let(J3Workspace::isWorkspace) == true, e.isFromContextMenu, file) { it.ioFile.isFile }
    e.presentation.isVisible = shown
    e.presentation.isEnabled = enabled
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project?.takeIf(J3Workspace::isWorkspace) ?: return
    val path = logFile(e.getData(VcsDataKeys.SELECTED_CHANGES))?.path ?: return
    val window = ToolWindowManager.getInstance(project).getToolWindow(J3Window.FILES.id) ?: return
    window.activate {
      if (!project.isDisposed && !window.isDisposed) {
        (window.contentManager.selectedContent?.component as? FilesTab)?.locate(path)
      }
    }
  }
}
