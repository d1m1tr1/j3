package j3.threads

import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/** The notes of a thread: a file in the thread's own folder in j3's home, not in the repository. Only the user and the agent edit it. */
const val NOTES_FILE = "notes.md"

/** The four headings a notes file is made with. */
val NOTES_HEADINGS: List<String> = listOf("Decisions", "Rules given", "Open", "Done")

/** What a notes file holds when j3 makes it: the four headings and nothing under them. */
fun notesTemplate(): String = NOTES_HEADINGS.joinToString("\n") { "## $it\n" }

/** No notes file is read past this: a larger one is not counted. */
const val NOTES_MAX_BYTES = 1_048_576

/**
 * Makes the notes file in [folder] with [initial], the template or a copy of the active sections. Never write
 * through a link at its name, never over one that is there, and not in a folder that is a link. A link put in
 * the folder's place in the moment between that look and the making is not seen: whoever can do that in j3's own
 * home can write there anyway. True when it was made now. Writes a file: not for the UI thread.
 */
fun makeNotes(folder: Path, initial: String = notesTemplate()): Boolean = try {
  // The thread's own folder, and no other that a link put in its place leads to.
  if (Files.isSymbolicLink(folder)) throw IOException("the folder of the thread is a link")
  Files.createDirectories(folder)
  Files.newByteChannel(folder.resolve(NOTES_FILE), setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)).use {
    val bytes = java.nio.ByteBuffer.wrap(initial.toByteArray())
    while (bytes.hasRemaining()) it.write(bytes)
  }
  true
}
catch (_: FileAlreadyExistsException) {
  false
}
catch (_: IOException) {
  false
}

/**
 * Writes [text], what the user typed in the tab of the notes, as the notes of the thread whose own folder is
 * [folder]: into a new file beside the notes, which then takes their name in one move, so that whoever reads the
 * notes reads the old text or the new and never a part. Nothing is written when the folder is a link or no folder,
 * when the notes are there and are no plain file, when the system cannot hold a folder open, or when the folder is
 * another one by the time the text is ready: the folder that is held open is compared
 * ([java.nio.file.attribute.BasicFileAttributes.fileKey]) with the one its name leads to, no link followed, before
 * the move, and the move is made in the folder that is held. A folder that is moved in the moment after that look
 * still gets the text, under its new place: whoever can do that in j3's own home can write there anyway. The new
 * file is taken away when it did not become the notes. True when the notes hold [text] now. Writes files: not for the UI thread.
 */
fun saveNotes(folder: Path, text: String, beforeMove: (() -> Unit)? = null): Boolean = saveNotes(folder, text.toByteArray(), beforeMove)

/**
 * [text], which has `\n` at its line ends, as the bytes its file is to hold: with the line ends [separator], in
 * [charset], after the mark of byte order [bom] when the file has one. Null when [charset] cannot say every
 * character of the text: such a text is not written by j3, which would put other characters in their place.
 */
fun notesBytes(text: String, separator: String, charset: java.nio.charset.Charset, bom: ByteArray?): ByteArray? {
  val lines = if (separator == "\n") text else text.replace("\n", separator)
  if (!charset.newEncoder().canEncode(lines)) return null
  return (bom ?: ByteArray(0)) + lines.toByteArray(charset)
}

/** [saveNotes] of the bytes of the text, as the file is to hold them. The new file may be read and written by whom the notes could. */
fun saveNotes(folder: Path, bytes: ByteArray, beforeMove: (() -> Unit)? = null): Boolean = writeNotes(folder, bytes, null, beforeMove) is NotesSave.Saved

/**
 * What a notes file held when it was looked at: how many bytes, and the SHA-256 of them. Two looks that say the
 * same are the same notes; the time of the last change is not asked, for the same bytes written again lose nothing.
 */
data class NotesSeen(val size: Long, val hash: String)

/** What [bytes] are as notes. */
fun notesSeenOf(bytes: ByteArray): NotesSeen =
  NotesSeen(bytes.size.toLong(), java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })

/**
 * What the notes in [folder] hold now, read as [readNotes] reads (no link, bounded); null when there are none, or
 * they cannot be read. Reads a file: not for the UI thread.
 */
