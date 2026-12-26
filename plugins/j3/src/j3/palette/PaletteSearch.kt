package j3.palette

import j3.threads.J3Thread
import j3.threads.Scratch
import j3.ui.kit.KitSizes
import j3.ui.kit.KitSpace
import j3.ui.kit.kitSize
import j3.ui.kit.kitType
import j3.ui.threadStatus

/** What the palette searches: everything, or one kind of thing. The tabs of the palette, in their order. */
enum class PaletteScope(val title: String) { ALL("All"), THREADS("Threads"), FILES("Files"), TEXT("Text"), ACTIONS("Actions") }

/** The scope after [scope] ([forward]) or before it, round and round: what Tab and Shift+Tab pick. */
fun nextScope(scope: PaletteScope, forward: Boolean): PaletteScope {
  val all = PaletteScope.entries
  return all[(scope.ordinal + (if (forward) 1 else all.size - 1)) % all.size]
}

/**
 * Where the user was when the palette opened: the thread in front ([threadId]; null for none), its project
 * ([projectPath]) and the folder it works in ([folder]: its worktree when it has one).
 */
data class PaletteWhere(val threadId: String?, val projectPath: String?, val folder: String?)

/**
 * Whether [thread] is searched: when `All projects` is ticked ([allProjects]), when no thread is in front (then
 * nothing narrows the search), or when it is of the project of the thread in front. A thread with no project is
 * of its own folder alone.
 */
fun inProject(thread: J3Thread, where: PaletteWhere, allProjects: Boolean): Boolean {
  if (allProjects || where.threadId == null) return true
  fun place(path: String) = j3.noEndSlash(path)
  return where.projectPath != null && place(thread.projectPath) == place(where.projectPath)
}

/** What the palette is asked: the words in its field, the scope tab, and whether `All projects` is ticked. */
data class PaletteAsk(val query: String, val scope: PaletteScope = PaletteScope.ALL, val allProjects: Boolean = false)

/** One row of the palette. [key] is its own among all rows. */
sealed interface PaletteItem {
  val key: String

  /** [detail] is `project · status`; [status] gives the bubble of the row the colour the thread list gives it. */
  data class ThreadItem(val threadId: String, val title: String, val detail: String, val status: j3.ui.ThreadStatus = j3.ui.ThreadStatus.IDLE) : PaletteItem {
    override val key: String get() = "thread:$threadId"
  }

  /**
   * A message that contains the query, as a row of its thread. [itemKey] is the key of the message in its thread's
   * transcript, [snippet] the words around the match, [detail] `project · 2 days ago` from the thread's last change.
   */
  data class MessageItem(val threadId: String, val itemKey: String, val snippet: String, val threadTitle: String, val detail: String = "") : PaletteItem {
    override val key: String get() = "message:$threadId:$itemKey"
  }

  data class CommandItem(val actionId: String, val name: String, val shortcut: String) : PaletteItem {
    override val key: String get() = "command:$actionId"
  }

  /** A file of the folder of the thread in front, by its [path] from the top of that folder. */
  data class FileItem(val path: String) : PaletteItem {
    override val key: String get() = "file:$path"
  }

  /**
   * A name the code index knows (board `Structure`, 2): its [kind] word, its [name] with its type before it
   * (`Store.Resolve`), the [repository] it is in and its [place] there (`store/store.go:41`). [target] is where it is declared.
   */
  data class SymbolItem(val kind: String, val name: String, val repository: String, val place: String, val target: j3.code.Target) : PaletteItem {
    // By where it is declared and what it is: a type and a value of one name can stand on one line.
    override val key: String get() = "symbol:${target.root}:${target.relative}:${target.decl.start}:${target.decl.kind}:$name"
  }

  /** A line of a file that holds the query: the [line] counted from 1, its [text] cut around the match, and where the match stands in it ([at]). */
  data class TextItem(val path: String, val line: Int, val text: String, val at: IntRange) : PaletteItem {
    override val key: String get() = "text:$path:$line"
  }

