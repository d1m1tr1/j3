package j3.code.ts

import j3.code.IndexLimits
import j3.code.Resolution
import j3.code.indexOfTexts
import j3.code.offsetOf
import j3.code.resolve
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TsRulesTest {
  private fun click(files: Map<String, String>, file: String, at: String, on: String): Resolution {
    val view = indexOfTexts("/p", files) { TsParser }
    val text = files.getValue(file)
    return resolve(listOf(view), file, TsParser.parse(text, file), offsetOf(text, at, on), TsRules, IndexLimits())
  }

  private fun place(found: Resolution): String? = (found as? Resolution.Exact)?.target?.let { "${it.relative}:${it.decl.line}" }

  @Test
  fun `a package's own name that leads nowhere is nothing, also through a re-export`() {
    val files = mapOf("package.json" to "{}", "barrel.ts" to "export { f } from '#missing'\n", "use.ts" to "import { f } from './barrel'\nf()\n")
    assertEquals(Resolution.Nothing, click(files, "use.ts", "f()", "f"))
  }

  @Test
  fun `a default export in each of its forms`() {
    val files = mapOf(
      "named.ts" to "export default function run() {}\n",
      "nameless.ts" to "export default () => 1\n",
      "later.ts" to "class Later {}\nexport default Later\n",
      "listed.ts" to "const value = 1\nexport { value as default, value }\n",
      "assigned.ts" to "function old() {}\nexport = old\n",
      "use.ts" to "import a from './named'\nimport b from './nameless'\nimport c from './later'\nimport d, { value } from './listed'\nimport e from './assigned'\na(); b(); c; d; e(); value\n",
    )
    assertEquals("named.ts:1", place(click(files, "use.ts", "a(); b()", "a")))
    assertEquals("nameless.ts:1", place(click(files, "use.ts", "a(); b()", "b")))
    assertEquals("later.ts:1", place(click(files, "use.ts", "c; d;", "c")))
    assertEquals("listed.ts:1", place(click(files, "use.ts", "c; d;", "d")))
    assertEquals("assigned.ts:1", place(click(files, "use.ts", "e(); value", "e")))
    assertEquals("listed.ts:1", place(click(files, "use.ts", "e(); value", "value")))
  }

  @Test
  fun `re-exports are followed five deep and no deeper, and a ring ends`() {
    val chain = HashMap<String, String>()
    for (i in 0 until 7) chain["m$i.ts"] = "export * from './m${i + 1}'\n"
    chain["m7.ts"] = "export const deep = 1\n"
    chain["near.ts"] = "import { deep } from './m3'\ndeep\n"
    chain["far.ts"] = "import { deep } from './m0'\ndeep\n"
    assertEquals("m7.ts:1", place(click(chain, "near.ts", "deep\n", "deep")))
    assertTrue(click(chain, "far.ts", "deep\n", "deep") !is Resolution.Exact)
    val ring = mapOf("a.ts" to "export * from './b'\n", "b.ts" to "export * from './a'\nexport { gone } from './a'\n", "u.ts" to "import { gone, other } from './a'\ngone; other\n")
    assertEquals(Resolution.Nothing, click(ring, "u.ts", "gone; other", "gone"))
    assertEquals(Resolution.Nothing, click(ring, "u.ts", "gone; other", "other"))
  }

  @Test
  fun `a local name hides an imported one, and what is not exported is not certain`() {
    val files = mapOf(
      "lib.ts" to "export function run() {}\nfunction hidden() {}\nexport class Tool { go() {} }\n",
      "use.ts" to "import { run, hidden, Tool } from './lib'\nfunction f(run: () => void) {\n  run()\n}\nrun()\nhidden()\nfunction g(Tool) { new Tool().go() }\n",
    )
    assertEquals("use.ts:2", place(click(files, "use.ts", "  run()\n", "run")))
    assertEquals("lib.ts:1", place(click(files, "use.ts", "}\nrun()", "run")))
    assertTrue(click(files, "use.ts", "hidden()\n", "hidden") is Resolution.Candidates)
    assertTrue(click(files, "use.ts", "new Tool().go()", "go") !is Resolution.Exact)
  }

  @Test
  fun `members through extends, implements, an alias and a type parameter's bound`() {
    val files = mapOf(
      "base.ts" to "export class Base { root() {} }\nexport interface Shape { area(): number }\n",
      "a.ts" to "import { Base, Shape } from './base'\nclass Mid extends Base { mid() {} }\nclass Leaf extends Mid implements Shape { area() { return 1 } }\ntype L = Leaf\n" +
                "function f<T extends Shape>(leaf: L, t: T, s: Shape, arr: Leaf[], gen: Array<Leaf>, both: Leaf | Mid) {\n  leaf.root(); leaf.mid(); leaf.area(); t.area(); s.area(); arr.mid(); gen.mid(); both.mid(); leaf.nope()\n}\n" +
                "class Ext extends Array { own() {} }\nfunction g(e: Ext) { e.push(1); e.own() }\nclass Ring extends Ring2 {}\nclass Ring2 extends Ring {}\nfunction h(r: Ring) { r.x }\n",
    )
    assertEquals("base.ts:1", place(click(files, "a.ts", "leaf.root()", "root")))
    assertEquals("a.ts:2", place(click(files, "a.ts", "leaf.mid()", "mid")))
    assertEquals("a.ts:3", place(click(files, "a.ts", "leaf.area()", "area")))
    assertEquals("base.ts:2", place(click(files, "a.ts", "t.area()", "area")))
    assertEquals("base.ts:2", place(click(files, "a.ts", "s.area()", "area")))
    assertTrue(click(files, "a.ts", "arr.mid()", "mid") !is Resolution.Exact, "an array's members are not its elements'")
    assertTrue(click(files, "a.ts", "gen.mid()", "mid") !is Resolution.Exact)
    assertTrue(click(files, "a.ts", "both.mid()", "mid") !is Resolution.Exact)
    assertEquals(Resolution.Nothing, click(files, "a.ts", "leaf.nope()", "nope"), "a class that is wholly known has no such member")
    assertEquals(Resolution.Outside("Array"), click(files, "a.ts", "e.push(1)", "push"))
    assertEquals("a.ts:8", place(click(files, "a.ts", "e.own()", "own")))
    assertTrue(click(files, "a.ts", "{ r.x }", "x") !is Resolution.Exact)
  }

  @Test
  fun `a value given another value, this in a function of its own, and var above its block`() {
    val files = mapOf(
      "a.ts" to "class A { m() {} }\nclass B { m() {} }\nlet x = new A()\nx = new B()\nx.m()\nconst y = new A()\ny.m()\n" +
                "class C {\n  m() {}\n  f() {\n    const later = function () { this.m() }\n    const arrow = () => { this.m() }\n  }\n}\n" +
                "function v() {\n  if (a) { var w = new A() }\n  w.m()\n}\n",
    )
    assertEquals(2, (click(files, "a.ts", "x.m()", "m") as Resolution.Candidates).total.coerceAtMost(2))
    assertEquals("a.ts:1", place(click(files, "a.ts", "y.m()", "m")))
    assertTrue(click(files, "a.ts", "function () { this.m() }", "m") !is Resolution.Exact)
    assertEquals("a.ts:9", place(click(files, "a.ts", "() => { this.m() }", "m")))
    assertEquals("a.ts:1", place(click(files, "a.ts", "w.m()", "m")))
  }

  @Test
  fun `commas in type arguments and a comparison in an arrow do not move the end of a scope`() {
    val files = mapOf(
      "a.ts" to "type B = { b: 1 }\nconst x = 1\nconst made = f<A, B>(1), after = 2\nconst rules = { small: x => x < 1, same: x }\nitems.map(x => g<A, B>(x))\nconst t = cond ? (x) : y => y\n",
    )
    assertEquals("a.ts:1", place(click(files, "a.ts", "f<A, B>(1)", "B")))
    assertEquals("a.ts:2", place(click(files, "a.ts", "same: x }", "x")))
    assertEquals("a.ts:5", place(click(files, "a.ts", "g<A, B>(x))", "x")))
    assertEquals("a.ts:2", place(click(files, "a.ts", "cond ? (x)", "x")))
  }

  @Test
  fun `paths of a jsconfig, a package's own name, and what leaves the root`() {
    val files = mapOf(
      "jsconfig.json" to "{ \"compilerOptions\": { \"baseUrl\": \"src\", \"paths\": { \"~/*\": [\"lib/*\"], \"out/*\": [\"../../elsewhere/*\"] } } }",
      "package.json" to "{\"name\": \"app\"}",
      "src/lib/util.js" to "export function util() {}\n",
      "src/main.js" to "import { util } from '~/util'\nimport { util as viaBase } from 'lib/util'\nimport { gone } from 'out/x'\nimport { up } from '../../x'\nimport { self } from 'app/src/lib/util'\nutil(); viaBase(); gone(); up(); self()\n",
    )
    assertEquals("src/lib/util.js:1", place(click(files, "src/main.js", "util(); viaBase()", "util")))
    assertEquals("src/lib/util.js:1", place(click(files, "src/main.js", "util(); viaBase()", "viaBase")))
    assertEquals(Resolution.Outside("out/x"), click(files, "src/main.js", "gone(); up()", "gone"))
    assertEquals(Resolution.Nothing, click(files, "src/main.js", "gone(); up()", "up"))
    assertTrue(click(files, "src/main.js", "self()\n", "self") !is Resolution.Exact)
  }

  @Test
  fun `a name of no import is one of the language's own, or listed by name`() {
    val files = mapOf(
      "globals.d.ts" to "declare function ambient(): void\ndeclare const VERSION: string\n",
      "a.ts" to "ambient(); VERSION; JSON.parse('1'); new Promise(() => {}); window.title; nowhere()\n",
      "script.js" to "function ambient() {}\n",
    )
    assertEquals(2, (click(files, "a.ts", "ambient();", "ambient") as Resolution.Candidates).total)
    assertEquals(1, (click(files, "a.ts", "VERSION;", "VERSION") as Resolution.Candidates).total)
    assertEquals(Resolution.Outside("JSON"), click(files, "a.ts", "JSON.parse", "parse"))
    assertEquals(Resolution.Outside("Promise"), click(files, "a.ts", "new Promise", "Promise"))
    assertEquals(Resolution.Outside("window"), click(files, "a.ts", "window.title", "title"))
    assertEquals(Resolution.Nothing, click(files, "a.ts", "nowhere()", "nowhere"))
  }

  @Test
  fun `a block after a case is a block, and what stands in its conditions is no parameter`() {
    val files = mapOf("a.ts" to "const user = 1\nfunction f(k: number) {\n  switch (k) {\n    case 1: {\n      if (user) { go(user) }\n      for (const u of [user]) { go(u) }\n      break\n    }\n    default: {\n      while (user) { go(user) }\n    }\n  }\n}\n")
    assertEquals("a.ts:1", place(click(files, "a.ts", "if (user)", "user")))
    assertEquals("a.ts:1", place(click(files, "a.ts", "[user])", "user")))
    assertEquals("a.ts:1", place(click(files, "a.ts", "while (user)", "user")))
    assertEquals("a.ts:6", place(click(files, "a.ts", "go(u) }", "u)")))
  }

  @Test
  fun `a value whose type is its own name does not send the rules round in circles`() {
    val files = mapOf("a.ts" to "let Foo: Foo = make()\nFoo.bar()\nlet a: b.T = 1\nlet b: a.T = 2\na.x.y\ntype R = R\nfunction f(r: R) { r.z }\n")
    assertTrue(click(files, "a.ts", "Foo.bar()", "bar") !is Resolution.Exact)
    assertTrue(click(files, "a.ts", "a.x.y", "y") !is Resolution.Exact)
    assertTrue(click(files, "a.ts", "{ r.z }", "z") !is Resolution.Exact)
  }

  @Test
  fun `a type and a value of one name, var in a for header, a shadowed name given another value`() {
    val both = mapOf("a.ts" to "interface A { x: number }\nconst A: A = { x: 1 }\nA.x\n")
    assertEquals("a.ts:1", place(click(both, "a.ts", "A.x\n", "x")))
    val header = mapOf("a.ts" to "const x = 99\nfunction f() {\n  for (var x = 0; x < 1; x++) {}\n  return x\n}\n")
    assertEquals("a.ts:3", place(click(header, "a.ts", "return x", "x")))
    val shadowed = mapOf("a.ts" to "class A { m() {} }\nclass B { m() {} }\nlet x = new A()\n{ let x = 0 }\nx = new B()\nx.m()\n")
    assertTrue(click(shadowed, "a.ts", "x.m()", "m") !is Resolution.Exact)
  }

  @Test
  fun `this in an arrow function of an object is the class's around it, in its method the object`() {
    val files = mapOf("a.ts" to "class Outer {\n  m() {}\n  f() {\n    const obj = {\n      m() {},\n      run: () => this.m(),\n      own() { return this.m() },\n    }\n  }\n}\n")
    assertEquals("a.ts:2", place(click(files, "a.ts", "() => this.m()", "m")))
    assertEquals("a.ts:5", place(click(files, "a.ts", "return this.m()", "m")))
  }

  @Test
  fun `a name a module passes on from outside the roots is not looked for in what else it passes on`() {
    val files = mapOf(
      "barrel.ts" to "export { x } from 'external-package'\nexport * from './local'\n",
      "local.ts" to "export const x = 1\nexport const y = 2\n",
      "use.ts" to "import { x, y } from './barrel'\nx; y\n",
    )
    assertEquals(Resolution.Outside("external-package"), click(files, "use.ts", "x; y", "x"))
    assertEquals("local.ts:2", place(click(files, "use.ts", "x; y", "y")))
  }

  @Test
  fun `a name found beside everything a module outside the roots passes on is not certain`() {
    val files = mapOf(
      "barrel.ts" to "export * from './known'\nexport * from 'external-package'\n",
      "known.ts" to "export const x = 1\n",
      "sure.ts" to "export * from './known'\n",
      "use.ts" to "import { x } from './barrel'\nimport { x as z } from './sure'\nx; z\n",
    )
    val found = click(files, "use.ts", "x; z", "x")
    assertTrue(found is Resolution.Candidates, "the package may pass on a name x too: ${found}")
    assertEquals(listOf("known.ts"), (found as Resolution.Candidates).targets.map { it.relative })
    assertEquals("known.ts:1", place(click(files, "use.ts", "x; z", "z")))
  }

  @Test
  fun `many declarations of one interface take time in proportion`() {
    val text = "interface I { x: number }\n".repeat(20_000) + "function f(v: I) { return v.x }\n"
    val files = mapOf("a.ts" to text)
    val started = System.nanoTime()
    val found = click(files, "a.ts", "return v.x", "x")
    val took = (System.nanoTime() - started) / 1_000_000
    assertTrue(found is Resolution.Candidates)
    assertTrue(took <= 3_000) { "took $took ms" }
  }

  @Test
  fun `a value after new, a method named by a reserved word, a key named case, a click inside the import`() {
    val alias = mapOf("a.ts" to "interface A { m(): void }\nclass B { m() {} }\nconst A = B\nnew A().m()\n")
    assertTrue(click(alias, "a.ts", "new A().m()", "m") !is Resolution.Exact)
    val reserved = mapOf("a.ts" to "class Outer {\n  m() {}\n  f() {\n    const obj = {\n      m() {},\n      delete() { return this.m() },\n    }\n    return {\n      case: {\n        m() { return this.m() }\n      },\n      default: { if() { return this.m() } },\n    }\n  }\n}\n")
    assertEquals("a.ts:5", place(click(reserved, "a.ts", "delete() { return this.m() }", "m")))
    assertTrue(click(reserved, "a.ts", "m() { return this.m() }\n", "this.m") !is Resolution.Exact)
    assertTrue(click(reserved, "a.ts", "m() { return this.m() }\n", "m() }") !is Resolution.Exact)
    assertTrue(click(reserved, "a.ts", "if() { return this.m() }", "m") !is Resolution.Exact)
    val barrel = mapOf("barrel.ts" to "export { x } from 'external-package'\n", "use.ts" to "import { x } from './barrel'\nx\n")
    assertEquals(Resolution.Outside("external-package"), click(barrel, "use.ts", "{ x }", "x"))
  }

  @Test
  fun `require takes the require condition of a package's exports, import the import one`() {
    val files = mapOf(
      "node_modules/dual/package.json" to "{\"name\": \"dual\", \"exports\": {\".\": {\"import\": \"./esm.js\", \"require\": \"./cjs.js\"}}}",
      "node_modules/dual/esm.js" to "export function make() {}\n",
      "node_modules/dual/cjs.js" to "// the CommonJS build\nfunction make() {}\nmodule.exports = { make }\n",
      "a.js" to "const { make } = require('dual')\nmake(1)\n",
      "b.js" to "import { make } from 'dual'\nmake(2)\n",
      "c.js" to "require('dual').make(3)\n",
      "d.ts" to "import d = require('dual')\nd.make(4)\n",
      "e.js" to "const dual = require('dual')\ndual.make(5)\n",
      "f.js" to "const made = require('dual').make\nmade(6)\n",
    )
    assertEquals("node_modules/dual/cjs.js:2", place(click(files, "a.js", "make(1)", "make")))
    assertEquals("node_modules/dual/esm.js:1", place(click(files, "b.js", "make(2)", "make")))
    assertEquals("node_modules/dual/cjs.js:2", place(click(files, "c.js", "make(3)", "make")))
    assertEquals("node_modules/dual/cjs.js:2", place(click(files, "d.ts", "make(4)", "make")))
    assertEquals("node_modules/dual/cjs.js:2", place(click(files, "e.js", "make(5)", "make")))
    assertEquals("node_modules/dual/cjs.js:2", place(click(files, "f.js", "made(6)", "made")))
  }

  @Test
  fun `an interface is no value after new, and a method named by a reserved word with a stated result keeps its own this`() {
    val alias = mapOf("a.ts" to "class B { m() {} }\nconst A = B\ninterface A { m(): void }\nnew A().m()\n")
    val found = click(alias, "a.ts", "new A().m()", "m")
    assertTrue(found is Resolution.Candidates, "found $found")
    assertEquals(setOf(1, 3), (found as Resolution.Candidates).targets.map { it.decl.line }.toSet())
    val reserved = mapOf("a.ts" to "class Outer {\n  m() {}\n  f() {\n    return {\n      m() {},\n      if(): void { this.m(1) }\n    }\n  }\n}\n")
    val inner = click(reserved, "a.ts", "this.m(1)", "m")
    assertTrue(inner is Resolution.Candidates, "found $inner")
    // The returned object has no name, so its own `m` is no member the index holds: the list is the class's, and it is a list.
    assertEquals(setOf(2), (inner as Resolution.Candidates).targets.map { it.decl.line }.toSet())
  }

  @Test
  fun `a type's other name is no value after new, a value kept from new is that value, a number as a stated result`() {
    val alias = mapOf("a.ts" to "class B { m() {} }\nclass C { m() {} }\nconst A = C\ntype A = B\nnew A().m(1)\n")
    val found = click(alias, "a.ts", "m(1)", "m")
    assertTrue(found is Resolution.Candidates, "found $found")
    val kept = mapOf("a.ts" to "class B { m() {} }\nconst A = B\ninterface A { m(): void }\nconst a = new A()\na.m(2)\n")
    val later = click(kept, "a.ts", "m(2)", "m")
    assertTrue(later is Resolution.Candidates, "found $later")
    val plain = mapOf("a.ts" to "class B { m() {} }\nconst b = new B()\nb.m(3)\nclass K { f = new B()\n  g() { this.f.m(4) } }\n")
    assertEquals("a.ts:1", place(click(plain, "a.ts", "m(3)", "m")), "a class that is the only thing of its name is followed as before")
    assertEquals("a.ts:1", place(click(plain, "a.ts", "m(4)", "m")))
    val number = mapOf("a.ts" to "class Outer {\n  m() {}\n  f() {\n    return {\n      m() {},\n      if(): 0 { this.m(5); return 0 }\n    }\n  }\n}\n")
    val inner = click(number, "a.ts", "this.m(5)", "m")
    assertTrue(inner is Resolution.Candidates, "found $inner")
  }
}