fun notesSeen(folder: Path): NotesSeen? = try {
  val file = folder.resolve(NOTES_FILE)
  if (Files.isSymbolicLink(folder) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) null
  else Files.newByteChannel(file, setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)).use { seenIn(it) }
}
catch (_: IOException) {
  null
}

/** What the open notes [channel] hold; null for notes too large to be notes. */
private fun seenIn(channel: java.nio.channels.ReadableByteChannel): NotesSeen? =
  java.nio.channels.Channels.newInputStream(channel).readNBytes(NOTES_MAX_BYTES + 1).takeIf { it.size <= NOTES_MAX_BYTES }?.let(::notesSeenOf)

/** How a save of the notes ended. */
sealed interface NotesSave {
  /** The notes hold the text now; [now] is what they hold. */
  data class Saved(val now: NotesSeen) : NotesSave

  /** The notes on the disk are not the ones the editor took its text from: nothing was written. */
  data object Changed : NotesSave

  /** Nothing was written, for a reason that is none of the text's. */
  data object Failed : NotesSave
}

/**
 * [saveNotes] for an editor that remembers what the notes held when it took its text ([base]; null for no notes at
 * all): right before the new file takes the notes' name, the notes in the folder that is held open are read again,
 * and when they are not [base] nothing is written ([NotesSave.Changed]): somebody else, the agent, wrote them
 * since, and the newer text stays. A write that lands in the instants between that reading and the move is not
 * seen: no system offers a move that compares. Reads and writes files: not for the UI thread.
 */
fun saveNotesIfSame(folder: Path, bytes: ByteArray, base: NotesSeen?, beforeMove: (() -> Unit)? = null): NotesSave = writeNotes(folder, bytes, { it == base }, beforeMove)

/** What the tab of the notes does when a save found other notes on the disk than the editor took its text from. */
enum class NotesConflict { RELOAD, ASK }

/**
 * [NotesConflict.RELOAD] when the editor holds nothing of the user's ([editor], what its text would be as a file,
 * is the [base] it took): the tab shows the disk again. Else the user is asked ([NOTES_CHANGED]): both texts are somebody's.
 */
fun notesConflict(editor: NotesSeen?, base: NotesSeen?): NotesConflict = if (editor != null && editor == base) NotesConflict.RELOAD else NotesConflict.ASK

/** The strip in the tab of the notes when the agent wrote them while the user typed, and its two answers. */
const val NOTES_CHANGED = "The agent changed the notes while you were editing"
const val NOTES_KEEP_MINE = "Keep mine"
const val NOTES_TAKE_AGENTS = "Take the agent's"

private val notesCommit = Any()

/** Removes the notes [file] when they are still the [initial] that j3 wrote: in one step with every save, so that nobody's words go. */
internal fun removeUntouchedNotes(file: Path, initial: String): Boolean = synchronized(notesCommit) { readNotes(file) == initial && Files.deleteIfExists(file) }

internal fun saveAgentNotes(folder: Path, bytes: ByteArray, base: NotesSeen, valid: () -> Boolean): NotesSave =
  writeNotes(folder, bytes, { it == base && valid() }, null)

