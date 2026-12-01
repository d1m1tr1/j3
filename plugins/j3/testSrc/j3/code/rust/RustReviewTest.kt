package j3.code.rust

import j3.code.IndexLimits
import j3.code.IndexView
import j3.code.OverlayIndex
import j3.code.Resolution
import j3.code.indexOfTexts
import j3.code.offsetOf
import j3.code.resolve
import j3.code.usages
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The cases of Codex's review of the first Rust commit: each once gave a certain answer that was wrong, or cost more than its text. */
class RustReviewTest {
  private val cargo = "[package]\nname = \"x\"\n\n[dependencies]\nexternal = \"1\"\n"

  private fun click(texts: Map<String, String>, file: String, at: String, on: String, last: Boolean = false, extra: List<IndexView> = emptyList()): Resolution {
    val index = indexOfTexts("/r", mapOf("Cargo.toml" to cargo) + texts) { RustParser }
    val text = texts.getValue(file)
    val offset = if (last) text.lastIndexOf(at) + at.indexOf(on) else offsetOf(text, at, on)
    return resolve(listOf<IndexView>(index) + extra, file, RustParser.parse(text, file), offset, RustRules, IndexLimits())
  }

  private fun exactLine(found: Resolution): Int? = (found as? Resolution.Exact)?.target?.decl?.line

  @Test
  fun `a macro is not a local value of its name`() {
    val text = "macro_rules! ping { () => {} }\nfn f() { let ping = 1; ping!(); let _ = ping; }\n"
    assertEquals(1, exactLine(click(mapOf("src/lib.rs" to text), "src/lib.rs", "ping!()", "ping")))
    assertEquals(2, exactLine(click(mapOf("src/lib.rs" to text), "src/lib.rs", "= ping; }", "ping")))
  }

  @Test
  fun `two items of one name in a block are build variants, a list`() {
    val text = "fn f() { #[cfg(all())] fn pick() {} #[cfg(any())] fn pick() {} pick(); }\n"
    val found = click(mapOf("src/lib.rs" to text), "src/lib.rs", "pick(); }", "pick")
    assertTrue(found is Resolution.Candidates && found.total == 2, "$found")
  }

  @Test
  fun `a glob from outside beside one of the project leaves nothing certain`() {
    val block = "mod a { pub fn pick() {} }\nfn f() { use crate::a::*; use external::*; pick(); }\n"
    assertTrue(click(mapOf("src/lib.rs" to block), "src/lib.rs", "pick(); }", "pick") !is Resolution.Exact)
    val facade = "mod a { pub fn pick() {} }\nmod facade { pub use crate::a::*; pub use external::*; }\nfn f() { facade::pick(); }\n"
    assertTrue(click(mapOf("src/lib.rs" to facade), "src/lib.rs", "facade::pick()", "pick") !is Resolution.Exact)
  }

  @Test
  fun `Self in an impl inside a function is that impl's type`() {
    val text = "struct A;\nimpl A {\n    fn f() {\n        struct B;\n        impl B { fn make() -> Self { B } }\n    }\n}\n"
    val found = click(mapOf("src/lib.rs" to text), "src/lib.rs", "-> Self {", "Self")
    assertTrue(found !is Resolution.Exact || found.target.decl.name == "B", "$found")
  }

  @Test
  fun `a macro_use module after a macro may hide it`() {
    val text = "macro_rules! pick { () => { 1 } }\n#[macro_use]\nmod child { macro_rules! pick { () => { 2 } } }\nfn f() { pick!(); }\n"
    val found = click(mapOf("src/lib.rs" to text), "src/lib.rs", "pick!(); }", "pick")
    assertTrue(exactLine(found) != 1, "$found")
  }

  @Test
  fun `a path given by cfg_attr moves the module`() {
    val texts = mapOf(
      "src/lib.rs" to "#[cfg_attr(all(), path = \"actual.rs\")]\nmod chosen;\nfn f() { chosen::pick(); }\n",
      "src/actual.rs" to "pub fn pick() {}\n",
      "src/chosen.rs" to "pub fn pick() {}\n",
    )
    val found = click(texts, "src/lib.rs", "chosen::pick()", "pick")
    assertTrue(found !is Resolution.Exact || found.target.relative == "src/actual.rs", "$found")
  }

