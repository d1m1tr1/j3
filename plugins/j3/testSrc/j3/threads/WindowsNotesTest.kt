package j3.threads

import j3.disk.junction
import j3.sessions.PLAN_LEAVES_FOLDER
import j3.sessions.PLAN_NAME_TAKEN
import j3.sessions.PlanSaved
import j3.sessions.savePlan
import j3.talk.artifactStamp
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** What j3 writes for a thread on Windows: its notes, its plans, and what tells one version of an artifact from the next. */
@EnabledOnOs(OS.WINDOWS)
class WindowsNotesTest {
  @Test
  fun `the notes are written over their old text, and not in a junction`(@TempDir dir: Path) {
    val folder = Files.createDirectories(dir.toRealPath().resolve("thread"))
    assertTrue(makeNotes(folder, "one"))
    val seen = notesSeen(folder)!!
    assertTrue(saveAgentNotes(folder, "two".toByteArray(), seen) { true } is NotesSave.Saved)
    assertEquals("two", readNotes(folder.resolve(NOTES_FILE)))
    assertEquals(NotesSave.Changed, saveAgentNotes(folder, "three".toByteArray(), seen) { true })
    assertNotNull(saveYours(folder, "mine".toByteArray()))
    assertEquals(2, Files.list(folder).use { it.count() }, "no temporary file is left")
    val lead = junction(folder.resolveSibling("lead"), folder)
    assertNull(saveYours(lead, "mine".toByteArray()))
    assertNull(notesSeen(lead))
    assertNull(readNotes(lead.resolve(NOTES_FILE)))
  }

  @Test
  fun `a plan is written once, and not through a junction`(@TempDir dir: Path) {
    val folder = Files.createDirectories(dir.toRealPath().resolve("work"))
    assertEquals(PlanSaved.Saved("docs/plans/a.md"), savePlan(folder, "a.md", "text"))
    assertEquals("text", Files.readString(folder.resolve("docs/plans/a.md")))
    assertEquals(PlanSaved.NotSaved(PLAN_NAME_TAKEN), savePlan(folder, "a.md", "other"))
    val outside = Files.createDirectories(folder.resolveSibling("outside"))
    val other = Files.createDirectories(folder.resolveSibling("other"))
    junction(other.resolve("docs"), outside)
    assertEquals(PlanSaved.NotSaved(PLAN_LEAVES_FOLDER), savePlan(other, "a.md", "text"))
    assertEquals(0, Files.list(outside).use { it.count() })
  }

  @Test
  fun `a file with other bytes has another stamp, also at the same size and time`(@TempDir dir: Path) {
    val folder = dir.toRealPath()
    val file = Files.writeString(folder.resolve("a.txt"), "one")
    val time = Files.getLastModifiedTime(file)
    val was = artifactStamp(folder, Path.of("a.txt"))
    assertNotNull(was)
    assertEquals(was, artifactStamp(folder, Path.of("a.txt")))
    Thread.sleep(50)
    Files.writeString(file, "two")
    Files.setLastModifiedTime(file, time)
    assertNotEquals(was, artifactStamp(folder, Path.of("a.txt")))
  }
}