  /** A setting, or a page of the settings: [name] is `Settings › Notifications › Play a sound`, [value] what it is set to (empty for a page). */
  data class SettingItem(val pageId: String, val settingId: String, val name: String, val value: String) : PaletteItem {
    override val key: String get() = "setting:$settingId"
  }
}

/** What a search found, by section. The threads hold the threads found by their title and then those found by a message. */
data class PaletteResults(
  val threads: List<PaletteItem> = emptyList(),
  val files: List<PaletteItem.FileItem> = emptyList(),
  val text: List<PaletteItem.TextItem> = emptyList(),
  val actions: List<PaletteItem> = emptyList(),
  /** The search of the text inside files stopped at one of its limits before all was read: [text] holds the first matches. */
  val stoppedEarly: Boolean = false,
  /** The names of the code: shown after the threads and before the files. */
  val symbols: List<PaletteItem.SymbolItem> = emptyList(),
  /** The folder of the thread in front is no longer the folder that was attached: nothing of it was read. */
  val moved: Boolean = false,
) {
  /** The rows in the order they are shown. Up and Down go through this list. */
  val all: List<PaletteItem> get() = threads + symbols + files + text + actions
}

/**
 * The rows of the section Threads: the threads found by their title ([titles]) first, then one row for each thread
 * that only a message found ([messages], the first of each thread), [limit] rows at most. No thread stands twice.
 */
fun threadRows(titles: List<PaletteItem.ThreadItem>, messages: List<PaletteItem.MessageItem>, limit: Int): List<PaletteItem> {
  val rows = ArrayList<PaletteItem>(titles)
  val listed = titles.mapTo(HashSet()) { it.threadId }
  for (message in messages) if (listed.add(message.threadId)) rows += message
  return rows.take(limit.coerceAtLeast(0))
}

/** How many rows a section shows in [scope]: a few of each in All, many when it is the only one. */
fun limitFor(scope: PaletteScope): Int = if (scope == PaletteScope.ALL) 5 else 50

/** The sections of the palette. */
enum class PaletteSection { THREADS, SYMBOLS, FILES, TEXT, ACTIONS }

/**
 * Which sections [scope] searches. All searches the threads, the files and the actions, and not the text inside
 * files, which takes its own time; each other scope its own section alone.
 */
fun searches(scope: PaletteScope): Set<PaletteSection> = when (scope) {
  PaletteScope.ALL -> setOf(PaletteSection.THREADS, PaletteSection.SYMBOLS, PaletteSection.FILES, PaletteSection.ACTIONS)
  PaletteScope.THREADS -> setOf(PaletteSection.THREADS)
  PaletteScope.FILES -> setOf(PaletteSection.FILES)
  PaletteScope.TEXT -> setOf(PaletteSection.TEXT)
  PaletteScope.ACTIONS -> setOf(PaletteSection.ACTIONS)
}

/**
 * Where [query] stands in [text], for the amber marks of a row: the first place the trimmed query stands there
 * whole, case aside; when it does not (a file found by its letters in order), the place of each letter, the first
 * that fits; nothing for an empty query, and nothing when the letters are not all there.
 */
fun highlight(text: String, query: String): List<IntRange> {
  val wanted = query.trim()
  if (wanted.isEmpty() || text.isEmpty()) return emptyList()
  val at = text.indexOf(wanted, ignoreCase = true)
  if (at >= 0) return listOf(at until at + wanted.length)
  // Letter by letter only for letters: half of a character that takes two places is none.
  if (wanted.any { it.isSurrogate() }) return emptyList()
  val found = ArrayList<IntRange>(wanted.length)
  var next = 0
  for ((index, c) in text.withIndex()) {
    if (next < wanted.length && c.equals(wanted[next], ignoreCase = true)) {
      found += index..index
      next++
    }
  }
  return if (next == wanted.length) found else emptyList()
}