  @Test
  fun `indentation does not change what a balanced file means`() {
    val text = "fn pick() {}\nmod b { pub fn pick() {} }\nmod m {\n    use super::b::*;\nfn run() { pick(); }\n}\n"
    assertEquals(2, exactLine(click(mapOf("src/lib.rs" to text), "src/lib.rs", "pick(); }", "pick")))
  }

  @Test
  fun `a module that both the library and the binary declare is either crate's`() {
    val texts = mapOf(
      "src/lib.rs" to "mod shared;\npub fn pick() {}\n",
      "src/main.rs" to "mod shared;\nfn pick() {}\nfn main() { shared::run(); }\n",
      "src/shared.rs" to "pub fn run() { crate::pick(); }\n",
    )
    val found = click(texts, "src/shared.rs", "crate::pick()", "pick")
    assertTrue(found is Resolution.Candidates && found.total == 2, "$found")
  }

  @Test
  fun `a manifest's escapes are read as TOML reads them`() {
    assertEquals("deps/a", cargoPackage("[package]\nname = \"x\"\n[dependencies]\ndep = { path = \"deps/\\u0061\" }\n")!!.deps.getValue("dep").path)
    assertEquals("a\tb", cargoPackage("[package]\nname = \"a\\tb\"\n")!!.name)
  }

  @Test
  fun `quotes and backslashes cost what their length costs`() {
    val text = "'\\".repeat(100_000)
    rustParse("'\\'\\")
    val started = System.nanoTime()
    rustParse(text)
    val took = (System.nanoTime() - started) / 1_000_000
    assertTrue(took < 1_000, "$took ms")
  }

  @Test
  fun `deep inline modules keep labels in proportion`() {
    val depth = 5_000
    val file = rustParse("mod a { ".repeat(depth) + "fn x() {}" + " }".repeat(depth))
    val total = file.decls.sumOf { (it.labels?.length ?: 0) + (it.type?.length ?: 0) }
    assertTrue(total < 1_000_000, "$total characters of labels")
  }

  @Test
  fun `a worktree's usage through a path dependency is found`() {
    val app = mapOf("Cargo.toml" to "[package]\nname = \"app\"\n[dependencies]\ndep = { path = \"../dep\" }\n", "src/lib.rs" to "pub fn go() { dep::pick(); }\n")
    val dep = indexOfTexts("/p/dep", mapOf("Cargo.toml" to "[package]\nname = \"dep\"\n", "src/lib.rs" to "pub fn pick() {}\n")) { RustParser }
    val base = indexOfTexts("/p/app", app) { RustParser }
    val own = indexOfTexts("/w/task", app) { RustParser }
    val tree = OverlayIndex("/w/task", base, own, emptySet())
    val text = app.getValue("src/lib.rs")
    val clicked = resolve(listOf(tree, dep), "src/lib.rs", RustParser.parse(text, "src/lib.rs"), offsetOf(text, "dep::pick", "pick"), RustRules, IndexLimits())
    assertTrue(clicked is Resolution.Exact && clicked.target.root == "/p/dep", "$clicked")
    val result = usages(listOf(tree, dep), (clicked as Resolution.Exact).target)
    assertEquals(1, result.certain, "$result")
  }

  // ---- the second review (of 82b461626d)

  @Test
  fun `a macro is not a local type of its name`() {
    val text = "fn f() { struct println; println!(\"hello\"); }\n"
    assertEquals(Resolution.Outside("println"), click(mapOf("src/lib.rs" to text), "src/lib.rs", "println!(", "println"))
  }

  @Test
  fun `two statics of one name in a block are build variants`() {
    val text = "fn f() { #[cfg(all())] static PICK: i32 = 1; #[cfg(any())] static PICK: i32 = 2; let _ = PICK; }\n"
    val found = click(mapOf("src/lib.rs" to text), "src/lib.rs", "= PICK; }", "PICK")
    assertTrue(found is Resolution.Candidates && found.total == 2, "$found")
  }

