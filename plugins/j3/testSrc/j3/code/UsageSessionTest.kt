package j3.code

import j3.code.go.GO_LIB
import j3.code.go.GO_SHOP
import j3.code.go.GoParser
import j3.code.go.GoRules
import j3.code.go.LIB
import j3.code.go.SHOP
import j3.code.php.PHP_ROOT
import j3.code.php.PHP_SHOP
import j3.code.php.PhpParser
import j3.code.php.PhpRules
import j3.code.ts.TS_ROOT
import j3.code.ts.TS_SHOP
import j3.code.ts.TsParser
import j3.code.ts.TsRules
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A view that counts what is asked of it. */
private class Counting(val inner: IndexView) : IndexView by inner {
  var folders = 0
  var files = 0

  override fun inFolder(folder: String): Collection<String> {
    folders++
    return inner.inFolder(folder)
  }

  override fun file(relative: String): FileSymbols? {
    files++
    return inner.file(relative)
  }

  override fun namedAnyCase(name: String): List<Target> = inner.namedAnyCase(name)
  override fun names(): Collection<String> = inner.names()
  override fun read(relative: String): String? = inner.read(relative)
  override fun list(folder: String): List<String> = inner.list(folder)
  override fun find(fileName: String): List<String> = inner.find(fileName)
  override fun vendored(relative: String): FileSymbols? = inner.vendored(relative)
}

/** The rules of a language held to what they keep from one use to the next in one search ([CrossFile.session]). */
class UsageSessionTest {
  /** One Go package of [count] files, each of which uses a method of a type of another package three times. */
  private fun onePackage(count: Int): Map<String, String> {
    val files = HashMap<String, String>()
    files["go.mod"] = "module example.com/big\n"
    files["lib/lib.go"] = "package lib\n\ntype T struct{}\n\nfunc (t *T) Get() int { return 1 }\n\nfunc Make() *T { return &T{} }\n"
    for (i in 0 until count) {
      files["app/f$i.go"] = "package app\n\nimport \"example.com/big/lib\"\n\ntype Own$i struct{}\n\nfunc (o *Own$i) Get() int { return 2 }\n\n" +
        "func use$i() int {\n\tvar t lib.T\n\tx := lib.Make().Self()\n\treturn t.Get() + x.Get() + t.Get() + helper${(i + 1) % count}() + common() + common()\n}\n\nfunc helper$i() int { return $i }\n"
    }
    files["app/common.go"] = "package app\n\nfunc common() int { return 0 }\n"
    return files
  }

  private fun get(view: IndexView): Target = Target("/p", "lib/lib.go", view.named("Get").single { it.relative == "lib/lib.go" }.decl)

  @Test
  fun `the files of a Go package are gathered once in a search, not once for every use`() {
    val count = 60
    val view = Counting(indexOfTexts("/p", onePackage(count)) { GoParser })
    val result = usages(listOf(view), get(view))
    assertEquals(2 * count, result.certain)
    assertEquals(count, result.byName)
    // Before, each of the 180 uses gathered the library's files anew.
    assertTrue(view.folders <= 8, "the folders were listed ${view.folders} times for ${3 * count} uses")
  }

  @Test
  fun `a module of TypeScript is found once for a file, not once for every use`() {
    val count = 40
    val uses = 10
    val files = HashMap<String, String>()
    files["tsconfig.json"] = "{ \"compilerOptions\": { \"baseUrl\": \".\", \"paths\": { \"@lib/*\": [\"lib/*\"] } } }"
    files["lib/make.ts"] = "export function make(): number { return 1 }\n"
    for (i in 0 until count) files["app/f$i.ts"] = "import { make } from '@lib/make'\n" + (0 until uses).joinToString("") { "export const v${i}_$it = make()\n" }
    val view = Counting(indexOfTexts("/p", files) { TsParser })
    val make = Target("/p", "lib/make.ts", view.named("make").single().decl)
    val result = usages(listOf(view), make)
    assertEquals(count * (uses + 1), result.certain, "each call and each import of it")
    // The search itself asks for each file once; finding the module asks a few times more for each file, not for each use.
    assertTrue(view.files <= count * 8, "files were asked for ${view.files} times for ${count * uses} uses in $count files")
  }

  @Test
  fun `usages in one large package take time in proportion to its files`() {
    // The rules as they were asked before there were sessions: a fresh context for every use.
    val fresh = CrossFile { views, from, symbols, use -> GoRules.targets(views, from, symbols, use) }
    fun measure(count: Int, rulesOf: (Lang) -> CrossFile?): Pair<Long, UsageResult> {
      val view = indexOfTexts("/p", onePackage(count)) { GoParser }
      // A name of the package itself: each use of it is answered from all the files of the package.
      val common = view.named("common").single()
      usages(listOf(view), common, rulesOf)
      val started = System.nanoTime()
      val result = usages(listOf(view), common, rulesOf)
      return (System.nanoTime() - started) / 1_000_000 to result
    }
    val (small, _) = measure(300, ::rulesFor)
    val (large, result) = measure(1_200, ::rulesFor)
    val (before, same) = measure(1_200) { fresh }
    assertEquals(2_400, result.certain)
    assertEquals(0, result.byName)
    assertEquals(same, result, "the same result with a session and without")
    println("j3 nav usages speed one package: 1,200 files of one package, 2,400 usages of a name of the package in $large ms (300 files: $small ms; a context for every use: $before ms)")
    assertTrue(large <= 20_000, "took $large ms")
    assertTrue(large <= maxOf(400, small * 12), "four times the files took $large ms against $small ms")
  }

  /** Every use of every file, asked of one session in the order a search asks, and of the rules themselves. */
  private fun sameAnswers(views: List<IndexView>, rules: CrossFile): Int {
    val session = rules.session()
    assertNotSame(rules, session, "the rules keep nothing themselves: a session is another object")
    var asked = 0
    for (view in views) {
      val around = listOf(view) + views.filter { it !== view }
      for (path in view.paths().sorted()) {
        val symbols = view.file(path) ?: continue
        for (use in symbols.uses) {
          val plain = rules.targets(around, path, symbols, use)
          assertEquals(plain, session.targets(around, path, symbols, use), "$path at ${use.start} (${use.name})")
          asked++
        }
        // And once more backwards: what an earlier use left behind changes no later answer.
        for (use in symbols.uses.asReversed()) assertEquals(rules.targets(around, path, symbols, use), session.targets(around, path, symbols, use), "$path at ${use.start} (${use.name}), backwards")
      }
    }
    return asked
  }

  @Test
  fun `a session answers every use of the fixtures as the rules do`() {
    val go = sameAnswers(listOf(indexOfTexts(SHOP, GO_SHOP) { GoParser }, indexOfTexts(LIB, GO_LIB) { GoParser }), GoRules)
    val php = sameAnswers(listOf(indexOfTexts(PHP_ROOT, PHP_SHOP) { PhpParser }), PhpRules)
    val ts = sameAnswers(listOf(indexOfTexts(TS_ROOT, TS_SHOP) { TsParser }), TsRules)
    println("j3 nav sessions: $go uses of Go, $php of PHP, $ts of TypeScript and JavaScript answered as without a session")
    assertTrue(go > 100 && php > 100 && ts > 100)
  }
}
