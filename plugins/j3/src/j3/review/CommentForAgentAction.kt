package j3.review

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.ui.Messages
import j3.sessions.ThreadSessions
import j3.ui.chat.J3_DIFF_PATH
import j3.ui.chat.J3_DIFF_THREAD
import j3.ui.panel.ThreadPanelController
import j3.workspace.J3Workspace

/**
 * "Comment for Agent…" in any editor or diff: leaves a note on the selected lines for the agent of the thread that is
 * currently selected. The note waits in that thread's composer and goes out with the next message. In a diff tab of
 * j3 it opens the box of the tab instead of a dialog.
 */
internal class CommentForAgentAction : AnAction(), DumbAware {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    val project = e.project
    val visible = project != null && J3Workspace.isWorkspace(project) && e.getData(CommonDataKeys.EDITOR) != null
    e.presentation.isVisible = visible
    e.presentation.isEnabled = visible && j3.projects.shownThreads(ThreadSessions.getInstance().store.list()).isNotEmpty()
  }

  override fun actionPerformed(e: AnActionEvent) {
    // In a diff tab of j3 the comment is written in the diff itself, under the lines it is about.
    j3.ui.diff.focusedDiffTab(e)?.let {
      it.commentFromKey()
      return
    }
    val project = e.project ?: return
    val editor = e.getData(CommonDataKeys.EDITOR) ?: return
    val sessions = ThreadSessions.getInstance()
    val document = editor.document
    val filePath = FileDocumentManager.getInstance().getFile(document)?.takeIf { it.isInLocalFileSystem }?.path
    val taggedPath = document.getUserData(J3_DIFF_PATH)
    val threadId = threadForComment(
      taggedThreadId = document.getUserData(J3_DIFF_THREAD),
      filePath = filePath ?: taggedPath,
      threads = j3.projects.shownThreads(sessions.store.list()),
      selectedThreadId = project.service<ThreadPanelController>().selectedThreadId(),
    )
    val thread = threadId?.let { sessions.store.get(it) }
    if (thread == null) {
      Messages.showInfoMessage(project, "It is not clear which thread this comment is for. Open the thread's tab first, then comment again.", "Comment for Agent")
      return
    }
    val selection = editor.selectionModel
    val hasSelection = selection.hasSelection()
    val startOffset = if (hasSelection) selection.selectionStart else editor.caretModel.offset
    val endOffset = if (hasSelection) selection.selectionEnd else editor.caretModel.offset
    val endLine = document.getLineNumber(endOffset)
    val target = commentTarget(
      filePath = filePath,
      taggedPath = taggedPath,
      workDir = thread.workDir,
      startLine = document.getLineNumber(startOffset),
      endLine = endLine,
      endColumn = endOffset - document.getLineStartOffset(endLine),
      hasSelection = hasSelection,
      documentText = document.text,
    )
    if (target == null) {
      Messages.showInfoMessage(project, "These lines do not belong to a file, so they cannot be commented for the agent.", "Comment for Agent")
      return
    }
    val lines = if (target.startLine == target.endLine) "line ${target.startLine}" else "lines ${target.startLine}–${target.endLine}"
    val text = Messages.showMultilineInputDialog(
      project, "Comment on ${target.path}, $lines.\nIt goes to the thread \"${thread.title}\" in ${j3.shownFullPath(thread.workDir)}.", "Comment for Agent", "", null, null,
    )
    if (text.isNullOrBlank()) return
    sessions.comments.add(thread.id, target.path, target.startLine, target.endLine, target.quote, text.trim())
  }
}
