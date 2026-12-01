package j3.code.rust

import j3.code.U
import j3.code.indexOfTexts
import j3.code.runUsages
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Usages of the symbols the click table lands on: what is certain clicks back to the symbol, and no use that does is missed. */
class RustUsagesTest {
  private val main = "app/src/main.rs"
  private val cli = "app/src/cli.rs"
  private val lib = "crates/store/src/lib.rs"
  private val model = "crates/store/src/model.rs"
  private val repo = "crates/store/src/repo/mod.rs"
  private val cache = "crates/store/src/repo/cache.rs"
  private val util = "crates/store/src/util.rs"

  private val table = listOf(
    U(main, "let order = Order::new(1)", "Order", 10, 0),
    U(main, "let order = Order::new(1)", "new", 2, 0),
    U(main, "o.total()", "total", 1, 0),
    U(main, "cli::parse(MAX)", "parse", 1, 0),
    U(main, "cli::parse(MAX)", "MAX", 3, 0),
    U(main, "let mut repo = open(", "open", 4, 0),
    U(main, "item.price()", "price", 1, 1),
    U(main, "item.label()", "label", 1, 0),
    U(main, "greet();", "greet", 2, 0),
    U(main, "(s: &S)", "S", 1, 0),
    U(cli, "max * 2", "max", 1, 0),
    U(cli, "max + total", "max", 1, 0),
    U(lib, "util::touch(path)", "touch", 1, 0),
    U(lib, "log_store!(NAME)", "NAME", 1, 0),
    U(lib, "log_store!(NAME)", "log_store", 2, 0),
    U(model, "pub id: Id", "Id", 3, 0),
    U(model, "Vec<Item>", "Item", 5, 0),
    U(model, "self.items.len()", "items", 3, 0),
    U(model, "impl Priced for Item", "Priced", 2, 0),
    U(repo, "self.cache.remember(id)", "remember", 1, 0),
    U(repo, "self.cache.remember(id)", "cache", 2, 0),
    U(repo, "Closed { at: 1 }", "Closed", 1, 0),
    U(repo, "Closed { at: 1 }", "at", 1, 0),
    U(repo, "cache: cache::Cache", "Cache", 3, 0),
    U(repo, "-> model::Status", "Status", 2, 0),
    U(cache, "self.hits += 1", "hits", 1, 0),
    U(util, "super::first(None)", "first", 2, 0),
    U(util, "super::deep()", "deep", 1, 0),
    U(util, "self::local()", "local", 1, 0),
    U(util, "crate::util::first(Some(1))", "util", 2, 0),
  )

  @Test
  fun `the usages table`() {
    assertTrue(table.size >= 30, "at least 30 symbols")
    val shop = indexOfTexts(SHOP, RUST_SHOP) { RustParser }
    val other = indexOfTexts(LIB, RUST_LIB) { RustParser }
    runUsages("rust", listOf(shop, other), table, mapOf(SHOP to RUST_SHOP, LIB to RUST_LIB), RustParser, RustRules)
  }
}
