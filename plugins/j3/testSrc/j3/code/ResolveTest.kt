package j3.code

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ResolveTest {
  private val limits = IndexLimits()
  private val noRules = CrossFile { _, _, _, _ -> null }

  @Test
  fun `the word under an offset`() {
    val text = "func Save(o Order) // né \$x"
    assertEquals(5..8, wordAt(text, 5))
    assertEquals(5..8, wordAt(text, 8))
    assertEquals(5..8, wordAt(text, 9), "just after the word still names it")
    assertNull(wordAt(text, 18 + 1))
    assertEquals("né", text.substring(wordAt(text, text.indexOf("né"))!!.first, wordAt(text, text.indexOf("né"))!!.last + 1))
    assertNull(wordAt(text, -1))
    assertNull(wordAt(text, 999))
    assertNull(wordAt("", 0))
    val long = "a".repeat(450) + "b"
    assertNull(wordAt(long, 0), "a name too long to take whole is not taken in part")
    assertNull(wordAt(long, 300))
  }

  @Test
  fun `the use under an offset`() {
    val file = symbols(uses = listOf(Use("store", 10, null, false), Use("New", 16, "store", true)))
    assertEquals("store", useAt(file, 10)?.name)
    assertEquals("store", useAt(file, 14)?.name)
    assertEquals("store", useAt(file, 15)?.name, "the end of the name still names it")
    assertEquals("New", useAt(file, 16)?.name)
    assertEquals("New", useAt(file, 19)?.name)
    assertNull(useAt(file, 20))
    assertNull(useAt(file, 9))
  }

  @Test
  fun `a parameter wins over a file-level name inside its scope`() {
    val file = symbols(decl("x", SymbolKind.VARIABLE, start = 4), decl("x", SymbolKind.PARAMETER, start = 22, scope = 20..60))
    assertEquals(SymbolKind.PARAMETER, resolveLocal(file, Use("x", 40, null, false))?.kind)
    assertEquals(SymbolKind.VARIABLE, resolveLocal(file, Use("x", 70, null, false))?.kind)
    assertNull(resolveLocal(file, Use("y", 40, null, false)))
    assertNull(resolveLocal(file, Use("x", 40, "s", true)), "a member is never a local")
  }

  @Test
  fun `the inner scope wins, and the later of two in one scope`() {
    val file = symbols(
      decl("x", SymbolKind.VARIABLE, start = 12, scope = 12..90), decl("x", SymbolKind.VARIABLE, start = 30, scope = 30..50),
      decl("y", SymbolKind.VARIABLE, start = 14, scope = 10..90), decl("y", SymbolKind.VARIABLE, start = 40, scope = 10..90),
      decl("Save", SymbolKind.METHOD, owner = "Store", start = 2),
    )
    assertEquals(30, resolveLocal(file, Use("x", 45, null, false))?.start)
    assertEquals(12, resolveLocal(file, Use("x", 60, null, false))?.start)
    assertEquals(14, resolveLocal(file, Use("y", 20, null, false))?.start)
    assertEquals(40, resolveLocal(file, Use("y", 60, null, false))?.start)
    assertNull(resolveLocal(file, Use("Save", 60, null, false)), "a member of a type is not a plain name")
  }

  private fun targets(count: Int, name: String) = (1..count).map { Target("/p", "pkg$it/a.go", decl(name, line = it)) }

  @Test
  fun `one certain target is exact, two are a list`() {
    val main = symbols(decl("local", SymbolKind.VARIABLE, start = 3, scope = 0..50), lang = Lang.GO,
                       uses = listOf(Use("local", 20, null, false), Use("Save", 30, "s", true), Use("Get", 40, "s", true), Use("One", 60, null, false),
                                     Use("Lost", 70, null, false), Use("Far", 80, "fmt", true)))
    val other = symbols(decl("Save", SymbolKind.METHOD, "Store", line = 5), decl("One", line = 9))
    val cache = symbols(decl("Save", SymbolKind.METHOD, "Cache", line = 6))
    val view = index("/p", "cmd/main.go" to main, "store/store.go" to other, "cache/cache.go" to cache)
    val exactRule = CrossFile { views, _, _, use ->
      when (use.name) {
        "One" -> Resolution.Exact(views[0].named("One").single())
        "Get" -> Resolution.Candidates("Get", targets(120, "Get"), 120)
        "Far" -> Resolution.Outside("fmt")
        else -> null
      }
    }
    val local = resolve(listOf(view), "cmd/main.go", main, 20, exactRule, limits)
    assertEquals(Resolution.Exact(Target("/p", "cmd/main.go", main.decls[0])), local)
    val one = resolve(listOf(view), "cmd/main.go", main, 61, exactRule, limits)
    assertEquals("store/store.go", (one as Resolution.Exact).target.relative)

    val two = resolve(listOf(view), "cmd/main.go", main, 30, exactRule, limits) as Resolution.Candidates
    assertEquals(2, two.targets.size)
    assertEquals(2, two.total)
    assertEquals("2 possible definitions of Save", candidatesTitle(two))

    val many = resolve(listOf(view), "cmd/main.go", main, 40, exactRule, limits) as Resolution.Candidates
    assertEquals(50, many.targets.size)
    assertEquals(120, many.total)
    assertEquals("120 possible definitions of Get · first 50", candidatesTitle(many))

    assertEquals(Resolution.Outside("fmt"), resolve(listOf(view), "cmd/main.go", main, 80, exactRule, limits))
    assertEquals(Resolution.Nothing, resolve(listOf(view), "cmd/main.go", main, 70, exactRule, limits))
    assertEquals(Resolution.Nothing, resolve(listOf(view), "cmd/main.go", main, 55, exactRule, limits), "no name there")
  }

  @Test
  fun `by name alone is a list even of one, and a plain name never lists members`() {
    val main = symbols(uses = listOf(Use("One", 10, null, false), Use("Save", 20, null, false), Use("Save", 30, null, true)))
    val view = index("/p", "a.go" to main, "b/b.go" to symbols(decl("One"), decl("Save", SymbolKind.METHOD, "Store")))
    val one = resolve(listOf(view), "a.go", main, 10, noRules, limits) as Resolution.Candidates
    assertEquals(1, one.total)
    assertEquals("1 possible definition of One", candidatesTitle(one))
    assertEquals(Resolution.Nothing, resolve(listOf(view), "a.go", main, 20, noRules, limits))
    assertTrue(resolve(listOf(view), "a.go", main, 30, noRules, limits) is Resolution.Candidates)
  }

  @Test
  fun `by name stays inside the language`() {
    val main = symbols(lang = Lang.TS, uses = listOf(Use("save", 10, null, false)))
    val view = index("/p", "a.ts" to main, "b.go" to symbols(decl("save")), "c.js" to symbols(decl("save"), lang = Lang.JS),
                     "d.php" to symbols(decl("save"), lang = Lang.PHP))
    val found = resolve(listOf(view), "a.ts", main, 10, noRules, limits) as Resolution.Candidates
    assertEquals(listOf("c.js"), found.targets.map { it.relative })
  }

  @Test
  fun `a click on a declaring name is that declaration`() {
    val main = symbols(decl("Save", SymbolKind.METHOD, "Store", start = 10))
    val found = resolve(listOf(index("/p", "a.go" to main)), "a.go", main, 12, noRules, limits)
    assertEquals(Resolution.Exact(Target("/p", "a.go", main.decls[0])), found)
  }

  @Test
  fun `nearest package first`() {
    val targets = listOf("x/y.go", "a/b/d.go", "a/z.go", "a/b/e/f.go").map { Target("/p", it, decl("Save")) }
    assertEquals(listOf("a/b/d.go", "a/b/e/f.go", "a/z.go", "x/y.go"), nearestFirst("a/b/c.go", targets).map { it.relative })
    val mixed = listOf(Target("/q", "a/b/d.go", decl("Save")), Target("/p", "x/y.go", decl("Save")))
    assertEquals(listOf("/p", "/q"), nearestFirst("a/b/c.go", mixed, "/p").map { it.root }, "the file's own root before any other")
  }

  @Test
  fun `a moved declaration is found again, a deleted one is not`() {
    val target = Target("/p", "store.go", decl("Save", SymbolKind.METHOD, "Store", line = 12))
    val moved = symbols(decl("Save", SymbolKind.METHOD, "Cache", line = 3), decl("Save", SymbolKind.METHOD, "Store", line = 15))
    assertEquals(15, relocate(target, moved)?.decl?.line)
    assertEquals("/p", relocate(target, moved)?.root)
    assertNull(relocate(target, symbols(decl("Load", SymbolKind.METHOD, "Store"))))
    assertNull(relocate(target, symbols(decl("Save", SymbolKind.FUNCTION))))
    val twice = symbols(decl("Save", SymbolKind.METHOD, "Store", line = 2), decl("Save", SymbolKind.METHOD, "Store", line = 14))
    assertEquals(14, relocate(target, twice)?.decl?.line, "of two alike, the one nearest to where it was")
  }

  @Test
  fun `a local that is gone is not taken for another function's local of that name`() {
    val inF = Decl("x", SymbolKind.VARIABLE, null, 30, 3, 20..60, false, "x := load()")
    val inG = Decl("x", SymbolKind.VARIABLE, null, 90, 8, 80..120, false, "x := other()")
    val target = Target("/p", "a.go", inF)
    assertNull(relocate(target, symbols(inG)))
    val moved = inF.copy(start = 50, line = 5, scope = 40..80)
    assertEquals(5, relocate(target, symbols(inG, moved))?.decl?.line)
  }

  @Test
  fun `a rule's list keeps the rule's order`() {
    val main = symbols(uses = listOf(Use("Get", 10, "s", true)))
    val view = index("/p", "a/b/c.go" to main)
    val far = Target("/p", "x/y.go", decl("Get"))
    val near = Target("/p", "a/b/d.go", decl("Get"))
    val rule = CrossFile { _, _, _, _ -> Resolution.Candidates("Get", listOf(far, near, far), 3) }
    val found = resolve(listOf(view), "a/b/c.go", main, 10, rule, limits) as Resolution.Candidates
    assertEquals(listOf("x/y.go", "a/b/d.go"), found.targets.map { it.relative }, "the rule knows which is nearer; the same place is listed once")
    assertEquals(2, found.total)
    val none = CrossFile { _, _, _, _ -> Resolution.Candidates("Get", emptyList(), 0) }
    assertEquals(Resolution.Nothing, resolve(listOf(view), "a/b/c.go", main, 10, none, limits))
  }

  @Test
  fun `a local is the same one only inside the same function`() {
    fun local(start: Int, line: Int) = Decl("x", SymbolKind.VARIABLE, null, start, line, start..start + 30, false, "x := load()")
    val f = decl("f", start = 10, line = 2)
    val g = decl("g", start = 100, line = 9)
    val old = symbols(f, local(30, 3), g, local(120, 10))
    val target = Target("/p", "a.go", old.decls[1])
    // f lost its x; g's x reads the same and is still not it.
    assertNull(relocate(target, symbols(f, g, local(120, 10)), old))
    val shifted = symbols(decl("f", start = 20, line = 4), local(40, 5), decl("g", start = 110, line = 11), local(130, 12))
    assertEquals(5, relocate(target, shifted, old)?.decl?.line)
    assertNull(relocate(target, symbols(decl("renamed", start = 20, line = 4), local(40, 5)), old))
  }

  @Test
  fun `a local of a nameless function is not found again by guessing`() {
    fun local(start: Int, line: Int) = Decl("x", SymbolKind.VARIABLE, null, start, line, start..start + 30, false, "x := 1")
    val old = symbols(local(30, 3), local(120, 8))
    assertNull(relocate(Target("/p", "a.go", old.decls[0]), symbols(local(120, 8)), old))
  }

  @Test
  fun `a local of a nameless function after a named one is not found again by guessing`() {
    fun local(start: Int, line: Int) = Decl("x", SymbolKind.VARIABLE, null, start, line, start..start + 30, false, "x := 1")
    val marker = decl("marker", start = 10, line = 2)
    val a = decl("a", SymbolKind.VARIABLE, start = 40, line = 3)
    val b = decl("b", SymbolKind.VARIABLE, start = 100, line = 4)
    val old = symbols(marker, a, local(60, 3), b, local(120, 4))
    assertNull(relocate(Target("/p", "a.go", old.decls[2]), symbols(marker, b, local(120, 4)), old))
  }

  @Test
  fun `a use that asks for a kind of name is not answered by another kind`() {
    val file = symbols(decl("Order", SymbolKind.FUNCTION, start = 10, line = 2), decl("Order", SymbolKind.TYPE, start = 40, line = 5))
    assertEquals(5, resolveLocal(file, Use("Order", 90, null, false, SymbolKind.TYPE))?.line)
    assertEquals(2, resolveLocal(file, Use("Order", 90, null, false, SymbolKind.FUNCTION))?.line)
    assertNull(resolveLocal(file, Use("Order", 90, null, false, SymbolKind.CONSTANT)))
    val shape = symbols(decl("Shape", SymbolKind.INTERFACE, start = 10, line = 2))
    assertEquals(2, resolveLocal(shape, Use("Shape", 90, null, false, SymbolKind.TYPE))?.line)
    assertEquals(2, resolveLocal(shape, Use("Shape", 90, null, false))?.line)
  }
}
