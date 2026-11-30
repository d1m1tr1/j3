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
 * of that folder, and the first and the last line, counted from 1.
 */
data class LiveSelection(val threadId: String, val path: String, val startLine: Int, val endLine: Int) {
  /** What says that this is the same selection: the file and the lines. */
  val key: String get() = selectionKey(path, startLine, endLine)
}

/** The most lines and characters of a selection whose text goes with the message; over either only the path and the lines go. */
const val SELECTION_MAX_LINES = 200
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

private fun linesText(startLine: Int, endLine: Int): String = if (startLine == endLine) "$startLine" else "$startLine–$endLine"

/** The chip of a selection: `Composer.kt 12–20`, and `Composer.kt 12` for one line. */
fun selectionChip(sel: LiveSelection): String = selectionChip(sel.path, sel.startLine, sel.endLine)

fun selectionChip(path: String, startLine: Int, endLine: Int): String = "${path.substringAfterLast('/')} ${linesText(startLine, endLine)}"

/** What the chip says under the pointer. */
const val SELECTION_TIP = "Selected in the editor; goes with the next message"

/** What the chip of a pinned selection says under the pointer. */
const val PINNED_TIP = "Pinned with Add Selection to Message; goes with the next message"

/** What the bottom bar says on the tab of the file: `12–20 → Fix paste`, the lines and the thread they go to, its title in two words. */
fun selectionGoesTo(sel: LiveSelection, title: String): String {
  val words = title.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.take(2).joinToString(" ").ifEmpty { "New thread" }
  return "${linesText(sel.startLine, sel.endLine)} → $words"
}

/**
 * [sel] as it goes with a message. The [text] is what the editor holds of the lines, null when it could not be
 * read; it goes when the selection has at most [maxLines] lines and [maxChars] characters.
 */
fun selectionPayload(sel: LiveSelection, text: String?, maxLines: Int = SELECTION_MAX_LINES, maxChars: Int = SELECTION_MAX_CHARS): SelectionPayload {
  val lines = sel.endLine - sel.startLine + 1
  val goes = text != null && text.isNotEmpty() && lines <= maxLines && text.length <= maxChars && text.lineSequence().take(maxLines + 1).count() <= maxLines
  return SelectionPayload(sel.path, sel.startLine, sel.endLine, text.takeIf { goes })
}

/** [sel] after a message took the selection of the key [sentKey] with it: gone, until the selection is another. */
fun afterSend(sel: LiveSelection?, sentKey: String?): LiveSelection? = sel?.takeIf { it.key != sentKey }

/**
 * Whether the file at [path] really is inside [folder]: both as the disk has them, with every link resolved. A
 * [path] that does not start at the root is taken from the top of the folder. A file or a folder that cannot be
 * asked is not inside. Asks the disk: not for the UI thread.
 */