private fun writeNotes(folder: Path, bytes: ByteArray, check: ((NotesSeen?) -> Boolean)?, beforeMove: (() -> Unit)?): NotesSave {
  try {
    if (Files.isSymbolicLink(folder)) return NotesSave.Failed
    Files.newDirectoryStream(folder).use { opened ->
      // The folder is held open, and every name below is a name in that folder, whatever is put at its path meanwhile.
      // Where the system cannot hold a folder so, nothing is written.
      @Suppress("UNCHECKED_CAST") val held = opened as? java.nio.file.SecureDirectoryStream<Path> ?: return NotesSave.Failed
      val key = held.getFileAttributeView(java.nio.file.attribute.BasicFileAttributeView::class.java).readAttributes().fileKey() ?: return NotesSave.Failed
      fun stillThere(): Boolean {
        val now = Files.readAttributes(folder, java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        return now.isDirectory && now.fileKey() == key
      }
      // Names of the folder's own file system: a folder that is held open takes no other.
      val notes = folder.fileSystem.getPath(NOTES_FILE)
      fun plainOrAbsent(): Boolean = try {
        held.getFileAttributeView(notes, java.nio.file.attribute.BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).readAttributes().isRegularFile
      }
      catch (_: java.nio.file.NoSuchFileException) { true }
      if (!stillThere() || !plainOrAbsent()) return NotesSave.Failed
      val temp = folder.fileSystem.getPath(".notes-${java.util.UUID.randomUUID()}.tmp")
      var moved = false
      try {
        // Made for its owner alone, before a byte of the text is in it: nobody else reads the notes from the new file meanwhile.
        val closed = j3.ownerOnly(folder, folder = false)
        held.newByteChannel(temp, setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS), *closed).use { channel ->
          val left = java.nio.ByteBuffer.wrap(bytes)
          while (left.hasRemaining()) channel.write(left)
        }
        // Who could read and write the notes can read and write the new file, and nobody else: where the system says so.
        try {
          val was = held.getFileAttributeView(notes, java.nio.file.attribute.PosixFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)?.readAttributes()?.permissions()
          if (was != null) held.getFileAttributeView(temp, java.nio.file.attribute.PosixFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)?.setPermissions(was)
        }
        catch (_: java.nio.file.NoSuchFileException) {}
        catch (_: UnsupportedOperationException) {}
        beforeMove?.invoke()
        // The editor and the agent must not both pass the comparison before either moves its file.
        synchronized(notesCommit) {
          if (!stillThere() || !plainOrAbsent()) return NotesSave.Failed
          if (check != null) {
            // The notes as they are in the held folder at this moment: other notes than the editor's are not written over.
            val now = try {
              held.newByteChannel(notes, setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)).use { seenIn(it) ?: return NotesSave.Changed }
            }
            catch (_: java.nio.file.NoSuchFileException) { null }
            if (!check(now)) return NotesSave.Changed
          }
          held.move(temp, held, notes)
          moved = true
        }
        return NotesSave.Saved(notesSeenOf(bytes))
      }
      finally {
        // What did not become the notes is taken away again, from the folder it was made in.
        if (!moved) try { held.deleteFile(temp) } catch (_: IOException) {}
      }
    }
  }
  catch (_: IOException) {
    return NotesSave.Failed
  }
}

/** The text of the notes file [file], bounded; null when it is not there, is a link or no plain file, is too large, or cannot be read. Not for the UI thread. */
fun readNotes(file: Path): String? = try {
  if (file.parent?.let { Files.isSymbolicLink(it) } != false || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) null
  else Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(NOTES_MAX_BYTES + 1) }.takeIf { it.size <= NOTES_MAX_BYTES }?.let { String(it, Charsets.UTF_8) }
}
catch (_: IOException) {
  null
}

/** Copy only the active sections. A heading in a fenced example does not start a section. */
internal fun continuedNotes(text: String): String? {
  val sections = NOTES_HEADINGS.dropLast(1).associateWith { StringBuilder() }
  var section: StringBuilder? = null
  var fence: String? = null
  for (line in text.removePrefix("\uFEFF").lineSequence()) {
    val content = line.trimStart(' ')
    if (line.length - content.length <= 3) {
      val marker = content.firstOrNull()
      if (marker == '`' || marker == '~') {
        val run = content.takeWhile { it == marker }
        if (fence == null && run.length >= 3 && (marker != '`' || '`' !in content.drop(run.length))) fence = run
        else if (fence != null && run.startsWith(fence) && content.drop(run.length).isBlank()) fence = null
      }
      else if (marker == '#' && fence == null) {
        val level = content.takeWhile { it == '#' }.length
        if (level <= 6 && content.getOrNull(level)?.isWhitespace() != false) {
          val name = content.drop(level).trim()
          val bare = name.trimEnd('#')
          val title = if (bare.lastOrNull()?.isWhitespace() == true) bare.trimEnd() else name
          section = sections.entries.firstOrNull { it.key.equals(title, ignoreCase = true) }?.value
          continue
        }
      }
    }
    section?.appendLine(line)
  }
  if (sections.values.all { it.isBlank() }) return null
  return NOTES_HEADINGS.joinToString("\n") { title ->
    val body = sections[title]?.toString()?.trimEnd().orEmpty()
    if (body.isEmpty()) "## $title\n" else "## $title\n$body\n"
  }.takeIf { it.toByteArray().size <= NOTES_MAX_BYTES }
}

