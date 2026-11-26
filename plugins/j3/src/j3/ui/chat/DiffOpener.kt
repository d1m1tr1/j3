package j3.ui.chat

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import j3.agents.FileDiff

/**
 * Opens one edit made by an agent in the platform's diff viewer: the file as the agent found it on the left, as the
 * agent left it on the right. This is that single edit, not the file's whole change since the thread started.
 */
fun openDiff(project: Project, diff: FileDiff) {
  ApplicationManager.getApplication().invokeLater {
    if (project.isDisposed) return@invokeLater
    val name = diff.path.substringAfterLast('/')
    val type = FileTypeManager.getInstance().getFileTypeByFileName(name)
    val contents = DiffContentFactory.getInstance()
    val request = SimpleDiffRequest(
      name,
      contents.create(diff.before ?: "", type),
      contents.create(diff.after, type),
      if (diff.before == null) "New file" else "Before",
      "After",
    )
    DiffManager.getInstance().showDiff(project, request)
  }
}
