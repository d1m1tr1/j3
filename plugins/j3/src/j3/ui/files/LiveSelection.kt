package j3.ui.files

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.event.SelectionEvent
import com.intellij.openapi.editor.event.SelectionListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VirtualFile
import j3.sessions.SelectionPayload
import j3.sessions.ThreadSessions
import j3.settings.J3SettingsService
import j3.ui.chat.ComposerRequests
import j3.ui.chat.J3_DIFF_PATH
import j3.ui.chat.J3_DIFF_THREAD
import j3.workspace.J3Workspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import j3.sessions.selectionKey
import j3.ui.right.relativeInFolder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * The lines that are selected in a file of the folder of the thread [threadId]: the [path] of the file from the top
 * of that folder, and the first and the last line, counted from 1. [sentLines] says how many of the lines go with
 * their text when the selection is too long to go whole: null for all of them.
 */
data class LiveSelection(val threadId: String, val path: String, val startLine: Int, val endLine: Int, val sentLines: Int? = null) {
  /** What says that this is the same selection: the file and the lines. */
  val key: String get() = selectionKey(path, startLine, endLine)
}

/** The most lines and characters of a selection that go with the message as text; of a longer one the first whole lines go, and the rest is named. */
const val SELECTION_MAX_LINES = 400
const val SELECTION_MAX_CHARS = 20_000

/**
 * The selection that goes with the next message of a thread: of the thread that owns the file ([owner]), when the
 * file at [path] is inside that thread's [folder], something is selected ([hasSelection]) and the setting is on
 * ([enabled]). Lines are counted from 1. None for a file of no thread, of a project without a thread in front, and
 * of another place. The disk is not read.
 */
fun liveSelection(owner: Owner?, path: String, folder: String, startLine: Int, endLine: Int, hasSelection: Boolean, enabled: Boolean): LiveSelection? {
  val threadId = owner?.threadId ?: return null
  if (!enabled || !hasSelection) return null
  val first = minOf(startLine, endLine)
  val last = maxOf(startLine, endLine)
  if (first < 1) return null
  val relative = relativeInFolder(path, folder) ?: return null
  return LiveSelection(threadId, relative, first, last)
}

private fun number(line: Int): String = "%,d".format(java.util.Locale.US, line)

private fun linesText(startLine: Int, endLine: Int): String = if (startLine == endLine) number(startLine) else "${number(startLine)}–${number(endLine)}"

/** The chip of a selection: `Composer.kt 12–20`, and `Composer.kt 12` for one line. */
fun selectionChip(sel: LiveSelection): String = selectionChip(sel.path, sel.startLine, sel.endLine)

fun selectionChip(path: String, startLine: Int, endLine: Int): String = "${path.substringAfterLast('/')} ${linesText(startLine, endLine)}"

/** The chip of a selection in its parts: the [name] of the file, the [lines], and for a selection that is too long to go whole what of it goes ([note]). */
data class ChipParts(val name: String, val lines: String, val note: String?)

/** The parts of the chip of the lines [startLine] to [endLine] of [path]; [sentLines] as [LiveSelection.sentLines]. */
fun chipParts(path: String, startLine: Int, endLine: Int, sentLines: Int?): ChipParts {
  val note = when (sentLines) {
    null -> null
    0 -> "· named, not sent"
    1 -> "· first line goes"
    else -> "· first ${number(sentLines)} lines go"
  }
  return ChipParts(path.substringAfterLast('/'), linesText(startLine, endLine), note)
}

/** What the chip of a selection that is too long says under the pointer. */
const val LIMIT_TIP = "A selection goes whole up to 400 lines or 20,000 characters; the rest is named, not sent"

/** What the chip of the live selection says under the pointer: the whole path, the lines, and what a click does. */
fun selectionTip(path: String, startLine: Int, endLine: Int, sentLines: Int?): String =
  if (sentLines != null) LIMIT_TIP
  else "$path, ${if (startLine == endLine) "line" else "lines"} ${linesText(startLine, endLine)}. Goes with your next message. Click to show it in the file."

/** What the chip of a pinned selection says under the pointer. */
const val PINNED_TIP = "Pinned: these lines as they were when pinned"

/** What the name of a selection under a sent message says under the pointer. */
const val SENT_TIP = "Opens the file at these lines"

private fun twoWords(title: String): String = title.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.take(2).joinToString(" ").ifEmpty { "New thread" }

/** What the bottom bar says on the tab of the file, in its two parts: the lines, and `→ Fix paste`, the thread they go to, its title in two words. */
fun goesToParts(sel: LiveSelection, title: String): Pair<String, String> = linesText(sel.startLine, sel.endLine) to "→ ${twoWords(title)}"

/** `12–20 → Fix paste`: [goesToParts] in one line. */
fun selectionGoesTo(sel: LiveSelection, title: String): String = goesToParts(sel, title).let { (lines, thread) -> "$lines $thread" }

/** What the words of the bottom bar say under the pointer. */
fun goesToTip(title: String): String = "These lines go with the next message of the thread “${twoWords(title)}”. Click to open its tab."

/** What of a selection goes as text: the [text], and how many [lines] it holds when that is not all of them (null for all). */
class Cut(val text: String?, val lines: Int?)

/**
 * What goes of a selection of [lines] lines and [whole] characters, of which [head] is the start: at most the first
 * [maxChars] characters. A selection within both limits goes whole. Of a longer one the first whole lines go, at
 * most [maxLines] of them and only those that end within [head]: no part of a line goes.
 */
fun cutSelection(head: String, whole: Int, lines: Int, maxLines: Int = SELECTION_MAX_LINES, maxChars: Int = SELECTION_MAX_CHARS): Cut {
  val start = if (head.length > maxChars) head.substring(0, maxChars) else head
  val cutByChars = whole > start.length
  val split = start.split('\n')
  // A selection that ends behind the line end of its last line: that end begins no line of it.
  val pieces = if (!cutByChars && split.size > 1 && split.last().isEmpty()) split.dropLast(1) else split
  if (!cutByChars && lines <= maxLines && pieces.size <= maxLines) return Cut(start, null)
  // Cut in a line, or at its very end: what stands after the last line end is not a whole line.
  val kept = (if (cutByChars) pieces.dropLast(1) else pieces).take(maxLines)
  return if (kept.isEmpty()) Cut(null, 0) else Cut(kept.joinToString("\n"), kept.size)
}

/**
 * [sel] as it goes with a message. [text] is the start of what the editor holds of the lines, null when it could
 * not be read, and [whole] is how many characters the selection has. What goes of it is [cutSelection].
 */
fun selectionPayload(sel: LiveSelection, text: String?, whole: Int = text?.length ?: 0, maxLines: Int = SELECTION_MAX_LINES, maxChars: Int = SELECTION_MAX_CHARS): SelectionPayload {
  if (text == null || text.isEmpty()) return SelectionPayload(sel.path, sel.startLine, sel.endLine, null)
  val cut = cutSelection(text, whole, sel.endLine - sel.startLine + 1, maxLines, maxChars)
  return SelectionPayload(sel.path, sel.startLine, sel.endLine, cut.text, cut.lines)
}

/** [sel] after a message took the selection of the key [sentKey] with it: gone, until the selection is another. */
fun afterSend(sel: LiveSelection?, sentKey: String?): LiveSelection? = sel?.takeIf { it.key != sentKey }

/**
 * Whether the file at [path] really is inside [folder]: both as the disk has them, with every link resolved. A
 * [path] that does not start at the root is taken from the top of the folder. A file or a folder that cannot be
 * asked is not inside. Asks the disk: not for the UI thread.
 */
fun reallyInside(path: String, folder: String): Boolean = realInside(path, folder) != null

