package j3.code

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RepoIndexTest {
  @Test
  fun `names of the file level are found, parameters and imports are not`() {
    val index = index(
      "/p",
      "a/a.go" to symbols(decl("Save", SymbolKind.METHOD, "Store", line = 5), decl("o", SymbolKind.PARAMETER, scope = 3..9),
                          decl("fmt", SymbolKind.IMPORT)),
      "b/b.go" to symbols(decl("Save", line = 2)),
    )
    assertEquals(listOf("a/a.go" to 5, "b/b.go" to 2), index.named("Save").map { it.relative to it.decl.line })
    assertTrue(index.named("Save").all { it.root == "/p" })
    assertEquals(emptyList<Target>(), index.named("o"))
    assertEquals(emptyList<Target>(), index.named("fmt"))
    assertEquals(setOf("a/a.go", "b/b.go"), index.paths().toSet())
    assertEquals(listOf("a/a.go"), index.inFolder("a").toList())
    assertEquals(emptyList<String>(), index.inFolder("").toList())
    assertNotNull(index.file("a/a.go"))
    assertNull(index.file("c.go"))
  }

  @Test
  fun `parsed files replace, dropped files leave`() {
    val first = index("/p", "a.go" to symbols(decl("A"), decl("Old")), "b.go" to symbols(decl("B")), "c.go" to symbols(decl("C")))
    val next = applyParsed(first, listOf(entry("a.go", symbols(decl("A", line = 9), decl("New"))), entry("d.go", symbols(decl("D")))), listOf("c.go"))
    assertEquals(listOf(9), next.named("A").map { it.decl.line })
    assertEquals(emptyList<Target>(), next.named("Old"))
    assertEquals(emptyList<Target>(), next.named("C"))
    assertEquals(1, next.named("New").size)
    assertEquals(1, next.named("B").size)
    assertEquals(1, next.named("D").size)
    assertEquals(setOf("a.go", "b.go", "d.go"), next.paths().toSet())
    assertEquals(listOf("a.go", "b.go", "d.go"), next.inFolder("").sorted())
    // The earlier index is a value: it still answers as before.
    assertEquals(1, first.named("Old").size)
    assertEquals(1, first.named("C").size)
    assertEquals(mapOf("a.go" to FileStamp(1, 1, null), "b.go" to FileStamp(1, 1, null), "d.go" to FileStamp(1, 1, null)), next.stamps())
  }

  @Test
  fun `a broken parse keeps the earlier names`() {
    val previous = entry("a.go", symbols(decl("A"), decl("B")))
    val broken = entry("a.go", symbols(decl("A", line = 2), broken = true))
    val soon = mergeBroken(previous, broken, now = 105_000, seenClean = 100_000)
    assertEquals(listOf("A" to 2, "B" to 1), soon.symbols.decls.map { it.name to it.line })
    assertTrue(soon.stale)
    val late = mergeBroken(previous, broken, now = 161_000, seenClean = 100_000)
    assertEquals(listOf("A"), late.symbols.decls.map { it.name })
    assertFalse(late.stale)
    val clean = mergeBroken(soon, entry("a.go", symbols(decl("A"))), now = 106_000, seenClean = 100_000)
    assertEquals(listOf("A"), clean.symbols.decls.map { it.name })
    assertFalse(clean.stale)
    assertEquals(listOf("A"), mergeBroken(null, broken, 105_000, null).symbols.decls.map { it.name })
    // A file that was never seen clean has nothing earlier worth keeping.
    assertEquals(listOf("A"), mergeBroken(previous, broken, 105_000, null).symbols.decls.map { it.name })
  }

  @Test
  fun `a vendored file is parsed only when asked for and only under a vendored folder`() {
    val parsed = ArrayList<String>()
    val parser = LanguageParser { text, name -> parsed += name; symbols(decl(text.trim())) }
    val files = mapOf("a.go" to "A", "vendor/x/y.go" to "Do", "src/z.go" to "Z", "vendor/x/big.go" to "x".repeat(6_000))
    val index = RepoIndex("/p", emptyMap(), false, MapReader(files)) { parser }
    assertEquals(emptyList<String>(), parsed)
    assertEquals(listOf("Do"), index.vendored("vendor/x/y.go")?.decls?.map { it.name })
    assertEquals(listOf("Do"), index.vendored("vendor/x/y.go")?.decls?.map { it.name })
    assertEquals(listOf("vendor/x/y.go"), parsed, "parsed once")
    assertNull(index.vendored("src/z.go"), "not a vendored folder")
    assertNull(index.vendored("vendor/x/none.go"))
    assertNull(index.vendored("vendor/x/big.go"), "over the line cap")
    assertNull(index.vendored("vendor/../a.go"))
    assertEquals(emptyList<Target>(), index.named("Do"), "by-name candidates never include vendored code")
    assertEquals("A", index.read("a.go"))
    assertNull(index.read("../a.go"))
    assertNull(index.read("/etc/passwd"))
    assertEquals(listOf("big.go", "y.go"), index.list("vendor/x"))
  }

  @Test
  fun `a configuration file is read each time, its text is not kept`() {
    var reads = 0
    val reader = object : RootReader {
      override fun read(relative: String): String? { reads++; return "module a" }
      override fun list(folder: String): List<String> = emptyList()
      override fun find(fileName: String): List<String> = emptyList()
    }
    val index = RepoIndex("/p", emptyMap(), false, reader)
    assertEquals("module a", index.read("go.mod"))
    assertEquals("module a", index.read("go.mod"))
    assertEquals(2, reads)
  }

  @Test
  fun `many folders at once take time in proportion to their number`() {
    val count = 40_000
    val parsed = (1..count).map { entry("d$it/a.go", symbols(decl("N$it"))) }
    val empty = RepoIndex("/p", emptyMap(), false)
    val built = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(8), org.junit.jupiter.api.function.ThrowingSupplier { applyParsed(empty, parsed, emptyList()) })
    assertEquals(count, built.paths().size)
    assertEquals(listOf("d7/a.go"), built.inFolder("d7").toList())
    val less = applyParsed(built, emptyList(), (1..count step 2).map { "d$it/a.go" })
    assertEquals(emptyList<String>(), less.inFolder("d7").toList())
    assertEquals(listOf("d8/a.go"), less.inFolder("d8").toList())
  }
}
