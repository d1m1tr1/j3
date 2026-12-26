package j3.sessions

import j3.agents.Attachment
import j3.review.ReviewComment
import j3.review.ReviewComments
import j3.threads.ThreadStore
import j3.ui.chat.Draft
import j3.ui.chat.DraftWrites
import j3.ui.chat.Drafts
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

/**
 * A message of the user that waits in the queue (#109, #120).
 * Stored on disk until handed to the agent or removed, so a close or abrupt kill restores it to the message box.
 */
@Serializable
internal data class HeldSteer(
  val id: String,
  val text: String,
  val attachments: List<Attachment> = emptyList(),
  val comments: List<ReviewComment> = emptyList(),
  val quotes: List<ThreadQuote> = emptyList(),
)

internal fun QueuedMessage.toHeldSteer(): HeldSteer = HeldSteer(
  id = id,
  text = if (comments.isNotEmpty()) rawText.orEmpty() else text,
  attachments = attachments,
  comments = comments,
  quotes = quotes,
)

/**
 * Puts [restored] in front of [existing] without losing what was already typed or attached.
 * Idempotent when [existing] already starts with [restored] (for example after an abrupt kill mid-restore).
 */
internal fun mergeRestoredDraft(existing: Draft, restored: Draft): Draft {
  val prefix = restored.text.trimEnd()
  val text = when {
    restored.text.isBlank() -> existing.text
    existing.text.isBlank() -> restored.text
    existing.text == restored.text || existing.text == prefix || existing.text.startsWith("$prefix\n\n") -> existing.text
    else -> "$prefix\n\n${existing.text}"
  }
  val attachments = (restored.attachments + existing.attachments).distinctBy { it.source ?: it.path }
  return Draft(text, attachments)
}

/**
 * Persists the user's waiting messages in `<threadDir>/held-steer.json` using atomic replace, and restores them into
 * the message box (draft, attachments, review comments, and quotes) on the next start without sending anything.
 */
internal class HeldSteers {
  private val json = Json { ignoreUnknownKeys = true }
  private val serializer = ListSerializer(HeldSteer.serializer())
  private val locks = ConcurrentHashMap<String, Any>()

  private fun lock(threadId: String): Any = locks.computeIfAbsent(threadId) { Any() }

  private fun file(store: ThreadStore, threadId: String): Path = store.notesFile(threadId).parent.resolve(FILE_NAME)

  /** The threads whose messages of an earlier run of j3 are not back in the box yet. */
  private val expected: MutableSet<String> = ConcurrentHashMap.newKeySet()

  /** The ids of those messages, as the file held them at the first look at it in this run. Read and written with the thread's [lock] held. */
  private val earlier = ConcurrentHashMap<String, Set<String>>()

  /** j3 starts: until [restore] is done for one of [threadIds], no write takes the messages of the run before out of its file. */
  fun expect(threadIds: Collection<String>) { expected += threadIds }

  /** The ids of the messages in the file that wait for [restore]; null when nothing is waited for. An [IOException] when the file cannot be read now: it is not empty then. */
  private fun earlierLocked(store: ThreadStore, threadId: String): Set<String>? =
    if (threadId !in expected) null else earlier.getOrPut(threadId) { readLocked(store, threadId).mapTo(HashSet()) { it.id } }

  private fun restoredLocked(threadId: String) {
    expected -= threadId
    earlier -= threadId
  }

  /**
   * Takes a fresh [snapshot] under this thread's lock and writes it atomically to disk.
   * Does nothing if the thread no longer exists, so a deleted thread's folder is never recreated.
   * False when the disk refused: the file is as it was, and a later write has to bring what this one had.
   */
  fun sync(store: ThreadStore, threadId: String, snapshot: () -> List<HeldSteer>?): Boolean = try {
    synchronized(lock(threadId)) {
      val messages = snapshot() ?: return true
      val before = earlierLocked(store, threadId)?.takeIf { it.isNotEmpty() }?.let { ids -> readLocked(store, threadId).filter { it.id in ids } }.orEmpty()
      writeLocked(store, threadId, before + messages)
    }
  }
  catch (_: IOException) {
    false
  }