/**
 * How long ago [thenMs] was at [nowMs], as a row says it: `just now` under a minute, `5 min ago`, `1 hour ago`,
 * `3 hours ago`, `1 day ago`, `2 days ago`, and after thirty days the day as `12 Oct`, in [zone].
 */
fun ago(thenMs: Long, nowMs: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
  val minutes = (nowMs - thenMs) / 60_000
  fun some(count: Long, one: String) = if (count == 1L) "1 $one ago" else "$count ${one}s ago"
  return when {
    minutes < 1 -> "just now"
    minutes < 60 -> "$minutes min ago"
    minutes < 24 * 60 -> some(minutes / 60, "hour")
    minutes <= 30L * 24 * 60 -> some(minutes / (24 * 60), "day")
    else -> java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.ENGLISH).format(java.time.Instant.ofEpochMilli(thenMs).atZone(zone))
  }
}

/** What a search reads: the threads, the messages of threads (the query, how many threads at most, and of which threads), and the actions that can be run. */
class PaletteSources(
  val threads: List<J3Thread>,
  val messages: (query: String, limit: Int, only: Set<String>) -> List<PaletteItem.MessageItem> = { _, _, _ -> emptyList() },
  val commands: List<PaletteItem.CommandItem> = emptyList(),
  /** The files of the folder of the thread in front, by their paths from its top; null while there is no such folder. */
  val files: List<String>? = null,
  /** The settings entries that answer a query, so many at most ([j3.settings.settingItems]). */
  val settings: (query: String, limit: Int) -> List<PaletteItem.SettingItem> = { _, _ -> emptyList() },
  /** The lines of the files of the folder in front that hold a query ([searchText]): it reads files, and is asked only in the scope Text, for three characters or more, with a thread in front. */
  val text: (query: String) -> TextFound = { TextFound(emptyList(), false) },
  /** The names of the code that answer a query, for the folder in front, so many at most: from the code index, which is in memory. */
  val symbols: (query: String, limit: Int) -> List<PaletteItem.SymbolItem> = { _, _ -> emptyList() },
)

/** A symbol of the code index as a row. */
fun symbolItem(row: j3.code.SymbolRow): PaletteItem.SymbolItem = PaletteItem.SymbolItem(row.kind, row.name, row.repository, row.place, row.target)

/** What stands under the rows of Text when the search stopped at one of its limits. */
const val STOPPED_EARLY = "Stopped early: showing the first matches."

/** How long after the last key the text inside files is searched: typing on starts no search of its own. */
const val TEXT_PAUSE_MS = 150L

/** The lines a search of text found, as rows. */
fun textItems(found: TextFound): List<PaletteItem.TextItem> = found.hits.map { PaletteItem.TextItem(it.path, it.line, it.text, it.at) }

/**
 * The files among [paths] that answer [query], as the file menu of the message box finds them
 * ([j3.ui.chat.matchFiles]: a hit in the name before one that needs the folder), [limit] at most. Nothing for
 * nothing typed: a folder is not listed by opening the palette.
 */
fun fileItems(paths: List<String>, query: String, limit: Int): List<PaletteItem.FileItem> {
  val wanted = query.trim()
  return if (wanted.isEmpty() || limit <= 0) emptyList() else j3.ui.chat.matchFiles(paths, wanted, limit).map { PaletteItem.FileItem(it) }
}

/** What the Files and Text tabs say while no thread is in front: there is no folder to search. */
const val OPEN_A_THREAD = "Open a thread to search its files."
const val NO_MATCHES = "No matches"

/**
 * The one line under the field when there are no rows: [OPEN_A_THREAD] in Files and Text with no thread in front;
 * `<folder> moved; reattach the project` when the folder in front is no longer the one that was attached;
 * [NO_MATCHES] when [found], the rows for [ask], are none though something was asked that is searched; nothing while
 * nothing is typed in Files or Text, or fewer than three characters in Text, where nothing is searched.
 */