/** What a notes file holds, for its row: the list items under `Decisions` and under `Open`, and whether there is nothing but headings in it. */
data class NotesSummary(val decisions: Int, val open: Int, val empty: Boolean)

private val HEADING = Regex("^\\s{0,3}#{1,6}\\s+(.*?)\\s*#*\\s*$")
private val ITEM = Regex("^\\s*(?:[-*+]|\\d{1,9}[.)])\\s+\\S.*$")

/**
 * What [text], the notes of a thread, holds: how many list items stand under the heading `Decisions` and under
 * `Open` (of any level, in whatever case; an item is a line that begins a list entry, nested ones too), and
 * whether it is empty, which is nothing but headings and blank lines. Only the text is looked at, once.
 */
fun notesSummary(text: String): NotesSummary = notesSummary(text, onOpenItem = {})

/** Report open and decision items in the same pass that counts them. */
internal fun notesSummary(text: String, onOpenItem: (String) -> Unit, onDecisionItem: (String) -> Unit = {}): NotesSummary {
  var decisions = 0
  var open = 0
  var empty = true
  var under = ""
  for (line in text.lineSequence()) {
    val heading = HEADING.matchEntire(line)
    if (heading != null) {
      under = heading.groupValues[1].trim().lowercase()
      continue
    }
    if (line.isBlank()) continue
    empty = false
    if (!ITEM.matches(line)) continue
    when (under) {
      "decisions" -> {
        decisions++
        onDecisionItem(line.trimStart().dropWhile { !it.isWhitespace() }.trim())
      }
      "open" -> {
        open++
        onOpenItem(line.trimStart().dropWhile { !it.isWhitespace() }.trim())
      }
    }
  }
  return NotesSummary(decisions, open, empty)
}

/**
 * The second line of the row of the notes: `4 decisions · 2 open · changed in turn 6`; for notes with nothing in
 * them `empty · the agent was told where they are`, or `empty` alone before the agent was told. [summary] is null
 * for notes that could not be read: `not read`. [changedIn] is the last turn in which the agent wrote them, null
 * when it never did.
 */
fun notesLine(summary: NotesSummary?, changedIn: Int?, told: Boolean): String {
  if (summary == null) return "not read"
  if (summary.empty) return if (told) "empty · the agent was told where they are" else "empty"
  return listOfNotNull(notesCounts(summary), changedIn?.let { "changed in turn $it" }).joinToString(" · ")
}

/** The counts of [summary], the notes of a thread that are not empty: `1 decision · 30 open`. */
fun notesCounts(summary: NotesSummary): String = when {
  summary.decisions > 0 -> "${if (summary.decisions == 1) "1 decision" else "${summary.decisions} decisions"} · ${summary.open} open"
  summary.open > 0 -> "${summary.open} open"
  else -> java.util.ResourceBundle.getBundle("messages.J3Details").getString("notes.noLists")
}

private val notesUuid = Regex("""\b[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}\b""")

/** Shorten IDs in previews only. Keep the full IDs in the editable notes and in links. */
internal fun notesDisplayText(text: String): String = notesUuid.replace(text) { it.value.take(8) + "…" }

/**
 * The last turn of [items] in which a call of the agent wrote the file at [notes]: an edit that names it, by its
 * path as it is written. Null when none did. What the user typed into the file is no turn's.
 */
fun notesChangedIn(items: List<TranscriptItem>, notes: String): Int? {
  var turn = 0
  var last: Int? = null
  for (item in items) {
    if (j3.ui.chat.startsTurn(item)) turn++
    val call = item as? TranscriptItem.ToolCall ?: continue
    // Only an edit that was done: one that failed, was refused or still runs changed nothing.
    if (call.kind == "edit" && call.status == j3.agents.ToolStatus.DONE && (call.paths.any { it == notes } || call.diff?.path == notes)) last = turn
  }
  return last
}

