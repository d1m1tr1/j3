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

  /** Notes that [key] was added at [at], unless it was noted before. */
  fun added(key: String, at: Long = System.currentTimeMillis()) = synchronized(lock) {
    val kept = read() ?: return@synchronized
    if (key !in kept.added) write(kept.copy(added = kept.added + (key to at)))
  }

  /** When [key] was added; null when j3 did not note it (a project from before) or the file cannot be read. */
  fun addedAt(key: String): Long? = synchronized(lock) { read()?.added?.get(key) }

  /** The first thread of [key] has started. */
  fun markStarted(key: String) = synchronized(lock) {
    val kept = read() ?: return@synchronized
    if (key !in kept.started) write(kept.copy(started = kept.started + key))
  }

  /**
   * Whether the project [key] has had no thread yet: none of [threads] of it has started, and none that started was
   * noted. A started thread found here is noted, so it counts after it is deleted. A file that cannot be read says
   * nothing is known: false, and the first steps are not drawn.
   */
  fun hasNoThreadYet(key: String, threads: List<J3Thread>): Boolean {
    if (threads.any { threadStarted(it) && it.projectPath.trimEnd('/').ifEmpty { "/" } == key }) {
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
fun homeAsTilde(path: String, home: String = System.getProperty("user.home")): String {
  val top = home.trimEnd('/')
  return when {
    top.isEmpty() -> path
    path == top -> "~"
    path.startsWith("$top/") -> "~" + path.removePrefix(top)
    else -> path
  }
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
    val key = project.trimEnd('/').ifEmpty { "/" }
    val found = openTabs().firstOrNull { id -> threadOf(id)?.let { it.projectPath.trimEnd('/').ifEmpty { "/" } == key && it.worktreePath == null } == true && isEmpty(id) }
    val id = found ?: create(key)
    // [wanted] is asked in the step that opens the tab: a pick or a change of tab made meanwhile wins.
    if (open(id, wanted)) id else null
  }
}