/** The file at [path] as the disk has it, when it really is inside [folder] ([reallyInside]); null when it is not. Asks the disk. */
private fun realInside(path: String, folder: String): java.nio.file.Path? = try {
  if (path.isEmpty() || folder.isEmpty()) null
  else {
    val top = java.nio.file.Path.of(folder).toRealPath()
    val file = (if (path.startsWith("/")) java.nio.file.Path.of(path) else java.nio.file.Path.of(folder).resolve(path)).toRealPath()
    file.takeIf { it != top && it.startsWith(top) }
  }
}
catch (_: Exception) {
  null
}

/** What the disk knows a file by: where it really is ([real]), and its [key] there. */
data class FileIdentity(val real: String, val key: String)

/**
 * The identity of the file that really is at [real], when it is a [regular] file and the disk gave a [key] for it;
 * null for any other. A disk that gives no key cannot tell a file from another one under its name: then there is
 * no identity, and nothing rests on one.
 */
fun identityOf(real: String, regular: Boolean, key: Any?): FileIdentity? = if (regular && key != null) FileIdentity(real, key.toString()) else null

/**
 * What the disk knows the file at [path] by, when it is a regular file that really is inside [folder]
 * ([reallyInside]); null for any other. Another file under the same name has another identity. Only what the file
 * is, is asked: the file is not opened. Asks the disk: not for the UI thread.
 */
fun fileIdentity(path: String, folder: String): FileIdentity? = try {
  realInside(path, folder)?.let { real ->
    val attributes = java.nio.file.Files.readAttributes(real, java.nio.file.attribute.BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS)
    identityOf(real.toString(), attributes.isRegularFile, attributes.fileKey())
  }
}
catch (_: Exception) {
  null
}

/**
 * What the disk knows the file at [path] by, wherever it really is; null for what is no regular file, and for a disk
 * that gives no key. The file is not opened. Asks the disk: not for the UI thread.
 */
fun identityAt(path: String): FileIdentity? = try {
  val real = java.nio.file.Path.of(path).toRealPath()
  val attributes = java.nio.file.Files.readAttributes(real, java.nio.file.attribute.BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS)
  identityOf(real.toString(), attributes.isRegularFile, attributes.fileKey())
}
catch (_: Exception) {
  null
}

/**
 * Whether the text that an editor holds may go with a message: the file it was [loaded] from at its last load is
 * the file that the containment check sees [now]. No record, or a file the disk cannot say, gives no text.
 */
fun textAllowed(loaded: Any?, now: Any?): Boolean = loaded != null && now != null && loaded == now

/**
 * What is recorded for a text that was compared with the file at its path: the identity the file had [before] the
 * comparison, when it was the same [after] it and the file held the text of the editor ([sameText]). Null otherwise:
 * a file that was put in its place meanwhile, or that holds another text, is not the file the text is of.
 */
fun checkedIdentity(before: Any?, after: Any?, sameText: Boolean): Any? = before?.takeIf { it == after && sameText }

/** The largest file whose text is compared for a record. A larger file has none: its lines go without text. */
private const val RECORD_MAX_BYTES = 8L * 1024 * 1024

/**
 * What the disk knows the file at [path] by, when that file holds [text] now ([checkedIdentity]); null otherwise.
 * [decode] makes the text of the bytes as the editor does. The bytes are compared and dropped: nothing of them is
 * kept or logged. Reads the file: not for the UI thread.
 */
fun identityHolding(path: String, text: CharSequence, decode: (ByteArray) -> CharSequence?): FileIdentity? = try {
  val before = identityAt(path)
  val same = before != null && run {
    val real = java.nio.file.Path.of(before.real)
    if (java.nio.file.Files.size(real) > RECORD_MAX_BYTES) false
    else java.nio.file.Files.newInputStream(real, java.nio.file.LinkOption.NOFOLLOW_LINKS).use { it.readAllBytes() }.let { bytes -> decode(bytes)?.let { decoded -> com.intellij.openapi.util.text.StringUtil.equals(decoded, text) } == true }
  }
  checkedIdentity(before, identityAt(path), same) as FileIdentity?
}
catch (_: Exception) {
  null
}

/**
 * The text an editor holds for a file of these [bytes]: without the byte order mark [bom], read in [charset], with
 * every line break as one line feed.
 */
fun editorText(bytes: ByteArray, bom: ByteArray?, charset: java.nio.charset.Charset): CharSequence {
  val skip = if (bom != null && bom.isNotEmpty() && bytes.size >= bom.size && bom.indices.all { bytes[it] == bom[it] }) bom.size else 0
  return com.intellij.openapi.util.text.StringUtil.convertLineSeparators(String(bytes, skip, bytes.size - skip, charset))
}

/** The record of a document after a save found the file [now] at its path: a save of j3 ([ours]) replaces the [record], any other keeps it. */
fun recordAfterSave(record: Any?, ours: Boolean, now: Any?): Any? = if (ours) now else record

/** How much of a selection goes with a message. */
enum class TextGoes { NOTHING, LINES, TEXT }

/**
 * How much of a selection goes: nothing when its file is not in its folder ([now] is null), the path and the lines
 * when the text was [loaded] from another file or from none that is known ([textAllowed]), and the text otherwise.
 */
fun whatGoes(now: Any?, loaded: Any?): TextGoes = when {
  now == null -> TextGoes.NOTHING
  textAllowed(loaded, now) -> TextGoes.TEXT
  else -> TextGoes.LINES
}

/**
 * The file that each document was loaded from, as the disk knew it at the last load. Kept for as long as the
 * document lives. Safe to use from several threads at once.
 */
class LoadedFrom {
  private class Entry(var ticket: Long, var identity: Any?)
  private val entries = java.util.WeakHashMap<Any, Entry>()
  private var tickets = 0L

  /** [document] is loaded or reloaded now: it has no record until [loaded] is called with the ticket given here. */
  @Synchronized fun loading(document: Any): Long {
    val ticket = ++tickets
    entries[document] = Entry(ticket, null)
    return ticket
  }

  /** The disk said [identity] for the load with [ticket]. The answer for an older load is dropped. */
  @Synchronized fun loaded(document: Any, ticket: Long, identity: Any?) {
    entries[document]?.takeIf { it.ticket == ticket }?.identity = identity
  }

  /** The ticket of the last load of [document]; null for a document with no load on record. */
  @Synchronized fun ticketOf(document: Any): Long? = entries[document]?.ticket

  /**
   * A save found the file [now] at the path of [document]: see [recordAfterSave]. [ticket] is the load the document
   * had when it was saved ([ticketOf]): the answer for a save before a later reload is dropped, and a document with
   * no load on record stays without.
   */
  @Synchronized fun saved(document: Any, ticket: Long?, ours: Boolean, now: Any?) {
    entries[document]?.takeIf { ticket != null && it.ticket == ticket }?.let { it.identity = recordAfterSave(it.identity, ours, now) }
  }

  /** The record of [document]; null for none. */
  @Synchronized fun of(document: Any): Any? = entries[document]?.identity

  companion object {
    /** The records of this run of j3. */
    val shared = LoadedFrom()
  }
}

/** What a thread says of the pins that did not go with a message, by the [paths] of their files; null for none. A few are named. */
fun pinsDropped(paths: List<String>): String? {
  val names = paths.map { j3.worktrees.shownName(it.substringAfterLast('/')) }.distinct()
  if (names.isEmpty()) return null
  if (names.size == 1) return "The pinned lines of ${names[0]} were not sent: the file is another one than when they were pinned."
  val named = if (names.size <= 3) names.dropLast(1).joinToString(", ") + " and " + names.last() else names.take(3).joinToString(", ") + " and ${names.size - 3} more"
  return "The pinned lines of $named were not sent: these files are other ones than when they were pinned."
}

