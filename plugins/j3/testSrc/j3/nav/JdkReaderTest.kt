package j3.nav

import j3.code.IndexLimits
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class JdkReaderTest {
  @Test
  fun `only files of the root are read - never a link, a linked folder, a path that steps out, or a file over the cap`(@TempDir tmp: Path) {
    val base = tmp.toRealPath()
    val root = Files.createDirectories(base.resolve("p/store")).parent
    val outside = Files.createDirectories(base.resolve("outside"))
    Files.writeString(root.resolve("store/store.go"), "package store\n")
    Files.writeString(root.resolve("go.mod"), "module example.com/shop\n")
    Files.writeString(outside.resolve("secret.go"), "package secret\n")
    Files.writeString(root.resolve("big.go"), "x".repeat(2_000))
    Files.createSymbolicLink(root.resolve("link.go"), outside.resolve("secret.go"))
    Files.createSymbolicLink(root.resolve("linked"), outside)
    val reader = JdkReader(root, listOf("go.mod", "store/store.go", "store/go.mod"), IndexLimits(maxFileBytes = 1_000))
    assertEquals("package store\n", reader.read("store/store.go"))
    assertEquals("module example.com/shop\n", reader.read("go.mod"))
    // A link, a file behind a linked folder, a way up, a folder, nothing, and a file over the cap.
    for (path in listOf("link.go", "linked/secret.go", "../outside/secret.go", "store/../../outside/secret.go", "/etc/hosts", "store", "", "none.go", "big.go")) assertNull(reader.read(path), path)
    assertEquals(listOf("big.go", "go.mod", "link.go", "linked", "store"), reader.list(""))
    assertEquals(listOf("store.go"), reader.list("store"))
    assertEquals(emptyList<String>(), reader.list("linked"))
    assertEquals(emptyList<String>(), reader.list("../outside"))
    assertEquals(listOf("go.mod", "store/go.mod"), reader.find("go.mod"))
    // Codex: the root is replaced by a link to another folder in the moment after it was looked at: what was opened
    // is the folder it was, and after the reading its name leads elsewhere: nothing is given.
    val swapped = Files.createDirectories(base.resolve("r"))
    Files.writeString(swapped.resolve("go.mod"), "module mine\n")
    Files.writeString(outside.resolve("go.mod"), "module theirs\n")
    var swap = true
    val racing = JdkReader(swapped, emptyList(), afterOpen = {
      if (swap) {
        swap = false
        Files.move(swapped, base.resolve("r-moved"))
        Files.createSymbolicLink(swapped, outside)
      }
    })
    assertNull(racing.read("go.mod"))
    assertNull(racing.read("go.mod"))
    // A root that is itself a link is not read.
    val linkedRoot = Files.createSymbolicLink(base.resolve("q"), root)
    assertNull(JdkReader(linkedRoot, emptyList()).read("go.mod"))
  }
}
