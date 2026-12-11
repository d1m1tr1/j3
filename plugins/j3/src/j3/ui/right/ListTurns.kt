package j3.ui.right

/**
 * When a folder is listed. An ask waits [gatherMs], counted from the first ask, so that asks in a row are one list and
 * a stream of them cannot hold it off. One list runs at a time, and an ask while it runs gives one more after it.
 * After a list that took long the next one waits as long as that list took, [restMaxMs] at most: an agent that runs one
 * command after another in a large repository does not keep git busy all the time. Times are given, in milliseconds of
 * any one clock, so a test needs none. Used on one thread.
 */
class ListTurns(private val gatherMs: Long = 500, private val restMaxMs: Long = 5_000) {
  private var wanted: Long? = null
  private var runsSince: Long? = null
  private var restsUntil = Long.MIN_VALUE

  /** A list is asked for. With [atOnce] it does not wait for more asks: the first list of a folder, or a press of the user. */
  fun asked(now: Long, atOnce: Boolean = false) {
    val at = if (atOnce) now else now + gatherMs
    wanted = minOf(wanted ?: at, at)
  }

  /** When the next list starts; null when none is wanted or one runs. */
  fun startsAt(): Long? = if (runsSince != null) null else wanted?.let { maxOf(it, restsUntil) }

  /** A list starts: every ask before this moment is answered by it. */
  fun started(now: Long) {
    wanted = null
    runsSince = now
  }

  fun ended(now: Long) {
    val since = runsSince ?: return
    runsSince = null
    restsUntil = now + minOf(now - since, restMaxMs)
  }
}

/** Whether what was [read] is another list than the one [before]: only then the rows can be others. A list that failed changes no row. */
fun changesRows(before: FolderList?, read: FolderRead): Boolean = read is FolderRead.Listed && read.list != before
