package j3.code.php

import j3.code.Import
import j3.code.IndexLimits
import j3.code.Resolution
import j3.code.SymbolKind
import j3.code.Use
import j3.code.indexOfTexts
import j3.code.offsetOf
import j3.code.resolve
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PhpRulesTest {
  private val d = "$"

  @Test
  fun `PSR-4 from composer json`() {
    val found = psr4("""{"autoload":{"psr-4":{"App\\":"src/","Lib\\":["lib/","../outside/"]}}}""")
    assertEquals(mapOf("App\\" to listOf("src/"), "Lib\\" to listOf("lib/")), found)
    assertEquals("src/Orders/Service.php", phpClassFile("App\\Orders\\Service", found) { it == "src/Orders/Service.php" })
    assertNull(phpClassFile("App\\Orders\\Service", found) { false })
    assertNull(phpClassFile("Other\\Service", found) { true })
    val both = psr4("""{"autoload":{"psr-4":{"App\\":"src"}},"autoload-dev":{"psr-4":{"Tests\\":"tests/","App\\":"dev/","":"/abs","Up\\":"a/../../b"}}}""")
    assertEquals(mapOf("App\\" to listOf("src/", "dev/"), "Tests\\" to listOf("tests/")), both)
    assertEquals("dev/A.php", phpClassFile("App\\A", both) { it == "dev/A.php" })
    assertEquals(emptyMap<String, List<String>>(), psr4("not json"))
    assertEquals(emptyMap<String, List<String>>(), psr4("""{"autoload": 3}"""))
    val nested = mapOf("App\\" to listOf("src/"), "App\\Deep\\" to listOf("deep/"))
    assertEquals("deep/X.php", phpClassFile("App\\Deep\\X", nested) { true })
    assertNull(phpClassFile("App\\..\\X", nested) { true })
  }

  @Test
  fun `a name becomes a full name`() {
    val uses = listOf(
      Import(null, "App\\Store\\Repo", mapOf("Repo" to "App\\Store\\Repo"), 0), Import(null, "App\\Store\\Repo", mapOf("R" to "App\\Store\\Repo"), 0),
      Import(null, "App\\Store", mapOf("Store" to "App\\Store"), 0), Import("function", "App\\Support\\slug", mapOf("slug" to "App\\Support\\slug"), 0),
      Import("const", "App\\Support\\VERSION", mapOf("VERSION" to "App\\Support\\VERSION"), 0), Import("namespace", "App\\Orders", emptyMap(), 0),
    )
    assertEquals("App\\Store\\Repo", phpFqn("Repo", "App\\Orders", uses, SymbolKind.TYPE))
    assertEquals("App\\Orders\\Repo", phpFqn("Repo", "App\\Orders", emptyList(), SymbolKind.TYPE))
    assertEquals("Repo", phpFqn("\\Repo", "App\\Orders", uses, SymbolKind.TYPE))
    assertEquals("Repo", phpFqn("Repo", null, emptyList(), SymbolKind.TYPE))
    assertEquals("App\\Store\\Repo", phpFqn("R", "App\\Orders", uses, SymbolKind.TYPE))
    assertEquals("App\\Store\\Sub\\Thing", phpFqn("Store\\Sub\\Thing", "App\\Orders", uses, SymbolKind.TYPE))
    assertEquals("App\\Orders\\Sub\\Thing", phpFqn("namespace\\Sub\\Thing", "App\\Orders", uses, SymbolKind.TYPE))
    assertEquals("App\\Orders\\strlen", phpFqn("strlen", "App\\Orders", uses, SymbolKind.FUNCTION))
    assertEquals("App\\Support\\slug", phpFqn("slug", "App\\Orders", uses, SymbolKind.FUNCTION))
    assertEquals("App\\Orders\\slug", phpFqn("slug", "App\\Orders", uses, SymbolKind.TYPE), "a function's use is no class's")
    assertEquals("App\\Support\\VERSION", phpFqn("VERSION", "App\\Orders", uses, SymbolKind.CONSTANT))
    assertEquals("App\\Orders\\Repo", phpFqn("Repo", "App\\Orders", uses, SymbolKind.FUNCTION))
  }

  @Test
  fun `the type of the value before the arrow, where the file states it`() {
    val text = "<?php\nclass S extends P {\n  private Repo ${d}repo;\n  function m(Order ${d}o, ${d}plain) {\n    ${d}n = new \\A\\Thing();\n    /** @var Item ${d}i */\n    ${d}i = load();\n" +
               "    ${d}c = make();\n    ${d}this->a; ${d}o->b; ${d}n->c; ${d}i->d; ${d}c->e; ${d}plain->f; self::g(); static::h(); parent::i(); (new Fresh)->j(); ${d}this->repo->k();\n  }\n}\n"
    val file = phpParse(text)
    fun before(name: String) = phpValueType(file, file.uses.first { it.name == name })
    assertEquals("S", before("a"))
    assertEquals("Order", before("b"))
    assertEquals("\\A\\Thing", before("c"))
    assertEquals("Item", before("d"))
    assertNull(before("e"))
    assertNull(before("f"))
    assertEquals("S", before("g"))
    assertEquals("S", before("h"))
    assertEquals("P", before("i"))
    assertEquals("Fresh", before("j"))
    assertNull(before("k"), "a chain is the rules' to follow")
    assertNull(phpValueType(file, Use("x", 0, null, true)))
  }

  private fun click(files: Map<String, String>, file: String, at: String, on: String): Resolution {
    val view = indexOfTexts("/p", files) { PhpParser }
    val text = files.getValue(file)
    return resolve(listOf(view), file, PhpParser.parse(text, file), offsetOf(text, at, on), PhpRules, IndexLimits())
  }

  private fun place(found: Resolution): String? = (found as? Resolution.Exact)?.target?.let { "${it.relative}:${it.decl.line}" }

  @Test
  fun `a function is the namespace's, else the global one, else PHP's own`() {
    val files = mapOf(
      "a.php" to "<?php\nnamespace A;\n\nfunction f() { g(); h(); strlen('x'); gone(); }\n",
      "ag.php" to "<?php\nnamespace A;\n\nfunction g() {}\n",
      "g.php" to "<?php\nfunction g() {}\nfunction h() {}\n",
      "b.php" to "<?php\nnamespace B;\n\nfunction strlen() {}\nfunction gone() {}\n",
    )
    assertEquals("ag.php:4", place(click(files, "a.php", "g();", "g")))
    assertEquals("g.php:3", place(click(files, "a.php", "h();", "h")))
    assertEquals(Resolution.Outside("strlen"), click(files, "a.php", "strlen('x')", "strlen"))
    val gone = click(files, "a.php", "gone();", "gone") as Resolution.Candidates
    assertEquals(listOf("b.php"), gone.targets.map { it.relative })
  }

  @Test
  fun `a class and a function of one name in one file are told apart`() {
    val files = mapOf("a.php" to "<?php\nfunction Order() {}\nclass Order {}\nconst Order = 1;\n${d}a = new Order;\n${d}b = Order();\n${d}c = Order;\n")
    assertEquals("a.php:3", place(click(files, "a.php", "new Order;", "Order")))
    assertEquals("a.php:2", place(click(files, "a.php", "= Order();", "Order")))
    assertEquals("a.php:4", place(click(files, "a.php", "= Order;", "Order")))
  }

  @Test
  fun `a value of one of two types gives a list`() {
    val files = mapOf("a.php" to "<?php\nclass A { function m() {} }\nclass B { function m() {} }\nfunction f(A|B ${d}x, ?A ${d}y) { ${d}x->m(); ${d}y->m(); }\n")
    assertEquals(2, (click(files, "a.php", "${d}x->m()", "m") as Resolution.Candidates).total)
    assertEquals("a.php:2", place(click(files, "a.php", "${d}y->m()", "m")))
  }

  @Test
  fun `a member that may come from a class outside the roots is not certain`() {
    val files = mapOf(
      "a.php" to "<?php\nclass C extends \\Vendor\\Base { function own() {} }\nclass Whole { function own() {} }\n${d}c = new C;\n${d}c->gone();\n${d}c->own();\n${d}w = new Whole;\n${d}w->gone();\n${d}w->missing();\n",
      "b.php" to "<?php\nclass Other { function gone() {} }\n",
    )
    val gone = click(files, "a.php", "${d}c->gone()", "gone") as Resolution.Candidates
    assertEquals(listOf("b.php"), gone.targets.map { it.relative })
    assertEquals("a.php:2", place(click(files, "a.php", "${d}c->own()", "own")))
    assertEquals(Resolution.Nothing, click(files, "a.php", "${d}w->gone()", "gone"), "a class that is wholly known has no such member")
    assertEquals(Resolution.Nothing, click(files, "a.php", "${d}w->missing()", "missing"))
  }

  @Test
  fun `a function's variable is not the file's of that name`() {
    val files = mapOf("a.php" to "<?php\n${d}x = 1;\nfunction f() {\n  return ${d}x;\n}\n${d}g = function () use (${d}x) {\n  echo ${d}x;\n};\n")
    assertEquals("a.php:4", place(click(files, "a.php", "return ${d}x;", "${d}x")))
    assertEquals("a.php:2", place(click(files, "a.php", "echo ${d}x;", "${d}x")))
    assertEquals(Resolution.Outside("${d}_SERVER"), click(mapOf("b.php" to "<?php\necho ${d}_SERVER['x'];\n"), "b.php", "echo ${d}_SERVER", "${d}_SERVER"))
  }

  @Test
  fun `a vendored class through Composer's own map, never out of the root`() {
    val files = mapOf(
      "composer.json" to "{}",
      "a.php" to "<?php\nuse Sym\\Console\\App;\nuse Evil\\Thing;\n${d}a = new App();\n${d}a->run();\nnew Thing();\n",
      "vendor/composer/autoload_psr4.php" to "<?php\n\n${d}vendorDir = dirname(__DIR__);\n${d}baseDir = dirname(${d}vendorDir);\n\nreturn array(\n" +
        "    'Sym\\\\Console\\\\' => array(${d}vendorDir . '/sym/console'),\n    'Evil\\\\' => array(${d}vendorDir . '/../../elsewhere', '/etc'),\n    'App\\\\' => array(${d}baseDir . '/src'),\n);\n",
      "vendor/sym/console/App.php" to "<?php\nnamespace Sym\\Console;\n\nclass App\n{\n    public function run() {}\n}\n",
    )
    assertEquals("vendor/sym/console/App.php:4", place(click(files, "a.php", "new App();", "App")))
    assertEquals("vendor/sym/console/App.php:6", place(click(files, "a.php", "${d}a->run()", "run")))
    assertTrue(click(files, "a.php", "new Thing();", "Thing") !is Resolution.Exact)
    val escaping = mapOf(
      "composer.json" to "{}",
      "a.php" to "<?php\nnew \\Out\\Side();\n",
      "vendor/x/y/composer.json" to """{"autoload":{"psr-4":{"Out\\":"../../../"}}}""",
      "Side.php" to "<?php\nnamespace Wrong;\nclass Side {}\n",
    )
    assertTrue(click(escaping, "a.php", "Side();", "Side") !is Resolution.Exact)
  }

  @Test
  fun `one full name declared in two files is a list`() {
    val files = mapOf(
      "a.php" to "<?php\nnamespace A;\nclass T {}\n", "stub.php" to "<?php\nnamespace A;\nclass T {}\n", "c.php" to "<?php\nnamespace B;\nclass T {}\n",
      "u.php" to "<?php\nuse A\\T;\nnew T();\n", "n.php" to "<?php\nnamespace C;\nnew T();\n",
    )
    assertEquals(2, (click(files, "u.php", "new T();", "T") as Resolution.Candidates).total)
    assertEquals(3, (click(files, "n.php", "new T();", "T") as Resolution.Candidates).total, "a name that is nowhere under its own namespace is looked for by name, and listed")
  }

  @Test
  fun `a method and a property of one name, a result that is the receiver, a trait before the parent`() {
    val files = mapOf(
      "a.php" to "<?php\nclass P { function m() {} static function make(): static { return new static; } function me(): self { return ${d}this; } }\n" +
        "trait T { function m() {} }\nclass C extends P {\n  use T;\n  private ${d}items;\n  function items() {}\n  function own() {}\n" +
        "  function f() { ${d}this->items; ${d}this->items(); ${d}this->m(); C::make()->own(); ${d}this->me()->own(); }\n}\n",
    )
    assertEquals("a.php:6", place(click(files, "a.php", "${d}this->items;", "items")))
    assertEquals("a.php:7", place(click(files, "a.php", "${d}this->items();", "items")))
    assertEquals("a.php:3", place(click(files, "a.php", "${d}this->m();", "m")))
    assertEquals("a.php:8", place(click(files, "a.php", "C::make()->own();", "own")))
    assertTrue(click(files, "a.php", "${d}this->me()->own();", "own") !is Resolution.Exact, "self is the class that says it, which has no such method")
  }
}