fun emptyLine(ask: PaletteAsk, where: PaletteWhere, found: PaletteResults): String? {
  val ofFolder = ask.scope == PaletteScope.FILES || ask.scope == PaletteScope.TEXT
  return when {
    ofFolder && where.folder == null -> OPEN_A_THREAD
    // Rows are missing because the folder was not read: said whether or not some were found before it was replaced.
    found.moved && where.folder != null -> j3.code.rootMovedLine(where.folder)
    found.all.isNotEmpty() -> null
    ofFolder && ask.query.isBlank() -> null
    ask.scope == PaletteScope.TEXT && ask.query.trim().length < TEXT_QUERY_MIN -> null
    else -> NO_MATCHES
  }
}

/** The text inside files is searched for this many characters or more. */
const val TEXT_QUERY_MIN = 3

/** What the palette's last line says of a file row that did not open: the folder [moved] ([j3.code.rootMovedLine]), or the file cannot be opened ([cannotOpen]). */
fun fileRefusal(path: String, folder: String, moved: Boolean): String = if (moved) j3.code.rootMovedLine(folder) else cannotOpen(path)

/**
 * Whether the palette may read and open under its folder now: it was a root of the code when the palette opened
 * ([wasRoot]) and is one still ([isRoot]), or it never was one; and it is the folder that [identity] says ([same]
 * asks the disk). Not for the UI thread.
 */
fun folderHeld(wasRoot: Boolean, isRoot: Boolean, identity: j3.code.RootIdentity?, same: (j3.code.RootIdentity) -> Boolean): Boolean =
  (!wasRoot || isRoot) && identity != null && same(identity)

/**
 * Tells once when the first reading of a folder's code ended: the names it found can be asked for then. [phase] is
 * where the index stood when the watch began; an index that was there then tells nothing. A later reading is not
 * told: the ask that follows the telling may start one itself.
 */
class IndexEnds(phase: j3.code.IndexPhase) {
  private var waiting = phase != j3.code.IndexPhase.READY

  /** The index stands at [now]: true when the first reading ended with this step. */
  @Synchronized
  fun at(now: j3.code.IndexPhase): Boolean {
    if (!waiting || now != j3.code.IndexPhase.READY) return false
    waiting = false
    return true
  }
}

/** What the palette's last line says when a file row could not be opened. */
fun cannotOpen(path: String): String = "$path cannot be opened: it is gone, or it is not inside the thread's folder."


/**
 * What [ask] finds in [from], for a user who is at [where]. Threads and their messages are those of the project of
 * the thread in front ([inProject]), chosen before any limit is applied; with the box ticked or nothing in front,
 * all of them. Reads only what it is given.
 */
