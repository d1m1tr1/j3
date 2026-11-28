package j3.palette

import j3.threads.J3Thread
import j3.threads.Scratch
import j3.ui.threadStatus

/** One row of the command palette. [key] is its own among all rows. */
sealed interface PaletteItem {
  val key: String

  /** [detail] is `project · status`. */
  data class ThreadItem(val threadId: String, val title: String, val detail: String) : PaletteItem {
    override val key: String get() = "thread:$threadId"
  }

  /** A message that contains the query. [itemKey] is the key of the message in its thread's transcript. */
  data class MessageItem(val threadId: String, val itemKey: String, val snippet: String, val threadTitle: String) : PaletteItem {
    override val key: String get() = "message:$threadId:$itemKey"
  }

  data class CommandItem(val actionId: String, val name: String, val shortcut: String) : PaletteItem {
    override val key: String get() = "command:$actionId"
  }
}

data class PaletteResults(
  val threads: List<PaletteItem.ThreadItem> = emptyList(),
  val messages: List<PaletteItem.MessageItem> = emptyList(),
  val commands: List<PaletteItem.CommandItem> = emptyList(),
) {
  /** The rows in the order they are shown. Up and Down go through this list. */
  val all: List<PaletteItem> get() = threads + messages + commands
}

/** The name a thread's project is shown and searched by. It asks the file system. */
fun projectName(thread: J3Thread): String =
  if (Scratch.isScratch(thread.projectPath)) "Scratch" else thread.projectPath.trimEnd('/').substringAfterLast('/').ifEmpty { thread.projectPath }

/** 0 when [text] starts with [wanted], 1 when a word of it does, 2 when it holds it anywhere, null when it does not. */
private fun rank(text: String, wanted: String): Int? {
  val at = text.indexOf(wanted, ignoreCase = true)
  if (at < 0) return null
  if (at == 0) return 0
  var from = at
  while (from >= 0) {
    if (!text[from - 1].isLetterOrDigit()) return 1
    from = text.indexOf(wanted, from + 1, ignoreCase = true)
  }
  return 2
}

/**
 * Threads whose title or project holds [query], whatever the case. A title that starts with the query comes first,
 * then a title with a word that does, then any other title, then a match in the project's name. Among equals the
 * thread updated last comes first. An empty query gives the threads updated last.
 */
fun searchThreads(
  threads: List<J3Thread>, query: String, limit: Int = 8, nowMs: Long = System.currentTimeMillis(),
  project: (J3Thread) -> String = ::projectName,
): List<PaletteItem.ThreadItem> {
  val wanted = query.trim()
  val found = if (wanted.isEmpty()) threads.sortedByDescending { it.updatedAt }.take(limit)
  else threads.mapNotNull { thread ->
    val rank = rank(thread.title, wanted) ?: if (project(thread).contains(wanted, ignoreCase = true)) 3 else return@mapNotNull null
    rank to thread
  }.sortedWith(compareBy<Pair<Int, J3Thread>> { it.first }.thenByDescending { it.second.updatedAt }).take(limit).map { it.second }
  return found.map { thread ->
    val status = threadStatus(thread, nowMs = nowMs).label
    PaletteItem.ThreadItem(thread.id, thread.title, listOf(project(thread), status).filter { it.isNotEmpty() }.joinToString(" · "))
  }
}

/** Commands whose name holds [query], in the order of [searchThreads]; equals stay in the order given. An empty query gives the first ones. */
fun searchCommands(commands: List<PaletteItem.CommandItem>, query: String, limit: Int = 8): List<PaletteItem.CommandItem> {
  val wanted = query.trim()
  if (wanted.isEmpty()) return commands.take(limit)
  return commands.mapNotNull { command -> rank(command.name, wanted)?.let { it to command } }.sortedBy { it.first }.take(limit).map { it.second }
}

/**
 * The pieces of the top bar are not things to run, or have a command of their own already (Stop Turn, New Thread).
 * The palette does not list itself.
 */
private val NOT_COMMANDS = setOf("j3.Project", "j3.Branch", "j3.RunWidget", "j3.StopInBar", "j3.NewThreadInBar", "j3.SearchInBar", "j3.Palette")

/**
 * Whether the action is listed in the palette: one of j3's own, with a name. The palette asks each action on the
 * UI thread whether it can run now, so an action that answers that off the UI thread is not listed.
 */
fun isPaletteCommand(actionId: String, name: String?, updatesOnUiThread: Boolean = true): Boolean =
  updatesOnUiThread && actionId.startsWith("j3.") && !name.isNullOrBlank() && actionId !in NOT_COMMANDS

/** The row to select after Up or Down, round and round. [current] may be out of range: the list changes as the user types. */
fun moveSelection(count: Int, current: Int, forward: Boolean): Int {
  if (count <= 0 || current !in 0 until count) return 0
  return if (forward) (current + 1) % count else (current - 1 + count) % count
}