/** What begins every line j3 says to an agent about its notes. */
const val NOTES_MARK = "[j3: notes]"

/** What the agent is told of its notes before the user's first message: where they are, and nothing of what is in them. */
fun notesFirst(path: String): String =
  "$NOTES_MARK This thread has a notes file that only you and the user write: $path\n" +
  "It has four headings: Decisions, Rules given, Open, Done. Keep it up to date as you work: it is what is still there " +
  "when your context is summarised or your session starts anew. Use add_note, read_notes and update_notes when available. " +
  "It is outside your working folder: writing it may need the user's approval."

/** What the agent is told with the first message after its context was summarised or its session started anew: the path again, never the text. */
fun notesAgain(path: String): String =
  "$NOTES_MARK Your context was summarised or your session started anew. The notes of this thread are in $path\n" +
  "Read them before you go on. Use read_notes when available. The notes record earlier decisions."

/** [text] as it goes to the agent with [note] about the notes in front; [text] alone when there is nothing to say. */
fun withNotes(note: String?, text: String): String = if (note == null) text else "$note\n\n$text"

/** What the thread says where the agent was pointed to its notes again. */
const val NOTES_AFTER_SUMMARY = "Context was summarised · the agent was pointed to its notes again"
const val NOTES_AFTER_RESUME = "The agent's session started anew · the agent was pointed to its notes again"

/** A context smaller than this is not looked at for a summary: its numbers move by little things. */
const val SUMMARY_MIN_TOKENS = 20_000L

/**
 * Whether the agent's context was summarised between two of its reports: it used [before] and uses [after], and
 * that is less than half. j3 is told of no summary; this is what it can see of one.
 */
fun summarised(before: Long?, after: Long?): Boolean {
  return before != null && after != null && before >= SUMMARY_MIN_TOKENS && after >= 0 && after < before / 2
}

/**
 * What goes in front of a message about the notes at [path]: the first telling when the agent was never [told],
 * the path again when it is [due], else nothing. A command of the agent's own (`/…`) must stand first in what the
 * agent gets: nothing goes in front of it, and what was to be said waits for the next message.
 */
fun notesFor(text: String, path: String, told: Boolean, due: Boolean): String? = when {
  text.trimStart().startsWith("/") -> null
  !told -> notesFirst(path)
  due -> notesAgain(path)
  else -> null
}

/** What the tab of the notes does once a save of j3's, or a reading of the disk for the tab, has ended. */
enum class NotesStep {
  /** The document holds what the disk holds: it counts as saved. */
  MARK_SAVED,

  /** Nothing: what was typed since stays unsaved, and goes with the next save. */
  LEAVE,

  /** The tab shows the disk again: nothing of the user's is lost by it. */
  RELOAD,

  /** Both texts are somebody's: the strip asks. */
  ASK,
}

/**
 * What follows a save that ended as [result]. [diskAfter] is what the notes hold once the platform has looked at
 * the file again, [typedSince] whether the document was typed into since its text was taken, [editor] what the
 * document would be as a file now and [base] what it took its text from. A save whose text is no longer what the
 * disk holds (the agent wrote right behind it) never counts as saved.
 */
fun notesAfterSave(result: NotesSave, diskAfter: NotesSeen?, typedSince: Boolean, editor: NotesSeen?, base: NotesSeen?): NotesStep = when (result) {
  is NotesSave.Saved -> when {
    diskAfter == result.now -> if (typedSince) NotesStep.LEAVE else NotesStep.MARK_SAVED
    typedSince -> NotesStep.ASK
    else -> NotesStep.RELOAD
  }
  NotesSave.Changed -> if (notesConflict(editor, base) == NotesConflict.RELOAD) NotesStep.RELOAD else NotesStep.ASK
  NotesSave.Failed -> NotesStep.LEAVE
}

