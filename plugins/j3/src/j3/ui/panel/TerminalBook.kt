package j3.ui.panel

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** One terminal of a thread. [id] is unique among all terminals of the book. */
data class TerminalEntry<W>(val id: Int, val name: String, val widget: W)

/** [wanted] as the name of a new terminal: one line, and with a number when it is among [taken]. */
fun terminalName(wanted: String, taken: List<String>): String {
  val name = wanted.replace(Regex("\\s+"), " ").trim().ifEmpty { "Terminal" }
  if (name !in taken) return name
  var number = 2
  while ("$name $number" in taken) number++
  return "$name $number"
}

/**
 * Which terminals each owner has, and which one it shows. An owner is a thread, by its id, or a project folder with
 * no thread ([j3.ui.windows.projectOwner]). A terminal stays its owner's and in its folder for as long as it runs:
 * the window lists and hides terminals, and moves none. [start] makes a terminal in a folder; [end] ends one, with
 * its shell. A terminal is ended exactly once: when it is closed, when its thread loses its terminals, or when the
 * book is closed. Not safe for use from several threads: the owner uses it on the UI thread.
 */
class TerminalBook<W>(private val start: (workDir: String) -> W, private val end: (W) -> Unit) {
  private val terminals = LinkedHashMap<String, MutableList<TerminalEntry<W>>>()
  private val picked = HashMap<String, Int>()
  private var nextId = 1
  private val _revision = MutableStateFlow(0L)

  /** Goes up when a terminal is opened or closed, or another one is shown. */
  val revision: StateFlow<Long> = _revision

  fun threads(): Set<String> = terminals.keys.toSet()

  fun of(threadId: String): List<TerminalEntry<W>> = terminals[threadId]?.toList().orEmpty()

  /** Whose terminal [id] is: the id of a thread, or the owner that is a project ([j3.ui.windows.projectOwner]). Null for no terminal of the book. */
  fun ownerOf(id: Int): String? = terminals.entries.firstOrNull { (_, mine) -> mine.any { it.id == id } }?.key

  /** The terminal [threadId] shows: the one picked, or its newest. Null when it has none. */
  fun shown(threadId: String): TerminalEntry<W>? {
    val mine = terminals[threadId] ?: return null
    return mine.firstOrNull { it.id == picked[threadId] } ?: mine.lastOrNull()
  }

  /** Starts a terminal for [threadId] in [workDir] and shows it. A terminal that cannot be started is not kept. */
  fun open(threadId: String, workDir: String, name: String): TerminalEntry<W> {
    val entry = TerminalEntry(nextId++, terminalName(name, of(threadId).map { it.name }), start(workDir))
    terminals.getOrPut(threadId) { ArrayList() } += entry
    picked[threadId] = entry.id
    _revision.value++
    return entry
  }

  /** Shows the terminal [id] of [threadId]. An id of another thread changes nothing. */
  fun select(threadId: String, id: Int) {
    if (terminals[threadId]?.any { it.id == id } != true || shown(threadId)?.id == id) return
    picked[threadId] = id
    _revision.value++
  }

  private var asked: Int? = null

  /** Shows the terminal [id] of [threadId], and brings its tab to the front also where the window lists those of every thread. */
  fun ask(threadId: String, id: Int) {
    if (terminals[threadId]?.any { it.id == id } != true) return
    picked[threadId] = id
    asked = id
    _revision.value++
  }

  /** The terminal that [ask] named last, once, when it is among the [listed]; null before that: the window may follow a moment later. */
  fun takeAsked(listed: List<Int>): Int? = asked?.takeIf { it in listed }?.also { asked = null }

  /** Ends the terminal [id] of [threadId]. The terminal beside it is shown in its place. */
  fun close(threadId: String, id: Int) {
    val mine = terminals[threadId] ?: return
    val at = mine.indexOfFirst { it.id == id }
    if (at < 0) return
    val entry = mine.removeAt(at)
    if (mine.isEmpty()) {
      terminals.remove(threadId)
      picked.remove(threadId)
    }
    else if (picked[threadId] == id) picked[threadId] = mine[(at - 1).coerceAtLeast(0)].id
    _revision.value++
    endQuietly(entry)
  }

  /** Ends every terminal of [threadId]. */
  fun closeThread(threadId: String) {
    val mine = terminals.remove(threadId) ?: return
    picked.remove(threadId)
    _revision.value++
    for (entry in mine) endQuietly(entry)
  }

  /** Ends the terminals of every thread that [keep] does not accept. */
  fun retain(keep: (String) -> Boolean) {
    for (threadId in ArrayList(terminals.keys)) if (!keep(threadId)) closeThread(threadId)
  }

  fun closeAll() = retain { false }

  // A terminal that does not end cleanly is forgotten all the same: it must not keep the others from ending.
  private fun endQuietly(entry: TerminalEntry<W>) {
    try {
      end(entry.widget)
    }
    catch (_: Exception) {
    }
  }
}

/**
 * [text], selected in a terminal, as a block for a message: fenced, labelled `terminal`, the fence longer than any
 * run of backticks in what is kept. Blank lines at the end are dropped. No more than [maxLines] lines and [maxChars]
 * characters are kept, and a line is cut at [maxLine] characters: a line says how many lines are left out. Empty
 * when there is nothing but blank lines.
 */