fun searchPalette(ask: PaletteAsk, where: PaletteWhere, from: PaletteSources, nowMs: Long = System.currentTimeMillis(), project: (J3Thread) -> String = ::projectName): PaletteResults {
  val sections = searches(ask.scope)
  val limit = limitFor(ask.scope)
  // An archived thread is found by nothing: not its title, its messages, or its link.
  val threadsFound = j3.threads.listed(from.threads) { it.archivedAt }
  // A thread link names one thread: that thread is the answer, of whatever project, and the link is never searched as words.
  j3.ui.threadOfLink(ask.query)?.let { id ->
    val named = if (PaletteSection.THREADS !in sections) emptyList() else searchThreads(threadsFound.filter { it.id == id }, "", 1, nowMs, project)
    return PaletteResults(threads = named)
  }
  val threads = if (PaletteSection.THREADS !in sections) emptyList() else {
    val searched = threadsFound.filter { inProject(it, where, ask.allProjects) }
    val titles = searchThreads(searched, ask.query, limit, nowMs, project)
    val byId = searched.associateBy { it.id }
    // One row for a thread, the newest message of it; of the threads that are searched, and of no other.
    val messages = from.messages(ask.query, limit + titles.size, byId.keys).mapNotNull { hit ->
      val thread = byId[hit.threadId] ?: return@mapNotNull null
      hit.copy(detail = "${project(thread)} · ${ago(thread.updatedAt, nowMs)}")
    }
    threadRows(titles, messages, limit)
  }
  // Only with a thread in front: the files are those of the folder it works in.
  val files = if (PaletteSection.FILES !in sections || where.folder == null) emptyList() else fileItems(from.files.orEmpty(), ask.query, limit)
  // j3's actions first; the settings take what is left of the section.
  val actions: List<PaletteItem> = if (PaletteSection.ACTIONS !in sections) emptyList() else {
    val commands = searchCommands(from.commands, ask.query, limit)
    commands + if (commands.size >= limit) emptyList() else from.settings(ask.query, limit - commands.size)
  }
  // Files are read for this: only in its own scope, for words long enough, with a folder to read in.
  val text = if (PaletteSection.TEXT !in sections || where.folder == null || ask.query.trim().length < TEXT_QUERY_MIN) null else from.text(ask.query)
  // The names of the code the folder in front holds: of All only, which has no tab of their own.
  val symbols = if (PaletteSection.SYMBOLS !in sections || where.folder == null || ask.query.isBlank()) emptyList() else from.symbols(ask.query, limit).take(limit)
  return PaletteResults(threads = threads, files = files, text = text?.let(::textItems).orEmpty().take(limit), actions = actions, stoppedEarly = text?.stoppedEarly == true, symbols = symbols, moved = text?.moved == true)
}

/** The name a thread's project is shown and searched by. It asks the file system. */
fun projectName(thread: J3Thread): String =
  if (Scratch.isScratch(thread.projectPath)) "Scratch" else thread.projectPath.trimEnd('/').substringAfterLast('/').ifEmpty { thread.projectPath }

