package j3.sessions

import java.io.IOException
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * The process facts of live work (#79 Call 5), behind a seam: the real one reads `ProcessHandle` and `lsof`, a test
 * gives a table of its own. Evidence (a writer of a file) and authority (a kept identity) are apart: only a kept
 * identity, or a member retained under it, is ever signalled, and never the agent, j3, their ancestors or pid 1.
 */

/** What a look at the system found: the whole answer, a failed look, or an answer that proves nothing. */
sealed interface Observed<out T> {
  data class Complete<T>(val value: T) : Observed<T>
  data object Failed : Observed<Nothing>
  data object Ambiguous : Observed<Nothing>
}

/** One process as the table gives it now. [start] is the JDK's start instant; null when the system does not say. */
interface ProcHandle {
  val pid: Long
  val start: Instant?
  fun alive(): Boolean
  fun parent(): ProcHandle?
  fun children(): List<ProcHandle>
  /** Whether the process is of the user that runs j3. */
  fun sameUser(): Boolean
  /** SIGTERM. The runtime compares the start of the handle before it sends (#79 Gate 0c). */
  fun term(): Boolean
  /** SIGKILL, as [term]. */
  fun kill(): Boolean
}

/** The processes of the system. */
interface ProcessTable {
  /** The living process [pid]; null when there is none. */
  fun of(pid: Long): ProcHandle?
  /** The processes that hold [path] open for writing: `lsof`, with a time limit. */
  fun writers(path: Path): Observed<Set<Long>>
  /** The processes whose standard output (descriptor 1) is [path], open for writing. */
  fun stdoutWriters(path: Path): Observed<Set<Long>> = writers(path)
  /** j3's own process. */
  fun self(): ProcHandle?
  /**
   * The file that [path] names, by its real folder, with no link followed in its own name: a regular file, else
   * null. Failed when the file system could not say.
   */
  fun realFile(path: Path): Observed<Path?> = try {
    if (!java.nio.file.Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS).isRegularFile) Observed.Complete(null)
    // A link in a folder of the path, or a second name of the file, names some other task's file: nothing.
    else if (!taskFileUnlinked(path)) Observed.Complete(null)
    else Observed.Complete(path.parent?.toRealPath()?.resolve(path.fileName))
  }
  catch (_: java.nio.file.NoSuchFileException) {
    Observed.Complete(null)
  }
  catch (_: java.io.IOException) {
    Observed.Failed
  }
  catch (_: SecurityException) {
    Observed.Failed
  }
}

/** The process of an agent, as its connection started it: its identity, when the runtime gave its start. */
data class AgentProcess(val identity: ProcIdentity)

/** What a signal did. */
enum class SignalResult { SENT, FAILED, GONE, REFUSED }

/** The most steps up from a process to the agent, and the most processes looked at under a member. */
private const val ANCESTORS_MAX = 64
private const val MEMBERS_MAX = 256

/** The identity of [handle]: its pid and its start. Null when the system gives no start: such a process has no authority. */
fun identityOf(handle: ProcHandle): ProcIdentity? = handle.start?.let { ProcIdentity(handle.pid, it) }

/** The living process of [identity]: the same pid with the same start, at full precision. Null when it is gone or another. */
fun freshHandle(table: ProcessTable, identity: ProcIdentity): ProcHandle? =
  table.of(identity.pid)?.takeIf { it.start == identity.start && it.alive() }

/** Whether [handle] has [ancestor] above it, by its living parents, at most [ANCESTORS_MAX] steps up. */
fun descends(handle: ProcHandle, ancestor: ProcIdentity): Boolean {
  var at = handle.parent()
  var steps = 0
  while (at != null && steps++ < ANCESTORS_MAX) {
    if (at.pid == ancestor.pid) return at.start == ancestor.start
    at = at.parent()
  }
  return false
}

/** The pids that are never a target: the agent and its ancestors, j3 and its ancestors, and pid 1. */
fun forbiddenPids(table: ProcessTable, agent: ProcIdentity?): Set<Long> {
  val out = HashSet<Long>()
  out += 1L
  fun up(from: ProcHandle?) {
    var at = from
    var steps = 0
    while (at != null && steps++ < ANCESTORS_MAX) {
      out += at.pid
      at = at.parent()
    }
  }
  up(table.self())
  if (agent != null) {
    out += agent.pid
    up(table.of(agent.pid))
  }
  return out
}