  @Test
  fun `an outside glob beside a project glob leaves a path's first name uncertain`() {
    val text = "mod a { pub struct T; impl T { pub fn pick() {} } }\nuse crate::a::*;\nuse external::*;\nfn f() { T::pick(); }\n"
    assertTrue(click(mapOf("src/lib.rs" to text), "src/lib.rs", "T::pick()", "pick") !is Resolution.Exact)
  }

  @Test
  fun `an impl inside a function is not one of the module's type of that name`() {
    val text = "struct B;\ntrait T { fn pick() {} }\nimpl T for B {}\nfn hidden() { struct B; impl B { fn pick() {} } }\nfn f() { B::pick(); }\n"
    val found = click(mapOf("src/lib.rs" to text), "src/lib.rs", "B::pick(); }", "pick")
    assertTrue(found !is Resolution.Exact || found.target.decl.line == 2, "$found")
  }

  @Test
  fun `a macro_use module inside a function may hide an earlier macro`() {
    val text = "fn f() {\n    macro_rules! pick { () => { 1 } }\n    #[macro_use]\n    mod child { macro_rules! pick { () => { 2 } } }\n    pick!();\n}\n"
    assertTrue(exactLine(click(mapOf("src/lib.rs" to text), "src/lib.rs", "pick!();", "pick")) != 2)
  }

  @Test
  fun `a module past the limit keeps its boundary`() {
    val long = "a".repeat(257)
    val text = "fn pick() {}\nmod $long {\n    fn pick() {}\n    fn run() { self::pick(); pick(); }\n}\n"
    val qualified = click(mapOf("src/lib.rs" to text), "src/lib.rs", "self::pick()", "pick")
    assertTrue(exactLine(qualified) != 1, "$qualified")
    val plain = click(mapOf("src/lib.rs" to text), "src/lib.rs", "pick(); }", "pick", last = true)
    assertTrue(exactLine(plain) != 1, "$plain")
  }

  @Test
  fun `many globs in a block cost what their number costs`() {
    val count = 3_000
    val text = "mod a { pub fn pick() {} }\n" + (1..count).joinToString("\n") { "mod m$it {}" } + "\nfn f() {\n" + "    use crate::a::*;\n".repeat(count) + "    pick();\n}\n"
    click(mapOf("src/lib.rs" to "fn x() {}\n"), "src/lib.rs", "fn x", "x")
    val started = System.nanoTime()
    val found = click(mapOf("src/lib.rs" to text), "src/lib.rs", "pick();\n}", "pick")
    val took = (System.nanoTime() - started) / 1_000_000
    assertTrue(found is Resolution.Exact, "$found")
    assertTrue(took < 2_000, "$took ms")
  }

  // ---- the third review (of 45f0cf198b)

  @Test
  fun `a block's use of a macro under another name hides the module's`() {
    val text = "#[macro_export]\nmacro_rules! a { () => {} }\n#[macro_export]\nmacro_rules! b { () => {} }\nuse crate::a as ping;\nfn f() {\n    use crate::b as ping;\n    ping!();\n}\n"
    val found = click(mapOf("src/lib.rs" to text), "src/lib.rs", "ping!();", "ping")
    assertTrue(exactLine(found) != 2, "$found")
  }

  @Test
  fun `an inherent impl inside a function is for the module's type`() {
    val text = "struct B;\ntrait T { fn pick() {} }\nimpl T for B {}\nfn hidden() { impl B { fn pick() {} } }\nfn f() { B::pick(); }\n"
    val found = click(mapOf("src/lib.rs" to text), "src/lib.rs", "B::pick(); }", "pick")
    assertTrue(found is Resolution.Candidates || exactLine(found) == 4, "$found")
  }

  @Test
  fun `super from a module past the name limit is not certain`() {
    val long = "a".repeat(257)
    val text = "fn pick() {}\nmod $long {\n    fn pick() {}\n    mod child {\n        fn run() { super::pick(); }\n    }\n}\n"
    assertTrue(click(mapOf("src/lib.rs" to text), "src/lib.rs", "super::pick()", "pick") !is Resolution.Exact)
  }

  @Test
  fun `a macro of a sibling past the name limit is not certain`() {
    val one = "a".repeat(257)
    val two = "b".repeat(257)
    val text = "mod $one {\n    macro_rules! m { () => {} }\n}\nmod $two {\n    fn run() { m!(); }\n}\n"
    assertTrue(click(mapOf("src/lib.rs" to text), "src/lib.rs", "m!();", "m") !is Resolution.Exact)
  }

