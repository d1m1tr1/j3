package j3.threads

import j3.agents.ToolStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class NotesTest {
  @Test
  fun `the notes are made once with the four headings, and never written over or through a link`(@TempDir tmp: Path) {
    val folder = tmp.resolve("thread")
    assertTrue(makeNotes(folder))
    assertEquals("## Decisions\n\n## Rules given\n\n## Open\n\n## Done\n", Files.readString(folder.resolve(NOTES_FILE)))
    assertEquals(NotesSummary(0, 0, empty = true), notesSummary(Files.readString(folder.resolve(NOTES_FILE))))
    // What the agent or the user wrote stays.
    Files.writeString(folder.resolve(NOTES_FILE), "## Decisions\n- one\n")
    assertFalse(makeNotes(folder))
    assertEquals("## Decisions\n- one\n", readNotes(folder.resolve(NOTES_FILE)))
    // A link at the name leads nothing anywhere.
    val other = Files.createDirectories(tmp.resolve("other"))
    Files.createSymbolicLink(other.resolve(NOTES_FILE), tmp.resolve("outside.md"))
    assertFalse(makeNotes(other))
    assertFalse(Files.exists(tmp.resolve("outside.md")))
    assertNull(readNotes(other.resolve(NOTES_FILE)))
    assertNull(readNotes(tmp.resolve("nowhere.md")))
    // A file too large to be notes is not read.
    Files.write(folder.resolve("big.md"), ByteArray(NOTES_MAX_BYTES + 1) { 'a'.code.toByte() })
    assertNull(readNotes(folder.resolve("big.md")))
  }

  @Test
  fun `the row counts the list items under Decisions and under Open`() {
    val text = """
      ## Decisions
      - Pictures over 10 MB are refused with a line, not resized.
      - The clipboard is read on paste only, never watched.
        - also from a drop
      1. A numbered one
      A line that is no item.

      ## Rules given
      - No new dependency.
      * Tests first.

      # OPEN ##
      + What happens to a pasted folder?
      -not an item
      -

      ## Done
      - Paste of one picture, with a thumbnail chip.
    """.trimIndent()
    assertEquals(NotesSummary(decisions = 4, open = 1, empty = false), notesSummary(text))
    assertEquals(NotesSummary(0, 0, empty = true), notesSummary(notesTemplate()))
    assertEquals(NotesSummary(0, 0, empty = true), notesSummary(""))
    assertEquals(NotesSummary(0, 0, empty = false), notesSummary("just words"))
    // Under a heading of another name nothing is counted.
    assertEquals(NotesSummary(0, 0, empty = false), notesSummary("## Decisions made\n- one\n"))
  }

  @Test
  fun `the second line of the row`() {
    assertEquals("4 decisions · 2 open · changed in turn 6", notesLine(NotesSummary(4, 2, false), 6, told = true))
    assertEquals("1 decision · 0 open", notesLine(NotesSummary(1, 0, false), null, told = true))
    assertEquals("empty · the agent was told where they are", notesLine(NotesSummary(0, 0, true), null, told = true))
    assertEquals("empty", notesLine(NotesSummary(0, 0, true), null, told = false))
    assertEquals("not read", notesLine(null, 3, told = true))
  }

  @Test
  fun `the turn that last changed the notes is the last one whose edit names the file`() {
    val notes = "/home/.j3/threads/t/notes.md"
    fun user(n: Int) = TranscriptItem.UserMessage("t$n-u", "go")
    fun edit(key: String, path: String) = TranscriptItem.ToolCall(key, "Edit", "edit", ToolStatus.DONE, paths = listOf(path))
    val items = listOf(user(1), edit("a", notes), user(2), edit("b", "/w/src/a.kt"), user(3), edit("c", notes), TranscriptItem.ToolCall("d", "Read", "read", ToolStatus.DONE, paths = listOf(notes)), user(4))
    assertEquals(3, notesChangedIn(items, notes))
    assertNull(notesChangedIn(items.filter { it.key != "a" && it.key != "c" }, notes))
    assertEquals(1, notesChangedIn(listOf(user(1), TranscriptItem.ToolCall("x", "Write", "edit", ToolStatus.DONE, diff = j3.agents.FileDiff(notes, null, "x"))), notes))
  }

  @Test
  fun `the agent is told the path once, and again when it is due, never in front of its own command, and never the text`() {
    val path = "/home/.j3/threads/t/notes.md"
    assertEquals(notesFirst(path), notesFor("add the test", path, told = false, due = false))
    assertEquals(notesFirst(path), notesFor("add the test", path, told = false, due = true))
    assertEquals(notesAgain(path), notesFor("go on", path, told = true, due = true))
    assertNull(notesFor("go on", path, told = true, due = false))
    assertNull(notesFor("  /compact", path, told = false, due = true))
    assertTrue(path in notesFirst(path) && path in notesAgain(path))
    // Task Z.9: the notes lie outside the folder the agent works in, and no folder of j3's home is handed to an agent as its own to write.
    assertTrue("It is outside your working folder: writing it may need the user's approval." in notesFirst(path))
    assertEquals("${notesFirst(path)}\n\nadd the test", withNotes(notesFirst(path), "add the test"))
    assertEquals("add the test", withNotes(null, "add the test"))
  }

  @Test
  fun `a context that fell to under half was summarised`() {
    assertTrue(summarised(150_000, 40_000))
    assertFalse(summarised(150_000, 80_000))
    assertFalse(summarised(150_000, 160_000))
    // Small numbers move by little things; unknown ones say nothing.
    assertFalse(summarised(10_000, 2_000))
    assertFalse(summarised(null, 2_000))
    assertFalse(summarised(150_000, null))
  }

  // --- Codex on the notes ----------------------------------------------------------------------------------------

  @Test
  fun `a thread folder that is a link has no notes made or read through it`(@TempDir tmp: Path) {
    val theirs = Files.createDirectories(tmp.resolve("b"))
    Files.writeString(theirs.resolve(NOTES_FILE), "## Decisions\n- theirs\n")
    val linked = Files.createSymbolicLink(tmp.resolve("a"), theirs)
    assertNull(readNotes(linked.resolve(NOTES_FILE)))
    Files.delete(theirs.resolve(NOTES_FILE))
    assertFalse(makeNotes(linked))
    assertFalse(Files.exists(theirs.resolve(NOTES_FILE)))
  }

  @Test
  fun `an edit that failed, or still runs, changed nothing`() {
    val notes = "/home/.j3/threads/t/notes.md"
    fun user(n: Int) = TranscriptItem.UserMessage("t$n-u", "go")
    fun edit(key: String, status: ToolStatus) = TranscriptItem.ToolCall(key, "Edit", "edit", status, paths = listOf(notes))
    val items = listOf(user(1), edit("a", ToolStatus.DONE), user(2), edit("b", ToolStatus.FAILED), edit("c", ToolStatus.RUNNING), edit("d", ToolStatus.PENDING))
    assertEquals(1, notesChangedIn(items, notes))
  }

  @Test
  fun `a thread that is gone gets no notes, and its folder is not made again`() = j3.withTempHome {
    val store = ThreadStore()
    val id = store.create("/tmp", "replay", null, "Gone").id
    val file = store.notesFile(id)
    store.delete(id)
    assertFalse(store.makeNotes(id))
    assertFalse(Files.exists(file.parent))
    val kept = store.create("/tmp", "replay", null, "Kept").id
    assertTrue(store.makeNotes(kept))
  }

  // --- Task Z.5 ----------------------------------------------------------------------------------------------------

  @Test
  fun `what the user typed becomes the notes in one move, and never through a link or into another folder`(@org.junit.jupiter.api.io.TempDir tmp: java.nio.file.Path) {
    val root = tmp.toRealPath()
    val folder = java.nio.file.Files.createDirectories(root.resolve("threads/a"))
    val notes = folder.resolve(NOTES_FILE)
    fun names(dir: java.nio.file.Path) = java.nio.file.Files.list(dir).use { all -> all.map { it.fileName.toString() }.sorted().toList() }
    // Notes that are there are replaced, and nothing is left beside them.
    java.nio.file.Files.writeString(notes, "old")
    assertTrue(saveNotes(folder, "## Decisions\n- typed\n"))
    assertEquals("## Decisions\n- typed\n", java.nio.file.Files.readString(notes))
    assertEquals(listOf(NOTES_FILE), names(folder))
    // Notes that are not there are made.
    java.nio.file.Files.delete(notes)
    assertTrue(saveNotes(folder, "new"))
    assertEquals("new", java.nio.file.Files.readString(notes))
    // A link at the name of the notes is not written through, and not replaced: what it leads to is as it was.
    val elsewhere = java.nio.file.Files.writeString(root.resolve("settings.json"), "{}")
    java.nio.file.Files.delete(notes)
    java.nio.file.Files.createSymbolicLink(notes, elsewhere)
    assertFalse(saveNotes(folder, "typed"))
    assertEquals("{}", java.nio.file.Files.readString(elsewhere))
    assertEquals(listOf(NOTES_FILE), names(folder))
    java.nio.file.Files.delete(notes)
    // A folder at the name of the notes: nothing is written.
    java.nio.file.Files.createDirectory(notes)
    assertFalse(saveNotes(folder, "typed"))
    assertEquals(listOf(NOTES_FILE), names(folder))
    java.nio.file.Files.delete(notes)
    // The folder of the thread is a link to another thread's: nothing is written there.
    val other = java.nio.file.Files.createDirectories(root.resolve("threads/b"))
    java.nio.file.Files.writeString(other.resolve(NOTES_FILE), "theirs")
    val linked = root.resolve("threads/c")
    java.nio.file.Files.createSymbolicLink(linked, other)
    assertFalse(saveNotes(linked, "typed"))
    assertEquals("theirs", java.nio.file.Files.readString(other.resolve(NOTES_FILE)))
    assertEquals(listOf(NOTES_FILE), names(other))
    // The folder is replaced by such a link while the text is being written: the move does not happen, and the other thread's notes stand.
    java.nio.file.Files.writeString(notes, "mine")
    val moved = root.resolve("threads/a-moved")
    assertFalse(saveNotes(folder, "typed") {
      java.nio.file.Files.move(folder, moved)
      java.nio.file.Files.createSymbolicLink(folder, other)
    })
    assertEquals("theirs", java.nio.file.Files.readString(other.resolve(NOTES_FILE)))
    assertEquals("mine", java.nio.file.Files.readString(moved.resolve(NOTES_FILE)))
    assertEquals(listOf(NOTES_FILE), names(other))
    assertEquals(listOf(NOTES_FILE), names(moved))
    // Codex on Z.5: the notes keep who may read them, and what is written is the bytes that were given.
    val own = java.nio.file.Files.createDirectories(root.resolve("threads/d"))
    java.nio.file.Files.writeString(own.resolve(NOTES_FILE), "old")
    val closed = setOf(java.nio.file.attribute.PosixFilePermission.OWNER_READ, java.nio.file.attribute.PosixFilePermission.OWNER_WRITE)
    java.nio.file.Files.setPosixFilePermissions(own.resolve(NOTES_FILE), closed)
    val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "a\r\nb\r\n".toByteArray()
    assertTrue(saveNotes(own, bytes))
    assertEquals(closed, java.nio.file.Files.getPosixFilePermissions(own.resolve(NOTES_FILE)))
    assertEquals(bytes.toList(), java.nio.file.Files.readAllBytes(own.resolve(NOTES_FILE)).toList())
    // Codex on the fix: the bytes are the text with the file's line ends, in its encoding, after its mark; and a text the encoding cannot say is not j3's to write.
    assertEquals("a\r\nb\r\n".toByteArray().toList(), notesBytes("a\nb\n", "\r\n", Charsets.UTF_8, null)!!.toList())
    assertEquals(bytes.toList(), notesBytes("a\nb\n", "\r\n", Charsets.UTF_8, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))!!.toList())
    assertNull(notesBytes("caf\u00e9 \ud83d\ude00", "\n", Charsets.ISO_8859_1, null))
    assertEquals(listOf(0x63, 0x61, 0x66, 0xE9).map { it.toByte() }, notesBytes("caf\u00e9", "\n", Charsets.ISO_8859_1, null)!!.toList())
    // No folder: nothing is made.
    assertFalse(saveNotes(root.resolve("threads/none"), "typed"))
    assertFalse(java.nio.file.Files.exists(root.resolve("threads/none")))
  }
}

