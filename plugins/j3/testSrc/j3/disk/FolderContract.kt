package j3.disk

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFileAttributeView

/** What an open folder of Windows keeps to. It is asked of a disk in memory on every system, and of the real one on Windows. */
internal abstract class FolderContract {
  abstract val disk: WindowsDisk

  /** The empty folder that each test starts with. */
  abstract val top: Path

  /** Makes [name] in [top] a link or junction to the folder [target] of [top]. */
  abstract fun lead(name: String, target: String)

  protected fun <T> inTop(act: (SecureDirectoryStream<Path>) -> T): T = WindowsFolder.open(disk, top).use(act)
  protected fun p(name: String): Path = Path.of(name)

  protected fun SecureDirectoryStream<Path>.write(name: String, text: String) =
    newByteChannel(p(name), setOf(CREATE_NEW, WRITE)).use { it.write(ByteBuffer.wrap(text.toByteArray())) }

  protected fun SecureDirectoryStream<Path>.read(name: String): String = newByteChannel(p(name), setOf(READ)).use {
    val all = ByteBuffer.allocate(1000)
    while (it.read(all) >= 0) Unit
    String(all.array(), 0, all.position())
  }

  protected fun SecureDirectoryStream<Path>.facts(name: String): BasicFileAttributes = getFileAttributeView(p(name), BasicFileAttributeView::class.java).readAttributes()

  protected fun folder(name: String, parent: List<String> = emptyList()) = ops { it.makeFolder(parent, name, keyOf(parent)) }
  protected fun <T> ops(act: (WindowsFolderOps) -> T): T = WindowsFolderOps.open(disk, top, factsOf(disk, top, follow = false).key!!).use(act)
  protected fun keyOf(names: List<String>): Any? = factsOf(disk, names.fold(top) { at, name -> at.resolve(name) }, follow = false).key

  @Test
  fun `a file is made, read, added to, emptied and deleted`(): Unit = inTop { held ->
    held.write("a.txt", "one two three four")
    assertEquals("one two three four", held.read("a.txt"))
    held.newByteChannel(p("a.txt"), setOf(APPEND)).use { it.write(ByteBuffer.wrap(" five six seven".toByteArray())) }
    assertEquals("one two three four five six seven", held.read("a.txt"))
    assertEquals(33L, held.facts("a.txt").size())
    held.newByteChannel(p("a.txt"), setOf(WRITE, CREATE, TRUNCATE_EXISTING)).use { it.write(ByteBuffer.wrap("x".toByteArray())) }
    assertEquals("x", held.read("a.txt"))
    assertThrows(FileAlreadyExistsException::class.java) { held.write("A.TXT", "again") }
    held.deleteFile(p("a.txt"))
    assertThrows(NoSuchFileException::class.java) { held.facts("a.txt") }
  }

  @Test
  fun `a folder is listed once and without itself`() {
    folder("inner")
    inTop { held ->
      for (name in listOf("a", "b", "c", "d")) held.write(name, name)
      assertEquals(setOf("a", "b", "c", "d", "inner"), held.map { it.fileName.toString() }.toSet())
      assertThrows(IllegalStateException::class.java) { held.iterator() }
    }
    assertEquals(listOf(top.resolve("inner")), inTop { held -> held.filter { it.fileName.toString() == "inner" } })
  }

  @Test
  fun `each file has a key of its own and keeps it under another name`(): Unit = inTop { held ->
    held.write("a", "a")
    held.write("b", "a")
    val key = held.facts("a").fileKey()
    assertNotNull(key)
    assertNotEquals(key, held.facts("b").fileKey())
    held.move(p("a"), held, p("c"))
    assertEquals(key, held.facts("c").fileKey())
    assertEquals(key, factsOf(disk, top.resolve("c"), follow = false).key)
    held.newByteChannel(p("c"), setOf(READ)).use { assertEquals(key, fileKeyOf(it)) }
  }

  @Test
  fun `a move takes the place of a file, also in another open folder`() {
    folder("inner")
    inTop { held ->
      held.write("new", "new")
      held.newDirectoryStream(p("inner")).use { inner ->
        inner.write("file", "old")
        held.move(p("new"), inner, p("file"))
        assertEquals("new", inner.read("file"))
      }
      assertThrows(NoSuchFileException::class.java) { held.facts("new") }
    }
  }

  @Test
  fun `a file is no folder and a full folder stays`() {
    folder("inner")
    inTop { held ->
      held.write("file", "")
      assertThrows(IOException::class.java) { held.newDirectoryStream(p("file")) }
      assertThrows(IOException::class.java) { held.newByteChannel(p("inner"), setOf(READ)) }
      assertThrows(IOException::class.java) { held.deleteDirectory(p("file")) }
      assertThrows(IOException::class.java) { held.deleteFile(p("inner")) }
      held.newDirectoryStream(p("inner")).use { it.write("x", "") }
      assertThrows(DirectoryNotEmptyException::class.java) { held.deleteDirectory(p("inner")) }
      held.newDirectoryStream(p("inner")).use { it.deleteFile(p("x")) }
      held.deleteDirectory(p("inner"))
      assertThrows(NoSuchFileException::class.java) { held.facts("inner") }
    }
  }

