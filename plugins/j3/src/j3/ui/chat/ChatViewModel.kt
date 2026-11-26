package j3.ui.chat

import j3.agents.AgentCommand
import j3.agents.ModelChoice
import j3.permissions.PermissionMode
import j3.review.ReviewComment
import j3.review.ReviewComments
import j3.review.formatReview
import j3.sessions.QueuedMessage
import j3.sessions.ThreadSession
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.nio.file.Path

/** Everything the chat tab shows, as one value. */
data class ChatState(
  val title: String,
  val items: List<TranscriptItem>,
  /** [items] grouped for display. */
  val blocks: List<ChatBlock>,
  val running: Boolean,
  val canSend: Boolean,
  val models: List<ModelChoice>,
  val modelId: String?,
  val agentName: String,
  val permissionMode: PermissionMode,
  val permissionModes: List<PermissionMode>,
  val efforts: List<ModelChoice>,
  val effortId: String?,
  /** Review comments waiting to go out with the next message. */
  val comments: List<ReviewComment> = emptyList(),
  /** Follow-ups waiting for the running turn to end. */
  val queued: List<QueuedMessage> = emptyList(),
  /** When the running turn started, for the clock on it; null when nothing runs. */
  val turnStartedAt: Long? = null,
  /** The agent's own commands, for the `/` menu. Empty until the agent has started, and for agents that list none. */
  val commands: List<AgentCommand> = emptyList(),
  /** True while the thread's files are being listed for the first time, for the `@` menu to say so. */
  val filesListing: Boolean = false,
  /** Goes up each time the thread's files have been listed, so that a menu showing matches looks again. */
  val filesRevision: Int = 0,
  /** Every agent j3 knows by name, for the picker; the thread's own is [agentName]. */
  val agentNames: List<String> = emptyList(),
)

/**
 * The chat tab without its drawing: turns the store and the session into one [ChatState] and passes the user's
 * actions on. Holds no Compose types, so it is tested without a window.
 */