/**
 * What was found out about where the files of the editors really are: for an editor, whether its file is inside a
 * folder ([reallyInside]). Kept for as long as the editor lives. Safe to use from several threads at once.
 */
class KnownInside {
  private class Entry(val path: String, val folder: String, val inside: Boolean)
  private val entries = java.util.WeakHashMap<Any, Entry>()

  /** Whether the file at [path] of the editor [source] is inside [folder]; null when that was not asked yet. */
  @Synchronized fun known(source: Any, path: String, folder: String): Boolean? = entries[source]?.takeIf { it.path == path && it.folder == folder }?.inside

  @Synchronized fun learn(source: Any, path: String, folder: String, inside: Boolean) {
    entries[source] = Entry(path, folder, inside)
  }

  @Synchronized fun forget(source: Any) {
    entries.remove(source)
  }
}

/**
 * Asks where the files of the editors really are, and keeps the answers ([KnownInside]). [check] asks the disk
 * ([reallyInside]); it runs through [io], off the UI thread, and what follows an answer runs through [ui]. An
 * answer that is kept is never the last word: the disk is asked again each time, because a link can be made to lead
 * elsewhere while an editor is open. Safe to use from several threads at once.
 */
class InsideGate(private val check: (path: String, folder: String) -> Boolean, private val io: (() -> Unit) -> Unit, private val ui: (() -> Unit) -> Unit) {
  private val kept = KnownInside()

  /**
   * Whether the file at [path] of the editor [source] is inside [folder], as far as it is known now; null when it
   * was not asked yet. The disk is asked again, and when its answer is another than the one given here, [changed]
   * runs: whoever asked looks again.
   */
  fun admit(source: Any, path: String, folder: String, changed: () -> Unit): Boolean? {
    val said = kept.known(source, path, folder)
    io {
      val now = check(path, folder)
      kept.learn(source, path, folder, now)
      if (now != said) ui(changed)
    }
    return said
  }

  /** Asks the disk now, whatever is kept, and gives the answer to [then]. For what must not rest on an old answer: a pin. */
  fun fresh(source: Any, path: String, folder: String, then: (Boolean) -> Unit) {
    io {
      val now = check(path, folder)
      kept.learn(source, path, folder, now)
      ui { then(now) }
    }
  }

  /** What is kept, and the disk is not asked. */
  fun known(source: Any, path: String, folder: String): Boolean? = kept.known(source, path, folder)

  /** An answer of the disk that was asked for elsewhere, a moment ago: it is kept. */
  fun learn(source: Any, path: String, folder: String, inside: Boolean) = kept.learn(source, path, folder, inside)

  fun forget(source: Any) = kept.forget(source)
}

/** The things whose selection changed, in the order of their last change. Safe to use from several threads at once. */
class ChangeOrder<T : Any> {
  private val items = LinkedHashSet<T>()

  @Synchronized fun touch(item: T) {
    items.remove(item)
    items.add(item)
  }

  @Synchronized fun remove(item: T) {
    items.remove(item)
  }

  /** [item] and everything that changed after it, the latest last; nothing for an item that is not known. */
  @Synchronized fun since(item: T): List<T> = items.toList().let { all -> all.indexOf(item).let { if (it < 0) emptyList() else all.subList(it, all.size) } }
}

/** [sel] when its file is known to be [inside] its thread's folder; none while that is not known, and for a file that is elsewhere. */
fun admitted(sel: LiveSelection?, inside: Boolean?): LiveSelection? = sel?.takeIf { inside == true }

/**
 * A selection as its editor holds it at one moment: the lines, counted from 1, the start of their [text], and how
 * many characters it has as a [whole]. [stamp] says which state of the document the text is of.
 */
class SelectionNow(
  val startLine: Int, val endLine: Int, val text: String?, val whole: Int = text?.length ?: 0, val stamp: Long = 0,
  val revision: String? = null, val unsaved: Boolean? = null,
)

/** A run of selected text in an editor, by its two offsets. */
data class Block(val start: Int, val end: Int)

/** Of the [blocks] of several carets or of a column selection: the first in the file that holds something. */
fun firstBlock(blocks: List<Block>): Block? = blocks.filter { it.end > it.start }.minByOrNull { it.start }

/**
 * The lines of a block, counted from 1, from the lines its ends are in, counted from 0. A block that ends at the
 * start of a line ([endsAtLineStart]) does not hold that line.
 */
fun blockLines(startLine: Int, endLine: Int, endsAtLineStart: Boolean): Pair<Int, Int> =
  (startLine + 1) to (if (endsAtLineStart && endLine > startLine) endLine else endLine + 1)

/**
 * What a message took with it: the [payloads], of which the first [pinned] were pinned and the rest was the live
 * selection. It knows which selection that was, and where the pinned ones were pinned: only that is given back.
 */
class TakenSelections internal constructor(
  val payloads: List<SelectionPayload>, val pinned: Int, internal val hid: Pair<Long, Long>?, internal val folders: List<String>,
  /** By pin: what says whether its file is still the file it was pinned from; null for a pin that is not asked about. */
  internal val guards: List<(() -> Boolean)?> = emptyList(),
  /** The paths of the pins that did not go, because their file is another one by now. They are pinned no more. */
  val dropped: List<String> = emptyList(),
)

/** The things that changed, each once, in the order of their last change. Safe to use from several threads at once. */
class LatestLast<T : Any> {
  private val items = LinkedHashSet<T>()

  @Synchronized fun add(item: T) {
    items.remove(item)
    items.add(item)
  }

  @Synchronized fun remove(item: T) {
    items.remove(item)
  }

  /** What changed since the last call, the latest last; nothing of it is kept. */
  @Synchronized fun drain(): List<T> = items.toList().also { items.clear() }
}

/**
 * The selections of the threads: for each thread the one that is live in an editor, and those the user pinned.
 * In memory only. Safe to use from several threads at once.
 *
 * A live selection is of one editor ([set] names it by anything that stays the same for that editor). A thread has
 * one, the newest. What a message took, and what the user closed, is not shown again until the selection changes.
 * Each is of the folder its thread worked in when it was made: for a thread that works elsewhere by then it is
 * neither shown nor sent.
 */
class LiveSelections {
  /** One selection as it was made: [id] is its own, and no later selection of the same lines has it. */
  private class Live(
    val id: Long, val source: Any, val sel: LiveSelection, val folder: String, val block: Any?, val read: () -> SelectionNow?, val release: () -> Unit, val goes: () -> TextGoes,
    val stamp: () -> Long,
  ) {
    /** How many messages read its text at this moment, whether it is no longer held, and whether what it holds was let go. Under [lock]. */
    var reading = 0
    var over = false
    var released = false
  }
  private class Pinned(val payload: SelectionPayload, val folder: String, val same: (() -> Boolean)?)

  /**
   * A selection that a change of its file took away while it was hidden: its [id], and what hid it ([by]). The
   * change may have moved it: it is known again by its editor, its thread, its file and its folder, until the
   * editor says that the selection itself is another ([clear]).
   */
  private class Away(val id: Long, val sel: LiveSelection, val folder: String, val by: Long)

  /**
   * [hidden] says, by thread, which live selection is not shown and what hid it: the number of the taking of a
   * message, or [BY_USER] for the cross and for a pin of the same lines. [away] says, by editor, the hidden selection
   * that a change of its file took away: the same characters selected in it stay hidden.
   */
  private data class Held(
    val live: Map<String, Live> = emptyMap(), val hidden: Map<String, Pair<Long, Long>> = emptyMap(), val pinned: Map<String, List<Pinned>> = emptyMap(),
    val away: Map<Any, Away> = emptyMap(),
    /** By editor: the thread whose selection a change of its file took away, until the editor is looked at again. */
    val waiting: Map<Any, String> = emptyMap(),
  )