  @Test
  fun `a link is seen as a link, never followed, and deleted without what it leads to`() {
    folder("real")
    inTop { held -> held.newDirectoryStream(p("real")).use { it.write("kept", "kept") } }
    lead("link", "real")
    inTop { held ->
      val seen = held.facts("link")
      assertTrue(seen.isSymbolicLink)
      assertFalse(seen.isDirectory)
      assertThrows(IOException::class.java) { held.newDirectoryStream(p("link")) }
      assertThrows(IOException::class.java) { held.newByteChannel(p("link"), setOf(READ)) }
      assertThrows(IOException::class.java) { held.newByteChannel(p("link"), setOf(WRITE, CREATE, TRUNCATE_EXISTING)) }
      assertThrows(IOException::class.java) { ops { it.makeFolder(listOf("link"), "made", keyOf(listOf("real"))) } }
      assertFalse(ops { it.isFolder(listOf("link"), keyOf(listOf("real"))) })
      held.deleteFile(p("link"))
      assertEquals("kept", held.newDirectoryStream(p("real")).use { it.read("kept") })
    }
  }

  @Test
  fun `a folder is deleted with what is in it, and a link in it as the link`() {
    folder("real")
    folder("full")
    folder("inner", listOf("full"))
    lead("link", "real")
    inTop { held ->
      held.newDirectoryStream(p("real")).use { it.write("kept", "kept") }
      held.newDirectoryStream(p("full")).use { full ->
        held.move(p("link"), full, p("link"))
        full.write("a", "a")
        full.newDirectoryStream(p("inner")).use { it.write("b", "b") }
      }
      deleteIn(held, p("full"))
      deleteIn(held, p("full"))
      assertEquals("kept", held.newDirectoryStream(p("real")).use { it.read("kept") })
    }
    assertEquals(listOf(top.resolve("real")), inTop { it.toList() })
  }

  @Test
  fun `a name is one entry of the folder`(): Unit = inTop { held ->
    for (name in listOf("..", ".", "a/b")) assertThrows(IOException::class.java, { held.newByteChannel(p(name), setOf(CREATE_NEW, WRITE)) }, name)
    // A stream of a file, which a list of the folder does not show; the JDK refuses this name itself on Windows.
    for (name in listOf("a:b", "a\\b", "..\\b", "")) assertThrows(IOException::class.java, { ops { it.makeFolder(emptyList(), name, keyOf(emptyList())) } }, name)
    for (name in listOf("CON", "nul.txt", "end.", "end ", "a?")) assertThrows(IOException::class.java, { ops { it.makeFolder(emptyList(), name, keyOf(emptyList())) } }, name)
    assertEquals(emptyList<Path>(), held.toList())
  }

  @Test
  fun `a folder is made only in the folder that is meant`() {
    folder("a")
    folder("b", listOf("a"))
    ops {
      assertTrue(it.isFolder(listOf("a", "b"), keyOf(listOf("a", "b"))))
      assertFalse(it.isFolder(listOf("a"), keyOf(listOf("a", "b"))))
      assertFalse(it.isFolder(listOf("a"), null))
      assertThrows(IOException::class.java) { it.makeFolder(listOf("a"), "c", keyOf(emptyList())) }
      assertThrows(FileAlreadyExistsException::class.java) { it.makeFolder(listOf("a"), "B", keyOf(listOf("a"))) }
    }
    assertThrows(IOException::class.java) { WindowsFolderOps.open(disk, top, keyOf(listOf("a"))!!) }
  }

  @Test
  fun `a rename refuses a taken name and changes the case of a name`() {
    inTop { held ->
      held.write("a", "a")
      held.write("b", "b")
    }
    val key = keyOf(emptyList())
    assertThrows(FileAlreadyExistsException::class.java) { WindowsFolderOps.renameExclusive(disk, top, key, "a", top, key, "B", null) }
    WindowsFolderOps.renameExclusive(disk, top, key, "a", top, key, "A", null)
    assertThrows(IOException::class.java) { WindowsFolderOps.renameExclusive(disk, top, key, "A", top, key, "aux", null) }
    assertThrows(IOException::class.java) { WindowsFolderOps.renameExclusive(disk, top, "another", "A", top, key, "c", null) }
    inTop { held ->
      assertEquals(setOf("A", "b"), held.map { it.fileName.toString() }.toSet())
      assertEquals("b", held.read("b"))
    }
  }

  @Test
  fun `the time of a file is set and read`(): Unit = inTop { held ->
    held.write("a", "a")
    val time = FileTime.fromMillis(1_700_000_000_123)
    held.getFileAttributeView(p("a"), BasicFileAttributeView::class.java).setTimes(time, null, null)
    assertEquals(time, held.facts("a").lastModifiedTime())
    assertNull(held.getFileAttributeView(p("a"), PosixFileAttributeView::class.java))
  }
}