  @Test
  fun `globs that forward through many modules cost a bounded number of steps`() {
    val names = listOf("m1", "m2", "m3", "m4")
    val modules = names.mapIndexed { index, name ->
      val next = names.getOrNull(index + 1)
      val body = if (next == null) "pub fn pick() {}" else "    pub use crate::$next::*;\n".repeat(100)
      "mod $name {\n$body\n}\n"
    }.joinToString("")
    val text = modules + "use crate::m1::*;\nfn f() { pick(); }\n"
    val index = indexOfTexts("/r", mapOf("Cargo.toml" to cargo, "src/lib.rs" to text)) { RustParser }
    val symbols = RustParser.parse(text, "src/lib.rs")
    val use = symbols.uses.last { it.name == "pick" }
    val (found, steps) = rustTargetsCounting(listOf(index), "src/lib.rs", symbols, use)
    assertTrue(steps <= RUST_STEPS_MAX, "$steps steps")
    assertTrue(steps < 5_000, "$steps steps: what is looked up once is not looked up again")
    assertTrue(found is Resolution.Exact && found.target.decl.name == "pick" && found.target.decl.line == text.lines().indexOfFirst { "pub fn pick" in it } + 1, "$found")
  }

  // ---- the fourth review (of 3dbfb96702)

  private fun counting(texts: Map<String, String>, file: String, at: String, on: String): Pair<Resolution?, Int> {
    val index = indexOfTexts("/r", mapOf("Cargo.toml" to cargo) + texts) { RustParser }
    val text = texts.getValue(file)
    val symbols = RustParser.parse(text, file)
    val offset = offsetOf(text, at, on)
    val use = symbols.uses.first { offset >= it.start && offset <= it.start + it.name.length }
    return rustTargetsCounting(listOf(index), file, symbols, use)
  }

  @Test
  fun `a module of both crates is not answered from the other crate's lookups`() {
    val texts = mapOf(
      "src/lib.rs" to "mod shared;\npub fn pick() {}\n",
      "src/main.rs" to "mod shared;\nfn main() {}\n",
      "src/shared.rs" to "use super::*;\npub fn run() { pick(); }\n",
    )
    val found = click(texts, "src/shared.rs", "pick(); }", "pick")
    assertTrue(found !is Resolution.Exact, "the binary's crate has no pick: $found")
  }

  @Test
  fun `an impl inside a block that imports is no module type's`() {
    val text = "mod other { pub struct B; }\nstruct B;\nfn hidden() { use other::B; impl B { fn pick() {} } }\nfn f() { B::pick(); }\n"
    assertTrue(click(mapOf("src/lib.rs" to text), "src/lib.rs", "B::pick(); }", "pick") !is Resolution.Exact)
  }

  @Test
  fun `a use under cfg that brings a macro name makes the call a list`() {
    val text = "#[macro_export]\nmacro_rules! a { () => {} }\nfn f() {\n    #[cfg(any())]\n    use crate::a as ping;\n    ping!();\n}\n"
    assertTrue(click(mapOf("src/lib.rs" to text), "src/lib.rs", "ping!();", "ping") !is Resolution.Exact)
  }

  @Test
  fun `one budget for both crates, and running out is the sentence`() {
    val globs = "use crate::x::*;\n".repeat(30_000)
    val texts = mapOf(
      "src/lib.rs" to "mod shared;\nmod x {}\n",
      "src/main.rs" to "mod shared;\nmod x {}\nfn main() {}\n",
      "src/shared.rs" to "${globs}pub fn run() { pick(); }\n",
    )
    val (found, steps) = counting(texts, "src/shared.rs", "pick(); }", "pick")
    assertEquals(Resolution.Nothing, found)
    assertTrue(steps <= RUST_STEPS_MAX + 8, "$steps steps")
  }

