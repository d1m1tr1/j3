package j3.disk

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.nio.file.ClosedDirectoryStreamException
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE

/** [FolderContract] on a disk in memory, and what only such a disk can show. After each test nothing is left open. */
internal class WindowsFolderTest : FolderContract() {
  override val top: Path = Path.of("shop").toAbsolutePath()
  override val disk = MemoryDisk("$top")

  override fun lead(name: String, target: String) = with(disk) {
    root.entries[name] = node(folder = true).also {
      it.tag = 0xA0000003.toInt()
      it.leadsTo = root.at(target)
    }
  }

  @Test
  fun `what can be deleted is, also when something in the folder cannot`(): Unit = inTop { held ->
    folder("full")
    held.newDirectoryStream(p("full")).use { full ->
      for (name in listOf("a", "b", "c")) full.write(name, name)
    }
    disk.silent += with(disk) { root.at("full")!!.at("b")!!.id }
    val failure = assertThrows(IOException::class.java) { deleteIn(held, p("full")) }
    assertEquals(2, failure.suppressed.size)
    assertEquals(listOf("b"), held.newDirectoryStream(p("full")).use { full -> full.map { it.fileName.toString() } })
  }

  @AfterEach
  fun `nothing stays open`(): Unit = assertEquals(0, disk.held)

  @Test
  fun `a folder whose facts cannot be read is closed and refused`() {
    folder("a")
    disk.silent += with(disk) { root.at("a")!!.id }
    inTop { held ->
      assertThrows(IOException::class.java) { held.newDirectoryStream(p("a")) }
      assertThrows(IOException::class.java) { held.facts("a") }
      assertEquals(1, disk.held)
    }
  }

  @Test
  fun `a folder that was closed does nothing more`() {
    val held = WindowsFolder.open(disk, top)
    val names = held.iterator()
    held.close()
    held.close()
    assertFalse(names.hasNext())
    assertThrows(ClosedDirectoryStreamException::class.java) { held.facts("a") }
  }

  @Test
  fun `a file of a cloud drive is read, and not when another takes its name on the way`() {
    inTop { held ->
      held.write("cloud", "text")
      with(disk) { root.at("cloud")!!.tag = 0x9000001A.toInt() }
      assertTrue(held.facts("cloud").isRegularFile)
      assertEquals("text", held.read("cloud"))
      var opens = 0
      disk.beforeOpen = { if (++opens == 2) with(disk) { root.entries["cloud"] = node(folder = false) } }
      assertThrows(IOException::class.java) { held.newByteChannel(p("cloud"), setOf(READ)) }
    }
  }

  @Test
  fun `a disk without keys lets nothing be made`() {
    val key = keyOf(emptyList())
    disk.keys = false
    assertNull(factsOf(disk, top, follow = false).key)
    assertThrows(IOException::class.java) { WindowsFolderOps.open(disk, top, key!!) }
  }

  @Test
  fun `a link is made with the slashes of Windows and read as it was made`() {
    ops {
      it.makeLink(emptyList(), "link", "../a/b", keyOf(emptyList()))
      assertEquals("..\\a\\b", it.readLink(emptyList(), "link", keyOf(emptyList())))
      assertThrows(IOException::class.java) { it.setMode(emptyList(), "link", keyOf(emptyList()), 0x1ED, keyOf(listOf("link"))) }
    }
  }

  @Test
  fun `a file cannot be given rights when it is made`() {
    val rights = java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
    inTop { held -> assertThrows(UnsupportedOperationException::class.java) { held.newByteChannel(p("a"), setOf(CREATE_NEW, WRITE), rights) } }
  }
}