  private val lock = Any()
  private var held = Held()
  private var made = 0L
  private val _changes = MutableStateFlow(0L)

  /** Counts up with every change: who draws from [shown] and [pinned] looks again. */
  val changes: StateFlow<Long> = _changes

  private fun same(a: String, b: String) = a.trimEnd('/') == b.trimEnd('/')

  /**
   * Makes [how] of what is held, in one step. What a live selection held is let go when that selection is no longer
   * held, once, and outside the lock: hiding a selection or showing it again keeps it, and what it holds. One that
   * a message reads at this moment is let go when the reading is over ([take]).
   */
  private fun changed(how: (Held) -> Held) {
    val gone: List<Live>
    val moved: Boolean
    synchronized(lock) {
      val before = held
      val after = how(before)
      // What is hidden is hidden of the selection that is there: of another one it says nothing.
      held = after.copy(hidden = after.hidden.filter { (thread, of) -> after.live[thread]?.id == of.first })
      gone = before.live.values.filter { old -> held.live.values.none { it === old } }.filter { old ->
        old.over = true
        (old.reading == 0 && !old.released).also { if (it) old.released = true }
      }
      moved = held != before
    }
    // Nothing changed: nobody looks again. A caret that moves in an editor without a selection says so often.
    if (moved) _changes.update { it + 1 }
    gone.forEach { try { it.release() } catch (_: Exception) {} }
  }

  /**
   * The editor [source] has the selection [sel] now, made in the [folder] its thread works in. [block] says which
   * characters it is: other characters of the same lines are another selection. [read] gives its text when a
   * message takes it, and [release] is called once when it is no longer held. The same selection said again
   * changes nothing, and what was made for saying it is let go at once.
   */
  fun set(source: Any, sel: LiveSelection, folder: String = "", block: Any? = null, release: () -> Unit = {}, read: () -> String?) =
    setRead(source, sel, folder, block, release) { SelectionNow(sel.startLine, sel.endLine, read()) }

  /**
   * As [set], with a reader that says the lines and the text together, as the editor holds them when a message
   * takes them: [readNow] gives null when the place is gone, and the path and the lines go as they were shown.
   * [still] is asked before that, off the UI thread: whether the file is in its folder still. With a no, or no
   * answer, nothing of the selection goes, and it is over. [goes] takes the place of [still] when it is given: it says
 * also when only the path and the lines go ([whatGoes]). [stamp] says which state of the document is there, at
   * any moment and on any thread: the text goes only when the document is the same before that question and at the
   * reading ([SelectionNow.stamp]).
   */
  fun setRead(source: Any, sel: LiveSelection, folder: String = "", block: Any? = null, release: () -> Unit = {}, stamp: () -> Long = { 0L }, still: () -> Boolean = { true }, goes: (() -> TextGoes)? = null, readNow: () -> SelectionNow?) {
    var kept = false
    changed { now ->
      val old = now.live[sel.threadId]
      if (old != null && old.source == source && old.sel == sel && old.block == block && same(old.folder, folder)) {
        kept = true
        return@changed now
      }
      // An editor has one selection: what it had for another thread is over.
      val others = now.live.filterValues { it.source != source }
      // Hidden before a change of the file, and no other selection was made since: it is that selection still, wherever the change moved it.
      val back = now.away[source]?.takeIf { it.sel.threadId == sel.threadId && it.sel.path == sel.path && same(it.folder, folder) }
      val live = Live(back?.id ?: ++made, source, sel, folder, block, readNow, release, goes ?: { if (still()) TextGoes.TEXT else TextGoes.NOTHING }, stamp)
      // Pinned already: not shown a second time.
      val pinned = now.pinned[sel.threadId].orEmpty().any { it.payload.key == sel.key && same(it.folder, folder) }
      val hidden = when {
        back != null -> now.hidden + (sel.threadId to (live.id to back.by))
        pinned -> now.hidden + (sel.threadId to (live.id to BY_USER))
        else -> now.hidden - sel.threadId
      }
      now.copy(live = others + (sel.threadId to live), hidden = hidden, away = now.away - source, waiting = now.waiting - source)
    }
    if (kept) try { release() } catch (_: Exception) {}
  }

  /**
   * The file of the editor [source] changed: its selection is none from this moment, until the editor is looked at
   * again. One that was hidden is remembered: looked at again it stays hidden, also where the change moved it.
   */
  fun edited(source: Any) = changed { now ->
    // Nothing held: a hidden one that an earlier change took away is remembered still.
    val (thread, live) = now.live.entries.firstOrNull { it.value.source == source }?.toPair() ?: return@changed now
    val by = now.hidden[thread]?.takeIf { it.first == live.id }?.second
    now.copy(live = now.live - thread, away = if (by == null) now.away - source else now.away + (source to Away(live.id, live.sel, live.folder, by)),
             waiting = now.waiting + (source to thread))
  }

  /**
   * The thread whose live selection the editor [source] holds now, shown or hidden; null when it holds none. An
   * editor whose selection a change of its file took away holds its thread until it is looked at again.
   */
  fun threadOf(source: Any): String? = synchronized(lock) { held.live.entries.firstOrNull { it.value.source == source }?.key ?: held.waiting[source] }

  /** The editors that hold a live selection now. */
  fun sources(): List<Any> = synchronized(lock) { held.live.values.map { it.source } }

  /**
   * What is selected in the editor [source] changed, and was not looked at yet: what was held of it is gone at once,
   * and the thread it was held for stays this editor's until the editor is looked at ([setRead], [clear]). An older
   * editor does not take the thread in that moment. A hidden selection that a change of its file took away is
   * remembered no longer: the selection itself is another.
   */
  fun reselected(source: Any) = changed { now ->
    val thread = now.live.entries.firstOrNull { it.value.source == source }?.key ?: now.waiting[source]
    now.copy(live = now.live.filterValues { it.source != source }, away = now.away - source, waiting = if (thread == null) now.waiting else now.waiting + (source to thread))
  }

  /** The editor [source] has no selection any more, or is closed. */
  fun clear(source: Any) = changed { now -> now.copy(live = now.live.filterValues { it.source != source }, away = now.away - source, waiting = now.waiting - source) }

  /** Every live selection ends: the setting was turned off. What is pinned stays. */
  fun clearLive() = changed { it.copy(live = emptyMap(), away = emptyMap(), waiting = emptyMap()) }

  private fun shownLive(now: Held, threadId: String, folder: String?): Live? =
    now.live[threadId]?.takeIf { now.hidden[threadId]?.first != it.id && (folder == null || same(it.folder, folder)) }

  /**
   * The selection that goes with the next message of [threadId], as its chip shows it; null for none. With
   * [folder], the folder the thread works in now, one that was made in another folder is none.
   */
  fun shown(threadId: String, folder: String? = null): LiveSelection? = synchronized(lock) { shownLive(held, threadId, folder)?.sel }

  /** The editor that holds the selection [shown] for [threadId]. */
  fun sourceOf(threadId: String): Any? = synchronized(lock) { shownLive(held, threadId, null)?.source }

  /** The selections the user pinned for [threadId], oldest first; with [folder], those pinned in that folder. */
  fun pinned(threadId: String, folder: String? = null): List<SelectionPayload> =
    synchronized(lock) { held.pinned[threadId].orEmpty() }.filter { folder == null || same(it.folder, folder) }.map { it.payload }

