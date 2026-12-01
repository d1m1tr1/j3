package j3.code.rust

import j3.code.C
import j3.code.Click
import j3.code.E
import j3.code.IndexLimits
import j3.code.IndexView
import j3.code.N
import j3.code.O
import j3.code.OverlayIndex
import j3.code.Resolution
import j3.code.indexOfTexts
import j3.code.offsetOf
import j3.code.resolve
import j3.code.runClicks
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RustClicksTest {
  private val table = RUST_CLICKS

  private val shop = indexOfTexts(SHOP, RUST_SHOP) { RustParser }
  private val lib = indexOfTexts(LIB, RUST_LIB) { RustParser }

  private fun run(views: List<IndexView>, rows: List<Click>, files: Map<String, String>): Map<String, Int> =
    runClicks("rust", views, rows, files, RustParser, RustRules)

  @Test
  fun `the click table`() {
    assertTrue(table.size >= 40, "at least 40 rows")
    val counts = run(listOf(shop, lib), table, RUST_SHOP)
    assertEquals(0, counts["wrong"])
    assertTrue(RUST_SHOP.filterKeys { it.endsWith(".rs") }.all { !RustParser.parse(it.value, it.key).broken }, "every fixture file parses clean")
  }

  @Test
  fun `in a worktree the same clicks land in the worktree, and a changed file is the one seen`() {
    val changed = RUST_SHOP.getValue(MODEL).replace("impl Order {", "// Order's own functions.\nimpl Order {")
    val own = indexOfTexts("/w/t1", RUST_SHOP.filterKeys { !it.endsWith(".rs") } + (MODEL to changed)) { RustParser }
    val worktree = OverlayIndex("/w/t1", shop, own, shop.paths().filter { it != MODEL }.toSet())
    val files = RUST_SHOP + (MODEL to changed)
    val rows = listOf(
      Click(MAIN, "let order = Order::new(1)", "new", E(MODEL, "pub fn new(id: Id)", root = "/w/t1", line = 20)),
      Click(MAIN, "let mut repo = open(", "open", E(LIB_RS, "pub fn open(", root = "/w/t1")),
      Click(MAIN, "repo.save(order);", "save", C(2, CACHE)),
      Click(MAIN, "greet();", "greet", E("src/lib.rs", "pub fn greet()", root = LIB)),
    )
    run(listOf(worktree, lib), rows, files)
    val found = resolve(listOf(worktree, lib), MAIN, RustParser.parse(files.getValue(MAIN), MAIN),
                        offsetOf(files.getValue(MAIN), "repo.save(order);", "save"), RustRules, IndexLimits()) as Resolution.Candidates
    assertTrue(found.targets.all { it.root == "/w/t1" }, "no candidate is the main checkout's copy")
  }
}
