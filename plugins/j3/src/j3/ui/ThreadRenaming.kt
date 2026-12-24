package j3.ui

import j3.threads.J3Thread
import j3.threads.TITLE_MAX_CHARS
import j3.threads.automaticNameOf
import j3.threads.effectiveOwnName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.text.MessageFormat
import java.util.ResourceBundle

private val renameWords by lazy { ResourceBundle.getBundle("messages.J3Rename") }

internal fun renameWord(key: String, vararg parts: Any): String =
  if (parts.isEmpty()) renameWords.getString(key) else MessageFormat.format(renameWords.getString(key), *parts)

/** Where the name of a thread is edited: in its row of the list, or on its tab. */
enum class RenamePlace { ROW, TAB }

/**
 * The name of the thread [threadId] is being edited: the field begins with [text], and shows [automatic] while it is empty. Each edit is one
 * of its own, also a second one of the same name: no `data class`.
 */
class Renaming(val threadId: String, val text: String, val automatic: String, val place: RenamePlace)

/** The field for the name of [thread]: with nothing in it where the thread has no message and no name yet. */
internal fun renamingOf(thread: J3Thread, place: RenamePlace): Renaming {
  val fresh = effectiveOwnName(thread) == null && !j3.projects.threadStarted(thread) && (thread.title.isBlank() || thread.title == "New thread")
  return Renaming(thread.id, if (fresh) "" else thread.title, automaticNameOf(thread).ifBlank { renameWord("rename.empty.default") }, place)
}

/**
 * What of [typed] goes into a name that has [kept] characters beside it: one line, with a space for each blank, and no more than a
 * name can hold. What is over that is not taken. Never half of a character.
 */
internal fun nameTakes(kept: Int, typed: String): String {
  val line = buildString(typed.length) {
    for (c in typed) if (c.isWhitespace()) append(' ') else if (!c.isISOControl()) append(c)
  }
  val cut = line.take((TITLE_MAX_CHARS - kept).coerceAtLeast(0))
  return if (cut.length < line.length && cut.lastOrNull()?.isHighSurrogate() == true) cut.dropLast(1) else cut
}

/**
 * The one name that is edited, in all lists and tabs of a window. [write] saves a name and gives the thread as it is then, null when
 * nothing changed; it throws when the disk refuses. [saved] is told of the new name, [failed] of the sentence for the user.
 */
internal class ThreadRenaming(
  private val scope: CoroutineScope, private val get: (String) -> J3Thread?, private val write: (id: String, name: String) -> J3Thread?,
  private val saved: (J3Thread) -> Unit, private val failed: (threadId: String, words: String) -> Unit,
) {
  private val _now = MutableStateFlow<Renaming?>(null)
  val now: StateFlow<Renaming?> = _now

  /** Closes the field on a tab that is open, or waits to open. On the UI thread. */
  var closeTab: (() -> Unit)? = null

  /** The save that was asked for last: the next one waits for it, so of two names of a thread the later one stays. */
  private var last: Job? = null

  /** Opens the field for the thread [threadId], in place of any other one. Null for a thread that is gone. */
  fun begin(threadId: String, place: RenamePlace): Renaming? {
    closeTab.also { closeTab = null }?.invoke()
    return get(threadId)?.let { renamingOf(it, place) }?.also { _now.value = it }
  }

  /** Closes the field [of] with nothing changed. One that was opened since stays. */
  fun leave(of: Renaming) {
    _now.compareAndSet(of, null)
  }

  /**
   * Closes the field [of] and gives the thread the name [typed]; an empty one brings the automatic name back. Null when there is nothing to
   * save, and when another field was opened since. On the UI thread.
   */
  fun keep(of: Renaming, typed: String): Job? {
    if (!_now.compareAndSet(of, null) || typed == of.text) return null
    val before = last
    return scope.launch(kotlinx.coroutines.Dispatchers.IO) {
      before?.join()
      try { write(of.threadId, typed)?.let(saved) }
      catch (e: kotlinx.coroutines.CancellationException) { throw e }
      catch (e: Exception) {
        com.intellij.diagnostic.rethrowControlFlowException(e)
        get(of.threadId)?.let { failed(it.id, renameWord("rename.failed", it.title)) }
      }
    }.also { last = it }
  }
}
