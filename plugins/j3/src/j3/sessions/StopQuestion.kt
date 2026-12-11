package j3.sessions

import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import j3.git.lineOf
import j3.threads.plainLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The title of the question that [stopQuestion] asks. */
const val STOP_TITLE = "Stop the turn?"

/** How much of a subagent's task the question names. */
private const val STOP_TASK_MAX = 80

/** The question before a Stop that also stops subagents: those that run, by their [tasks]. Null when none runs: then nothing is asked. */
fun stopQuestion(tasks: List<String>): String? = when (tasks.size) {
  0 -> null
  1 -> {
    val task = lineOf(plainLine(tasks.single().take(STOP_TASK_MAX * 8)), STOP_TASK_MAX).trimEnd('.', ' ')
    if (task.isEmpty()) "This also stops 1 subagent." else "This also stops 1 subagent: $task."
  }
  else -> "This also stops ${tasks.size} subagents."
}

/** Asks the user the [question] of [stopQuestion]. True for `Stop`. `Keep Working` has the focus, and Esc is the same answer. */
internal suspend fun askToStop(project: Project?, question: String): Boolean = withContext(Dispatchers.EDT) {
  // The focus is named: without a name the platform gives it to the button that is not the default.
  Messages.showDialog(project?.takeIf { !it.isDisposed }, question, STOP_TITLE, null, arrayOf("Keep Working", "Stop"), 0, 0, null) == 1
}
