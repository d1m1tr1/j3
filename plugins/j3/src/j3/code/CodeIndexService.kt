package j3.code

import java.nio.file.Path
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/**
 * A root's files as a listing gives them: [files] never read yet, whether that is all there is ([complete]), and the
 * paths git reports as changed or untracked ([dirty]); null where that is not known, and then a worktree shares
 * nothing with its main checkout.
 */
class RootListing(val files: List<Listed>, val complete: Boolean, val dirty: Set<String>? = null)

/**
 * How the service reaches the disk: the listing of a root and a reader of it. An implementation answers only for
 * the folder it is asked for, follows no link and reads nothing outside it. A listing through git gives blob ids
 * and the dirty paths; [DiskFiles] walks the folder and gives neither.
 */
interface RootFiles {
  fun list(root: String): RootListing

  fun reader(root: String, listed: List<String>, limits: IndexLimits): RootReader

  /**
   * As [reader], for a root that must still be the folder it was when it was attached ([identity]): the folder the
   * reader opens is compared with it, and another folder at the root's path is not read. An implementation that
   * cannot compare reads nothing.
   */
  fun reader(root: String, listed: List<String>, limits: IndexLimits, identity: RootIdentity): RootReader = NoReader
}

/** The disk by a walk of the folder: no link followed, no folder of dependencies entered. */
object DiskFiles : RootFiles {
  override fun list(root: String): RootListing = listDisk(Path.of(root)).let { RootListing(it.files, it.complete) }

  override fun reader(root: String, listed: List<String>, limits: IndexLimits): RootReader = DiskReader(Path.of(root), listed, limits)

  override fun reader(root: String, listed: List<String>, limits: IndexLimits, identity: RootIdentity): RootReader = DiskReader(Path.of(root), listed, limits, expected = identity)
}

/**
 * The indexes of the roots in use: built and refreshed on [dispatcher] and never on the calling thread, one build
 * per root at a time, held in memory only, at most [maxRoots] of them (the least recently used is dropped).
 *
 * A root is read when it is first asked for and again when [refresh] is called: at once when forced (a turn of a
 * thread ended, the window got the focus), else not sooner than [refreshEvery] milliseconds after the last reading
 * began (a tab in front). There is no watcher. A file that parses broken keeps the names of its last clean parse
 * for a minute. A worktree whose main checkout is among the roots takes from it the files git says are the same
 * in both and parses only the others.
 *
 * Only folders that [roots] names are ever listed or read, each through [files]. Every method may be called from
 * any thread and none of them waits for a build. What [view] gives is an immutable value: a click reads one
 * consistent state however many refreshes pass meanwhile. [dispatcher] must run what it is given on another thread
 * than the caller's. Listeners are called on the thread that brought the change about: a thread of the dispatcher,
 * or the caller of [refresh] or [forget]; one that draws goes to its own thread itself.
 *
 * Bounds that are not strict: a root being read is kept until its reading is done, so more than [maxRoots] can be
 * held while many are read at once; and a reading that was told to end goes on to the end of the file it is at,
 * beside a new reading of the same root should one be asked for at that moment (its result is thrown away).
 */