fun terminalExcerpt(text: String, maxLines: Int = 200, maxChars: Int = 20_000, maxLine: Int = 2_000): String {
  val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n').map { it.trimEnd() }.dropLastWhile { it.isEmpty() }
  if (lines.isEmpty()) return ""
  val kept = ArrayList<String>()
  var size = 0
  for (line in lines) {
    val cut = if (line.length > maxLine) line.take(maxLine) + "…" else line
    if (kept.size >= maxLines || (kept.isNotEmpty() && size + cut.length > maxChars)) break
    kept += cut
    size += cut.length + 1
  }
  val left = lines.size - kept.size
  val longest = kept.maxOf { line -> Regex("`+").findAll(line).maxOfOrNull { it.value.length } ?: 0 }
  val fence = "`".repeat(maxOf(3, longest + 1))
  val body = kept + if (left > 0) listOf("… $left more ${if (left == 1) "line" else "lines"}") else emptyList()
  return "${fence}terminal\n${body.joinToString("\n")}\n$fence\n"
}

/**
 * The folder to start a terminal in, and whether it is there: [read] gives the thread's folder, [isDirectory] looks
 * at the disk. The folder is read again after the look, and looked at again when it changed meanwhile: the first
 * turn of a thread can move it into a worktree. Null when there is no folder, or it does not stay the same.
 */
inline fun settledFolder(read: () -> String?, isDirectory: (String) -> Boolean): Pair<String, Boolean>? {
  var folder = read() ?: return null
  repeat(3) {
    val there = isDirectory(folder)
    val now = read() ?: return null
    if (now == folder) return folder to there
    folder = now
  }
  return null
}

/**
 * Whether a terminal can be ended right away. One whose shell is still starting cannot: the platform makes the
 * shell first and hands it to the terminal a moment later, and a terminal that is gone by then leaves the shell
 * running. Such a terminal is ended when it has its shell.
 */
fun endsAtOnce(connected: Boolean, shownOnce: Boolean, projectGone: Boolean): Boolean = connected || !shownOnce || projectGone

/**
 * Closes the shell of a terminal when the terminal is gone, whichever of the two comes first. The platform makes a
 * shell and hands it to the terminal a moment later. A shell that is handed to a terminal that is gone already,
 * after a wait or with its project, would run on with nobody to end it.
 */
internal class ShellEnd<C : Any>(private val close: (C) -> Unit) {
  private var shell: C? = null
  private var gone = false
  private var closed = false

  /** The terminal got its [shell]. */
  fun arrived(shell: C) {
    synchronized(this) { this.shell = shell }
    closeIfBoth()
  }

  /** The terminal is ended. */
  fun terminalGone() {
    synchronized(this) { gone = true }
    closeIfBoth()
  }

  private fun closeIfBoth() {
    val mine = synchronized(this) {
      if (!gone || closed) return
      val there = shell ?: return
      closed = true
      there
    }
    try { close(mine) } catch (_: Exception) {}
  }
}

/** Where a terminal starts, or why none does. */
sealed interface StartFolder {
  /** [folder] is the real path, with every link resolved: the shell is started there, and nowhere else. */
  data class Start(val folder: String) : StartFolder
  data class Refused(val reason: String) : StartFolder
}

/** The name of the tab of a command that a card runs: its first word, cut. */
fun runTabName(command: String): String = "▶ " + command.trim().substringBefore(' ').substringBefore('\n').substringAfterLast('/').take(24).ifEmpty { "command" }

/**
 * Whether a terminal starts in the folder [wanted]. [real] is that folder with its links resolved, null when it is
 * not there; [isDir] says it is a folder; [ownerReal] is the folder of the owner, the thread's or the project's,
 * resolved the same way. The folder must be there, be a folder, and lie in the folder of its owner after the links
 * are resolved. Else no shell starts: the platform would start one in a folder above, or in the home folder.
 */
fun startFolder(wanted: String, real: String?, isDir: Boolean, ownerReal: String?): StartFolder {
  val name = j3.repos.folderName(wanted)
  if (real == null || !isDir || ownerReal == null) return StartFolder.Refused("$name is gone")
  if (real != ownerReal && !real.startsWith(ownerReal.trimEnd('/') + "/")) return StartFolder.Refused("$name now leads outside ${j3.repos.folderName(ownerReal)}")
  return StartFolder.Start(real)
}

/**
 * Whether the owner of terminals still has a use for them. A project, while it is among the [projects] of j3. A
 * thread, while it is there ([threadThere]), not [settled], and not being deleted.
 */
fun ownerAlive(owner: String, projects: Set<String>, threadThere: Boolean, settled: Boolean, deleting: Boolean): Boolean {
  val project = j3.ui.windows.ownerProject(owner)
  return if (project != null) project in projects else threadThere && !settled && !deleting
}

/**
 * The terminal of the tab that was in front before the tabs were made to fit the [listed] terminals; null when its
 * tab is gone. A tab that the window brings to the front by itself, in place of one that was removed, is not the
 * user's choice.
 */
fun selectedBefore(selected: Int?, listed: List<Int>): Int? = selected?.takeIf { it in listed }

/**
 * Whether a shell did not start where it was meant to: it [reported] another folder than the [proven] one, and the
 * proven folder is not there any more ([provenThere]). A shell that only went elsewhere by its own start-up files is left alone.
 */
fun startedElsewhere(reported: String?, proven: String, provenThere: Boolean): Boolean = reported != null && reported != proven && !provenThere

/** Whether the folder a shell was started in is still that folder: its real path now ([realNow], null when it is gone) is the [proven] one. */
fun stillProven(realNow: String?, proven: String): Boolean = realNow == proven

/**
 * Whether the shell of a terminal starts only when its tab is first drawn. It does not: the folder was looked at
 * a moment before, and a shell that starts later starts in a folder nobody looked at since.
 */
const val SHELL_START_WAITS_FOR_TAB = false
