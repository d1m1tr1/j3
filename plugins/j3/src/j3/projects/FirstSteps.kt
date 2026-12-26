package j3.projects

import j3.J3Paths
import j3.threads.J3Thread
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Whether [thread] has ever begun to work: an agent session was made for it, or a turn began or ended. */
fun threadStarted(thread: J3Thread): Boolean = thread.sessionId != null || thread.turnStartedAt != null || thread.finishedAt != null

/**
 * What j3 keeps about projects for their first steps: when each was added, and which have had their first thread.
 * A flag with the project, not a count of threads: deleting the first thread does not bring the first steps back.
 * Keys are the projects as the chooser names them ([j3.repos.projectKeyOf]). Reads and writes a small file: not for
 * the UI thread.
 */
class FirstSteps(private val file: Path = J3Paths.home().resolve("first-steps.json")) {
  @Serializable
  private data class Kept(val added: Map<String, Long> = emptyMap(), val started: Set<String> = emptySet())

  private val json = Json { ignoreUnknownKeys = true }
  private val lock = Any()

  private val _revision = kotlinx.coroutines.flow.MutableStateFlow(0)

  /** Goes up when an add was noted: a tab that is open on the project reads its time again. */
  val revision: kotlinx.coroutines.flow.StateFlow<Int> = _revision

  /** Null when the file is there and cannot be read: nothing is known then, and nothing is written over it. */
  private fun read(): Kept? = try {
    if (!Files.exists(file)) Kept() else json.decodeFromString(Kept.serializer(), Files.readString(file))
  }
  catch (_: Exception) {
    null
  }

  private fun write(kept: Kept) {
    Files.createDirectories(file.parent)
    val temp = file.resolveSibling(file.fileName.toString() + ".tmp")
    Files.writeString(temp, json.encodeToString(Kept.serializer(), kept))
    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
  }

  /** Notes that [key] was added at [at]. The newest add counts: a project that was removed and added again says this add. */
  fun added(key: String, at: Long = System.currentTimeMillis()) = synchronized(lock) {
    val kept = read() ?: return@synchronized
    if (kept.added[key] != at) {
      write(kept.copy(added = kept.added + (key to at)))
      _revision.value++
    }
  }

  /** When [key] was added; null when j3 did not note it (a project from before) or the file cannot be read. */
  fun addedAt(key: String): Long? = synchronized(lock) { read()?.added?.get(key) }

  /** The first thread of [key] has started. */
  fun markStarted(key: String) = synchronized(lock) {
    val kept = read() ?: return@synchronized
    if (key !in kept.started) write(kept.copy(started = kept.started + key))
  }

  /** Takes [markStarted] back: the thread that was to be the first of [key] did not start. */
  fun forgetStarted(key: String) = synchronized(lock) {
    val kept = read() ?: return@synchronized
    if (key in kept.started) write(kept.copy(started = kept.started - key))
  }

  /**
   * Whether the project [key] has had no thread yet: none of [threads] of it has started, and none that started was
   * noted. A started thread found here is noted, so it counts after it is deleted. A file that cannot be read says
   * nothing is known: false, and the first steps are not drawn.
   */
  fun hasNoThreadYet(key: String, threads: List<J3Thread>): Boolean {
    if (threads.any { threadStarted(it) && j3.noEndSlash(it.projectPath) == key }) {
      markStarted(key)
      return false
    }
    val kept = synchronized(lock) { read() } ?: return false
    return key !in kept.started
  }
}

/** `Added just now`, `Added 5 minutes ago`, `Added 2 hours ago`, `Added 3 days ago`: since [at], at [now], in milliseconds. */
fun addedWhen(at: Long, now: Long): String {
  val minutes = (now - at).coerceAtLeast(0) / 60_000
  fun said(count: Long, one: String) = "Added $count $one${if (count == 1L) "" else "s"} ago"
  return when {
    minutes < 1 -> "Added just now"
    minutes < 60 -> said(minutes, "minute")
    minutes < 60 * 24 -> said(minutes / 60, "hour")
    else -> said(minutes / (60 * 24), "day")
  }
}

