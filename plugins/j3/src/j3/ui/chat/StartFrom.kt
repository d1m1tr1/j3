package j3.ui.chat

import j3.threads.J3Thread
import j3.threads.Scratch

/**
 * The thread whose conversation a new thread offers to continue: the one of the same project that was updated
 * last, not [self], with at least one message ([hasMessages], by thread id). None for a thread without a project
 * ([scratch]; its default asks the file system: a caller on the UI thread passes what it worked out before).
 */
fun continueCandidate(threads: List<J3Thread>, self: J3Thread, hasMessages: (String) -> Boolean, scratch: Boolean = Scratch.isScratch(self.projectPath)): J3Thread? {
  if (scratch) return null
  val project = self.projectPath.trimEnd('/')
  return threads.filter { it.id != self.id && it.projectPath.trimEnd('/') == project && hasMessages(it.id) }.maxByOrNull { it.updatedAt }
}

/** A way to start from something, as a card under the box: its [title], the [line] under it, and whether it is [chosen]. */
data class StartCard(val title: String, val line: String, val chosen: Boolean)

/** The card that hands over the conversation of [source]. [branchThere]: the repository still has the branch of [source]. */
fun continueCard(source: J3Thread, branchThere: Boolean, chosen: Boolean): StartCard = StartCard(
  "Continue “${source.title}”",
  if (source.branch != null && branchThere) "Hands over the conversation and the branch ${source.branch}" else "Hands over the conversation",
  chosen,
)