/**
 * The root of a task's output file [output] (#79 Call 5, with Gate 0b): of the writers that `lsof` names, the one
 * whose parent is no writer; every other writer must descend from it. Each writer must be a descendant of the agent
 * [agent], of the same user, not the agent, and must not have begun before it. Complete with null when nothing
 * writes; Ambiguous when the writers prove no single root; Failed when the look failed. [listedAt] is the time, in
 * epoch milliseconds, taken before the listing: a writer that began at it or later is refused.
 */
fun findRoot(table: ProcessTable, agent: ProcIdentity, output: Path, listedAt: Long = System.currentTimeMillis()): Observed<ProcIdentity?> {
  val pids = when (val listed = table.writers(output)) {
    is Observed.Complete -> listed.value
    Observed.Failed -> return Observed.Failed
    Observed.Ambiguous -> return Observed.Ambiguous
  }
  if (pids.isEmpty()) return Observed.Complete(null)
  if (agent.pid in pids) return Observed.Ambiguous
  val handles = pids.map { table.of(it) ?: return Observed.Failed }
  for (h in handles) {
    val start = h.start ?: return Observed.Ambiguous
    // A process that began after the listing started cannot be the writer that it named: the writer ended, and
    // its pid went to this one.
    if (start.toEpochMilli() >= listedAt) return Observed.Ambiguous
    if (!h.sameUser() || start.isBefore(agent.start) || !descends(h, agent)) return Observed.Ambiguous
  }
  val roots = handles.filter { h -> h.parent()?.pid !in pids }
  if (roots.size != 1) return Observed.Ambiguous
  val root = identityOf(roots.single()) ?: return Observed.Ambiguous
  if (handles.any { it.pid != root.pid && !descends(it, root) }) return Observed.Ambiguous
  return Observed.Complete(root)
}

/**
 * [findRoot] for the output file of the task [taskId] of the agent session [sessionId] only; any other path finds
 * nothing. Evidence only: a command under the same agent can make the path name another command's file between
 * these looks, or give the file a name of its own. [rootOfCommand] gives authority.
 */
fun rootOfTask(table: ProcessTable, agent: ProcIdentity, outputPath: String, taskId: String, sessionId: String?): Observed<ProcIdentity?> {
  taskPlace(outputPath, taskId, sessionId) ?: return Observed.Complete(null)
  // The file itself, by its real folder, with no link followed in its own name: a substituted path names nothing.
  val named = try { Path.of(outputPath) } catch (_: java.nio.file.InvalidPathException) { return Observed.Complete(null) }
  val real = when (val found = table.realFile(named)) {
    is Observed.Complete -> found.value ?: return Observed.Complete(null)
    Observed.Failed -> return Observed.Failed
    Observed.Ambiguous -> return Observed.Ambiguous
  }
  taskPlace(real.toString(), taskId, sessionId) ?: return Observed.Complete(null)
  return findRoot(table, agent, real, System.currentTimeMillis())
}

/** A time from [from] to [to], both in epoch milliseconds and both in it. */
data class CallWindow(val from: Long, val to: Long) {
  /** Whether [at] is in this time made wider by [before] at its start and [after] at its end. */
  fun holds(at: java.time.Instant, before: Long, after: Long): Boolean = at.toEpochMilli() in (from - before)..(to + after)
}

/**
 * How much earlier than the first sight of its call a command's process may begin (j3 can read the call late), and
 * how much later than its start, in milliseconds. None later: the agent starts the process before it tells j3 of it.
 * Linux counts a start from a boot time in whole seconds, so it reads up to a second early there: the first covers that.
 */
const val ROOT_SLACK_BEFORE_MS = 2_000L
const val ROOT_SLACK_AFTER_MS = 0L

/** How far under the agent a command's own process is: the agent, `claude`, the command's shell (#79 Gate 0b). */
private const val ROOT_DEPTH_MAX = 2

/** The most processes under the agent that one look for a command's process reads. */
private const val SUBTREE_MAX = 1_024

/**
 * The processes at most [ROOT_DEPTH_MAX] steps under the agent [agent] that began in [window] (made wider by [before]
 * and [after]) and whose parent did not begin in it: the tops of what began then. A process further down is what a
 * command started, never a command's own process. Failed when the agent is gone; Ambiguous when a process there
 * gives no start, a listing of children may be cut, or there are more than [SUBTREE_MAX].
 */
