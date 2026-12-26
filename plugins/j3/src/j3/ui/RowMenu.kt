package j3.ui

import j3.threads.J3Thread
import j3.threads.ThreadState

/*
 * The menu of a thread's row (board `RowMenu`), the pure part: what it lists for a thread, what each entry of
 * `Copy` puts on the clipboard, and the link of a thread. Nothing here draws, and nothing asks the file system.
 */

/** What an entry of the row's menu does. */
enum class RowAct {
  RENAME, PIN, UNPIN, MARK_UNREAD, MARK_READ, LABEL, REVIEWER, COPY, COPY_LINK, COPY_FOLDER, COPY_BRANCH, COPY_SESSION,
  SETTLE, REOPEN, ARCHIVE, NEW_ON_BRANCH, CONTINUE, TERMINAL, BROWSER, PREVIEW, DELETE
}

/** One entry: what it does, its [text], whether a line stands above it ([lineAbove]), and the entries it opens ([sub]). */
data class RowMenuEntry(
  val act: RowAct, val text: String, val lineAbove: Boolean = false, val sub: List<RowMenuEntry> = emptyList(),
  /** The entry opens a list that is not made of entries (the swatches of the labels): it is drawn with the mark of one that opens. */
  val opens: Boolean = false,
  /** Why the entry cannot be pressed now: it is dim, and says this under its words. Null for one that can. */
  val why: String? = null,
)

/** The link of the thread [id]: `j3://thread/<id>`. It names the thread and nothing else: no account, no machine, no folder. */
fun threadLink(id: String): String = "$THREAD_LINK$id"

/**
 * The id of the thread that [link] names; null for anything that is not exactly `j3://thread/<id>`: another scheme,
 * another host, more of a path, a query or a fragment, an id of other characters than letters, digits, `-`, `_`,
 * `.` and `:`, or one over 100 characters. A link says which thread to open, and can say nothing else.
 */
fun threadOfLink(link: String): String? {
  if (link.length > 4 * LINK_ID_MAX) return null
  val asked = link.trim()
  if (!asked.startsWith(THREAD_LINK)) return null
  val id = asked.substring(THREAD_LINK.length)
  return id.takeIf { it.length in 1..LINK_ID_MAX && it.all { c -> c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '_' || c == '.' || c == ':' } && it != "." && it != ".." }
}

private const val THREAD_LINK = "j3://thread/"
private const val LINK_ID_MAX = 100

/**
 * The menu of the row of [thread], top to bottom as the board draws it. [unread] says the row is drawn unread;
 * [scratch] that the thread has no project. An entry that has nothing to act on is left out.
 */
