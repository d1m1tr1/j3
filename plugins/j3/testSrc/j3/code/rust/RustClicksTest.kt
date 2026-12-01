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

private const val MAIN = "app/src/main.rs"
private const val CLI = "app/src/cli.rs"
private const val LIB_RS = "crates/store/src/lib.rs"
private const val MODEL = "crates/store/src/model.rs"
private const val REPO = "crates/store/src/repo/mod.rs"
private const val CACHE = "crates/store/src/repo/cache.rs"
private const val UTIL = "crates/store/src/util.rs"

class RustClicksTest {
  private val table = listOf(
    // app/src/main.rs: another package of the workspace, an outside crate, a sibling root by path
    Click(MAIN, "let mut repo = open(", "open", E(LIB_RS, "pub fn open(")),
    Click(MAIN, "let order = Order::new(1)", "Order", E(MODEL, "pub struct Order")),
    Click(MAIN, "let order = Order::new(1)", "new", E(MODEL, "pub fn new(id: Id)")),
    Click(MAIN, "repo.save(order);", "save", C(2, CACHE)),
    Click(MAIN, "repo.save(order);", "order", E(MAIN, "let order = Order::new(1)")),
    Click(MAIN, "repo.save(order);", "repo", E(MAIN, "let mut repo = open(")),
    Click(MAIN, "o.total()", "total", E(MODEL, "pub fn total(")),
    Click(MAIN, "o.total()", "o", E(MAIN, "let o: Order")),
    Click(MAIN, "println!(\"{}\", o.total", "println", O("println")),
    Click(MAIN, "cli::parse(MAX)", "parse", E(CLI, "pub fn parse(")),
    Click(MAIN, "cli::parse(MAX)", "cli", E(MAIN, "mod cli;")),
    Click(MAIN, "cli::parse(MAX)", "MAX", E(LIB_RS, "pub const MAX")),
    Click(MAIN, "shop_store::LineItem { name", "LineItem", E(MODEL, "pub struct Item")),
    Click(MAIN, "LineItem { name: String", "name", E(MODEL, "pub name: String")),
    Click(MAIN, "String::new() }", "String", O("String")),
    Click(MAIN, "item.price()", "price", E(MODEL, "fn price(&self) -> u64 {")),
    Click(MAIN, "item.label()", "label", E(MODEL, "fn label(&self) -> String {")),
    Click(MAIN, "shop_store::log_store!(n)", "log_store", E(LIB_RS, "macro_rules! log_store")),
    Click(MAIN, "unknown.save()", "save", C(2, CACHE)),
    Click(MAIN, "greet();", "greet", E("src/lib.rs", "pub fn greet()", root = LIB)),
    Click(MAIN, "use lib::greet", "greet", E("src/lib.rs", "pub fn greet()", root = LIB)),
    Click(MAIN, "\"repo.save(order)\"", "save", N),
    Click(MAIN, "// main opens the Repo", "Repo", N),
    Click(MAIN, "fmt::format(", "format", O("std")),
    Click(MAIN, "use serde::Serialize", "Serialize", O("serde")),
    Click(MAIN, "fn shout<S: Serialize>", "Serialize", O("serde")),
    Click(MAIN, "(s: &S)", "S", E(MAIN, "fn shout<S: Serialize>")),
    Click(MAIN, "fn make() -> shop_store::Repo", "Repo", E(REPO, "pub struct Repo")),
    Click(MAIN, "use shop_store::model::Priced", "Priced", E(MODEL, "pub trait Priced")),
    Click(MAIN, "use shop_store::model::Priced", "model", E(LIB_RS, "pub mod model;")),
    Click(MAIN, "let _ = s;\n", "s", E(MAIN, "fn shout<")),
    Click(MAIN, "format_args!(", "format_args", O("format_args")),
    // app/src/cli.rs: super, shadowing, a block's own let
    Click(CLI, "use super::make", "make", E(MAIN, "fn make()")),
    Click(CLI, "let r = make()", "make", E(MAIN, "fn make()")),
    Click(CLI, "max + 1", "max", E(CLI, "pub fn parse(max: usize)")),
    Click(CLI, "max * 2", "max", E(CLI, "let max = 10;")),
    Click(CLI, "max + total", "max", E(CLI, "let max = max + 1;")),
    Click(CLI, "max + total", "total", E(CLI, "let total = {")),
    Click(CLI, "r.len()", "len", C(1, REPO)),
    // crates/store/src/lib.rs: re-exports, a macro, a test module that takes the crate's names by a glob
    Click(LIB_RS, "pub use model::{Order", "Order", E(MODEL, "pub struct Order")),
    Click(LIB_RS, "pub use model::{Order", "model", E(LIB_RS, "pub mod model;")),
    Click(LIB_RS, "Item as LineItem", "Item", E(MODEL, "pub struct Item")),
    Click(LIB_RS, "pub use repo::Repo", "Repo", E(REPO, "pub struct Repo")),
    Click(LIB_RS, "let repo = Repo::new(path)", "new", E(REPO, "pub fn new(path: &str) -> Repo")),
    Click(LIB_RS, "let repo = Repo::new(path)", "path", E(LIB_RS, "pub fn open(path")),
    Click(LIB_RS, "util::touch(path)", "touch", E(UTIL, "pub(crate) fn touch(")),
    Click(LIB_RS, "log_store!(NAME)", "log_store", E(LIB_RS, "macro_rules! log_store")),
    Click(LIB_RS, "log_store!(NAME)", "NAME", E(LIB_RS, "pub static NAME")),
    Click(LIB_RS, "let r = open(\"x\")", "open", E(LIB_RS, "pub fn open(")),
    Click(LIB_RS, "assert_eq!(r.len(), MAX", "len", C(1, REPO)),
    Click(LIB_RS, "MAX - 3", "MAX", E(LIB_RS, "pub const MAX")),
    Click(LIB_RS, "assert_eq!", "assert_eq", O("assert_eq")),
    Click(LIB_RS, "-> Repo {", "Repo", E(REPO, "pub struct Repo")),
    // crates/store/src/model.rs: fields, Self, a closure, a trait's default and its implementation
    Click(MODEL, "use crate::Id", "Id", E(LIB_RS, "pub type Id")),
    Click(MODEL, "pub id: Id", "Id", E(LIB_RS, "pub type Id")),
    Click(MODEL, "Vec<Item>", "Item", E(MODEL, "pub struct Item")),
    Click(MODEL, "Vec<Item>", "Vec", O("Vec")),
    Click(MODEL, "Order { id, items: Vec::new() }", "items", E(MODEL, "pub items: Vec<Item>")),
    Click(MODEL, "Order { id, items", "id", E(MODEL, "pub fn new(id: Id)")),
    Click(MODEL, "self.items.len()", "items", E(MODEL, "pub items:")),
    Click(MODEL, "self.items.len()", "self", E(MODEL, "pub fn total(&self)")),
    Click(MODEL, "-> Self {", "Self", E(MODEL, "pub struct Order")),
    Click(MODEL, "i.name.len() > 0", "i", E(MODEL, "let found = self.items.iter().find(|i|")),
    Click(MODEL, "i.name.len() > 0", "name", C(1, MODEL)),
    Click(MODEL, "        found\n", "found", E(MODEL, "let found =")),
    Click(MODEL, "format!(\"{}\", self.price())", "price", C(2, MODEL)),
    Click(MODEL, "self.name.len() as u64", "name", E(MODEL, "pub name: String")),
    Click(MODEL, "impl Priced for Item", "Priced", E(MODEL, "pub trait Priced")),
    Click(MODEL, "impl Priced for Item", "Item", E(MODEL, "pub struct Item")),
    // crates/store/src/repo/mod.rs: a module of its own folder, super, a glob of an enum's variants
    Click(REPO, "use super::model::{self, Order}", "Order", E(MODEL, "pub struct Order")),
    Click(REPO, "use super::model::{self", "model", E(LIB_RS, "pub mod model;")),
    Click(REPO, "cache: cache::Cache", "Cache", E(CACHE, "pub struct Cache")),
    Click(REPO, "cache::Cache,", "cache", E(REPO, "mod cache;")),
    Click(REPO, "HashMap<u64, Order>", "HashMap", O("std")),
    Click(REPO, "self.cache.remember(id)", "remember", E(CACHE, "pub fn remember(")),
    Click(REPO, "self.cache.remember(id)", "cache", E(REPO, "cache: cache::Cache")),
    Click(REPO, "self.cache.remember(id)", "id", E(REPO, "let id = order.id;")),
    Click(REPO, "order.id;", "id", E(MODEL, "pub id: Id")),
    Click(REPO, "self.orders.insert(", "orders", E(REPO, "orders: HashMap")),
    Click(REPO, "self.orders.insert(", "insert", N),
    Click(REPO, "Closed { at: 1 }", "Closed", E(MODEL, "Closed { at: u64 }")),
    Click(REPO, "Closed { at: 1 }", "at", E(MODEL, "Closed { at: u64 }")),
    Click(REPO, "} else { Open }", "Open", E(MODEL, "Open,")),
    Click(REPO, "-> model::Status", "Status", E(MODEL, "pub enum Status")),
    Click(REPO, "Self::new(\"fresh\")", "new", E(REPO, "pub fn new(path: &str)")),
    Click(REPO, "Self::new(\"fresh\")", "Self", E(REPO, "pub struct Repo")),
    Click(REPO, "cache::Cache::default()", "default", N),
    Click(REPO, "path.to_string()", "path", E(REPO, "pub fn new(path: &str)")),
    Click(CACHE, "self.hits += 1", "hits", E(CACHE, "hits: u32")),
    // crates/store/src/util.rs: build variants, patterns, closures, inline modules, a module moved by #[path]
    Click(UTIL, "out.push(sep())", "sep", C(2, UTIL)),
    Click(UTIL, "out.push(sep())", "out", E(UTIL, "let mut out")),
    Click(UTIL, " i > 0 {", "i", E(UTIL, "for (i, part)")),
    Click(UTIL, "&part.to_string()", "part", E(UTIL, "for (i, part)")),
    Click(UTIL, "p.to_string().len() > 0", "p", E(UTIL, "let count = parts.iter().filter(|p|")),
    Click(UTIL, "fn fake() { join() }", "join", N),
    Click(UTIL, "let _ = (count, text)", "text", E(UTIL, "let text = r#")),
    Click(UTIL, "v > 1 =>", "v", E(UTIL, "Some(v) if v > 1")),
    Click(UTIL, "=> v * 2", "v", E(UTIL, "Some(v) if v > 1")),
    Click(UTIL, "=> v,", "v", E(UTIL, "Some(v) => v,")),
    Click(UTIL, "None => 0", "None", O("None")),
    Click(UTIL, "s.map(|n|", "s", E(UTIL, "pub fn first(s: Option<u32>)")),
    Click(UTIL, "n + 1)", "n", E(UTIL, "let s = s.map(|n|")),
    Click(UTIL, "if let Some(found) = s {", "s", E(UTIL, "let s = s.map(")),
    Click(UTIL, "{ found }", "found", E(UTIL, "if let Some(found)")),
    Click(UTIL, "super::first(None)", "first", E(UTIL, "pub fn first(")),
    Click(UTIL, "super::deep()", "deep", E(UTIL, "pub fn deep()")),
    Click(UTIL, "self::local()", "local", E(UTIL, "fn local()")),
    Click(UTIL, "crate::util::first(Some(1))", "first", E(UTIL, "pub fn first(")),
    Click(UTIL, "crate::util::first(Some(1))", "util", E(LIB_RS, "mod util;")),
    Click(UTIL, "moved::thing()", "thing", C(1, "crates/store/src/elsewhere.rs")),
    Click(UTIL, "moved::thing()", "moved", E(UTIL, "mod moved;")),
    Click(UTIL, "T: Display", "Display", O("std")),
    Click(UTIL, "parts: &'a [T]", "T", E(UTIL, "pub fn join<")),
  )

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