  @Test
  fun `thousands of impls of one type are counted and stay under the budget`() {
    val text = "struct B;\nimpl B { fn pick() {} }\n" + "impl B {}\n".repeat(5_000) + "fn f() { B::pick(); }\n"
    val (found, steps) = counting(mapOf("src/lib.rs" to text), "src/lib.rs", "B::pick(); }", "pick")
    assertTrue(steps >= 5_000, "every impl is a step: $steps")
    assertTrue(steps <= RUST_STEPS_MAX + 8, "$steps steps")
    assertTrue(found == Resolution.Nothing || (found is Resolution.Exact && found.target.decl.line == 2), "$found")
  }

  @Test
  fun `a module of thirty thousand globs stops at the budget`() {
    val text = "mod x {}\n" + "use crate::x::*;\n".repeat(30_000) + "fn f() { pick(); }\n"
    val (found, steps) = counting(mapOf("src/lib.rs" to text), "src/lib.rs", "pick(); }", "pick")
    assertEquals(Resolution.Nothing, found)
    assertTrue(steps <= RUST_STEPS_MAX + 8, "$steps steps")
  }

  // ---- the three gaps left for main (plan, "Rust closes; three gaps")

  @Test
  fun `R1 - a glob use under cfg in a block that could bring a macro's name makes the call a list`() {
    val text = "#[macro_export]\nmacro_rules! ping { () => { 1 } }\nmod m { #[macro_export] macro_rules! ping { () => { 2 } } }\n" +
      "fn f() {\n    #[cfg(any())]\n    use crate::m::*;\n    ping!();\n}\n"
    assertTrue(click(mapOf("src/lib.rs" to text), "src/lib.rs", "ping!();", "ping") !is Resolution.Exact)
  }

  @Test
  fun `R2 - Self charges every impl it looks at against the budget`() {
    val text = "struct B;\n" + "impl B {}\n".repeat(5_000) + "impl B { fn make() -> Self { B } }\n"
    val (_, steps) = counting(mapOf("src/lib.rs" to text), "src/lib.rs", "-> Self {", "Self")
    assertTrue(steps >= 5_000, "every impl looked at is a step: $steps")
  }

  @Test
  fun `R3 - the traits of a type are not looked through once the budget is spent`() {
    val traits = (1..12_000).joinToString("") { "trait T$it {}\nimpl T$it for B {}\n" }
    val text = "struct B;\n$traits" + "fn f(b: B) { b.pick(); }\n"
    val (found, steps) = counting(mapOf("src/lib.rs" to text), "src/lib.rs", "b.pick(); }", "pick")
    assertTrue(steps <= RUST_STEPS_MAX + 8, "$steps steps")
    assertTrue(found == Resolution.Nothing || found !is Resolution.Exact, "$found")
  }

  // ---- Codex on 852b9b5aab

  @Test
  fun `R1 Codex - a glob under cfg in an inner block leaves an outer block's named use of a macro uncertain`() {
    val text = "#[macro_export]\nmacro_rules! original { () => {} }\nfn f() {\n    use crate::original as ping;\n    {\n        #[cfg(feature = \"x\")]\n        use external::*;\n        ping!();\n    }\n}\n"
    assertTrue(click(mapOf("src/lib.rs" to text), "src/lib.rs", "ping!();", "ping") !is Resolution.Exact)
    // The named use in the same block as the glob wins over it, as a named import beats a glob.
    val same = "#[macro_export]\nmacro_rules! original { () => {} }\nfn f() {\n    #[cfg(feature = \"x\")]\n    use external::*;\n    use crate::original as ping;\n    ping!();\n}\n"
    assertEquals(2, exactLine(click(mapOf("src/lib.rs" to same), "src/lib.rs", "ping!();", "ping")))
  }

  @Test
  fun `R2 Codex - every inherent impl looked at for a member is a step`() {
    val text = "struct B;\nimpl B { fn pick(&self) {} }\n" + "impl B {}\n".repeat(6_000) + "fn f(b: B) { b.pick(); }\n"
    val (found, steps) = counting(mapOf("src/lib.rs" to text), "src/lib.rs", "b.pick(); }", "pick")
    assertTrue(steps <= RUST_STEPS_MAX + 8, "$steps steps")
    assertTrue(steps >= 12_000, "both looks at the impls are counted: $steps")
    assertTrue(found == Resolution.Nothing || found !is Resolution.Exact || steps > 12_000, "$found")
  }
}