/** [path] with the home folder [home] written as `~`. */
fun homeAsTilde(path: String, home: String = j3.userHome(), windows: Boolean = j3.agents.ON_WINDOWS): String {
  val top = home.trimEnd('/')
  val shown = when {
    top.isEmpty() -> path
    path == top -> "~"
    path.startsWith("$top/") -> "~" + path.removePrefix(top)
    else -> path
  }
  return j3.shownFullPath(shown, windows)
}

/**
 * The new-thread tab of a project, as adding a folder, starting a clone and picking a project with no thread ask for
 * it: an open tab of that project whose thread has no message yet comes forward; otherwise one is made. One ask at a
 * time, so two quick asks make one tab. [openTabs] are the thread ids of the open tabs, newest first.
 */
class FirstTab(
  private val openTabs: suspend () -> List<String>,
  private val threadOf: (String) -> J3Thread?,
  private val isEmpty: (String) -> Boolean,
  private val create: suspend (project: String) -> String,
  /** Opens the tab of the thread when the check given is still true in that same step; returns whether it opened. */
  private val open: suspend (String, () -> Boolean) -> Boolean,
) {
  private val one = Mutex()

  /** Brings forward or makes the tab of [project] (a folder) and opens it. Returns the id of its thread. */
  suspend fun show(project: String, wanted: () -> Boolean = { true }): String? = one.withLock {
    val key = j3.noEndSlash(project)
    val found = openTabs().firstOrNull { id -> threadOf(id)?.let { j3.noEndSlash(it.projectPath) == key && it.worktreePath == null } == true && isEmpty(id) }
    val id = found ?: create(key)
    // [wanted] is asked in the step that opens the tab: a pick or a change of tab made meanwhile wins. So is whose
    // the thread is: one that went to another project meanwhile is not opened as this project's.
    if (open(id) { threadOf(id)?.projectPath?.let { j3.noEndSlash(it) } == key && wanted() }) id else null
  }
}

/**
 * In how many milliseconds what [addedWhen] says of [at] changes next, at [now]: at the end of the minute, of the
 * hour, of the day it counts in. Never nothing: a clock that went back is looked at again in a minute.
 */
fun addedChangesIn(at: Long, now: Long): Long {
  val since = (now - at).coerceAtLeast(0)
  val step = when {
    since < 3_600_000L -> 60_000L
    since < 86_400_000L -> 3_600_000L
    else -> 86_400_000L
  }
  return step - since % step
}

/**
 * Opens the new-thread tab of a project that was just added or is being cloned, and moves the chooser to it, as one
 * step: only while the chooser and the tab in front are as they were when the user asked ([asked]). A project picked
 * or a tab brought forward meanwhile wins: then nothing opens and the chooser stays. [tabChanges] counts the changes
 * of the tab in front; [front] is the thread in sight; [picked] runs after the chooser moved, in the same step.
 */
class FirstOpener(
  private val chooser: j3.repos.ProjectChooser, private val tabChanges: () -> Long, private val tabs: FirstTab,
  private val front: () -> String?, private val picked: () -> Unit,
) {
  /** The chooser and the count of tab changes when the user asked for a project. */
  class Asked(val seen: j3.repos.ProjectChooser.Seen, val tabs: Long)

  /** The thread whose tab was opened, and the chooser as that opening left it. */
  class Shown(val threadId: String, val seen: j3.repos.ProjectChooser.Seen)

  /** Taken when the user asks, before anything is read or made. */
  fun asked(): Asked = Asked(chooser.seen(), tabChanges())

  /**
   * Moves the chooser to [project] and opens its tab, in the step [FirstTab] opens tabs in, while nothing changed
   * since [asked]. Null when something did: nothing opened and the chooser is where the user left it. Not on the UI thread.
   */
  suspend fun show(project: String, asked: Asked): Shown? {
    val key = j3.noEndSlash(project)
    // Looked at before anything is made: a pick that is known already makes no thread.
    if (chooser.seen().revision != asked.seen.revision || tabChanges() != asked.tabs) return null
    var after: j3.repos.ProjectChooser.Seen? = null
    val id = tabs.show(key) {
      // The check and the move of the chooser are one step of the chooser; the tab opens right after, in this same step.
      val still = chooser.bring(asked.seen, asked.tabs, tabChanges) { after = chooser.pick(key, front()) }
      if (still) picked()
      still
    } ?: return null
    return after?.let { Shown(id, it) }
  }
}