fun newTops(table: ProcessTable, agent: ProcIdentity, window: CallWindow, before: Long, after: Long): Observed<List<ProcIdentity>> {
  val top = freshHandle(table, agent) ?: return Observed.Failed
  val out = ArrayList<ProcIdentity>()
  val queue = ArrayDeque<Triple<ProcHandle, Boolean, Int>>()
  queue.addLast(Triple(top, false, 0))
  var seen = 0
  while (queue.isNotEmpty()) {
    val (parent, parentIn, depth) = queue.removeFirst()
    val children = parent.children()
    // The real table lists at most [MEMBERS_MAX] children: a full list may miss the command's own process.
    if (children.size >= MEMBERS_MAX) return Observed.Ambiguous
    for (child in children) {
      if (++seen > SUBTREE_MAX) return Observed.Ambiguous
      val start = child.start ?: return Observed.Ambiguous
      val inside = window.holds(start, before, after)
      if (inside && !parentIn) out += ProcIdentity(child.pid, start)
      if (depth + 1 < ROOT_DEPTH_MAX) queue.addLast(Triple(child, inside, depth + 1))
    }
  }
  return Observed.Complete(out)
}

/**
 * Whether a process between the agent [agent] and [root] began in the time of one of the calls [others]: [root] is then
 * what that call's command started, also when j3 does not know that command's process. The times are
 * made wider by [before] and [after], as for the root: j3 can read a call late. An agent whose own process began that
 * close to a call gives no root either: it only gets the ask. True also when the parents do not lead to the agent: a
 * parent can exit meanwhile, and what cannot be traced to the agent can be another command's.
 */
private fun startedByAnother(table: ProcessTable, agent: ProcIdentity, root: ProcIdentity, others: List<CallWindow>, before: Long, after: Long): Boolean {
  var at = freshHandle(table, root)?.parent()
  var steps = 0
  while (at != null && steps++ < ANCESTORS_MAX) {
    val start = at.start ?: return true
    if (at.pid == agent.pid) return start != agent.start
    if (others.any { it.holds(start, before, after) }) return true
    at = at.parent()
  }
  return true
}

/**
 * The root of the background command of the call whose time is [window] (#79 Call 5; Codex on cdf589a2bac5). The
 * authority is the start of the command, not a file:
 * - Under the agent [agent], the root began in [window] (made wider by [before] and [after]) with a parent that did
 *   not ([newTops]). Others can have begun beside it: the agent starts helpers of its own in the first seconds of a
 *   session (#80). Then the root is the only one of them whose standard output is the output file; with none, or
 *   with two, there is no root.
 * - That process began in none of [others], the times of the agent's other calls that started background work. So a
 *   process of another command is never the root, also when the command's own process has ended.
 *   Nor did a process between it and the agent begin in one of them, and its parents lead to the agent ([startedByAnother]).
 * - Its standard output is the output file: a hook or a server of the agent writes to the agent, not to a file.
 * - The output file is evidence only: [rootOfTask] must name the same process. A file that a command replaced, or a
 *   second name of another command's file, names another process, and so gives no root.
 * Ambiguous until [now] is past the end of the wider [window]: a process can still begin in it.
 */
fun rootOfCommand(
  table: ProcessTable, agent: ProcIdentity, outputPath: String, taskId: String, sessionId: String?,
  window: CallWindow, others: List<CallWindow>, now: Long,
  before: Long = ROOT_SLACK_BEFORE_MS, after: Long = ROOT_SLACK_AFTER_MS,
): Observed<ProcIdentity?> {
  if (now <= window.to + after) return Observed.Ambiguous
  val evidence = when (val found = rootOfTask(table, agent, outputPath, taskId, sessionId)) {
    is Observed.Complete -> found.value ?: return found
    else -> return found
  }
  val tops = when (val found = newTops(table, agent, window, before, after)) {
    is Observed.Complete -> found.value
    Observed.Failed -> return Observed.Failed
    Observed.Ambiguous -> return Observed.Ambiguous
  }
  if (evidence !in tops) return Observed.Ambiguous
  if (others.any { it.holds(evidence.start, before, after) }) return Observed.Ambiguous
  if (startedByAnother(table, agent, evidence, others, before, after)) return Observed.Ambiguous
  val named = try { Path.of(outputPath) } catch (_: java.nio.file.InvalidPathException) { return Observed.Ambiguous }
  when (val out = table.stdoutWriters(named)) {
    is Observed.Complete -> if (tops.filter { it.pid in out.value } != listOf(evidence)) return Observed.Ambiguous
    Observed.Failed -> return Observed.Failed
    Observed.Ambiguous -> return Observed.Ambiguous
  }
  // Still the same process after every look.
  if (freshHandle(table, evidence) == null) return Observed.Ambiguous
  return Observed.Complete(evidence)
}

