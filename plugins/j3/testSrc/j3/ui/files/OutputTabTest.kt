package j3.ui.files

import j3.sessions.OutputFollow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/** Show all: a background command's whole output in a tab that follows it (#79 Task 12). */
class OutputTabTest {
  @TempDir lateinit var temp: Path

  private fun file(): Path = Files.createDirectories(temp.resolve("-p").resolve("s-1").resolve("tasks")).resolve("b1.output")

  private fun feed(path: Path) = OutputFeed(OutputFollow(path.toString(), "b1", "s-1", keep = -1))

  @Test
  fun `the tab is named after the command, cut at 40, with output after it`() {
    assertEquals("npm run dev -- --port 5173 · output", outputTabName("npm run dev -- --port 5173"))
    assertEquals("./gradlew :plugins:j3:test --tests 'j3.… · output", outputTabName("./gradlew :plugins:j3:test --tests 'j3.ui.chat.*' --continue --console=plain"))
    assertEquals("a b · output", outputTabName("\n  a‮b\nsecond line"))
  }

  @Test
  fun `the tab appends what was added at each tick while the command lives`() {
    val path = file()
    Files.writeString(path, "one\n")
    val f = feed(path)
    assertEquals("one\n", f.next(ended = false)?.first)
    assertNull(f.next(ended = false))
    Files.writeString(path, "two\n", StandardOpenOption.APPEND)
    assertEquals("two\n", f.next(ended = false)?.first)
    assertFalse(f.done)
  }

  @Test
  fun `it follows the end while the caret is there, and stops following when the user moves up`() {
    assertTrue(followsEnd(caret = 10, length = 10))
    assertFalse(followsEnd(caret = 3, length = 10))
  }

  @Test
  fun `after the end it reads on to the end of the file in bounded steps, then stops`() {
    val path = file()
    Files.writeString(path, (1..200_000).joinToString("") { "line $it\n" })
    val f = feed(path)
    var text = StringBuilder()
    var ticks = 0
    while (!f.done) {
      f.next(ended = true)?.let { text.append(it.first) }
      ticks++
      check(ticks < 100)
    }
    assertTrue(ticks > 1, "bounded: $ticks ticks")
    assertEquals(200_000, text.lines().count { it.isNotEmpty() })
    assertNull(f.next(ended = true))
  }

  @Test
  fun `a file that was replaced starts the tab again`() {
    val path = file()
    Files.writeString(path, "a\nb\n")
    val f = feed(path)
    f.next(ended = false)
    // Another file in its place: another identity.
    Files.delete(path)
    Files.writeString(path, "x\n")
    val again = f.next(ended = false)!!
    assertTrue(again.second)
    assertEquals("x\n", again.first)
  }

  @Test
  fun `a Codex command's tab shows what is kept, under its head`() {
    assertEquals("Only the last part of the output is kept.", CODEX_KEPT_HEAD)
  }

  @Test
  fun `the last line with no line break comes once the command ended`() {
    val path = file()
    Files.writeString(path, "one\ndone")
    val f = feed(path)
    assertEquals("one\n", f.next(ended = false)?.first)
    assertEquals("done", f.next(ended = true)?.first)
    assertTrue(f.done)
  }

  @Test
  fun `a file that cannot be read after the end is not read again`() {
    val path = file()
    Files.writeString(path, "one\n")
    val f = feed(path)
    f.next(ended = false)
    Files.delete(path)
    f.next(ended = true)
    assertTrue(f.done)
  }

  @Test
  fun `while the command lives one tick reads at most 64 KB`() {
    val path = file()
    Files.writeString(path, (1..20_000).joinToString("") { "line $it\n" })
    val f = feed(path)
    assertTrue(f.next(ended = false)!!.first.length <= j3.sessions.TAIL_MAX_BYTES)
  }
}
