package j3.code.rust

import j3.code.Decl
import j3.code.FileSymbols
import j3.code.Import
import j3.code.SymbolKind
import j3.code.TokKind
import j3.code.outline
import j3.code.torture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RustParserTest {
  private fun parse(text: String): FileSymbols = rustParse(text)

  private fun FileSymbols.one(name: String, kind: SymbolKind? = null): Decl =
    decls.single { it.name == name && (kind == null || it.kind == kind) }

  private fun FileSymbols.names(kind: SymbolKind): List<String> = decls.filter { it.kind == kind }.map { it.name }

  private val store = """
    pub struct Store { db: Db, pub(crate) name: String }

    impl Store {
        pub fn save(&self, o: Order) -> bool { true }
    }

    pub enum Shape { Dot, Circle(f64), Rect { w: u32 } }

    pub trait Draw { fn draw(&self); const SIDES: u8; }

    const MAX: usize = 3;
    static mut COUNT: u32 = 0;
    type Id = u64;
    union Bits { i: u32, f: f32 }
    mod inner { pub fn deep() {} }
    mod other;
    macro_rules! shout { () => { fn fake() {} }; }
    pub(crate) async unsafe fn run<T: Draw>(t: T) {}
  """.trimIndent()

  @Test
  fun `declarations of a file`() {
    val file = parse(store)
    assertFalse(file.broken)
    val type = file.one("Store", SymbolKind.TYPE)
    assertEquals(1, type.line)
    assertTrue(type.exported)
    assertEquals("pub struct Store { db: Db, pub(crate) name: String }", type.head)
    assertEquals(Triple(SymbolKind.FIELD, "Store", "Db"), file.one("db").let { Triple(it.kind, it.owner, it.type) })
    assertEquals("Store", file.one("name").owner)
    val save = file.one("save")
    assertEquals(Triple(SymbolKind.METHOD, "Store", 4), Triple(save.kind, save.owner, save.line))
    assertNull(save.scope)
    val body = store.indexOf("{ true }")
    for (name in listOf("self", "o")) {
      val parameter = file.decls.single { it.name == name && it.scope?.contains(body) == true }
      assertEquals(SymbolKind.PARAMETER, parameter.kind)
      assertTrue(body in parameter.scope!!, "$name is seen in the body")
      assertFalse(store.indexOf("pub enum") in parameter.scope!!, "$name is not seen after it")
    }
    assertEquals("Order", file.one("o").type)
    assertEquals("Self", file.decls.first { it.name == "self" }.type)
    assertEquals(SymbolKind.TYPE, file.one("Shape").kind)
    assertEquals(listOf("Dot", "Circle", "Rect"), file.decls.filter { it.owner == "Shape" }.map { it.name })
    assertEquals("Rect", file.one("w").owner)
    assertEquals(SymbolKind.INTERFACE, file.one("Draw").kind)
    assertEquals(Pair(SymbolKind.METHOD, "Draw"), file.one("draw").let { it.kind to it.owner })
    assertEquals(Pair(SymbolKind.CONSTANT, "Draw"), file.one("SIDES").let { it.kind to it.owner })
    assertEquals(SymbolKind.CONSTANT, file.one("MAX").kind)
    assertEquals(SymbolKind.VARIABLE, file.one("COUNT").kind)
    assertEquals(Pair(SymbolKind.TYPE, "u64"), file.one("Id").let { it.kind to it.type })
    assertEquals(SymbolKind.TYPE, file.one("Bits").kind)
    assertEquals(SymbolKind.FUNCTION, file.one("deep").kind)
    assertEquals(listOf("inner", "other"), file.decls.filter { it.kind == SymbolKind.IMPORT && rustModuleDecl(it) }.map { it.name })
    assertEquals(SymbolKind.FUNCTION, file.one("shout").kind)
    assertTrue(file.decls.none { it.name == "fake" }, "a macro's body is not read")
    val run = file.one("run")
    assertEquals(SymbolKind.FUNCTION, run.kind)
    assertTrue(run.exported)
    assertEquals(SymbolKind.TYPE, file.one("T").kind)
    assertTrue(file.one("T").scope != null, "a type parameter is seen in its function only")
  }

  @Test
  fun `use trees become imports`() {
    val text = "use std::collections::HashMap;\nuse crate::a::{b::{C, D as E}, self as here, *};\npub use super::f;\nuse ::g::h;\n"
    val file = parse(text)
    assertFalse(file.broken)
    assertEquals(
      listOf(
        Import(null, "std::collections", mapOf("HashMap" to "HashMap"), 0),
        Import(null, "crate::a::b", mapOf("C" to "C", "E" to "D"), text.indexOf("use crate")),
        Import(null, "crate", mapOf("here" to "a"), text.indexOf("use crate")),
        Import("*", "crate::a", emptyMap(), text.indexOf("use crate")),
        Import(null, "super", mapOf("f" to "f"), text.indexOf("use super")),
        Import(null, "::g", mapOf("h" to "h"), text.indexOf("use ::g")),
      ),
      file.imports,
    )
    val d = file.uses.single { it.name == "D" }
    assertEquals(Pair("crate::a::b::", true), d.qualifier to d.member)
    assertEquals("std::", file.uses.single { it.name == "collections" }.qualifier)
    assertTrue(file.uses.none { it.name == "E" || it.name == "here" }, "an alias is declared, not used")
  }

  @Test
  fun `paths, members and struct literals as uses`() {
    val text = "fn f(s: S) {\n    let x = a::b::C::<u8>::new(s.inner.go());\n    let p = Point { x: 1, y };\n    say!(x);\n}\n"
    val file = parse(text)
    val new = file.uses.single { it.name == "new" }
    assertEquals(Pair("a::b::C::", true), new.qualifier to new.member)
    assertEquals("s.inner", file.uses.single { it.name == "go" }.qualifier)
    assertEquals(SymbolKind.METHOD, file.uses.single { it.name == "go" }.role)
    assertEquals(SymbolKind.FIELD, file.uses.single { it.name == "inner" }.role)
    val key = file.uses.single { it.name == "x" && it.member }
    assertEquals("Point{}", key.qualifier)
    assertTrue(file.uses.any { it.name == "y" && !it.member }, "a field written short is the local of that name")
    assertEquals("!", file.uses.single { it.name == "say" }.labels)
    assertEquals("Point", file.one("p").type)
  }

  @Test
  fun `patterns declare their names, paths in them are uses`() {
    val text = "fn f(o: Option<Shape>) {\n    match o {\n        Some(Shape::Rect { w: width, h }) if width > h => {}\n        Some(ref mut other) => {}\n        None => {}\n    }\n" +
               "    if let Some(Shape::Dot) = o {}\n    for (i, (a, b)) in pairs {}\n    let Point { x, .. } = p;\n    let c = |k: u8, (m, n)| k + m;\n}\n"
    val file = parse(text)
    assertFalse(file.broken)
    for (name in listOf("width", "h", "other", "i", "a", "b", "x", "c", "k", "m", "n")) {
      assertTrue(file.decls.any { it.name == name && it.scope != null }, "$name is declared")
    }
    assertTrue(file.decls.none { it.name in setOf("Some", "None", "Shape", "Rect", "Dot", "w", "Point") }, "a path in a pattern is no name it declares")
    assertTrue(file.uses.any { it.name == "w" && it.member && it.qualifier == "Shape::Rect{}" })
    assertTrue(file.uses.any { it.name == "Dot" && it.qualifier == "Shape::" })
  }

  @Test
  fun `strings, characters, lifetimes and comments are no code`() {
    val text = "/* outer /* nested fn a() {} */ still */\nfn real<'a>(x: &'a str) -> char {\n    let s = r##\"fn fake() \"# {}\"##;\n    let b = b'x';\n    let q = '\\'';\n    let e = 'é';\n    'outer: loop { break 'outer; }\n    let r#type = 1;\n    x.len() as char\n}\n"
    val file = parse(text)
    assertFalse(file.broken)
    assertEquals(listOf("real"), file.names(SymbolKind.FUNCTION))
    assertTrue(file.decls.none { it.name == "a" || it.name == "fake" })
    assertTrue(file.decls.any { it.name == "type" && it.kind == SymbolKind.VARIABLE }, "a raw name is its name")
    assertTrue(file.uses.none { it.name == "outer" || it.name == "a" }, "a label or lifetime is no use")
    val kinds = rustTokens("let x = 'a'; fn f<'b>() {}").map { it.kind }
    assertEquals(1, kinds.count { it == TokKind.STRING }, "one character literal")
    assertEquals(1, kinds.count { it == TokKind.TEXT }, "one lifetime")
  }

  @Test
  fun `a half-written file is broken and still gives its names`() {
    val file = parse("pub struct A { x: u8 }\nfn b() {\n    let s = \"open\n")
    assertTrue(file.broken)
    assertEquals(listOf("A", "b"), file.decls.filter { it.scope == null && it.owner == null }.map { it.name })
    assertTrue(parse("fn c() { /* open").broken)
    assertFalse(parse("fn c() {}\n").broken)
  }

  @Test
  fun `the outline puts members under their type`() {
    val rows = outline(parse(store)).map { it.name to it.depth }
    assertEquals(listOf("Store" to 0, "db" to 1, "name" to 1), rows.take(3))
    assertTrue(("save" to 1) in rows)
    assertTrue(("run" to 0) in rows)
  }

  @Test
  fun `every prefix of every fixture file parses`() {
    for ((path, text) in RUST_SHOP + RUST_LIB) {
      if (!path.endsWith(".rs")) continue
      assertFalse(parse(text).broken, path)
      var length = 0
      while (length <= text.length) {
        val prefix = text.substring(0, length)
        var best = Long.MAX_VALUE
        repeat(3) {
          if (best > 20_000_000) {
            val started = System.nanoTime()
            parse(prefix)
            best = minOf(best, System.nanoTime() - started)
          }
        }
        assertTrue(best <= 20_000_000) { "$path cut at $length took ${best / 1_000_000} ms" }
        length += 7
      }
    }
  }

  private val pieces = listOf(
    "fn ", "fn f(&self, x: T) -> u8 ", "struct ", "enum ", "trait ", "impl ", "impl<T> X for Y<T> ", "mod ", "use a::{b, c::*};", "pub(crate) ", "let ", "let mut x = ", "match x {",
    "Some(v) => ", "if let ", "while let ", "for x in ", "|a, b| ", "move || ", "'a ", "'x'", "b\"s\"", "r#\"raw\"#", "r#", "\"str", "/* c", "// c\n", "\n", "{", "}", "(", ")",
    "[", "]", "<", ">", ",", ";", ".", "::", ":", "->", "=>", "#[derive(Debug)]", "#![allow(x)]", "macro_rules! m { () => {} }", "m!(", "x.0", "1..=2", "0x1F", "1e-3", "?", "&",
    "Self::new()", "self.x", "where T: Clone", "dyn Tr", "é", "\u0000", "\\", "_", "name: value,", "unsafe { ", "async move { ", "extern \"C\" { ", "type A = B;", "const C: u8 = 1;",
  )

  @Test
  fun `nothing makes the parser fall over`() {
    torture(::rustParse, (RUST_SHOP + RUST_LIB).filterKeys { it.endsWith(".rs") }.values.toList(), pieces)
  }

  @Test
  fun `the wrapped parser answers`() {
    assertEquals(listOf("a"), RustParser.parse("fn a() {}\n", "a.rs").decls.map { it.name })
  }
}