  /** The cross of the chip: the selection does not go with the next message, until it changes. */
  fun dismiss(threadId: String) = changed { now -> now.live[threadId]?.let { now.copy(hidden = now.hidden + (threadId to (it.id to BY_USER))) } ?: now }

  /**
   * Pins [payload] for [threadId], in the [folder] the thread works in; false when the same lines are pinned already.
   * [same] is asked when a message takes the pin, off the UI thread: whether the file is still the file the lines
   * were pinned from. With a no, or no answer, the pin does not go and is dropped ([TakenSelections.dropped]).
   */
  fun pin(threadId: String, payload: SelectionPayload, folder: String = "", same: (() -> Boolean)? = null): Boolean {
    var added = false
    changed { now ->
      val mine = now.pinned[threadId].orEmpty()
      if (mine.any { it.payload.key == payload.key && same(it.folder, folder) }) return@changed now
      added = true
      // The live one of the same lines, of the same folder, is not shown beside it. What is of another folder is left alone.
      val live = now.live[threadId]?.takeIf { it.sel.key == payload.key && same(it.folder, folder) }
      now.copy(pinned = now.pinned + (threadId to mine + Pinned(payload, folder, same)), hidden = if (live == null) now.hidden else now.hidden + (threadId to (live.id to BY_USER)))
    }
    return added
  }

  fun unpin(threadId: String, key: String) = changed { now -> now.copy(pinned = now.pinned + (threadId to now.pinned[threadId].orEmpty().filter { it.payload.key != key })) }

  /**
   * What goes with a message of [threadId] that leaves now: the pinned ones, then the live one with its text as
   * the editor holds it at this moment. They are gone from the box with it. Empty for a thread that has none: a
   * message of one thread never takes what was selected for another. With [folder], the folder the thread works in
   * now: what was pinned or selected in another folder does not go, and what was pinned there is dropped.
   */
  fun take(threadId: String, folder: String? = null): TakenSelections {
    var live: Live? = null
    var pinned = emptyList<Pinned>()
    var taking = 0L
    changed { now ->
      pinned = now.pinned[threadId].orEmpty().filter { folder == null || same(it.folder, folder) }
      // Held for the reading from here on: a selection that changes in this moment does not take the text away.
      live = shownLive(now, threadId, folder)?.also { it.reading++ }
      taking = ++made
      // Of another folder than the thread works in now: over, and not left to go later.
      val elsewhere = now.live[threadId]?.takeIf { folder != null && !same(it.folder, folder) }
      now.copy(pinned = now.pinned - threadId, live = if (elsewhere == null) now.live else now.live - threadId,
               hidden = live?.let { now.hidden + (threadId to (it.id to taking)) } ?: now.hidden)
    }
    // Asked outside the lock: a pin whose file is another one by now does not go, and is pinned no more.
    val (kept, other) = pinned.partition { pin -> pin.same == null || try { pin.same.invoke() } catch (_: Exception) { false } }
    fun taken(payload: SelectionPayload?, hid: Pair<Long, Long>?) =
      TakenSelections(kept.map { it.payload } + listOfNotNull(payload), kept.size, hid, kept.map { it.folder }, kept.map { it.same }, other.map { it.payload.path })
    val taken = live ?: return taken(null, null)
    // Read outside the lock: the reader asks the editor. One that fails gives the path and the lines.
    val payload = try {
      checkedPayload(taken)
    }
    finally {
      // Over meanwhile: what it holds is let go now, by this reader, once.
      val last = synchronized(lock) {
        taken.reading--
        (taken.over && taken.reading == 0 && !taken.released).also { if (it) taken.released = true }
      }
      if (last) try { taken.release() } catch (_: Exception) {}
    }
    if (payload == null) {
      // Its file is not in the folder any more: nothing of it goes, and it is over. A message that does not go gives none of it back.
      changed { now -> if (now.live[threadId] === taken) now.copy(live = now.live - threadId) else now }
      return taken(null, null)
    }
    return taken(payload, taken.id to taking)
  }

  /** How much of [live] goes, as the disk says now; a question that fails says nothing goes. Asks the disk: never under the lock. */
  private fun goesNow(live: Live): TextGoes = try { live.goes() } catch (_: Exception) { TextGoes.NOTHING }

  /**
   * [live] as it goes with a message: its lines and its text as the reader says them now, together. A reader that
   * fails, or says lines that are none, gives the path and the lines as they were shown, without text.
   */
  private fun payloadOf(live: Live, now: SelectionNow?): SelectionPayload {
    if (now == null || now.startLine < 1 || now.endLine < now.startLine) return selectionPayload(live.sel, null)
    return selectionPayload(live.sel.copy(startLine = now.startLine, endLine = now.endLine), now.text, now.whole)
      .copy(revision = now.revision, unsaved = now.unsaved)
  }

  /**
   * [live] as it goes with a message; null when its file is not in its folder any more: then nothing of it goes.
   * The look at the disk and the reading are one step: the text goes only when the document is the same before the
   * look and at the reading. A document that changed in between can hold another file's text by then, so the disk
   * is asked again, [CHECKS] times at most; after that the path and the lines go as they were shown, without text.
   * Asks the disk and the editor: never under the lock.
   */
  private fun checkedPayload(live: Live): SelectionPayload? {
    repeat(CHECKS) {
      val before = try { live.stamp() } catch (_: Exception) { return if (goesNow(live) != TextGoes.NOTHING) selectionPayload(live.sel, null) else null }
      when (goesNow(live)) {
        TextGoes.NOTHING -> return null
        // The text is of another file than the one that is there, or of none that is known: the path and the lines only.
        TextGoes.LINES -> return selectionPayload(live.sel, null)
        TextGoes.TEXT -> {}
      }
      val now = try { live.read() } catch (_: Exception) { null }
      if (now == null || now.stamp == before) return payloadOf(live, now)
    }
    return selectionPayload(live.sel, null)
  }

  /**
   * A message that took [taken] did not go: what was pinned is pinned again, and the live one is shown again when
   * it is still the selection that was taken, and nothing hid it since for another reason.
   */
  fun giveBack(threadId: String, taken: TakenSelections) {
    taken.payloads.take(taken.pinned).forEachIndexed { index, payload -> pin(threadId, payload, taken.folders.getOrElse(index) { "" }, taken.guards.getOrNull(index)) }
    val hid = taken.hid ?: return
    // Hidden by this taking, and by nothing later: a cross pressed since, or a later message, keeps it hidden.
    changed { now ->
      val shownAgain = if (now.live[threadId]?.id == hid.first && now.hidden[threadId] == hid) now.copy(hidden = now.hidden - threadId) else now
      // Taken away by a change of its file meanwhile: it comes back shown.
      shownAgain.copy(away = shownAgain.away.filterValues { it.id != hid.first || it.by != hid.second })
    }
  }

  /** For the dev commands: what a message of [threadId] would take of the live selection now, and nothing is taken. */
  fun preview(threadId: String): SelectionPayload? {
    val live = synchronized(lock) { shownLive(held, threadId, null) } ?: return null
    return checkedPayload(live)
  }

  /**
   * The selection that will go with a message and is held by an editor that [where] says yes to; null for none.
   * [folderOf] says the folder a thread works in now, null for a thread that is gone: a selection that was made in
   * another folder is none.
   */
  fun shownWhere(folderOf: (String) -> String?, where: (Any) -> Boolean): LiveSelection? =
    synchronized(lock) { held.live.entries.filter { (thread, live) -> held.hidden[thread]?.first != live.id }.map { it.value } }
      .firstOrNull { live -> where(live.source) && folderOf(live.sel.threadId)?.let { same(it, live.folder) } == true }?.sel

