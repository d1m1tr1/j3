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

class ClickAnswersTest {
  private val d = "$"
  private val shop = indexOfTexts(SHOP, GO_SHOP) { GoParser }
  private val lib = indexOfTexts(LIB, GO_LIB) { GoParser }

  private fun go(file: String, at: String, on: String): Resolution {
    val text = GO_SHOP.getValue(file)
    return resolve(listOf(shop, lib), file, GoParser.parse(text, file), offsetOf(text, at, on), GoRules, IndexLimits())
  }

  private fun click(files: Map<String, String>, file: String, at: String, on: String, parser: LanguageParser, rules: CrossFile): Resolution {
    val view = indexOfTexts("/p", files) { parser }
    val text = files.getValue(file)
    return resolve(listOf(view), file, parser.parse(text, file), offsetOf(text, at, on), rules, IndexLimits())
  }

  @Test
  fun `why there is a list - by name, build variants, several declarations`() {
    val byName = go("cmd/main.go", "s.Save(o); err", "Save") as Resolution.Candidates
    assertEquals(ListReason.BY_NAME, listReason(byName))
    assertEquals("By name: Save · 3", listTitle(byName))
    assertEquals("found by name: the type is not known here", listFooter(byName))

    val variants = go("store/files.go", "return open() +", "open") as Resolution.Candidates
    assertEquals(ListReason.VARIANTS, listReason(variants))
    assertEquals("In other build variants: open · 2", listTitle(variants))
    assertNull(listFooter(variants))

    val twice = click(mapOf("a.php" to "<?php\nif (${d}x) { function f() {} } else { function f() {} }\nf(1);\n"), "a.php", "f(1)", "f", PhpParser, PhpRules) as Resolution.Candidates
    assertEquals(ListReason.DECLARATIONS, listReason(twice))
    assertEquals("Declarations of f · 2", listTitle(twice))
    assertNull(listFooter(twice))

    val phpByName = click(mapOf("a.php" to "<?php\nclass A { function m() {} }\nclass B { function m() {} }\n${d}x->m(1);\n"), "a.php", "m(1)", "m", PhpParser, PhpRules) as Resolution.Candidates
    assertEquals(ListReason.BY_NAME, listReason(phpByName))
    val tsByName = click(mapOf("a.ts" to "class A { m() {} }\nclass B { m() {} }\ndeclare const x: any\nx.m(1)\n"), "a.ts", "m(1)", "m", TsParser, TsRules) as Resolution.Candidates
    assertEquals(ListReason.BY_NAME, listReason(tsByName))
    val plain = click(mapOf("a/a.go" to "package a\n\nfunc F() {}\n", "b/b.go" to "package b\n\nfunc F() {}\n", "c/c.go" to "package c\n\nfunc g() { F() }\n"), "c/c.go", "F()", "F", GoParser, GoRules) as Resolution.Candidates
    assertEquals(ListReason.BY_NAME, listReason(plain), "a name found in no package of the file's is found by its name alone")

    val many = Resolution.Candidates("Get", byName.targets.take(2), 120)
    assertEquals("Declarations of Get · 120 · first 2", listTitle(many))
  }

  @Test
  fun `a row of the list, the vendored mark and the one-line answers`() {
    val save = (go("cmd/main.go", "t.Save(o)", "Save") as Resolution.Exact).target
    assertEquals(CandidateRow("func", "func (s *Store) Save(o Order) error", "store/store.go:5", null, false, save), candidateRow(save, SHOP))
    assertEquals(CandidateRow("func", "func (s *Store) Save(o Order) error", "store/store.go:5", "shop", false, save), candidateRow(save, "/w/elsewhere"))
    val vendored = (go("cmd/main.go", "y.Do()", "Do") as Resolution.Exact).target
    assertTrue(vendoredMark(vendored))
    assertTrue(candidateRow(vendored, SHOP).vendored)
    assertFalse(vendoredMark(save))
    assertEquals("fmt is defined outside the project", outsideLine("fmt"))
    assertEquals("Still indexing · 62%", stillIndexingLine(4_210, 6_800))
    assertEquals("Still indexing · 0%", stillIndexingLine(0, 0))
    assertEquals("Still indexing · 99%", stillIndexingLine(6_799, 6_800))
    assertEquals("Not found in this project", NOT_FOUND_LINE)
    assertEquals("Save is no longer in store.go", goneLine(save))
    assertEquals(listOf("0", "999", "1,000", "50,000", "1,234,567"), listOf(0, 999, 1_000, 50_000, 1_234_567).map { grouped(it) })
  }
}
