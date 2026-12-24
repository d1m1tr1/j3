package j3.ui.chat

import j3.J3Paths
import j3.agents.Attachment
import j3.threads.TranscriptItem
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** What is in a thread's box and not yet sent: the text and the files attached to it. */
@Serializable
data class Draft(val text: String = "", val attachments: List<Attachment> = emptyList()) {
  val isEmpty: Boolean get() = text.isBlank() && attachments.isEmpty()
}

/** What the box holds once the saved draft is read ([boxAfterRead]), and whether that is a new draft to save. */
data class AfterRead(val box: Draft, val save: Boolean)

/**
 * What the box holds once the saved draft [read] is known. [box] is what the box held at that moment. A box that
 * holds nothing shows [read]. A box whose tab comes to the front again gets its text back and not its files. The
 * box never showed the files of [read], so the user cannot have taken them away: they stay, with the files attached
 * meanwhile. Text typed while the draft was read is the text of the draft now. What differs from [read] is saved.
 */
fun boxAfterRead(read: Draft, box: Draft): AfterRead {
  if (box.text.isEmpty() && box.attachments.isEmpty()) return AfterRead(read, save = false)
  val held = Draft(box.text, (read.attachments + box.attachments).distinctBy { it.source ?: it.path })
  return AfterRead(held, save = held != read)
}

/** What is typed and not yet sent, per thread, in `<root>/<threadId>/draft.json`. */
open class Drafts(private val root: Path = J3Paths.threads()) {
  private val json = Json { ignoreUnknownKeys = true }

  /** The text of the draft; empty when there is none. */
  fun read(threadId: String): String = readDraft(threadId).text

  /** Empty when there is no draft, when it cannot be read, and when the thread's folder is gone. */
  fun readDraft(threadId: String): Draft = try {
    val file = root.resolve(threadId).resolve(DRAFT)
    if (Files.isRegularFile(file)) json.decodeFromString(Draft.serializer(), Files.readString(file)) else Draft()
  }
  catch (_: Exception) {
    Draft()
  }

  /** [readDraft], and null when the draft is there and cannot be read: its words are not known, and it is not taken for empty. */
  open fun readChecked(threadId: String): Draft? = try {
    val file = root.resolve(threadId).resolve(DRAFT)
    if (Files.isRegularFile(file)) json.decodeFromString(Draft.serializer(), Files.readString(file)) else if (Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) null else Draft()
  }
  catch (_: Exception) {
    null
  }

  /** Where files made for a thread's messages are kept: a pasted image, a long paste turned into a file. */
  fun attachmentsFolder(threadId: String): Path = root.resolve(threadId).resolve("attachments")

