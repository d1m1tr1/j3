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
}