  private fun writeLocked(store: ThreadStore, threadId: String, messages: List<HeldSteer>): Boolean {
    try {
      store.ifExists(threadId) {
        val target = file(store, threadId)
        val dir = target.parent
        if (messages.isEmpty()) {
          Files.deleteIfExists(target)
          return@ifExists
        }
        if (!Files.isDirectory(dir)) return@ifExists
        val temp = dir.resolve("$FILE_NAME.tmp")
        Files.writeString(temp, json.encodeToString(serializer, messages))
        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
      }
    }
    catch (_: IOException) {
      return false
    }
    catch (_: IllegalArgumentException) {
    }
    return true
  }

  /** The messages in the file. One that has no list of them in it is put aside. An [IOException] when it cannot be read now. */
  private fun readLocked(store: ThreadStore, threadId: String): List<HeldSteer> {
    val target = try { file(store, threadId) } catch (_: IllegalArgumentException) { return emptyList() }
    if (Files.notExists(target)) return emptyList()
    val list = try { json.decodeFromString(serializer, Files.readString(target)) }
    // No list, or no text at all: that does not change by a wait.
    catch (_: IllegalArgumentException) { null }
    catch (_: java.nio.charset.CharacterCodingException) { null }
    if (list != null) return list
    Files.move(target, target.resolveSibling("$FILE_NAME.unread"), StandardCopyOption.REPLACE_EXISTING)
    return emptyList()
  }

  /**
   * Restores any held steered messages on disk for [threadId] whose ids are not in [keepIds] (messages still live
   * in an active session). Returns true if at least one message was restored.
   */
  fun restore(
    store: ThreadStore,
    threadId: String,
    drafts: Drafts,
    comments: ReviewComments,
    quotes: ThreadQuotes,
    keepIds: Set<String> = emptySet(),
  ): Boolean = synchronized(lock(threadId)) {
    val before: Set<String>?
    val stored: List<HeldSteer>
    try {
      before = earlierLocked(store, threadId)
      stored = readLocked(store, threadId)
    }
    // Tried again when the thread is opened, or at the next start.
    catch (_: IOException) {
      return false
    }
    val (keeping, restoring) = stored.partition { it.id in keepIds || (before != null && it.id !in before) }
    if (restoring.isEmpty()) {
      restoredLocked(threadId)
      return false
    }
    val thread = store.get(threadId) ?: return false

    val combinedText = restoring.map { it.text }.filter { it.isNotBlank() }.joinToString("\n\n")
    val combinedAttachments = restoring.flatMap { it.attachments }.distinctBy { it.source ?: it.path }
    val combinedComments = restoring.flatMap { it.comments }.distinctBy { it.id }
    val combinedQuotes = restoring.flatMap { it.quotes }.distinctBy { it.id }

    if (combinedText.isNotBlank() || combinedAttachments.isNotEmpty()) {
      val restoredDraft = Draft(combinedText, combinedAttachments)
      val mark = DraftWrites.written(threadId)
      val read = drafts.readDraft(threadId)
      DraftWrites.handOver(threadId) { newest ->
        mergeRestoredDraft(newest?.takeIf { it.first > mark }?.second ?: read, restoredDraft)
      }?.let { (number, draft) ->
        DraftWrites.writeInOrder(threadId, number) {
          store.ifExists(threadId) { drafts.write(threadId, draft.text, draft.attachments) }
        }
      }
    }

    if (combinedComments.isNotEmpty()) {
      store.ifExists(threadId) { comments.restore(threadId, combinedComments) }
    }

    if (combinedQuotes.isNotEmpty()) {
      val sameProject = combinedQuotes.filter { ofSameProject(it.fromProject, thread.projectPath) }
      if (sameProject.isNotEmpty()) quotes.giveBack(threadId, sameProject)
    }

    writeLocked(store, threadId, keeping)
    restoredLocked(threadId)
    true
  }

  companion object {
    val shared = HeldSteers()
    private const val FILE_NAME = "held-steer.json"
  }
}