class ChatViewModel(
  val threadId: String,
  private val store: ThreadStore,
  private val session: ThreadSession,
  private val agentName: String,
  /** The permission modes this thread's agent supports. */
  private val modes: List<PermissionMode>,
  private val scope: CoroutineScope,
  private val comments: ReviewComments = ReviewComments(),
  private val drafts: Drafts = Drafts(),
  /** The names of all agents, for the picker to show beside the thread's own. */
  private val agentNames: List<String> = listOf(agentName),
) {
  // The thread's files for the `@` menu. Declared before the state below: reading the state looks at them.
  private val fileLock = Any()
  private var fileList: List<String>? = null
  private var filesLoading = false
  private var filesLoadedOnce = false
  /** When the thread's last turn had ended at the time of the last listing; a later end means the files may have changed. */
  private var filesLoadedFor: Long? = null
  private var filesRevision = 0

  // Several things can ask for a refresh at the same moment, on different threads. Reading and publishing is one
  // step, so an older reading can never be published over a newer one and leave the view behind for good.
  // Declared before the listeners below are started: they use it straight away.
  private val refreshLock = Any()

  // The draft: what was typed last and is not on disk yet, numbered so that writes can be told apart by age.
  private val draftLock = Any()
  private val draftWriteLock = Any()
  private var draftNumber = 0L
  private var draftWritten = 0L
  private var unsavedDraft: Pair<Long, String>? = null
  private var draftWriteWaiting = false
  /** The text this view last read from the disk or handed over to be written; null before either. */
  private var draftSeen: String? = null

  private val _state = MutableStateFlow(read())
  private fun refresh() = synchronized(refreshLock) { _state.value = read() }
  val state: StateFlow<ChatState> = _state

  init {
    // The revision cannot skip the last change, so the view never ends up showing a finished turn as running.
    scope.launch { store.revision.collect { refresh() } }
    scope.launch { session.models.collect { refresh() } }
    scope.launch { session.efforts.collect { refresh() } }
    scope.launch { comments.revision.collect { refresh() } }
    scope.launch { session.queued.collect { refresh() } }
    scope.launch { session.commands.collect { refresh() } }
  }

  /**
   * Sends [text] together with the review comments collected so far; comments alone are enough to send. While a turn
   * is running the message waits behind it.
   */
  fun send(text: String) {
    // Comments already promised to a message that is on its way are not offered to this one.
    val pending = comments.pending(threadId)
    if (text.isBlank() && pending.isEmpty()) return
    val ids = pending.map { it.id }
    comments.reserve(ids)
    // The session says whether the message is waiting or going out; this view's own idea of "running" can be a moment
    // old. Comments are deleted when the agent gets them, or at once when they are part of a waiting message, and
    // handed back if the turn ends before the agent got anything.
    val submitted = session.submit(
      formatReview(pending, text),
      // Whatever happens to the file, the promise ends here: a comment that could not be deleted shows up again
      // instead of staying hidden for good.
      onAccepted = { try { comments.clear(threadId, ids) } catch (_: Exception) {} finally { comments.release(ids) } },
      onDropped = { comments.release(ids) },
    )
    if (submitted == null) {
      comments.release(ids)
      return
    }
    // The session has the message from here on; what was typed is no longer a draft.
    flushDraft("")
    if (submitted.waiting) {
      // Part of a waiting message from here on. If that message is removed, the comments went with it.
      try { comments.clear(threadId, ids) } finally { comments.release(ids) }
    }
  }

  /** The text left in this thread's box the last time; empty when there is none. Reads a file: not for the UI thread. */
  fun draft(): String = drafts.read(threadId).also { synchronized(draftLock) { draftSeen = it } }

  /**
   * Notes [text] as the draft. It reaches the disk within half a second, however fast the user types: one write
   * carries the newest text, not one write per key.
   */
  fun saveDraft(text: String) {
    synchronized(draftLock) {
      unsavedDraft = ++draftNumber to text
      draftSeen = text
      if (draftWriteWaiting) return
      draftWriteWaiting = true
    }
    scope.launch(Dispatchers.IO) {
      delay(DRAFT_WRITE_MS)
      val (number, newest) = synchronized(draftLock) {
        draftWriteWaiting = false
        unsavedDraft.also { unsavedDraft = null }
      } ?: return@launch
      writeDraft(number, newest)
    }
  }

  /**
   * Writes [text] as the draft now, off the caller's thread. For the moments that cannot wait: the tab closing, a
   * message sent. It does not run in this view's scope, which is over by the time a closing tab asks.
   */
  @OptIn(DelicateCoroutinesApi::class)
  fun flushDraft(text: String): Job {
    val number = synchronized(draftLock) {
      unsavedDraft = null
      draftSeen = text
      ++draftNumber
    }
    return GlobalScope.launch(Dispatchers.IO) { writeDraft(number, text) }
  }

  /**
   * The box that shows [text] is going away. Writes the text if this box has something the disk does not: a write
   * still waiting, or text it never noted. A box that only shows what it read or already saved writes nothing, so a
   * second tab on the same thread cannot bring back a draft the first tab sent or replaced. Null when nothing is written.
   */
  fun closeDraft(text: String): Job? {
    val needed = synchronized(draftLock) {
      unsavedDraft != null || (text != draftSeen && (draftSeen != null || text.isNotEmpty()))
    }
    return if (needed) flushDraft(text) else null
  }

  /** Writes happen one at a time and never go back in time: an older text that comes late is dropped. */
  private fun writeDraft(number: Long, text: String) {
    synchronized(draftWriteLock) {
      if (number < draftWritten) return
      draftWritten = number
      // A thread deleted meanwhile gets nothing written, and cannot be deleted in the middle of the write.
      store.ifExists(threadId) { drafts.write(threadId, text) }
    }
  }

  /**
   * A file menu has opened. The thread's folder is listed the first time, and again when a turn has ended since the
   * last listing; off the caller's thread either way. Until a first list is there, the state says it is being made.
   */
  fun fileMenuOpened() {
    val thread = store.get(threadId) ?: return
    val turnEnd = thread.finishedAt
    synchronized(fileLock) {
      if (filesLoading || (filesLoadedOnce && filesLoadedFor == turnEnd)) return
      filesLoading = true
    }
    refresh()
    scope.launch(Dispatchers.IO) {
      var listed: List<String>? = null
      try {
        listed = try { listFiles(Path.of(thread.workDir)) } catch (_: java.io.IOException) { emptyList() }
      }
      finally {
        synchronized(fileLock) {
          filesLoading = false
          if (listed != null) {
            fileList = listed
            filesLoadedOnce = true
            filesLoadedFor = turnEnd
            filesRevision++
          }
        }
        refresh()
      }
    }
  }

  /** The files of the thread's folder that match [query], best first. Empty until the folder has been listed. */
  fun files(query: String): List<String> = matchFiles(synchronized(fileLock) { fileList } ?: emptyList(), query)

  /** The thread's earlier messages for ↑, newest first. */
  fun recall(): List<String> = recallable(_state.value.items)

  fun sendNow(id: String) {
    session.sendNow(id)
  }

  fun removeQueued(id: String) {
    session.removeQueued(id)
  }

  fun removeComment(id: String) {
    comments.remove(threadId, id)
  }

  fun stop() {
    scope.launch { session.stop() }
  }

  fun answer(permissionKey: String, choiceId: String?) {
    scope.launch { session.answer(permissionKey, choiceId) }
  }

  fun selectModel(id: String) {
    scope.launch { session.selectModel(id) }
  }

  fun selectPermissionMode(mode: PermissionMode) {
    scope.launch { session.selectPermissionMode(mode) }
  }

  fun selectEffort(id: String) {
    scope.launch { session.selectEffort(id) }
  }

  private companion object {
    const val DRAFT_WRITE_MS = 500L
  }

  private fun read(): ChatState {
    val thread = store.get(threadId)
    val running = thread?.state == ThreadState.WORKING || thread?.state == ThreadState.WAITING
    val items = if (thread == null) emptyList() else store.transcript(threadId)
    return ChatState(
      title = thread?.title ?: "",
      items = items,
      blocks = chatBlocks(items, running),
      running = running,
      canSend = thread != null && !running,
      models = session.models.value,
      modelId = thread?.modelId,
      agentName = agentName,
      permissionMode = thread?.permissionMode ?: PermissionMode.SUPERVISED,
      permissionModes = modes,
      efforts = session.efforts.value,
      effortId = thread?.effortId,
      comments = if (thread == null) emptyList() else comments.pending(threadId),
      queued = session.queued.value,
      turnStartedAt = thread?.turnStartedAt,
      commands = session.commands.value,
      agentNames = agentNames,
      filesListing = synchronized(fileLock) { filesLoading && fileList == null },
      filesRevision = synchronized(fileLock) { filesRevision },
    )
  }
}
