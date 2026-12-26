package j3.disk

import j3.changes.firstBytes
import j3.changes.linkPlace
import j3.changes.readInside
import j3.code.DiskFiles
import j3.code.IndexLimits
import j3.code.listDisk
import j3.code.rootIdentity
import j3.code.sameRoot
import j3.ui.files.identityAt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path

/** Makes the junction [link] to the folder [target]. Unlike a link it needs no right. */
internal fun junction(link: Path, target: Path): Path {
  val made = ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString()).redirectErrorStream(true).start()
  val said = made.inputStream.readAllBytes()
  assertEquals(0, made.waitFor(), String(said))
  return link
}

/** The folder of a project on Windows: known by what the disk calls it, listed and read inside its walls only. */
@EnabledOnOs(OS.WINDOWS)
class WindowsRootsTest {
  private fun root(tmp: Path): Path {
    val root = Files.createDirectories(tmp.toRealPath().resolve("work/shop"))
    Files.writeString(Files.createDirectories(root.resolve("store")).resolve("a.go"), "package a\n")
    val outside = Files.createDirectories(root.resolveSibling("outside"))
    Files.writeString(outside.resolve("secret.go"), "package secret\n")
    return root
  }

  @Test
  fun `a root has an identity, and another folder at its place has another one`(@TempDir tmp: Path) {
    val root = root(tmp)
    val was = rootIdentity(root)
    assertNotNull(was)
    assertTrue(sameRoot(root, was))
    Files.move(root, root.resolveSibling("away"))
    Files.createDirectories(root)
    assertFalse(sameRoot(root, was))
    assertNull(rootIdentity(junction(root.resolveSibling("lead"), root)))
  }

  @Test
  fun `a file of a root is read, and nothing behind a junction is listed or read`(@TempDir tmp: Path) {
    val root = root(tmp)
    junction(root.resolve("lead"), root.resolveSibling("outside"))
    assertEquals(listOf("store/a.go"), listDisk(root).files.map { it.relative })
    val reader = DiskFiles.reader(root.toString(), listOf("store/a.go", "lead/secret.go"), IndexLimits())
    assertEquals("package a\n", reader.read("store/a.go"))
    assertNull(reader.read("lead/secret.go"))
    assertEquals(listOf("a.go"), reader.list("store"))
    assertEquals(emptyList<String>(), reader.list("lead"))
    assertEquals("package a\n", String(readInside(root, "store/a.go", strict = true) { firstBytes(it, 100) }))
    assertThrows(NoSuchFileException::class.java) { readInside(root, "lead/secret.go") { firstBytes(it, 100) } }
    assertNull(linkPlace(root, "lead/secret.go"))
  }

  @Test
  fun `a file has an identity that another file at its place does not have`(@TempDir tmp: Path) {
    val file = root(tmp).resolve("store/a.go")
    val was = identityAt(file.toString())
    assertNotNull(was)
    assertEquals(was, identityAt(file.toString()))
    Files.move(file, file.resolveSibling("b.go"))
    Files.writeString(file, "package a\n")
    assertNotEquals(was, identityAt(file.toString()))
  }
}
