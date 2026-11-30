package j3.code

import j3.code.go.GO_LIB
import j3.code.go.GO_SHOP
import j3.code.go.GoParser
import j3.code.go.LIB
import j3.code.go.SHOP
import j3.code.php.PhpParser
import j3.code.ts.TsParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SymbolSearchTest {
  private val d = "$"
  private val shop = indexOfTexts(SHOP, GO_SHOP + ("store/count.go" to "package store\n\nvar unsavedCount int\n\nfunc resave() {}\n")) { GoParser }
  private val lib = indexOfTexts(LIB, GO_LIB + ("x/save.go" to "package x\n\nfunc SaveAll() {}\n")) { GoParser }

  private fun names(found: List<Target>): List<String> = found.map { (it.decl.owner?.let { owner -> "$owner." } ?: "") + it.decl.name }

  @Test
  fun `symbols by query - a prefix before a part, the nearer first`() {
    val found = searchSymbols(listOf(shop, lib), "sav", from = "store/files.go")
    assertEquals(listOf("Store.Save", "Saver", "Saver.Save", "Cache.Save", "SaveAll", "unsavedCount", "resave"), names(found))
    assertEquals(LIB, found[4].root, "another root's names after the own root's of the same rank")
    assertEquals(listOf("Cache.Save", "Store.Save", "Saver", "Saver.Save"), names(searchSymbols(listOf(shop, lib), "sav", from = "cache/cache.go")).take(4))
    assertEquals(listOf("Store.Save", "Saver"), names(searchSymbols(listOf(shop, lib), "sav", limit = 2, from = "store/files.go")))
    assertEquals(emptyList<Target>(), searchSymbols(listOf(shop, lib), ""))
    assertEquals(emptyList<Target>(), searchSymbols(listOf(shop, lib), "  "))
    assertEquals(emptyList<Target>(), searchSymbols(listOf(shop, lib), "nosuchname"))
  }

  @Test
  fun `an exact name first, then a prefix, then humps, then a part`() {
    val files = mapOf(
      "a.ts" to "export function resolve() {}\nexport function resolveAlias() {}\nexport function parseResolved() {}\nexport class RouteAlias { resolve() {} }\n" +
        "export function unresolved() {}\nexport const RA_LIMIT = 1\nfunction local() { const resolveInner = 1 }\nexport default function () {}\nexport const api = { resolveDeep() {} }\n",
    )
    val view = indexOfTexts("/p", files) { TsParser }
    assertEquals(listOf("resolve", "RouteAlias.resolve", "resolveAlias", "parseResolved", "unresolved"), names(searchSymbols(listOf(view), "resolve")).filter { "Deep" !in it })
    assertEquals(listOf("resolveAlias", "RouteAlias"), names(searchSymbols(listOf(view), "RA")).filter { it != "RA_LIMIT" }, "humps: the starts of the name's words in their order")
    assertEquals("RA_LIMIT", names(searchSymbols(listOf(view), "RA")).first(), "a prefix comes before humps")
    assertEquals(listOf("resolveAlias"), names(searchSymbols(listOf(view), "resAl")))
    assertEquals(listOf("parseResolved"), names(searchSymbols(listOf(view), "pR")))
    assertTrue(names(searchSymbols(listOf(view), "resolveInner")).isEmpty(), "a local name is no symbol")
    assertTrue(searchSymbols(listOf(view), "default").isEmpty() && searchSymbols(listOf(view), "this").isEmpty() && searchSymbols(listOf(view), "{").isEmpty())
  }

  @Test
  fun `no fields, no PHP variables, nothing vendored, and a row as it is shown`() {
    val php = mapOf(
      "src/Repo.php" to "<?php\nnamespace App\\Store;\nclass Repo {\n  public ${d}saved;\n  const SAVE_LIMIT = 1;\n  function save() {}\n}\n${d}saver = new class { function saveAll() {} };\nfunction save_all() {}\n",
      "vendor/acme/lib/src/Saver.php" to "<?php\nnamespace Acme;\nclass Saver {}\n",
    )
    val view = indexOfTexts("/p/shop", php) { PhpParser }
    val found = searchSymbols(listOf(view), "sav")
    assertEquals(listOf("Repo.SAVE_LIMIT", "Repo.save", "save_all"), names(found))
    assertTrue(found.none { it.decl.kind == SymbolKind.FIELD || it.decl.name.startsWith(d) || vendoredPath(it.relative) })
    assertEquals(SymbolRow("func", "Repo.save", "shop", "src/Repo.php:6", found[1]), symbolRow(found[1]))
    assertEquals(SymbolRow("const", "Repo.SAVE_LIMIT", "shop", "src/Repo.php:5", found[0]), symbolRow(found[0]))
    assertEquals("src/Repo.php:6", placeOf(found[1]))
  }

  @Test
  fun `the hover line is the declaration's own first line and its place`() {
    val text = "package store\n\n// lookup finds a link.\n// It retries once.\nfunc (s *Store) lookup(id string) (*Link, error) {\n\treturn nil, nil\n}\n\ntype Store struct {\n}\n\nvar Wide = map[string]string{" +
      "\"k\": \"v\", ".repeat(40) + "}\n"
    val view = indexOfTexts("/p/shop", mapOf("store/store.go" to text)) { GoParser }
    assertEquals("func (s *Store) lookup(id string) (*Link, error) · store/store.go:5", hoverText(view.named("lookup").single()))
    assertEquals("type Store struct · store/store.go:9", hoverText(view.named("Store").single()))
    val wide = hoverText(view.named("Wide").single())
    assertTrue(wide.startsWith("var Wide = map[string]string{\"k\": \"v\", ") && wide.endsWith(" · store/store.go:12"), wide)
    assertEquals(200, wide.substringBefore(" · store/").length, "cut at 200 characters")
    assertEquals("func (s *Store) lookup(id string) (*Link, error) · shop › store/store.go:5", hoverText(view.named("lookup").single(), ownRoot = "/p/web"))
  }

  @Test
  fun `a search among many names takes time in proportion`() {
    fun view(count: Int): IndexView {
      val files = HashMap<String, String>()
      for (i in 0 until count) files["p${i % 50}/f$i.go"] = "package p\n\nfunc resolveThing$i() {}\n\nfunc OtherName$i() {}\n\ntype Resolver$i struct{}\n\nfunc (r *Resolver$i) Resolve() {}\n"
      return indexOfTexts("/p", files) { GoParser }
    }
    fun measure(count: Int): Long {
      val index = view(count)
      searchSymbols(listOf(index), "resol")
      val started = System.nanoTime()
      val found = searchSymbols(listOf(index), "resol")
      assertEquals(20, found.size)
      assertEquals(20, searchSymbols(listOf(index), "rT").size)
      return (System.nanoTime() - started) / 1_000_000
    }
    val small = measure(2_000)
    val large = measure(8_000)
    println("j3 nav symbols speed: two searches among 32,000 names in $large ms (among 8,000: $small ms)")
    assertTrue(large <= 5_000 && large <= maxOf(300, small * 12), "took $large ms against $small ms")
  }
}