  /** The threads something is kept for. */
  fun threads(): Set<String> = synchronized(lock) { held.live.keys + held.pinned.filterValues { it.isNotEmpty() }.keys }

  /** Nothing of [threadId] is kept: the thread is gone. */
  fun forget(threadId: String) = changed { now -> now.copy(live = now.live - threadId, pinned = now.pinned - threadId, away = now.away.filterValues { it.sel.threadId != threadId }, waiting = now.waiting.filterValues { it != threadId }) }

  companion object {
    /** The selections of this run of j3. */
    val shared = LiveSelections()

    /** What hid a selection when no message took it. */
    private const val BY_USER = 0L

    /** How often the disk is asked for one message, when the document changes between the look and the reading. */
    private const val CHECKS = 2
  }
}

/**
 * Keeps [LoadedFrom.shared]: the file a document is loaded or reloaded from is asked for off the UI thread, and a
 * save of j3 records the file that the save wrote.
 */
internal class LoadedFromListener : com.intellij.openapi.fileEditor.FileDocumentManagerListener, com.intellij.openapi.vfs.newvfs.BulkFileListener {
  private fun record(file: VirtualFile, document: com.intellij.openapi.editor.Document) {
    if (!file.isInLocalFileSystem) return
    val ticket = LoadedFrom.shared.loading(document)
    val path = file.path
    // The text as it was loaded. The record is made only of a file that holds this very text: one that was put at
    // the path between the load and this look holds another, and gives no record.
    val text = document.immutableCharSequence
    com.intellij.util.concurrency.AppExecutorUtil.getAppExecutorService().execute { LoadedFrom.shared.loaded(document, ticket, holding(file, path, text)) }
  }

  private fun holding(file: VirtualFile, path: String, text: CharSequence): FileIdentity? =
    identityHolding(path, text) { bytes -> editorText(bytes, file.bom, file.charset) }

  override fun fileContentLoaded(file: VirtualFile, document: com.intellij.openapi.editor.Document) = record(file, document)

  override fun fileContentReloaded(file: VirtualFile, document: com.intellij.openapi.editor.Document) = record(file, document)

  override fun after(events: List<com.intellij.openapi.vfs.newvfs.events.VFileEvent>) {
    for (event in events) {
      if (event !is com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent || !event.isFromSave) continue
      val file = event.file.takeIf { it.isInLocalFileSystem } ?: continue
      val document = FileDocumentManager.getInstance().getCachedDocument(file) ?: continue
      val path = file.path
      val ticket = LoadedFrom.shared.ticketOf(document)
      val text = document.immutableCharSequence
      com.intellij.util.concurrency.AppExecutorUtil.getAppExecutorService().execute { LoadedFrom.shared.saved(document, ticket, ours = true, now = holding(file, path, text)) }
    }
  }
}

/** The side of a diff tab that shows the file as it is now carries this on its document. */
internal val J3_DIFF_NOW: Key<Boolean> = Key.create("j3.diff.now")

/**
 * A selection as it was found in an editor: the run of text it is, the [folder] its thread works in, and the path of
 * its [file] as the tab says it. Whether that file really is in the folder is not known from this.
 */
internal data class FoundSelection(val sel: LiveSelection, val block: Block, val folder: String, val file: String)

/** Read only metadata for the selected file. A preview on the UI thread needs no disk revision. */
internal fun selectionRevision(found: FoundSelection): String? {
  if (javax.swing.SwingUtilities.isEventDispatchThread()) return null
  val fs = j3.checkpoints.jdkFileSystem()
  return try {
    j3.talk.artifactStamp(fs.getPath(found.folder).normalize(), fs.getPath(found.file))?.revision
  }
  catch (_: java.nio.file.InvalidPathException) {
    null
  }
}

/** A diff can use a synthetic document without a file. */
private fun selectedDocumentUnsaved(document: com.intellij.openapi.editor.Document): Boolean? {
  val manager = FileDocumentManager.getInstance()
  if (manager.getFile(document)?.isInLocalFileSystem != true) return null
  return manager.isDocumentUnsaved(document)
}

/**
 * What is selected in [editor], as a selection of a thread; null for none that goes with a message. Only paths are
 * compared here: [LiveSelectionWatcher] admits it once the file is known to be in the folder. On the UI thread.
 */
internal fun selectionIn(editor: Editor, enabled: Boolean): FoundSelection? {
  if (editor.isDisposed) return null
  val document = editor.document
  val diffThread = document.getUserData(J3_DIFF_THREAD)
  val diffPath = document.getUserData(J3_DIFF_PATH)
  val owner: Owner?
  val path: String
  if (diffThread != null && diffPath != null) {
    // Of a diff, the side that shows the file as it is now. The thread is the one the diff is of; what is kept in memory says its folder.
    if (document.getUserData(J3_DIFF_NOW) != true) return null
    owner = ThreadSessions.getInstance().store.get(diffThread)?.let { Owner(it.id, it.projectPath, it.workDir) }
    path = diffPath
  }
  else {
    val file = FileDocumentManager.getInstance().getFile(document)?.takeIf { it.isInLocalFileSystem && !it.isDirectory } ?: return null
    owner = ownerNow(file)
    path = file.path
  }
  // Several carets, or a column: the first block only.
  val block = firstBlock(editor.caretModel.allCarets.map { Block(it.selectionStart, it.selectionEnd) }) ?: return null
  if (block.end > document.textLength) return null
  val endLine = document.getLineNumber(block.end)
  val (first, last) = blockLines(document.getLineNumber(block.start), endLine, block.end == document.getLineStartOffset(endLine))
  val sel = liveSelection(owner, path, owner?.folder.orEmpty(), first, last, hasSelection = true, enabled = enabled) ?: return null
  // How much of it goes is said on the chip: counted from the start of the text, of which no more is looked at than can go.
  val goes = cutSelection(headOf(document, block.start, block.end), block.end - block.start, last - first + 1).lines
  return FoundSelection(sel.copy(sentLines = goes), block, owner?.folder.orEmpty(), path)
}

/** The start of the text from [start] to [end] of [document]: no more characters than can go with a message. Under a read lock. */
internal fun headOf(document: com.intellij.openapi.editor.Document, start: Int, end: Int): String = headOf(document.charsSequence, start, end)

/** The start of [chars] from [start] to [end]: no more characters than can go with a message. */
internal fun headOf(chars: CharSequence, start: Int, end: Int): String = chars.subSequence(start, minOf(end, start + SELECTION_MAX_CHARS)).toString()

/** The start of the text of [block] in [editor] as the editor holds it now ([headOf]); null for a block that is not there. On the UI thread. */
internal fun blockText(editor: Editor, block: Block): String? =
  if (block.end > editor.document.textLength) null else headOf(editor.document, block.start, block.end)

/**
 * Follows what is selected in the editors of the j3 window: a selection in a file of a thread's folder, or in the
 * side of a diff tab that shows the file as it is now, is that thread's live selection ([LiveSelections.shared]).
 * The listener only notes which editor changed; what is selected is looked at 150 ms after the last change, on the
 * UI thread, and nothing of it reads a file or runs git.
 */
@Service(Service.Level.PROJECT)
internal class LiveSelectionWatcher(private val project: Project, private val scope: CoroutineScope) {
  private val started = java.util.concurrent.atomic.AtomicBoolean(false)
  private val changed = LatestLast<Editor>()
  private val ticks = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
  /** Where the files of the editors really are: asked off the UI thread, said on it. */
  private val gate = InsideGate(
    ::reallyInside,
    io = { work -> scope.launch(Dispatchers.IO) { work() } },
    ui = { work -> scope.launch(Dispatchers.EDT + ModalityState.any().asContextElement()) { work() } },
  )
  /** The editors in the order their selection changed last: an older one is not put over a newer one of the same thread, whenever it is looked at. */
  private val order = ChangeOrder<Editor>()

