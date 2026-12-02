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
  fun `a real member a class inherits wins over its doc comment's, and two doc members of one name are a list`() {
    val inherited = "<?php\nclass Base { public function run() {} }\ntrait T { public function go() {} }\n/**\n * @method void run()\n * @method void go()\n */\nclass Child extends Base { use T; }\n" +
      "function test(Child ${d}c) { ${d}c->run(); ${d}c->go(); }\n"
    assertEquals("a.php:2", place(click(mapOf("a.php" to inherited), "a.php", "${d}c->run()", "run")), "the parent's real method")
    assertEquals("a.php:3", place(click(mapOf("a.php" to inherited), "a.php", "${d}c->go()", "go")), "the trait's real method")
    val twice = "<?php\n/**\n * @method A make(int ${d}x)\n * @method B make(string ${d}x)\n */\nclass Factory {}\nfunction test(Factory ${d}f) { ${d}f->make(\"x\"); }\n"
    assertTrue(click(mapOf("a.php" to twice), "a.php", "${d}f->make(", "make") !is Resolution.Exact, "two doc members of one name")
  }

  @Test
  fun `doc members of many classes take time in proportion`() {
    fun text(count: Int) = "<?php\n" + (0 until count).joinToString("") { "/** @property int ${d}value */ class C$it {}\n" }
    fun measure(count: Int): Long {
      val source = text(count)
      PhpParser.parse(source, "a.php")
      val started = System.nanoTime()
      val symbols = PhpParser.parse(source, "a.php")
      assertEquals(count, symbols.decls.count { it.name == "value" })
      return (System.nanoTime() - started) / 1_000_000
    }
    val small = measure(2_500)
    val large = measure(10_000)
    assertTrue(large <= maxOf(400, small * 12), "four times the classes took $large ms against $small ms")
  }

  @Test
  fun `a class's doc comment gives members to that class alone, never beside a real one`() {
    val twoNamespaces = "<?php\nnamespace A;\nclass C {}\nnamespace B;\n/** @method void magic() */\nclass C {}\n" +
      "function test(\\A\\C ${d}a, \\B\\C ${d}b) {\n  ${d}a->magic();\n  ${d}b->magic();\n}\n"
    assertTrue(click(mapOf("a.php" to twoNamespaces), "a.php", "${d}a->magic()", "magic") !is Resolution.Exact, "A's class has no magic")
    val real = "<?php\n/**\n * @method void touch()\n * @property int ${d}id\n */\nclass C {\n  public int ${d}id = 0;\n  public function touch() {}\n}\nfunction test(C ${d}c) { ${d}c->touch(); ${d}c->id; }\n"
    assertEquals("a.php:8", place(click(mapOf("a.php" to real), "a.php", "${d}c->touch()", "touch")), "the real method, once")
    assertEquals("a.php:7", place(click(mapOf("a.php" to real), "a.php", "${d}c->id", "id")), "the real property, once")
    val attributed = "<?php\n/**\n * @method void touch ()\n * @method Collection<int, User> all()\n */\n#[Example]\nfinal class C {}\nfunction test(C ${d}c) { ${d}c->touch(); ${d}c->all(); }\n"
    assertEquals("a.php:3", place(click(mapOf("a.php" to attributed), "a.php", "${d}c->touch()", "touch")), "across an attribute, a space before the brackets")
    assertEquals("a.php:4", place(click(mapOf("a.php" to attributed), "a.php", "${d}c->all()", "all")), "a generic result with a space in it")
    val cut = "<?php\n/**" + "\n".repeat(19_979) + "@property int ${d}foobar\n*/\nclass C {}\nfunction test(C ${d}c) { ${d}c->foo; }\n"
    assertTrue(click(mapOf("a.php" to cut), "a.php", "${d}c->foo;", "foo") !is Resolution.Exact, "a name cut at the comment's limit is no name")
  }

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
    assertEquals(listOf("a.php"), (click(files, "a.php", "${d}this->me()->own();", "own") as Resolution.Candidates).targets.map { it.relative }, "self is the class that says it or the one it is called on: not certain")
  }

  @Test
  fun `a class that extends parent does not send the rules round in circles`() {
    val files = mapOf("a.php" to "<?php\nclass A extends parent {\n  function f() { parent::m(); }\n}\nclass B extends B { function g() { ${d}this->m(); parent::m(); } }\n")
    assertTrue(click(files, "a.php", "parent::m(); }\n}", "m") !is Resolution.Exact)
    assertTrue(click(files, "a.php", "parent::m(); }\n}", "parent") !is Resolution.Exact)
    assertTrue(click(files, "a.php", "${d}this->m(); parent", "m") !is Resolution.Exact)
  }

  @Test
  fun `a variable that is given another value has no certain type`() {
    val classes = "class A { function m() {} }\nclass B { function m() {} }\n"
    val twice = mapOf("a.php" to "<?php\n$classes${d}x = new A;\n${d}x = new B;\n${d}x->m();\n")
    assertEquals(2, (click(twice, "a.php", "${d}x->m()", "m") as Resolution.Candidates).total)
    val parameter = mapOf("a.php" to "<?php\n${classes}function f(A ${d}x) {\n  ${d}x = make();\n  ${d}x->m();\n}\n")
    assertTrue(click(parameter, "a.php", "${d}x->m()", "m") is Resolution.Candidates)
    val same = mapOf("a.php" to "<?php\n$classes${d}x = new A;\n${d}x = new A;\n${d}x->m();\n")
    assertEquals("a.php:2", place(click(same, "a.php", "${d}x->m()", "m")))
    val taken = mapOf("a.php" to "<?php\n$classes${d}x = new A;\n${d}f = function () use (${d}x) {\n  ${d}x = new B;\n  ${d}x->m();\n};\n${d}x->m();\n")
    assertEquals(2, (click(taken, "a.php", "${d}x->m();\n}", "m") as Resolution.Candidates).total, "what a closure took in and gave another value is its own from there, of no certain type")
    assertEquals("a.php:2", place(click(taken, "a.php", "${d}x->m();\n", "m").let { click(taken, "a.php", "};\n${d}x->m()", "m") }))
  }

  @Test
  fun `what an arrow function assigns is not the function's around it`() {
    val files = mapOf("a.php" to "<?php\nclass A { function m() {} }\n${d}f = fn() => ${d}x = new A;\n${d}x->m();\n")
    assertTrue(click(files, "a.php", "${d}x->m()", "m") !is Resolution.Exact)
  }

  @Test
  fun `a static method has no this`() {
    val files = mapOf("a.php" to "<?php\nclass C {\n  const K = 1;\n  function m() {}\n  static function f() { ${d}this->m(); return self::K; }\n  function g() { ${d}this->m(); }\n}\n")
    assertTrue(click(files, "a.php", "${d}this->m(); return", "m") !is Resolution.Exact)
    assertEquals(Resolution.Nothing, click(files, "a.php", "${d}this->m(); return", "this"))
    assertEquals("a.php:3", place(click(files, "a.php", "return self::K;", "K")), "and still a class around it")
    assertEquals("a.php:4", place(click(files, "a.php", "${d}this->m(); }\n}", "m")))
  }

  @Test
  fun `a trait whose methods are renamed leaves nothing certain behind it`() {
    val files = mapOf("a.php" to "<?php\ntrait T { function original() {} }\nclass P { function renamed() {} }\nclass C extends P {\n  use T { original as renamed; }\n}\n(new C)->renamed();\n")
    assertTrue(click(files, "a.php", "(new C)->renamed()", "renamed") is Resolution.Candidates)
  }

  @Test
  fun `a trait's self is the class that uses it`() {
    val files = mapOf("a.php" to "<?php\ntrait T {\n  function me(): self { return ${d}this; }\n  function m() {}\n}\nclass C {\n  use T;\n  function m() {}\n}\n(new C)->me()->m();\n")
    assertEquals(2, (click(files, "a.php", "->me()->m()", "m()") as Resolution.Candidates).total, "the trait's or the class's: both are listed")
  }

  @Test
  fun `a comment's type does not stand in for a stated type that cannot be followed`() {
    val classes = "class A { function m() {} }\nclass B { function m() {} }\n"
    val files = mapOf("a.php" to "<?php\n$classes/** @return A */\nfunction make(): A|B { return new B; }\nmake()->m();\n/** @param A ${d}x */\nfunction take(A|B ${d}x) { ${d}x->m(); }\n" +
                                 "class H {\n  /** @var A */\n  private A|B ${d}p;\n  function f() { ${d}this->p->m(); }\n}\n")
    assertTrue(click(files, "a.php", "make()->m()", "m()") is Resolution.Candidates)
    assertTrue(click(files, "a.php", "{ ${d}x->m(); }", "m") is Resolution.Candidates)
    assertTrue(click(files, "a.php", "${d}this->p->m()", "m") is Resolution.Candidates)
  }

  @Test
  fun `a class named as its namespace keeps its constants to itself`() {
    val files = mapOf("a.php" to "<?php\nnamespace A {\n  class A { const K = 1; }\n}\nnamespace B {\n  echo \\A\\K;\n  echo \\A\\A::K;\n}\n")
    assertTrue(click(files, "a.php", "echo \\A\\K;", "K") !is Resolution.Exact)
    assertEquals("a.php:3", place(click(files, "a.php", "\\A\\A::K;", "K")))
  }

  @Test
  fun `a function declared twice in one file is a list`() {
    val files = mapOf("a.php" to "<?php\nif (${d}flag) {\n  function chosen() {}\n} else {\n  function chosen() {}\n}\nchosen();\n")
    assertEquals(2, (click(files, "a.php", "chosen();", "chosen") as Resolution.Candidates).total)
  }

  @Test
  fun `one full name in two vendored packages is a list`() {
    val files = mapOf(
      "composer.json" to "{}",
      "a.php" to "<?php\nnew \\Shared\\C();\n",
      "vendor/one/a/composer.json" to """{"autoload":{"psr-4":{"Shared\\":"src/"}}}""",
      "vendor/one/a/src/C.php" to "<?php\nnamespace Shared;\nclass C {}\n",
      "vendor/two/b/composer.json" to """{"autoload":{"psr-4":{"Shared\\":"src/"}}}""",
      "vendor/two/b/src/C.php" to "<?php\nnamespace Shared;\nclass C {}\n",
    )
    assertEquals(2, (click(files, "a.php", "C();", "C") as Resolution.Candidates).total)
  }

  @Test
  fun `self of a parent's method, a closure in an arrow function, a reference taken in, a static arrow function`() {
    val classes = "class A { function make(): self { return new A; } function m() {} }\nclass B extends A { function m() {} }\n"
    val self = mapOf("a.php" to "<?php\n$classes(new B)->make()->m();\n")
    assertTrue(click(self, "a.php", "->make()->m()", "m()") is Resolution.Candidates)
    val nested = mapOf("a.php" to "<?php\n$classes${d}x = new A;\n${d}factory = fn() => function () { ${d}x = new B; ${d}x->m(); };\n")
    assertEquals("a.php:3", place(click(nested, "a.php", "${d}x->m(); }", "m")))
    val reference = mapOf("a.php" to "<?php\n$classes${d}x = new A;\n${d}f = function () use (&${d}x) { ${d}x = new B; };\n${d}f();\n${d}x->m();\n")
    assertTrue(click(reference, "a.php", "${d}f();\n${d}x->m()", "m") is Resolution.Candidates)
    val static = mapOf("a.php" to "<?php\nclass C { function m() {} function f() { return static fn() => ${d}this->m(); } function g() { return fn() => ${d}this->m(); } }\n")
    assertTrue(click(static, "a.php", "static fn() => ${d}this->m()", "m") !is Resolution.Exact)
    assertEquals("a.php:2", place(click(static, "a.php", "return fn() => ${d}this->m()", "m")))
    val grouped = mapOf("a.php" to "<?php\n$classes/** @param A ${d}x */\nfunction f((I&J)|(K&L) ${d}x) { ${d}x->m(); }\n")
    assertTrue(click(grouped, "a.php", "{ ${d}x->m(); }", "m") is Resolution.Candidates)
  }

  @Test
  fun `more folders of one prefix than are looked into leave nothing certain`() {
    val files = HashMap<String, String>()
    files["composer.json"] = "{}"
    files["a.php"] = "<?php\nnew \\P\\C();\n"
    files["vendor/v/p/composer.json"] = "{\"autoload\":{\"psr-4\":{\"P\\\\\":[" + (1..9).joinToString(",") { "\"s$it/\"" } + "]}}}"
    for (i in 1..9) files["vendor/v/p/s$i/C.php"] = if (i == 1 || i == 9) "<?php\nnamespace P;\nclass C {}\n" else "<?php\n"
    assertTrue(click(files, "a.php", "C();", "C") !is Resolution.Exact)
  }

  @Test
  fun `a reference to an arrow function's parameter, and too many folders beside another root's one`() {
    val classes = "class A { function m() {} }\nclass B { function m() {} }\n"
    val arrow = mapOf("a.php" to "<?php\n$classes${d}x = new A;\n${d}factory = fn(B ${d}x) => function () use (&${d}x) { ${d}x = new A; ${d}x->m(); };\n")
    assertTrue(click(arrow, "a.php", "${d}x->m(); }", "m") !is Resolution.Exact)
    val files = HashMap<String, String>()
    files["composer.json"] = "{}"
    files["a.php"] = "<?php\nnew \\P\\C();\n"
    files["vendor/v/p/composer.json"] = "{\"autoload\":{\"psr-4\":{\"P\\\\\":[" + (1..9).joinToString(",") { "\"s$it/\"" } + "]}}}"
    for (i in 1..9) files["vendor/v/p/s$i/C.php"] = "<?php\nnamespace P;\nclass C {}\n"
    files["other/composer.json"] = "{}"
    files["other/vendor/w/q/composer.json"] = "{\"autoload\":{\"psr-4\":{\"P\\\\\":\"src/\"}}}"
    files["other/vendor/w/q/src/C.php"] = "<?php\nnamespace P;\nclass C {}\n"
    assertTrue(click(files, "a.php", "C();", "C") !is Resolution.Exact)
  }

  @Test
  fun `a reference to a function's own parameter inside an arrow function, and parent beside too many folders`() {
    val classes = "class A { function m() {} }\nclass B { function m() {} }\n"
    val files = mapOf("a.php" to "<?php\n$classes${d}factory = fn(${d}x) => function (B ${d}x) {\n    ${d}change = function () use (&${d}x) { ${d}x = new A; };\n    ${d}change();\n    ${d}x->m();\n};\n")
    assertTrue(click(files, "a.php", "${d}change();\n    ${d}x->m()", "m") !is Resolution.Exact)
    val many = HashMap<String, String>()
    many["composer.json"] = "{}"
    many["a.php"] = "<?php\nclass D extends \\P\\C {\n    function make() { return new parent(); }\n}\n"
    many["vendor/v/p/composer.json"] = "{\"autoload\":{\"psr-4\":{\"P\\\\\":[" + (1..9).joinToString(",") { "\"s$it/\"" } + "]}}}"
    for (i in 1..9) many["vendor/v/p/s$i/C.php"] = "<?php\nnamespace P;\nclass C {}\n"
    many["other/composer.json"] = "{}"
    many["other/vendor/w/q/composer.json"] = "{\"autoload\":{\"psr-4\":{\"P\\\\\":\"src/\"}}}"
    many["other/vendor/w/q/src/C.php"] = "<?php\nnamespace P;\nclass C {}\n"
    assertTrue(click(many, "a.php", "new parent()", "parent") !is Resolution.Exact)
  }

  @Test
  fun `class, function, method and namespace names in another case are the same names`() {
    val files = mapOf(
      "src/Repo.php" to "<?php\nnamespace App\\Store;\nclass Repo {\n  const LIMIT = 5;\n  public ${d}rows;\n  function save() {}\n}\nfunction slug() {}\nconst VERSION = 1;\n",
      "a.php" to "<?php\nnamespace App\\Orders;\nuse app\\store\\REPO;\nuse function App\\Store\\Slug;\n${d}r = new repo();\n${d}r->SAVE();\nRepo::LIMIT;\nSLUG();\n\\APP\\STORE\\slug(1);\n" +
        "new \\app\\STORE\\rEPO(2);\nSTRLEN('a');\nnew EXCEPTION();\nfunction f(REPO ${d}p) { ${d}p->Save(3); }\n",
    )
    assertEquals("src/Repo.php:3", place(click(files, "a.php", "new repo()", "repo")))
    assertEquals("src/Repo.php:6", place(click(files, "a.php", "SAVE()", "SAVE")))
    assertEquals("src/Repo.php:4", place(click(files, "a.php", "Repo::LIMIT", "LIMIT")))
    assertEquals("src/Repo.php:8", place(click(files, "a.php", "SLUG();", "SLUG")))
    assertEquals("src/Repo.php:8", place(click(files, "a.php", "slug(1)", "slug")))
    assertEquals("src/Repo.php:3", place(click(files, "a.php", "rEPO(2)", "rEPO")))
    assertEquals("src/Repo.php:6", place(click(files, "a.php", "Save(3)", "Save")))
    assertEquals(Resolution.Outside("STRLEN"), click(files, "a.php", "STRLEN('a')", "STRLEN"))
    assertEquals(Resolution.Outside("EXCEPTION"), click(files, "a.php", "new EXCEPTION()", "EXCEPTION"))
    assertEquals("App\\Store\\Repo", phpFqn("repo", "App\\Orders", listOf(Import(null, "App\\Store\\Repo", mapOf("Repo" to "App\\Store\\Repo"), 0)), SymbolKind.TYPE))
    assertEquals("App\\Store\\slug", phpFqn("SLUG", "App\\Orders", listOf(Import("function", "App\\Store\\slug", mapOf("slug" to "App\\Store\\slug"), 0)), SymbolKind.FUNCTION))
    assertEquals("App\\Orders\\version", phpFqn("version", "App\\Orders", listOf(Import("const", "App\\Store\\VERSION", mapOf("VERSION" to "App\\Store\\VERSION"), 0)), SymbolKind.CONSTANT))
  }

  @Test
  fun `constants and variables keep their case, and two names that differ only in case are a list`() {
    val files = mapOf(
      "src/Repo.php" to "<?php\nnamespace App\\Store;\nclass Repo {\n  const LIMIT = 5;\n  public ${d}rows;\n  function save() {}\n}\nconst VERSION = 1;\n",
      "a.php" to "<?php\nnamespace App\\Orders;\nuse App\\Store\\Repo;\nuse const App\\Store\\version;\n${d}r = new Repo();\n${d}r->ROWS;\nRepo::limit;\nversion;\n\\App\\Store\\version;\n\\app\\store\\VERSION;\n",
      "x/Foo.php" to "<?php\nnamespace N;\nclass Foo { function Run() {} }\nfunction go() {}\n",
      "y/foo.php" to "<?php\nnamespace n;\nclass foo { function run() {} }\nfunction GO() {}\n",
      "b.php" to "<?php\nnew \\N\\Foo(1);\n\\N\\go(2);\n",
      "c.php" to "<?php\nclass A { function m() {} }\nclass B { function m() {} function M2() {} function m2() {} }\n${d}a = new A;\n${d}A = new B;\n${d}a->m(1);\n${d}A->m(2);\n${d}A->M2(3);\n",
    )
    assertTrue(click(files, "a.php", "ROWS;", "ROWS") !is Resolution.Exact)
    assertTrue(click(files, "a.php", "Repo::limit", "limit") !is Resolution.Exact)
    assertTrue(click(files, "a.php", "version;\n\\App", "version") !is Resolution.Exact)
    assertTrue(click(files, "a.php", "\\App\\Store\\version", "version") !is Resolution.Exact)
    assertEquals("src/Repo.php:8", place(click(files, "a.php", "\\app\\store\\VERSION", "VERSION")), "a constant's namespace is in any case, its own name is not")
    assertEquals(2, (click(files, "b.php", "Foo(1)", "Foo") as Resolution.Candidates).total)
    assertEquals(2, (click(files, "b.php", "go(2)", "go") as Resolution.Candidates).total)
    assertEquals("c.php:2", place(click(files, "c.php", "m(1)", "m")))
    assertEquals("c.php:3", place(click(files, "c.php", "m(2)", "m")))
    assertEquals(2, (click(files, "c.php", "M2(3)", "M2") as Resolution.Candidates).total)
  }

  @Test
  fun `a closure that takes an arrow function's parameter by reference leaves its type unknown`() {
    val files = mapOf("a.php" to "<?php\nclass A { function m() {} }\nclass B { function m() {} }\n${d}f = fn(B ${d}x) => [\n    (function () use (&${d}x) { ${d}x = new A; })(),\n    ${d}x->m(1)\n];\n")
    val found = click(files, "a.php", "m(1)", "m")
    assertTrue(found is Resolution.Candidates, "found $found")
    assertEquals(setOf(2, 3), (found as Resolution.Candidates).targets.map { it.decl.line }.toSet())
  }

  @Test
  fun `two classes of one file that differ only in case are a list, and an arrow function's parameter given another value loses its type`() {
    val twice = mapOf("a.php" to "<?php\nif (${d}flag) { class Foo {} } else { class foo {} }\nnew Foo(1);\nnew foo(2);\nfunction Go() {}\nif (${d}flag) { function go() {} }\nGo(3);\n")
    assertEquals(2, (click(twice, "a.php", "Foo(1)", "Foo") as Resolution.Candidates).total)
    assertEquals(2, (click(twice, "a.php", "foo(2)", "foo") as Resolution.Candidates).total)
    assertEquals(2, (click(twice, "a.php", "Go(3)", "Go") as Resolution.Candidates).total)
    val arrow = mapOf("a.php" to "<?php\nclass A { function m() {} }\nclass B { function m() {} }\n${d}f = fn(B ${d}x) => [${d}x = new A, ${d}x->m(1)];\n")
    val found = click(arrow, "a.php", "m(1)", "m")
    assertTrue(found is Resolution.Candidates, "found $found")
  }

  @Test
  fun `many namespaces in one file take time in proportion`() {
    fun measure(count: Int): Long {
      val body = StringBuilder("<?php\n")
      for (i in 0 until count) body.append("namespace N").append(i).append(" { class Foo {} }\n")
      val files = mapOf("many.php" to body.toString(), "a.php" to "<?php\nnew \\N7\\Foo(1);\n")
      val view = indexOfTexts("/p", files) { PhpParser }
      val text = files.getValue("a.php")
      val symbols = PhpParser.parse(text, "a.php")
      val started = System.nanoTime()
      val found = resolve(listOf(view), "a.php", symbols, offsetOf(text, "Foo(1)", "Foo"), PhpRules, IndexLimits())
      assertEquals(2, (found as Resolution.Exact).target.decl.line - 7, "found $found")
      return (System.nanoTime() - started) / 1_000_000
    }
    measure(500)
    val small = measure(3_000)
    val large = measure(12_000)
    println("j3 nav php namespaces: a click among 12,000 namespaces of one file in $large ms (among 3,000: $small ms)")
    assertTrue(large <= maxOf(400, small * 12), "took $large ms against $small ms")
  }

  @Test
  fun `an arrow function's parameter given another value by taking a list apart loses its type`() {
    val classes = "<?php\nclass A { function m() {} }\nclass B { function m() {} }\n"
    val apart = mapOf("a.php" to "$classes${d}f = fn(B ${d}x) => ([${d}x] = [new A]) ? ${d}x->m(1) : null;\n")
    assertTrue(click(apart, "a.php", "m(1)", "m") is Resolution.Candidates)
    val listed = mapOf("a.php" to "$classes${d}f = fn(B ${d}x) => (list(${d}y, ${d}x) = [1, new A]) ? ${d}x->m(2) : null;\n")
    assertTrue(click(listed, "a.php", "m(2)", "m") is Resolution.Candidates)
    val untouched = mapOf("a.php" to "$classes${d}f = fn(B ${d}x) => ${d}x->m(3);\n")
    assertEquals("a.php:3", place(click(untouched, "a.php", "m(3)", "m")))
    val array = mapOf("a.php" to "$classes${d}f = fn(B ${d}x) => [${d}x, ${d}x->m(4), count([${d}x, 1])];\n")
    assertEquals("a.php:3", place(click(array, "a.php", "m(4)", "m")), "standing in a list that is given nothing it keeps its type")
  }

  @Test
  fun `an arrow function's parameter inside a list within the list that is taken apart loses its type`() {
    val classes = "<?php\nclass A { function m() {} }\nclass B { function m() {} }\n"
    val nested = mapOf("a.php" to "$classes${d}f = fn(B ${d}x) => ([[${d}x]] = [[new A]]) ? ${d}x->m(5) : null;\n")
    assertTrue(click(nested, "a.php", "m(5)", "m") is Resolution.Candidates)
    val listed = mapOf("a.php" to "$classes${d}f = fn(B ${d}x) => (list(${d}y, list(${d}x, ${d}z)) = [1, [new A, 2]]) ? ${d}x->m(6) : null;\n")
    assertTrue(click(listed, "a.php", "m(6)", "m") is Resolution.Candidates)
    val mixed = mapOf("a.php" to "$classes${d}f = fn(B ${d}x) => ([${d}y, [${d}x]] = [1, [new A]]) ? ${d}x->m(7) : null;\n")
    assertTrue(click(mixed, "a.php", "m(7)", "m") is Resolution.Candidates)
    val given = mapOf("a.php" to "$classes${d}f = fn(B ${d}x) => [[${d}x], [[${d}x, 1]], ${d}x->m(8), count([[${d}x]])];\n")
    assertEquals("a.php:3", place(click(given, "a.php", "m(8)", "m")), "lists within lists that are given nothing leave it its type")
    val subscript = mapOf("a.php" to "$classes${d}f = fn(B ${d}x, array ${d}a) => (${d}a[count([${d}x])] = 1) ? ${d}x->m(9) : null;\n")
    assertEquals("a.php:3", place(click(subscript, "a.php", "m(9)", "m")), "read inside a call inside the place that is given a value, it keeps its type")
    val keyed = mapOf("a.php" to "$classes${d}f = fn(B ${d}x) => (['k' => ${d}x] = ['k' => new A]) ? ${d}x->m(11) : null;\n")
    assertTrue(click(keyed, "a.php", "m(11)", "m") is Resolution.Candidates, "taken apart by a key")
    val deep = mapOf("a.php" to "$classes${d}f = fn(B ${d}x) => (['k' => ['j' => ${d}x]] = f()) ? ${d}x->m(12) : null;\n")
    assertTrue(click(deep, "a.php", "m(12)", "m") is Resolution.Candidates)
    val made = mapOf("a.php" to "$classes${d}f = fn(B ${d}x) => ['k' => ${d}x, 'r' => ${d}x->m(13)];\n")
    assertEquals("a.php:3", place(click(made, "a.php", "m(13)", "m")), "a value under a key of a list that is made keeps its type")
    val offset = mapOf("a.php" to "$classes${d}f = fn(B ${d}x, array ${d}a) => (${d}a[${d}x] = 1) ? ${d}x->m(14) : null;\n")
    assertEquals("a.php:3", place(click(offset, "a.php", "m(14)", "m")), "what a place is counted by is read")
    val arms = mapOf("a.php" to "$classes${d}f = fn(B ${d}x) => match(false) {\n  true => ${d}x,\n  default => ${d}x->m(15)\n};\n")
    assertEquals("a.php:3", place(click(arms, "a.php", "m(15)", "m")), "what an arm of a match gives is read")
    val first = mapOf("a.php" to "<?php\nclass A { function m() {} }\nclass B { function m() {} }\n${d}g = [1 => 2];\n${d}f = fn(B ${d}x) => [1 => ${d}x, 2 => ${d}x->m(16)];\n")
    assertEquals("a.php:3", place(click(first, "a.php", "m(16)", "m")))
    val yielded = mapOf("a.php" to "$classes${d}f = fn(B ${d}x) => (yield [${d}x] = [new A]) ? ${d}x->m(17) : null;\n")
    assertTrue(click(yielded, "a.php", "m(17)", "m") is Resolution.Candidates, "a list after a word of the language is a list, not a place counted by something")
    val included = mapOf("a.php" to "$classes${d}f = fn(B ${d}x) => [(include [${d}x] = [new A]), ${d}x->m(18)];\n")
    assertTrue(click(included, "a.php", "m(18)", "m") is Resolution.Candidates)
    val plain = mapOf("a.php" to "${classes}function f(B ${d}x) { [${d}x] = [new A]; ${d}x->m(19); }\n")
    assertTrue(click(plain, "a.php", "m(19)", "m") is Resolution.Candidates, "a function's own parameter taken apart loses its type as an arrow function's does")
    val read = mapOf("a.php" to "${classes}function g(B ${d}x) { ${d}y = [${d}x, 1]; ${d}x->m(20); }\n")
    assertEquals("a.php:3", place(click(read, "a.php", "m(20)", "m")))
    val member = mapOf("a.php" to "${classes}function h(B ${d}x, ${d}o) { ${d}o->default[${d}x] = 1; ${d}o::${d}use[${d}x] = 2; ${d}x->m(21); }\n")
    assertEquals("a.php:3", place(click(member, "a.php", "m(21)", "m")), "a member named by a word of the language is counted by it as any other")
    val called = mapOf("a.php" to "$classes${d}f = fn(B ${d}x) => ([${d}y, ${d}z[key([${d}x])]] = [1, 2]) ? ${d}x->m(10) : null;\n")
    assertEquals("a.php:3", place(click(called, "a.php", "m(10)", "m")))
  }
  @Test
  fun `a list given values after a statement's head, what a loop gives a value to, and a value read far into a long list`() {
    val classes = "<?php\nclass A { function m() {} }\nclass B { function m() {} }\n"
    fun body(code: String) = mapOf("a.php" to "${classes}function f(B ${d}x, ${d}c, array ${d}a) { $code }\n")
    assertTrue(click(body("if (${d}c) [${d}x] = [new A]; ${d}x->m(1);"), "a.php", "m(1)", "m") is Resolution.Candidates, "the parenthesis closes the head of an if, not a call")
    assertTrue(click(body("while (${d}c) [${d}x] = [new A]; ${d}x->m(2);"), "a.php", "m(2)", "m") is Resolution.Candidates)
    assertTrue(click(body("if (0) {} elseif (${d}c) [${d}x] = [new A]; ${d}x->m(3);"), "a.php", "m(3)", "m") is Resolution.Candidates)
    assertTrue(click(body("for (;;) [${d}x] = [new A]; ${d}x->m(4);"), "a.php", "m(4)", "m") is Resolution.Candidates)
    assertTrue(click(body("foreach (${d}a as ${d}k) [${d}x] = [new A]; ${d}x->m(5);"), "a.php", "m(5)", "m") is Resolution.Candidates)
    assertTrue(click(body("if (${d}c) { } [${d}x] = [new A]; ${d}x->m(6);"), "a.php", "m(6)", "m") is Resolution.Candidates, "after a body a list starts a statement")
    assertEquals("a.php:3", place(click(body("${d}y = g(${d}c)[${d}x]; ${d}x->m(7);"), "a.php", "m(7)", "m")), "after a call's parenthesis stands a subscript")
    assertEquals("a.php:3", place(click(body("${d}y = ${d}c->if(1)[${d}x]; ${d}x->m(8);"), "a.php", "m(8)", "m")), "a method named as a word of the language is a call")
    assertTrue(click(body("foreach (${d}a as ${d}x) { ${d}x->m(9); }"), "a.php", "m(9)", "m") is Resolution.Candidates, "what a loop gives each value to is given another value")
    assertTrue(click(body("foreach (${d}a as ${d}k => ${d}x) { ${d}x->m(10); }"), "a.php", "m(10)", "m") is Resolution.Candidates)
    assertTrue(click(body("foreach (${d}a as [${d}k, ${d}x]) { ${d}x->m(11); }"), "a.php", "m(11)", "m") is Resolution.Candidates)
    assertTrue(click(body("foreach (${d}a as ${d}k => [${d}x]) { ${d}x->m(12); }"), "a.php", "m(12)", "m") is Resolution.Candidates)
    assertEquals("a.php:3", place(click(body("foreach (${d}a as ${d}k) { ${d}y = [1 => ${d}x]; } ${d}x->m(13);"), "a.php", "m(13)", "m")), "under a key of a list that is made it is read")
    // Read far into a long list of arguments: the brackets are matched, however many tokens lie before it.
    val many = (1..80).joinToString(", ")
    assertEquals("a.php:3", place(click(body("${d}y = g($many, [${d}x]); ${d}x->m(14);"), "a.php", "m(14)", "m")))
    assertEquals("a.php:3", place(click(body("${d}y = [$many, [${d}x]]; ${d}x->m(15);"), "a.php", "m(15)", "m")))
    assertTrue(click(body("[$many, [${d}x]] = ${d}a; ${d}x->m(16);"), "a.php", "m(16)", "m") is Resolution.Candidates, "and given a value far into a long list")
  }
  @Test
  fun `a list after as, a catch that binds a name again, and a name another name refers to leave no certain type`() {
    val classes = "<?php\nclass A { function m() {} }\nclass B extends Exception { function m() {} }\n"
    fun body(code: String) = mapOf("a.php" to "${classes}function f(A ${d}x, array ${d}a) { $code }\n")
    assertTrue(click(body("foreach (${d}a as list(${d}x)) { ${d}x->m(1); }"), "a.php", "m(1)", "m") is Resolution.Candidates)
    assertTrue(click(body("foreach (${d}a as ${d}k => list(${d}k, ${d}x)) { ${d}x->m(2); }"), "a.php", "m(2)", "m") is Resolution.Candidates)
    assertTrue(click(body("try { g(); } catch (B ${d}x) { ${d}x->m(3); }"), "a.php", "m(3)", "m") is Resolution.Candidates, "caught under a name that had a type")
    assertTrue(click(body("try { g(); } catch (B | C ${d}x) { ${d}x->m(4); }"), "a.php", "m(4)", "m") is Resolution.Candidates)
    assertTrue(click(body("${d}y =& ${d}x; ${d}y = new B; ${d}x->m(5);"), "a.php", "m(5)", "m") is Resolution.Candidates, "what another name refers to may be given a value through it")
    assertTrue(click(body("${d}y = [&${d}x]; ${d}y[0] = new B; ${d}x->m(6);"), "a.php", "m(6)", "m") is Resolution.Candidates)
    assertEquals("a.php:2", place(click(body("${d}y = ${d}a & ${d}x; ${d}x->m(7);"), "a.php", "m(7)", "m")), "an and of two values is no reference")
    assertEquals("a.php:2", place(click(body("foreach (${d}a as ${d}x->p) {} ${d}x->m(8);"), "a.php", "m(8)", "m")), "a loop that gives its values to a property leaves the object what it was")
    assertEquals("a.php:2", place(click(body("foreach (${d}a as ${d}x[0]) {} ${d}x->m(9);"), "a.php", "m(9)", "m")))
  }
}
