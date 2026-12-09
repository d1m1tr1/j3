package j3.code.ts

import j3.code.Decl
import j3.code.FileSymbols
import j3.code.Lang
import j3.code.SymbolKind
import j3.code.Use
import j3.code.synthetic
import j3.code.torture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TsParserTest {
  private val d = "$"

  private fun parse(text: String, name: String = "a.ts"): FileSymbols = tsParse(text, name)

  private fun FileSymbols.one(name: String, kind: SymbolKind? = null): Decl =
    decls.single { it.name == name && (kind == null || it.kind == kind) }

  private fun FileSymbols.names(kind: SymbolKind): List<String> = decls.filter { it.kind == kind }.map { it.name }

  private fun FileSymbols.use(name: String): Use = uses.first { it.name == name }

  private val serviceText = "import { Repo } from './repo'\nexport interface Order { id: string }\nexport class Service<T extends Order> {\n  constructor(private repo: Repo) {}\n" +
                            "  place = async (o: T) => { await this.repo.save(o) }\n}\nexport default function main() {}\nconst [a, { b }] = pair"

  @Test
  fun `declarations of a file`() {
    val file = parse(serviceText)
    assertEquals(Lang.TS, file.lang)
    assertFalse(file.broken)
    val order = file.one("Order")
    assertEquals(Triple(SymbolKind.INTERFACE, 2, true), Triple(order.kind, order.line, order.exported))
    val id = file.one("id")
    assertEquals(SymbolKind.FIELD to "Order", id.kind to id.owner)
    val service = file.one("Service")
    assertEquals(SymbolKind.TYPE to 3, service.kind to service.line)
    assertNull(service.scope)
    val repo = file.one("repo", SymbolKind.FIELD)
    assertEquals("Service" to "Repo", repo.owner to repo.type)
    assertEquals("Repo", file.one("repo", SymbolKind.PARAMETER).type)
    val place = file.one("place")
    assertEquals(Triple(SymbolKind.METHOD, "Service", 5), Triple(place.kind, place.owner, place.line))
    val o = file.one("o")
    assertEquals(SymbolKind.PARAMETER to "T", o.kind to o.type)
    assertTrue(serviceText.indexOf("save(o)") in o.scope!!)
    assertFalse(serviceText.indexOf("main") in o.scope!!)
    val t = file.one("T")
    assertEquals(Triple(SymbolKind.TYPE, "Order", true), Triple(t.kind, t.type, t.scope != null))
    val main = file.one("main")
    assertEquals(Triple(SymbolKind.FUNCTION, true, null), Triple(main.kind, main.exported, main.scope))
    assertEquals(listOf("a", "b"), file.names(SymbolKind.CONSTANT), "a const of the file level is a constant")
    assertEquals(listOf("constructor", "place"), file.names(SymbolKind.METHOD))
    val self = file.one("this")
    assertEquals(Triple(SymbolKind.PARAMETER, "Service", service.start), Triple(self.kind, self.type, self.start))
    assertEquals(listOf(Triple(null, "./repo", mapOf("Repo" to "Repo")), Triple("export", "", mapOf("default" to "main"))), file.imports.map { Triple(it.alias, it.target, it.names) })
    assertEquals(listOf("Repo", "./repo", "Order", "Repo", "T", "this", "repo", "save", "o", "pair"), file.uses.map { it.name })
    assertEquals(Use("Repo", serviceText.indexOf("Repo"), "import(./repo)", true), file.uses[0])
    // The module's specifier is a use of the text inside its quotes: a click opens the file.
    assertEquals(Use("./repo", serviceText.indexOf("./repo"), null, false, labels = TS_MODULE_PATH), file.uses[1])
    assertEquals(Use("save", serviceText.indexOf("save"), "this.repo", true), file.use("save"))
    assertEquals(Use("repo", serviceText.indexOf("repo.save"), "this", true), file.use("repo"))
  }

  @Test
  fun `a template string nests and swallows nothing after it`() {
    val file = parse("const s = `a $d{ b ? `c $d{d}` : \"}\" } e`\nafter(s)\n")
    assertFalse(file.broken)
    assertEquals(listOf("b", "d", "after", "s"), file.uses.map { it.name })
  }

  @Test
  fun `every form of import and export`() {
    val text = "import d, { a, b as c, type T, default as e } from './x'\nimport * as ns from \"./y\"\nimport './side'\nimport type { U } from './u'\nimport f = require('./f')\n" +
               "export { a, c as cc }\nexport { g, h as hh, default as i } from './z'\nexport * from './all'\nexport * as space from './sp'\nexport type { U as UU }\n" +
               "export const k = 1, l = 2\nexport function m() {}\nexport default class N {}\n"
    val file = parse(text)
    assertFalse(file.broken)
    assertEquals(
      listOf(
        Triple(null, "./x", mapOf("d" to "default", "a" to "a", "c" to "b", "T" to "T", "e" to "default")), Triple("ns", "./y", emptyMap()), Triple(null, "./side", emptyMap()),
        Triple(null, "./u", mapOf("U" to "U")), Triple("f", "./f", emptyMap()), Triple("export", "", mapOf("a" to "a", "cc" to "c")),
        Triple("export", "./z", mapOf("g" to "g", "hh" to "h", "i" to "default")), Triple("export*", "./all", emptyMap()), Triple("export", "./sp", mapOf("space" to "*")),
        Triple("export", "", mapOf("UU" to "U")), Triple("export", "", mapOf("default" to "N")),
      ),
      file.imports.map { Triple(it.alias, it.target, it.names) },
    )
    assertEquals(listOf("ns", "f"), file.names(SymbolKind.IMPORT))
    assertEquals(listOf("k", "l"), file.names(SymbolKind.CONSTANT))
    assertTrue(file.decls.filter { it.name in setOf("k", "l", "m", "N") }.all { it.exported })
    assertEquals(Use("b", text.indexOf("b as c"), "import(./x)", true), file.use("b"))
    assertEquals(Use("h", text.indexOf("h as hh"), "import(./z)", true), file.use("h"))
    assertEquals(Use("a", text.indexOf("a, c as cc"), null, false), file.uses.last { it.name == "a" })
    assertTrue(file.uses.none { it.name in setOf("cc", "hh", "space", "UU", "from", "type", "default", "as", "require") }, file.uses.map { it.name }.toString())
    val anonymous = parse("export default function () {}\n").one("default")
    assertEquals(Triple(SymbolKind.FUNCTION, true, null), Triple(anonymous.kind, anonymous.exported, anonymous.scope))
    assertEquals(listOf(Triple("export", "", mapOf("default" to "thing"))), parse("const thing = 1\nexport default thing\n").imports.map { Triple(it.alias, it.target, it.names) })
    assertEquals(listOf("default"), parse("export default { a: 1 }\n").decls.filter { it.scope == null && it.owner == null }.map { it.name })
    assertEquals(mapOf("default" to "x"), parse("const x = 1\nexport = x\n").imports.single().names)
  }

  @Test
  fun `classes, interfaces, type aliases, enums and namespaces`() {
    val text = "abstract class A<K, V = string> extends ns.Base<K> implements I, J {\n  static count = 0\n  private readonly map: Map<K, V> = new Map()\n  #secret?: Thing\n  declare other: A | B\n" +
               "  [key: string]: unknown\n  constructor(public name: string, protected readonly store: Store, plain: number) { super() }\n  abstract run(input: K): Promise<V>\n" +
               "  get size(): number { return 0 }\n  set size(v: number) {}\n  static make<T>(x: T): A<T> { return null! }\n  async *each() {}\n  handler = (e: Event) => {}\n  'quoted'() {}\n  static { A.count++ }\n}\n" +
               "interface I extends J, K<string> {\n  a: string\n  b?: Thing<A, B>, c: number;\n  readonly d: ns.Deep\n  m(x: X): Y\n  (call: string): void\n  new (x: number): I\n}\n" +
               "type Alias = Other\ntype Lit = { p: string, q(): void }\ntype Fn<T> = (arg: T) => void\ntype Un = A | B\n" +
               "const enum Color { Red, Green = 'g' }\ndeclare enum Declared { One }\nnamespace Outer {\n  export const inner = 1\n  function hidden() {}\n}\ndeclare module 'mod' {\n  export function ambient(): void\n}\n"
    val file = parse(text)
    assertFalse(file.broken)
    assertEquals(listOf("A", "Alias", "Lit", "Fn", "Un", "Color", "Declared", "Outer"), file.decls.filter { it.kind == SymbolKind.TYPE && it.scope == null }.map { it.name })
    assertEquals(listOf("I"), file.names(SymbolKind.INTERFACE))
    assertEquals("ns.Base", file.one("A").type)
    assertEquals(listOf("Base" to "A", "I" to "A", "J" to "A", "J" to "I", "K" to "I"), file.decls.filter { it.kind == SymbolKind.IMPORT }.map { it.name to it.owner })
    assertEquals(listOf("ns.Base", "I", "J", "J", "K"), file.decls.filter { it.kind == SymbolKind.IMPORT }.map { it.type })
    assertEquals(
      listOf(Triple("count", "A", null), Triple("map", "A", "Map"), Triple("#secret", "A", "Thing"), Triple("other", "A", null), Triple("name", "A", null), Triple("store", "A", "Store"),
             Triple("a", "I", null), Triple("b", "I", "Thing"), Triple("c", "I", null), Triple("d", "I", "ns.Deep"), Triple("p", "Lit", null)),
      file.decls.filter { it.kind == SymbolKind.FIELD }.map { Triple(it.name, it.owner, it.type) },
    )
    assertEquals(
      listOf(Triple("constructor", "A", null), Triple("run", "A", "Promise"), Triple("size", "A", null), Triple("make", "A", "A"), Triple("each", "A", null), Triple("handler", "A", null),
             Triple("m", "I", "Y"), Triple("q", "Lit", null)),
      file.decls.filter { it.kind == SymbolKind.METHOD }.map { Triple(it.name, it.owner, it.type) },
    )
    assertEquals(listOf(Triple("Red", "Color", "Color"), Triple("Green", "Color", "Color"), Triple("One", "Declared", "Declared")), file.decls.filter { it.kind == SymbolKind.CONSTANT }.map { Triple(it.name, it.owner, it.type) })
    assertEquals("Other", file.one("Alias").type)
    assertNull(file.one("Un").type)
    assertEquals(listOf("Outer" to false, null to true), file.decls.filter { it.name == "inner" }.map { it.owner to (it.scope != null) }, "a name of a namespace is its member, and a local inside it")
    assertEquals(listOf("Outer" to false, null to true), file.decls.filter { it.name == "hidden" }.map { it.owner to (it.scope != null) })
    assertNull(file.one("ambient").scope)
    assertEquals(listOf("K", "V", "T", "T"), file.decls.filter { it.kind == SymbolKind.TYPE && it.scope != null }.map { it.name })
    val used = file.uses.map { it.name }
    assertTrue(used.containsAll(listOf("ns", "Base", "I", "J", "Map", "Thing", "Store", "Promise", "Event", "X", "Y", "Other", "A", "B", "Deep")), used.toString())
    assertTrue(used.none { it in setOf("map", "key", "name", "store", "plain", "run", "input", "size", "v", "make", "each", "handler", "e", "a", "b", "c", "d", "m", "call", "p", "q", "arg", "Red", "inner") }, used.toString())
  }

  @Test
  fun `functions, arrows, parameters and where a name is seen`() {
    val text = "var top = 1\nfunction f(a: A, { b, c: [d2] }: Opts, ...rest: number[]): Result<A> {\n  let x = new Thing(), y: Other = make(), z\n  const g = (p, q = p) => p + q\n" +
               "  const h = async r => { var late = r; return late }\n  if (a) { let inner = 1; var hoisted = inner }\n  for (const item of rest) use(item)\n  for (let i = 0; i < 3; i++) { use(i) }\n" +
               "  try { risky() } catch (err) { use(err) }\n  function nested<T>(v: T): T { return v }\n  const named = function self(n) { return self(n) }\n  x = other()\n  return hoisted + x\n}\n" +
               "const arrow = <T,>(v: T): T => v\nconst typed: Handler = (e) => e\nlet later = cond ? (alt) : (v2) => v2\nconst obj = f<A, B>(1), next = 2\n"
    val file = parse(text, "a.tsx")
    assertFalse(file.broken)
    assertEquals(listOf("f", "g", "h", "nested", "named", "self", "arrow"), file.names(SymbolKind.FUNCTION))
    assertEquals(listOf("a", "b", "d2", "rest", "p", "q", "r", "err", "v", "n", "v", "e", "v2"), file.names(SymbolKind.PARAMETER))
    assertEquals(listOf("top", "x", "y", "z", "late", "inner", "hoisted", "item", "i", "later"), file.names(SymbolKind.VARIABLE))
    assertEquals(listOf("typed", "obj", "next"), file.names(SymbolKind.CONSTANT), "a const of the file level is a constant, a local one a variable")
    assertEquals("Result", file.one("f").type)
    assertEquals("A", file.one("a").type)
    assertNull(file.one("x").type, "given another value later, its type is not known")
    assertEquals("Other", file.one("y").type)
    assertEquals("Handler", file.one("typed").type)
    val end = text.indexOf("return hoisted")
    assertTrue(end in file.one("hoisted").scope!!, "var is the function's")
    assertFalse(end in file.one("inner").scope!!, "let is the block's")
    assertFalse(end in file.one("late").scope!!)
    assertTrue(text.indexOf("use(item)") in file.one("item").scope!!)
    assertFalse(text.indexOf("for (let i") in file.one("item").scope!!)
    assertTrue(text.indexOf("use(i)") in file.one("i").scope!!)
    assertTrue(text.indexOf("use(err)") in file.one("err").scope!!)
    assertFalse(end in file.one("err").scope!!)
    assertFalse(end in file.one("q").scope!!)
    assertTrue(text.indexOf("p + q") in file.one("q").scope!!)
    assertNull(file.one("top").scope)
    assertNull(file.one("f").scope)
    assertTrue(file.one("nested").scope != null)
    val used = file.uses.map { it.name }
    assertTrue(used.containsAll(listOf("alt", "cond", "A", "B", "Opts", "Result", "Thing", "Other", "make", "use", "risky", "other", "Handler")), used.toString())
    assertTrue(used.none { it == "c" }, "the key of a pattern is no use")
  }

  @Test
  fun `object literals, this, and what CommonJS exports`() {
    val text = "const api = {\n  count: 0,\n  save(order) { return this.count },\n  load: async (id) => id,\n  nested: { deep() {} },\n  short,\n  [computed]: 1,\n  'quoted': 2,\n  get total() { return 1 },\n}\n" +
               "class C {\n  constructor(repo) {\n    this.repo = repo\n    this.made = new Thing()\n    this.repo = again\n    const helper = function () { return this.lost }\n  }\n}\n" +
               "C.prototype.extra = function () {}\nexports.one = function () {}\nmodule.exports.two = two\nexports.three = 3\n" +
               "module.exports = { four, five: local, six: 6, seven() {} }\n"
    val file = parse(text, "a.js")
    assertEquals(Lang.JS, file.lang)
    assertFalse(file.broken)
    assertEquals("{}", file.one("api").type)
    assertEquals(listOf("count" to SymbolKind.FIELD, "save" to SymbolKind.METHOD, "load" to SymbolKind.METHOD, "nested" to SymbolKind.FIELD, "total" to SymbolKind.METHOD),
                 file.decls.filter { it.owner == "api" }.map { it.name to it.kind })
    assertEquals(listOf("repo" to null, "made" to "new Thing", "extra" to null), file.decls.filter { it.owner == "C" && it.name != "constructor" }.map { it.name to it.type })
    assertEquals(listOf("api", "api", "C", null), file.decls.filter { it.name == "this" }.map { it.type }, "each method of the object has the object as its this, a function a this of its own")
    assertEquals(listOf("one" to SymbolKind.FUNCTION, "three" to SymbolKind.VARIABLE, "six" to SymbolKind.VARIABLE, "seven" to SymbolKind.FUNCTION),
                 file.decls.filter { it.scope == null && it.owner == null && it.name !in setOf("api", "C") }.map { it.name to it.kind })
    assertEquals(listOf(mapOf("two" to "two"), mapOf("four" to "four"), mapOf("five" to "local")), file.imports.filter { it.alias == "export" }.map { it.names })
    val used = file.uses.map { it.name }
    assertTrue(used.containsAll(listOf("short", "computed", "again", "two", "four", "local", "Thing", "lost")), used.toString())
    assertTrue(used.none { it in setOf("save", "load", "nested", "deep", "total", "five", "six", "seven", "one", "three", "extra", "prototype") }, used.toString())
    val required = parse("const a = require('./a')\nconst { b, c: d } = require('./b')\nconst e = require('./e').e2\nlet f = require(name)\nrequire('./g').h()\n", "a.js")
    assertEquals(listOf(Triple("a", "./a", emptyMap()), Triple(null, "./b", mapOf("b" to "b", "d" to "c")), Triple(null, "./e", mapOf("e" to "e2"))),
                 required.imports.map { Triple(it.alias, it.target, it.names) })
    assertEquals(listOf("a" to SymbolKind.IMPORT, "f" to SymbolKind.VARIABLE), required.decls.map { it.name to it.kind })
    assertEquals(Use("h", 0, "require(./g)", true), required.use("h").copy(start = 0))
    assertEquals(Use("c", 0, "require(./b)", true), required.use("c").copy(start = 0))
  }

  @Test
  fun `uses carry what stands before the dot`() {
    val text = "a.b.c()\nthis.x.y\nf().g\nh[0].lost\nnew K().m\nu?.v!.w\nsuper.s()\nlabel: for (;;) break label\nvalue as Type\ntypeof thing\nx = { key: val, sh }\nfoo<Bar>(baz)\ns.t().u\n"
    val file = parse(text)
    fun q(name: String) = file.use(name).let { it.qualifier to it.member }
    assertEquals("a" to true, q("b"))
    assertEquals("a.b" to true, q("c"))
    assertEquals("this.x" to true, q("y"))
    assertEquals("f()" to true, q("g"))
    assertEquals(null to true, q("lost"))
    assertEquals("new K" to true, q("m"))
    assertEquals("u" to true, q("v"))
    assertEquals("u.v" to true, q("w"))
    assertEquals("super" to true, q("s"))
    assertEquals("s.t()" to true, q("u").let { file.uses.last { use -> use.name == "u" }.let { it.qualifier to it.member } })
    assertEquals(null to false, q("Type"))
    val used = file.uses.map { it.name }
    assertTrue(used.containsAll(listOf("a", "this", "f", "h", "K", "value", "thing", "x", "val", "sh", "foo", "Bar", "baz")), used.toString())
    assertTrue(used.none { it in setOf("label", "as", "typeof", "key", "new", "super", "for", "break") }, used.toString())
  }

  @Test
  fun `JSX names components, attributes and code in braces`() {
    val text = "const el = <Panel title={name} onClose={() => close(id)}>\n  text is no code {count}\n  <ui.Row key=\"k\" {...rest} />\n  <div className={cls}>x</div>\n  <>{a < b ? <A/> : null}</>\n</Panel>\n" +
               "const g = <T,>(v: T) => v\nconst cmp = a < b\n"
    val file = parse(text, "a.tsx")
    assertFalse(file.broken)
    val used = file.uses.map { it.name to it.qualifier }
    assertEquals(listOf("Panel" to null, "title" to null, "name" to null, "onClose" to null, "close" to null, "id" to null, "count" to null, "ui" to null, "Row" to "ui", "key" to null,
                        "rest" to null, "cls" to null, "a" to null, "b" to null, "A" to null, "Panel" to null, "T" to null, "v" to null, "a" to null, "b" to null), used)
    assertTrue(file.use("title").member && file.use("onClose").member, "an attribute is a member of what the component takes")
    assertFalse(file.use("Panel").member)
    assertEquals(listOf("el", "g", "T", "v", "cmp"), file.decls.map { it.name })
    assertEquals(listOf("Panel"), parse("x = <Panel/>", "a.jsx").uses.map { it.name }.drop(1))
    assertEquals(listOf("Panel", "y"), parse("x = <Panel>y", "a.ts").uses.map { it.name }.drop(1), "no JSX in a .ts file")
  }

  @Test
  fun `a half-written file still gives what follows`() {
    val file = parse("export class A {\n  first() {\n    if (x) {\n      const y = 'open\n  }\n  second() { return 1 }\n}\nexport function after() {}\n")
    assertTrue(file.broken)
    assertTrue(file.decls.any { it.name == "first" && it.owner == "A" })
    assertTrue(parse("function f() {").broken)
    assertTrue(parse("f(").broken)
    assertTrue(parse(") ").broken)
    assertTrue(parse("x = <div>", "a.tsx").broken)
    assertFalse(parse("function f() {}\n").broken)
  }

  private val code = TS_SHOP.filterKeys { it.endsWith(".ts") || it.endsWith(".tsx") || it.endsWith(".js") || it.endsWith(".jsx") }

  @Test
  fun `every prefix of every fixture file parses`() {
    for ((path, text) in code) {
      parse(text, path)
      assertFalse(parse(text, path).broken, path)
      var length = 0
      while (length <= text.length) {
        val prefix = text.substring(0, length)
        var best = Long.MAX_VALUE
        var found: FileSymbols? = null
        // The best of three: a pause of the machine is not the parser's time.
        repeat(3) {
          if (best > 20_000_000) {
            val started = System.nanoTime()
            found = parse(prefix, path)
            best = minOf(best, System.nanoTime() - started)
          }
        }
        assertTrue(best <= 20_000_000) { "$path cut at $length took ${best / 1_000_000} ms" }
        assertTrue(found!!.decls.all { it.start <= prefix.length })
        length += 7
      }
      // Cut after a declaration of the file level that is whole, the file is whole; cut inside its braces, it is not.
      var at = text.indexOf("\n}\n")
      while (at >= 0) {
        assertFalse(parse(text.substring(0, at + 3), path).broken) { "$path cut after the brace at $at" }
        assertTrue(parse(text.substring(0, at + 1), path).broken) { "$path cut before the brace at $at" }
        at = text.indexOf("\n}\n", at + 1)
      }
    }
  }

  private val pieces = listOf(
    "function ", "function f(", "class A extends B {", "interface I {", "type T = ", "enum E {", "namespace N {", "import { a } from 'x'\n", "import * as n from ", "export default ", "export * from 'y'\n",
    "export { a as b }", "const x = ", "let { a, b: [c] } = ", "var v;", "(a, b) => ", "a => ", "async ", "<T,>(x: T) => ", "<div>", "</div>", "<A b={", "/>", "<>", "</>", "{...p}", "`t \${", "}`", "`", "'s", "\"d",
    "/re/g", "/", "/* c", "// c\n", "\n", "{", "}", "(", ")", "[", "]", ",", ";", ".", "?.", ":", "?", "=", "=>", "<", ">", "...", "@dec", "#priv", "this.x = ", "x.prototype.y = ", "module.exports = {",
    "exports.a = ", "require('x')", "require('x').y", "new A(", "a.b.c", "x: Map<K, V>", "f<A, B>(", "static ", "get x() {", "constructor(private a: A) {", "catch (e) {", "for (const x of y) ", "é", "\u0000",
    "0x1F", "1.5e+3", "1_000n", "\\", "a ? b : c", "x as T", "!", "++", "case 1:", "label:", "declare module 'm' {", "abstract ", "x = y\n",
  )

  @Test
  fun `nothing makes the parser fall over`() {
    torture({ tsParse(it, "a.ts") }, code.filterKeys { it.endsWith(".ts") }.values.toList(), pieces)
    torture({ tsParse(it, "a.tsx") }, code.filterKeys { it.endsWith("x") }.values.toList(), pieces)
    torture({ tsParse(it, "a.js") }, code.filterKeys { it.endsWith(".js") }.values.toList(), pieces)
  }

  @Test
  fun `the wrapped parser answers even when its insides fail`() {
    val file = TsParser.parse("export function a() {}\n", "a.mts")
    assertEquals(listOf("a"), file.decls.map { it.name })
    assertEquals(Lang.TS, file.lang)
    assertEquals(Lang.JS, TsParser.parse("", "a.cjs").lang)
  }

  @Test
  fun `speed on a synthetic corpus`() {
    val samples = code.filterKeys { it.endsWith(".ts") || it.endsWith(".tsx") }.values.map { it.replace("save", "saveNAME").replace("Service", "ServiceNAME") }
    val files = (0 until 300).map { synthetic(samples, 8_000, it) }
    for (file in files.take(40)) parse(file, "a.tsx")
    val bytes = files.sumOf { it.length.toLong() }
    val started = System.nanoTime()
    var names = 0
    for (file in files) names += parse(file, "a.tsx").decls.size
    val seconds = (System.nanoTime() - started) / 1e9
    println("j3 nav speed ts: ${files.size} files, ${bytes / 1_000} kB, ${"%.0f".format(files.size / seconds)} files/s, ${"%.1f".format(bytes / 1e6 / seconds)} MB/s, $names declarations")
    assertTrue(names > files.size * 20, "the corpus is parsed, not passed over")
    assertTrue(bytes / 1e6 / seconds > 1.0, "slower than 1 MB/s")
  }

  /**
   * Fails when the time of [work] grows much faster than its size. It runs [work] for [small] and for four times [small].
   * A scan to the end for each token grows 16 times, and a scan in proportion grows 4 times. A size is timed by batches
   * of runs of at least 50 ms each, so that no time is too short to trust. The best of three batches counts, after a
   * warm-up. The limit is 9 times: a slow machine slows both sizes alike, so no fixed time is used.
   */
  private fun assertInProportion(name: String, small: Int, work: (Int) -> Unit) {
    fun batch(size: Int): Double {
      var runs = 0
      val started = System.nanoTime()
      do {
        work(size)
        runs++
      }
      while (System.nanoTime() - started < 50_000_000L)
      return (System.nanoTime() - started).toDouble() / runs
    }
    fun best(size: Int): Double = (1..3).minOf { batch(size) }
    work(small / 10)
    val short = best(small)
    val long = best(small * 4)
    val growth = long / short
    assertTrue(growth <= 9.0) { "$name: four times the size took ${"%.1f".format(growth)} times as long (${(short / 1e6).toLong()} ms, ${(long / 1e6).toLong()} ms)" }
  }

  @Test
  fun `shapes that invite a scan to the end take time in proportion`() {
    val inputs = listOf<Pair<String, (Int) -> String>>(
      "nested patterns" to { n -> "let [".repeat(n * 6 / 10) + "]".repeat(n * 6 / 10) },
      "types without end" to { n -> "const x: ".repeat(n) },
      "values without end" to { n -> "const x = ".repeat(n) },
      "imports without end" to { n -> "import { ".repeat(n) },
      "arrows in arrows" to { n -> "a => ".repeat(n * 3 / 2) },
      "members without end" to { n -> "class A { " + "m(): T ".repeat(n) },
      "angles" to { n -> "f<a, ".repeat(n * 3 / 2) },
      "regular expressions that are none" to { n -> "/[".repeat(n * 3) },
      "tags" to { n -> "x = " + "<a b={".repeat(n) },
    )
    parse("const a = 1\n", "a.tsx")
    // The largest size, four times the one given, is what the shapes had before: 100000 of the most.
    for ((name, text) in inputs) assertInProportion(name, 25_000) { n -> parse(text(n), "a.tsx") }
  }

  @Test
  fun `the check of proportion fails for a scan to the end for each token`() {
    // A stub that does work for each pair of tokens: four times the size is 16 times the time.
    val quadratic = org.junit.jupiter.api.Assertions.assertThrows(AssertionError::class.java) {
      assertInProportion("a stub", 8_000) { n -> var sum = 0L; for (i in 0 until n) for (j in 0 until n) sum += i xor j; if (sum == 42L) println() }
    }
    assertTrue(quadratic.message!!.startsWith("a stub: four times the size took")) { quadratic.message!! }
    assertInProportion("a linear stub", 2_000) { n -> var sum = 0L; for (i in 0 until n * 1_000) sum += i xor 7; if (sum == 42L) println() }
  }
}