  /**
   * Blank [text] with no [attachments] removes the draft. Nothing is written for a thread whose folder does not exist:
   * a draft must not bring a deleted thread's folder back. A disk that refuses is not an error for whoever is typing.
   */
  open fun write(threadId: String, text: String, attachments: List<Attachment> = emptyList()) {
    val dir = root.resolve(threadId)
    try {
      if (text.isBlank() && attachments.isEmpty()) {
        Files.deleteIfExists(dir.resolve(DRAFT))
        return
      }
      if (!Files.isDirectory(dir)) return
      // Written beside the file and moved into place, so a crash never leaves half a draft.
      val temp = dir.resolve("$DRAFT.tmp")
      Files.writeString(temp, json.encodeToString(Draft.serializer(), Draft(text, attachments)))
      Files.move(temp, dir.resolve(DRAFT), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
    catch (_: IOException) {
    }
  }

  private companion object {
    const val DRAFT = "draft.json"
  }
}

/**
 * The message [back] did not go to the agent of the thread [threadId], and no view sent it: it is in front of the thread's draft on the disk
 * before this returns, and in a box of the thread that is drawn. Waits for the disk.
 */
internal fun backToBox(store: j3.threads.ThreadStore, threadId: String, back: Draft, drafts: Drafts = Drafts()) {
  kotlinx.coroutines.runBlocking { DraftWrites.await(threadId) }
  val mark = DraftWrites.written(threadId)
  val read = drafts.readDraft(threadId)
  DraftWrites.handOver(threadId) { newest -> backInBox(newest?.takeIf { it.first > mark }?.second ?: read, back) }
    ?.let { (number, draft) -> DraftWrites.writeInOrder(threadId, number) { store.ifExists(threadId) { drafts.write(threadId, draft.text, draft.attachments) } } }
  ComposerRequests.back(threadId, back)
}

/**
 * The writes of drafts that were scheduled and are not over, by thread. A view writes its draft off the caller's
 * thread, also after its tab closed: whoever removes a thread waits here first.
 */
internal object DraftWrites {
  private val waiting = java.util.concurrent.ConcurrentHashMap<String, MutableSet<kotlinx.coroutines.Job>>()
  /** Counts the drafts handed over to be written, of all threads: a larger number was handed over later. */
  private val handovers = java.util.concurrent.atomic.AtomicLong()

  /** What the views of one thread handed over and wrote. Locked by itself for a handover, by [writing] for a write. */
  private class Line {
    /** The draft handed over last, by any view of the thread, and its number. */
    var newest: Pair<Long, Draft>? = null
    /** The number of the draft written last; a write of a smaller one comes too late and writes nothing. */
    @Volatile var written = 0L
    val writing = Any()
  }

  private val lines = java.util.concurrent.ConcurrentHashMap<String, Line>()

  private fun line(threadId: String): Line = lines.computeIfAbsent(threadId) { Line() }

  /**
   * Hands over the draft that [make] makes of the newest one handed over (null before any), in one step that no
   * other view's handover of the thread can come between. Returns the draft and its number; null, and nothing is
   * handed over, when [make] gives null.
   */
  fun handOver(threadId: String, make: (newest: Pair<Long, Draft>?) -> Draft?): Pair<Long, Draft>? {
    val line = line(threadId)
    synchronized(line) {
      val draft = make(line.newest) ?: return null
      val handed = handovers.incrementAndGet() to draft
      line.newest = handed
      return handed
    }
  }

  /** [handOver] of [draft] as it is; its number. */
  fun handedOver(threadId: String, draft: Draft): Long = handOver(threadId) { draft }!!.first

  /** The number of the draft that is on the disk now, or of an older one. A view that reads the disk takes it first. */
  fun written(threadId: String): Long = lines[threadId]?.written ?: 0L

  /** The newest draft of [threadId] that a view handed over, when it was handed over after [mark]; null otherwise. */
  fun newerThan(threadId: String, mark: Long): Pair<Long, Draft>? = lines[threadId]?.let { synchronized(it) { it.newest } }?.takeIf { it.first > mark }

  /**
   * Runs [write] for the draft handed over as [number], unless a draft handed over after it was written already:
   * views write off their callers' threads, and an older draft that comes late must not replace a newer one.
   */
  fun writeInOrder(threadId: String, number: Long, write: () -> Unit) {
    val line = line(threadId)
    synchronized(line.writing) {
      if (number < line.written) return
      write()
      line.written = number
    }
  }

  fun track(threadId: String, write: kotlinx.coroutines.Job) {
    // Looked up, made and added to in one step: a set that a write which ended has just taken away is not added to.
    waiting.compute(threadId) { _, writes -> (writes ?: java.util.concurrent.ConcurrentHashMap.newKeySet()).apply { add(write) } }
    write.invokeOnCompletion { waiting.computeIfPresent(threadId) { _, writes -> writes.apply { remove(write) }.takeIf { it.isNotEmpty() } } }
  }

  /** Returns when every write scheduled for [threadId] so far is over. */
  suspend fun await(threadId: String) {
    while (true) {
      // Copied by walking it: toList() asks for the size first and then for the elements, which fails when a write
      // that ended takes itself out in between.
      val writes = ArrayList<kotlinx.coroutines.Job>().also { copy -> waiting[threadId]?.let { set -> for (write in set) copy += write } }
      if (writes.isEmpty()) return
      writes.forEach { it.join() }
    }
  }
}

private val REVIEW_HEADING = Regex("""\d+\. .* lines? \d+(-\d+)?""")

/**
 * What the user typed in a message, without the review comments `j3.review.formatReview` puts in front of it: a first
 * line that starts with "Review comments on your changes.", then per comment an empty line, a numbered line naming the
 * place, and lines indented by three spaces. A message that does not have that shape is returned as it is.
 *
 * The shape cannot tell the user's own text from one more comment when that text starts exactly like the next
 * numbered comment (`2. Foo.kt line 7`): such a start is taken for a comment and is not recalled.
 */
internal fun typedPart(message: String): String {
  val lines = message.lines()
  if (!lines[0].startsWith("Review comments on your changes. Lines starting with")) return message
  var at = 1
  var number = 1
  while (at + 1 < lines.size && lines[at].isEmpty() && lines[at + 1].startsWith("$number. ") && REVIEW_HEADING.matches(lines[at + 1])) {
    at += 2
    while (at < lines.size && lines[at].startsWith("   ")) at++
    number++
  }
  if (number == 1) return message
  return lines.drop(at).joinToString("\n").trim()
}

/** Earlier user messages for ↑, newest first, each without the review-comment preamble, blanks and repeats-in-a-row dropped. */
fun recallable(items: List<TranscriptItem>): List<String> {
  val result = ArrayList<String>()
  for (item in items.asReversed()) {
    if (item !is TranscriptItem.UserMessage) continue
    val text = typedPart(item.text)
    if (text.isBlank() || result.lastOrNull() == text) continue
    result += text
  }
  return result
}

/** Where ↑/↓ lands: an index into [recallable] of [count] messages; -1 is the draft being typed. Stays in [-1, count-1]. */
fun recallMove(current: Int, count: Int, up: Boolean): Int {
  val last = count.coerceAtLeast(0) - 1
  return (if (up) current + 1 else current - 1).coerceIn(-1, last)
}

/** Which recalled message the box shows; -1 when it shows what is being typed. */
data class Recall(val index: Int = -1)

/**
 * What ↑ or ↓ does in a box that shows [text]: the new place and the text to show, or null when the key is not for
 * recall and moves the caret as usual. ↑ recalls only from an empty box or from a recalled message that was not
 * edited; ↓ goes forward from such a message and ends at the empty box recall started from.
 */
fun recallStep(recall: Recall, text: String, history: List<String>, up: Boolean): Pair<Recall, String>? {
  val untouched = history.getOrNull(recall.index) == text
  val from = when {
    untouched -> recall.index
    up && text.isEmpty() -> -1
    else -> return null
  }
  if (history.isEmpty()) return null
  val next = recallMove(from, history.size, up)
  return Recall(next) to (history.getOrNull(next) ?: "")
}