fun rowMenu(
  thread: J3Thread, unread: Boolean, scratch: Boolean, browser: Boolean = false, preview: Boolean = false,
  /** `Continue in Terminal` (#30); null for a thread that cannot. */
  terminal: j3.ui.chat.VisitEntry? = null,
): List<RowMenuEntry> {
  val out = ArrayList<RowMenuEntry>()
  val there = if (inTerminal(thread)) j3.ui.chat.visitWord("row.first") else null
  out += RowMenuEntry(RowAct.RENAME, "Rename")
  out += if (thread.pinned) RowMenuEntry(RowAct.UNPIN, "Unpin") else RowMenuEntry(RowAct.PIN, "Pin")
  // Unread means "a finished turn not looked at": a thread that has finished none has nothing to mark, and a settled
  // thread is never unread ([isUnread]): the board's menu of a settled thread has neither entry.
  if (thread.lastEndAt != null && thread.state != ThreadState.SETTLED) out += if (unread) RowMenuEntry(RowAct.MARK_READ, "Mark Read") else RowMenuEntry(RowAct.MARK_UNREAD, "Mark Unread")
  out += RowMenuEntry(RowAct.LABEL, "Colour label", opens = true)
  if (!thread.isReview) out += RowMenuEntry(RowAct.REVIEWER, "Reviewer…", opens = true)
  out += RowMenuEntry(RowAct.COPY, "Copy", sub = listOf(
    RowMenuEntry(RowAct.COPY_LINK, "Thread link"), RowMenuEntry(RowAct.COPY_FOLDER, "Folder path"), RowMenuEntry(RowAct.COPY_BRANCH, "Branch"), RowMenuEntry(RowAct.COPY_SESSION, "Agent session id"),
  ).filter { copyValue(if (scratch) thread.copy(branch = null) else thread, it.act) != null })
  val steps = ArrayList<RowMenuEntry>()
  // A settled thread's menu gains Archive, first of its own steps (board `Archive`, 1).
  if (j3.threads.canArchive(thread)) steps += RowMenuEntry(RowAct.ARCHIVE, "Archive")
  when (thread.state) {
    ThreadState.SETTLED -> steps += RowMenuEntry(RowAct.REOPEN, "Reopen")
    ThreadState.IDLE -> steps += RowMenuEntry(RowAct.SETTLE, "Settle", why = there)
    else -> {}
  }
  if (!scratch && thread.branch != null) steps += RowMenuEntry(RowAct.NEW_ON_BRANCH, "New Thread on This Branch")
  // Not on the board: kept from the menu before it, so that nothing that could be reached is lost.
  if (!scratch && j3.projects.threadStarted(thread)) steps += RowMenuEntry(RowAct.CONTINUE, "Continue in New Thread")
  if (terminal != null) steps += RowMenuEntry(RowAct.TERMINAL, "Continue in Terminal", why = terminal.why)
  if (browser) steps += RowMenuEntry(RowAct.BROWSER, "Open Browser…")
  if (preview) steps += RowMenuEntry(RowAct.PREVIEW, "Open Preview…")
  steps.firstOrNull()?.let { steps[0] = it.copy(lineAbove = true) }
  out += steps
  out += RowMenuEntry(RowAct.DELETE, "Delete…", lineAbove = true, why = there)
  return out
}

/** What the entry [act] of `Copy` puts on the clipboard for [thread]; null for an entry that copies nothing. The agent's session id is that id alone. */
fun copyValue(thread: J3Thread, act: RowAct): String? = when (act) {
  RowAct.COPY_LINK -> threadLink(thread.id)
  RowAct.COPY_FOLDER -> thread.workDir
  RowAct.COPY_BRANCH -> thread.branch
  RowAct.COPY_SESSION -> thread.sessionId
  else -> null
}

/**
 * Whether the row of [thread] is drawn unread: a turn of it ended since it was last looked at and it is not
 * [inFront], or the user marked it unread while it is in front (it stays so until its tab is left, and after). A
 * settled thread and one that finished no turn are never unread. While a background subagent of the thread runs, the
 * end of a turn does not make it unread: the thread still works. The user's own mark stays: the store writes it as
 * the mark for later, or as a last look at the time 0.
 */
fun isUnread(thread: J3Thread, inFront: Boolean): Boolean {
  val finished = thread.lastEndAt ?: return false
  return thread.state == ThreadState.IDLE && (thread.unreadWhenLeft || ((thread.liveWork == 0 || thread.readAt == 0L) && !inFront && finished > thread.readAt))
}

/** What a click on a link in a message does. */
sealed interface LinkAct {
  data class Browse(val url: String) : LinkAct
  data class Thread(val id: String) : LinkAct
  data object Nothing : LinkAct
}

/** What a click on the link [url] does: an address of the web opens in the browser, a thread link opens its thread in this j3, anything else nothing. */
fun linkAct(url: String): LinkAct {
  if (j3.ui.web.decideLink(url, local = false, j3.ui.web.LinkButton.PRIMARY, modifier = false, j3.settings.LinkOpen.SYSTEM, browser = false) != j3.ui.web.LinkTarget.NOTHING) {
    return LinkAct.Browse(url)
  }
  return threadOfLink(url)?.let { LinkAct.Thread(it) } ?: LinkAct.Nothing
}
