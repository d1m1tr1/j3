package j3.review

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class ViewedMarksTest {
  /** What the marks of the thread are after a read of the folder: the stale ones deleted, as the app does it. */
  private fun viewedAfterRead(marks: ViewedMarks, threadId: String, folder: Path): Set<String> {
    val saved = marks.marks(threadId)
    val now = saved.keys.associateWith { fingerprint(folder, it) }
    marks.keep(threadId, saved.keys - viewedStale(saved, now))
    return viewedNow(marks.marks(threadId), now)
  }

  @Test
  fun `a viewed file that changes loses its tick, and does not get it back when the bytes return`() = withTempHome { home ->
    val top = home.toRealPath()
    val folder = Files.createDirectories(top.resolve("work"))
    val marks = ViewedMarks(top.resolve("threads"))
    Files.writeString(folder.resolve("a.kt"), "one\n")
    Files.writeString(folder.resolve("b.kt"), "b\n")
    marks.mark("t1", "a.kt", fingerprint(folder, "a.kt")!!)
    marks.mark("t1", "b.kt", fingerprint(folder, "b.kt")!!)
    assertEquals(setOf("a.kt", "b.kt"), viewedAfterRead(marks, "t1", folder))
    Files.writeString(folder.resolve("a.kt"), "two\n")
    assertEquals(setOf("b.kt"), viewedAfterRead(marks, "t1", folder))
    // The mark is deleted, not hidden.
    assertEquals(setOf("b.kt"), marks.marks("t1").keys)
    Files.writeString(folder.resolve("a.kt"), "one\n")
    assertEquals(setOf("b.kt"), viewedAfterRead(marks, "t1", folder))
    // Marked again, and taken back.
    marks.mark("t1", "a.kt", fingerprint(folder, "a.kt")!!)
    assertEquals(setOf("b.kt", "a.kt"), viewedAfterRead(marks, "t1", folder))
    marks.unmark("t1", "b.kt")
    assertEquals(setOf("a.kt"), viewedAfterRead(marks, "t1", folder))
  }

  @Test
  fun `a deleted file can be viewed, and loses its tick when it is back`() = withTempHome { home ->
    val top = home.toRealPath()
    val folder = Files.createDirectories(top.resolve("work"))
    val marks = ViewedMarks(top.resolve("threads"))
    assertEquals("deleted", fingerprint(folder, "gone.kt"))
    assertEquals("deleted", fingerprint(folder, "no/such/folder/gone.kt"))
    marks.mark("t1", "gone.kt", fingerprint(folder, "gone.kt")!!)
    assertEquals(setOf("gone.kt"), viewedAfterRead(marks, "t1", folder))
    Files.writeString(folder.resolve("gone.kt"), "back\n")
    assertEquals(emptySet<String>(), viewedAfterRead(marks, "t1", folder))
    assertEquals(emptyMap<String, String>(), marks.marks("t1"))
  }

  @Test
  fun `a link is not followed, and a path that is no path has no fingerprint`() = withTempHome { home ->
    val top = home.toRealPath()
    val folder = Files.createDirectories(top.resolve("work"))
    val secret = Files.writeString(top.resolve("secret.txt"), "one\n")
    Files.createSymbolicLink(folder.resolve("link.txt"), secret)
    val first = fingerprint(folder, "link.txt")
    assertEquals("link $secret", first)
    // What the link leads to changes: the link is the same link.
    Files.writeString(secret, "two\n")
    assertEquals(first, fingerprint(folder, "link.txt"))
    Files.delete(folder.resolve("link.txt"))
    Files.createSymbolicLink(folder.resolve("link.txt"), top.resolve("other.txt"))
    assertNotEquals(first, fingerprint(folder, "link.txt"))
    // A file behind a folder that is a link is not read.
    Files.createSymbolicLink(folder.resolve("out"), top)
    assertNull(fingerprint(folder, "out/secret.txt"))
    // A folder is no file, and a path that leaves the folder is no path.
    Files.createDirectories(folder.resolve("dir"))
    assertNull(fingerprint(folder, "dir"))
    assertNull(fingerprint(folder, "../secret.txt"))
    assertNull(fingerprint(folder, ""))
    // Two files with the same bytes have the same fingerprint, and it is not the bytes.
    Files.writeString(folder.resolve("a"), "same\n")
    Files.writeString(folder.resolve("b"), "same\n")
    assertEquals(fingerprint(folder, "a"), fingerprint(folder, "b"))
    assertEquals(40, fingerprint(folder, "a")!!.length)
  }

  @Test
  fun `two threads in one folder do not share marks, and marks stay over a restart`() = withTempHome { home ->
    val top = home.toRealPath()
    val folder = Files.createDirectories(top.resolve("work"))
    Files.writeString(folder.resolve("a.kt"), "one\n")
    val marks = ViewedMarks(top.resolve("threads"))
    val before = marks.revision.value
    marks.mark("t1", "a.kt", fingerprint(folder, "a.kt")!!)
    assertEquals(before + 1, marks.revision.value)
    // The same mark again writes nothing.
    marks.mark("t1", "a.kt", fingerprint(folder, "a.kt")!!)
    marks.unmark("t1", "not-marked.kt")
    marks.keep("t1", setOf("a.kt", "other.kt"))
    assertEquals(before + 1, marks.revision.value)
    assertEquals(emptySet<String>(), viewedAfterRead(marks, "t2", folder))
    assertEquals(setOf("a.kt"), viewedAfterRead(ViewedMarks(top.resolve("threads")), "t1", folder))
    assertEquals(false, Files.exists(top.resolve("threads/t2")))
    // A file that cannot be read as marks is no marks.
    Files.writeString(top.resolve("threads/t1/viewed.json"), "not json")
    assertEquals(emptyMap<String, String>(), marks.marks("t1"))
  }

  @Test
  fun `a file that cannot be read keeps its mark and has no tick`() {
    val marks = mapOf("a" to "1", "b" to "2", "c" to "3")
    val now = mapOf("a" to "1", "b" to null, "c" to "9")
    assertEquals(setOf("a"), viewedNow(marks, now))
    assertEquals(setOf("c"), viewedStale(marks, now))
    assertEquals(emptySet<String>(), viewedNow(marks, emptyMap()))
    assertEquals(emptySet<String>(), viewedStale(marks, emptyMap()))
  }

  @Test
  fun `the line and the bar say how many of the listed files are viewed`() {
    assertEquals("0 of 18 viewed", viewedText(0, 18))
    assertEquals("1 of 18 viewed", viewedText(1, 18))
    assertEquals("18 of 18 viewed", viewedText(18, 18))
    assertEquals(0f, viewedShare(0, 18))
    assertEquals(1f / 9, viewedShare(2, 18))
    assertEquals(1f, viewedShare(18, 18))
    assertEquals(0f, viewedShare(0, 0))
    assertEquals(1f, viewedShare(3, 2))
  }
}