  @OptIn(kotlinx.coroutines.FlowPreview::class)
  fun start() {
    if (!J3Workspace.isWorkspace(project) || !started.compareAndSet(false, true)) return
    val held = LiveSelections.shared
    val parent = com.intellij.openapi.util.Disposer.newDisposable("j3 live selection")
    scope.coroutineContext[kotlinx.coroutines.Job]?.invokeOnCompletion { com.intellij.openapi.util.Disposer.dispose(parent) }
    val factory = EditorFactory.getInstance()
    factory.eventMulticaster.addSelectionListener(object : SelectionListener {
      override fun selectionChanged(e: SelectionEvent) {
        if (e.editor.project !== project) return
        // What was held is no longer what is selected: gone at once. The wait is only for the new one, and the
        // thread stays this editor's meanwhile: an older editor does not take it before this one is looked at.
        held.reselected(e.editor)
        order.touch(e.editor)
        changed.add(e.editor)
        ticks.tryEmit(Unit)
      }
    }, parent)
    factory.eventMulticaster.addDocumentListener(object : com.intellij.openapi.editor.event.DocumentListener {
      override fun documentChanged(event: com.intellij.openapi.editor.event.DocumentEvent) {
        // The text under a held selection is another: gone at once, and looked at again.
        for (source in held.sources()) {
          val editor = source as? Editor ?: continue
          if (editor.document !== event.document || editor.project !== project) continue
          held.edited(editor)
          changed.add(editor)
          ticks.tryEmit(Unit)
        }
      }
    }, parent)
    factory.addEditorFactoryListener(object : EditorFactoryListener {
      override fun editorReleased(event: EditorFactoryEvent) {
        // The tab closed: its selection is none.
        changed.remove(event.editor)
        held.clear(event.editor)
        order.remove(event.editor)
        gate.forget(event.editor)
      }
    }, parent)
    scope.launch(Dispatchers.EDT + ModalityState.any().asContextElement()) {
      ticks.debounce(SELECTION_DEBOUNCE_MS).collect {
        // In the order of their last change: the newest selection of a thread is the one that stays.
        for (editor in changed.drain()) look(editor)
      }
    }
    // Turned off: nothing follows by itself any more. What is pinned stays.
    scope.launch { J3SettingsService.getInstance().values.map { it.selectionWithMessage }.distinctUntilChanged().collect { if (!it) held.clearLive() } }
    // A thread that is gone keeps nothing.
    scope.launch {
      val store = ThreadSessions.getInstance().store
      store.revision.collect { held.threads().filter { store.get(it) == null }.forEach(held::forget) }
    }
  }

  /**
   * Looks at [editor] now. A selection is held only when its file is known to be in its thread's folder as the disk
   * has it: until that was asked, off the UI thread, none is held, and the editor is looked at again then. On the UI thread.
   */
  fun look(editor: Editor) {
    val held = LiveSelections.shared
    val found = try { selectionIn(editor, J3SettingsService.getInstance().values.value.selectionWithMessage) } catch (_: IndexOutOfBoundsException) { null }
    if (found == null) return held.clear(editor)
    // Asked again at every look: a link on the way can lead elsewhere by now. An answer that is another one looks again.
    val inside = gate.admit(editor, found.file, found.folder) { if (!editor.isDisposed) look(editor) }
    // Not known yet: nothing is held, and the thread this editor held stays its own until the answer looks again.
    if (inside == null) return held.reselected(editor)
    if (admitted(found.sel, inside) == null) return held.clear(editor)
    // An editor whose selection changed later holds the selection of this thread, shown, sent or closed: it stays the
    // thread's. This one is looked at again when its own selection changes.
    if (order.since(editor).drop(1).any { held.threadOf(it) == found.sel.threadId }) return held.clear(editor)
    val block = found.block
    val document = editor.document
    // The lines and the text follow what the editor holds; a place that is gone gives the path and the lines as shown.
    val marker = document.createRangeMarker(block.start, block.end)
    held.setRead(editor, found.sel, folder = found.folder, block = block, release = { marker.dispose() }, stamp = { document.modificationStamp },
                 goes = { whatGoes(fileIdentity(found.file, found.folder), LoadedFrom.shared.of(document)) }) {
      val revision = selectionRevision(found)
      com.intellij.openapi.application.ReadAction.compute<SelectionNow?, RuntimeException> {
        val start = marker.startOffset
        val end = marker.endOffset
        if (!marker.isValid || end <= start || end > document.textLength) null
        else {
          val endLine = document.getLineNumber(end)
          val (first, last) = blockLines(document.getLineNumber(start), endLine, end == document.getLineStartOffset(endLine))
          SelectionNow(first, last, headOf(document, start, end), whole = end - start, stamp = document.modificationStamp,
                       revision = revision, unsaved = selectedDocumentUnsaved(document))
        }
      }
    }
  }

  /** A click of the name of a selection under a sent message of [threadId]: see [j3.ui.files.openLines]. */
  fun openLines(threadId: String, path: String, startLine: Int) {
    scope.launch(Dispatchers.EDT + ModalityState.any().asContextElement()) { openLines(project, threadId, path, startLine) }
  }

  /** Whether the file of [found] in [editor] is in its folder, as far as it was asked; null when it was not. The disk is not asked. */
  fun inside(editor: Editor, found: FoundSelection): Boolean? = gate.known(editor, found.file, found.folder)

  /**
   * Asks the disk now what it knows the file of [found] by ([fileIdentity]), and runs [then] with it on the UI
   * thread when the file is in its folder. An older answer does not count.
   */
  fun whenInside(editor: Editor, found: FoundSelection, then: (FileIdentity, String?) -> Unit) {
    scope.launch(Dispatchers.IO) {
      val identity = fileIdentity(found.file, found.folder)
      gate.learn(editor, found.file, found.folder, identity != null)
      if (identity == null) return@launch
      val revision = selectionRevision(found)
      kotlinx.coroutines.withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) { then(identity, revision) }
    }
  }

  companion object {
    fun of(project: Project): LiveSelectionWatcher = project.service()
  }
}

const val SELECTION_DEBOUNCE_MS = 150L

/** What the bottom bar says of the selection of a tab: the [lines], [where] they go (`→ Fix paste`), the words under the pointer, and the thread. */
internal class TabSelection(val lines: String, val where: String, val tip: String, val threadId: String)

/** The live selection that the tab of [file] shows, with the title of its thread: what the bottom bar says. Null for none. On the UI thread. */
internal fun selectionOfTab(file: VirtualFile?): TabSelection? {
  if (file == null) return null
  val diffOf = (file as? j3.ui.diff.DiffTabFile)?.threadId
  val store = ThreadSessions.getInstance().store
  val sel = LiveSelections.shared.shownWhere({ id -> store.get(id)?.workDir }) { source ->
    val document = (source as? Editor)?.takeIf { !it.isDisposed }?.document ?: return@shownWhere false
    if (diffOf != null) document.getUserData(J3_DIFF_THREAD) == diffOf && document.getUserData(J3_DIFF_NOW) == true
    else FileDocumentManager.getInstance().getFile(document) == file
  } ?: return null
  val title = store.get(sel.threadId)?.title ?: return null
  val (lines, where) = goesToParts(sel, title)
  return TabSelection(lines, where, goesToTip(title), sel.threadId)
}

/**
 * A click of the name of a selection under a sent message: the file opens at those lines. [path] is from the top of
 * the folder the thread works in now; a file that is gone, or that is not in that folder, is not opened.
 */
