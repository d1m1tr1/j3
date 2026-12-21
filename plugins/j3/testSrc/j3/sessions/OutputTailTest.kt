package j3.sessions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

private const val SESSION = "s-1"
private const val TASK = "bii5195wh"

class OutputTailTest {
  @TempDir lateinit var temp: Path

  /** The folder `<project>/<session>/tasks` under [top], made. */
  private fun tasks(top: Path = temp, project: String = "p"): Path = Files.createDirectories(top.resolve(project).resolve(SESSION).resolve("tasks"))

  /** The output file of the task in [folder], with [text]. */
  private fun output(text: String, folder: Path = tasks()): Path = folder.resolve("$TASK.output").also { Files.writeString(it, text) }

  private fun read(file: Path, task: String = TASK, session: String? = SESSION) = readTail(file.toString(), task, session)

  private fun text(read: TailRead): String = (read as TailRead.Text).text

  @Test
  fun `a file of five lines gives them`() {
    val file = output("one\ntwo\n\nfour\nfive\n")
    assertEquals(TailRead.Text("one\ntwo\n\nfour\nfive"), read(file))
    // A last line with no line break is given too.
    assertEquals(TailRead.Text("one\ntwo"), read(output("one\ntwo")))
  }

  @Test
  fun `a file of 500 lines gives the last 200`() {
    val file = output((1..500).joinToString("") { "line $it\n" })
    val lines = text(read(file)).split("\n")
    assertEquals(TAIL_MAX_LINES, lines.size)
    assertEquals("line 301", lines.first())
    assertEquals("line 500", lines.last())
  }

  @Test
  fun `a file of 200 KB gives at most 64 KB, from the start of a line`() {
    // Each line is 1000 bytes with its line break, and starts with its number.
    val file = output((1..200).joinToString("") { "$it:".padEnd(999, 'x') + "\n" })
    val got = text(read(file))
    assertTrue(got.toByteArray().size <= TAIL_MAX_BYTES, "${got.length}")
    val lines = got.split("\n")
    assertEquals(65, lines.size)
    assertTrue(lines.all { it.length == 999 && it.substringBefore(':').toInt() in 136..200 }, lines.first().take(20))
    assertTrue(lines.last().startsWith("200:"))
  }

  @Test
  fun `a long end with no line break is given, cut at 64 KB`() {
    // Characters of three bytes: the 64 KB start at the last byte of a character.
    val file = output("€".repeat(30_000))
    val got = text(read(file))
    assertTrue(got.isNotEmpty() && got.all { it == '€' }, got.take(5))
    assertEquals(TAIL_MAX_BYTES - 1, got.toByteArray().size)
  }

  @Test
  fun `Codex on 0c0f53057f58 - a first line that starts exactly at the 64 KB is whole, and is given`() {
    val line = "a".repeat(TAIL_MAX_BYTES - 1)
    assertEquals(TailRead.Text(line), read(output("x\n$line\n")))
    // One byte longer, and the line starts before the 64 KB: it is a part line with no line after it.
    assertEquals(TailRead.Empty, read(output("x\na$line\n")))
  }

  @Test
  fun `a file with no text is empty, and a missing file cannot be read`() {
    assertEquals(TailRead.Empty, read(output("")))
    assertEquals(TailRead.Empty, read(output("\n\r\n\n")))
    assertEquals(TailRead.Unreadable, read(tasks(project = "q").resolve("$TASK.output")))
    // A folder at the name of the file is no file.
    val folder = tasks(project = "r")
    Files.createDirectories(folder.resolve("$TASK.output"))
    assertEquals(TailRead.Unreadable, read(folder.resolve("$TASK.output")))
  }

  @Test
  fun `a file that is a link to another file is not read`() {
    val secret = Files.writeString(temp.resolve("secret.txt"), "secret\n")
    val folder = tasks()
    val link = Files.createSymbolicLink(folder.resolve("$TASK.output"), secret)
    assertEquals(TailRead.Unreadable, read(link))
    // Nor a link to a file in the same folder.
    Files.delete(link)
    val beside = Files.writeString(folder.resolve("other.output"), "other\n")
    Files.createSymbolicLink(folder.resolve("$TASK.output"), beside)
    assertEquals(TailRead.Unreadable, read(link))
  }

  @Test
  fun `a tasks folder that is a link to a folder of another name is not read`() {
    val elsewhere = Files.createDirectories(temp.resolve("elsewhere"))
    Files.writeString(elsewhere.resolve("$TASK.output"), "secret\n")
    val session = Files.createDirectories(temp.resolve("p").resolve(SESSION))
    Files.createSymbolicLink(session.resolve("tasks"), elsewhere)
    assertEquals(TailRead.Unreadable, read(session.resolve("tasks").resolve("$TASK.output")))
  }

  @Test
  fun `a path through a linked parent folder is read when its real folder is named tasks`() {
    val real = Files.createDirectories(temp.resolve("real"))
    output("through a link\n", tasks(real))
    val alias = Files.createSymbolicLink(temp.resolve("alias"), real)
    assertEquals(TailRead.Text("through a link"), read(alias.resolve("p").resolve(SESSION).resolve("tasks").resolve("$TASK.output")))
    // The folder `tasks` as a link to a folder that is named `tasks` too, of the same session.
    val other = output("of another tasks folder\n", tasks(temp.resolve("x")))
    val session = Files.createDirectories(temp.resolve("linked").resolve(SESSION))
    Files.createSymbolicLink(session.resolve("tasks"), other.parent)
    assertEquals(TailRead.Text("of another tasks folder"), read(session.resolve("tasks").resolve("$TASK.output")))
  }

  @Test
  fun `another session, another file name and a relative path are not read`() {
    val file = output("text\n")
    assertEquals(TailRead.Text("text"), read(file))
    assertEquals(TailRead.Unreadable, read(file, session = "s-2"))
    assertEquals(TailRead.Unreadable, read(file, session = null))
    assertEquals(TailRead.Unreadable, read(file, task = "other"))
    val named = Files.writeString(file.parent.resolve("other.txt"), "text\n")
    assertEquals(TailRead.Unreadable, read(named))
    assertEquals(TailRead.Unreadable, readTail("p/$SESSION/tasks/$TASK.output", TASK, SESSION))
    assertEquals(TailRead.Unreadable, readTail(file.parent.toString() + "/../tasks/$TASK.output", TASK, SESSION))
    assertEquals(TailRead.Unreadable, readTail("", TASK, SESSION))
  }

  @Test
  fun `the output is cleaned of colour sequences and control characters`() {
    assertEquals("red\n\tx", cleanOutput("\u001B[31mred\u001B[0m\r\n\tx\u0007"))
    assertEquals("ab", cleanOutput("a\u001B[1;32;40mb\u001B[K"))
    assertEquals("plain text", cleanOutput("plain text"))
    // A colour with colons between its numbers.
    assertEquals("red", cleanOutput("\u001B[38:2::255:0:0mred\u001B[0m"))
    assertEquals(TailRead.Text("ok\tdone"), read(output("\u001B[32mok\u001B[0m\tdone\r\n")))
  }

  @Test
  fun `a second name of another session's file is not read`() {
    // Codex on 811c6b68800d: a hard link at this session's place. A file with two names is not read.
    val other = Files.createDirectories(temp.resolve("p").resolve("s-2").resolve("tasks")).resolve("$TASK.output")
    Files.writeString(other, "secret of s-2\n")
    val mine = tasks().resolve("$TASK.output")
    Files.createLink(mine, other)
    assertEquals(TailRead.Unreadable, read(mine))
  }
}
