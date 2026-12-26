package j3.sessions

import com.intellij.openapi.application.ApplicationListener
import com.intellij.openapi.ui.Messages
import j3.ui.chat.visitWord

/** The question before j3 closes while threads are in the terminal. */
internal data class VisitQuestion(val title: String, val message: String, val keep: String, val leave: String)

/**
 * A terminal ends with j3, and with its window: the user is asked first while a thread goes on in one (#30). [there]
 * gives the ids of the stays that go on now. Used on the UI thread.
 */
internal class VisitExit(
  private val there: () -> Set<String>,
  private val now: () -> Long = System::currentTimeMillis,
  private val ask: (VisitQuestion) -> Int = { question ->
    Messages.showDialog(null as com.intellij.openapi.project.Project?, question.message, question.title, null,
                        arrayOf(question.keep, question.leave), 0, 0, Messages.getWarningIcon())
  },
) : ApplicationListener {
  /** The [stays] that the user agreed to end, [at] that time. */
  private class Agreed(val stays: Set<String>, val at: Long)

  /** What the user agreed to last: the windows close after j3 has asked, and a window after its workspace was changed. */
  @Volatile private var agreed: Agreed? = null

  override fun canExitApplication(): Boolean = confirm("quit", there())
  override fun canRestartApplication(): Boolean = confirm("restart", there())

  /** Whether a window may close in whose terminals the stays [here] go on. */
  fun mayClose(here: Set<String>): Boolean = agreed?.let { it.stays.containsAll(here) && now() - it.at <= AGREED_MS } == true || confirm("close", here)

  /**
   * Runs [change], which may close a window at its end, when [may], which asks about it, says so. What the user agreed
   * to for it counts for as long as it runs. Whether it ran.
   */
  suspend fun during(may: suspend () -> Boolean, change: suspend () -> Unit): Boolean {
    if (!may()) return false
    val mine = agreed
    try {
      change()
    }
    finally {
      // It failed or was stopped: the window is still there, and asks when it closes.
      if (agreed === mine) agreed = null
    }
    return true
  }

  private fun confirm(how: String, ending: Set<String>): Boolean {
    if (ending.isEmpty()) return true
    val window = if (how == "close") ".close" else ""
    val yes = ask(VisitQuestion(visitWord("exit.$how", ending.size), visitWord("exit.text$window", ending.size), visitWord("exit.keep$window"), visitWord("exit.leave.$how"))) == 1
    if (yes) agreed = Agreed(ending, now())
    return yes
  }
}

/** How long a yes counts for the windows that close after it. */
private const val AGREED_MS = 60_000L
