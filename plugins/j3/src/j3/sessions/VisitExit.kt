package j3.sessions

import com.intellij.openapi.application.ApplicationListener
import com.intellij.openapi.ui.Messages
import j3.ui.chat.visitWord

/** The question before j3 closes while threads are in the terminal. */
internal data class VisitQuestion(val title: String, val message: String, val keep: String, val leave: String)

/** A terminal ends with j3: the user is asked first while a thread goes on in one (#30). */
internal class VisitExit(
  private val count: () -> Int,
  private val ask: (VisitQuestion) -> Int = { question ->
    Messages.showDialog(null as com.intellij.openapi.project.Project?, question.message, question.title, null,
                        arrayOf(question.keep, question.leave), 0, 0, Messages.getWarningIcon())
  },
) : ApplicationListener {
  override fun canExitApplication(): Boolean = confirm("quit")
  override fun canRestartApplication(): Boolean = confirm("restart")

  private fun confirm(how: String): Boolean {
    val there = count()
    if (there == 0) return true
    return ask(VisitQuestion(visitWord("exit.$how", there), visitWord("exit.text", there), visitWord("exit.keep"), visitWord("exit.leave.$how"))) == 1
  }
}
