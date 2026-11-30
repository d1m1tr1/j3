package j3.repos

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The project chooser of the top bar. A pick of the user and a move that follows the front are made in one serial
 * place: each change raises the revision, and a move decided against an older revision is dropped
 * ([follow]). So a project picked while a move was being decided is never overwritten.
 */
class ProjectChooser {
  /** The chooser as one look saw it: [filter], its [revision], and the thread that was in front at the last pick. */
  data class Seen(val filter: String?, val revision: Long, val frontAtChoice: String?)

  private val lock = Any()
  private val _filter = MutableStateFlow<String?>(null)
  private var revision = 0L
  private var frontAtChoice: String? = null

  /** The chosen project; null for all projects. Changed only through [pick] and [follow]. */
  val filter: StateFlow<String?> = _filter

  fun seen(): Seen = synchronized(lock) { Seen(_filter.value, revision, frontAtChoice) }

  /** A pick of the user: [path] (null for all projects), made with the thread [front] in sight. Returns the chooser as this pick left it. */
  fun pick(path: String?, front: String?): Seen = synchronized(lock) {
    frontAtChoice = front
    _filter.value = path
    revision++
    seen()
  }

  /** Moves the chooser to [next] when nothing changed it since [seen]. Returns whether it moved. */
  fun follow(seen: Seen, next: String?): Boolean = synchronized(lock) {
    if (revision != seen.revision) return false
    _filter.value = next
    revision++
    true
  }

  /**
   * One look of the follower at [front], the thread it was told is in front, when [last] was at the look before and
   * [inFrontNow] is in front at this moment. A look at a thread that is no longer in front comes late: it decides
   * nothing and forgets nothing. Otherwise the chooser follows as [chooserFollows] and [filterAfterFront] say, unless
   * a pick was made since this look began. Returns whether the chooser moved.
   */
  fun look(front: ThreadRef?, last: ThreadRef?, inFrontNow: () -> String?): Boolean = synchronized(lock) {
    // What is in front is asked in the same step as the move: a pick waits for this look, and then stands.
    if (front?.id != inFrontNow()) return false
    val seen = seen()
    val follows = chooserFollows(front, last, seen.frontAtChoice)
    // Another thread came to the front: the pick was not made with it in sight.
    if (front?.id != seen.frontAtChoice) forgetFront(seen)
    if (!follows) return false
    val next = filterAfterFront(front, seen.filter)
    next != seen.filter && follow(seen, next)
  }

  /**
   * Carries out a choice seen as [seen], made with the tab [frontBefore] in front (any mark of the tab in front that
   * changes with every change of tab, of a thread's or not): [bring] runs only when the chooser
   * was not picked or moved since and the same tab is still in front ([frontNow], asked in the same step). A pick that
   * comes meanwhile waits for this step and then stands. Returns whether [bring] ran.
   */
  fun bring(seen: Seen, frontBefore: Any?, frontNow: () -> Any?, bring: () -> Unit): Boolean = synchronized(lock) {
    if (revision != seen.revision || frontNow() != frontBefore) return false
    bring()
    true
  }

  /** Forgets the thread that was in front at the last pick, unless the chooser was picked again since [seen]. */
  fun forgetFront(seen: Seen) = synchronized(lock) {
    if (revision == seen.revision) frontAtChoice = null
  }
}

/**
 * Whether a thread with the folder [projectPath] is of the project [chosen] as the chooser names it. [scratch] is what
 * the file system said of that folder; null when it was not asked, and then the thread is not known to be of the choice.
 */
fun stillOfChoice(projectPath: String?, scratch: Boolean?, chosen: String): Boolean =
  projectPath != null && scratch != null && projectKeyOf(projectPath, scratch) == chosen

/**
 * The thread the windows are about, and the tab thread and chooser it was worked out for, as one value. An action
 * reads it once ([actionThread]), so it never pairs one thread with another thread's context.
 */
class PlaceSelection {
  data class Selected(val thread: String?, val tab: String?, val filter: String?)

  private val _current = MutableStateFlow(Selected(null, null, null))
  val current: StateFlow<Selected> = _current

  fun publish(thread: String?, tab: String?, filter: String?) {
    _current.value = Selected(thread, tab, filter)
  }

  /** The selected thread when it was worked out for [tab] and [filter] as they are now; else none ([j3.repos.actionThread]). */
  fun actionThread(tab: String?, filter: String?): String? {
    val now = _current.value
    return actionThread(now.thread, now.tab to now.filter, tab, filter)
  }
}