/**
 * The members of the root [root] now: each retained member that still lives with its start, and what such a member
 * started, found under it while it lives. A process that no retained member started is not one. A child stays a
 * member when its parent ends. The pids of [forbidden] are never members.
 */
fun retainedMembers(table: ProcessTable, root: ProcIdentity, retained: Set<ProcIdentity>, forbidden: Set<Long>): Set<ProcIdentity> {
  val out = LinkedHashSet<ProcIdentity>()
  val queue = ArrayDeque<Pair<ProcIdentity, ProcHandle>>()
  // While the root lives, a retained member must still descend from it: a set that holds anything else (a bug, a
  // stale member) gives nothing more. With the root gone, the members it had stay: they were found under it.
  val rootLives = freshHandle(table, root) != null
  for (member in retained + root) {
    if (member.pid in forbidden) continue
    val h = freshHandle(table, member) ?: continue
    if (!h.sameUser()) continue
    if (rootLives && member != root && !descends(h, root)) continue
    if (out.add(member)) queue.addLast(member to h)
  }
  // Ruling 19: with the root gone the set is frozen. Nothing is found under the members any more: what they start
  // now was never seen under the living root.
  if (!rootLives) return out
  while (queue.isNotEmpty() && out.size < MEMBERS_MAX) {
    val (parent, h) = queue.removeFirst()
    val children = h.children()
    // Read again after the listing: a parent whose pid went to another process meanwhile, or a root that ended,
    // gives no child (the children listed may be the new process's).
    if (freshHandle(table, parent) == null || freshHandle(table, root) == null) continue
    for (child in children) {
      if (out.size >= MEMBERS_MAX) break
      if (child.pid in forbidden || !child.sameUser()) continue
      val id = identityOf(child) ?: continue
      // A child starts after its parent, and its parent is still this parent.
      if (id.start.isBefore(parent.start) || child.parent()?.pid != parent.pid) continue
      if (out.add(id)) queue.addLast(id to child)
    }
  }
  return out
}

/**
 * Sends SIGTERM ([force] false) or SIGKILL to [target], only when it is the root [root] or a member retained under it
 * ([retained]), lives now with the same start, is of the same user, is not in [forbidden] (the agent, j3, their
 * ancestors, pid 1), and, while the root lives, still descends from it. Anything else is refused and nothing is sent.
 */
fun signalMember(table: ProcessTable, target: ProcIdentity, root: ProcIdentity, retained: Set<ProcIdentity>, forbidden: Set<Long>, force: Boolean): SignalResult {
  if (target.pid <= 1 || target.pid in forbidden) return SignalResult.REFUSED
  if (target != root && target !in retained) return SignalResult.REFUSED
  val h = freshHandle(table, target) ?: return SignalResult.GONE
  if (!h.sameUser()) return SignalResult.REFUSED
  if (target != root && freshHandle(table, root) != null && !descends(h, root)) return SignalResult.REFUSED
  return try {
    if (if (force) h.kill() else h.term()) SignalResult.SENT else SignalResult.FAILED
  }
  catch (_: RuntimeException) {
    SignalResult.FAILED
  }
}

/** The real table: `ProcessHandle` and `lsof`. Not for the UI thread. */
object RealProcesses : ProcessTable {
  private val user: String? by lazy { ProcessHandle.current().info().user().orElse(null) }

