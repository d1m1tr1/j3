package j3.threads

import com.intellij.diagnostic.rethrowControlFlowException
import j3.J3Paths
import j3.usage.ContinueStep
import j3.usage.continueStep
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText

/**
 * Threads and their transcripts on disk: `<root>/<id>/thread.json` and `<root>/<id>/transcript.jsonl`.
 *
 * The transcript file is append-only, one item per line; a later line with the same key replaces the earlier one when
 * it is read back, and a crash can damage the last line at most. Transcripts are kept in memory once read.
 */
open class ThreadStore(
  private val root: Path = J3Paths.threads(),
  /** Removes the snapshots a thread left in its repository. Runs git: [delete] is not called on the UI thread. */
  private val deleteCheckpoints: (J3Thread) -> Unit = ::deleteCheckpointsOf,
  /** Removes a folder with all that is in it. */
  private val removeFolder: (Path) -> Unit = ::removeWhole,
  /** Where the folder of a deleted thread is moved to, on the volume of [root]. Only folders that a deletion moved there are ever removed from it. */
  private val trash: Path = root.resolveSibling("trash"),
  /** Moves a thread's folder to its place in [trash], in one step. */
  private val moveFolder: (Path, Path) -> Unit = { from, to -> Files.move(from, to, StandardCopyOption.ATOMIC_MOVE) },
  /** Whether paths are those of Windows ([j3.pathForm]). */
  private val windows: Boolean = j3.agents.ON_WINDOWS,
) {
  private val json = Json {
    ignoreUnknownKeys = true
    // A value of an enum that this version does not know reads as the default of its field.
    coerceInputValues = true
  }
  private val lock = Any()
  private val transcripts = HashMap<String, LinkedHashMap<String, TranscriptItem>>()

  /**
   * Per thread whose transcript is in [transcripts], the lines of its file that this version cannot decode. Only the
   * threads that have such lines are in it. [rewrite] writes them back.
   */
  private val undecoded = HashMap<String, List<Undecoded>>()

  /** Per thread, the newest item that has not been written to disk yet. */
  private val unwritten = HashMap<String, TranscriptItem>()

  /** Threads whose transcript file still holds a removed item: the file is written anew before anything is added to it. */
  private val stale = HashSet<String>()

  /** Threads whose transcript file has been checked for an unfinished last line in this run. */
  private val tailChecked = HashSet<String>()
  private val _changes = MutableSharedFlow<String>(extraBufferCapacity = 1024)

  /** The id of a thread, after anything about it changed. */
  val changes: SharedFlow<String> = _changes

  private val _revision = MutableStateFlow(0L)

  /**
   * Goes up by one on every change to any thread. A reader that only wants to know "something changed, look again"
   * collects this: unlike [changes] it cannot miss the last change, however slow the reader is.
   */
  val revision: StateFlow<Long> = _revision

  /**
   * Told of each item that [append] and [appendFlushed] took: the thread, the item as it was (null for a new one, and
   * for a transcript that cannot be read) and as it is. Called after readers see the item, and not under [lock]. It
   * runs for each word of an agent: it must be quick and read no transcript. An error of it stays here.
   */
  @Volatile var onItem: ((id: String, before: TranscriptItem?, now: TranscriptItem) -> Unit)? = null

  /** The same for each [update] that changed a thread: the thread as it was and as it is. */
  @Volatile var onThread: ((before: J3Thread, now: J3Thread) -> Unit)? = null

  /** Every thread, by id. Read from disk once, when the store is created. Read and written under [lock] only. */
  private val threads = HashMap<String, J3Thread>()

  /** Per thread, its file as this store last read or wrote it ([Record]). Read and written under [lock] only. */
  private val records = HashMap<String, Record>()

  /**
   * Every thread as it stood when the last write of it was over, file and all ([settled]). [get] and [list] read
   * this without the lock: a window on the UI thread never waits for a write of the store, and never sees a thread
   * in a state that its file does not have yet.
   */
  private val seen: MutableMap<String, J3Thread> = java.util.concurrent.ConcurrentHashMap()

  /** [block] under [lock]; when it is over, however it ends, the thread [id] is what readers see from then on. */
  private inline fun <T> settled(id: String, block: () -> T): T = synchronized(lock) {
    try {
      block()
    }
    finally {
      val now = threads[id]
      if (now == null) seen.remove(id) else seen[id] = now
    }
  }

  /**
   * The transcript of each thread whose transcript is in memory, as it stood after its last change. Written under
   * [lock] with every change. [transcript] and [peekTranscript] read it without the lock.
   */
  private val shown: MutableMap<String, List<TranscriptItem>> = java.util.concurrent.ConcurrentHashMap()

  /** The folders whose record is not the thread of that folder. They are not loaded and stay on disk. */
  val notLoaded: List<String>

  init {
    emptyTrash()
    val refused = ArrayList<String>()
    synchronized(lock) {
      for (thread in readAll(refused)) {
        // A thread found "working" when a store starts was interrupted by the app closing or crashing: nothing is running it now.
        val interrupted = thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING
        val settled = if (interrupted) thread.copy(
          state = ThreadState.IDLE, turnStartedAt = null, question = false, waitingOn = null,
          // Not "done": whatever the agent was doing was cut off.
          outcome = TurnOutcome.FAILED, problem = "j3 was closed while this turn was running.",
          // The turn ended at the last moment the thread was touched: the failure needs the user, who has not read it.
          finishedAt = maxOf(thread.finishedAt ?: 0, thread.updatedAt),
        ) else thread
        // Marked unread while it was in front, and the app closed before its tab was left: no thread is in front
        // when a store starts, so it is unread now.
        val read = if (settled.unreadWhenLeft) settled.copy(readAt = 0, unreadWhenLeft = false) else settled
        // The counts of live work stay as stored: the sessions find out, item by item, what still runs (#79 Call 8).
        // A live child (a Codex child, a background subagent of any agent) has no session to come back to.
        val noLiveChildren = if (read.subagents.any { it.liveChild }) read.copy(subagents = read.subagents.filterNot { it.liveChild }) else read
        // Interrupted GitHub issue changes: close open cards and mark SENDING as NOT_KNOWN without bumping updatedAt.
        val recoveredIssues = j3.talk.closePendingIssueCardsOnRestart(noLiveChildren.issueChanges)
        val withIssues = if (recoveredIssues != noLiveChildren.issueChanges) noLiveChildren.copy(issueChanges = recoveredIssues) else noLiveChildren
        // The user stopped the turn, and j3 ended before the turn did: what waits is held for Continue, as the end of the turn would have done.
        val held = if (interrupted && withIssues.userStopped) holdDurableAfterStop(withIssues) else withIssues
        val loaded = held.visitAfterStart()
        if (loaded !== thread) {
          // The thread is shown as settled whatever the disk does: one folder that cannot be written must not stop the store.
          try {
            write(loaded)
          }
          catch (e: IOException) {
            LOG.warn("j3: the thread ${loaded.id} was not written when the store started", e)
          }
        }
        threads[loaded.id] = loaded
      }
      seen.putAll(threads)
    }
    notLoaded = refused
  }

  /** Newest first by last update. Takes no lock. */
  fun list(): List<J3Thread> = ArrayList(seen.values).sortedByDescending { it.updatedAt }

  /** The thread [id] as it stood after its last change. Takes no lock. */
  fun get(id: String): J3Thread? = seen[id]

  /** The notes of the thread [id]: a file in the thread's own folder here, not in any repository. Names a path; reads nothing. */
  fun notesFile(id: String): Path = folder(id).resolve(NOTES_FILE)

  /** Makes the notes of the thread [id] with their four headings, when it has none and is there: see [j3.threads.makeNotes]. Writes a file. */
  fun makeNotes(id: String, initial: String = notesTemplate()): Boolean {
    var made = false
    // In one step with a deletion of the thread: nothing is made in the place of a folder that went to the trash.
    ifExists(id) { made = makeNotes(folder(id), initial) }
    return made
  }

  fun create(
    projectPath: String, agentId: String, modelId: String?, title: String, wantsWorktree: Boolean = false,
    effortId: String? = null, permissionMode: j3.permissions.PermissionMode = j3.permissions.PermissionMode.SUPERVISED, baseBranch: String? = null,
    /** For a thread that starts in Plan mode: the mode it goes on with after the plan. */
    modeBeforePlan: j3.permissions.PermissionMode? = null,
    /** As [J3Thread.agentStandIn]. */
    agentStandIn: Boolean = false,
    /** For a review: what makes it one, in its first write. */
    review: ReviewMark? = null,
  ): J3Thread = createIf(null, { null }, projectPath, agentId, modelId, title, wantsWorktree, effortId, permissionMode, baseBranch, modeBeforePlan, agentStandIn, review).first!!

  /**
   * As [create], in one step with the changes of the thread [about]: [check] looks at it as it is then (null when it
   * is not there), and a reason from it makes nothing. The new thread and null, or null and the reason.
   */
  fun createIf(
    about: String?, check: (J3Thread?) -> String?,
    projectPath: String, agentId: String, modelId: String?, title: String, wantsWorktree: Boolean = false,
    effortId: String? = null, permissionMode: j3.permissions.PermissionMode = j3.permissions.PermissionMode.SUPERVISED, baseBranch: String? = null,
    modeBeforePlan: j3.permissions.PermissionMode? = null, agentStandIn: Boolean = false, review: ReviewMark? = null,
  ): Pair<J3Thread?, String?> {
    val now = System.currentTimeMillis()
    val thread = J3Thread(UUID.randomUUID().toString(), title, j3.pathForm(projectPath, windows), agentId, modelId, ThreadState.IDLE, null, now, now,
                          permissionMode = permissionMode, effortId = effortId, wantsWorktree = wantsWorktree, baseBranch = baseBranch,
                          modeBeforePlan = modeBeforePlan.takeIf { permissionMode == j3.permissions.PermissionMode.PLAN }, agentStandIn = agentStandIn,
                          reviewOf = review?.of, reviewOfPull = review?.ofPull, openingAs = review?.reviewer, asked = review?.asked)
    val refusal = settled(thread.id) {
      check(about?.let { threads[it] })?.let { return@settled it }
      write(thread)
      threads[thread.id] = thread
      null
    }
    if (refusal != null) return null to refusal
    changed(thread.id)
    return thread to null
  }

  /** Changes the thread [id]. When the disk refuses, the running app has the change all the same, and the error goes to the caller. */
  fun update(id: String, change: (J3Thread) -> J3Thread): J3Thread = update(id, flushed = false, change)

  /** As [update], or not at all: when the disk refuses, the thread stays as it was, and the error goes to the caller. */
  fun updateFlushed(id: String, change: (J3Thread) -> J3Thread): J3Thread = update(id, flushed = true, change)

  /**
   * As [update], for what j3 notes by itself and is no event for the user: what it has to tell the agent, and its looks at GitHub. It does not count as
   * the thread's last update, so the thread keeps its place in the list, and a planned `Continue at reset` stays.
   */
  fun note(id: String, change: (J3Thread) -> J3Thread): J3Thread = update(id, flushed = false, change, counts = false)

  private fun update(id: String, flushed: Boolean, change: (J3Thread) -> J3Thread, counts: Boolean = true): J3Thread {
    var refused: Exception? = null
    var before: J3Thread? = null
    val updated = settled(id) {
      val current = threads[id] ?: error("Thread $id does not exist.")
      before = current
      val changed = formed(change(current))
      // A change that hands the thread back as it is, is none: nothing is written and the thread is not touched.
      if (changed === current) return current
      // The line counts are about one folder measured from one commit: they do not outlive either.
      val counted = if (changed.workDir != current.workDir || changed.baseCommit != current.baseCommit) changed.copy(linesAdded = null, linesRemoved = null) else changed
      // Only a thread that waits, waits on something.
      val waits = if (counted.state != ThreadState.WAITING && counted.waitingOn != null) counted.copy(waitingOn = null) else counted
      // Only a settled thread is archived: one that works again, by a link or a message, is back in the list.
      val wanted = if (waits.state != ThreadState.SETTLED && waits.archivedAt != null) waits.copy(archivedAt = null) else waits
      wanted.copy(id = id, updatedAt = if (counts) maxOf(System.currentTimeMillis(), current.updatedAt + 1) else current.updatedAt).also {
        if (flushed) {
          write(it)
          threads[id] = it
          return@also
        }
        // In memory first: if the disk refuses, the running app still shows what happened, and the error goes to
        // the caller. The file catches up with the next update that can be written.
        threads[id] = it
        try {
          write(it)
        }
        catch (e: Exception) {
          refused = e
        }
      }
    }
    // Readers are told when the thread is what they see, also when the disk refused it. The error goes to the caller after that.
    changed(id)
    before?.let { was -> told { onThread?.invoke(was, updated) } }
    refused?.let { throw it }
    return updated
  }

  /**
   * Items in the order they first appeared, each in its latest version. Lines that cannot be read are skipped.
   * Reads the file, without the lock, only for a transcript that is not in memory yet. A read that runs already is
   * waited for ([sharedRead]).
   */
  open fun transcript(id: String): List<TranscriptItem> {
    shown[id]?.let { return it }
    // Read outside the lock: the first read of a long transcript must not hold up every other thread of the store.
    val reading = sharedRead(id, keep = true)
    return synchronized(lock) {
      // Loaded or changed in the meantime: what the store holds is newer than the file that was read.
      transcripts[id]?.let { return@synchronized shown[id] ?: it.values.toList() }
      if (id !in threads) return@synchronized emptyList()
      // Changed on the disk meanwhile, with nothing in memory to show it: the file is read again, now under the lock.
      keep(id, reading?.file?.takeIf { (touched[id] ?: 0) == reading.revision } ?: readTranscript(id))
    }
  }

  /** Puts [file] into memory as the transcript of [id]. Under [lock]. Gives its items. */
  private fun keep(id: String, file: TranscriptFile): List<TranscriptItem> {
    val items = file.items.values.toList()
    if (file.undecoded.isNotEmpty()) undecoded[id] = file.undecoded
    transcripts[id] = file.items
    shown[id] = items
    return items
  }

  /** Per thread, the read of its transcript file that others can wait for. Under [lock]. */
  private val readings = HashMap<String, Reading>()

  /** One read of a transcript file, begun when the transcript was at [revision] ([touched]). */
  private class Reading(val revision: Int) {
    private val over = java.util.concurrent.CountDownLatch(1)

    /** What was read; null until the read is over, and when it failed. */
    @Volatile var file: TranscriptFile? = null

    /** Why the read failed. */
    @Volatile var failure: Throwable? = null

    /** Someone wants the transcript in memory, and not only a look at it. Under [lock]. */
    var keep = false

    fun end() = over.countDown()

    /** Waits for the end of the read. An interrupt does not end the wait: the thread is interrupted after it. */
    fun await() {
      var interrupted = false
      while (true) {
        try {
          over.await()
          break
        }
        catch (_: InterruptedException) {
          interrupted = true
        }
      }
      if (interrupted) Thread.currentThread().interrupt()
    }
  }

  /**
   * Reads the transcript file of [id], or waits for a read of it that runs. A long transcript takes several times
   * its size in memory while it is read, so all who want it at the same time share one read. A read from before a
   * change of the transcript is not shared. A failed read fails for all who wait for it. With [keep], the transcript
   * is in memory when the read is over. Null when it is in memory already.
   */
  private fun sharedRead(id: String, keep: Boolean): Reading? {
    // The read of another thread needs the lock at its end: who holds the lock reads for itself.
    if (Thread.holdsLock(lock)) return Reading(touched[id] ?: 0).also { it.file = readTranscript(id) }
    while (true) {
      var own = false
      val reading = synchronized(lock) {
        if (id in transcripts) return null
        val revision = touched[id] ?: 0
        val reading = readings[id]?.takeIf { it.revision == revision } ?: Reading(revision).also {
          readings[id] = it
          own = true
        }
        if (keep) reading.keep = true
        reading
      }
      if (own) {
        read(id, reading)
        return reading
      }
      reading.await()
      val failure = reading.failure ?: return reading
      // The reader was cancelled, and the file is not at fault: read it here.
      if (!isCancellation(failure)) throw failure
    }
  }

  /** Does the [reading] of [id]. However it ends, an [Error] too, nobody waits for it after this. */
  private fun read(id: String, reading: Reading) {
    try {
      beforeFirstRead(id)
      val file = readTranscript(id)
      afterFirstRead(id)
      reading.file = file
    }
    catch (e: Throwable) {
      reading.failure = e
      throw e
    }
    finally {
      try {
        synchronized(lock) {
          // In one step: who comes now finds the read or the transcript, and does not read once more.
          if (readings[id] === reading) readings.remove(id)
          val file = reading.file
          if (file != null && reading.keep && id in threads && id !in transcripts && (touched[id] ?: 0) == reading.revision) keep(id, file)
        }
      }
      finally {
        reading.end()
      }
    }
  }

  private fun isCancellation(e: Throwable): Boolean =
    e is java.util.concurrent.CancellationException || e is com.intellij.openapi.diagnostic.ControlFlowException || e is java.nio.channels.ClosedByInterruptException

  /** Called before a transcript file is read that others can wait for, outside the lock. A place for a test to hold a read. */
  protected open fun beforeFirstRead(id: String) {}

  /** Called after such a read, outside the lock, before its result is put in. A place for a test to hold the read. */
  protected open fun afterFirstRead(id: String) {}

  /** Per thread, how often its transcript was changed, in memory or on the disk. Under [lock]. [transcript] reads a file outside the lock and uses this to see that the read is old. */
  private val touched = HashMap<String, Int>()

  internal fun transcriptRevision(id: String): Int = synchronized(lock) { touched[id] ?: 0 }

  private fun bump(id: String) {
    touched[id] = (touched[id] ?: 0) + 1
  }

  /** The transcript of [id] as it is in memory, the very list; null for one that is only on the disk. Another list means it changed. */
  fun transcriptInMemory(id: String): List<TranscriptItem>? = shown[id]

  /**
   * The transcript for one look at it. Unlike [transcript] it does not keep in memory a transcript that was not
   * there already: a reader that goes through every thread must not leave them all in memory.
   */
  fun peekTranscript(id: String): List<TranscriptItem> = peekTranscriptOrNull(id) ?: emptyList()

  /** The transcript of [id] when it is in memory; null when it would have to be read from its file. */
  fun loadedTranscript(id: String): List<TranscriptItem>? = shown[id] ?: synchronized(lock) { transcripts[id]?.values?.toList() }

  /**
   * [peekTranscript], or null when the transcript file of a thread of the store could not be read: then the reader
   * does not know what is in it. A thread with no file yet, and a thread that is not in the store, have nothing.
   */
  fun peekTranscriptOrNull(id: String): List<TranscriptItem>? {
    shown[id]?.let { return it }
    synchronized(lock) { transcripts[id]?.let { return it.values.toList() } }
    // Read outside the lock: a reader that goes through every thread must not hold up the threads that work.
    val read = try {
      // Whether the file is there cannot be told (its folder cannot be looked into): that is not a transcript with nothing in it.
      val file = folder(id).resolve(TRANSCRIPT)
      if (!Files.exists(file) && !Files.notExists(file)) null else sharedRead(id, keep = false)?.file?.items
    }
    catch (_: java.io.IOException) {
      // Deleted at this moment, or not readable.
      null
    }
    return synchronized(lock) {
      // Loaded in the meantime: what the store shows is what counts, with what is not on disk yet.
      transcripts[id]?.values?.toList() ?: if (id in threads) read?.values?.toList() else emptyList()
    }
  }

  /**
   * Adds or replaces an item. Readers of this store see it at once. It reaches the disk when a different item
   * follows it or on [flush]: a streamed message is rewritten for every chunk, and writing each version would make
   * the transcript file grow with the square of the message length.
   */
  fun append(id: String, item: TranscriptItem) {
    var before: TranscriptItem? = null
    synchronized(lock) {
      check(id in threads) { "Thread $id does not exist." }
      bump(id)
      if (!readable(id)) {
        // Its file cannot be read: the line goes onto its end as it is, and nothing is kept in memory that a later
        // rewrite could put in the place of what is on the disk. Readers see it with the rest once the file reads.
        unwritten.remove(id)?.takeIf { it.key != item.key }?.let { writeLine(id, it) }
        writeLine(id, item)
        return@synchronized
      }
      val waiting = unwritten[id]
      if (id in stale) rewrite(id) else if (waiting != null && waiting.key != item.key) writeLine(id, waiting)
      unwritten[id] = item
      loaded(id).let {
        before = it.put(item.key, item)
        shown[id] = it.values.toList()
      }
    }
    changed(id)
    told { onItem?.invoke(id, before, item) }
  }

  /**
   * Adds or replaces [item] and has it on the disk before this returns, or does neither: what waited to be written
   * is written first, then the item, and only then do readers of this store see it. False when the disk did not
   * take it: the transcript is as it was, in memory as on the disk, and nothing of [item] is written later.
   */
  fun appendFlushed(id: String, item: TranscriptItem): Boolean = appendChecked(id, item, null)

  /** Commit the preview only if the thread still owns this pull request. */
  internal fun appendFeedback(id: String, item: TranscriptItem.Notice, checkCurrent: (J3Thread) -> Boolean): Boolean {
    val feedback = item.feedback ?: return false
    return appendChecked(id, item) { j3.pulls.feedbackMatches(it, feedback) && checkCurrent(it) }
  }

  /** Check the turn and the transcript in the same operation that saves the question. */
  internal fun askDecision(
    threadId: String, decision: ThreadDecision, revision: Int, checkCurrent: (J3Thread) -> Boolean,
  ): DecisionEntry? {
    val ask = decision.copy(options = decision.options.toList())
    val item = TranscriptItem.Notice("decision-${ask.id}", decisionWords("asked"), false, decision = ask)
    var existing: DecisionEntry? = null
    val saved = appendChecked(threadId, item) { thread ->
      if (!checkCurrent(thread)) return@appendChecked false
      val entries = decisionsForWrite(thread) ?: return@appendChecked false
      val pending = entries.filter { it.reply == null }
      existing = pending.firstOrNull {
        it.decision.question == ask.question && it.decision.options == ask.options && it.decision.context == ask.context
      }
      existing == null && pending.size < MAX_PENDING_DECISIONS && (touched[threadId] ?: 0) == revision &&
        item.key !in loaded(threadId) && entries.none { it.decision.id == ask.id }
    }
    return if (saved) DecisionEntry(ask, null) else existing
  }

  /** Save the first reply to the exact choice on screen. A reply never changes the agent's permissions. */
  internal fun answerDecision(threadId: String, decision: ThreadDecision, answer: String?, at: Long): Boolean {
    val text = answer?.trim()
    if (answer != null && answer.any { it.isISOControl() && it != '\n' && it != '\t' }) return false
    if (text != null && (text.length !in 1..MAX_DECISION_ANSWER || !Charsets.UTF_8.newEncoder().canEncode(text))) return false
    val reply = DecisionReply(decision.id, text, at)
    val label = decisionWords(if (text == null) "dismissed" else "answered")
    val item = TranscriptItem.Notice("decision-reply-${UUID.randomUUID()}", label, false, decisionReply = reply)
    return appendChecked(threadId, item) { thread ->
      decisionsForWrite(thread)?.any { it.decision == decision && it.reply == null } == true
    }
  }

  /** Saves [item], the reply to [set], when that is still the question set that is open in the thread: a rewind or a settling can have ended it. */
  internal fun saveQuestionReply(threadId: String, set: QuestionSet, item: TranscriptItem.Notice): Boolean = appendChecked(threadId, item) { thread ->
    decisionsForWrite(thread) != null && item.key !in loaded(threadId) && j3.talk.openQuestionSet(shown.getValue(threadId), thread.questionsEndedAt) == set
  }

  private fun decisionsForWrite(thread: J3Thread): List<DecisionEntry>? {
    if (thread.archivedAt != null || thread.state == ThreadState.SETTLED || !folder(thread.id).isDirectory()) return null
    if (!readable(thread.id) || thread.id in undecoded) return null
    return decisions(shown.getValue(thread.id))
  }

  private fun appendChecked(id: String, item: TranscriptItem, checkCurrent: ((J3Thread) -> Boolean)?): Boolean {
    var before: TranscriptItem? = null
    synchronized(lock) {
      if (checkCurrent != null) {
        val thread = threads[id] ?: return false
        if (!checkCurrent(thread)) return false
      }
      else check(id in threads) { "Thread $id does not exist." }
      bump(id)
      // A thread whose folder is gone has nowhere to be written: nothing is said to be on the disk.
      if (!folder(id).isDirectory()) return false
      if (!readable(id)) {
        // As in [append]: on the disk, and not in memory, which does not hold the rest of the file.
        try {
          unwritten.remove(id)?.takeIf { it.key != item.key }?.let { writeLine(id, it) }
          writeLine(id, item)
        }
        catch (_: java.io.IOException) {
          tailChecked.remove(id)
          return false
        }
        return@synchronized
      }
      try {
        if (id in stale) rewrite(id) else unwritten[id]?.let { writeLine(id, it) }
        unwritten.remove(id)
        writeLine(id, item)
      }
      catch (_: java.io.IOException) {
        // A write that failed may have left a part of a line: the end of the file is looked at again before the next line.
        tailChecked.remove(id)
        return false
      }
      loaded(id).let {
        before = it.put(item.key, item)
        shown[id] = it.values.toList()
      }
    }
    changed(id)
    told { onItem?.invoke(id, before, item) }
    return true
  }

  /** Takes the item with [key] out of the transcript, on disk too. For a row that turned out not to have happened. */
  fun remove(id: String, key: String) {
    synchronized(lock) {
      val items = loaded(id)
      val at = items.keys.indexOf(key)
      if (at < 0) return
      items.remove(key)
      // A line that cannot be decoded stays where it stood among the items that are left.
      undecoded[id]?.let { lines -> undecoded[id] = lines.map { if (it.index > at) Undecoded(it.index - 1, it.text) else it } }
      shown[id] = items.values.toList()
      if (unwritten[id]?.key == key) unwritten.remove(id)
      // In memory first, as for a thread's own fields: the running app shows what happened whatever the disk does.
      // The file is append-only and may hold the item already, so it is written again without it. If that fails
      // now, the next write for this thread does it before anything else, and nothing buffered is let go until then.
      stale += id
      try {
        rewrite(id)
      }
      catch (_: java.io.IOException) {
      }
    }
    changed(id)
  }

  /**
   * Writes the whole transcript as it is in memory, in one move. What was waiting to be written is in it, and so is
   * each line that this version cannot decode, at its place among the items.
   */
  private fun rewrite(id: String) {
    bump(id)
    val dir = folder(id)
    if (dir.isDirectory()) {
      val temp = dir.resolve("$TRANSCRIPT.tmp")
      val text = StringBuilder()
      val lines = undecoded[id].orEmpty()
      var next = 0
      for ((index, item) in loaded(id).values.withIndex()) {
        while (next < lines.size && lines[next].index <= index) text.append(lines[next++].text).append('\n')
        text.append(json.encodeToString(TranscriptItem.serializer(), item)).append('\n')
      }
      for (line in lines.drop(next)) text.append(line.text).append('\n')
      Files.writeString(temp, text)
      Files.move(temp, dir.resolve(TRANSCRIPT), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
    stale -= id
    unwritten.remove(id)
  }

  /** Writes the latest item to disk if it is not there yet. Call at the points where losing it would matter. */
  open fun flush(id: String) {
    synchronized(lock) {
      if (id in stale) rewrite(id) else unwritten[id]?.let { writeLine(id, it) }
      unwritten.remove(id)
    }
  }

  /** [flush] for every thread; for when the app is closing. */
  fun flushAll() {
    synchronized(lock) {
      // One thread that cannot be written must not keep the others from reaching the disk.
      for (id in stale.toList()) {
        try {
          rewrite(id)
        }
        catch (e: IOException) {
          LOG.warn("j3: the transcript of the thread $id was not written", e)
        }
      }
      for ((id, item) in unwritten) {
        try {
          writeLine(id, item)
        }
        catch (e: IOException) {
          LOG.warn("j3: the last item of the thread $id was not written", e)
        }
      }
      unwritten.clear()
    }
  }

  /**
   * Notes that the user has seen the thread as it is at [at]. This is not a change to the thread itself, so it does
   * not count as its last update. [leaving] says the thread's tab stops being in front: a thread that was marked
   * unread while in front becomes unread then, instead of read. [onlyIf] is asked in the same step as the write:
   * false, and nothing is noted. A look noted for "the thread in front" asks there whether it still is.
   */
  fun markRead(id: String, at: Long = System.currentTimeMillis(), leaving: Boolean = false, onlyIf: () -> Boolean = { true }) {
    settled(id) {
      val current = threads[id] ?: return
      if (!onlyIf()) return
      val unread = leaving && current.unreadWhenLeft
      if (!unread && current.readAt >= at) return
      val read = if (unread) current.copy(readAt = 0, unreadWhenLeft = false) else current.copy(readAt = at)
      write(read)
      threads[id] = read
    }
    changed(id)
  }

  /**
   * Notes the user's wish that the thread goes on by itself at [at] (seconds since 1970), or takes it back with null.
   * Like [markRead] this is not counted as the thread's last update: an update after it means the user acted first.
   * With [seenUpdatedAt], the wish is noted only if the thread has not changed since it was seen so: a change made
   * between pressing the button and this call came first too.
   */
  fun setContinueAt(id: String, at: Long?, seenUpdatedAt: Long? = null, unlessWithdrawn: Boolean = false) {
    settled(id) {
      val current = threads[id] ?: return
      if (at != null && seenUpdatedAt != null && current.updatedAt != seenUpdatedAt) return
      // In the step that writes: a Cancel or Dismiss pressed on this limit comes first, also one pressed a moment ago.
      if (at != null && unlessWithdrawn && continueWithdrawn(id, seenUpdatedAt ?: current.updatedAt)) return
      val asked = current.copy(continueAt = at, continueAskedAt = if (at == null) null else current.updatedAt)
      if (asked == current) return
      write(asked)
      threads[id] = asked
    }
    changed(id)
  }

  /**
   * The user's Cancel of a wish to go on at the reset. A wish still on the thread is taken off, as [setContinueAt]
   * with null does: no change to the thread. A wish the scheduler already took ([takeContinue]) may be on its way:
   * then the Cancel counts as the user's act on the thread, and the look before the turn starts ([j3.usage.asFound])
   * sends nothing. With no wish on the thread and none on its way, nothing is written. [pressedOn] is the thread's
   * last update as the user saw it at the press ([withdrawContinue]): written after the thread moved on (a later
   * turn, a later limit and its wish, perhaps taken), a continue on its way is not the one it was pressed on, and is
   * left alone.
   */
  fun cancelContinue(id: String, pressedOn: Long? = null) {
    settled(id) {
      val current = threads[id] ?: return
      // Written late: a wish asked after the press is a later limit's, and the Cancel was not pressed on it.
      if (current.continueAskedAt != null && withdrawn[id] != null && !continueWithdrawn(id, current.continueAskedAt)) return
      // Also when a new press of Continue let go of the withdrawal since: the press itself says what it was on.
      if (pressedOn != null && current.continueAskedAt != null && current.continueAskedAt > pressedOn) return
      // The thread changed since the press: a continue taken now is a later one's, not the one the Cancel was
      // pressed on. A wish still on the thread from before the press is taken off all the same.
      val movedOn = pressedOn != null && current.updatedAt > pressedOn
      val onItsWay = !movedOn && taken.remove(id) != null
      if (current.continueAt == null && current.continueAskedAt == null && !onItsWay) return
      val cancelled = if (current.continueAt != null || current.continueAskedAt != null) current.copy(continueAt = null, continueAskedAt = null)
                      else current.copy(updatedAt = maxOf(System.currentTimeMillis(), current.updatedAt + 1))
      write(cancelled)
      threads[id] = cancelled
    }
    changed(id)
  }

  /**
   * Per thread, the moment (the thread's [J3Thread.updatedAt] as the user saw it) up to which a Cancel or Dismiss
   * of the user's took back the wish to go on at the reset. In memory, and set in the press itself: the press is
   * written to the thread after it, and a `continue` on its way at the reset must not get in between.
   */
  private val withdrawn = java.util.concurrent.ConcurrentHashMap<String, Long>()

  /**
   * The threads whose wish [takeContinue] took to be sent: a `continue` may be on its way into them. In memory: a
   * Cancel counts as the user's act on such a thread only ([cancelContinue]).
   */
  private val taken = java.util.concurrent.ConcurrentHashMap<String, Long>()

  /** Tells one take of [takeContinue] from the next: a late word about an earlier one does not let go of a later one. */
  private val takes = java.util.concurrent.atomic.AtomicLong()

  /** The take of [takeContinue] that is on its way into the thread [id], to be named to [continueSent]; null for none. */
  fun continueTaken(id: String): Long? = taken[id]

  /**
   * The user pressed Cancel or Dismiss on the note of a limit: every wish asked up to now is taken back, at once
   * and before anything is written ([continueWithdrawn]). [cancelContinue] or the Dismiss writes it afterwards.
   * Returns the thread's last update as seen at the press, for [cancelContinue]; null for a thread that is not there.
   */
  fun withdrawContinue(id: String): Long? {
    val seen = get(id)?.updatedAt ?: return null
    withdrawn.merge(id, seen, ::maxOf)
    return seen
  }

  /**
   * The user's Dismiss of the note about a limit, written: the note is closed and a wish to go on goes with it.
   * Written late, after a later turn changed the thread, it closes nothing: that limit's note is not the one the
   * user dismissed ([withdrawContinue] holds the moment of the press).
   */
  fun dismissLimit(id: String) {
    if (get(id) == null) return
    update(id) { current ->
      val pressedOn = withdrawn[id]
      if (pressedOn != null && current.updatedAt > pressedOn) current
      else current.copy(limitDismissed = true, continueAt = null, continueAskedAt = null)
    }
  }

  /**
   * The `continue` that [takeContinue] took for the thread [id] reached the step that starts its turn (or refuses it),
   * or was never handed over: nothing of it is on its way any more. Only that [take] ([continueTaken]) is let go of.
   */
  fun continueSent(id: String, take: Long?) {
    if (take != null) taken.remove(id, take)
  }

  /** The user pressed "Continue at reset" again: that is a new wish, and what [withdrawContinue] took back no longer holds it. */
  fun allowContinue(id: String) {
    withdrawn.remove(id)
  }

  /**
   * Whether the wish asked at [askedAt] (its [J3Thread.continueAskedAt]) was taken back by a press of the user's,
   * written or not yet. A limit written after the press is another one: its wish is asked later, and stands.
   */
  fun continueWithdrawn(id: String, askedAt: Long?): Boolean {
    val until = withdrawn[id] ?: return false
    return askedAt == null || askedAt <= until
  }

  /**
   * What is to be done at [now] about the thread's wish to go on by itself, decided and noted in one step: when the
   * answer is to send or to forget, the wish is gone from the thread before this returns, so it is acted on once.
   */
  fun takeContinue(id: String, now: Long): ContinueStep {
    val step = settled(id) {
      val current = threads[id] ?: return ContinueStep.None
      val step = continueStep(current, now)
      if (step != ContinueStep.Send && step != ContinueStep.Forget) return step
      val took = current.copy(continueAt = null, continueAskedAt = null)
      // On disk first: a wish that could not be taken off the thread there is not acted on, or a restart would act on it again.
      write(took)
      threads[id] = took
      if (step == ContinueStep.Send) taken[id] = takes.incrementAndGet()
      step
    }
    changed(id)
    return step
  }

  /**
   * Pins the thread or takes the pin off. Like [markRead] this is about how the list shows the thread, not a change
   * to the thread itself, so it does not count as its last update.
   */
  fun setPinned(id: String, pinned: Boolean) {
    settled(id) {
      val current = threads[id] ?: return
      if (current.pinned == pinned) return
      val changed = current.copy(pinned = pinned)
      write(changed)
      threads[id] = changed
    }
    changed(id)
  }

  /** Monotonic per-thread sequence counter for `session/set_title` (#99); never resets when `nameToSend` is cleared. */
  private val titleNumbers = HashMap<String, Long>()

  internal fun nextTitleNumber(id: String, current: J3Thread): Long = synchronized(lock) {
    val next = maxOf(titleNumbers[id] ?: 0L, current.nameToSend?.number ?: 0L) + 1L
    titleNumbers[id] = next
    next
  }

  /**
   * Renames thread [id] disk-first without changing `updatedAt`, list order, read mark, state, or `continueAt` (#99).
   * Blank/whitespace [rawName] restores the automatic name. Returns the updated thread, or `null` if unchanged or gone.
   * Throws on disk write failure without mutating memory.
   */
  fun setTitle(id: String, rawName: String, secrets: Collection<String> = emptyList()): J3Thread? {
    val updated = settled(id) {
      val current = threads[id] ?: return@settled null
      val existingOwn = effectiveOwnName(current)
      val cleaned = cleanTitle(rawName)
      val next: J3Thread = if (cleaned == null) {
        if (existingOwn == null) return@settled null
        val restored = existingOwn.automatic
        val draft = current.copy(title = restored, ownName = null, nameToSend = null)
        val send = nameFor(draft, secrets)?.let { NameToSend(it, nextTitleNumber(id, current), restored) }
        draft.copy(nameToSend = send)
      }
      else {
        if (existingOwn != null && current.title == cleaned) return@settled null
        if (existingOwn == null && current.title == cleaned) {
          val own = OwnName(shown = cleaned, automatic = current.title)
          val changed = current.copy(ownName = own)
          write(changed)
          threads[id] = changed
          return@settled changed
        }
        val auto = existingOwn?.automatic ?: current.title
        val send = maskedSessionName(cleaned, current.firstPrompt, secrets)?.let { NameToSend(it, nextTitleNumber(id, current), cleaned) }
        current.copy(title = cleaned, ownName = OwnName(shown = cleaned, automatic = auto), nameToSend = send)
      }
      write(next)
      threads[id] = next
      next
    }
    if (updated != null) changed(id)
    return updated
  }

  /**
   * Stores who reviews the thread [id]: on the disk first. A disk that refuses throws, and the pick from before stays everywhere. It is no
   * work in the thread: its times and its place in the list stay. Null when nothing changed, for a thread that is gone and for a review.
   */
  fun setReviewer(id: String, pick: ReviewerPick?): J3Thread? = quietly(id) { if (it.isReview) it else it.copy(reviewer = pick) }

  /** Notes after which message of the review [id] j3 still has to look at the folder ([J3Thread.lookDue]). As [setReviewer]. */
  internal fun setLookDue(id: String, due: j3.review.LookDue?): J3Thread? = quietly(id) { it.copy(lookDue = due) }

  /** Changes the thread [id] on the disk and then in memory, or not at all, with its times as they are. Null when [change] changes nothing. */
  private fun quietly(id: String, change: (J3Thread) -> J3Thread): J3Thread? {
    val updated = settled(id) {
      val current = threads[id] ?: return@settled null
      change(current).takeIf { it != current }?.also {
        write(it)
        threads[id] = it
      }
    }
    if (updated != null) changed(id)
    return updated
  }

  /**
   * Queues [nameToSend] on thread [id] disk-first without changing `updatedAt` or turn state (#99).
   */
  fun setNameToSend(id: String, text: String, secrets: Collection<String> = emptyList()): NameToSend? {
    val queued = settled(id) {
      val current = threads[id] ?: return@settled null
      val masked = maskedSessionName(text, current.firstPrompt, secrets) ?: return@settled null
      val entry = NameToSend(masked, nextTitleNumber(id, current), current.title)
      val next = current.copy(nameToSend = entry)
      write(next)
      threads[id] = next
      entry
    }
    if (queued != null) changed(id)
    return queued
  }

  /**
   * Clears [J3Thread.nameToSend] disk-first only if its [number], [sessionId], and [agentId] still match (#99).
   */
  fun clearNameToSendIfMatch(id: String, number: Long, sessionId: String?, agentId: String): Boolean {
    val cleared = settled(id) {
      val current = threads[id] ?: return@settled false
      val due = current.nameToSend ?: return@settled false
      if (due.number != number || current.sessionId != sessionId || current.agentId != agentId) return@settled false
      val next = current.copy(nameToSend = null)
      write(next)
      threads[id] = next
      true
    }
    if (cleared) changed(id)
    return cleared
  }

  /**
   * Notes the pull request of the thread's branch as `gh` said it ([pull]). Like a pin, it is about what the list
   * shows, not a change to the thread: not its last update. Nothing is written when it is as it was.
   */
  /** How many times each thread's pull request was written in this run: a refresh writes only while none came since it asked. */
  private val pullGenerations = HashMap<String, Long>()

  /** Where the pull request of [id] stands now: a refresh notes it before it asks gh ([setPullIf]). */
  fun pullGeneration(id: String): Long = synchronized(pullGenerations) { pullGenerations[id] ?: 0 }

  private fun nextPullGeneration(id: String) = synchronized(pullGenerations) { pullGenerations[id] = (pullGenerations[id] ?: 0) + 1 }

  /**
   * Writes [pull] as the thread's pull request only while no write of it came since [generation] was noted
   * ([pullGeneration]), checked and written in one step: a refresh never writes over one a run stored meanwhile,
   * whatever the clock says. True when it stands as asked.
   */
  fun setPullIf(id: String, generation: Long, pull: j3.pulls.PullRef?): Boolean {
    var wrote = false
    settled(id) {
      val current = threads[id] ?: return false
      if (pullGeneration(id) != generation) return false
      val changed = current.copy(pull = pull)
      if (changed == current) return true
      write(changed)
      threads[id] = changed
      nextPullGeneration(id)
      wrote = true
    }
    if (wrote) changed(id)
    return true
  }

  fun setPull(id: String, pull: j3.pulls.PullRef?, asked: Boolean? = null) {
    settled(id) {
      val current = threads[id] ?: return
      val changed = current.copy(pull = pull, pullAsked = asked ?: current.pullAsked)
      if (changed == current) return
      write(changed)
      threads[id] = changed
      nextPullGeneration(id)
    }
    changed(id)
  }

  /**
   * Archives the thread ([archive]) or restores it, decided on the thread as it is at the write ([archiveStep]): only
   * a settled thread is archived, and a restored one is Settled. Nothing of the thread is deleted. Returns the thread
   * when it was written as asked; null when it is gone or was left as it was.
   */
  fun setArchived(id: String, archive: Boolean, now: Long): J3Thread? {
    var written = false
    val thread = try {
      update(id) { current ->
        when (val step = archiveStep(current.state, current.archivedAt, archive, now)) {
          is ArchiveStep.Write -> current.copy(archivedAt = step.archivedAt, state = step.state).also { written = true }
          ArchiveStep.Leave -> current
        }
      }
    }
    catch (_: IllegalStateException) {
      return null
    }
    return thread.takeIf { written && archiveDone(it.archivedAt, archive) }
  }

  /** Gives the thread the colour label [label], one of [j3.ui.LABELS] however it is written, or takes its label off (null, or a name that is no label). Not counted as the thread's last update. */
  fun setLabel(id: String, label: String?) {
    settled(id) {
      val current = threads[id] ?: return
      val changed = current.copy(label = j3.ui.labelNamed(label))
      if (changed == current) return
      write(changed)
      threads[id] = changed
    }
    changed(id)
  }

  /** Turns the thread's pin round, in one step. Returns what it is now; null when there is no such thread. */
  fun togglePin(id: String): Boolean? {
    val pinned = settled(id) {
      val current = threads[id] ?: return null
      val turned = current.copy(pinned = !current.pinned)
      write(turned)
      threads[id] = turned
      turned.pinned
    }
    changed(id)
    return pinned
  }

  /**
   * Notes the lines the thread added and removed, or that they are not known (null). Like [markRead] this is about
   * what the list shows, so it does not count as the thread's last update. [onlyIf] is asked about the thread in
   * the same step: false, and nothing is written. Returns whether the counts are the thread's now.
   */
  fun setLines(id: String, lines: Pair<Int, Int>?, onlyIf: (J3Thread) -> Boolean = { true }): Boolean {
    var refused: Exception? = null
    settled(id) {
      val current = threads[id] ?: return false
      if (!onlyIf(current)) return false
      if (current.linesAdded == lines?.first && current.linesRemoved == lines?.second) return true
      val counted = current.copy(linesAdded = lines?.first, linesRemoved = lines?.second)
      // In memory first, as for an update: counts that are no longer right must not stay on show because the disk refused.
      threads[id] = counted
      try {
        write(counted)
      }
      catch (e: Exception) {
        refused = e
      }
    }
    // As for an update: readers are told after the counts are what they see, and the error goes to the caller then.
    changed(id)
    refused?.let { throw it }
    return true
  }

  /**
   * Keeps the files that a turn left changed, as [change] makes them of those that are kept (#100). They are found out after the turn, so
   * like [setLines] this does not count as the thread's last update. A thread that is gone keeps nothing.
   */
  fun setTurnArtifacts(id: String, change: (List<TurnArtifactRecord>) -> List<TurnArtifactRecord>) {
    settled(id) {
      val current = threads[id] ?: return
      val kept = current.copy(turnArtifacts = change(current.turnArtifacts))
      if (kept == current) return
      write(kept)
      threads[id] = kept
    }
    changed(id)
  }

  /** Keep GitHub issue change records without bumping `updatedAt`, preserving unresolved records first. */
  fun setIssueChanges(id: String, change: (List<j3.talk.IssueChangeRecord>) -> List<j3.talk.IssueChangeRecord>) {
    var was: J3Thread? = null
    var now: J3Thread? = null
    settled(id) {
      val current = threads[id] ?: return
      val updated = change(current.issueChanges)
      val bounded = j3.talk.boundIssueChanges(updated, j3.talk.ISSUE_CHANGES_STORED_MAX)
      // A request goes once for as long as the thread lives, also when its record is not kept any more.
      val gone = updated.mapTo(LinkedHashSet()) { it.requestId } - bounded.mapTo(HashSet()) { it.requestId }
      val kept = current.copy(issueChanges = bounded, issueRequests = if (gone.isEmpty()) current.issueRequests else current.issueRequests + gone)
      if (kept == current) return
      write(kept)
      threads[id] = kept
      was = current
      now = kept
    }
    changed(id)
    // A card that waits is told as a request for approval is.
    now?.let { after -> was?.let { before -> told { onThread?.invoke(before, after) } } }
  }

  /**
   * Notes that the change [sending] is on its way, in one step with asking [may] of the thread as it is now: only while its card is still there, at
   * this attempt. When it needs a card by now it gets one. On the disk before this returns that it goes.
   */
  internal fun claimIssue(id: String, sending: j3.talk.IssueChangeRecord, may: (J3Thread) -> j3.talk.IssueClaim): j3.talk.IssueClaim {
    var claim: j3.talk.IssueClaim = j3.talk.IssueClaim.Gone
    setIssueChanges(id) { all ->
      val waits = all.any { it.id == sending.id && it.attempts == sending.attempts && it.status == j3.talk.IssueChangeStatus.PENDING_CARD }
      claim = if (waits) may(threads.getValue(id)) else j3.talk.IssueClaim.Gone
      when (claim) {
        j3.talk.IssueClaim.Goes -> all.map { if (it.id == sending.id) sending else it }
        j3.talk.IssueClaim.Asks -> all.map { if (it.id == sending.id) it.copy(asked = true, underway = false) else it }
        else -> all
      }
    }
    return claim
  }

  /** Update a thread's "Don't ask again" GitHub grant without bumping `updatedAt`. */
  fun setIssueAutoGrant(id: String, grant: j3.talk.IssueAutoGrant?) {
    settled(id) {
      val current = threads[id] ?: return
      if (current.issueAutoGrant == grant) return
      val kept = current.copy(issueAutoGrant = grant)
      write(kept)
      threads[id] = kept
    }
    changed(id)
  }

  /** Revoke "Don't ask again" GitHub grants for all threads of [projectPath] (e.g. when the project's board changes). */
  fun clearProjectIssueGrants(projectPath: String) {
    val ids = synchronized(lock) {
      threads.values.filter { it.projectPath == projectPath && it.issueAutoGrant != null }.map { it.id }
    }
    for (id in ids) setIssueAutoGrant(id, null)
  }

  /** Mark Read: the thread is read as of [at], and a wish to be unread when its tab is left ([markUnread]) is taken back. Not counted as the thread's last update. */
  fun markSeen(id: String, at: Long = System.currentTimeMillis()) {
    settled(id) {
      val current = threads[id] ?: return
      val read = current.copy(readAt = maxOf(current.readAt, at), unreadWhenLeft = false)
      if (read == current) return
      write(read)
      threads[id] = read
    }
    changed(id)
  }

  /**
   * Makes a finished thread ask to be looked at again. A thread that is [visible], in front of the user, cannot be
   * unread while it is: the wish is kept and applied when its tab stops being in front ([markRead] with `leaving`).
   */
  fun markUnread(id: String, visible: Boolean = false) = markUnread(id) { visible }

  /**
   * [markUnread], asking whether the thread is in front in the same step as the write. Whoever tells this store
   * that a tab was left ([markRead] with `leaving`) changes what [visible] answers first: then the wish is either
   * written before the tab is left, and applied by that, or the thread is unread at once.
   */
  fun markUnread(id: String, visible: () -> Boolean) {
    settled(id) {
      val current = threads[id] ?: return
      // Unread means "a finished turn not looked at". A thread that has finished none has nothing to be unread.
      if (current.lastEndAt == null) return
      // A thread that is not in front keeps no wish for later: one left over is used up here.
      val unread = if (visible()) current.copy(unreadWhenLeft = true) else current.copy(readAt = 0, unreadWhenLeft = false)
      if (unread == current) return
      write(unread)
      threads[id] = unread
    }
    changed(id)
  }

  /** Runs a listener. What goes wrong in it is logged and does not reach whoever wrote. */
  private inline fun told(listener: () -> Unit) {
    try {
      listener()
    }
    catch (e: Exception) {
      LOG.warn("j3: a listener of the threads failed", e)
    }
  }

  private fun changed(id: String) {
    _revision.update { it + 1 }
    _changes.tryEmit(id)
  }

  /**
   * Whether the transcript of [id] is in memory or can be read into it now. Under [lock]. One that cannot be read is
   * not put into memory as empty: what is on the disk would be written over with that.
   */
  private fun readable(id: String): Boolean {
    if (id in transcripts) return true
    return try {
      loaded(id)
      true
    }
    catch (_: java.io.IOException) {
      false
    }
  }

  private fun loaded(id: String): LinkedHashMap<String, TranscriptItem> = transcripts.getOrPut(id) {
    val read = readTranscript(id)
    if (read.undecoded.isNotEmpty()) undecoded[id] = read.undecoded
    shown[id] = read.items.values.toList()
    read.items
  }

  /** A line of a transcript file that this version cannot decode: its [text], after the first [index] items of the file. */
  private class Undecoded(val index: Int, val text: String)

  /** A transcript file as it was read: its [items], and the lines among them that this version cannot decode. */
  private class TranscriptFile(val items: LinkedHashMap<String, TranscriptItem>, val undecoded: List<Undecoded>)

  private fun readTranscript(id: String): TranscriptFile {
    val file = folder(id).resolve(TRANSCRIPT)
    val items = LinkedHashMap<String, TranscriptItem>()
    val undecoded = ArrayList<Undecoded>()
    if (!file.exists()) return TranscriptFile(items, undecoded)
    // Line by line: a long transcript must not be in memory as a whole text beside its items.
    // Decoded leniently: a crash can cut the file in the middle of a character, and that must not make it unreadable.
    Files.newInputStream(file).bufferedReader(Charsets.UTF_8).use { reader ->
      for (line in reader.lineSequence()) {
        if (line.isBlank()) continue
        val item = try {
          json.decodeFromString(TranscriptItem.serializer(), line)
        }
        catch (e: Exception) {
          rethrowControlFlowException(e)
          undecoded += Undecoded(items.size, line)
          continue
        }
        items[item.key] = item
      }
    }
    return TranscriptFile(items, undecoded)
  }

  private fun writeLine(id: String, item: TranscriptItem) {
    bump(id)
    val dir = folder(id)
    if (!dir.isDirectory()) return
    val file = dir.resolve(TRANSCRIPT)
    val line = json.encodeToString(TranscriptItem.serializer(), item) + "\n"
    // A crash can leave the last line unfinished. Without a line break first, this item would be glued onto that
    // fragment and lost with it the next time the file is read.
    val repair = if (tailChecked.add(id) && endsWithoutLineBreak(file)) "\n" else ""
    try {
      Files.writeString(file, repair + line, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
    }
    catch (e: java.io.IOException) {
      // Nothing, or part of a line, may have reached the file: its end is looked at again before the next line.
      tailChecked.remove(id)
      throw e
    }
  }

  private fun endsWithoutLineBreak(file: Path): Boolean {
    if (!file.exists()) return false
    return try {
      java.io.RandomAccessFile(file.toFile(), "r").use { raf ->
        if (raf.length() == 0L) return false
        raf.seek(raf.length() - 1)
        raf.read() != '\n'.code
      }
    }
    catch (_: java.io.IOException) {
      // Its end cannot be read: a line break first is safe, as an empty line is passed over when the file is read.
      true
    }
  }

  /**
   * Runs [action] if the thread exists, and keeps the thread from being deleted while it runs. For files kept in the
   * thread's folder beside the ones this store writes.
   */
  fun ifExists(id: String, action: () -> Unit) {
    synchronized(lock) { if (id in threads) action() }
  }

  /**
   * Deletes the thread [id]. Its folder is moved out of the store in one step: that move is the deletion. It fails
   * as a whole, and the thread is then as it was, with every file. The files are removed after it. What cannot be
   * removed stays in [trash], which nothing reads, and is removed when a store starts. Only the folder of that name
   * in the store is taken: an [id] that names another place is refused.
   */
  fun delete(id: String) {
    deleteIf(id, always = true) { true }
  }

  /**
   * [delete], only if [onlyIf] says yes about the thread as it is in the step that takes it out of the store. No
   * write of the store, and no file written with [ifExists], falls between the question and the deletion. False
   * when the thread is not there or [onlyIf] said no: nothing changed then.
   */
  fun deleteIf(id: String, onlyIf: (J3Thread) -> Boolean): Boolean = deleteIf(id, always = false, onlyIf)

  /** With [always] the files of a thread that the store does not know go too, and nothing is asked about it. */
  private fun deleteIf(id: String, always: Boolean, onlyIf: (J3Thread) -> Boolean): Boolean {
    var thread: J3Thread? = null
    val moved = deleteFiles(id) {
      thread = threads[id]
      thread?.let(onlyIf) ?: always
    } ?: return false
    moved.folder?.let { try { removeFolder(it) } catch (_: Exception) {} }
    // After the thread's own files and outside the lock: git can take its time. Snapshots that cannot be removed
    // stay in the repository as refs nobody reads.
    thread?.let { try { deleteCheckpoints(it) } catch (_: Exception) {} }
    return true
  }

  /** What a deletion moved out of the store: the [folder] its files were moved to; null when it had none. */
  private class Moved(val folder: Path?)

  /** Takes the thread out of the store, if [go] says so, asked under the lock. Null when it said no. */
  private fun deleteFiles(id: String, go: () -> Boolean): Moved? {
    val moved = settled(id) {
      if (!go()) return null
      val folder = folder(id)
      // The files first: when they cannot be moved, the thread is still known here. Only a folder that is not
      // there counts as none: one that cannot be reached fails the deletion.
      val moved = try {
        Files.createDirectories(trash)
        val to = trash.resolve("$TRASHED$id-${java.util.UUID.randomUUID().toString().replace("-", "")}")
        // Says that a deletion moved the folder: only a folder that has it is removed when a store starts.
        val mark = folder.resolve(DELETED)
        // A folder that is a link leads to another place: the mark would be made there, and the move would take
        // the link and leave that place marked as deleted.
        if (Files.isSymbolicLink(folder)) throw java.io.IOException("The thread was not deleted: its folder is a link to another place.")
        val marked = makeMark(mark)
        try {
          moveFolder(folder, to)
        }
        catch (e: Exception) {
          if (marked) try { Files.deleteIfExists(mark) } catch (_: Exception) {}
          throw e
        }
        to
      }
      catch (e: java.nio.file.NoSuchFileException) {
        // Something was not there. Only when that was the thread's folder is there nothing to delete: with the
        // folder in place the deletion failed, and the thread stays with its records and its snapshots.
        if (isThere(folder)) throw e
        null
      }
      unwritten.remove(id)
      stale.remove(id)
      transcripts.remove(id)
      touched.remove(id)
      undecoded.remove(id)
      shown.remove(id)
      threads.remove(id)
      records.remove(id)
      // Nothing about a continue outlives the thread.
      taken.remove(id)
      withdrawn.remove(id)
      tailChecked.remove(id)
      moved
    }
    changed(id)
    return Moved(moved)
  }

  /**
   * Makes the file that says a deletion moved the folder. True when it was made now; false when an earlier deletion
   * left one. A link or anything else of that name is not written to and fails the deletion: writing there would
   * change a file outside the thread.
   */
  private fun makeMark(mark: Path): Boolean {
    val none = java.nio.file.LinkOption.NOFOLLOW_LINKS
    try {
      Files.newByteChannel(mark, setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, none)).close()
      return true
    }
    catch (e: java.nio.file.FileAlreadyExistsException) {
      if (Files.isRegularFile(mark, none)) return false
      throw java.io.IOException("The thread was not deleted: ${mark.fileName} in its folder is not a file that j3 made.", e)
    }
  }

  /** Whether [path] is there, itself and not what a link at it leads to. A path that cannot be asked about fails. */
  private fun isThere(path: Path): Boolean = try {
    Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS)
    true
  }
  catch (_: java.nio.file.NoSuchFileException) {
    false
  }

  /**
   * Removes what earlier deletions moved to [trash] and could not remove: a folder with the name and the mark that
   * a deletion gives. Nothing else that lies there is touched. On a thread of its own: it can take long.
   */
  private fun emptyTrash() {
    val none = java.nio.file.LinkOption.NOFOLLOW_LINKS
    if (!Files.isDirectory(trash, none)) return
    val sweep = Thread({ removeTrashed() }, "j3-trash")
    sweep.isDaemon = true
    sweep.start()
  }

  private fun removeTrashed() {
    val none = java.nio.file.LinkOption.NOFOLLOW_LINKS
    try {
      for (entry in trash.listDirectoryEntries()) {
        if (!TRASHED_NAME.matches(entry.fileName.toString()) || !Files.isDirectory(entry, none) || !Files.isRegularFile(entry.resolve(DELETED), none)) continue
        try { removeFolder(entry) } catch (_: Exception) {}
      }
    }
    catch (_: Exception) {
    }
  }

  /** The thread of every folder. The name of a folder whose record is not its thread is added to [refused]. */
  private fun readAll(refused: MutableList<String>): List<J3Thread> {
    if (!root.isDirectory()) return emptyList()
    // A link is not a thread's folder: it leads to another place, and a write to the thread would go there.
    val entries = try {
      root.listDirectoryEntries()
    }
    catch (e: IOException) {
      LOG.warn("j3: the folder of the threads cannot be listed", e)
      refused += root.fileName.toString()
      return emptyList()
    }
    return entries.filter { Files.isDirectory(it, java.nio.file.LinkOption.NOFOLLOW_LINKS) }.mapNotNull { read(it.fileName.toString(), refused) }
  }

  /** [thread] with its folders in the form of [j3.pathForm]: a record of an older j3 on Windows, and a caller, can have another. */
  private fun formed(thread: J3Thread): J3Thread {
    val project = j3.pathForm(thread.projectPath, windows)
    val worktree = thread.worktreePath?.let { j3.pathForm(it, windows) }
    return if (project == thread.projectPath && worktree == thread.worktreePath) thread else thread.copy(projectPath = project, worktreePath = worktree)
  }

  /**
   * The thread of [record]. A pull request whose state this version does not know is taken as not read: its cached
   * data is dropped in memory, and [J3Thread.pullAsked] with it, so that no "no PR" shows. The file keeps both until
   * the thread's own pull request changes ([merged]).
   */
  private fun decode(record: JsonObject): J3Thread {
    try {
      return json.decodeFromJsonElement(J3Thread.serializer(), record)
    }
    catch (e: kotlinx.serialization.SerializationException) {
      if ("pull" !in record) throw e
      return json.decodeFromJsonElement(J3Thread.serializer(), JsonObject(record - "pull" - "pullAsked"))
    }
  }

  /**
   * The thread whose folder is named [name]. A thread's id is the name of its folder, and both are an id that
   * [create] makes. A record that says otherwise is not that thread: its id would lead every later write and the
   * deletion to another place.
   */
  private fun read(name: String, refused: MutableList<String>): J3Thread? {
    val file = root.resolve(name).resolve(THREAD)
    if (!file.exists()) return null
    val (thread, record) = try {
      val record = json.parseToJsonElement(file.readText()).jsonObject
      formed(decode(record)) to record
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      refused += name
      LOG.warn("j3: the thread in the folder '$name' was not loaded: its record cannot be read", e)
      return null
    }
    if (thread.id == name && GENERATED_ID.matches(name)) {
      records[name] = Record(thread, record.takeIf { it != encoded(thread) })
      return thread
    }
    refused += name
    LOG.warn("j3: the thread in the folder '$name' was not loaded: its record does not match its folder")
    return null
  }

  /**
   * The folder of the thread [id]: the one of that name in [root]. An id that names any other place is refused,
   * and so is one that the disk takes for a folder of another name, as it does with other capitals.
   */
  private fun folder(id: String): Path {
    val folder = try {
      root.resolve(id)
    }
    catch (_: java.nio.file.InvalidPathException) {
      null
    }
    require(folder != null && id != "." && id != ".." && folder.parent == root && folder.fileName?.toString() == id) { "Not the id of a thread: '$id'." }
    val onDisk = try {
      folder.toRealPath(java.nio.file.LinkOption.NOFOLLOW_LINKS).fileName?.toString()
    }
    catch (_: java.io.IOException) {
      // Not there, or not to be asked: there is no folder of another name then.
      null
    }
    require(onDisk == null || onDisk == id) { "Not the id of a thread: '$id'." }
    return folder
  }

  /**
   * A thread's file as this store last read or wrote it: the [thread] it held then, and the [file] itself when it
   * holds more than this version writes for [thread]. Null when it holds nothing more.
   */
  private class Record(val thread: J3Thread, val file: JsonObject?)

  private fun encoded(thread: J3Thread): JsonObject = json.encodeToJsonElement(J3Thread.serializer(), thread).jsonObject

  /**
   * The thread file as it is written: [file] with the fields of [now] that changed since [was], in their place. A
   * field that did not change keeps the file's value: also one that this version read as another value or dropped.
   * The fields this version does not know stay. [J3Thread.pull] and [J3Thread.pullAsked] change together.
   */
  private fun merged(file: JsonObject, was: JsonObject, now: JsonObject): JsonObject {
    val whole = LinkedHashMap(file)
    for (key in was.keys + now.keys + PULL_FIELDS) {
      val changed = if (key in PULL_FIELDS) PULL_FIELDS.any { was[it] != now[it] } else was[key] != now[key]
      if (!changed) continue
      val value = now[key]
      if (value == null) whole.remove(key) else whole[key] = value
    }
    return JsonObject(whole)
  }

  /**
   * Written to a temporary file, forced to the disk, and moved into place, so a crash never leaves half a thread file.
   * What the file holds that this version does not write stays in it ([merged]).
   */
  private fun write(thread: J3Thread) {
    val dir = folder(thread.id)
    Files.createDirectories(dir)
    val record = records[thread.id]
    val now = encoded(thread)
    val whole = record?.file?.let { merged(it, encoded(record.thread), now) } ?: now
    val temp = dir.resolve("$THREAD.tmp")
    FileChannel.open(temp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE).use { channel ->
      val bytes = ByteBuffer.wrap(json.encodeToString(JsonObject.serializer(), whole).toByteArray())
      while (bytes.hasRemaining()) channel.write(bytes)
      channel.force(true)
    }
    Files.move(temp, dir.resolve(THREAD), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    records[thread.id] = Record(thread, whole.takeIf { it != now })
  }

  private companion object {
    const val THREAD = "thread.json"
    const val TRANSCRIPT = "transcript.jsonl"
    /** The fields of a thread's pull request. A field of these that changed writes all of them ([merged]). */
    val PULL_FIELDS = setOf("pull", "pullAsked")
    const val TRASHED = "thread-"
    const val DELETED = ".j3-deleted"
    val TRASHED_NAME = Regex("thread-.+-[0-9a-f]{32}")

    /** An id as [create] makes it. */
    val GENERATED_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    val LOG = com.intellij.openapi.diagnostic.logger<ThreadStore>()
  }
}

/** What the user is told about [count] threads in [folder] that were not loaded; null when there is none. */
internal fun notLoadedNotice(count: Int, folder: Path): String? = when (count) {
  0 -> null
  1 -> "1 thread was not loaded: its record cannot be used. It is kept in $folder."
  else -> "$count threads were not loaded: their records cannot be used. They are kept in $folder."
}

@OptIn(ExperimentalPathApi::class)
internal fun removeWhole(folder: Path) = folder.deleteRecursively()

/** Removes the snapshots of [thread] from its repository. They are shared by a repository and its worktrees: the first folder that still is a checkout is asked. */
internal fun deleteCheckpointsOf(thread: J3Thread) {
  if (Scratch.isScratch(thread.projectPath)) return
  for (folder in listOf(thread.workDir, thread.projectPath).distinct()) {
    if (j3.checkpoints.Checkpoints(thread.id, Path.of(folder)).deleteAll()) return
  }
}

/** What makes a thread a review: the thread it reviews ([of]) or the pull request ([ofPull]), the program that was picked for it, [reviewer], and the request of an agent that it answers, [asked]. */
class ReviewMark(val of: j3.review.ReviewOf? = null, val ofPull: j3.pulls.PullReview? = null, val reviewer: AgentIdentity, val asked: j3.review.AskedOpinion? = null)
