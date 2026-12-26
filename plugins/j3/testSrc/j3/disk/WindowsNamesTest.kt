package j3.disk

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.InvalidPathException
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.FileTime

/** The rules for names, and how j3 reads what Windows answers. */
class WindowsNamesTest {
  @Test
  fun `a name that Windows cannot hold is told`() {
    for (name in listOf("a", ".git", "con1", "COM", "console.txt", "naïve файл.txt", "a b", ".a.b")) assertNull(windowsNameProblem(name), name)
    for (name in listOf("", ".", "..", "CON", "con", "nul.txt", "Com1", "LPT9.log", "COM¹", "aux ", "NUL .txt", "CONIN$", "a:b", "a\\b", "a/b", "a*", "a\tb", "a.", "a ", "x".repeat(256))) {
      assertNotNull(windowsNameProblem(name), name)
    }
  }

  @Test
  fun `names are compared without their case on Windows only`() {
    assertTrue(sameName("ReadMe", "README", windows = true))
    assertFalse(sameName("ReadMe", "README", windows = false))
  }

  @Test
  fun `every way to the folder of git is known`() {
    for (name in listOf(".git", ".GIT", ".git.", ".git ", ".git. .", ".git::\$INDEX_ALLOCATION", "git~1", "GIT~2")) assertTrue(isGitName(name, windows = true), name)
    for (name in listOf(".gitignore", "git", ".github", "git~", "agit~1")) assertFalse(isGitName(name, windows = true), name)
    assertTrue(isGitName(".Git", windows = false))
    for (name in listOf(".git ", "git~1")) assertFalse(isGitName(name, windows = false), name)
  }

  @Test
  fun `a whole path is written for the core of the system`() {
    assertEquals("\\??\\C:\\a b", coreName("C:\\a b"))
    assertEquals("\\??\\C:\\a", coreName("\\\\?\\C:\\a"))
    assertEquals("\\??\\UNC\\server\\share\\a", coreName("\\\\server\\share\\a"))
    assertThrows(InvalidPathException::class.java) { coreName("\\\\.\\PhysicalDrive0") }
  }

  @Test
  fun `an answer of Windows becomes the exception the JDK has for it`() {
    assertTrue(windowsProblem(0xC0000034.toInt(), "a") is NoSuchFileException)
    assertTrue(windowsProblem(0xC0000022.toInt(), "a") is AccessDeniedException)
    assertTrue(windowsProblem(0xC00000D4.toInt(), "a") is AtomicMoveNotSupportedException)
    assertEquals("C:\\a: Windows answered 0xC0000001", windowsProblem(0xC0000001.toInt(), "\\??\\C:\\a").message)
  }

  @Test
  fun `a time of Windows is one of Java and back`() {
    assertEquals(FileTime.fromMillis(0), windowsTime(116_444_736_000_000_000))
    val time = FileTime.fromMillis(1_700_000_000_123)
    assertEquals(time, windowsTime(windowsTicks(time)))
    assertEquals("1601-01-01T00:00:00Z", windowsTime(0).toString())
  }

  @Test
  fun `a list of names is read to its end and never past it`() {
    fun entry(next: Int, name: String, length: Int = name.length * 2) =
      ByteBuffer.allocate(maxOf(next, 12 + name.length * 2)).order(ByteOrder.LITTLE_ENDIAN).putInt(next).putInt(0).putInt(length).put(name.toByteArray(Charsets.UTF_16LE)).array()
    assertEquals(listOf(".", "файл"), namesIn(entry(16, ".") + entry(0, "файл")))
    assertEquals(emptyList<String>(), namesIn(ByteArray(0)))
    assertThrows(IOException::class.java) { namesIn(entry(0, "a", length = 400)) }
    assertThrows(IOException::class.java) { namesIn(entry(0, "a", length = -2)) }
    assertThrows(IOException::class.java) { namesIn(entry(4, "a") + entry(0, "b")) }
  }

  @Test
  fun `a link and a junction say where they lead`() {
    fun reparse(tag: Int, place: String, shown: String, flags: Boolean): ByteArray {
      val a = place.toByteArray(Charsets.UTF_16LE)
      val b = shown.toByteArray(Charsets.UTF_16LE)
      val bytes = ByteBuffer.allocate(20 + a.size + b.size).order(ByteOrder.LITTLE_ENDIAN).putInt(tag).putInt(0)
        .putShort(0).putShort(a.size.toShort()).putShort(a.size.toShort()).putShort(b.size.toShort())
      if (flags) bytes.putInt(1)
      return bytes.put(a).put(b).array()
    }
    assertEquals("..\\a", linkIn(reparse(0xA000000C.toInt(), "..\\a", "..\\a", flags = true)))
    assertEquals("C:\\a", linkIn(reparse(0xA0000003.toInt(), "\\??\\C:\\a", "", flags = false)))
    assertThrows(IOException::class.java) { linkIn(reparse(0x9000001A.toInt(), "a", "a", flags = true)) }
    assertThrows(IOException::class.java) { linkIn(ByteArray(3)) }
    assertThrows(IOException::class.java) { linkIn(reparse(0xA000000C.toInt(), "abc", "abc", flags = true).copyOf(24)) }
  }
}
