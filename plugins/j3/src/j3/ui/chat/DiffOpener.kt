package j3.ui.chat

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import j3.agents.FileDiff
import j3.changes.FileChange
import j3.ui.panel.ThreadPanelController

/**
 * Shows the file of one edit made by an agent in the Changes tab of the right panel, for the thread [threadId] or,
 * with none given, the thread in front. The tab shows the file's whole change since the thread started. The path is
 * the agent's: a file outside the thread's folder is not shown.
 *
 * A thread with no project has no Changes tab. Its edit opens in a window, as that single edit: the text the agent
 * found on the left, the text it left on the right, neither of them a file.
 */
fun openDiff(project: Project, diff: FileDiff, threadId: String? = null) {
  project.service<ThreadPanelController>().showChange(threadId, diff.path) { openEdit(project, diff, threadId) }
}

/** Shows one of a thread's changes in the Changes tab of the right panel. [change] is one of that thread's own list. */
fun openChange(project: Project, threadId: String, change: FileChange) {
  project.service<ThreadPanelController>().showChange(threadId, change.path) {}
}

private fun openEdit(project: Project, diff: FileDiff, threadId: String?) {
  ApplicationManager.getApplication().invokeLater {
    if (project.isDisposed) return@invokeLater
    val name = diff.path.substringAfterLast('/')
    // Coloured by a file of the name its language is told by, as a side of the Changes tab is: a type told from the
    // name alone is none for a language coloured by a grammar, and none for a script told by its shebang.
    val named = j3.ui.diff.highlightFile(colourName(diff.path, firstLineOf(diff.after.ifEmpty { diff.before.orEmpty() })))
    val contents = DiffContentFactory.getInstance()
    val request = SimpleDiffRequest(
      name,
      contents.create(project, diff.before ?: "", named).also { it.document.putUserData(J3_DIFF_PATH, diff.path); it.document.putUserData(J3_DIFF_THREAD, threadId) },
      contents.create(project, diff.after, named).also { it.document.putUserData(J3_DIFF_PATH, diff.path); it.document.putUserData(J3_DIFF_THREAD, threadId) },
      if (diff.before == null) "New file" else "Before",
      "After",
    )
    DiffManager.getInstance().showDiff(project, request)
  }
}

/** Set on a diff side that is not a real file, so a comment made there still knows which file it is about. */
val J3_DIFF_PATH: Key<String> = Key.create("j3.diff.path")

/** The thread that opened a diff, set on the same sides, so a comment made there goes to that thread whatever tab was visited since. */
val J3_DIFF_THREAD: Key<String> = Key.create("j3.diff.thread")
