package j3.changes

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.IOException
import java.nio.file.Files

class FolderReadsStrictTest {
  @Test
  fun `a strict read fails where folders cannot be opened one from the other, and reads where they can`() = withTempHome { temp ->
    val root = temp.toRealPath()
    Files.createDirectories(root.resolve("a"))
    Files.writeString(root.resolve("a/file.txt"), "text")
    fun text(strict: Boolean, secure: Boolean) = readInsideNow(root, "a/file.txt", strict, secure) { String(firstBytes(it, 100)) }
    assertEquals("text", text(strict = true, secure = true))
    assertEquals("text", text(strict = false, secure = true))
    // Without such folders the file is read by its path, which a link may lead away for a moment: not for a strict read.
    assertEquals("text", text(strict = false, secure = false))
    assertThrows(IOException::class.java) { text(strict = true, secure = false) }
    assertEquals("text", readInside(root, "a/file.txt", strict = true) { String(firstBytes(it, 100)) })
  }

  private fun fifo(at: java.nio.file.Path) {
    val made = ProcessBuilder("mkfifo", at.toString()).redirectErrorStream(true).start()
    org.junit.jupiter.api.Assertions.assertEquals(0, made.waitFor())
  }

  @Test
  fun `follow-up 2 - a FIFO is never opened, and one that takes a file's place at the open blocks nothing for long`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
    val dir = dir.toRealPath()
    fifo(dir.resolve("pipe.png"))
    val began = System.nanoTime()
    org.junit.jupiter.api.assertThrows<java.nio.file.NoSuchFileException> { readInside(dir, "pipe.png", strict = true) { it.size() } }
    org.junit.jupiter.api.Assertions.assertTrue((System.nanoTime() - began) / 1_000_000 < 2_000)
    // The file becomes a FIFO right before it is opened: the read gives up at its limit, and the reader is freed.
    java.nio.file.Files.write(dir.resolve("a.png"), byteArrayOf(1))
    org.junit.jupiter.api.assertThrows<java.io.IOException> {
      readInside(dir, "a.png", timeoutMs = 500, strict = true, beforeOpen = {
        java.nio.file.Files.delete(dir.resolve("a.png"))
        fifo(dir.resolve("a.png"))
      }) { it.size() }
    }
    val until = System.currentTimeMillis() + 5_000
    while (readersBusy() > 0 && System.currentTimeMillis() < until) Thread.sleep(50)
    org.junit.jupiter.api.Assertions.assertEquals(0, readersBusy(), "a reader stays stuck on the FIFO")
    org.junit.jupiter.api.Assertions.assertTrue(READERS_MAX in 1..16)
  }

  @Test
  fun `follow-up Codex - a caller that stops waiting frees the reader stuck on a FIFO too`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
    val dir = dir.toRealPath()
    java.nio.file.Files.write(dir.resolve("b.png"), byteArrayOf(1))
    val caller = Thread {
      try {
        readInside(dir, "b.png", timeoutMs = 60_000, strict = true, beforeOpen = {
          java.nio.file.Files.delete(dir.resolve("b.png"))
          fifo(dir.resolve("b.png"))
        }) { it.size() }
      }
      catch (_: Exception) {}
    }
    caller.start()
    Thread.sleep(800)
    caller.interrupt()
    caller.join(5_000)
    val until = System.currentTimeMillis() + 5_000
    while (readersBusy() > 0 && System.currentTimeMillis() < until) Thread.sleep(50)
    org.junit.jupiter.api.Assertions.assertEquals(0, readersBusy(), "a reader stays stuck after its caller stopped")
  }
}
