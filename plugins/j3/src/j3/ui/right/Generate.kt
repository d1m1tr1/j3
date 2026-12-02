package j3.ui.right

import j3.git.GenerateState
import j3.git.Placed
import j3.sessions.OneOffAnswer

/** What the commit area shows of `Generate` for one thread: the state, and for a run the agent's name and the files it describes. */
data class GenerateView(val state: GenerateState = GenerateState.Idle, val agent: String = "", val files: Int = 0)

/** What was read of a change for its message: the stat, the diff (empty when it was too long to send), untracked files by name, the last subjects. */
data class ChangeText(val stat: String, val diff: String, val untracked: List<String>, val subjects: List<String>)

/** What reading the change gave: the text, or git's reason it could not be read. */
sealed interface ChangeRead {
  data class Read(val text: ChangeText) : ChangeRead
  data class Failed(val reason: String) : ChangeRead
}

/** What a press of `Generate` came to: the message put into the box, offered beside it, or why there is none. */
sealed interface GenerateOutcome {
  data class Put(val text: String) : GenerateOutcome
  data class Offer(val text: String) : GenerateOutcome
  data class Failed(val reason: String) : GenerateOutcome
}

/** The most of a diff that is read for a message. */
const val GENERATE_DIFF_BYTES: Int = 256 * 1024

/** `Claude is describing 2 files · up to 60 s`: the line under the box while Generate runs. */
fun generatingNote(agent: String, files: Int): String = "$agent is describing ${if (files == 1) "1 file" else "$files files"} · up to 60 s"

/**
 * One press of `Generate`: the change is read ([read]), the agent asked once ([ask], ruling 9), and its answer made
 * a message ([j3.git.commitMessageFrom]) and placed by [j3.git.placeGenerated] against the box as it was at the press
 * ([boxAtPress]) and as it is when the answer came ([boxNow]). Nothing here touches the box: the caller does.
 */
suspend fun generateMessage(read: suspend () -> ChangeRead, ask: suspend (String) -> OneOffAnswer, boxAtPress: String, boxNow: () -> String): GenerateOutcome {
  val change = when (val got = read()) {
    is ChangeRead.Failed -> return GenerateOutcome.Failed(got.reason)
    is ChangeRead.Read -> got.text
  }
  val prompt = j3.git.commitPrompt(change.stat, change.diff, change.untracked, change.subjects)
  return when (val answer = ask(prompt)) {
    is OneOffAnswer.Failed -> GenerateOutcome.Failed(answer.reason)
    is OneOffAnswer.Said -> {
      val message = j3.git.commitMessageFrom(answer.text) ?: return GenerateOutcome.Failed(j3.git.GENERATE_EMPTY)
      when (val placed = j3.git.placeGenerated(boxAtPress, boxNow(), message)) {
        is Placed.Put -> GenerateOutcome.Put(placed.text)
        is Placed.Offer -> GenerateOutcome.Offer(placed.text)
      }
    }
  }
}

/**
 * Reads the change of [selection] in [folder] for its message, through git's reading commands only: the stat and the
 * diff of the tracked files against `HEAD`, and the last five subjects. A diff over [GENERATE_DIFF_BYTES] is not sent:
 * the stat stands for it. Runs git: never on the UI thread.
 */
internal fun readChange(folder: String, selection: j3.git.CommitSelection): ChangeRead {
  val tracked = selection.tracked
  fun failed(run: j3.git.GitRun): ChangeRead.Failed =
    ChangeRead.Failed(j3.git.shownLine(run.errors.lineSequence().lastOrNull { it.isNotBlank() } ?: "git failed"))
  var stat = ""
  var diff = ""
  if (tracked.isNotEmpty()) {
    val statArgs = j3.git.commitStatArgs(tracked) ?: return ChangeRead.Failed("too many files to describe at once")
    val statRun = j3.git.showGit(folder, *statArgs.drop(1).toTypedArray())
    if (!statRun.ok) return failed(statRun)
    stat = statRun.output
    val diffRun = j3.git.showGit(folder, *j3.git.commitDiffArgs(tracked)!!.drop(1).toTypedArray(), maxOutputBytes = GENERATE_DIFF_BYTES)
    if (diffRun.ok) diff = diffRun.stdout.decodeToString()
    else if ("printed more than" !in diffRun.errors) return failed(diffRun)
  }
  val subjectsRun = j3.git.showGit(folder, *j3.git.COMMIT_SUBJECTS_ARGS.drop(1).toTypedArray())
  // A repository with no commit yet has no subjects: that is no failure.
  val subjects = if (subjectsRun.ok) subjectsRun.output.lines().filter { it.isNotBlank() } else emptyList()
  return ChangeRead.Read(ChangeText(stat, diff, selection.untracked, subjects))
}
