package j3.code

import j3.code.go.GoParser
import j3.code.php.PhpParser
import j3.code.swift.SwiftParser
import j3.code.ts.TsParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OutlineTest {
  private val d = "$"

  private fun shape(rows: List<OutlineRow>): List<String> = rows.map { "${"  ".repeat(it.depth)}${it.label} ${it.text} ${it.line}" }

  @Test
  fun `the outline of the Go file`() {
    val text = "package store\n\ntype Store struct{ db *DB }\n\nfunc (s *Store) Save(o Order) error { return nil }\n\nfunc New() *Store { return &Store{} }\n\nconst Max = 3\n"
    val rows = outline(GoParser.parse(text, "store.go"))
    assertEquals(listOf("store" to 0, "Store" to 0, "db" to 1, "Save" to 1, "New" to 0, "Max" to 0), rows.map { it.name to it.depth })
    assertEquals(listOf(SymbolKind.IMPORT, SymbolKind.TYPE, SymbolKind.FIELD, SymbolKind.METHOD, SymbolKind.FUNCTION, SymbolKind.CONSTANT), rows.map { it.kind })
    assertEquals(
      listOf("package store 1", "type Store 3", "  field db 3", "  func (s *Store) Save(o Order) error 5", "func New() *Store 7", "const Max 9"),
      shape(rows),
    )
    assertEquals(text.indexOf("Save"), rows[3].start)
    assertEquals(text.indexOf("store"), rows[0].start)
    assertEquals("Structure · store.go", outlineTitle("store/store.go"))
  }

  @Test
  fun `no parameters, no locals, no imports, and a method of a type declared elsewhere stands alone`() {
    val text = "package store\n\nimport \"fmt\"\n\nvar ErrExpired = fmt.Errorf(\"expired\")\n\nfunc (c *Cache) expire(now int) bool {\n\tleft := now - 1\n\treturn left > 0\n}\n\ntype Saver interface {\n\tSave(o Order) error\n}\n"
    assertEquals(
      listOf("package store 1", "var ErrExpired 5", "func (c *Cache) expire(now int) bool 7", "interface Saver 12", "  func Save(o Order) error 13"),
      shape(outline(GoParser.parse(text, "cache.go"))),
    )
  }

  @Test
  fun `the package clause heads a Go file's structure and is no name of the index`() {
    val text = "// Package store keeps orders.\npackage store\n\ntype (\n\tID string\n)\n"
    val symbols = GoParser.parse(text, "store.go")
    assertEquals(listOf("package store 2", "type ID 5"), shape(outline(symbols)))
    assertTrue(symbols.decls.none { it.name == "store" }, "the package's name is not declared for a lookup")
    assertEquals(listOf("package store 1"), shape(outline(GoParser.parse("package store", "a.go"))))
    assertEquals(emptyList<String>(), shape(outline(GoParser.parse("// no package yet\n", "a.go"))))
  }

  @Test
  fun `a PHP class with a promoted property, without its this and what it extends`() {
    val text = "<?php\nnamespace App\\Orders;\n\nuse App\\Store\\Repo;\n\nfinal class Service extends Base implements Runs {\n  const LIMIT = 5;\n  public function __construct(private Repo ${d}repo) {}\n" +
      "  public function place(Order ${d}o): void { ${d}x = 1; ${d}this->repo->save(${d}o); }\n}\n\nfunction helper(): int { return 1; }\n${d}made = new class { function run() {} };\n"
    val rows = outline(PhpParser.parse(text, "Service.php"))
    assertEquals(
      listOf("namespace App\\Orders 2", "type Service 6", "  const LIMIT 7", "  func __construct(private Repo ${d}repo) 8", "  field repo 8", "  func place(Order ${d}o): void 9", "func helper(): int 12"),
      shape(rows),
      "a variable of a PHP file is a local of the file's own code, and no row",
    )
  }

  @Test
  fun `each namespace of a PHP file heads what it holds, and a class's doc comment gives it members`() {
    val text = "<?php\nnamespace A;\n\n/**\n * @property int ${d}id\n * @method void touch()\n */\nclass One {}\n\nnamespace B;\n\nfunction two() {}\n"
    assertEquals(listOf("namespace A 2", "type One 8", "  field id 5", "  func touch() 6", "namespace B 10", "func two() 12"), shape(outline(PhpParser.parse(text, "a.php"))))
  }

  @Test
  fun `a Swift file - constants, an initializer, a subscript, an extension, a protocol, an enum's cases`() {
    val text = "let limit = 3\nvar count = 0\nstruct Box {\n  init() {}\n  subscript(i: Int) -> Int { i }\n}\nextension Box {\n  func more() {}\n}\n" +
      "protocol P {\n  func req()\n  var v: Int { get }\n}\nenum E { case a, b }\n"
    println("j3 nav outline swift: " + shape(outline(SwiftParser.parse(text, "a.swift"))))
    assertEquals(
      listOf("const limit 1", "var count 2", "type Box 3", "  func init() 4", "  func subscript(i: Int) -> Int 5", "  func more() 8", "extension Box 7",
             "interface P 10", "  func req() 11", "  field v 12", "type E 14", "  const a 14", "  const b 14"),
      shape(outline(SwiftParser.parse(text, "a.swift"))),
    )
  }

  @Test
  fun `a TypeScript file - a class, an interface, an object, a default export without a name`() {
    val text = "import { Repo } from './repo'\nexport interface Order { id: string }\nexport class Service<T extends Order> extends Base {\n  constructor(private repo: Repo) { super() }\n" +
      "  place = async (o: T) => { await this.repo.save(o) }\n  static boot(): Service<Order> { return new Service(null) }\n}\nexport const api = {\n  load(id: string) { return id },\n}\nexport default function () {}\nconst [a, { b }] = pair\n"
    val rows = outline(TsParser.parse(text, "service.ts"))
    val shown = shape(rows)
    assertEquals(listOf("interface Order 2", "  field id 2", "type Service 3"), shown.take(3))
    assertTrue("  func place 5" in shown && "  func boot(): Service<Order> 6" in shown && "  field repo 4" in shown, "found $shown")
    assertTrue("const api 8" in shown && "const a 12" in shown && "const b 12" in shown, "found $shown")
    assertTrue(rows.none { it.name == "this" || it.name == "{}" || it.kind == SymbolKind.IMPORT || it.kind == SymbolKind.PARAMETER }, "found $shown")
    assertTrue(rows.none { it.name == "Repo" || it.name == "o" || it.name == "Base" })
  }

  @Test
  fun `a constant of a TypeScript file's level is shown as one, a function kept in one as a function`() {
    val text = "export const limit = 3\nlet count = 0\nexport const run = () => count\nfunction f() { const inner = 1; return inner }\n"
    assertEquals(listOf("const limit 1", "var count 2", "func run 3", "func f() 4"), shape(outline(TsParser.parse(text, "a.ts"))))
  }

  @Test
  fun `a result written in braces is part of the function's line, its body is not`() {
    val rows = outline(TsParser.parse("function f(): { x: number } { return { x: 1 } }\nfunction g(a: { b: string }): void {}\n", "a.ts"))
    assertEquals(listOf("func f(): { x: number } 1", "func g(a: { b: string }): void 2"), shape(rows))
  }

  @Test
  fun `filtered as typed, a member keeps its owner above it`() {
    val text = "package store\n\ntype Store struct{ links int }\n\nfunc (s *Store) Resolve(id string) {}\n\nfunc (s *Store) expire() {}\n\nvar ErrExpired = 1\n\nfunc New(path string) *Store { return nil }\n"
    val rows = outline(GoParser.parse(text, "store.go"))
    assertEquals(listOf("Store", "expire", "ErrExpired"), outlineFilter(rows, "EXP").map { it.name })
    assertEquals(listOf("store", "Store", "links", "Resolve", "expire", "New"), outlineFilter(rows, "store").map { it.name })
    assertEquals(rows, outlineFilter(rows, " "))
    assertEquals(emptyList<OutlineRow>(), outlineFilter(rows, "zzz"))
  }

  @Test
  fun `the kinds as they are shown`() {
    assertEquals(listOf("func", "func", "type", "interface", "const", "var", "field"),
                 listOf(SymbolKind.FUNCTION, SymbolKind.METHOD, SymbolKind.TYPE, SymbolKind.INTERFACE, SymbolKind.CONSTANT, SymbolKind.VARIABLE, SymbolKind.FIELD).map { kindWord(it) })
  }

  @Test
  fun `the outline of a huge file takes time in proportion`() {
    fun text(count: Int): String {
      val out = StringBuilder("package big\n\n")
      for (i in 0 until count) out.append("type T$i struct{ a$i int }\n\nfunc (t *T$i) M$i(x int) int { return x }\n\n")
      // Every method of one type far from it, and one name declared again and again.
      for (i in 0 until count) out.append("func (t *T0) N$i() {}\n\ntype Same struct{ f$i int }\n\n")
      return out.toString()
    }
    fun measure(count: Int): Pair<Long, Int> {
      val symbols = GoParser.parse(text(count), "big.go")
      outline(symbols)
      val started = System.nanoTime()
      val rows = outline(symbols)
      return (System.nanoTime() - started) / 1_000_000 to rows.size
    }
    val (small, _) = measure(5_000)
    val (large, rows) = measure(20_000)
    assertEquals(20_000 * 6 + 1, rows)
    println("j3 nav outline speed: $rows rows in $large ms (a quarter of them: $small ms)")
    assertTrue(large <= 5_000 && large <= maxOf(300, small * 12), "took $large ms against $small ms")
  }
}
