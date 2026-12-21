package j3.sessions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/** The reader of a command's output for its fold and its tab (#79 Call 11). */
class OutputFollowTest {
  @TempDir lateinit var temp: Path

  private fun file(task: String = "b1", session: String = "s-1"): Path =
    Files.createDirectories(temp.resolve("-p").resolve(session).resolve("tasks")).resolve("$task.output")

  private fun follow(path: Path, keep: Int = 6) = OutputFollow(path.toString(), path.fileName.toString().removeSuffix(".output"), "s-1", keep)

  @Test
  fun `a long file is read in bounded steps, its lines counted, its last six kept`() {
    val path = file()
    Files.writeString(path, (1..20_000).joinToString("") { "line $it\n" })
    val f = follow(path)
    var steps = 0
    while (!f.atEnd) {
      assertEquals(FollowRead.Read, f.step(maxBytes = 16 * 1024))
      steps++
    }
    assertTrue(steps > 5, "$steps steps")
    assertEquals(20_000L, f.lines)
    assertEquals((19_995..20_000).map { "line $it" }, f.tail.toList())
  }

  @Test
  fun `a character of UTF-8 cut by a step is read whole, and a part line waits for its end`() {
    val path = file()
    Files.writeString(path, "ab✓cd\nef")
    val f = follow(path)
    // Steps of 3 bytes cut the check mark (3 bytes) in two.
    while (!f.atEnd) f.step(maxBytes = 3)
    assertEquals(listOf("ab✓cd"), f.tail.toList())
    assertEquals("ef", f.partLine())
    Files.writeString(path, "gh\n", StandardOpenOption.APPEND)
    f.step()
    assertEquals(listOf("ab✓cd", "efgh"), f.tail.toList())
    assertEquals(2L, f.lines)
  }

  @Test
  fun `a file that shrank starts again and says so`() {
    val path = file()
    Files.writeString(path, "a\nb\nc\n")
    val f = follow(path)
    f.step()
    Files.writeString(path, "x\n")
    assertEquals(FollowRead.Restarted, f.step())
    assertEquals(listOf("x"), f.tail.toList())
    assertEquals(1L, f.lines)
  }

  @Test
  fun `a path that is not the task's file under a tasks folder, or a link, is not read`() {
    val path = file()
    Files.writeString(path, "a\n")
    assertEquals(FollowRead.Unreadable, OutputFollow(path.toString(), "other", "s-1").step())
    assertEquals(FollowRead.Unreadable, OutputFollow(path.toString(), "b1", "s-2").step())
    val outside = Files.writeString(temp.resolve("secret.txt"), "secret\n")
    val link = file("b2")
    Files.createSymbolicLink(link, outside)
    assertEquals(FollowRead.Unreadable, follow(link).step())
  }

  @Test
  fun `the terminal's colours are taken out of the lines`() {
    val path = file()
    Files.writeString(path, "\u001B[32mok\u001B[0m\r\n")
    val f = follow(path)
    f.step()
    assertEquals(listOf("ok"), f.tail.toList())
  }

  @Test
  fun `a reader that keeps all gives the whole output`() {
    val path = file()
    Files.writeString(path, "a\nb\n")
    val f = follow(path, keep = -1)
    f.step()
    assertEquals("a\nb\n", f.all.toString())
  }

  @Test
  fun `a line with no end is kept bounded, its first part shown`() {
    val path = file()
    Files.writeString(path, "x".repeat(PART_LINE_MAX * 4))
    val f = follow(path)
    while (!f.atEnd) f.step()
    assertTrue(f.partLine().length <= PART_LINE_MAX, "${f.partLine().length}")
    Files.writeString(path, "y\nz\n", StandardOpenOption.APPEND)
    f.step()
    assertEquals(2L, f.lines)
    assertEquals(PART_LINE_MAX, f.tail.first().length)
    assertEquals("z", f.tail.last())
  }

  @Test
  fun `a tasks folder that is a link to another session's is not read`() {
    val other = file("b1", "s-2")
    Files.writeString(other, "secret of s-2\n")
    val mine = temp.resolve("-p").resolve("s-1")
    Files.createDirectories(mine)
    Files.createSymbolicLink(mine.resolve("tasks"), other.parent)
    val f = OutputFollow(mine.resolve("tasks").resolve("b1.output").toString(), "b1", "s-1")
    assertEquals(FollowRead.Unreadable, f.step())
    assertEquals(TailRead.Unreadable, readTail(mine.resolve("tasks").resolve("b1.output").toString(), "b1", "s-1"))
  }

  @Test
  fun `a reader that keeps all loses nothing of a line longer than its bound`() {
    val path = file()
    val long = "x".repeat(100_000)
    Files.writeString(path, long + "\nend\n")
    val f = OutputFollow(path.toString(), "b1", "s-1", keep = -1, lineMax = 16 * 1024)
    while (!f.atEnd) f.step()
    assertEquals(long + "\nend\n", f.all.toString())
  }

  @Test
  fun `a project folder that is a link, or a second name of another task's file, is not read`() {
    val other = Files.createDirectories(temp.resolve("-q").resolve("s-1").resolve("tasks")).resolve("b1.output")
    Files.writeString(other, "secret of another project\n")
    // A project folder that is a link to another project's: the same session name, the same task.
    Files.createSymbolicLink(temp.resolve("-p"), temp.resolve("-q"))
    assertEquals(FollowRead.Unreadable, OutputFollow(temp.resolve("-p/s-1/tasks/b1.output").toString(), "b1", "s-1").step())
    // A hard link: the file has two names.
    val mine = Files.createDirectories(temp.resolve("-r").resolve("s-1").resolve("tasks")).resolve("b1.output")
    Files.createLink(mine, other)
    assertEquals(FollowRead.Unreadable, OutputFollow(mine.toString(), "b1", "s-1").step())
  }
}