fun reallyInside(path: String, folder: String): Boolean = try {
  if (path.isEmpty() || folder.isEmpty()) false
  else {
    val top = java.nio.file.Path.of(folder).toRealPath()
    val file = (if (path.startsWith("/")) java.nio.file.Path.of(path) else java.nio.file.Path.of(folder).resolve(path)).toRealPath()
    file != top && file.startsWith(top)
  }
}
catch (_: Exception) {
  false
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

/** [sel] when its file is known to be [inside] its thread's folder; none while that is not known, and for a file that is elsewhere. */
fun admitted(sel: LiveSelection?, inside: Boolean?): LiveSelection? = sel?.takeIf { inside == true }

/** A selection as its editor holds it at one moment: the lines, counted from 1, and their [text], null when that is too long to go. */
class SelectionNow(val startLine: Int, val endLine: Int, val text: String?)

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
class TakenSelections internal constructor(val payloads: List<SelectionPayload>, val pinned: Int, internal val hid: Pair<Long, Long>?, internal val folders: List<String>)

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
  private class Live(val id: Long, val source: Any, val sel: LiveSelection, val folder: String, val block: Any?, val read: () -> SelectionNow?, val release: () -> Unit) {
    /** How many messages read its text at this moment, whether it is no longer held, and whether what it holds was let go. Under [lock]. */
    var reading = 0
    var over = false
    var released = false
  }
  private class Pinned(val payload: SelectionPayload, val folder: String)

  /** A selection that a change of its file took away while it was hidden: its [id], and what hid it ([by]). */
  private class Away(val id: Long, val sel: LiveSelection, val folder: String, val block: Any?, val by: Long)

  /**
   * [hidden] says, by thread, which live selection is not shown and what hid it: the number of the taking of a
   * message, or [BY_USER] for the cross and for a pin of the same lines. [away] says, by editor, the hidden selection
   * that a change of its file took away: the same characters selected in it stay hidden.
   */
  private data class Held(
    val live: Map<String, Live> = emptyMap(), val hidden: Map<String, Pair<Long, Long>> = emptyMap(), val pinned: Map<String, List<Pinned>> = emptyMap(),
    val away: Map<Any, Away> = emptyMap(),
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
   */
  fun setRead(source: Any, sel: LiveSelection, folder: String = "", block: Any? = null, release: () -> Unit = {}, readNow: () -> SelectionNow?) {
    var kept = false
    changed { now ->
      val old = now.live[sel.threadId]
      if (old != null && old.source == source && old.sel == sel && old.block == block && same(old.folder, folder)) {
        kept = true
        return@changed now
      }
      // An editor has one selection: what it had for another thread is over.
      val others = now.live.filterValues { it.source != source }
      // The same characters as before a change of the file, and they were hidden: it is that selection still.
      val back = now.away[source]?.takeIf { it.sel == sel && it.block == block && same(it.folder, folder) }
      val live = Live(back?.id ?: ++made, source, sel, folder, block, readNow, release)
      // Pinned already: not shown a second time.
      val pinned = now.pinned[sel.threadId].orEmpty().any { it.payload.key == sel.key && same(it.folder, folder) }
      val hidden = when {
        back != null -> now.hidden + (sel.threadId to (live.id to back.by))
        pinned -> now.hidden + (sel.threadId to (live.id to BY_USER))
        else -> now.hidden - sel.threadId
      }
      now.copy(live = others + (sel.threadId to live), hidden = hidden, away = now.away - source)
    }
    if (kept) try { release() } catch (_: Exception) {}
  }

  /**
   * The file of the editor [source] changed: its selection is none from this moment, until the editor is looked at
   * again. One that was hidden is remembered: the same characters, looked at again, stay hidden.
   */
  fun edited(source: Any) = changed { now ->
    val (thread, live) = now.live.entries.firstOrNull { it.value.source == source }?.toPair() ?: return@changed now
    val by = now.hidden[thread]?.takeIf { it.first == live.id }?.second
    now.copy(live = now.live - thread, away = if (by == null) now.away - source else now.away + (source to Away(live.id, live.sel, live.folder, live.block, by)))
  }

  /** The editors that hold a live selection now. */
  fun sources(): List<Any> = synchronized(lock) { held.live.values.map { it.source } }

  /** The editor [source] has no selection any more, or is closed. */
  fun clear(source: Any) = changed { now -> now.copy(live = now.live.filterValues { it.source != source }, away = now.away - source) }

  /** Every live selection ends: the setting was turned off. What is pinned stays. */
  fun clearLive() = changed { it.copy(live = emptyMap(), away = emptyMap()) }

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

  /** Pins [payload] for [threadId], in the [folder] the thread works in; false when the same lines are pinned already. */
  fun pin(threadId: String, payload: SelectionPayload, folder: String = ""): Boolean {
    var added = false
    changed { now ->
      val mine = now.pinned[threadId].orEmpty()
      if (mine.any { it.payload.key == payload.key && same(it.folder, folder) }) return@changed now
      added = true
      // The live one of the same lines, of the same folder, is not shown beside it. What is of another folder is left alone.
      val live = now.live[threadId]?.takeIf { it.sel.key == payload.key && same(it.folder, folder) }
      now.copy(pinned = now.pinned + (threadId to mine + Pinned(payload, folder)), hidden = if (live == null) now.hidden else now.hidden + (threadId to (live.id to BY_USER)))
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
    val taken = live ?: return TakenSelections(pinned.map { it.payload }, pinned.size, null, pinned.map { it.folder })
    // Read outside the lock: the reader asks the editor. One that fails gives the path and the lines.
    val payload = try {
      payloadOf(taken)
    }
    finally {
      // Over meanwhile: what it holds is let go now, by this reader, once.
      val last = synchronized(lock) {
        taken.reading--
        (taken.over && taken.reading == 0 && !taken.released).also { if (it) taken.released = true }
      }
      if (last) try { taken.release() } catch (_: Exception) {}
    }
    return TakenSelections(pinned.map { it.payload } + payload, pinned.size, taken.id to taking, pinned.map { it.folder })
  }

  /**
   * [live] as it goes with a message: its lines and its text as the reader says them now, together. A reader that
   * fails, or says lines that are none, gives the path and the lines as they were shown, without text.
   */
  private fun payloadOf(live: Live): SelectionPayload {
    if (live.sel.endLine - live.sel.startLine + 1 > SELECTION_MAX_LINES) return selectionPayload(live.sel, null)
    val now = try { live.read() } catch (_: Exception) { null }
    if (now == null || now.startLine < 1 || now.endLine < now.startLine) return selectionPayload(live.sel, null)
    return selectionPayload(live.sel.copy(startLine = now.startLine, endLine = now.endLine), now.text)
  }

  /**
   * A message that took [taken] did not go: what was pinned is pinned again, and the live one is shown again when
   * it is still the selection that was taken, and nothing hid it since for another reason.
   */
  fun giveBack(threadId: String, taken: TakenSelections) {
    taken.payloads.take(taken.pinned).forEachIndexed { index, payload -> pin(threadId, payload, taken.folders.getOrElse(index) { "" }) }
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
    return payloadOf(live)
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
  fun forget(threadId: String) = changed { now -> now.copy(live = now.live - threadId, pinned = now.pinned - threadId, away = now.away.filterValues { it.sel.threadId != threadId }) }

  companion object {
    /** The selections of this run of j3. */
    val shared = LiveSelections()

    /** What hid a selection when no message took it. */
    private const val BY_USER = 0L
  }
}

/** The side of a diff tab that shows the file as it is now carries this on its document. */
internal val J3_DIFF_NOW: Key<Boolean> = Key.create("j3.diff.now")

/**
 * A selection as it was found in an editor: the run of text it is, the [folder] its thread works in, and the path of
 * its [file] as the tab says it. Whether that file really is in the folder is not known from this.
 */
internal data class FoundSelection(val sel: LiveSelection, val block: Block, val folder: String, val file: String)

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
  return FoundSelection(sel, block, owner?.folder.orEmpty(), path)
}

/** The text of [block] in [editor] as the editor holds it now; null when it is longer than what goes with a message. On the UI thread. */
internal fun blockText(editor: Editor, block: Block): String? =
  if (block.end - block.start > SELECTION_MAX_CHARS || block.end > editor.document.textLength) null else editor.document.charsSequence.subSequence(block.start, block.end).toString()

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
  private val known = KnownInside()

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
        // What was held is no longer what is selected: gone at once. The wait is only for the new one.
        held.clear(e.editor)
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
        known.forget(event.editor)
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
    val inside = known.known(editor, found.file, found.folder)
    if (admitted(found.sel, inside) == null) {
      held.clear(editor)
      if (inside == null) ask(editor, found) { if (!editor.isDisposed) look(editor) }
      return
    }
    val block = found.block
    val document = editor.document
    // The lines and the text follow what the editor holds; a place that is gone gives the path and the lines as shown.
    val marker = document.createRangeMarker(block.start, block.end)
    held.setRead(editor, found.sel, folder = found.folder, block = block, release = { marker.dispose() }) {
      com.intellij.openapi.application.ReadAction.compute<SelectionNow?, RuntimeException> {
        val start = marker.startOffset
        val end = marker.endOffset
        if (!marker.isValid || end <= start || end > document.textLength) null
        else {
          val endLine = document.getLineNumber(end)
          val (first, last) = blockLines(document.getLineNumber(start), endLine, end == document.getLineStartOffset(endLine))
          SelectionNow(first, last, if (end - start > SELECTION_MAX_CHARS) null else document.charsSequence.subSequence(start, end).toString())
        }
      }
    }
  }

  /** Asks the disk, off the UI thread, whether the file of [found] is in its folder, keeps the answer for [editor], and runs [then] on the UI thread. */
  private fun ask(editor: Editor, found: FoundSelection, then: (Boolean) -> Unit) {
    scope.launch(Dispatchers.IO) {
      val inside = reallyInside(found.file, found.folder)
      known.learn(editor, found.file, found.folder, inside)
      kotlinx.coroutines.withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) { then(inside) }
    }
  }

  /** Whether the file of [found] in [editor] is in its folder; null when that was not asked yet. */
  fun inside(editor: Editor, found: FoundSelection): Boolean? = known.known(editor, found.file, found.folder)

  /** Runs [then] on the UI thread when the file of [found] is in its folder: now when that is known, else once the disk was asked. */
  fun whenInside(editor: Editor, found: FoundSelection, then: () -> Unit) {
    when (inside(editor, found)) {
      true -> then()
      false -> {}
      null -> ask(editor, found) { if (it) then() }
    }
  }

  companion object {
    fun of(project: Project): LiveSelectionWatcher = project.service()
  }
}

