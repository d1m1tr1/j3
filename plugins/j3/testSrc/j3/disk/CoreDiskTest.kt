package j3.disk

import j3.checkpoints.NativeFolders
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption.READ

/** [FolderContract] through the calls of Windows itself, and what only the real system can answer. */
@EnabledOnOs(OS.WINDOWS)
internal class CoreDiskTest : FolderContract() {
  @TempDir lateinit var folder: Path

  override val disk: WindowsDisk get() = CoreDisk.get()
  override val top: Path get() = folder.toRealPath()

  /** A junction: unlike a link it needs no right. */
  override fun lead(name: String, target: String) {
    val made = ProcessBuilder("cmd", "/c", "mklink", "/J", "$top\\$name", "$top\\$target").redirectErrorStream(true).start()
    made.inputStream.readAllBytes()
    assertEquals(0, made.waitFor())
  }

  @Test
  fun `the calls for the rest of j3 answer`() {
    val file = Files.writeString(top.resolve("a"), "a")
    assertThrows(java.io.IOException::class.java) { attributesOf(Path.of("b:none")) }
    assertTrue(openFolder(top).use { it is SecureDirectoryStream<*> })
    assertEquals(fileKeyOf(file), fileKeyOf(file, NOFOLLOW_LINKS))
    assertEquals(1, linksOf(file))
    Files.createLink(top.resolve("b"), file)
    assertEquals(2, linksOf(file))
    assertEquals(fileKeyOf(file), fileKeyOf(top.resolve("b")))
    val before = changedAt(file)!!
    val written = Files.getLastModifiedTime(file)
    Thread.sleep(50)
    Files.writeString(file, "b")
    Files.setLastModifiedTime(file, written)
    assertTrue(changedAt(file)!! > before)
    val ours = attributesOf(file)
    val theirs = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes::class.java)
    assertEquals(theirs.lastModifiedTime(), ours.lastModifiedTime())
    assertEquals(theirs.creationTime(), ours.creationTime())
    assertEquals(theirs.size(), ours.size())
  }

  @Test
  fun `a folder with many names, long and not of English, is listed whole`() {
    val names = (1..1500).map { "файл-$it-" + "x".repeat(60) }.toSet()
    names.forEach { Files.createFile(top.resolve(it)) }
    assertEquals(names, inTop { held -> held.map { it.fileName.toString() }.toSet() })
  }

  @Test
  fun `a path past 260 letters is opened`() {
    var deep = top
    repeat(8) { deep = Files.createDirectory(deep.resolve("d".repeat(60))) }
    Files.writeString(deep.resolve("a"), "deep")
    assertEquals(listOf("a"), openFolder(deep).use { all -> all.map { it.fileName.toString() } })
    assertNotNull(fileKeyOf(deep.resolve("a")))
  }

  @Test
  fun `a file that is only read, or read by somebody, is deleted and its name is free`() {
    val file = Files.writeString(top.resolve("a"), "a")
    file.toFile().setReadOnly()
    inTop { held ->
      held.newByteChannel(p("a"), setOf(READ)).use {
        held.deleteFile(p("a"))
        assertFalse(Files.exists(file))
        held.write("a", "new")
      }
      assertEquals("new", held.read("a"))
    }
  }

  @Test
  fun `the folders of j3 work through these calls`() {
    val key = fileKeyOf(top, NOFOLLOW_LINKS)!!
    assertTrue(NativeFolders.supported)
    NativeFolders.open(top, key)!!.use { it.makeFolder(emptyList(), "made", key) }
    assertTrue(Files.isDirectory(top.resolve("made")))
    assertEquals(NativeFolders.Renamed.DONE, NativeFolders.renameExclusive(top, key, "made", top, key, "Made"))
    assertEquals(listOf("Made"), top.toFile().list()!!.toList())
  }

  @Test
  fun `a link is made where Windows lets a program make one`() {
    folder("real")
    val key = keyOf(emptyList())
    ops {
      try {
        it.makeLink(emptyList(), "link", "./real", key)
      }
      catch (e: AccessDeniedException) {
        assertFalse(Files.exists(top.resolve("link"), NOFOLLOW_LINKS))
        assumeTrue(false, "no developer mode here: ${e.message}")
      }
      assertEquals(".\\real", it.readLink(emptyList(), "link", key))
    }
    assertTrue(Files.isDirectory(top.resolve("link")))
  }
}
