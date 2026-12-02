package j3.code

import j3.code.go.GO_LIB
import j3.code.go.GO_SHOP
import j3.code.go.GoParser
import j3.code.go.GoRules
import j3.code.go.LIB
import j3.code.go.SHOP
import j3.code.php.PhpParser
import j3.code.php.PhpRules
import j3.code.ts.TsParser
import j3.code.ts.TsRules
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UsagesTest {
  private val d = "$"

  private val goFiles = mapOf(
    "go.mod" to "module example.com/shop\n\ngo 1.23\n",
    "store/store.go" to "package store\n\ntype Store struct{}\n\nfunc (s *Store) Save(o int) error { return nil }\n\nfunc New() *Store { return &Store{} }\n\nconst Max = 3\n\nfunc helper() {}\n",
    "cache/cache.go" to "package cache\n\ntype Cache struct{}\n\nfunc (c *Cache) Save(o int) error { return nil }\n",
    "cmd/main.go" to "package main\n\nimport (\n\t\"example.com/shop/cache\"\n\t\"example.com/shop/store\"\n)\n\nfunc pick() interface{ Save(int) error } { return nil }\n\n" +
      "func main() {\n\tvar s store.Store\n\ts.Save(1)\n\tc := pick()\n\tc.Save(2)\n\tvar k cache.Cache\n\tk.Save(3)\n\tx := store.New()\n\tx.Save(store.Max)\n}\n",
  )

  private fun target(view: IndexView, files: Map<String, String>, file: String, at: String, on: String, parser: LanguageParser, rules: CrossFile, others: List<IndexView> = emptyList()): Target {
    val text = files.getValue(file)
    val found = resolve(listOf(view) + others, file, parser.parse(text, file), offsetOf(text, at, on), rules, IndexLimits())
    return (found as Resolution.Exact).target
  }

  private fun places(result: UsageResult, certain: Boolean): List<String> =
    result.groups.filter { it.certain == certain }.flatMap { group -> group.hits.map { "${it.relative}:${it.line}" } }

  @Test
  fun `certain, by name and left out`() {
    val view = indexOfTexts("/p", goFiles) { GoParser }
    val save = target(view, goFiles, "cmd/main.go", "s.Save(1)", "Save", GoParser, GoRules)
    assertEquals("store/store.go", save.relative)
    val result = usages(listOf(view), save)
    assertEquals(listOf("cmd/main.go:12", "cmd/main.go:18"), places(result, true), "a value of a call whose result is a named type is of that type")
    assertEquals(listOf("cmd/main.go:14"), places(result, false), "a value of a call whose result is no named type is not known: by name; the cache's own Save is left out")
    assertEquals(2, result.certain)
    assertEquals(1, result.byName)
    assertEquals(1, result.files)
    assertFalse(result.cut)
    assertEquals("Usages of Store.Save", usagesTitle(result))
    assertEquals("2 certain · 1 by name · 1 file", usagesHeader(result))
    assertNull(usagesCutLine(result))
    val hit = result.groups.first().hits.first()
    assertEquals("s.Save(1)", hit.text)
    assertEquals(2..5, hit.match)
    assertEquals(4, hit.column, "the column counts the tab before it")
    assertTrue(hit.certain)
    assertEquals(listOf(true, false), result.groups.map { it.certain }, "the certain ones first, then those by name")
    assertEquals(listOf(2, 1), result.groups.map { it.count })

    val helper = Target("/p", "store/store.go", view.named("helper").single().decl)
    val none = usages(listOf(view), helper)
    assertEquals(0, none.total)
    assertEquals("No usages of helper in this project", usagesEmptyLine(none))
    val max = usages(listOf(view), Target("/p", "store/store.go", view.named("Max").single().decl))
    assertEquals("1 certain · 0 by name · 1 file", usagesHeader(max))
    assertEquals("Usages of Max", usagesTitle(max))
  }

  @Test
  fun `a worktree's usages are the worktree's, and a sibling repository is searched`() {
    val shop = indexOfTexts(SHOP, GO_SHOP) { GoParser }
    val lib = indexOfTexts(LIB, GO_LIB) { GoParser }
    val changed = GO_SHOP.getValue("cmd/main.go").replace("libx.Hello()", "libx.Hello()\n    libx.Hello()")
    val own = indexOfTexts("/w/t1", GO_SHOP.filterKeys { !it.endsWith(".go") } + ("cmd/main.go" to changed)) { GoParser }
    val worktree = OverlayIndex("/w/t1", shop, own, shop.paths().filter { it != "cmd/main.go" }.toSet())
    val files = GO_SHOP + ("cmd/main.go" to changed)
    val texts: (String, String) -> String? = { root, path -> if (root == "/w/t1") files[path] else if (root == LIB) GO_LIB[path] else error("a line of $root was asked for") }

    val new = target(worktree, files, "cmd/main.go", "s := store.New()", "New", GoParser, GoRules, listOf(lib))
    assertEquals("/w/t1", new.root)
    val result = usages(listOf(worktree, lib), new, textOf = texts)
    assertTrue(result.total >= 3, "found ${result.total}")
    assertTrue(result.groups.all { it.root == "/w/t1" && it.hits.all { hit -> hit.root == "/w/t1" } }, "every hit is the worktree's")
    assertTrue("store/store_test.go" in result.groups.map { it.relative }, "a file shared with the main checkout is searched as the worktree's own")

    val hello = Target(LIB, "x/x.go", lib.named("Hello").single().decl)
    val across = usages(listOf(lib, worktree), hello, textOf = texts)
    assertEquals(listOf("/w/t1" to "cmd/main.go"), across.groups.map { it.root to it.relative })
    assertEquals(2, across.certain, "the worktree's own text is the one read: it calls Hello twice")
    assertEquals(0, usages(listOf(lib), hello).total, "a root that is not given is not searched")
  }

  @Test
  fun `the cut is said and the total is known`() {
    val body = StringBuilder("package main\n\nfunc used() {}\n\nfunc main() {\n")
    repeat(1_500) { body.append("\tused()\n") }
    body.append("}\n")
    val files = HashMap<String, String>()
    files["a/main.go"] = body.toString()
    for (i in 1..20) files["a/f$i.go"] = "package main\n\nfunc f$i() {\n" + "\tused()\n".repeat(32) + "}\n"
    val view = indexOfTexts("/p", files) { GoParser }
    val used = Target("/p", "a/main.go", view.named("used").single().decl)
    val result = usages(listOf(view), used)
    assertEquals(2_140, result.certain)
    assertEquals(500, result.shown)
    assertTrue(result.cut)
    assertEquals(21, result.files)
    assertEquals("Showing the first 500 of 2,140 usages · narrow it with the text search", usagesCutLine(result))
    assertEquals("2,140 certain · 0 by name · 21 files", usagesHeader(result))
    val first = result.groups.first()
    assertEquals("a/f1.go", first.relative)
    assertEquals(32, first.count)
    assertEquals("27 more in this file", moreInFile(first, 5))
    assertNull(moreInFile(first, 32))
    val last = result.groups.last()
    assertTrue(last.hits.size < last.count, "the file the cut falls in still says how many it has")
    val few = usages(listOf(view), used, limit = 10)
    assertEquals(10, few.shown)
    assertEquals(2_140, few.total)
    val bounded = usages(listOf(view), used, examined = 100)
    assertTrue(bounded.partial && bounded.total <= 100, "more uses than are looked at: said, not counted on")
  }

  @Test
  fun `nothing of a vendored folder, nothing generated`() {
    val shop = indexOfTexts(SHOP, GO_SHOP) { GoParser }
    val lib = indexOfTexts(LIB, GO_LIB) { GoParser }
    val doIt = target(shop, GO_SHOP, "cmd/main.go", "y.Do()", "Do", GoParser, GoRules, listOf(lib))
    assertEquals("vendor/github.com/x/y/y.go", doIt.relative)
    val result = usages(listOf(shop, lib), doIt)
    assertEquals(listOf("cmd/main.go"), result.groups.map { it.relative }, "the use in the project is found, none inside vendor")
    val save = target(shop, GO_SHOP, "cmd/main.go", "t.Save(o)", "Save", GoParser, GoRules, listOf(lib))
    val all = usages(listOf(shop, lib), save).groups.map { it.relative }
    assertTrue(all.none { vendoredPath(it) || it == "api/gen.go" })
  }

  @Test
  fun `a name brought under another name is a usage`() {
    val ts = mapOf(
      "m.ts" to "export default function main() {}\nexport function make() {}\nfunction inner() {}\nexport { inner as outer }\n",
      "index.ts" to "export { make as build } from './m'\n",
      "a.ts" to "import start, { make as create, outer } from './m'\nimport { build } from './index'\nstart()\ncreate()\nbuild()\nouter()\nfunction make() {}\nmake()\n",
    )
    val view = indexOfTexts("/p", ts) { TsParser }
    fun of(name: String): UsageResult = usages(listOf(view), Target("/p", "m.ts", view.named(name).single { it.relative == "m.ts" }.decl))
    assertEquals(listOf("a.ts:1", "a.ts:3"), places(of("main"), true))
    assertEquals(listOf("a.ts:1", "a.ts:1", "a.ts:2", "a.ts:4", "a.ts:5", "index.ts:1"), places(of("make"), true), "both names of an import are usages; another make of the file itself is not")
    assertEquals(listOf("a.ts:1", "a.ts:6", "m.ts:4"), places(of("inner"), true))

    val php = mapOf(
      "src/Repo.php" to "<?php\nnamespace App\\Store;\nclass Repo {\n  public ${d}rows;\n  static ${d}count;\n  function save() {}\n}\n",
      "a.php" to "<?php\nnamespace App;\nuse App\\Store\\Repo as R;\n${d}r = new R();\n${d}r->SAVE();\n${d}r->rows;\nR::${d}count;\n${d}other = new r();\n",
    )
    val phpView = indexOfTexts("/p", php) { PhpParser }
    fun phpOf(name: String): UsageResult = usages(listOf(phpView), Target("/p", "src/Repo.php", phpView.named(name).single().decl))
    assertEquals(listOf("a.php:3", "a.php:4", "a.php:7", "a.php:8"), places(phpOf("Repo"), true))
    assertEquals(listOf("a.php:5"), places(phpOf("save"), true), "a method in another case is the same method")
    assertEquals(listOf("a.php:6"), places(phpOf("rows"), true))
    assertEquals(listOf("a.php:7"), places(phpOf("count"), true))
  }

  @Test
  fun `a local name is searched in its own file only, and this is its class`() {
    val files = mapOf(
      "a.go" to "package a\n\nfunc f(n int) int {\n\tn = n + 1\n\treturn n\n}\n\nfunc g(n int) int { return n }\n",
      "b.go" to "package a\n\nfunc h(n int) int { return n }\n",
    )
    val view = indexOfTexts("/p", files) { GoParser }
    val n = view.file("a.go")!!.decls.first { it.name == "n" && it.kind == SymbolKind.PARAMETER }
    val result = usages(listOf(view), Target("/p", "a.go", n))
    assertEquals(listOf("a.go:4", "a.go:4", "a.go:5"), places(result, true))
    assertEquals("Usages of n", usagesTitle(result))

    val php = mapOf("a.php" to "<?php\nclass Box {\n  function a() { return ${d}this; }\n}\n${d}b = new Box();\n")
    val phpView = indexOfTexts("/p", php) { PhpParser }
    val self = phpView.file("a.php")!!.decls.first { it.name == "${d}this" }
    val ofThis = usages(listOf(phpView), Target("/p", "a.php", self))
    assertEquals("Usages of Box", usagesTitle(ofThis))
    assertEquals(listOf("a.php:5"), places(ofThis, true))
  }

  @Test
  fun `a long line is cut around the match, a file that changed since it was read is not shown`() {
    val long = "\tvalue := " + "1 + ".repeat(60) + "used() + " + "2 + ".repeat(100) + "3\n"
    val files = mapOf("a.go" to "package a\n\nfunc used() int { return 1 }\n\nfunc f() {\n$long\t_ = value\n\tused()\n}\n")
    val view = indexOfTexts("/p", files) { GoParser }
    val used = Target("/p", "a.go", view.named("used").single().decl)
    val result = usages(listOf(view), used)
    val hit = result.groups.single().hits.first()
    assertTrue(hit.text.length <= 200, "was ${hit.text.length}")
    assertEquals("used", hit.text.substring(hit.match.first, hit.match.last + 1))
    assertEquals(6, hit.line)
    assertEquals(long.indexOf("used()") + 1, hit.column)

    val moved = usages(listOf(view), used, textOf = { _, _ -> "package a\n\n// rewritten meanwhile\n" })
    assertEquals(0, moved.shown)
    assertEquals(0, moved.total)
    val gone = usages(listOf(view), used, textOf = { _, _ -> null })
    assertEquals(0, gone.shown)
  }

  @Test
  fun `usages of a common name in many files take time in proportion`() {
    fun project(count: Int): Map<String, String> {
      val files = HashMap<String, String>()
      files["go.mod"] = "module example.com/big\n"
      files["lib/lib.go"] = "package lib\n\ntype T struct{}\n\nfunc (t *T) Get() int { return 1 }\n\nfunc Make() *T { return &T{} }\n"
      for (i in 0 until count) {
        files["p$i/a.go"] = "package p$i\n\nimport \"example.com/big/lib\"\n\ntype Own$i struct{}\n\nfunc (o *Own$i) Get() int { return 2 }\n\n" +
          "func use$i() int {\n\tvar t lib.T\n\tx := lib.Make().Self()\n\treturn t.Get() + x.Get() + t.Get()\n}\n"
      }
      return files
    }
    fun measure(count: Int): Pair<Long, UsageResult> {
      val view = indexOfTexts("/p", project(count)) { GoParser }
      val get = Target("/p", "lib/lib.go", view.named("Get").single { it.relative == "lib/lib.go" }.decl)
      usages(listOf(view), get)
      val started = System.nanoTime()
      val result = usages(listOf(view), get)
      return (System.nanoTime() - started) / 1_000_000 to result
    }
    val (small, _) = measure(200)
    val (large, result) = measure(800)
    assertEquals(1_600, result.certain)
    assertEquals(800, result.byName)
    println("j3 nav usages speed: 800 files, 2,400 usages of one name among 801 declarations of it in $large ms (200 files: $small ms)")
    assertTrue(large <= 20_000, "took $large ms")
    assertTrue(large <= maxOf(400, small * 12), "four times the files took $large ms against $small ms")
  }

  @Test
  fun `a property made by a constructor's parameter and that parameter are two declarations`() {
    val files = mapOf("a.ts" to "class C {\n  constructor(public x: number) { console.log(x) }\n}\nconst c = new C(1)\nc.x\n")
    val view = indexOfTexts("/p", files) { TsParser }
    val decls = view.file("a.ts")!!.decls.filter { it.name == "x" }
    val field = decls.single { it.kind == SymbolKind.FIELD }
    val parameter = decls.single { it.kind == SymbolKind.PARAMETER }
    assertEquals(listOf("a.ts:5"), places(usages(listOf(view), Target("/p", "a.ts", field)), true))
    assertEquals(listOf("a.ts:2"), places(usages(listOf(view), Target("/p", "a.ts", parameter)), true))
  }

  @Test
  fun `more other names than are followed is said, and an import met by its package's own name is found`() {
    val files = HashMap<String, String>()
    files["m.ts"] = "export function f() {}\n"
    for (i in 1..230) files["a$i.ts"] = "import { f as alias$i } from './m'\nalias$i()\n"
    val view = indexOfTexts("/p", files) { TsParser }
    val result = usages(listOf(view), Target("/p", "m.ts", view.named("f").single().decl))
    assertTrue(result.partial, "some of the names it goes under were not followed: the counts are not the whole")
    assertTrue(result.certain >= 300, "found ${result.certain}")

    val go = mapOf(
      "go.mod" to "module example.com/p\n",
      "lib/lib.go" to "package special\n\nfunc F() {}\n",
      "main.go" to "package main\n\nimport \"example.com/p/lib\"\n\nfunc main() {\n\tspecial.F()\n\tspecial.F()\n}\n",
    )
    val goView = indexOfTexts("/p", go) { GoParser }
    val import = target(goView, go, "main.go", "special.F()", "special", GoParser, GoRules)
    assertEquals(SymbolKind.IMPORT, import.decl.kind)
    assertEquals(listOf("main.go:6", "main.go:7"), places(usages(listOf(goView), import), true))
  }

  @Test
  fun `what can no longer be read is not counted, and what can fills the list`() {
    val files = HashMap<String, String>()
    files["a/def.go"] = "package a\n\nfunc used() {}\n"
    for (i in 1..3) files["a/f$i.go"] = "package a\n\nfunc f$i() {\n" + "\tused()\n".repeat(300) + "}\n"
    val view = indexOfTexts("/p", files) { GoParser }
    val used = Target("/p", "a/def.go", view.named("used").single().decl)
    val none = usages(listOf(view), used, textOf = { _, _ -> null })
    assertEquals(0, none.total)
    assertEquals(0, none.shown)
    assertFalse(none.cut)
    val some = usages(listOf(view), used, textOf = { _, path -> if (path == "a/f1.go") null else files[path] })
    assertEquals(500, some.shown, "the files that can be read fill the list")
    assertEquals(600, some.total)
    assertTrue(some.cut)
    assertEquals(listOf("a/f2.go", "a/f3.go"), some.groups.map { it.relative })
  }

  @Test
  fun `a name passed on more often than is followed is never silently missed`() {
    val files = HashMap<String, String>()
    files["a0.ts"] = "export function f0() {}\n"
    for (i in 1..5) files["a$i.ts"] = "export { f${i - 1} as f$i } from './a${i - 1}'\n"
    files["a6.ts"] = "import { f5 as f6 } from './a5'\nf6()\n"
    // The files in an order that finds one name a round, whatever the index's own order is.
    val inner = indexOfTexts("/p", files) { TsParser }
    val backwards = object : IndexView by inner {
      override fun paths(): Collection<String> = inner.paths().sortedDescending()
    }
    val result = usages(listOf(backwards), Target("/p", "a0.ts", inner.named("f0").single().decl))
    assertTrue(result.partial || "a6.ts:2" in places(result, true), "neither found nor said: ${places(result, true)}")
  }
}