const val SELECTION_DEBOUNCE_MS = 150L

/** The live selection that the tab of [file] shows, with the title of its thread: what the bottom bar says. Null for none. On the UI thread. */
internal fun selectionOfTab(file: VirtualFile?): String? {
  if (file == null) return null
  val diffOf = (file as? j3.ui.diff.DiffTabFile)?.threadId
  val store = ThreadSessions.getInstance().store
  val sel = LiveSelections.shared.shownWhere({ id -> store.get(id)?.workDir }) { source ->
    val document = (source as? Editor)?.takeIf { !it.isDisposed }?.document ?: return@shownWhere false
    if (diffOf != null) document.getUserData(J3_DIFF_THREAD) == diffOf && document.getUserData(J3_DIFF_NOW) == true
    else FileDocumentManager.getInstance().getFile(document) == file
  } ?: return null
  val title = store.get(sel.threadId)?.title ?: return null
  return selectionGoesTo(sel, title)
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
    e.presentation.isVisible = e.project?.let { J3Workspace.isWorkspace(it) } == true && editor != null
    // A file that is known to be elsewhere, through a link, is not pinned; one that was not asked yet is asked when the key is pressed.
    val found = found(e)
    e.presentation.isEnabled = found != null && editor != null && e.project?.let { LiveSelectionWatcher.of(it).inside(editor, found) } != false
    e.presentation.description = "Pin the selected lines to the next message of this file's thread"
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val editor = e.getData(CommonDataKeys.EDITOR) ?: return
    val found = found(e) ?: return
    val (sel, block, folder) = found
    // What the user sees now is what is pinned. No text is read of more lines than go with a message.
    val text = if (sel.endLine - sel.startLine + 1 > SELECTION_MAX_LINES) null else blockText(editor, block)
    LiveSelectionWatcher.of(project).whenInside(editor, found) {
      if (project.isDisposed) return@whenInside
      LiveSelections.shared.pin(sel.threadId, selectionPayload(sel, text), folder)
      // The caret goes into the box, also of a tab that is only on its way to the front.
      ComposerRequests.focusWhenShown(sel.threadId)
      project.service<j3.ui.ThreadsController>().actions.open(sel.threadId)
    }
  }
}
