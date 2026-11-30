package j3.code.php

import j3.code.Decl
import j3.code.FileSymbols
import j3.code.SymbolKind
import j3.code.TokKind
import j3.code.Use
import j3.code.synthetic
import j3.code.torture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PhpParserTest {
  private val d = "$"

  private fun parse(text: String): FileSymbols = phpParse(text)

  private fun FileSymbols.one(name: String, kind: SymbolKind? = null): Decl =
    decls.single { it.name == name && (kind == null || it.kind == kind) }

  private fun FileSymbols.names(kind: SymbolKind): List<String> = decls.filter { it.kind == kind }.map { it.name }

  private fun FileSymbols.use(name: String): Use = uses.first { it.name == name }

  private val serviceText = "<?php\nnamespace App\\Orders;\n\nuse App\\Store\\Repo;\n\nfinal class Service {\n  const LIMIT = 5;\n" +
                            "  public function __construct(private Repo ${d}repo) {}\n  public function place(Order ${d}o): void { ${d}this->repo->save(${d}o); }\n}\n\n" +
                            "function helper(): int { return 1; }"

  @Test
  fun `declarations of a file`() {
    val file = parse(serviceText)
    assertEquals("App\\Orders", file.unit)
    assertFalse(file.broken)
    val service = file.one("Service")
    assertEquals(SymbolKind.TYPE to 6, service.kind to service.line)
    assertNull(service.scope)
    assertEquals("final class Service {", service.head)
    val limit = file.one("LIMIT")
    assertEquals(SymbolKind.CONSTANT to "Service", limit.kind to limit.owner)
    val repo = file.one("repo")
    assertEquals(Triple(SymbolKind.FIELD, "Service", "Repo"), Triple(repo.kind, repo.owner, repo.type))
    assertEquals(serviceText.indexOf("repo)"), repo.start)
    val place = file.one("place")
    assertEquals(Triple(SymbolKind.METHOD, "Service", 9), Triple(place.kind, place.owner, place.line))
    assertNull(place.scope)
    val o = file.one("${d}o")
    assertEquals(SymbolKind.PARAMETER to "Order", o.kind to o.type)
    assertTrue(serviceText.indexOf("save(") in o.scope!!, "the parameter is seen in the body")
    assertFalse(serviceText.indexOf("helper") in o.scope!!, "and not after it")
    val helper = file.one("helper")
    assertEquals(SymbolKind.FUNCTION to 12, helper.kind to helper.line)
    assertNull(helper.owner)
    assertEquals(listOf("__construct", "place"), file.names(SymbolKind.METHOD))
    val self = file.one("${d}this")
    assertEquals(Triple(SymbolKind.PARAMETER, "Service", service.start), Triple(self.kind, self.type, self.start))
    assertEquals(listOf("namespace" to "App\\Orders", null to "App\\Store\\Repo"), file.imports.map { it.alias to it.target })
    assertEquals(mapOf("Repo" to "App\\Store\\Repo"), file.imports[1].names)
    assertEquals(listOf("Repo", "Repo", "Order", "${d}this", "repo", "save", "${d}o"), file.uses.map { it.name })
    assertEquals(Use("save", serviceText.indexOf("save("), "${d}this->repo", true, SymbolKind.METHOD), file.use("save"))
    assertEquals(Use("repo", serviceText.indexOf("repo->"), "${d}this", true, SymbolKind.FIELD), file.use("repo"))
    assertEquals(Use("Repo", serviceText.indexOf("Repo;"), "\\App\\Store\\", true, SymbolKind.TYPE), file.uses[0])
    assertEquals(Use("Order", serviceText.indexOf("Order ${d}o"), null, false, SymbolKind.TYPE), file.use("Order"))
  }

  @Test
  fun `HTML around the code and a heredoc are not code`() {
    val file = parse("<h1>class Fake {}</h1><?php ${d}a = <<<EOT\nfunction nope() {}\nEOT;\nfunction real() {} ?>")
    assertEquals(listOf("${d}a", "real"), file.decls.map { it.name })
    assertFalse(file.broken)
    assertEquals(emptyList<String>(), file.uses.map { it.name })
  }

  @Test
  fun `the tokens of strings, heredocs and what is not code`() {
    fun kinds(text: String) = phpTokens(text).map { it.kind to text.substring(it.start, it.end) }
    assertEquals(listOf(TokKind.TEXT to "<b>x</b>", TokKind.VARIABLE to "${d}a", TokKind.SEMI to "?>", TokKind.TEXT to " y"), kinds("<b>x</b><?= ${d}a ?> y"))
    val nowdoc = "<?php ${d}a = <<<'TXT'\n  ${d}b {\n  TXT;\n"
    assertEquals(listOf(TokKind.VARIABLE, TokKind.PUNCT, TokKind.STRING, TokKind.SEMI), phpTokens(nowdoc).map { it.kind })
    val heredoc = "<?php ${d}a = <<<TXT\n  x ${d}b y\n  TXT;\n"
    assertEquals(listOf(TokKind.VARIABLE, TokKind.PUNCT, TokKind.STRING, TokKind.VARIABLE, TokKind.STRING, TokKind.SEMI), phpTokens(heredoc).map { it.kind })
    assertEquals(listOf(TokKind.STRING to "'a ${d}b'", TokKind.SEMI to ";"), kinds("<?php 'a ${d}b';"))
    assertEquals(listOf(TokKind.STRING to "\"a ", TokKind.VARIABLE to "${d}b", TokKind.STRING to " \\${d}c\"", TokKind.SEMI to ";"), kinds("<?php \"a ${d}b \\${d}c\";"))
    assertEquals(listOf(TokKind.COMMENT to "// c ", TokKind.SEMI to "?>", TokKind.TEXT to "t"), kinds("<?php // c ?>t"))
    assertEquals(listOf(TokKind.IDENT to "\\App\\Store\\Repo", TokKind.PUNCT to "::", TokKind.IDENT to "class"), kinds("<?php \\App\\Store\\Repo::class"))
    assertEquals(listOf(TokKind.PUNCT to "#[", TokKind.IDENT to "A", TokKind.PUNCT to "]", TokKind.COMMENT to "# c"), kinds("<?php #[A] # c"))
    assertTrue(phpLex("<?php ${d}a = \"open").open)
    assertTrue(phpLex("<?php /* open").open)
    assertTrue(phpLex("<?php ${d}a = <<<EOT\nnever closed\n").open)
    assertFalse(phpLex("<?php ${d}a = 1;").open)
  }

  @Test
  fun `namespaces and every form of use`() {
    val text = "<?php\nnamespace App;\n\nuse A\\B;\nuse A\\C as D, E\\F;\nuse function A\\f;\nuse const A\\K;\nuse A\\{G, H as I, function g, const L};\nuse function A\\{m, n as o};\n"
    val file = parse(text)
    assertFalse(file.broken)
    assertEquals(
      listOf(
        Triple("namespace", "App", emptyMap()), Triple(null, "A\\B", mapOf("B" to "A\\B")), Triple(null, "A\\C", mapOf("D" to "A\\C")),
        Triple(null, "E\\F", mapOf("F" to "E\\F")), Triple("function", "A\\f", mapOf("f" to "A\\f")), Triple("const", "A\\K", mapOf("K" to "A\\K")),
        Triple(null, "A\\G", mapOf("G" to "A\\G")), Triple(null, "A\\H", mapOf("I" to "A\\H")), Triple("function", "A\\g", mapOf("g" to "A\\g")),
        Triple("const", "A\\L", mapOf("L" to "A\\L")), Triple("function", "A\\m", mapOf("m" to "A\\m")), Triple("function", "A\\n", mapOf("o" to "A\\n")),
      ),
      file.imports.map { Triple(it.alias, it.target, it.names) },
    )
    assertEquals(emptyList<Decl>(), file.decls, "what a use brings is no declaration of the file")
    assertEquals(listOf("B", "C", "F", "f", "K", "G", "H", "g", "L", "m", "n"), file.uses.map { it.name })
    assertEquals(Use("H", text.indexOf("H as I"), "\\A\\", true, SymbolKind.TYPE), file.use("H"))
    assertEquals(SymbolKind.FUNCTION, file.use("n").role)
    assertEquals(SymbolKind.CONSTANT, file.use("L").role)
  }

  @Test
  fun `several namespaces give each declaration its own`() {
    val file = parse("<?php\nnamespace A {\n  class T { function m() {} }\n  function f() {}\n  const K = 1;\n}\nnamespace {\n  class G {}\n}\n")
    assertFalse(file.broken)
    assertEquals("A", file.unit)
    assertEquals(listOf("T" to "\\A", "m" to "T", "f" to "\\A", "K" to "\\A", "G" to "\\"), file.decls.filter { it.scope == null }.map { it.name to it.owner })
    assertEquals(listOf("namespace" to "A", "namespace" to ""), file.imports.map { it.alias to it.target })
  }

  @Test
  fun `classes, interfaces, traits, enums and what they take their members from`() {
    val text = "<?php\nabstract class A extends B implements C, \\X\\D {\n  use T1, T2 { T1::hi insteadof T2; }\n  public const int ONE = 1, TWO = 2;\n" +
               "  private static ?A ${d}inst = null, ${d}other;\n  /** @var Repo */\n  protected ${d}repo;\n  public array|int ${d}mixed;\n" +
               "  abstract protected function run(int ${d}n): ?Repo;\n  /** @return Thing */\n  public static function &make() {}\n}\n" +
               "interface I extends J, K { function go(); }\ntrait T1 { function hi() {} }\nenum E: string implements I { case Up = 'u'; const X = self::Up; }\n" +
               "${d}o = new class(1) extends A implements I { public ${d}p; function q() {} };\n"
    val file = parse(text)
    assertFalse(file.broken)
    assertEquals(listOf("A", "T1", "E", "class@anonymous"), file.names(SymbolKind.TYPE))
    assertEquals(listOf("I"), file.names(SymbolKind.INTERFACE))
    assertEquals("B", file.one("A", SymbolKind.TYPE).type)
    assertEquals(listOf("B" to "A", "C" to "A", "D" to "A", "T1" to "A", "T2" to "A", "{}" to "A", "J" to "I", "K" to "I", "I" to "E", "A" to "class@anonymous", "I" to "class@anonymous"),
                 file.decls.filter { it.kind == SymbolKind.IMPORT }.map { it.name to it.owner })
    assertEquals("\\X\\D", file.decls.first { it.kind == SymbolKind.IMPORT && it.name == "D" }.type)
    assertEquals(listOf("ONE" to "A", "TWO" to "A", "Up" to "E", "X" to "E"), file.decls.filter { it.kind == SymbolKind.CONSTANT }.map { it.name to it.owner })
    assertEquals("E", file.one("Up").type)
    assertEquals(listOf(Triple("inst", "A", "A"), Triple("other", "A", "A"), Triple("repo", "A", "Repo"), Triple("mixed", "A", null), Triple("p", "class@anonymous", null)),
                 file.decls.filter { it.kind == SymbolKind.FIELD }.map { Triple(it.name, it.owner, it.type) })
    assertEquals(listOf(Triple("run", "A", "Repo"), Triple("make", "A", "Thing"), Triple("go", "I", null), Triple("hi", "T1", null), Triple("q", "class@anonymous", null)),
                 file.decls.filter { it.kind == SymbolKind.METHOD }.map { Triple(it.name, it.owner, it.type) })
    assertEquals("class@anonymous", file.one("${d}o").type)
    assertNull(file.one("A", SymbolKind.TYPE).scope)
    assertTrue(file.one("class@anonymous").scope != null, "a nameless class is no name of the file level")
    assertEquals(5, file.decls.count { it.name == "${d}this" && it.type != null })
    assertEquals(1, file.decls.count { it.name == "${d}this" && it.type == null }, "the static method's")
  }

  @Test
  fun `locals are the function's, a closure and an arrow function have their own`() {
    val text = "<?php\n${d}top = 1;\nfunction f(array ${d}rows, ?Repo ${d}repo = null, int ...${d}rest) {\n  ${d}a = new Repo();\n  ${d}a = other();\n" +
               "  foreach (${d}rows as ${d}k => [${d}x, ${d}y]) { ${d}sum = ${d}x; }\n  ${d}c = function (${d}p) use (${d}a, &${d}b) { ${d}inner = ${d}p + ${d}a + ${d}top; return ${d}inner; };\n" +
               "  ${d}g = fn(Repo ${d}q) => ${d}q->save(${d}a);\n  try { } catch (Boom ${d}e) { }\n  return ${d}sum + ${d}_GET['x'];\n}\n"
    val file = parse(text)
    assertFalse(file.broken)
    assertEquals(listOf("${d}rows", "${d}repo", "${d}rest", "${d}p", "${d}q"), file.names(SymbolKind.PARAMETER).filter { it != "${d}this" })
    assertEquals(listOf("${d}top", "${d}a", "${d}k", "${d}x", "${d}y", "${d}sum", "${d}c", "${d}b", "${d}inner", "${d}top", "${d}g", "${d}e"), file.names(SymbolKind.VARIABLE))
    assertNull(file.one("${d}a").type, "given a second value that is not a Repo")
    assertEquals("Repo", file.one("${d}repo").type)
    assertEquals("Boom", file.one("${d}e").type)
    assertEquals("Repo", file.one("${d}q").type)
    assertNull(file.one("${d}rest").type)
    val body = text.indexOf("return ${d}sum")
    assertTrue(body in file.one("${d}sum").scope!!, "no block ends a local's life")
    assertFalse(body in file.one("${d}inner").scope!!, "a closure's local ends with the closure")
    assertFalse(body in file.one("${d}q").scope!!, "an arrow function's parameter ends with its expression")
    assertTrue(text.indexOf("save(") in file.one("${d}q").scope!!)
    val tops = file.decls.filter { it.name == "${d}top" }
    assertTrue(tops.all { it.scope != null }, "a variable of the file is no name other files can mean")
    assertFalse(body in tops[1].scope!!)
    assertTrue(text.indexOf("${d}top; return") in tops[1].scope!!, "what a closure does not take in is its own")
    assertTrue(file.uses.any { it.name == "${d}_GET" } && file.decls.none { it.name == "${d}_GET" })
  }

  @Test
  fun `uses carry what stands before the arrow and what the place asks for`() {
    val text = "<?php\n${d}a->b->c();\nX\\Y::z(${d}q)->w;\n(new Foo(1))->bar();\nnew Baz()->qux();\nmake()->it;\n${d}list[0]->lost();\nA::${d}s->t;\nparent::go();\n" +
               "${d}v = K + \\N\\M + f(g: 1) + ${d}u instanceof Q;\n${d}n?->o;\nA::class;\n"
    val file = parse(text)
    fun q(name: String) = file.use(name).let { Triple(it.qualifier, it.member, it.role) }
    assertEquals(Triple("${d}a", true, SymbolKind.FIELD), q("b"))
    assertEquals(Triple("${d}a->b", true, SymbolKind.METHOD), q("c"))
    assertEquals(Triple("X\\Y", true, SymbolKind.METHOD), q("z"))
    assertEquals(Triple("X\\Y::z()", true, SymbolKind.FIELD), q("w"))
    assertEquals(Triple("X\\", true, SymbolKind.TYPE), q("Y"))
    assertEquals(Triple("new Foo", true, SymbolKind.METHOD), q("bar"))
    assertEquals(Triple("new Baz", true, SymbolKind.METHOD), q("qux"))
    assertEquals(Triple("make()", true, SymbolKind.FIELD), q("it"))
    assertEquals(Triple(null, true, SymbolKind.METHOD), q("lost"))
    assertEquals(Triple("A", true, SymbolKind.FIELD), q("${d}s"))
    assertEquals(Triple("A::${d}s", true, SymbolKind.FIELD), q("t"))
    assertEquals(Triple("parent", true, SymbolKind.METHOD), q("go"))
    assertEquals(Triple(null, false, SymbolKind.TYPE), q("parent"))
    assertEquals(Triple(null, false, SymbolKind.CONSTANT), q("K"))
    assertEquals(Triple("\\N\\", true, SymbolKind.CONSTANT), q("M"))
    assertEquals(Triple(null, false, SymbolKind.FUNCTION), q("f"))
    assertEquals(Triple(null, false, SymbolKind.TYPE), q("Q"))
    assertEquals(Triple("${d}n", true, SymbolKind.FIELD), q("o"))
    assertEquals(Triple(null, false, SymbolKind.TYPE), q("Foo"))
    assertTrue(file.uses.none { it.name == "g" || it.name == "class" || it.name == "instanceof" || it.name == "new" })
    assertEquals(text.indexOf("M +"), file.use("M").start)
  }

  @Test
  fun `a constant by define, attributes and types in a comment`() {
    val text = "<?php\ndefine('APP_MODE', 1);\ndefine(${d}dynamic, 2);\n#[Route('/x', name: 'x'), Tag]\nfunction page(#[Inject] Repo ${d}r) {\n  /** @var \\App\\Order|null ${d}o */\n  ${d}o = load();\n" +
               "  /** @var Item[] ${d}many */\n  ${d}many = all();\n}\n/**\n * @param Repo ${d}repo the store\n * @param int ${d}n\n * @return Order\n */\nfunction docs(${d}repo, ${d}n) {}\n"
    val file = parse(text)
    val mode = file.one("APP_MODE")
    assertEquals(Triple(SymbolKind.CONSTANT, null, text.indexOf("APP_MODE")), Triple(mode.kind, mode.scope, mode.start))
    assertEquals(SymbolKind.TYPE, file.use("Route").role)
    assertEquals(SymbolKind.TYPE, file.use("Tag").role)
    assertEquals(SymbolKind.TYPE, file.use("Inject").role)
    assertEquals("\\App\\Order", file.one("${d}o").type)
    assertNull(file.one("${d}many").type)
    assertEquals("Repo", file.one("${d}repo").type)
    assertNull(file.one("${d}n").type)
    assertEquals("Order", file.one("docs").type)
  }

  @Test
  fun `a half-written file still gives what follows`() {
    val text = "<?php\nclass A {\n  function first() {\n    if (${d}x) {\n      ${d}y = \"open\n\n  function second() { return 1; }\n}\nclass After {}\n"
    val file = parse(text)
    assertTrue(file.broken)
    assertTrue(file.decls.any { it.name == "first" && it.owner == "A" })
    val cut = parse("<?php\nclass A {\n  function first() {\n    if (${d}x) {\n  }\n  public function second() { return 1; }\n}\nclass After { function m() {} }\n")
    assertTrue(cut.broken)
    assertEquals(listOf("A", "After"), cut.names(SymbolKind.TYPE))
    assertEquals("After", cut.one("m").owner)
    assertFalse(parse("<?php\nclass A {}\n").broken, "code that runs to the end of the file is whole")
    assertTrue(parse("<?php\nclass A {").broken)
    assertTrue(parse("<?php f(").broken)
    assertTrue(parse("<?php ) ").broken)
  }

  @Test
  fun `every prefix of every fixture file parses`() {
    for ((path, text) in PHP_SHOP) {
      if (!path.endsWith(".php")) continue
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
        assertTrue(found!!.decls.all { it.start <= prefix.length })
        length += 7
      }
      // Cut after a declaration of the file level that is whole, the file is whole; cut inside its braces, it is not.
      var at = text.indexOf("\n}\n")
      while (at >= 0) {
        assertFalse(parse(text.substring(0, at + 3)).broken) { "$path cut after the brace at $at" }
        assertTrue(parse(text.substring(0, at + 1)).broken) { "$path cut before the brace at $at" }
        at = text.indexOf("\n}\n", at + 1)
      }
    }
  }

  private val pieces = listOf(
    "<?php ", "?>", "<?= ", "function ", "function f(", "fn(${d}a) => ", "class A extends B {", "interface I {", "trait T {", "enum E: int {", "namespace A\\B;", "namespace A {",
    "use A\\{B, C as D};", "use function a\\b;", "use T { a as b; }", "const X = 1;", "public function m(private ?A ${d}a = null): static {", "public ?A ${d}p = null;",
    "${d}a = ", "${d}this->a->b()", "A::b()", "A::${d}c", "new A(", "new class {", "foreach (${d}a as ${d}k => ${d}v) {", "catch (A | B ${d}e) {", "static ${d}s;", "[${d}a, ${d}b] = ",
    "<<<EOT\n", "EOT;\n", "<<<'N'\n", "\"str ${d}x", "'s", "`b", "/* c", "/** @var A ${d}a */", "// c\n", "# c\n", "#[A(", "\n", "{", "}", "(", ")", "[", "]", ",", ";", "->", "?->", "::", "=>",
    "\\", "\\A\\B", "${d}", "${d}${d}a", "é", "\u0000", "define('A', 1);", "match (${d}a) {", "case A = 1;", "1.5e+3", "0x1F", "a(b: 1)", "<h1>", "instanceof A", "?", ":", "|", "&", "...", "=", "abstract ", "return ",
  )

  @Test
  fun `nothing makes the parser fall over`() {
    torture(::phpParse, PHP_SHOP.filterKeys { it.endsWith(".php") }.values.toList(), pieces)
    // And all of it again as code from the first character on: most of the above is text outside `<?php` otherwise.
    torture(::phpParse, PHP_SHOP.filterKeys { it.endsWith(".php") }.values.map { it.removePrefix("<?php") }, pieces, prefix = "<?php ")
  }

  @Test
  fun `the wrapped parser answers even when its insides fail`() {
    val file = PhpParser.parse("<?php\nfunction a() {}\n", "a.php")
    assertEquals(listOf("a"), file.decls.map { it.name })
  }

  @Test
  fun `speed on a synthetic corpus`() {
    val samples = PHP_SHOP.filterKeys { it.endsWith(".php") && !it.startsWith("public/") }.values
      .map { it.removePrefix("<?php\n").replace(Regex("namespace [^;{]+;"), "").replace("save", "saveNAME").replace("helper", "helperNAME") }
    val files = (0 until 300).map { "<?php\nnamespace Gen\\N$it;\n" + synthetic(samples, 8_000, it) }
    for (file in files.take(40)) parse(file)
    val bytes = files.sumOf { it.length.toLong() }
    val started = System.nanoTime()
    var names = 0
    for (file in files) names += parse(file).decls.size
    val seconds = (System.nanoTime() - started) / 1e9
    println("j3 nav speed php: ${files.size} files, ${bytes / 1_000} kB, ${"%.0f".format(files.size / seconds)} files/s, ${"%.1f".format(bytes / 1e6 / seconds)} MB/s, $names declarations")
    assertTrue(names > files.size * 20, "the corpus is parsed, not passed over")
    assertTrue(bytes / 1e6 / seconds > 1.0, "slower than 1 MB/s")
  }

  @Test
  fun `many namespaces and many nested closures take time in proportion`() {
    val spaces = StringBuilder("<?php\n")
    for (i in 0 until 60_000) spaces.append("namespace N").append(i).append("; class C {}\n")
    val nested = "<?php " + "function() use(".repeat(60_000) + ")".repeat(60_000)
    parse("<?php\nnamespace A; class C {}\n")
    for ((name, text) in listOf("namespaces" to spaces.toString(), "closures" to nested)) {
      val started = System.nanoTime()
      parse(text)
      val took = (System.nanoTime() - started) / 1_000_000
      println("j3 nav php many $name: $took ms")
      assertTrue(took <= 2_000) { "$name took $took ms" }
    }
  }
}
