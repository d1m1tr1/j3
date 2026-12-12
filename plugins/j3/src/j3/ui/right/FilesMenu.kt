package j3.ui.right

import j3.changes.FileChange

/** What can be done with a row of Files. */
enum class FileAct {
  OPEN, OPEN_RIGHT, EDIT, ADD, NEW, NEW_FILE, NEW_FOLDER, CUT, COPY, PASTE, COPY_PATH, PATH_WHOLE, PATH_INSIDE, PATH_NAME,
  RENAME, TRASH, CHANGES, HISTORY, ROLL_BACK, OPEN_IN, FINDER, TERMINAL, DEFAULT_APP, EXPAND_BELOW, RELOAD,
}

/** What a row is: a file, a folder, a link, or the project's own folder. */
enum class RowKind { FILE, FOLDER, LINK, TOP }

/** What an act is about, as it was when the menu opened. [path] is from the top of the folder; empty for the top row. */
data class FileTarget(val root: FilesRoot, val path: String, val kind: RowKind, val ignored: Boolean)

/** What is known for the menu, from memory alone. [built] holds the acts that exist. */
data class MenuFacts(
  val repository: Boolean, val thread: Boolean, val change: FileChange?, val changesKnown: Boolean, val ownTab: Boolean, val clipboard: Boolean,
  val built: Set<FileAct>,
  /** Whether a terminal can open for the thread: false for a settled one. */
  val terminal: Boolean = true,
  /** Whether Git has read the folder, so that the history of a file can be shown. */
  val history: Boolean = true,
  /** Whether the last read of the changes failed: then nothing is known of them. */
  val changesProblem: Boolean = false,
  /** Whether the list of the changes was not cut: then a file that is not in it has no change. */
  val listWhole: Boolean = true,
)

/** One entry. [why] is why it cannot be used; null for one that can. [icon] is a file of `icons/j3/menu`. */
data class FileEntry(val act: FileAct, val text: String, val icon: String?, val lineAbove: Boolean, val why: String?, val sub: List<FileEntry> = emptyList())

const val WHY_NO_TEXT = "This file has no text to edit."
const val WHY_TOP_STAYS = "The project's own folder stays where it is."
const val WHY_NO_THREAD_ADD = "Open a thread to add a file to its message."
const val WHY_NO_FILES_TO_PASTE = "There are no files to paste."
const val WHY_SETTLED = "This thread is settled."

/** The words and the picture of each act, as the board has them. */
private fun look(act: FileAct, fileManager: String): Pair<String, String?> = when (act) {
  FileAct.OPEN -> "Open" to "page"
  FileAct.OPEN_RIGHT -> "Open to the Right" to "split"
  FileAct.EDIT -> "Edit File" to "edit"
  FileAct.ADD -> "Add to Message" to "message"
  FileAct.NEW -> "New" to "plus"
  FileAct.NEW_FILE -> "File" to "page"
  FileAct.NEW_FOLDER -> "Folder" to "folder"
  FileAct.CUT -> "Cut" to "cut"
  FileAct.COPY -> "Copy" to "copy"
  FileAct.PASTE -> "Paste" to "paste"
  FileAct.COPY_PATH -> "Copy Path" to null
  FileAct.PATH_WHOLE -> "Whole path" to null
  FileAct.PATH_INSIDE -> "Path in the project" to null
  FileAct.PATH_NAME -> "File name" to null
  FileAct.RENAME -> "Rename" to "renameRow"
  FileAct.TRASH -> "Move to Trash…" to "trash"
  FileAct.CHANGES -> "Show Changes" to "diff"
  FileAct.HISTORY -> "History" to "history"
  FileAct.ROLL_BACK -> "Roll Back…" to "undo"
  FileAct.OPEN_IN -> "Open In" to "folder"
  FileAct.FINDER -> fileManager to "folder"
  FileAct.TERMINAL -> "Terminal" to "terminal"
  FileAct.DEFAULT_APP -> "Default app" to "page"
  FileAct.EXPAND_BELOW -> "Expand All Below" to "expand"
  FileAct.RELOAD -> "Reload from Disk" to "reload"
}

/** The entries of a submenu, by the act that opens it. */
private val SUBS = mapOf(
  FileAct.NEW to listOf(FileAct.NEW_FILE, FileAct.NEW_FOLDER),
  FileAct.COPY_PATH to listOf(FileAct.PATH_WHOLE, FileAct.PATH_INSIDE, FileAct.PATH_NAME),
  FileAct.OPEN_IN to listOf(FileAct.FINDER, FileAct.TERMINAL, FileAct.DEFAULT_APP),
)

/** The groups of the menu of a file, with a line between two of them. */
private val FILE_GROUPS = listOf(
  listOf(FileAct.OPEN, FileAct.OPEN_RIGHT, FileAct.EDIT), listOf(FileAct.ADD), listOf(FileAct.NEW),
  listOf(FileAct.CUT, FileAct.COPY, FileAct.PASTE, FileAct.COPY_PATH), listOf(FileAct.RENAME, FileAct.TRASH),
  listOf(FileAct.CHANGES, FileAct.HISTORY, FileAct.ROLL_BACK), listOf(FileAct.OPEN_IN, FileAct.RELOAD),
)

