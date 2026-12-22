package j3.ui.panel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import java.nio.file.Files
import java.nio.file.Path

@DisabledOnOs(OS.WINDOWS)
class TerminalDropsTest {
  @Test
  fun `paths are quoted, a space stands after them, and Enter is never typed`() {
    val typed = shellPaths(listOf(Path.of("/a b"), Path.of("/it's"), Path.of("/;echo")))
    assertEquals("'/a b' '/it'\\''s' '/;echo' ", typed)
    assertFalse(typed!!.any { it == '\n' || it == '\r' })
  }

  @Test
  fun `a path that a terminal or a shell takes for something else is refused with the whole drop`() {
    val good = Path.of("/good")
    for (bad in listOf("/a\nrm", "/a\rrm", "/a\u001b[200~", "/a\u0003", "/a\u007f", "/a\u009b", "/a\\'b", "relative")) assertNull(shellPaths(listOf(good, Path.of(bad))), bad)
    assertNull(shellPaths(emptyList()))
  }

  @Test
  fun `an open quote or a backslash at the end of the line is seen`() {
    for (open in listOf("echo \"", "echo 'a", "echo \"it's", "echo \\", "echo `ls ", "echo \"a\\\"", "x='a'\"")) assertEquals(true, quoteOpen(open), open)
    for (closed in listOf("", "cat ", "echo \"a\" ", "echo 'a\\'", "echo it\\'s ", "echo \"it's\" ", "echo \\\\")) assertFalse(quoteOpen(closed), closed)
  }

  @Test
  fun `a shell reads back each path as one word, and runs nothing of it`() {
    val paths = listOf("/a b", "/it's", "/\$(touch x)", "/`id`", "/;echo no", "/* ?", "/~ #", "/\"q\"", "/-n", "/''", "/!!", "/旅").map(Path::of)
    for (shell in listOf("/bin/sh", "/bin/bash", "/bin/zsh").filter { Files.isExecutable(Path.of(it)) }) {
      val process = ProcessBuilder(shell, "-c", "printf '%s\\n' " + shellPaths(paths)).redirectErrorStream(true).start()
      assertEquals(paths.map { it.toString() }, process.inputStream.bufferedReader().readLines(), shell)
      process.waitFor()
    }
  }
}
