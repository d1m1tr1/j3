package j3.code.go

import j3.code.Resolution
import j3.code.Use
import j3.code.indexOfTexts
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
}