  private class Real(val h: ProcessHandle) : ProcHandle {
    override val pid: Long get() = h.pid()
    override val start: Instant? = h.info().startInstant().orElse(null)
    override fun alive() = h.isAlive
    override fun parent(): ProcHandle? = h.parent().orElse(null)?.let(::Real)
    // Bounded: a process with more children than a stop ever keeps gives no more than that.
    override fun children(): List<ProcHandle> = h.children().limit(MEMBERS_MAX.toLong()).map<ProcHandle>(::Real).toList()
    override fun sameUser() = user != null && h.info().user().orElse(null) == user
    override fun term() = h.destroy()
    override fun kill() = h.destroyForcibly()
  }

  override fun of(pid: Long): ProcHandle? = ProcessHandle.of(pid).orElse(null)?.takeIf { it.isAlive }?.let(::Real)
  override fun self(): ProcHandle = Real(ProcessHandle.current())

  /** `lsof -nP -Fpfa -- <path>` (Linux names the descriptor only when it is asked for), at most [LSOF_LIMIT_MS]; a process counts that has a descriptor open for writing. */
  override fun writers(path: Path): Observed<Set<Long>> = listWriters(path, ::lsofWriters)

  override fun stdoutWriters(path: Path): Observed<Set<Long>> = listWriters(path, ::lsofStdoutWriters)

  private fun listWriters(path: Path, parse: (String) -> Set<Long>): Observed<Set<Long>> {
    val lister = try {
      ProcessBuilder(lsofProgram(), "-nP", "-Fpfa", "--", path.toString()).redirectErrorStream(true).start()
    }
    catch (_: IOException) {
      return Observed.Failed
    }
    try {
      try { lister.outputStream.close() } catch (_: IOException) {}
      val text = java.util.concurrent.atomic.AtomicReference<String>()
      // At most [LSOF_MAX_BYTES]: more than that is no answer about one file.
      val reader = Thread({
        try {
          val bytes = lister.inputStream.readNBytes(LSOF_MAX_BYTES + 1)
          if (bytes.size <= LSOF_MAX_BYTES) text.set(String(bytes, Charsets.UTF_8))
        }
        catch (_: IOException) {}
      }, "j3-lsof-output")
      reader.isDaemon = true
      reader.start()
      val deadline = System.nanoTime() + LSOF_LIMIT_MS * 1_000_000
      if (!lister.waitFor(LSOF_LIMIT_MS, TimeUnit.MILLISECONDS)) return Observed.Failed
      reader.join(((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(1))
      val out = text.get() ?: return Observed.Failed
      // lsof says 1, with no word, when no process has the file open; any word with a failure is an error.
      if (lister.exitValue() != 0 && out.isNotBlank()) return Observed.Failed
      if (lister.exitValue() !in setOf(0, 1)) return Observed.Failed
      return Observed.Complete(parse(out))
    }
    finally {
      if (lister.isAlive) lister.destroyForcibly()
    }
  }

  private const val LSOF_LIMIT_MS = 2_000L
  private const val LSOF_MAX_BYTES = 256 * 1024
}

/** Where the systems keep `lsof`: macOS first, then Linux. Fixed places, so that no `PATH` can name another program. */
private val LSOF_PLACES = listOf("/usr/sbin/lsof", "/usr/bin/lsof")

/** The `lsof` of this system: the first of [places] that can be run. The first place when there is none, and its start then fails. */
internal fun lsofProgram(places: List<String> = LSOF_PLACES): String =
  places.firstOrNull { java.nio.file.Files.isExecutable(Path.of(it)) } ?: places.first()

/** The pids of `lsof -Fpfa` output that hold a descriptor open for writing (`aw` or `au`). */
fun lsofWriters(text: String): Set<Long> {
  val out = HashSet<Long>()
  var pid: Long? = null
  for (line in text.lineSequence()) {
    when {
      line.startsWith("p") -> pid = line.substring(1).toLongOrNull()
      line == "aw" || line == "au" -> pid?.let { out += it }
    }
  }
  return out
}

/** The pids of `lsof -Fpfa` output whose descriptor 1 is open for writing (`aw` or `au`). */
fun lsofStdoutWriters(text: String): Set<Long> {
  val out = HashSet<Long>()
  var pid: Long? = null
  var fd: String? = null
  for (line in text.lineSequence()) {
    when {
      line.startsWith("p") -> { pid = line.substring(1).toLongOrNull(); fd = null }
      line.startsWith("f") -> fd = line.substring(1)
      (line == "aw" || line == "au") && fd == "1" -> pid?.let { out += it }
    }
  }
  return out
}
