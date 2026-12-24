package j3.ui

import j3.threads.J3Thread
import j3.threads.TITLE_MAX_CHARS
import j3.threads.automaticNameOf
import j3.threads.effectiveOwnName
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
class Renaming(
  val threadId: String, val text: String, val automatic: String, val place: RenamePlace,
  /** The name it began with is one that the user gave. */
  val own: Boolean = false,
)

/** The name [text] that a thread has, and whether it is the user's [own]. */
private class NameThen(val text: String, val own: Boolean)

/** The name of [thread] after the one that waits to be saved, [waiting], as it was typed; null when none waits. */
private fun nameThen(thread: J3Thread, waiting: String?): NameThen =
  if (waiting == null) NameThen(thread.title, effectiveOwnName(thread) != null)
  else j3.threads.cleanTitle(waiting)?.let { NameThen(it, own = true) } ?: NameThen(automaticNameOf(thread), own = false)

/** The field for the name of [thread], with [waiting] still to be saved: with nothing in it where the thread has no message and no name yet. */
internal fun renamingOf(thread: J3Thread, place: RenamePlace, waiting: String? = null): Renaming {
  val name = nameThen(thread, waiting)
  val fresh = !name.own && !j3.projects.threadStarted(thread) && (name.text.isBlank() || name.text == "New thread")
  return Renaming(thread.id, if (fresh) "" else name.text, automaticNameOf(thread).ifBlank { renameWord("rename.empty.default") }, place, name.own)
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
 * The one name that is edited, in all lists and tabs of a window. The names go to [saves], which is the app's. [failed] is told the sentence
 * for the user when the disk refuses.
 */
internal class ThreadRenaming(
  private val get: (String) -> J3Thread?, private val saves: j3.threads.NameSaves, private val failed: (words: String) -> Unit,
) {
  private val _now = MutableStateFlow<Renaming?>(null)
  val now: StateFlow<Renaming?> = _now

  /** Closes the field on a tab that is open, or waits to open. On the UI thread. */
  var closeTab: (() -> Unit)? = null

  /** Opens the field for the thread [threadId], in place of any other one. Null for a thread that is gone. */
  fun begin(threadId: String, place: RenamePlace): Renaming? {
    closeTab.also { closeTab = null }?.invoke()
    // What waits is looked at before the thread: a save that ends in between is then seen twice, and never missed.
    val waiting = saves.waiting(threadId)
    return get(threadId)?.let { renamingOf(it, place, waiting) }?.also { _now.value = it }
  }

  /** Closes the field [of] with nothing changed. One that was opened since stays. */
  fun leave(of: Renaming) {
    ends(of)
  }

  /** The edit [of] is over: nothing of its field is held any more. False when another one was opened since. */
  private fun ends(of: Renaming): Boolean = _now.compareAndSet(of, null).also { if (it) closeTab = null }

  /**
   * Closes the field [of] and gives the thread the name [typed]; an empty one brings the automatic name back. Null when there is nothing to
   * save, and when another field was opened since. On the UI thread.
   */
  fun keep(of: Renaming, typed: String): Job? {
    if (!ends(of) || typed == of.text && stands(of)) return null
    return saves.save(of.threadId, typed) { get(of.threadId)?.let { failed(renameWord("rename.failed", it.title)) } }
  }

  /** Whether the thread will still have the name that [of] began with, once all is saved. An automatic one that changed by itself is no other name. */
  private fun stands(of: Renaming): Boolean {
    val waiting = saves.waiting(of.threadId)
    val then = nameThen(get(of.threadId) ?: return true, waiting)
    return if (of.own) then.own && then.text == of.text else !then.own
  }
}