class NotesSaveIfSameTest {
  private fun folderWith(tmp: Path, text: String?): Path {
    val folder = Files.createDirectories(tmp.resolve("thread"))
    if (text != null) Files.writeString(folder.resolve(NOTES_FILE), text)
    return folder
  }

  private fun left(folder: Path): List<String> = Files.list(folder).use { all -> all.map { it.fileName.toString() }.sorted().toList() }

  @Test
  fun `what the notes hold is their size and the hash of their bytes`(@TempDir tmp: Path) {
    val folder = folderWith(tmp, "## Open\n- one\n")
    val seen = notesSeen(folder)
    assertEquals(14L, seen?.size)
    assertEquals(64, seen!!.hash.length)
    assertEquals(seen, notesSeenOf("## Open\n- one\n".toByteArray()))
    assertFalse(seen == notesSeenOf("## Open\n- two\n".toByteArray()))
    // No notes, notes that are a link, and notes too large to be notes are not seen.
    assertNull(notesSeen(Files.createDirectories(tmp.resolve("none"))))
    val linked = Files.createDirectories(tmp.resolve("linked"))
    Files.writeString(tmp.resolve("outside.md"), "outside")
    Files.createSymbolicLink(linked.resolve(NOTES_FILE), tmp.resolve("outside.md"))
    assertNull(notesSeen(linked))
    val big = Files.createDirectories(tmp.resolve("big"))
    Files.write(big.resolve(NOTES_FILE), ByteArray(NOTES_MAX_BYTES + 1) { 'a'.code.toByte() })
    assertNull(notesSeen(big))
  }

