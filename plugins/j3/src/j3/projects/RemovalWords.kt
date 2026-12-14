package j3.projects

import j3.threads.J3Thread
import j3.threads.ThreadState

/** How a line of the question is marked: what goes with the removal, and what stays. */
enum class Tone { GOES, STAYS }

data class QuestionLine(val tone: Tone, val words: String)

/** The question before a removal (issue #10, frame 2): its [title], the [folder] as shown, and its [lines] in order. */
data class RemovalQuestion(val title: String, val folder: String, val lines: List<QuestionLine>)

/**
 * What works in the project [folder] now (issue #10, Calls made 5 and 6), or null when nothing does. Its folders are
 * [folder] and each worktree of its threads ([threads] whose project is [folder]). A thread works there when its turn
 * runs or waits, or a subagent of it runs in the background, in one of those folders or below; a command of j3
 * ([commands]) or an open terminal ([terminals]) the same. A folder above them does not count: a terminal open in the
 * home holds no project. Pure: what is given and nothing else.
 */
fun projectBusy(folder: String, threads: List<J3Thread>, commands: Set<String>, terminals: Set<String>): ProjectBusy? {
  val own = place(folder)
  val folders = listOf(own) + threads.filter { place(it.projectPath) == own }.mapNotNull { it.worktreePath?.let(::place) }
  fun held(path: String) = folders.any { inside(place(path), it) }
  val working = threads.filter { (it.state == ThreadState.WORKING || it.state == ThreadState.WAITING || it.backgroundAgents > 0) && held(it.workDir) }
  val command = (commands + terminals).any(::held)
  if (working.isEmpty() && !command) return null
  return ProjectBusy(working.map { it.title }, working.firstOrNull()?.id, command)
}

/** Frame 3: the title, the line, and the button that shows what works (`Show Thread` or `Show Terminal`). */
fun busyWords(name: String, busy: ProjectBusy): Triple<String, String, String> {
  val parts = ArrayList<String>()
  val count = busy.threads.size
  if (count > 0) {
    val first = cut(busy.threads.first())
    parts += if (count == 1) "1 thread is working in it: $first." else "$count threads are working in it: $first and ${count - 1} more."
  }
  if (busy.command) parts += if (count > 0) "A command of j3 runs in it too." else "A command of j3 runs in it."
  val many = count > 1 || (count > 0 && busy.command)
  parts += if (many) "Stop them or let them finish first." else "Stop it or let it finish first."
  return Triple("${cut(name)} cannot be removed now", parts.joinToString(" "), if (count > 0) "Show Thread" else "Show Terminal")
}

/**
 * Frame 2: the question before the project [name] in [folder] is removed. [home] is shown as `~`. [threads] counts its
 * threads, archived ones too; [worktrees] the worktrees of its threads that j3 knows; [cleanSettled] is the setting
 * of the clean-up of worktrees; [agentNames] the agents of its threads that keep a history of their own
 * ([historyAgents]). A line with nothing to say is left out. It says nothing that j3 does not do.
 */
fun removalQuestion(name: String, folder: String, home: String, threads: Int, worktrees: Int, cleanSettled: Boolean, agentNames: List<String>): RemovalQuestion {
  val lines = ArrayList<QuestionLine>()
  lines += QuestionLine(Tone.GOES, "the project, from all workspaces and lists")
  if (threads > 0) lines += QuestionLine(Tone.GOES, "its $threads ${if (threads == 1) "thread" else "threads"}, out of sight")
  lines += QuestionLine(Tone.STAYS, "the folder and every file in it")
  if (threads > 0) {
    lines += QuestionLine(Tone.STAYS, if (threads == 1) "the thread, in j3’s own data. It is back when you add the folder again"
                                       else "the threads, in j3’s own data. They are back when you add the folder again")
  }
  if (worktrees > 0) {
    val kept = "$worktrees ${if (worktrees == 1) "worktree" else "worktrees"} of its threads"
    lines += QuestionLine(Tone.STAYS, if (cleanSettled) "$kept, unless the clean-up of worktrees removes ${if (worktrees == 1) "it" else "them"}" else kept)
  }
  if (agentNames.isNotEmpty()) {
    val one = agentNames.size == 1
    val who = agentNames.joinToString(" and ")
    lines += QuestionLine(Tone.STAYS, "what $who ${if (one) "keeps" else "keep"} of this folder in ${if (one) "its" else "their"} own history. j3 does not delete it.")
  }
  return RemovalQuestion("Remove ${cut(name)} from j3?", cut(shownFolder(folder, home)), lines)
}

/** The agents among [agentIds] that keep a history of a folder of their own, by name, in the catalogue's order. */
fun historyAgents(agentIds: Collection<String>): List<String> = HISTORY_AGENTS.filterKeys { it in agentIds }.values.toList()

/** Frame 4: the line after a removal. */
fun removedLine(name: String): String = "Removed ${cut(name)} from j3. Its folder was not touched."

/** The agents that keep their own history of a folder (`~/.claude/projects`, Codex's sessions), as the catalogue names and sorts them. */
private val HISTORY_AGENTS = linkedMapOf("claude" to "Claude Code", "codex" to "Codex")

private const val SHOWN_MAX = 80

/** One line of [text], 80 characters at most, with `…` where it was cut. */
private fun cut(text: String): String {
  val line = j3.git.lineOf(text, SHOWN_MAX + 1)
  if (line.length <= SHOWN_MAX) return line
  // Not inside a character of two code units.
  val kept = line.take(SHOWN_MAX - 1)
  return (if (Character.isHighSurrogate(kept.last())) kept.dropLast(1) else kept) + "…"
}

private fun shownFolder(folder: String, home: String): String {
  val own = place(folder)
  val root = place(home)
  return when {
    root != "/" && own == root -> "~"
    root != "/" && own.startsWith("$root/") -> "~" + own.removePrefix(root)
    else -> own
  }
}

private fun place(path: String): String = path.trimEnd('/').ifEmpty { "/" }

/** Whether [path] is [folder] or lies in it. */
private fun inside(path: String, folder: String): Boolean = path == folder || path.startsWith(if (folder == "/") "/" else "$folder/")
