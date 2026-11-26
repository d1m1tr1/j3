package j3.ui.chat

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.LocalFileSystem
import j3.agents.FileDiff
import j3.changes.ChangeKind
import j3.changes.ChangesReader
import j3.changes.FileChange
import java.nio.file.Path

/**
 * Opens one edit made by an agent in the platform's diff viewer: the file as the agent found it on the left, as the
 * agent left it on the right. This is that single edit, not the file's whole change since the thread started.
 */
fun openDiff(project: Project, diff: FileDiff, threadId: String? = null) {
  ApplicationManager.getApplication().invokeLater {
    if (project.isDisposed) return@invokeLater
    val name = diff.path.substringAfterLast('/')
    val type = FileTypeManager.getInstance().getFileTypeByFileName(name)
    val contents = DiffContentFactory.getInstance()
    val request = SimpleDiffRequest(
      name,
      contents.create(diff.before ?: "", type).also { it.document.putUserData(J3_DIFF_PATH, diff.path); it.document.putUserData(J3_DIFF_THREAD, threadId) },
      contents.create(diff.after, type).also { it.document.putUserData(J3_DIFF_PATH, diff.path); it.document.putUserData(J3_DIFF_THREAD, threadId) },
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

/**
 * Opens one of a thread's changes: the file as it was when the thread started on the left, the real file as it is now
 * on the right. The right side is the file itself, so an edit made in the diff is an edit to the file.
 *
 * A binary file, or one too large to show as text, is not opened as a diff; the user is told why.
 */
fun openChange(project: Project, threadId: String, workDir: String, baseCommit: String, change: FileChange) {
  ApplicationManager.getApplication().executeOnPooledThread {
    val before = if (change.kind == ChangeKind.ADDED || change.binary) null else ChangesReader().before(workDir, baseCommit, change.path)
    val file = if (change.kind == ChangeKind.DELETED) null else LocalFileSystem.getInstance().refreshAndFindFileByNioFile(Path.of(workDir, change.path))
    ApplicationManager.getApplication().invokeLater {
      if (project.isDisposed) return@invokeLater
      val name = change.path.substringAfterLast('/')
      val reason = when {
        change.binary -> "$name is a binary file, so it cannot be shown as a text diff."
        change.kind != ChangeKind.ADDED && before == null -> "$name is too large to show as a text diff, or was binary when the thread started."
        change.kind != ChangeKind.DELETED && (file == null || file.length > MAX_DIFF_BYTES) -> "$name is too large to show as a text diff, or can no longer be found."
        else -> null
      }
      if (reason != null) {
        Messages.showInfoMessage(project, reason, "Open Change")
        return@invokeLater
      }
      val contents = DiffContentFactory.getInstance()
      val type = FileTypeManager.getInstance().getFileTypeByFileName(name)
      val left = contents.create(before ?: "", type).also {
        it.document.putUserData(J3_DIFF_PATH, Path.of(workDir, change.path).toString())
        it.document.putUserData(J3_DIFF_THREAD, threadId)
      }
      val right = if (file != null) contents.create(project, file) else contents.create("", type)
      val leftTitle = if (change.kind == ChangeKind.ADDED) "New file" else "When the thread started"
      val rightTitle = if (change.kind == ChangeKind.DELETED) "Deleted" else "Now"
      DiffManager.getInstance().showDiff(project, SimpleDiffRequest(change.path, left, right, leftTitle, rightTitle))
    }
  }
}

private const val MAX_DIFF_BYTES = 1_000_000L