class CodeIndexService(
  private val roots: () -> List<CodeRoot>,
  private val clock: () -> Long,
  private val dispatcher: Executor,
  private val files: RootFiles = DiskFiles,
  private val parserOf: (String) -> LanguageParser? = ::parserFor,
  private val limits: IndexLimits = IndexLimits(),
  private val maxRoots: Int = MAX_ROOTS,
  private val refreshEvery: Long = REFRESH_MILLIS,
) {
  private class Job {
    @Volatile
    var cancelled = false
  }

  private class Entry(val root: String) {
    var state: IndexState? = null
    var view: IndexView? = null
    var blobs: Map<String, String> = emptyMap()
    var stamps: Map<String, FileStamp> = emptyMap()
    var shared: Set<String> = emptySet()

    /** A worktree's main checkout as it was when the worktree last took its shared files from it. */
    var sharedFrom: IndexState? = null
    var dirty: Set<String>? = null
    var running: Job? = null
    var again = false
    var lastStarted = 0L
    var used = 0L
    var counts: Map<Lang, Int> = emptyMap()
    var skipped: Map<String, Skip> = emptyMap()
    var capped = false
    var capSaid = false
    var failed = false
    val waiters = ArrayList<CompletableFuture<IndexView>>()

    /** Worktrees that wait for this root, their main checkout, to be read first. */
    val after = LinkedHashSet<Entry>()

    @Volatile
    var done = 0

    @Volatile
    var total = 0
  }

  /** What a worktree needs of its main checkout, taken in one piece. */
  private class Base(val state: IndexState, val blobs: Map<String, String>, val stamps: Map<String, FileStamp>, val dirty: Set<String>?)

  private class Built(
    val state: IndexState, val view: IndexView, val blobs: Map<String, String>, val stamps: Map<String, FileStamp>, val shared: Set<String>, val dirty: Set<String>?,
    val counts: Map<Lang, Int>, val sharedFrom: IndexState?,
  )

  /** What is left to do for a root that was dropped, taken from its entry in one piece. */
  private class Dropped(val root: String, val waiters: List<CompletableFuture<IndexView>>, val after: List<Entry>)

  private val lock = Any()
  private val entries = HashMap<String, Entry>()
  private var tick = 0L
  private val listeners = CopyOnWriteArrayList<(String) -> Unit>()

  private fun known(root: String): CodeRoot? = roots().firstOrNull { it.root == root }

  /** Must hold [lock]. The entry of [root], made when there is none, marked as just used. */
  private fun touch(root: String): Entry {
    val entry = entries.getOrPut(root) { Entry(root) }
    entry.used = ++tick
    return entry
  }

  /** Must hold [lock]. Ends what [entry] was doing and takes those who wait on it. */
  private fun detach(entry: Entry): Dropped {
    entry.running?.cancelled = true
    val dropped = Dropped(entry.root, ArrayList(entry.waiters), ArrayList(entry.after))
    entry.waiters.clear()
    entry.after.clear()
    return dropped
  }

  /** Must hold [lock]. Drops the least recently used roots beyond the bound; one that is being read is kept until it is done. Gives those dropped. */
  private fun trim(): List<Dropped> {
    val dropped = ArrayList<Dropped>()
    while (entries.size > maxOf(1, maxRoots)) {
      val oldest = entries.values.filter { it.running == null }.minByOrNull { it.used } ?: break
      entries.remove(oldest.root)
      dropped += detach(oldest)
    }
    return dropped
  }

  /** Outside [lock]: those who waited for a dropped root learn it, and worktrees that waited for it are read without it. */
  private fun release(dropped: List<Dropped>) {
    for (one in dropped) {
      for (waiter in one.waiters) waiter.completeExceptionally(CancellationException("the index of ${one.root} was dropped"))
      for (waiting in one.after) start(waiting.root, force = true, expected = waiting)
      changed(one.root)
    }
  }

  private fun changed(root: String) {
    for (listener in listeners) {
      try {
        listener(root)
      }
      catch (_: Exception) {
      }
    }
  }

  /** Calls [listener] with a root whenever what [status] or [view] gives of it has changed. Gives what takes the listener away again. */
  fun onChange(listener: (root: String) -> Unit): () -> Unit {
    listeners += listener
    return { listeners.remove(listener) }
  }

  /**
   * Asks for [root] to be read: at once when there is no index of it yet or when [force] is set, else only when the
   * last reading began [refreshEvery] milliseconds ago or longer. While a reading runs, a forced call has it run
   * once more afterwards. False when the root is not among the roots; nothing is read then.
   */
  fun refresh(root: String, force: Boolean = false): Boolean = start(root, force, null)

  /** As [refresh]; with [expected], only when the root's entry is still that one: what was forgotten meanwhile is not started again. */
  private fun start(root: String, force: Boolean, expected: Entry?): Boolean {
    val all = roots()
    val known = all.firstOrNull { it.root == root }
    if (known == null) {
      // No longer a root: whoever waits on the entry that was to be started again is told.
      if (expected != null) drop(expected)
      return false
    }
    val job = Job()
    val entry: Entry
    val dropped: List<Dropped>
    synchronized(lock) {
      if (expected != null && entries[root] !== expected) return false
      entry = touch(root)
      // A worktree's main checkout is in use as long as the worktree is.
      known.mainCheckout?.let { base -> entries[base]?.used = ++tick }
      if (entry.running != null) {
        if (force) entry.again = true
        return true
      }
      val now = clock()
      if (!force && entry.view != null && now - entry.lastStarted in 0 until refreshEvery) return true
      entry.running = job
      entry.lastStarted = now
      entry.done = 0
      entry.total = 0
      dropped = trim()
    }
    release(dropped)
    changed(root)
    try {
      dispatcher.execute { run(known, entry, job) }
    }
    catch (e: RejectedExecutionException) {
      finish(entry, job, null, e)
    }
    return true
  }

  /** The index of [root] as it is now, or null while there is none. Marks the root as used. */
  fun view(root: String): IndexView? = synchronized(lock) {
    val entry = entries[root] ?: return null
    entry.used = ++tick
    entry.view
  }

  /**
   * The index of [root] once there is one: at once when it is there (a refresh is asked for beside it, by the rule
   * of [refresh]), else when the first reading is done. Fails when the root is not among the roots, and when it is
   * forgotten or dropped before it was read.
   */
  fun ready(root: String): CompletableFuture<IndexView> {
    if (known(root) == null) return CompletableFuture.failedFuture(IllegalArgumentException("not a root: $root"))
    val future = CompletableFuture<IndexView>()
    val entry: Entry
    val have = synchronized(lock) {
      entry = touch(root)
      val view = entry.view
      if (view == null) entry.waiters += future
      view
    }
    if (have != null) future.complete(have)
    // Only the entry the waiter was put down on is started: a root forgotten meanwhile has told its waiters and is not read again for them.
    if (!start(root, false, entry)) future.completeExceptionally(CancellationException("the index of $root was dropped"))
    return future
  }

  /**
   * The indexes a file of [root] resolves into, the root's own first, once all of them are there: the thread's own
   * folder and the project's other repositories ([viewsFor]). A root that cannot be read is left out, unless it is [root] itself.
   */
  fun readyViews(root: String): CompletableFuture<List<IndexView>> {
    val all = roots()
    val known = all.firstOrNull { it.root == root } ?: return CompletableFuture.failedFuture(IllegalArgumentException("not a root: $root"))
    val asked = viewsFor(known, all).take(maxOf(1, maxRoots)).map { ready(it.root) }
    return CompletableFuture.allOf(*asked.map { it.handle { _, _ -> null } }.toTypedArray()).thenApply {
      val own = asked[0].join()
      listOf(own) + asked.drop(1).mapNotNull { if (it.isCompletedExceptionally) null else it.join() }
    }
  }

  /** What is shown of [root]'s index. */
  fun status(root: String): IndexStatus = synchronized(lock) {
    val entry = entries[root] ?: return IndexStatus(root, IndexPhase.NONE, maxFiles = limits.maxFiles)
    val phase = if (entry.running != null) IndexPhase.INDEXING else if (entry.view != null) IndexPhase.READY else IndexPhase.NONE
    IndexStatus(root, phase, entry.view == null && entry.running != null, entry.done, entry.total, entry.counts, entry.skipped.count { it.value != Skip.VENDORED }, entry.capped, limits.maxFiles, entry.failed)
  }

  /** Why the file [relative] of [root] is not indexed, or null when it is, or when nothing is known of it. */
  fun skipOf(root: String, relative: String): Skip? = synchronized(lock) { entries[root]?.skipped?.get(relative) }

  /** True once for a root whose index stopped at the cap: the moment to show the notice. */
  fun capNoticeDue(root: String): Boolean = synchronized(lock) {
    val entry = entries[root] ?: return false
    if (!entry.capped || entry.capSaid) return false
    entry.capSaid = true
    true
  }

  /** Whether any root is being read just now. */
  fun busy(): Boolean = synchronized(lock) { entries.values.any { it.running != null } }

  /** Drops the index of [root] and ends its reading: for a root that was detached. */
  fun forget(root: String) {
    val dropped = synchronized(lock) { entries.remove(root)?.let { detach(it) } } ?: return
    release(listOf(dropped))
  }

  /** Drops [entry] if it is still its root's: a newer entry of the same root is left alone. */
  private fun drop(entry: Entry) {
    val dropped = synchronized(lock) {
      if (entries[entry.root] === entry) entries.remove(entry.root)
      detach(entry)
    }
    release(listOf(dropped))
  }

  /** Drops every root that is no longer among the roots. */
  fun prune() {
    val wanted = roots().mapTo(HashSet()) { it.root }
    val gone = synchronized(lock) { entries.keys.filter { it !in wanted } }
    for (root in gone) forget(root)
  }

  private fun run(known: CodeRoot, entry: Entry, job: Job) {
    // A root taken away while its reading waited for a thread is not read.
    if (roots().none { it.root == known.root }) {
      drop(entry)
      return
    }
    synchronized(lock) { if (entries[entry.root] === entry && !job.cancelled) entry.lastStarted = clock() }
    var built: Built? = null
    var error: Throwable? = null
    try {
      val base = baseOf(known, entry, job)
      if (base === WAIT) return
      built = build(known.root, entry, job, base as Base?)
    }
    catch (e: Throwable) {
      error = e
    }
    finish(entry, job, built, error)
  }

  /**
   * The main checkout's index for a worktree: taken when it is there, read here and now when nobody reads it, and
   * when another reading of it runs this one steps back and is started again when that is done ([WAIT]). Null for a
   * root that is no worktree, or whose main checkout is not among the roots.
   */
  private fun baseOf(known: CodeRoot, entry: Entry, job: Job): Any? {
    val baseRoot = known.mainCheckout ?: return null
    if (baseRoot == known.root || known.threadId == null) return null
    val baseKnown = roots().firstOrNull { it.root == baseRoot && it.threadId == null && it.mainCheckout == null } ?: return null
    val baseJob = Job()
    val base: Entry
    synchronized(lock) {
      if (job.cancelled || entries[entry.root] !== entry) return null
      base = touch(baseRoot)
      entry.used = ++tick
      val state = base.state
      if (state != null) return Base(state, base.blobs, base.stamps, base.dirty)
      if (base.running != null) {
        base.after += entry
        entry.running = null
        return WAIT
      }
      base.running = baseJob
      base.lastStarted = clock()
    }
    changed(baseRoot)
    var built: Built? = null
    var error: Throwable? = null
    try {
      built = build(baseKnown.root, base, baseJob, null)
    }
    catch (e: Throwable) {
      error = e
    }
    finish(base, baseJob, built, error)
    val state = built?.state ?: return null
    return Base(state, built.blobs, built.stamps, built.dirty)
  }

  private fun stop(job: Job) {
    if (job.cancelled) throw CancellationException("the root is no longer wanted")
  }

  private fun build(root: String, entry: Entry, job: Job, base: Base?): Built {
    var previous: IndexState?
    val wasShared: Set<String>
    val sharedFrom: IndexState?
    synchronized(lock) {
      previous = entry.state
      wasShared = entry.shared
      sharedFrom = entry.sharedFrom
    }
    stop(job)
    val listing = files.list(root)
    stop(job)
    val blobs = HashMap<String, String>()
    val stamps = HashMap<String, FileStamp>()
    for (file in listing.files) {
      if (file.link || file.blob == null) continue
      blobs[file.relative] = file.blob
      stamps[file.relative] = FileStamp(file.size, file.modified, file.blob)
    }
    var shared: Set<String> = emptySet()
    if (base != null && base.dirty != null && listing.dirty != null) {
      val baseIndex = base.state.index
      // Shared is only what the main checkout parsed from the very file its listing names: one it could not read again keeps an older parse, which is not the committed text's.
      shared = sharedWithBase(base.blobs, base.dirty, blobs, listing.dirty).filterTo(HashSet()) {
        val held = baseIndex.entry(it)
        // Nor one that keeps names from before it broke (ruling 9): the worktree's file never held those.
        // Nor one whose bytes on disk are of another length here than there (line ends converted in one of the two): its places would not be this file's.
        held != null && !held.stale && held.stamp == base.stamps[it] && held.stamp.size == stamps[it]?.size
      }
    }
    val before = previous
    if (sharedFrom != null && before != null) {
      // A file the worktree shared until now and no longer does: what was known of it is the parse it shared then (ruling 9),
      // which is the main checkout's of that time, not of now.
      val seeds = ArrayList<FileEntry>()
      val clean = HashMap(before.seenClean)
      for (path in wasShared) {
        if (path in shared || before.index.entry(path) != null) continue
        val held = sharedFrom.index.entry(path) ?: continue
        seeds += held.copy(stamp = NEVER_READ)
        sharedFrom.seenClean[path]?.let { clean[path] = it }
      }
      if (seeds.isNotEmpty()) previous = IndexState(applyParsed(before.index, seeds, emptyList()), clean, before.skipped, before.parsed)
    }
    val own = if (shared.isEmpty()) listing.files else listing.files.filter { it.relative !in shared }
    val bounds = if (shared.isEmpty()) limits else limits.copy(maxFiles = maxOf(0, limits.maxFiles - shared.size))
    val known = previous?.index?.stamps() ?: emptyMap()
    var unchanged = 0
    var wanted = 0
    for (file in own) {
      if (file.link || file.size > limits.maxFileBytes || vendoredPath(file.relative) || parserOf(file.relative) == null) continue
      wanted++
      if (known[file.relative] == FileStamp(file.size, file.modified, file.blob)) unchanged++
    }
    entry.total = minOf(wanted, bounds.maxFiles)
    entry.done = minOf(unchanged, entry.total)
    changed(root)
    val reader = files.reader(root, listing.files.map { it.relative }, limits)
    var steps = 0
    var state = refreshWith(root, reader, own, previous, parserOf, bounds, clock(), listing.complete) {
      stop(job)
      if (entry.done < entry.total) entry.done++
      if (++steps % PROGRESS_EVERY == 0) changed(root)
    }
    stop(job)
    // A listing that was cut drops nothing: what the worktree now shares must leave its own index all the same.
    val stale = shared.filter { state.index.entry(it) != null }
    if (stale.isNotEmpty()) state = IndexState(applyParsed(state.index, emptyList(), stale), state.seenClean - stale.toSet(), state.skipped, state.parsed)
    val view: IndexView = if (base != null) OverlayIndex(root, base.state.index, state.index, shared) else state.index
    val counts = languageCounts(view.paths(), state.skipped)
    entry.done = entry.total
    return Built(state, view, blobs, stamps, shared, listing.dirty, counts, base?.state)
  }

  /** The end of a reading, whatever it came to: its result is taken, those who wait are answered, and what was asked for meanwhile is started. */
  private fun finish(entry: Entry, job: Job, built: Built?, error: Throwable?) {
    val waiters: List<CompletableFuture<IndexView>>
    val after: List<Entry>
    val again: Boolean
    val view: IndexView?
    val dropped: List<Dropped>
    val live: Boolean
    synchronized(lock) {
      live = entries[entry.root] === entry && !job.cancelled
      if (entry.running === job) entry.running = null
      if (live && built != null) {
        entry.state = built.state
        entry.view = built.view
        entry.blobs = built.blobs
        entry.stamps = built.stamps
        entry.shared = built.shared
        entry.sharedFrom = built.sharedFrom
        entry.dirty = built.dirty
        entry.counts = built.counts
        entry.skipped = built.state.skipped
        val capped = built.state.index.capped || ((built.view as? OverlayIndex)?.base?.capped == true)
        if (!capped) entry.capSaid = false
        entry.capped = capped
        entry.failed = false
      }
      else if (live) {
        // Whatever ended it (an error, the disk saying no), those who wait must be answered.
        entry.failed = true
        // A root that cannot be read still answers: with what it had, or with nothing.
        if (entry.view == null) {
          val empty = RepoIndex(entry.root, emptyMap(), false)
          entry.state = IndexState(empty, emptyMap(), emptyMap(), 0)
          entry.view = empty
        }
      }
      view = if (live) entry.view else null
      waiters = ArrayList(entry.waiters).also { entry.waiters.clear() }
      after = ArrayList(entry.after).also { entry.after.clear() }
      again = live && entry.again
      entry.again = false
      if (live) entry.used = ++tick
      dropped = trim()
    }
    for (waiter in waiters) {
      if (view != null) waiter.complete(view) else waiter.completeExceptionally(CancellationException("the index of ${entry.root} was dropped"))
    }
    release(dropped)
    changed(entry.root)
    for (waiting in after) start(waiting.root, force = true, expected = waiting)
    if (again) start(entry.root, force = true, expected = entry)
  }

  companion object {
    /** How many roots are held at most (ruling 4). */
    const val MAX_ROOTS: Int = 8

    /** How soon a root is read again at the earliest while nothing forces it (ruling 8). */
    const val REFRESH_MILLIS: Long = 10_000

    private const val PROGRESS_EVERY = 50
    private val WAIT = Any()

    /** The stamp of an entry that must be read whatever the file looks like. */
    private val NEVER_READ = FileStamp(-2, -2, null)
  }
}