/** 0 when [text] starts with [wanted], 1 when a word of it does, 2 when it holds it anywhere, null when it does not. */
internal fun rank(text: String, wanted: String): Int? {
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
    // In small letters, as the board writes it: `j3 · settled`.
    val status = threadStatus(thread, nowMs = nowMs).label.lowercase()
    // The pull request of its branch, as last read: `j3 · settled · PR #45`.
    val pull = thread.pull?.let { "PR #${it.number}" }.orEmpty()
    PaletteItem.ThreadItem(thread.id, thread.title, listOf(project(thread), status, pull).filter { it.isNotEmpty() }.joinToString(" · "), threadStatus(thread, nowMs = nowMs))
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
private val NOT_COMMANDS = setOf("j3.Project", "j3.Branch", "j3.RunWidget", "j3.StopInBar", "j3.NewThreadInBar", "j3.SearchInBar", "j3.Palette", "j3.EditorTabsAdd")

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

/** The three keys of a row: Enter, ⌘Enter and ⌥Enter. */
enum class PaletteKey { OPEN, BESIDE, ADD }

/** What Enter does with the keys that are held: the command key is Ctrl on every system but a [mac]. */
internal fun enterKey(meta: Boolean, ctrl: Boolean, alt: Boolean, mac: Boolean = com.intellij.openapi.util.SystemInfoRt.isMac): PaletteKey =
  if (if (mac) meta else ctrl) PaletteKey.BESIDE else if (alt) PaletteKey.ADD else PaletteKey.OPEN

/** What a key does on a row. */
sealed interface PaletteAct {
  /** The tab of the thread; with [beside], in the column beside the tab in front. */
  data class OpenThread(val threadId: String, val beside: Boolean) : PaletteAct

  /** The thread, with Find in Thread on the words that found the message. */
  data class OpenMessage(val threadId: String, val query: String, val beside: Boolean) : PaletteAct

  /** The declaration [target], found again in its file as a click on a name finds it. */
  data class OpenSymbol(val target: j3.code.Target, val beside: Boolean) : PaletteAct

  /** The file of the folder of the thread in front, at its [line] when the row is a line of it. */
  data class OpenFile(val path: String, val line: Int?, val beside: Boolean) : PaletteAct

  data class Run(val actionId: String) : PaletteAct

  /** The page of the settings the entry is on. */
  data class OpenSetting(val pageId: String, val settingId: String) : PaletteAct

  /** [text] goes into the message box of [threadId] at the caret. Nothing is sent. */
  data class Mention(val threadId: String, val text: String) : PaletteAct
}

/**
 * What [key] does on the row [item], for a user who was at [where] when the palette opened and typed [query]; null
 * for a key that does not apply to the row: then nothing happens and the palette stays open.
 *
 * Enter opens a thread, a message's thread with Find in Thread on the query, a file, a file at the line of a text
 * row, runs an action, and opens the page of a setting. ⌘Enter opens threads, messages and files beside the tab in
 * front, and does nothing on an action or a setting. ⌥Enter puts the mention of a file (of a text row: of its file,
 * without the line) into the message box of the thread in front, and does nothing else: not on a thread, and not
 * with no thread in front.
 */
fun act(key: PaletteKey, item: PaletteItem, where: PaletteWhere, query: String): PaletteAct? {
  val beside = key == PaletteKey.BESIDE
  if (key == PaletteKey.ADD) {
    // Only what the message box can name goes into it, and only into the box of a thread that is in front.
    val path = when (item) {
      is PaletteItem.FileItem -> item.path
      is PaletteItem.TextItem -> item.path
      else -> return null
    }
    return where.threadId?.let { PaletteAct.Mention(it, j3.ui.chat.mention(path)) }
  }
  return when (item) {
    is PaletteItem.ThreadItem -> PaletteAct.OpenThread(item.threadId, beside)
    is PaletteItem.MessageItem -> PaletteAct.OpenMessage(item.threadId, query.trim(), beside)
    is PaletteItem.FileItem -> PaletteAct.OpenFile(item.path, null, beside)
    is PaletteItem.TextItem -> PaletteAct.OpenFile(item.path, item.line, beside)
    is PaletteItem.SymbolItem -> PaletteAct.OpenSymbol(item.target, beside)
    is PaletteItem.CommandItem -> if (beside) null else PaletteAct.Run(item.actionId)
    is PaletteItem.SettingItem -> if (beside) null else PaletteAct.OpenSetting(item.pageId, item.settingId)
  }
}

/**
 * The column a row opens in with ⌘Enter, when the middle has [columns] columns of tabs and the tab in front is in
 * the column [front], counted from 0: the one to its right, or for the last column the one to its left. A split
 * that exists is used again; null when there is one column, and a split to the right is made then. Never a third.
 */
fun besideColumn(columns: Int, front: Int): Int? = when {
  columns < 2 || front !in 0 until columns -> null
  front < columns - 1 -> front + 1
  else -> front - 1
}

/** The palette as the board draws it, in the board's own pixels. */
const val PALETTE_WIDTH = 720
const val PALETTE_MAX_HEIGHT = 560
const val PALETTE_TOP = 90

/**
 * How high the palette is for [sections] (the number of rows of each section that has rows) and [lines] single
 * lines under them (`No matches`, `Stopped early…`): its tab row, its field and its last line, and between them
 * the heads and the rows; never more than [PALETTE_MAX_HEIGHT], where the rows scroll.
 */
fun paletteHeight(sections: List<Int>, lines: Int, sizes: KitSizes = kitSize(kitType())): Int {
  val frame = 3 * sizes.controlH + 3 * KitSpace.s2 + KitSpace.s1
  val rows = sections.size + sections.sum() + lines.coerceAtLeast(0)
  return (frame + rows * sizes.row1).coerceAtMost(PALETTE_MAX_HEIGHT)
}
