package j3.sessions

import com.intellij.openapi.application.ApplicationListener
import com.intellij.openapi.ui.Messages
import java.text.MessageFormat
import java.util.ResourceBundle

private val words by lazy { ResourceBundle.getBundle("messages.J3Chat") }

/** The sentence [key] of the conversation and its queue. */
internal fun chatWord(key: String, vararg values: Any): String = words.getString(key).let { if (values.isEmpty()) it else MessageFormat.format(it, *values) }

internal val queueWarning: String get() = words.getString("queue.warning")

internal data class QueueQuestion(val title: String, val message: String, val keep: String, val discard: String)

/** The queue belongs to the app. Closing one workspace leaves it intact. */
internal class QueueExit(
  private val count: () -> Int,
  private val ask: (QueueQuestion) -> Int = { question ->
    Messages.showDialog(null as com.intellij.openapi.project.Project?, question.message, question.title, null,
                        arrayOf(question.keep, question.discard), 0, 0, Messages.getWarningIcon())
  },
) : ApplicationListener {
  override fun canExitApplication(): Boolean = confirm(restart = false)
  override fun canRestartApplication(): Boolean = confirm(restart = true)

  private fun confirm(restart: Boolean): Boolean {
    val waiting = count()
    if (waiting == 0) return true
    val message = if (waiting == 1) words.getString("queue.exit.one")
                  else MessageFormat.format(words.getString("queue.exit.many"), waiting)
    val question = QueueQuestion(
      words.getString(if (restart) "queue.exit.restart" else "queue.exit.quit"),
      message, words.getString("queue.exit.keep"),
      words.getString(if (restart) "queue.exit.discardRestart" else "queue.exit.discard"),
    )
    return ask(question) == 1
  }
}
