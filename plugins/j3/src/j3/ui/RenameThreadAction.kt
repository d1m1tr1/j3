package j3.ui

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.ui.popup.JBPopupFactory
import j3.sessions.ThreadSessions
import j3.threads.automaticNameOf
import j3.ui.chat.ThreadVirtualFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Action `j3.RenameThread` (`⇧F6`): renames the active thread tab in place using [ThreadRenameField].
 * Active only on a thread tab (never on file tabs).
 */
internal class RenameThreadAction : DumbAwareAction() {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  private fun threadIdOf(e: AnActionEvent): String? =
    (e.getData(CommonDataKeys.VIRTUAL_FILE) as? ThreadVirtualFile)?.threadId

  override fun update(e: AnActionEvent) {
    val visible = e.project != null && threadIdOf(e) != null
    e.presentation.isEnabledAndVisible = visible
    if (visible) e.presentation.text = renameWord("rename.action")
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val threadId = threadIdOf(e) ?: return
    val sessions = ThreadSessions.getInstance()
    val thread = sessions.store.get(threadId) ?: return
    val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    lateinit var popup: com.intellij.openapi.ui.popup.JBPopup
    val editor = ThreadRenameField(
      currentTitle = thread.title,
      automaticName = automaticNameOf(thread),
      keep = { typed ->
        popup.cancel()
        scope.launch {
          try {
            val secrets = sessions.talk.secretsOf(threadId)
            val updated = sessions.store.setTitle(threadId, typed, secrets)
            updated?.nameToSend?.let { sessions.getOrNull(threadId)?.sendTitleIfActive(it) }
          }
          catch (_: Exception) {
            val kept = sessions.store.get(threadId)?.title ?: thread.title
            com.intellij.notification.NotificationGroupManager.getInstance()
              .getNotificationGroup("j3.Notifications")
              ?.createNotification(renameFailedText(kept), com.intellij.notification.NotificationType.ERROR)
              ?.notify(project)
          }
        }
      },
      leave = { popup.cancel() },
    )
    popup = JBPopupFactory.getInstance()
      .createComponentPopupBuilder(editor.field, editor.field)
      .setRequestFocus(true)
      .setFocusable(true)
      .createPopup()
    popup.showInFocusCenter()
  }
}
