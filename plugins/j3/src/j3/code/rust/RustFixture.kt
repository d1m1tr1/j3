package j3.code.rust

/** The root of the fixture's workspace, and of the sibling repository one of its packages depends on by path. */
internal const val SHOP = "/p/shop"
internal const val LIB = "/p/lib"

/** The Rust fixture: a Cargo workspace of two packages, path to text, so no test reads the disk. */
internal val RUST_SHOP: Map<String, String> = mapOf(
  "Cargo.toml" to """
    [workspace]
    members = [
        "app",
        "crates/*",
    ]

    [workspace.dependencies]
    shop-store = { path = "crates/store" }
  """.trimIndent() + "\n",

  "crates/store/Cargo.toml" to """
    [package]
    name = "shop-store"
    version = "0.1.0"

    [dependencies]
    serde = "1"
  """.trimIndent() + "\n",

  "crates/store/src/lib.rs" to """
    //! The store crate.
    pub mod model;
    pub mod repo;
    mod util;

    pub use model::{Order, Item as LineItem};
    pub use repo::Repo;

    pub const MAX: usize = 3;

    pub static NAME: &str = "store";

    pub type Id = u64;

    #[macro_export]
    macro_rules! log_store {
        (${'$'}e:expr) => { println!("{}", ${'$'}e) };
    }

    pub fn open(path: &str) -> Repo {
        let repo = Repo::new(path);
        util::touch(path);
        log_store!(NAME);
        repo
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        #[test]
        fn opens() {
            let r = open("x");
            assert_eq!(r.len(), MAX - 3);
        }
    }
  """.trimIndent() + "\n",

  "crates/store/src/model.rs" to """
    use crate::Id;

    #[derive(Debug, Clone)]
    pub struct Order {
        pub id: Id,
        pub items: Vec<Item>,
    }

    pub struct Item {
        pub name: String,
    }

    pub enum Status {
        Open,
        Closed { at: u64 },
    }

    impl Order {
        pub fn new(id: Id) -> Self {
            Order { id, items: Vec::new() }
        }

        pub fn total(&self) -> usize {
            self.items.len()
        }

        pub fn first(&self) -> Option<&Item> {
            let found = self.items.iter().find(|i| i.name.len() > 0);
            found
        }
    }

    pub trait Priced {
        fn price(&self) -> u64;
        fn label(&self) -> String {
            format!("{}", self.price())
        }
    }

    impl Priced for Item {
        fn price(&self) -> u64 {
            self.name.len() as u64
        }
    }
  """.trimIndent() + "\n",

  "crates/store/src/repo/mod.rs" to """
    mod cache;

    use std::collections::HashMap;
    use super::model::{self, Order};
    use crate::model::Status::*;

    pub struct Repo {
        path: String,
        orders: HashMap<u64, Order>,
        cache: cache::Cache,
    }

    impl Repo {
        pub fn new(path: &str) -> Repo {
            Repo { path: path.to_string(), orders: HashMap::new(), cache: cache::Cache::default() }
        }

        pub fn save(&mut self, order: Order) -> bool {
            let id = order.id;
            self.cache.remember(id);
            self.orders.insert(id, order).is_none()
        }

        pub fn len(&self) -> usize {
            self.orders.len()
        }

        pub fn status(&self, done: bool) -> model::Status {
            if done { Closed { at: 1 } } else { Open }
        }

        pub fn fresh() -> Self {
            Self::new("fresh")
        }
    }
  """.trimIndent() + "\n",

  "crates/store/src/repo/cache.rs" to """
    #[derive(Default)]
    pub struct Cache {
        hits: u32,
    }

    impl Cache {
        pub fn remember(&mut self, id: u64) {
            self.hits += 1;
            let _ = id;
        }

        pub fn save(&self) {}
    }
  """.trimIndent() + "\n",

  "crates/store/src/util.rs" to """
    use std::fmt::Display;

    pub(crate) fn touch(path: &str) {
        let _ = path;
    }

    #[cfg(unix)]
    fn sep() -> char { '/' }
    #[cfg(windows)]
    fn sep() -> char { '\\' }

    pub fn join<'a, T: Display>(parts: &'a [T]) -> String {
        let mut out = String::new();
        for (i, part) in parts.iter().enumerate() {
            if i > 0 { out.push(sep()); }
            out.push_str(&part.to_string());
        }
        let count = parts.iter().filter(|p| p.to_string().len() > 0).count();
        let text = r#"fn fake() { join() }"#;
        let _ = (count, text);
        out
    }

    pub fn describe(s: Option<u32>) -> u32 {
        match s {
            Some(v) if v > 1 => v * 2,
            Some(v) => v,
            None => 0,
        }
    }

    pub fn first(s: Option<u32>) -> u32 {
        let s = s.map(|n| n + 1);
        if let Some(found) = s { found } else { 0 }
    }

    pub mod inner {
        pub fn deep() -> u32 { super::first(None) }

        pub mod more {
            pub fn deeper() -> u32 { super::deep() + self::local() + crate::util::first(Some(1)) }
            fn local() -> u32 { 1 }
        }
    }

    #[path = "elsewhere.rs"]
    mod moved;

    pub fn away() -> u32 {
        moved::thing()
    }
  """.trimIndent() + "\n",

  "crates/store/src/elsewhere.rs" to """
    pub fn thing() -> u32 { 7 }
  """.trimIndent() + "\n",

  "app/Cargo.toml" to """
    [package]
    name = "app"
    version = "0.1.0"

    [dependencies]
    shop-store = { workspace = true }
    serde = "1"
    lib = { path = "../../lib" }
  """.trimIndent() + "\n",

  "app/src/main.rs" to """
    mod cli;

    use shop_store::{open, Order, MAX};
    use shop_store::model::Priced;
    use serde::Serialize;
    use std::fmt;
    use lib::greet;

    // main opens the Repo and saves an Order.
    fn main() {
        let mut repo = open("orders.db");
        let order = Order::new(1);
        repo.save(order);
        let o: Order = Order::new(2);
        println!("{}", o.total());
        let n = cli::parse(MAX);
        let item = shop_store::LineItem { name: String::new() };
        let p = item.price();
        let l = item.label();
        shop_store::log_store!(n);
        let unknown = make();
        unknown.save();
        greet();
        let text = "repo.save(order)";
        let _ = fmt::format(format_args!("{} {}", p + l.len() as u64, text));
    }

    fn make() -> shop_store::Repo { open("y") }

    fn shout<S: Serialize>(s: &S) -> usize {
        let _ = s;
        1
    }
  """.trimIndent() + "\n",

  "app/src/cli.rs" to """
    use super::make;

    pub fn parse(max: usize) -> usize {
        let max = max + 1;
        let r = make();
        let _ = r.len();
        let total = {
            let max = 10;
            max * 2
        };
        max + total
    }
  """.trimIndent() + "\n",
)

/** The sibling repository: a package the app depends on by a path that leaves its own root. */
internal val RUST_LIB: Map<String, String> = mapOf(
  "Cargo.toml" to """
    [package]
    name = "lib"
    version = "0.1.0"
  """.trimIndent() + "\n",

  "src/lib.rs" to """
    /// Says hello.
    pub fn greet() {
        println!("hello");
    }
  """.trimIndent() + "\n",
)
