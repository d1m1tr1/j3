package j3.code.go

import j3.code.IndexLimits
import j3.code.Resolution
import j3.code.Use
import j3.code.indexOfTexts
import j3.code.resolve
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GoRulesTest {
  @Test
  fun `the module of go mod`() {
    assertEquals(GoModule("example.com/shop", mapOf("example.com/lib" to "../lib")),
                 goModule("module example.com/shop\n\ngo 1.23\n\nreplace example.com/lib => ../lib\n"))
    val block = goModule("// the shop\nmodule \"example.com/shop\" // main\n\nreplace (\n\texample.com/a v1.0.0 => ./local/a\n\texample.com/b => example.com/fork/b v1.2.3\n)\nrequire example.com/c v1.0.0\n")
    assertEquals(GoModule("example.com/shop", mapOf("example.com/a" to "./local/a", "example.com/b" to "example.com/fork/b")), block)
    assertNull(goModule("go 1.23\n"))
    assertNull(goModule(""))
  }

  @Test
  fun `the folders of go work`() {
    assertEquals(listOf("api", "libs/core", ""), goWorkUses("go 1.23\n\nuse ./api\nuse (\n\t./libs/core // core\n\t.\n)\n"))
    assertEquals(emptyList<String>(), goWorkUses("go 1.23\n"))
  }

  @Test
  fun `an import becomes a folder`() {
    val shop = GoModule("example.com/shop", mapOf("example.com/lib" to "../lib", "example.com/tmp" to "/tmp/lib"))
    assertEquals("store", goPackageDir("example.com/shop/store", mapOf("" to shop)) { it == "store" })
    assertEquals("svc/store", goPackageDir("example.com/shop/store", mapOf("svc" to shop)) { it == "svc/store" })
    assertEquals("svc", goPackageDir("example.com/shop", mapOf("svc" to shop)) { it == "svc" })
    val inside = setOf("/p/shop/store", "/p/lib/x", "/p/shop/vendor/github.com/x/y")
    val modules = mapOf("/p/shop" to shop, "/p/lib" to GoModule("example.com/lib", emptyMap()))
    assertEquals("/p/lib/x", goPackageDir("example.com/lib/x", modules) { it in inside }, "a replaced module in a sibling root")
    assertNull(goPackageDir("example.com/tmp/x", modules) { it in inside }, "a replacement that is no root of the project")
    assertNull(goPackageDir("fmt", modules) { it in inside })
    assertNull(goPackageDir("example.com/shopping/store", modules) { "vendor" !in it }, "a module is a prefix by whole path elements")
    assertEquals("/p/shop/vendor/github.com/x/y", goPackageDir("github.com/x/y", modules) { it in inside })
    assertNull(goPackageDir("example.com/shop/none", modules) { it in inside })
    assertNull(goPackageDir("example.com/shop/../../etc", modules) { true }, "an import is never a way up")
  }

  @Test
  fun `the type of the value before the dot, where the file states it`() {
    val text = "package a\n\nvar global Store\n\nfunc (r *Repo) run(p *store.Store, q Store) {\n\tvar a Store\n\tb := Store{}\n\tc := &store.Store{}\n\td := New()\n\ta.Save()\n\tb.Save()\n\tc.Save()\n\td.Save()\n\tp.Save()\n\tq.Save()\n\tr.Save()\n\tglobal.Save()\n\tnone.Save()\n\tx.y.Save()\n\tfmt.Save()\n}\n"
    val file = goParse(text)
    fun typeBefore(receiver: String): String? {
      val at = text.indexOf("$receiver.Save()") + receiver.length + 1
      return goReceiverType(file, file.uses.single { it.start == at })
    }
    assertEquals("Store", typeBefore("a"))
    assertEquals("Store", typeBefore("b"))
    assertEquals("store.Store", typeBefore("c"))
    assertNull(typeBefore("d"), "a call's result is not known")
    assertEquals("store.Store", typeBefore("p"))
    assertEquals("Store", typeBefore("q"))
    assertEquals("Repo", typeBefore("r"))
    assertEquals("Store", typeBefore("global"))
    assertNull(typeBefore("none"))
    assertNull(typeBefore("x.y"))
    assertNull(goReceiverType(file, Use("Save", 0, null, true)))
  }

  private fun click(files: Map<String, String>, file: String, at: String, on: String): Resolution {
    val view = indexOfTexts("/p", files) { GoParser }
    val text = files.getValue(file)
    return j3.code.resolve(listOf(view), file, GoParser.parse(text, file), j3.code.offsetOf(text, at, on), GoRules, j3.code.IndexLimits())
  }

  @Test
  fun `a test package of its own is apart from the package beside it`() {
    val files = mapOf(
      "go.mod" to "module m\n",
      "a/a.go" to "package a\n\nfunc inner() {}\n\nfunc Use() { inner(); outer() }\n",
      "a/a_test.go" to "package a\n\nfunc inTest() { inner() }\n",
      "a/x_test.go" to "package a_test\n\nfunc outer() {}\n\nfunc T() { inner() }\n",
      "b/b.go" to "package b\n\nimport \"m/a\"\n\nfunc B() { a.Use(); a.inTest() }\n",
    )
    assertTrue(click(files, "a/a_test.go", "inTest() { inner()", "inner") is Resolution.Exact)
    assertTrue(click(files, "a/x_test.go", "T() { inner()", "inner") !is Resolution.Exact, "the outside test package does not see the package's own names")
    assertTrue(click(files, "a/a.go", "outer()", "outer") !is Resolution.Exact)
    assertTrue(click(files, "b/b.go", "a.Use()", "Use") is Resolution.Exact)
    assertEquals(Resolution.Nothing, click(files, "b/b.go", "a.inTest()", "inTest"), "a test file's names are not the package's for those who import it")
  }

  @Test
  fun `without a go mod an import is not guessed at`() {
    val files = mapOf("a/a.go" to "package a\n\nfunc Use() {}\n", "b/b.go" to "package b\n\nimport \"m/a\"\n\nfunc B() { a.Use() }\n")
    assertEquals(Resolution.Outside("m/a"), click(files, "b/b.go", "a.Use()", "Use"))
  }

  @Test
  fun `a package named otherwise than its folder is known by its files`() {
    val files = mapOf(
      "go.mod" to "module m\n",
      "go-yaml/y.go" to "package yaml\n\nfunc Load() {}\n",
      "b/b.go" to "package b\n\nimport \"m/go-yaml\"\n\nfunc B() { yaml.Load() }\n",
    )
    val found = click(files, "b/b.go", "yaml.Load()", "Load")
    assertEquals("go-yaml/y.go", (found as Resolution.Exact).target.relative)
  }

  private fun exactHead(found: Resolution): String? = (found as? Resolution.Exact)?.target?.decl?.head

  @Test
  fun `the right side of a short declaration still means the outer name`() {
    val files = mapOf("a.go" to "package p\n\nvar x = 1\n\nfunc f() {\n\tx := x + 1\n\t_ = x\n}\n")
    assertEquals("var x = 1", exactHead(click(files, "a.go", "x + 1", "x")))
    assertEquals("x := x + 1", exactHead(click(files, "a.go", "_ = x", "x")))
  }

  @Test
  fun `a key of a named map's literal is the constant, of a struct's the field`() {
    val files = mapOf("a.go" to "package p\n\ntype M map[string]int\n\nconst K = \"key\"\n\nfunc (M) K() {}\n\ntype S struct{ K int }\n\nvar value = M{K: 1}\n\nvar other = S{K: 2}\n")
    assertEquals("const K = \"key\"", exactHead(click(files, "a.go", "M{K: 1}", "K")))
    assertEquals("type S struct{ K int }", exactHead(click(files, "a.go", "S{K: 2}", "K")))
  }

  @Test
  fun `a type of the outside test package is not the package's type of that name`() {
    val files = mapOf(
      "a.go" to "package p\n\ntype Inner struct{}\n\nfunc (Inner) M() {}\n\ntype T struct{ Inner }\n\nfunc f(t T) { t.M() }\n",
      "external_test.go" to "package p_test\n\ntype T struct{}\n\nfunc (T) M() {}\n",
    )
    val found = click(files, "a.go", "t.M()", "M") as Resolution.Exact
    assertEquals("a.go", found.target.relative)
  }

  @Test
  fun `a type declared inside a function is not taken for the package's`() {
    val files = mapOf("a.go" to "package p\n\ntype T struct{ X int }\n\nfunc f() {\n\ttype T struct{ X string }\n\tvar t T\n\t_ = t.X\n}\n")
    assertTrue(click(files, "a.go", "_ = t.X", "X") !is Resolution.Exact)
  }

  @Test
  fun `a value declared twice under build constraints gives both its types' members`() {
    val files = mapOf(
      "types.go" to "package p\n\ntype A struct{}\n\ntype B struct{}\n\nfunc (A) Save() {}\n\nfunc (B) Save() {}\n\nfunc f() { current.Save() }\n",
      "current_linux.go" to "package p\n\nvar current A\n",
      "current_windows.go" to "package p\n\nvar current B\n",
    )
    val found = click(files, "types.go", "current.Save()", "Save") as Resolution.Candidates
    assertEquals(2, found.total)
  }

  @Test
  fun `a call's result is followed only as far as it is certain`() {
    val files = mapOf(
      "types.go" to "package p\n\ntype A struct{}\n\ntype B struct{}\n\nfunc (A) Save() {}\n\nfunc (B) Save() {}\n\nfunc New() *A { return nil }\n\n" +
        "func f() {\n\tx := open()\n\tx.Save()\n\tNew := func() *B { return nil }\n\ty := New()\n\ty.Save()\n\tz, w := two()\n\tw.Save()\n\t_ = z\n}\n",
      "open_linux.go" to "package p\n\nfunc open() *A { return nil }\n\nfunc two() (int, B) { return 0, B{} }\n",
      "open_darwin.go" to "package p\n\nfunc open() *B { return nil }\n",
    )
    assertEquals(2, (click(files, "types.go", "x.Save()", "Save") as Resolution.Candidates).total, "a function declared twice gives both results")
    assertTrue(click(files, "types.go", "y.Save()", "Save") !is Resolution.Exact, "a local function value hides the package's function")
    assertEquals("func (B) Save() {}", exactHead(click(files, "types.go", "w.Save()", "Save")), "the second result by its position")
  }

  @Test
  fun `a result of a type parameter is not the package's type of that name`() {
    val files = mapOf("a.go" to "package p\n\ntype T struct{}\n\nfunc (T) Save() {}\n\ntype B struct{}\n\nfunc (B) Save() {}\n\n" +
      "func identity[T any](v T) T { return v }\n\ntype Box[T any] struct{ v T }\n\nfunc (b *Box[T]) Get() []T { return nil }\n\n" +
      "type Getter[T any] interface {\n\tOne() T\n}\n\n" +
      "func use(g Getter[B]) {\n\tx := identity(B{})\n\tx.Save()\n\tbox := &Box[B]{}\n\tfor _, y := range box.Get() {\n\t\ty.Save()\n\t}\n\tys := box.Get()\n\tfor _, z := range ys {\n\t\tz.Save()\n\t}\n\to := g.One()\n\to.Save()\n}\n")
    for (at in listOf("x.Save()", "z.Save()", "o.Save()")) {
      assertTrue(click(files, "a.go", at, "Save") !is Resolution.Exact, "$at is a type parameter's value")
    }
  }

  @Test
  fun `a receiver's type parameter is no package type inside its method`() {
    val files = mapOf("a.go" to "package p\n\ntype T struct{}\n\nfunc (T) Save() {}\n\ntype B struct{}\n\nfunc (B) Save() {}\n\n" +
      "type Box[T interface{ Save() }] struct{}\n\nfunc (b Box[T]) Use(xs []T, one T) {\n\tfor _, x := range xs {\n\t\tx.Save()\n\t}\n\tone.Save()\n}\n")
    for (at in listOf("x.Save()", "one.Save()")) assertTrue(click(files, "a.go", at, "Save") !is Resolution.Exact, "$at is of the receiver's type parameter")
  }

  @Test
  fun `a named result of a slice is a slice`() {
    val files = mapOf("a.go" to "package p\n\ntype A struct{}\n\nfunc (A) Save() {}\n\ntype B struct{}\n\nfunc (B) Save() {}\n\n" +
      "func items() (out []A) { return nil }\n\nfunc use() {\n\txs := items()\n\tfor _, x := range xs {\n\t\tx.Save()\n\t}\n}\n")
    assertEquals("func (A) Save() {}", exactHead(click(files, "a.go", "x.Save()", "Save")))
  }

  @Test
  fun `a type switch read only in part says nothing of the clauses it did not read`() {
    val filler = "\t\t_ = 0\n".repeat(6_000)
    val files = mapOf("a.go" to "package p\n\ntype A struct{}\n\nfunc (A) Save() {}\n\ntype B struct{}\n\nfunc (B) Save() {}\n\n" +
      "func use(x any) {\n\tswitch v := x.(type) {\n\tcase A:\n$filler\tcase B:\n\t\tv.Save()\n\t}\n}\n")
    val found = click(files, "a.go", "\t\tv.Save()", "Save")
    assertTrue(exactHead(found) != "func (A) Save() {}", "found $found")
  }

  @Test
  fun `values made of each other are not followed for ever`() {
    val files = mapOf("a.go" to "package p\n\ntype T struct{}\n\nfunc (T) Get() T { return T{} }\n\nvar p = q.Get()\n\nvar q = p.Get()\n\nfunc f() { _ = p.Get() }\n")
    val found = click(files, "a.go", "_ = p.Get()", "Get")
    assertTrue(found !is Resolution.Exact, "found $found")
  }

  @Test
  fun `a type switch's guard has a type only in a clause of one type`() {
    val files = mapOf("a.go" to "package p\n\ntype A struct{}\n\ntype B struct{}\n\nfunc (A) Save() {}\n\nfunc (B) Save() {}\n\n" +
      "func f(x any) {\n\tswitch v := x.(type) {\n\tcase A:\n\t\tv.Save()\n\tcase A, B:\n\t\tv.Save()\n\tcase nil:\n\t\tv.Save()\n\tdefault:\n\t\tv.Save()\n\t}\n}\n")
    val text = files.getValue("a.go")
    val saves = Regex("v\\.Save").findAll(text).map { it.range.first + 2 }.toList()
    assertEquals(4, saves.size)
    val found = saves.map { resolve(listOf(indexOfTexts("/p", files) { GoParser }), "a.go", GoParser.parse(text, "a.go"), it, GoRules, IndexLimits()) }
    assertEquals("func (A) Save() {}", exactHead(found[0]))
    assertTrue(found.drop(1).all { it is Resolution.Candidates }, "found $found")
  }

  @Test
  fun `a label does not lead to a variable of its name`() {
    val files = mapOf("a.go" to "package p\n\nvar L int\n\nfunc f() {\nL:\n\tfor {\n\t\tbreak L\n\t}\n}\n")
    assertEquals(Resolution.Nothing, click(files, "a.go", "break L", "L"))
  }

  @Test
  fun `a body after an index, after a tight else if, and a header around a function literal`() {
    val indexed = mapOf("a.go" to "package p\n\nvar x int\n\nfunc f(flags []bool) {\n\tif flags[0]{ x := 1; _ = x }\n\tuse(x)\n}\n")
    assertEquals("var x int", exactHead(click(indexed, "a.go", "use(x)", "x")))
    val chained = mapOf("a.go" to "package p\n\nvar x int\n\nfunc f() {\n\tif x := 1; false {} else if true{ use(x) }\n}\n")
    assertEquals("if x := 1; false {} else if true{ use(x) }", exactHead(click(chained, "a.go", "use(x)", "x")))
    val literal = mapOf("a.go" to "package p\n\nvar x int\n\nfunc f() {\n\tif x := func() int { if true {} ; return 1 }(); x > 0 {\n\t\t_ = x\n\t}\n\tuse(x)\n}\n")
    assertEquals("var x int", exactHead(click(literal, "a.go", "use(x)", "x")))
  }

  @Test
  fun `a value whose other declaration states no type is not certain`() {
    val files = mapOf(
      "common.go" to "package p\n\ntype A struct{ F int }\n\ntype B struct{ F int }\n\nfunc makeB() B { return B{} }\n\nfunc use() { _ = v.F }\n",
      "v_linux.go" to "package p\n\nvar v A\n",
      "v_windows.go" to "package p\n\nvar v = makeB()\n",
    )
    assertTrue(click(files, "common.go", "_ = v.F", "F") is Resolution.Candidates)
  }

  @Test
  fun `a function literal in an else if is not taken for its body`() {
    val files = mapOf("a.go" to "package p\n\nvar x int\n\nfunc f() {\n\tif x := 1; false {\n\t\t_ = x\n\t} else if func() bool { return true }() {\n\t\tuse(x)\n\t}\n}\n")
    assertEquals("if x := 1; false {", exactHead(click(files, "a.go", "use(x)", "x")))
  }

  @Test
  fun `a reading that leads through a type outside the roots is not certain`() {
    val files = mapOf(
      "go.mod" to "module m\n",
      "common.go" to "package p\n\nimport \"example.com/ext\"\n\ntype C struct{ F int }\n\ntype A struct{ X C }\n\ntype B struct{ ext.B }\n\nfunc f() { _ = v.X.F }\n",
      "v_linux.go" to "package p\n\nvar v A\n",
      "v_windows.go" to "package p\n\nvar v B\n",
    )
    assertTrue(click(files, "common.go", "_ = v.X.F", "F") !is Resolution.Exact)
  }

  @Test
  fun `a type declared twice gives the members of both, what one embeds among them`() {
    val files = mapOf(
      "common.go" to "package p\n\ntype B struct{ F int }\n\nfunc f(v T) { _ = v.F }\n",
      "t_linux.go" to "package p\n\ntype T struct{ F int }\n",
      "t_windows.go" to "package p\n\ntype T struct{ B }\n",
    )
    val found = click(files, "common.go", "_ = v.F", "F") as Resolution.Candidates
    assertEquals(setOf("common.go", "t_linux.go"), found.targets.map { it.relative }.toSet())
  }

  @Test
  fun `a field of a type parameter's type is not the package's type of that name`() {
    val files = mapOf("a.go" to "package p\n\ntype T struct{ F int }\n\ntype Actual struct{ F string }\n\ntype Box[T any] struct{ V T }\n\nfunc f(b Box[Actual]) { _ = b.V.F }\n")
    assertTrue(click(files, "a.go", "_ = b.V.F", "F") !is Resolution.Exact)
  }

  @Test
  fun `an interface that embeds interfaces has their methods`() {
    val files = mapOf(
      "go.mod" to "module m\n",
      "io/io.go" to "package io\n\ntype Closer interface {\n\tClose() error\n}\n",
      "a.go" to "package p\n\nimport \"m/io\"\n\ntype Reader interface {\n\tRead() int\n}\n\ntype RW interface {\n\tReader\n\tio.Closer\n\tWrite() int\n}\n\nfunc f(rw RW) {\n\trw.Read()\n\trw.Close()\n\trw.Write()\n}\n",
    )
    assertEquals("Read() int", exactHead(click(files, "a.go", "rw.Read()", "Read")))
    assertEquals("Close() error", exactHead(click(files, "a.go", "rw.Close()", "Close")))
    assertEquals("Write() int", exactHead(click(files, "a.go", "rw.Write()", "Write")))
    assertEquals("type Reader interface {", exactHead(click(files, "a.go", "\tReader\n", "Reader")))
  }

  @Test
  fun `the qualifier of a package named otherwise than its folder is its import`() {
    val files = mapOf(
      "go.mod" to "module m\n",
      "go-yaml/y.go" to "package yaml\n\nfunc Load() {}\n",
      "b/b.go" to "package b\n\nimport \"m/go-yaml\"\n\nfunc B() { yaml.Load() }\n",
    )
    assertEquals("import \"m/go-yaml\"", exactHead(click(files, "b/b.go", "yaml.Load()", "yaml")))
  }

  @Test
  fun `an interface that embeds one of its method's name still has the method`() {
    val files = mapOf("a.go" to "package p\n\ntype Read interface {\n\tRead()\n}\n\ntype I interface {\n\tRead\n}\n\nfunc f(i I) { i.Read() }\n")
    assertEquals("Read()", exactHead(click(files, "a.go", "i.Read()", "Read")))
  }

  @Test
  fun `a long function literal in an else if is stepped over all the same`() {
    val body = "_ = 0; ".repeat(700)
    val files = mapOf("a.go" to "package p\n\nvar x int\n\nfunc f() {\n\tif x := 1; false {\n\t} else if func() bool {\n\t\t$body\n\t\treturn true\n\t}() {\n\t\tuse(x)\n\t}\n}\n")
    assertEquals("if x := 1; false {", exactHead(click(files, "a.go", "use(x)", "x")))
  }

  @Test
  fun `embedding deeper than is followed is not certain`() {
    val files = mapOf(
      "go.mod" to "module m\n",
      "common.go" to "package p\n\nimport \"example.com/ext\"\n\ntype C struct{ F int }\n\ntype A struct{ X C }\n\ntype B struct{ B1 }\n\ntype B1 struct{ B2 }\n\n" +
                     "type B2 struct{ B3 }\n\ntype B3 struct{ B4 }\n\ntype B4 struct{ ext.E }\n\nfunc f() { _ = v.X.F }\n",
      "v_linux.go" to "package p\n\nvar v A\n",
      "v_windows.go" to "package p\n\nvar v B\n",
    )
    assertTrue(click(files, "common.go", "_ = v.X.F", "F") !is Resolution.Exact)
  }

  @Test
  fun `the file's import is meant before a value of the package in another file`() {
    val files = mapOf(
      "go.mod" to "module m\n",
      "go-yaml/y.go" to "package yaml\n\nfunc Load() {}\n",
      "b/use_linux.go" to "package b\n\nimport \"m/go-yaml\"\n\nfunc B() { yaml.Load() }\n",
      "b/value_windows.go" to "package b\n\nvar yaml int\n",
    )
    assertEquals("import \"m/go-yaml\"", exactHead(click(files, "b/use_linux.go", "yaml.Load()", "yaml")))
  }
}