internal suspend fun openLines(project: Project, threadId: String, path: String, startLine: Int) {
  val thread = ThreadSessions.getInstance().store.get(threadId) ?: return
  val folder = thread.workDir
  // The disk is read on the way: the thread may be gone, or work in another folder, when the file could be opened.
  fun still() = ThreadSessions.getInstance().store.get(threadId)?.workDir == folder
  if (!j3.ui.right.openInEditor(project, folder, path, owner = Owner(thread.id, thread.projectPath, folder)) { still() }) return
  kotlinx.coroutines.withContext(Dispatchers.EDT) {
    if (project.isDisposed || !still()) return@withContext
    val editor = FileEditorManager.getInstance(project).selectedTextEditor ?: return@withContext
    val shown = FileDocumentManager.getInstance().getFile(editor.document)?.path ?: return@withContext
    if (relativeInFolder(shown, folder) != relativeInFolder(path, folder) || startLine < 1 || startLine > editor.document.lineCount) return@withContext
    editor.caretModel.moveToLogicalPosition(com.intellij.openapi.editor.LogicalPosition(startLine - 1, 0))
    editor.scrollingModel.scrollToCaret(com.intellij.openapi.editor.ScrollType.CENTER)
  }
}

/** A click of the chip: the tab the selection of [threadId] is in comes to the front, at its lines. On the UI thread. */
internal fun showSelection(project: Project, threadId: String) {
  val held = LiveSelections.shared
  val sel = held.shown(threadId) ?: return
  val editor = (held.sourceOf(threadId) as? Editor)?.takeIf { !it.isDisposed } ?: return
  val manager = FileEditorManager.getInstance(project)
  val file = FileDocumentManager.getInstance().getFile(editor.document)?.takeIf { it.isInLocalFileSystem }
  if (file != null) com.intellij.openapi.fileEditor.OpenFileDescriptor(project, file, sel.startLine - 1, 0).navigate(true)
  else manager.openFiles.firstOrNull { it is j3.ui.diff.DiffTabFile && it.threadId == threadId }?.let { manager.openFile(it, true) }
}

/**
 * "Add Selection to Message": what is selected in the file or diff tab is pinned for the next message of its
 * thread, where it stays after the selection is cleared, and the thread's conversation comes to the front with the
 * caret in its box. Nothing is sent. Works with the setting off too.
 */
private const val PIN_CHECKS = 2

internal class AddSelectionToMessageAction : DumbAwareAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  private fun found(e: AnActionEvent): FoundSelection? {
    val project = e.project ?: return null
    if (!J3Workspace.isWorkspace(project)) return null
    val editor = e.getData(CommonDataKeys.EDITOR) ?: return null
    return try { selectionIn(editor, enabled = true) } catch (_: IndexOutOfBoundsException) { null }
  }

  override fun update(e: AnActionEvent) {
    val editor = e.getData(CommonDataKeys.EDITOR)
    // The pages of a PDF: the selected passage goes as a quoted block, headed by the file and the page.
    if (editor == null) e.getData(PDF_PASSAGE)?.let { passage ->
      e.presentation.isVisible = true
      e.presentation.isEnabled = pdfQuote(e, passage) != null
      e.presentation.description = "Quote the selected passage in the next message of this file's thread"
      return
    }
    e.presentation.isVisible = e.project?.let { J3Workspace.isWorkspace(it) } == true && editor != null
    // A file that is known to be elsewhere, through a link, is not pinned. The disk is asked when the key is pressed, whatever is known.
    val found = found(e)
    e.presentation.isEnabled = found != null && editor != null && e.project?.let { LiveSelectionWatcher.of(it).inside(editor, found) } != false
    e.presentation.description = "Pin the selected lines to the next message of this file's thread"
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val editor = e.getData(CommonDataKeys.EDITOR)
    if (editor == null) {
      e.getData(PDF_PASSAGE)?.let { passage -> pdfQuote(e, passage)?.let { quotePassage(project, it) } }
      return
    }
    val found = found(e) ?: return
    pinChecked(project, editor, found, PIN_CHECKS)
  }

  /** The block of the [passage] of the PDF of the tab, for the box of the file's thread; null for a file of no thread. */
  private fun pdfQuote(e: AnActionEvent, passage: PdfPassage): j3.sessions.ThreadQuote? {
    if (e.project?.let { J3Workspace.isWorkspace(it) } != true) return null
    val file = j3.ui.files.tabFile(e) ?: return null
    val owner = ownerNow(file)
    // A thread that is settled, or gone, takes nothing: its box sends nothing.
    val thread = owner?.threadId?.let { ThreadSessions.getInstance().store.get(it) }
    return pdfPassageQuote(java.util.UUID.randomUUID().toString(), owner, file.name, passage, settled = thread == null || thread.state == j3.threads.ThreadState.SETTLED)
  }

  /** Puts [quote] into the box of its thread and brings that thread's conversation to the front. Nothing is sent. */
  private fun quotePassage(project: Project, quote: j3.sessions.ThreadQuote) {
    if (!j3.sessions.ThreadQuotes.shared.add(quote.fromThread, quote)) {
      com.intellij.openapi.ui.popup.JBPopupFactory.getInstance().createMessage(j3.ui.chat.QUOTE_NOT_TAKEN).showInFocusCenter()
      return
    }
    lastPdfQuote = quote
    project.service<j3.ui.ThreadsController>().actions.open(quote.fromThread)
  }

  /**
   * Pins what [found] says is selected in [editor]. The disk is asked first what it knows the file by, and the text
   * is taken after its answer, only when the document and the selection are what they were before the question: the
   * look and the text are of one state. A document that changed meanwhile is asked about again, [tries] times in
   * all; after that the lines are pinned without text. The pin keeps what the disk knew the file by, and goes with
   * a message only while the file is that file. On the UI thread.
   */
  private fun pinChecked(project: Project, editor: Editor, found: FoundSelection, tries: Int) {
    val (sel, block, folder) = found
    val before = editor.document.modificationStamp
    LiveSelectionWatcher.of(project).whenInside(editor, found) { identity, revision ->
      // The disk was asked meanwhile: the thread may be gone, or work in another folder by now.
      if (project.isDisposed || editor.isDisposed || ThreadSessions.getInstance().store.get(sel.threadId)?.workDir?.trimEnd('/') != folder.trimEnd('/')) return@whenInside
      val same = editor.document.modificationStamp == before
      if (!same && tries > 1) {
        // Another text than the one that was asked about: what is selected now is asked about anew.
        val again = try { selectionIn(editor, enabled = true) } catch (_: IndexOutOfBoundsException) { null }
        if (again != null && again.sel.threadId == sel.threadId && again.file == found.file && again.folder == folder) pinChecked(project, editor, again, tries - 1)
        return@whenInside
      }
      // What the user sees now is what is pinned: of a long selection the start, as on the chip.
      // Only the text of the file that is there: a buffer that was loaded from another file gives the lines without text.
      val text = if (same && textAllowed(LoadedFrom.shared.of(editor.document), identity)) blockText(editor, block) else null
      val file = found.file
      val payload = selectionPayload(sel, text, whole = block.end - block.start)
        .copy(revision = revision, unsaved = if (text != null) selectedDocumentUnsaved(editor.document) else null)
      LiveSelections.shared.pin(sel.threadId, payload, folder) { fileIdentity(file, folder) == identity }
      // The caret goes into the box, also of a tab that is only on its way to the front.
      ComposerRequests.focusWhenShown(sel.threadId)
      project.service<j3.ui.ThreadsController>().actions.open(sel.threadId)
    }
  }
}

/** The last passage of a PDF that was quoted into a box; for the dev command. */
@Volatile internal var lastPdfQuote: j3.sessions.ThreadQuote? = null