/**
 * What follows a reading of the disk for the tab: the text read is shown ([NotesStep.RELOAD]) only when nothing was
 * typed while it was read ([typedSince]) and the disk still holds what was read ([diskStill]); else the strip asks.
 */
fun notesAfterRead(typedSince: Boolean, diskStill: Boolean): NotesStep = if (typedSince || !diskStill) NotesStep.ASK else NotesStep.RELOAD

/**
 * Whether the platform may save the notes itself now: never while a save of j3's is under way for them ([saving]:
 * its comparison with the disk has not ended) and never while the strip waits for its answer ([waiting]).
 */
fun platformMaySaveNotes(saving: Boolean, waiting: Boolean): Boolean = !saving && !waiting

/**
 * The notes among [held] (paths of notes whose strip waits, and for which the platform's own question is held
 * back) that are no notes any more once the file or folder at [gone] was renamed, moved or deleted: the notes at
 * that path, and those in a folder at or under it. What is held back for them is given back, as when their tab closes.
 */
fun notesNoLonger(held: Set<String>, gone: String): Set<String> {
  val path = gone.trimEnd('/')
  if (path.isEmpty()) return emptySet()
  return held.filterTo(LinkedHashSet()) { it == path || it.startsWith("$path/") }
}

/** How many names are tried for the text that is written beside the notes: `notes (yours).md`, `notes (yours) 2.md`, … */
const val YOURS_NAMES = 99

/** The [n]th name of the file that holds what the user typed, beside the notes. */
fun yoursName(n: Int): String = if (n <= 1) "notes (yours).md" else "notes (yours) $n.md"

/**
 * Writes [bytes], what the user typed into the notes while the strip waited for an answer that never came, into a
 * file of its own beside the notes in [folder], the thread's own folder: `notes (yours).md`, or with the first
 * number whose name is free. Never over a file, and never through a link at that name: the file is made as a new
 * one, in the folder that is held open and found to be the one its path leads to ([saveNotes] writes the notes the
 * same way), for its owner alone. Nothing is written in a folder that is a link or no folder, where the system
 * cannot hold a folder open, or for a text too large to be notes. The name that was written; null for nothing
 * written. The notes themselves are not touched. Writes a file: at the close of the app, on whatever thread closes it.
 */
fun saveYours(folder: Path, bytes: ByteArray): String? {
  if (bytes.size > NOTES_MAX_BYTES) return null
  try {
    if (Files.isSymbolicLink(folder)) return null
    Files.newDirectoryStream(folder).use { opened ->
      @Suppress("UNCHECKED_CAST") val held = opened as? java.nio.file.SecureDirectoryStream<Path> ?: return null
      val key = held.getFileAttributeView(java.nio.file.attribute.BasicFileAttributeView::class.java).readAttributes().fileKey() ?: return null
      val now = Files.readAttributes(folder, java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
      if (!now.isDirectory || now.fileKey() != key) return null
      val closed = j3.ownerOnly(folder, folder = false)
      for (n in 1..YOURS_NAMES) {
        val name = folder.fileSystem.getPath(yoursName(n))
        val channel = try {
          held.newByteChannel(name, setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS), *closed)
        }
        catch (_: FileAlreadyExistsException) {
          continue
        }
        var written = false
        try {
          channel.use {
            val left = java.nio.ByteBuffer.wrap(bytes)
            while (left.hasRemaining()) it.write(left)
          }
          written = true
          return name.toString()
        }
        finally {
          // A file that does not hold all of the text is not left under that name.
          if (!written) try { held.deleteFile(name) } catch (_: IOException) {}
        }
      }
      return null
    }
  }
  catch (_: IOException) {
    return null
  }
}

/**
 * Whether the typed text of notes is written beside them when their window or the app closes: only while the strip
 * waits for its answer ([waiting]) and the tab holds words the disk does not ([unsaved]); [text] is what those
 * words are as a file, null for a text the file's encoding cannot say, which j3 does not write. Once for a text:
 * [written] is what was last written beside these notes, so that the window closing and then the app write one file.
 */
fun writesYours(waiting: Boolean, unsaved: Boolean, text: NotesSeen?, written: NotesSeen?): Boolean = waiting && unsaved && text != null && text != written
