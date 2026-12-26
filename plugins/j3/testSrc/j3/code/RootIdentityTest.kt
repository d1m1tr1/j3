package j3.code

import j3.form
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class RootIdentityTest {
  private fun root(tmp: Path, text: String = "package a\n"): Path {
    val root = Files.createDirectories(tmp.toRealPath().resolve("work/shop"))
    Files.createDirectories(root.resolve("store"))
    Files.writeString(root.resolve("store/a.go"), text)
    return root
  }

  private class Kept(val files: KeptRootFiles, val moved: MutableList<String>)

  private fun kept(root: Path, was: RootIdentity?): Kept {
    val moved = ArrayList<String>()
    return Kept(KeptRootFiles({ if (it == root.toString()) was else null }, DiskFiles, moved = { moved += it }), moved)
  }

  private fun read(kept: Kept, root: Path): String? = kept.files.reader(root.toString(), listOf("store/a.go"), IndexLimits()).read("store/a.go")

  @Test
  fun `a root is known by its real path and by what the system knows the folder by`(@TempDir tmp: Path) {
    val root = root(tmp)
    val was = rootIdentity(root)
    assertNotNull(was)
    assertEquals(root.form(), was!!.real)
    assertEquals(was, rootIdentity(root))
    assertTrue(sameRoot(root, was))
    // What nobody recorded is no root; nor is a link, a file, or nothing.
    assertFalse(sameRoot(root, null))
    assertNull(rootIdentity(Files.createSymbolicLink(root.resolveSibling("link"), root)))
    assertNull(rootIdentity(root.resolve("store/a.go")))
    assertNull(rootIdentity(root.resolve("none")))
    assertEquals("shop moved; reattach the project", rootMovedLine("/work/shop/"))
    assertEquals("shop moved; reattach the project", rootMovedLine("/work/shop"))
  }

  @Test
  fun `a root that is still the folder that was attached is listed and read`(@TempDir tmp: Path) {
    val root = root(tmp)
    val kept = kept(root, rootIdentity(root))
    assertEquals("package a\n", read(kept, root))
    assertEquals(listOf("store/a.go"), kept.files.list(root.toString()).files.map { it.relative })
    assertEquals(listOf("a.go"), kept.files.reader(root.toString(), emptyList(), IndexLimits()).list("store"))
    assertEquals(emptyList<String>(), kept.moved)
  }

  @Test
  fun `another folder put in the root's place is neither listed nor read`(@TempDir tmp: Path) {
    val root = root(tmp)
    val was = rootIdentity(root)
    val kept = kept(root, was)
    val reader = kept.files.reader(root.toString(), listOf("store/a.go"), IndexLimits())
    Files.move(root, root.resolveSibling("shop-was"))
    Files.createDirectories(root.resolve("store"))
    Files.writeString(root.resolve("store/a.go"), "package other\n")
    assertFalse(sameRoot(root, was))
    // By a reader made before the folder was replaced, and by one made after.
    assertNull(reader.read("store/a.go"))
    assertEquals(emptyList<String>(), reader.list("store"))
    assertNull(read(kept, root))
    val listing = kept.files.list(root.toString())
    assertEquals(emptyList<Listed>(), listing.files)
    // What was not looked at is not said to be gone.
    assertFalse(listing.complete)
    assertTrue(kept.moved.isNotEmpty() && kept.moved.all { it == root.toString() })
  }

  @Test
  fun `a replaced folder above the root leads to no reading`(@TempDir tmp: Path) {
    val root = root(tmp)
    val was = rootIdentity(root)
    val kept = kept(root, was)
    val work = root.parent
    // Another folder at the ancestor's name, with a root of the same name in it.
    Files.move(work, work.resolveSibling("work-was"))
    Files.createDirectories(root.resolve("store"))
    Files.writeString(root.resolve("store/a.go"), "package other\n")
    assertNull(read(kept, root))
    // A link at the ancestor's name that leads to the folder that was moved: the same folder, by another way.
    Files.walk(work).use { all -> all.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
    Files.createSymbolicLink(work, work.resolveSibling("work-was"))
    assertEquals("package a\n", Files.readString(root.resolve("store/a.go")))
    assertFalse(sameRoot(root, was))
    assertNull(read(kept, root))
    assertFalse(kept.files.list(root.toString()).complete)
    assertTrue(kept.moved.isNotEmpty())
  }

  @Test
  fun `a root nobody recorded is not read`(@TempDir tmp: Path) {
    val root = root(tmp)
    val kept = kept(root, null)
    assertNull(read(kept, root))
    assertEquals(emptyList<Listed>(), kept.files.list(root.toString()).files)
  }
}