/** The groups of the menu of a folder and of the top row. */
private val FOLDER_GROUPS = listOf(
  listOf(FileAct.NEW), listOf(FileAct.ADD), listOf(FileAct.CUT, FileAct.COPY, FileAct.PASTE, FileAct.COPY_PATH), listOf(FileAct.RENAME, FileAct.TRASH),
  listOf(FileAct.EXPAND_BELOW, FileAct.OPEN_IN, FileAct.RELOAD),
)

/**
 * The menu of [target] (board `Files`, frames 2 and 3): its entries in order, with their words, pictures, lines and
 * why one cannot be used. An act that is not [MenuFacts.built] has no entry, and a submenu with no entry has none.
 * [fileManager] is the name of the system's file manager.
 */
fun filesMenu(target: FileTarget, facts: MenuFacts, fileManager: String = "Finder"): List<FileEntry> {
  val folder = target.kind == RowKind.FOLDER || target.kind == RowKind.TOP
  fun shown(act: FileAct): Boolean = act in facts.built && when (act) {
    FileAct.NEW -> !target.ignored
    FileAct.CHANGES, FileAct.HISTORY, FileAct.ROLL_BACK -> facts.repository && !folder
    else -> true
  }
  fun why(act: FileAct): String? = if (touchesGit(target.path)) WHY_GIT else when (act) {
    FileAct.EDIT -> WHY_NO_TEXT.takeIf { opensInOwnTab(target.path.substringAfterLast('/')) }
    FileAct.ADD -> WHY_NO_THREAD_ADD.takeIf { !facts.thread }
    FileAct.CUT, FileAct.RENAME, FileAct.TRASH -> WHY_TOP_STAYS.takeIf { target.kind == RowKind.TOP }
    FileAct.PASTE -> WHY_NO_FILES_TO_PASTE.takeIf { !facts.clipboard }
    FileAct.TERMINAL -> WHY_SETTLED.takeIf { !facts.terminal }
    FileAct.CHANGES -> changesOffer(facts)
    FileAct.HISTORY -> if (facts.change?.untracked == true) WHY_NOT_IN_GIT else WHY_GIT_NOT_READ.takeIf { !facts.history }
    FileAct.ROLL_BACK -> j3.git.rollBackOffer(facts.change, facts.changesKnown && !facts.changesProblem, facts.listWhole)
    else -> null
  }
  fun entry(act: FileAct, lineAbove: Boolean): FileEntry? {
    val sub = SUBS[act]?.let { acts -> acts.filter { shown(it) }.map { entry(it, false)!! } }
    if (!shown(act) || sub?.isEmpty() == true) return null
    val (text, icon) = look(act, fileManager)
    return FileEntry(act, text, icon, lineAbove, why(act), sub.orEmpty())
  }
  val out = ArrayList<FileEntry>()
  for (group in if (folder) FOLDER_GROUPS else FILE_GROUPS) {
    val start = out.size
    for (act in group) entry(act, lineAbove = out.size == start && out.isNotEmpty())?.let { out += it }
  }
  return out
}

/** The key of [act], as the menu shows it on a Mac ([mac]) and elsewhere; null for an act with no key. */
fun keyOf(act: FileAct, mac: Boolean): String? {
  val command = if (mac) "⌘" else "Ctrl+"
  val shift = if (mac) "⇧" else "Shift+"
  return when (act) {
    FileAct.OPEN -> if (mac) "↩" else "Enter"
    FileAct.OPEN_RIGHT -> if (mac) "⇧↩" else "Shift+Enter"
    FileAct.EDIT -> "F4"
    FileAct.NEW_FILE -> command + "N"
    FileAct.CUT -> command + "X"
    FileAct.COPY -> command + "C"
    FileAct.PASTE -> command + "V"
    FileAct.PATH_WHOLE -> if (mac) "⇧⌘C" else "Ctrl+Shift+C"
    FileAct.RENAME -> shift + "F6"
    FileAct.TRASH -> if (mac) "⌫" else "Backspace"
    FileAct.CHANGES -> command + "D"
    else -> null
  }
}

/** The key of [act] for Swing: the key code and its modifiers, with the command key of a Mac ([mac]) or Ctrl. */
fun keyStrokeOf(act: FileAct, mac: Boolean): javax.swing.KeyStroke? {
  val command = if (mac) java.awt.event.InputEvent.META_DOWN_MASK else java.awt.event.InputEvent.CTRL_DOWN_MASK
  val shift = java.awt.event.InputEvent.SHIFT_DOWN_MASK
  fun key(code: Int, modifiers: Int = 0) = javax.swing.KeyStroke.getKeyStroke(code, modifiers)
  return when (act) {
    FileAct.OPEN -> key(java.awt.event.KeyEvent.VK_ENTER)
    FileAct.OPEN_RIGHT -> key(java.awt.event.KeyEvent.VK_ENTER, shift)
    FileAct.EDIT -> key(java.awt.event.KeyEvent.VK_F4)
    FileAct.NEW_FILE -> key(java.awt.event.KeyEvent.VK_N, command)
    FileAct.CUT -> key(java.awt.event.KeyEvent.VK_X, command)
    FileAct.COPY -> key(java.awt.event.KeyEvent.VK_C, command)
    FileAct.PASTE -> key(java.awt.event.KeyEvent.VK_V, command)
    FileAct.PATH_WHOLE -> key(java.awt.event.KeyEvent.VK_C, command or shift)
    FileAct.RENAME -> key(java.awt.event.KeyEvent.VK_F6, shift)
    FileAct.TRASH -> key(java.awt.event.KeyEvent.VK_BACK_SPACE)
    FileAct.CHANGES -> key(java.awt.event.KeyEvent.VK_D, command)
    else -> null
  }
}

