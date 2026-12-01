package j3.code.swift

import j3.code.Decl
import j3.code.FileSymbols
import j3.code.SymbolKind
import j3.code.TokKind
import j3.code.synthetic
import j3.code.torture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SwiftParserTest {
  private val d = "$"

  private fun parse(text: String): FileSymbols = swiftParse(text)

  private fun FileSymbols.one(name: String, kind: SymbolKind? = null): Decl =
    decls.single { it.name == name && (kind == null || it.kind == kind) }

  private fun FileSymbols.use(name: String) = uses.single { it.name == name }

  private val shop = "import Foundation\n\npublic struct Order: Codable {\n    public let id: Int\n    var items: [Item] = []\n\n" +
                     "    public init(id: Int) { self.id = id }\n\n    func total(with tax: Double = 0, _ extra: Int...) -> Money {\n        return Money(items.count)\n    }\n}\n\n" +
                     "func helper() -> Int { 1 }\n\nlet limit = 5\nvar shared = Order(id: 1)\n"

  @Test
  fun `declarations of a file`() {
    val file = parse(shop)
    assertFalse(file.broken)
    assertEquals(listOf("Foundation"), file.imports.map { it.target })
    val order = file.one("Order")
    assertEquals(Triple(SymbolKind.TYPE, 3, true), Triple(order.kind, order.line, order.exported))
    assertEquals("public struct Order: Codable {", order.head)
    val codable = file.one("Codable")
    assertEquals(Triple(SymbolKind.IMPORT, "Order", "Codable"), Triple(codable.kind, codable.owner, codable.type))
    val id = file.one("id", SymbolKind.FIELD)
    assertEquals(Triple("Order", "Int", true), Triple(id.owner, id.type, id.exported))
    assertFalse(file.one("items").exported)
    val init = file.one("init")
    assertEquals(listOf(SymbolKind.METHOD, "Order", "Order", "id:"), listOf(init.kind, init.owner, init.type, init.labels))
    val total = file.one("total")
    assertEquals(listOf(SymbolKind.METHOD, "Order", "Money", "with= _*", 9), listOf(total.kind, total.owner, total.type, total.labels, total.line))
    assertNull(total.scope)
    val tax = file.one("tax")
    assertEquals(SymbolKind.PARAMETER to "Double", tax.kind to tax.type)
    assertTrue(shop.indexOf("return Money") in tax.scope!!)
    assertFalse(shop.indexOf("helper") in tax.scope!!)
    assertTrue(file.decls.none { it.name == "with" }, "a label is no name of its own")
    val self = file.one("self")
    assertEquals(listOf(SymbolKind.PARAMETER, "Order", order.start), listOf(self.kind, self.type, self.start))
    assertTrue(shop.indexOf("self.id") in self.scope!! && shop.indexOf("helper") !in self.scope!!)
    assertEquals(Triple(SymbolKind.FUNCTION, "Int", ""), file.one("helper").let { Triple(it.kind, it.type, it.labels) })
    assertEquals(SymbolKind.CONSTANT, file.one("limit").kind)
    assertEquals(SymbolKind.VARIABLE to "=Order()", file.one("shared").let { it.kind to it.type })
    val count = file.use("count")
    assertEquals(Triple("items", true, null), Triple(count.qualifier, count.member, count.labels))
    assertEquals(Triple(SWIFT_IMPLICIT, true, "_"), file.uses.last { it.name == "Money" }.let { Triple(it.qualifier, it.member, it.labels) })
    assertEquals(Triple(SWIFT_IMPLICIT, true, null), file.use("items").let { Triple(it.qualifier, it.member, it.labels) })
    assertEquals(Triple(null, false, "id"), file.uses.last { it.name == "Order" }.let { Triple(it.qualifier, it.member, it.labels) })
    assertTrue(file.uses.none { it.name == "with" || it.name == "extra" || it.name == "public" || it.name == "let" })
  }

  @Test
  fun `types, their kinds and what they take after, nested types and extensions`() {
    val text = "protocol Shape: AnyObject { associatedtype Unit: Hashable\n  var name: String { get set }\n  func area() -> Double\n}\n" +
               "enum Kind: String { case round, flat(edges: Int)\n  indirect case both(Kind, Kind)\n  var plain: Bool { self == .round }\n}\n" +
               "actor Counter { var n = 0 }\nfinal class Box<T: Shape, U>: Base, Shape where U: Equatable {\n  struct Inner { let v: T }\n  typealias Pair = (T, U)\n  static let zero = 0\n}\n" +
               "extension Box.Inner: CustomStringConvertible { var description: String { \"\" } }\nextension Array where Element == Int { func sum() -> Int { 0 } }\n"
    val file = parse(text)
    assertFalse(file.broken)
    assertEquals(SymbolKind.INTERFACE, file.one("Shape", SymbolKind.INTERFACE).kind)
    assertEquals(Triple(SymbolKind.TYPE, "Shape", "Hashable"), file.one("Unit").let { Triple(it.kind, it.owner, it.type) })
    assertEquals(SymbolKind.FIELD to "Shape", file.one("name").let { it.kind to it.owner })
    assertEquals(SymbolKind.METHOD to "Shape", file.one("area").let { it.kind to it.owner })
    for (case in listOf("round", "flat", "both")) assertEquals(Triple(SymbolKind.CONSTANT, "Kind", "Kind"), file.one(case).let { Triple(it.kind, it.owner, it.type) })
    assertTrue(file.decls.none { it.name == "edges" }, "the label of what a case carries is no name")
    assertEquals(listOf("Kind"), file.decls.filter { it.kind == SymbolKind.IMPORT && it.name == "String" }.map { it.owner })
    assertEquals(SymbolKind.TYPE, file.one("Counter").kind)
    assertEquals("Counter", file.one("n").owner)
    assertEquals(setOf("Base", "Shape"), file.decls.filter { it.kind == SymbolKind.IMPORT && it.owner == "Box" }.map { it.name }.toSet())
    val t = file.one("T")
    assertEquals(Triple(SymbolKind.TYPE, "Shape", true), Triple(t.kind, t.type, t.scope != null && text.indexOf("let v: T") in t.scope!!))
    assertEquals(SymbolKind.TYPE to "Box", file.one("Inner").let { it.kind to it.owner })
    assertEquals("Box.Inner", file.one("v").owner)
    assertEquals("Box", file.one("Pair").owner)
    assertEquals("Box.Inner", file.one("description", SymbolKind.FIELD).owner, "an extension's members are the extended type's")
    assertEquals(listOf("Box.Inner"), file.decls.filter { it.kind == SymbolKind.IMPORT && it.name == "CustomStringConvertible" }.map { it.owner })
    assertEquals("Array", file.one("sum").owner)
    assertEquals(setOf("Shape", "Kind", "Counter", "Box", "Box.Inner", "Array"), file.decls.filter { it.name == "self" || it.name == SWIFT_EXTENDED }.map { it.type }.toSet())
    assertEquals(setOf("Box.Inner", "Array"), file.decls.filter { it.name == SWIFT_EXTENDED }.map { it.type }.toSet(), "an extension's mark is not called self")
    val round = file.uses.single { it.name == "round" }
    assertEquals(".?self" to true, round.qualifier to round.member, "compared with: most often a case of what that is")
  }

  @Test
  fun `properties, what watches them and what they are worked out by`() {
    val text = "class A {\n  @Published var count: Int = 0 {\n    willSet { print(newValue) }\n    didSet(old) { print(old, oldValue) }\n  }\n" +
               "  var double: Int { get { count * 2 } set { count = newValue / 2 } }\n  lazy var made: Maker = { Maker() }()\n  let (x, y) = pair()\n  private(set) var a = 1, b: B = .init()\n" +
               "  subscript(i: Int) -> Int { i }\n}\n"
    val file = parse(text)
    assertFalse(file.broken)
    assertEquals(listOf("count", "double", "made", "x", "y", "a", "b"), file.decls.filter { it.kind == SymbolKind.FIELD }.map { it.name })
    assertEquals("Maker", file.one("made").type)
    assertEquals("B", file.one("b").type)
    assertEquals(2, file.decls.count { it.name == "newValue" && it.kind == SymbolKind.PARAMETER })
    assertEquals(0, file.decls.count { it.name == "oldValue" }, "a didSet that names what it is handed has no oldValue")
    assertEquals(SymbolKind.PARAMETER, file.one("old").kind)
    assertTrue(file.uses.none { it.name in setOf("willSet", "didSet", "get", "set", "lazy", "private") }, file.uses.joinToString { it.name })
    assertTrue(file.uses.filter { it.name == "newValue" || it.name == "old" }.all { !it.member }, "what an accessor is handed is its own name")
    assertEquals(SWIFT_IMPLICIT, file.uses.first { it.name == "count" }.qualifier)
    assertEquals("Published", file.uses.first().name)
    assertEquals(SymbolKind.METHOD, file.one("subscript").kind)
  }

  @Test
  fun `what statements bind and how far it is seen`() {
    val text = "func f(_ a: A?, list: [B]) {\n  guard let a, let b = a.b else { return }\n  if let c = b.c, c.ok { use(c) } else { miss() }\n  if case .some(let e) = a { use(e) }\n" +
               "  for (i, item) in list.enumerated() where item.ok { use(i, item) }\n  for x in xs { use(x) }\n  while let n = next() { use(n) }\n" +
               "  switch b {\n  case .one(let p), .two(let p):\n    let inCase = p\n    use(inCase)\n  case let .three(q, r) where q > r:\n    use(q, r, inCase)\n  default: break\n  }\n" +
               "  do { try risky() } catch let err as E { use(err) } catch { use(error) }\n  outer: for z in zs { break outer }\n  after(a, b)\n}\n"
    val file = parse(text)
    assertFalse(file.broken)
    fun seen(name: String, at: String): Boolean = file.decls.any { it.name == name && it.scope != null && text.indexOf(at) in it.scope!! }
    assertTrue(seen("a", "after(a, b)") && seen("b", "after(a, b)"), "what a guard binds is seen to the end of the block")
    assertEquals(3, file.decls.count { it.name == "a" }, "the parameter, and what the guard binds: in its later conditions, and after it")
    assertTrue(seen("c", "c.ok") && seen("c", "use(c)") && !seen("c", "miss()") && !seen("c", "b.c"))
    assertTrue(seen("e", "use(e)") && !seen("e", "for (i"))
    assertTrue(seen("i", "use(i, item)") && seen("item", "item.ok") && !seen("item", "list.enumerated"))
    assertTrue(seen("x", "use(x)") && seen("n", "use(n)"))
    assertEquals(2, file.decls.count { it.name == "p" })
    assertTrue(seen("inCase", "use(inCase)") && !seen("inCase", "use(q, r, inCase)"), "what a case declares is not seen in the next")
    assertTrue(seen("q", "q > r") && seen("r", "use(q, r") && !seen("q", "default"))
    assertTrue(seen("err", "use(err)") && seen("error", "use(error)") && !seen("error", "use(err)"))
    assertTrue(file.uses.none { it.name == "outer" }, "a statement's label is no name")
    assertEquals(".b", file.uses.first { it.name == "one" }.qualifier)
    assertEquals(".a", file.uses.first { it.name == "some" }.qualifier)
    assertEquals("=a!", file.decls.first { it.name == "a" && it.kind == SymbolKind.VARIABLE }.type)
    assertEquals(listOf("=a.b!"), file.decls.filter { it.name == "b" }.map { it.type }, "the last condition of a guard has none after it")
    val b = file.decls.filter { it.name == "b" }
    assertTrue(b.none { text.indexOf("return }") in it.scope!! } && b.any { text.indexOf("after(a, b)") in it.scope!! }, "bound by a guard it is not seen in the else")
    assertEquals("A?", file.one("a", SymbolKind.PARAMETER).type)
  }

  @Test
  fun `closures, what they take in, and the names without a declaration`() {
    val text = "class V {\n  var items: [I] = []\n  func run() {\n    let f = { [weak self, n = items.count] (a: Int, b) -> Int in a + b + n + (self?.items.count ?? 0) }\n" +
               "    items.forEach { item in show(item) }\n    items.map { ${d}0.name }\n    let g: (Int) -> Int = { x in x }\n    do { for y in ys { use(y) } }\n    call(with: items) { first, _ in first }\n  }\n}\n"
    val file = parse(text)
    assertFalse(file.broken)
    assertEquals(SymbolKind.VARIABLE to "=items.count", file.one("n").let { it.kind to it.type })
    assertEquals(SymbolKind.PARAMETER to "Int", file.one("a").let { it.kind to it.type })
    for (name in listOf("b", "item", "x", "first")) assertEquals(SymbolKind.PARAMETER, file.one(name).kind, name)
    assertEquals(SymbolKind.VARIABLE, file.one("y").kind, "the in of a loop inside a block is no closure's")
    assertTrue(file.uses.filter { it.name == "self" }.all { !it.member })
    assertEquals(null to false, file.use("${d}0").let { it.qualifier to it.member })
    assertEquals("${d}0", file.use("name").qualifier)
    assertEquals(SWIFT_IMPLICIT to "_", file.use("show").let { it.qualifier to it.labels })
    assertEquals("with +", file.use("call").labels)
    assertTrue(file.uses.none { it.name == "weak" || it.name == "with" })
    assertEquals(listOf("self?.items"), file.uses.filter { it.name == "count" && it.qualifier != "items" }.map { it.qualifier })
  }

  @Test
  fun `strings, their interpolations, raw and many-lined ones, comments in comments`() {
    val q = "\"\"\""
    val text = "let a = \"x \\(one(\"y \\(two) z\")) w\"\nlet b = #\"raw \\(no) \\#(yes) \"q\" \"#\nlet c = $q\n  line \\(three)\n  func fake() {}\n  $q\n/* outer /* inner */ still(comment) */ let e = four\n" +
               "let f = \"\\\\(notOne)\"\nlet g = \"\\\"\\(five)\\\"\"\n"
    val file = parse(text)
    assertFalse(file.broken)
    assertEquals(listOf("one", "two", "yes", "three", "four", "five"), file.uses.map { it.name })
    assertEquals(listOf("a", "b", "c", "e", "f", "g"), file.decls.map { it.name })
    assertTrue(swiftLex("let a = \"open").open)
    assertTrue(swiftLex("let a = $q\nopen").open)
    assertTrue(swiftLex("/* /* */ open").open)
    assertTrue(swiftLex("let a = \"x \\(y").open)
    assertFalse(swiftLex("let a = \"x\" // \"\n").open)
    val tokens = swiftTokens("a\n  .b\nc\n+ d\n-e")
    assertEquals(2, tokens.count { it.kind == TokKind.SEMI }, "a line that starts with a dot or a spaced operator goes on; one that starts with a sign does not")
  }

  @Test
  fun `both branches of a condition are read and marked`() {
    val text = "#if DEBUG\nfunc log(_ m: String) {}\nlet level = 2\n#elseif os(Linux)\nfunc log(_ m: String) {}\n#else\nfunc log(_ m: String) {}\n#endif\nfunc plain() {}\n" +
               "struct S {\n#if DEBUG\n  var extra = 1\n#endif\n  var always = 2\n}\n"
    val file = parse(text)
    assertFalse(file.broken)
    assertEquals(listOf("#_:", "#_:", "#_:"), file.decls.filter { it.name == "log" }.map { it.labels })
    assertEquals("#", file.one("level").labels)
    assertEquals("", file.one("plain").labels)
    assertEquals("#", file.one("extra").labels)
    assertNull(file.one("always").labels)
    assertTrue(file.uses.none { it.name == "DEBUG" || it.name == "os" || it.name == "Linux" })
  }

  @Test
  fun `labels of a call, words that are labels, and names in backticks`() {
    val text = "func f() {\n  move(from: a, to: b)\n  stride(from: 0, to: 9, by: 2)\n  value(for: key, in: box, default: 1, where: ok)\n  make()\n  plainRef(make)\n  let `default` = `class`.`init`\n  x.run(1, 2) { }\n}\n"
    val file = parse(text)
    assertFalse(file.broken)
    assertEquals("from to", file.use("move").labels)
    assertEquals("from to by", file.use("stride").labels)
    assertEquals("for in default where", file.use("value").labels)
    assertEquals("", file.uses.first { it.name == "make" }.labels)
    assertNull(file.uses.last { it.name == "make" }.labels)
    assertEquals("_ _ +", file.use("run").labels)
    assertEquals(listOf("a", "b", "key", "box", "ok"), file.uses.filter { it.name in setOf("a", "b", "key", "box", "ok", "from", "to", "by", "for", "in") }.map { it.name })
    assertEquals(1, file.decls.count { it.name == "default" })
    assertEquals("class", file.use("class").name)
    assertTrue(swiftLabelsFit("from to", "from: to:") && !swiftLabelsFit("from", "from: to:") && swiftLabelsFit("from", "from: to="))
    assertTrue(swiftLabelsFit("", "") && swiftLabelsFit("", "a= b*") && !swiftLabelsFit("_", ""))
    assertTrue(swiftLabelsFit("_ _ _", "_*") && swiftLabelsFit("_ _ sep", "_* sep:") && swiftLabelsFit("a +", "a: done:") && swiftLabelsFit("+", "done:"))
    assertFalse(swiftLabelsFit("b", "a: b:"))
  }

  private fun open(text: String): Boolean {
    val lexed = swiftLex(text)
    if (lexed.open) return true
    val stack = ArrayList<Char>()
    for (token in lexed.tokens) {
      if (token.kind != TokKind.PUNCT || token.end - token.start != 1) continue
      when (val c = text[token.start]) {
        '(', '[', '{' -> stack += c
        ')', ']', '}' -> {
          val want = when (c) { ')' -> '('; ']' -> '['; else -> '{' }
          if (stack.isEmpty() || stack.removeLast() != want) return true
        }
      }
    }
    return stack.isNotEmpty()
  }

  private val sources = (SWIFT_NOTES + SWIFT_KIT).filterKeys { it.endsWith(".swift") }

  @Test
  fun `every prefix of every fixture file parses`() {
    for ((path, text) in sources) {
      parse(text)
      assertFalse(parse(text).broken, path)
      var length = 0
      while (length <= text.length) {
        val prefix = text.substring(0, length)
        var best = Long.MAX_VALUE
        var found: FileSymbols? = null
        // The best of three: a pause of the machine is not the parser's time.
        repeat(3) {
          if (best > 20_000_000) {
            val started = System.nanoTime()
            found = parse(prefix)
            best = minOf(best, System.nanoTime() - started)
          }
        }
        assertTrue(best <= 20_000_000) { "$path cut at $length took ${best / 1_000_000} ms" }
        assertEquals(open(prefix), found!!.broken) { "$path cut at $length: broken only where a brace, string or comment is open" }
        length += 7
      }
    }
  }

  private val pieces = listOf(
    "func ", "func f(_ a: Int, b c: String = \"\") -> T {", "class A: B {", "struct ", "enum E { case a, b(Int) ", "protocol P { var x: Int { get } ", "extension A.B where T: C {", "actor ",
    "let ", "var x: Int { didSet {", "if let a = b, case .c(let d) = e {", "guard let x else {", "for (i, x) in xs where x {", "switch x {", "case .a(let b), .c:", "case let .d(e, f) where e:",
    "default:", "} else {", "do {", "} catch let e as E {", "} catch {", "{ [weak self, a = b] (x: Int) -> Int in ", "{ a, b in ", "{ ${d}0 + ${d}1 }", "\"str", "\"a \\(b ", "\\(", "#\"raw", "\"\"\"",
    "/* c", "*/", "// c\n", "\n", "{", "}", "(", ")", "[", "]", "<", ">", ",", ";", ".", ":", "...", "->", "?", "!", "??", "=", "==", "@", "#", "é", "\u0000", "`",
    "#if DEBUG\n", "#else\n", "#endif\n", "import A\n", "return ", "typealias T = ", "associatedtype A: B ", "init?(", "subscript(i: Int) -> T {", "self.", "Self", "super.init()", "a.b.c", "x?.y!.z",
    "try await ", "async let ", "@objc(", "@available(iOS 13, *) ", "@Published ", "private(set) ", "f(a: 1, b: 2) { }", "Dictionary<String, [Int]>", "A<B<C>>", "some View ", "any P ", "inout ",
    "0x1F", "1.5e+3", "1_000", "\\", "_", "x = .y", "a == .b", "set { ", "willSet(v) { ", "indirect case ", "where ", "in ", "as? T ", "is T ", "weak var ", "lazy var ", "static let ", "outer: for ",
  )

  @Test
  fun `nothing makes the parser fall over`() {
    torture(::swiftParse, sources.values.toList(), pieces)
  }

  @Test
  fun `the wrapped parser answers even when its insides fail`() {
    val file = SwiftParser.parse("func a() {}\n", "a.swift")
    assertEquals(listOf("a"), file.decls.map { it.name })
  }

  @Test
  fun `speed on a synthetic corpus`() {
    val samples = sources.values.map { it.replace("save", "saveNAME").replace("Note", "NoteNAME") }
    val files = (0 until 300).map { synthetic(samples, 8_000, it) }
    for (file in files.take(40)) parse(file)
    val bytes = files.sumOf { it.length.toLong() }
    val started = System.nanoTime()
    var names = 0
    for (file in files) names += parse(file).decls.size
    val seconds = (System.nanoTime() - started) / 1e9
    println("j3 nav speed swift: ${files.size} files, ${bytes / 1_000} kB, ${"%.0f".format(files.size / seconds)} files/s, ${"%.1f".format(bytes / 1e6 / seconds)} MB/s, $names declarations")
    assertTrue(bytes / 1e6 / seconds > 1.0, "slower than 1 MB/s")
  }

  @Test
  fun `many local names and deep heads take time in proportion`() {
    val count = 60_000
    val text = StringBuilder("func f() {\n")
    for (i in 0 until count) text.append("  let a").append(i % 50).append(" = a").append((i + 1) % 50).append("\n")
    for (i in 0 until count / 10) text.append("  if let x = y { switch x { case .a(let x): use(x)\n")
    val source = text.toString()
    parse("func f() {}\n")
    val started = System.nanoTime()
    val file = parse(source)
    val took = (System.nanoTime() - started) / 1_000_000
    println("j3 nav swift many locals: $took ms")
    assertTrue(file.decls.size >= count)
    assertTrue(took <= 3_000) { "took $took ms" }
  }

  @Test
  fun `cases that never end their line are read in time in proportion to the text`() {
    val text = "enum E {\n" + "case a +\n".repeat(100_000) + "}\nstruct After {}\n"
    val began = System.nanoTime()
    val file = swiftParse(text)
    val took = (System.nanoTime() - began) / 1_000_000
    assertTrue(took < 3_000, "took $took ms")
    assertTrue(file.decls.any { it.name == "After" })
  }

  @Test
  fun `a raw string of any number of hashes is one string, and a long run of hashes is read once`() {
    val hashes = "#".repeat(17)
    val text = "let victim = 0\nlet text = $hashes\"a \"${"#".repeat(16)} victim \"$hashes\nlet after = victim\n"
    val file = swiftParse(text)
    assertEquals(listOf(text.lastIndexOf("victim")), file.uses.filter { it.name == "victim" }.map { it.start }, "what stands in the string is no name")
    val began = System.nanoTime()
    swiftParse("let a = " + "#".repeat(400_000) + "\nlet b = 1\n")
    val took = (System.nanoTime() - began) / 1_000_000
    assertTrue(took < 3_000, "took $took ms")
  }
}
