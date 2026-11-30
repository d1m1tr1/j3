package j3.code

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class OverlayTest {
  @Test
  fun `equal blobs clean in both are shared`() {
    val shared = sharedWithBase(
      base = mapOf("a.go" to "1f", "b.go" to "2a", "c.go" to "3c"), baseDirty = setOf("c.go"),
      own = mapOf("a.go" to "1f", "b.go" to "9d", "c.go" to "3c", "d.go" to "4e"), ownDirty = emptySet(),
    )
    assertEquals(setOf("a.go"), shared)
    assertEquals(emptySet<String>(), sharedWithBase(mapOf("a.go" to "1f"), emptySet(), mapOf("a.go" to "1f"), setOf("a.go")))
  }

  @Test
  fun `a worktree's target is in the worktree`() {
    val base = index("/p", "store.go" to symbols(decl("Save", line = 5)))
    val overlay = OverlayIndex("/w/t1", base, index("/w/t1"), setOf("store.go"))
    val found = overlay.named("Save")
    assertEquals(1, found.size)
    assertEquals("/w/t1", found[0].root)
    assertEquals("store.go", found[0].relative)
    assertNotNull(overlay.file("store.go"))
    assertEquals(setOf("store.go"), overlay.paths().toSet())
    assertEquals(listOf("store.go"), overlay.inFolder("").toList())
  }

  @Test
  fun `a file deleted in the worktree is not found through the base`() {
    val base = index("/p", "old.go" to symbols(decl("Old")), "store.go" to symbols(decl("Save")))
    val overlay = OverlayIndex("/w/t1", base, index("/w/t1"), setOf("store.go"))
    assertEquals(emptyList<Target>(), overlay.named("Old"))
    assertNull(overlay.file("old.go"))
    assertEquals(setOf("store.go"), overlay.paths().toSet())
  }

  @Test
  fun `a file changed in the worktree hides the base's`() {
    val base = index("/p", "a.go" to symbols(decl("A", line = 3)))
    val own = index("/w/t1", "a.go" to symbols(decl("A", line = 7)))
    // Even when the caller wrongly calls the file shared, the worktree's own copy is the one seen.
    for (shared in listOf(emptySet(), setOf("a.go"))) {
      val overlay = OverlayIndex("/w/t1", base, own, shared)
      assertEquals(listOf(7), overlay.named("A").map { it.decl.line })
      assertEquals(listOf("/w/t1"), overlay.named("A").map { it.root })
      assertEquals(7, overlay.file("a.go")?.decls?.single()?.line)
    }
  }

  @Test
  fun `the worktree reads its own folder, never the base's`() {
    val base = RepoIndex("/p", emptyMap(), false, MapReader(mapOf("go.mod" to "module base", "vendor/x/y.go" to "Y"))) { LanguageParser { _, _ -> symbols(decl("Y")) } }
    val own = RepoIndex("/w/t1", emptyMap(), false, MapReader(mapOf("go.mod" to "module own")))
    val overlay = OverlayIndex("/w/t1", base, own, emptySet())
    assertEquals("module own", overlay.read("go.mod"))
    assertEquals(listOf("go.mod"), overlay.find("go.mod"))
    assertNull(overlay.vendored("vendor/x/y.go"))
    assertEquals(emptyList<String>(), overlay.list("vendor/x"))
  }
}