/** The path that [act] copies of the row at [path] (empty for the top row) of [folder]: the whole path, the path from the folder's top, or the last name. */
fun copiedPath(act: FileAct, folder: String, path: String): String {
  val top = folder.trimEnd('/').ifEmpty { "/" }
  return when (act) {
    FileAct.PATH_INSIDE -> path.ifEmpty { "." }
    FileAct.PATH_NAME -> (if (path.isEmpty()) top else path).substringAfterLast('/')
    else -> if (path.isEmpty()) top else "$top/$path"
  }
}

/** A mention of the folder at [path] in a message: `@src/share/`, with backticks round a name with a space. */
fun folderMention(path: String): String = j3.ui.chat.mention(path.trimEnd('/') + "/")

const val WHY_GIT = "Git keeps this folder for itself."

/** Whether [path] is `.git` or lies in it, at any depth and in any case of its letters. */
fun touchesGit(path: String): Boolean = path.split('/').any { it.equals(".git", ignoreCase = true) }

/**
 * Why a row of [kind] is not opened outside j3, as the disk has it now: it [exists], is a [link], is a [folder].
 * A link is never followed out; a row that is another kind than the menu saw is not acted on. Null when it can be.
 */
fun outsideRefusal(kind: RowKind, exists: Boolean, link: Boolean, folder: Boolean): String? = when {
  !exists && !link -> "It is gone."
  link -> "It is a link now, and j3 does not follow it out."
  (kind == RowKind.FOLDER || kind == RowKind.TOP) != folder -> "It is another kind of file now."
  else -> null
}

const val WHY_NO_CHANGES = "This file has no changes."
const val WHY_NO_THREAD_CHANGES = "Open a thread to see its changes."
const val WHY_CHANGES_READING = "The changes are being read."
const val WHY_CHANGES_FAILED = "The changes could not be read."
const val WHY_GIT_NOT_READ = "Git has not read this folder yet."
const val WHY_NOT_IN_GIT = "This file is not in Git."

/** Why Show Changes is dim for a file with [facts]; null when it can be used. */
fun changesOffer(facts: MenuFacts): String? = when {
  !facts.thread -> WHY_NO_THREAD_CHANGES
  facts.changesProblem -> WHY_CHANGES_FAILED
  !facts.changesKnown -> WHY_CHANGES_READING
  facts.change == null -> WHY_NO_CHANGES
  else -> null
}

/**
 * The scope in which Changes shows [change], when it shows [shown] now: the scope stays when it has the file. A
 * committed change is not in Uncommitted, and what this turn changed is not known from memory: then Since start.
 */
fun scopeFor(change: FileChange, shown: ChangeScope): ChangeScope = when (shown) {
  ChangeScope.UNCOMMITTED -> if (change.committed) ChangeScope.SINCE_START else shown
  ChangeScope.THIS_TURN -> ChangeScope.SINCE_START
  else -> shown
}

/** The change of the file at [path] among [changes]; null for none. */
fun changeOf(path: String, changes: List<FileChange>): FileChange? = changes.firstOrNull { it.path == path }

/**
 * Why the diff of [path] is not shown for a row of [folder], when the thread works in [workDir] now and [path]
 * resolves inside it to [resolved] (null: not inside). The folder and the file must be those the menu saw: a path
 * that became a link leads to another file. Null when it can be shown.
 */
fun changeTargetRefusal(workDir: String, folder: String, resolved: String?, path: String): String? = when {
  workDir.trimEnd('/') != folder.trimEnd('/') -> "The thread works in another folder now."
  resolved == null -> "$path is not inside the thread's folder, so it is not shown."
  resolved != path -> "$path is a link now: its diff is not shown."
  else -> null
}

/**
 * Whether a file at [path] that is not among the changes since the start has none, so that Roll Back is dim from
 * memory: the list [sinceStart] was read, did not fail and names every file, and no repository of [repos] (paths
 * from the folder's top) inside the folder holds the file. Otherwise the read of Git decides.
 */
fun rollBackListWhole(path: String, sinceStart: j3.changes.ThreadChanges?, repos: List<String>): Boolean =
  sinceStart != null && sinceStart.problem == null && sinceStart.notListed == 0 && sinceStart.unnamed == 0 &&
  repos.none { it.isNotEmpty() && (path == it || path.startsWith("$it/")) }