  @Test
  fun `a save writes over the notes the editor took its text from`(@TempDir tmp: Path) {
    val folder = folderWith(tmp, "agent, first\n")
    val base = notesSeen(folder)
    val mine = "agent, first\n- typed\n".toByteArray()
    assertEquals(NotesSave.Saved(notesSeenOf(mine)), saveNotesIfSame(folder, mine, base))
    assertEquals("agent, first\n- typed\n", Files.readString(folder.resolve(NOTES_FILE)))
    assertEquals(listOf(NOTES_FILE), left(folder))
    // The same bytes written again by somebody else, at a later time, are the same notes.
    Files.writeString(folder.resolve(NOTES_FILE), "agent, first\n- typed\n")
    Files.setLastModifiedTime(folder.resolve(NOTES_FILE), java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 60_000))
    assertTrue(saveNotesIfSame(folder, "more\n".toByteArray(), notesSeenOf(mine)) is NotesSave.Saved)
    assertEquals("more\n", Files.readString(folder.resolve(NOTES_FILE)))
  }

  @Test
  fun `a save never writes over newer text on the disk`(@TempDir tmp: Path) {
    val folder = folderWith(tmp, "agent, first\n")
    val base = notesSeen(folder)
    // The agent wrote while the user typed.
    Files.writeString(folder.resolve(NOTES_FILE), "agent, second\n")
    assertEquals(NotesSave.Changed, saveNotesIfSame(folder, "mine\n".toByteArray(), base))
    assertEquals("agent, second\n", Files.readString(folder.resolve(NOTES_FILE)))
    assertEquals(listOf(NOTES_FILE), left(folder))
    // Also when it wrote while the new file was being written, up to the look right before the move.
    val again = notesSeen(folder)
    assertEquals(NotesSave.Changed, saveNotesIfSame(folder, "mine\n".toByteArray(), again) { Files.writeString(folder.resolve(NOTES_FILE), "agent, third\n") })
    assertEquals("agent, third\n", Files.readString(folder.resolve(NOTES_FILE)))
    assertEquals(listOf(NOTES_FILE), left(folder))
  }

  @Test
  fun `notes that came or went since are other notes`(@TempDir tmp: Path) {
    // The editor took its text from no file, and one is there now.
    val folder = folderWith(tmp, "agent\n")
    assertEquals(NotesSave.Changed, saveNotesIfSame(folder, "mine\n".toByteArray(), null))
    assertEquals("agent\n", Files.readString(folder.resolve(NOTES_FILE)))
    // The editor took its text from a file that is gone.
    val base = notesSeen(folder)
    Files.delete(folder.resolve(NOTES_FILE))
    assertEquals(NotesSave.Changed, saveNotesIfSame(folder, "mine\n".toByteArray(), base))
    assertEquals(emptyList<String>(), left(folder))
    // None then and none now: the notes are made.
    assertTrue(saveNotesIfSame(folder, "mine\n".toByteArray(), null) is NotesSave.Saved)
    assertEquals("mine\n", Files.readString(folder.resolve(NOTES_FILE)))
    // A folder that is a link gets nothing, as before.
    val linked = Files.createSymbolicLink(tmp.resolve("link"), folder)
    assertEquals(NotesSave.Failed, saveNotesIfSame(linked, "typed\n".toByteArray(), notesSeen(folder)))
    assertEquals("mine\n", Files.readString(folder.resolve(NOTES_FILE)))
  }

  @Test
  fun `the tab reloads when nothing of the user's is in it, and asks otherwise`() {
    val base = notesSeenOf("loaded".toByteArray())
    assertEquals(NotesConflict.RELOAD, notesConflict(notesSeenOf("loaded".toByteArray()), base))
    assertEquals(NotesConflict.ASK, notesConflict(notesSeenOf("loaded, and typed".toByteArray()), base))
    // What the editor took its text from is not known: its text may be the user's.
    assertEquals(NotesConflict.ASK, notesConflict(notesSeenOf("loaded".toByteArray()), null))
    assertEquals(NotesConflict.ASK, notesConflict(null, base))
    assertEquals("The agent changed the notes while you were editing", NOTES_CHANGED)
    assertEquals(listOf("Keep mine", "Take the agent's"), listOf(NOTES_KEEP_MINE, NOTES_TAKE_AGENTS))
  }

  @Test
  fun `a save counts as saved only while the disk holds what it wrote`() {
    val mine = notesSeenOf("mine".toByteArray())
    val agents = notesSeenOf("the agent's".toByteArray())
    val saved = NotesSave.Saved(mine)
    assertEquals(NotesStep.MARK_SAVED, notesAfterSave(saved, mine, typedSince = false, editor = mine, base = mine))
    // Typed on while it was written: that stays unsaved.
    assertEquals(NotesStep.LEAVE, notesAfterSave(saved, mine, typedSince = true, editor = null, base = mine))
    // The agent wrote right behind the save: the document is not what the disk holds, and never counts as saved.
    assertEquals(NotesStep.RELOAD, notesAfterSave(saved, agents, typedSince = false, editor = mine, base = mine))
    assertEquals(NotesStep.ASK, notesAfterSave(saved, agents, typedSince = true, editor = null, base = mine))
    assertEquals(NotesStep.ASK, notesAfterSave(saved, null, typedSince = true, editor = null, base = mine))
    // Other notes were found: the disk again when nothing is the user's, else the question.
    assertEquals(NotesStep.RELOAD, notesAfterSave(NotesSave.Changed, agents, typedSince = false, editor = mine, base = mine))
    assertEquals(NotesStep.ASK, notesAfterSave(NotesSave.Changed, agents, typedSince = false, editor = notesSeenOf("typed".toByteArray()), base = mine))
    assertEquals(NotesStep.ASK, notesAfterSave(NotesSave.Changed, agents, typedSince = false, editor = mine, base = null))
    assertEquals(NotesStep.LEAVE, notesAfterSave(NotesSave.Failed, mine, typedSince = false, editor = mine, base = mine))
  }

  @Test
  fun `what was read for the tab is shown only when nothing was typed meanwhile and the disk still holds it`() {
    assertEquals(NotesStep.RELOAD, notesAfterRead(typedSince = false, diskStill = true))
    assertEquals(NotesStep.ASK, notesAfterRead(typedSince = true, diskStill = true))
    assertEquals(NotesStep.ASK, notesAfterRead(typedSince = false, diskStill = false))
  }

  @Test
  fun `the platform saves no notes while j3 compares them or the strip waits`() {
    assertTrue(platformMaySaveNotes(saving = false, waiting = false))
    assertFalse(platformMaySaveNotes(saving = true, waiting = false))
    assertFalse(platformMaySaveNotes(saving = false, waiting = true))
  }

  // --- N0b.3 ------------------------------------------------------------------------------------------------------

  @Test
  fun `notes that are renamed, moved or deleted, or whose folder is, hold nothing back any more`() {
    val held = setOf("/home/threads/a/notes.md", "/home/threads/b/notes.md")
    assertEquals(setOf("/home/threads/a/notes.md"), notesNoLonger(held, "/home/threads/a/notes.md"))
    // The folder of the thread, or one above it, went: so did its notes.
    assertEquals(setOf("/home/threads/a/notes.md"), notesNoLonger(held, "/home/threads/a"))
    assertEquals(held, notesNoLonger(held, "/home/threads/"))
    // Another file, and a folder whose name only begins the same, are nothing of these notes.
    assertEquals(emptySet<String>(), notesNoLonger(held, "/home/threads/a/notes.md.bak"))
    assertEquals(emptySet<String>(), notesNoLonger(held, "/home/threads/a/other.md"))
    assertEquals(emptySet<String>(), notesNoLonger(held, "/home/threads/ab"))
    assertEquals(emptySet<String>(), notesNoLonger(held, ""))
  }

  // --- N0b.4 ------------------------------------------------------------------------------------------------------

  @Test
  fun `what was typed is written beside the notes under a name of its own, and never over a file`(@TempDir tmp: Path) {
    val folder = Files.createDirectories(tmp.resolve("thread"))
    Files.writeString(folder.resolve(NOTES_FILE), "the agent's")
    assertEquals("notes (yours).md", saveYours(folder, "mine".toByteArray()))
    assertEquals("mine", Files.readString(folder.resolve("notes (yours).md")))
    // The notes are not touched.
    assertEquals("the agent's", Files.readString(folder.resolve(NOTES_FILE)))
    // A file of that name is there: the next name, and the first stays as it is.
    assertEquals("notes (yours) 2.md", saveYours(folder, "mine again".toByteArray()))
    assertEquals("mine", Files.readString(folder.resolve("notes (yours).md")))
    assertEquals("mine again", Files.readString(folder.resolve("notes (yours) 2.md")))
    // A link at the next name is a file of that name: nothing is written through it.
    val outside = Files.writeString(tmp.resolve("outside.md"), "outside")
    Files.createSymbolicLink(folder.resolve("notes (yours) 3.md"), outside)
    assertEquals("notes (yours) 4.md", saveYours(folder, "third".toByteArray()))
    assertEquals("outside", Files.readString(outside))
    // Only its owner reads it, where the system says so.
    try { assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(folder.resolve("notes (yours) 4.md")))) } catch (_: UnsupportedOperationException) {}
    // No temporary file is left.
    assertEquals(listOf("notes (yours) 2.md", "notes (yours) 3.md", "notes (yours) 4.md", "notes (yours).md", "notes.md"), Files.list(folder).use { all -> all.map { it.fileName.toString() }.sorted().toList() })
  }

  @Test
  fun `nothing is written beside the notes through a linked folder, in no folder, or when every name is taken`(@TempDir tmp: Path) {
    val folder = Files.createDirectories(tmp.resolve("thread"))
    val link = Files.createSymbolicLink(tmp.resolve("link"), folder)
    assertNull(saveYours(link, "mine".toByteArray()))
    assertNull(saveYours(tmp.resolve("none"), "mine".toByteArray()))
    assertEquals(0L, Files.list(folder).use { it.count() })
    // Too large to be notes.
    assertNull(saveYours(folder, ByteArray(NOTES_MAX_BYTES + 1)))
    Files.writeString(folder.resolve("notes (yours).md"), "0")
    for (n in 2..YOURS_NAMES) Files.writeString(folder.resolve("notes (yours) $n.md"), "0")
    assertNull(saveYours(folder, "mine".toByteArray()))
    assertEquals(YOURS_NAMES.toLong(), Files.list(folder).use { it.count() })
  }

  @Test
  fun `the typed text is written beside the notes at a close only while the strip waits, and once for a text`() {
    val text = notesSeenOf("mine".toByteArray())
    assertTrue(writesYours(waiting = true, unsaved = true, text = text, written = null))
    // The strip was answered, or nothing is typed that the disk does not hold.
    assertFalse(writesYours(waiting = false, unsaved = true, text = text, written = null))
    assertFalse(writesYours(waiting = true, unsaved = false, text = text, written = null))
    // A text the file's encoding cannot say is not j3's to write.
    assertFalse(writesYours(waiting = true, unsaved = true, text = null, written = null))
    // The window closes and then the app: the same text is written once; other text since is written again.
    assertFalse(writesYours(waiting = true, unsaved = true, text = text, written = text))
    assertTrue(writesYours(waiting = true, unsaved = true, text = text, written = notesSeenOf("older".toByteArray())))
  }
}
