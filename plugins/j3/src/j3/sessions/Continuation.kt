package j3.sessions

import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.continuedNotes
import j3.threads.notesTemplate
import j3.threads.readNotes
import j3.ui.threadLink
import j3.ui.threadOfLink
import java.util.ResourceBundle

private val words by lazy { ResourceBundle.getBundle("messages.J3Continuation") }
private const val ORIGINAL = "-continuation-origin"

/** Only a visible notice from j3 can identify the original thread. Messages and notes can contain arbitrary links. */
private fun originalThread(shown: List<TranscriptItem>): String? = shown.firstNotNullOfOrNull { item ->
  if (item is TranscriptItem.Notice && item.key.endsWith(ORIGINAL)) {
    item.link?.takeIf { threadOfLink(threadLink(it)) == it }
  }
  else null
}

/** The most characters of a first message that become the title of its thread. */
internal const val TITLE_LENGTH = 60

/** The start of a token at the end of a title. */
private val CUT_TOKEN = Regex("(?<![A-Za-z0-9])(?:${j3.talk.TOKEN_STARTS.replace("AKIA[A-Z0-9]{16}", "AKIA")})[A-Za-z0-9_-]*$")

/**
 * [title] as it goes to the agent, without its secrets. A title is the start of a first message, cut to its length: a
 * token that the cut went through is no longer known by its shape, so its start alone is enough there.
 */
private fun handedTitle(title: String, mask: (String) -> String): String =
  mask(title).let { if (title.length < TITLE_LENGTH) it else CUT_TOKEN.replace(it, "…") }

/** [title] without a start of one of [secrets] at its end: the cut of a title can go through a secret of j3's own tools, too. */
internal fun withoutCutSecret(title: String, secrets: Collection<String>): String {
  if (title.length < TITLE_LENGTH) return title
  val cut = secrets.filter { it.length >= 16 }.maxOfOrNull { secret -> (minOf(secret.length, title.length) downTo 4).firstOrNull { title.endsWith(secret.take(it)) } ?: 0 } ?: 0
  return if (cut == 0) title else title.dropLast(cut) + "…"
}

/** The source notes stay on disk. Only the new thread's path and the history links go into the prompt. */
internal class Continuation(
  private val source: String,
  private val original: String?,
  private val initial: String?,
  private val explanation: String?,
) {
  /** The new thread gets notes that say something. */
  val bringsNotes: Boolean get() = initial != null && explanation == null

  /** [mask] takes the secrets out of [title] and [branch]: both are text of the user's or an agent's. */
  fun head(title: String, branch: String?, hasNotes: Boolean, mask: (String) -> String): String = buildString {
    append(continueHead(handedTitle(title, mask), branch?.let(mask)))
    append("\nSource history: ").append(threadLink(source))
    if (original != null) append("\nOriginal history: ").append(threadLink(original))
    if (explanation != null) append('\n').append(explanation)
    if (hasNotes) append("\nRead this thread's own notes before you start. Check the decisions, rules and open work there.")
  }

  /** [made] says that this call wrote the notes. */
  class Notes(val message: String, val available: Boolean, val made: Boolean = false)

  /** Wait for the attachment check. On refusal the user can select a different source. */
  fun startNotes(store: ThreadStore, id: String): Notes? {
    if (initial == null) return null
    if (store.makeNotes(id, initial)) return Notes(explanation ?: words.getString("copied"), true, made = true)
    return if (readNotes(store.notesFile(id)) != null) Notes(words.getString("exists"), true) else Notes(words.getString("failed"), false)
  }

  /** Removes the notes that [startNotes] made, for a message that the agent did not take. Notes that somebody wrote in stay. */
  fun takeBackNotes(store: ThreadStore, id: String) {
    val file = store.notesFile(id)
    if (initial != null && readNotes(file) == initial) java.nio.file.Files.deleteIfExists(file)
  }

  fun links(notice: TranscriptItem.Notice): List<TranscriptItem.Notice> {
    val previous = notice.copy(link = source)
    if (original == null) return listOf(previous.copy(key = notice.key + ORIGINAL))
    return listOf(previous, TranscriptItem.Notice(notice.key + ORIGINAL, words.getString("original"), false, link = original))
  }
}

internal fun continuation(store: ThreadStore, source: String, shown: List<TranscriptItem>, keepsNotes: Boolean): Continuation {
  val original = originalThread(shown)?.takeUnless { it == source }
  if (!keepsNotes) return Continuation(source, original, null, null)
  // Notes have no turn numbers. A rewind can hide the turn that added a decision.
  if (shown.any { it is TranscriptItem.Cut }) return Continuation(source, original, notesTemplate(), words.getString("rewind"))
  val notes = readNotes(store.notesFile(source))
  val initial = notes?.let(::continuedNotes)
  val reason = when {
    notes == null -> words.getString("missing")
    initial == null -> words.getString("empty")
    else -> null
  }
  return Continuation(source, original, initial ?: notesTemplate(), reason)
}
