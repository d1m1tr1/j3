package j3.code.ts

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TsConfigTest {
  @Test
  fun `tsconfig with comments`() {
    val text = "{ // base\n \"compilerOptions\": { \"baseUrl\": \".\", \"paths\": { \"@app/*\": [\"src/*\"], }, }, \"extends\": \"./tsconfig.base.json\" }"
    assertEquals(TsPaths(".", mapOf("@app/*" to listOf("src/*")), "./tsconfig.base.json"), tsPaths(text))
    assertEquals("{\"a\": \"// not a comment\", \"b\": [1, 2 ] }", looseJson("{\"a\": \"// not a comment\", /* c */\"b\": [1, 2,] }").replace("  ", " ").replace("  ", " "))
    assertEquals("{\"a\":\"x\\\"//y\"}", looseJson("{\"a\":\"x\\\"//y\"}"))
    assertNull(tsPaths("not json"))
    assertEquals(TsPaths(null, emptyMap(), null), tsPaths("{}"))
    assertEquals(TsPaths(null, emptyMap(), "./a.json"), tsPaths("{\"extends\": [\"./a.json\", \"./b.json\"]}"))
  }

  @Test
  fun `the config nearest above a file, with what it extends`() {
    val configs = mapOf(
      "tsconfig.json" to TsPaths(".", mapOf("@app/*" to listOf("src/*")), "./tsconfig.base.json"),
      "tsconfig.base.json" to TsPaths(null, mapOf("@base/*" to listOf("base/*")), null),
      "packages/ui/tsconfig.json" to TsPaths("src", emptyMap(), "../../tsconfig.json"),
      "packages/ui/jsconfig.json" to TsPaths("js", emptyMap(), null),
      "apps/web/jsconfig.json" to TsPaths(null, mapOf("~/*" to listOf("./lib/*", "../../outside/*", "../../../etc/*")), null),
      "loop/tsconfig.json" to TsPaths(null, emptyMap(), "./tsconfig.json"),
    )
    assertEquals(TsPaths("", mapOf("@app/*" to listOf("src/*")), null), tsConfigFor("src/a/b.ts", configs))
    assertEquals(TsPaths("packages/ui/src", mapOf("@app/*" to listOf("src/*")), null), tsConfigFor("packages/ui/src/x.tsx", configs))
    assertEquals(TsPaths(null, mapOf("~/*" to listOf("apps/web/lib/*", "outside/*")), null), tsConfigFor("apps/web/pages/i.jsx", configs))
    assertEquals(TsPaths(null, emptyMap(), null), tsConfigFor("loop/a.ts", configs))
    assertNull(tsConfigFor("a.ts", emptyMap()))
    assertEquals(TsPaths(null, mapOf("@base/*" to listOf("base/*")), null), tsConfigFor("a.ts", mapOf("tsconfig.json" to TsPaths(null, emptyMap(), "./tsconfig.base"), "tsconfig.base.json" to TsPaths(null, mapOf("@base/*" to listOf("base/*")), null))))
  }

  @Test
  fun `exports of package json`() {
    assertEquals("./src/feature/login.ts", packageEntry("{\"exports\": {\"./feature/*\": \"./src/feature/*.ts\"}}", "./feature/login"))
    assertEquals("lib/i.js", packageEntry("{\"main\": \"lib/i.js\"}", "."))
    assertNull(packageEntry("{\"exports\": {\"./feature/*\": \"./src/feature/*.ts\"}}", "./other"))
    assertNull(packageEntry("{\"exports\": {\".\": \"./i.js\"}}", "./deep"))
    assertEquals("./src/index.ts", packageEntry("{\"exports\": {\".\": {\"types\": \"./src/index.ts\", \"default\": \"./dist/i.js\"}}}", "."))
    assertEquals("./esm/i.js", packageEntry("{\"exports\": {\"import\": \"./esm/i.js\", \"require\": \"./cjs/i.js\"}}", "."))
    assertEquals("./i.js", packageEntry("{\"exports\": \"./i.js\", \"main\": \"old.js\"}", "."))
    val dual = "{\"exports\": {\"import\": \"./esm/i.js\", \"require\": \"./cjs/i.js\", \"default\": \"./d.js\"}}"
    assertEquals("./cjs/i.js", packageEntry(dual, ".", require = true))
    assertEquals("./esm/i.js", packageEntry(dual, ".", require = false))
    assertEquals("./d.js", packageEntry("{\"exports\": {\".\": {\"import\": \"./esm/i.js\", \"default\": \"./d.js\"}}}", ".", require = true))
    assertEquals("./t.d.ts", packageEntry("{\"exports\": {\".\": {\"types\": \"./t.d.ts\", \"require\": \"./c.js\"}}}", ".", require = true))
    assertEquals("./c/x.js", packageEntry("{\"exports\": {\"./f/*\": {\"import\": \"./e/*.js\", \"require\": \"./c/*.js\"}}}", "./f/x", require = true))
    assertEquals("./fallback.js", packageEntry("{\"exports\": {\".\": {\"default\": \"./fallback.js\", \"require\": \"./cjs.js\"}}}", ".", require = true), "the first condition that holds, in the order written")
    assertEquals("./fallback.js", packageEntry("{\"exports\": {\".\": {\"default\": \"./fallback.js\", \"import\": \"./esm.js\"}}}", "."))
    assertNull(packageEntry("{\"exports\": {\".\": {\"import\": \"./esm.js\"}}}", ".", require = true), "what is said for import only is not what a require gets")
    assertNull(packageEntry("{\"exports\": {\".\": {\"require\": \"./cjs.js\"}}}", "."))
    assertNull(packageEntry("{\"exports\": {\".\": {\"default\": null, \"require\": \"./cjs.js\"}}}", ".", require = true), "a condition that holds and gives nothing closes the export")
    assertEquals("./cjs.js", packageEntry("{\"exports\": {\".\": {\"import\": null, \"require\": \"./cjs.js\"}}}", ".", require = true))
    assertEquals("./ok.js", packageEntry("{\"exports\": {\".\": [null, \"./ok.js\"]}}", "."), "in a list what gives nothing is passed over")
    assertNull(packageEntry("{\"exports\": {\".\": {\"import\": [null], \"default\": \"./fallback.js\"}}}", "."), "a list that holds and gives nothing closes the export as a null does")
    assertEquals("./fallback.js", packageEntry("{\"exports\": {\".\": {\"import\": [{\"require\": \"./c.js\"}], \"default\": \"./fallback.js\"}}}", "."), "a list in which no condition holds is passed over")
    assertNull(packageEntry("{\"exports\": {\"./*\": \"./public/*.js\", \"./*.private\": null}}", "./x.private"), "of two patterns that start alike the longer is the narrower")
    assertNull(packageEntry("{\"exports\": {\"./*.private\": null, \"./*\": \"./public/*.js\"}}", "./x.private"), "in whichever order they are written")
    assertEquals("./public/x.js", packageEntry("{\"exports\": {\"./*.private\": null, \"./*\": \"./public/*.js\"}}", "./x"))
    assertNull(packageEntry("{\"exports\": {\"./*\": \"./public/*.js\", \"./private/*\": {\"default\": null}}}", "./private/x"), "the narrower pattern is the one, and it is closed")
    assertEquals("./public/y.js", packageEntry("{\"exports\": {\"./*\": \"./public/*.js\", \"./private/*\": {\"default\": null}}}", "./y"))
    assertEquals("./n/c.js", packageEntry("{\"exports\": {\".\": {\"node\": {\"import\": \"./n/e.js\", \"require\": \"./n/c.js\"}}}}", ".", require = true))
    assertEquals("./n/i.js", packageEntry("{\"exports\": {\".\": {\"node\": {\"default\": \"./n/i.js\"}}}}", "."))
    assertEquals("./a.js", packageEntry("{\"exports\": {\".\": [{\"unknown\": 1}, \"./a.js\"]}}", "."))
    assertEquals("types/i.d.ts", packageEntry("{\"types\": \"types/i.d.ts\", \"module\": \"m.js\", \"main\": \"c.js\"}", "."))
    assertEquals("m.js", packageEntry("{\"module\": \"m.js\", \"main\": \"c.js\"}", "."))
    assertEquals("./deep/x", packageEntry("{\"main\": \"c.js\"}", "./deep/x"), "without exports a path into the package is that path")
    assertNull(packageEntry("{}", "."))
    assertNull(packageEntry("nope", "."))
    assertNull(packageEntry("{\"exports\": {\"./a\": null}}", "./a"))
  }

  @Test
  fun `the folders of a workspace`() {
    val folders = listOf("packages/ui", "packages/core", "packages/deep/x", "apps/web", "tools/cli", "elsewhere")
    assertEquals(listOf("packages/ui", "packages/core"), workspaceDirs("{\"workspaces\": [\"packages/*\"]}", folders))
    assertEquals(listOf("packages/ui", "packages/core", "packages/deep/x", "tools/cli"), workspaceDirs("{\"workspaces\": {\"packages\": [\"packages/**\", \"tools/cli\", \"!x\"]}}", folders))
    assertEquals(listOf("apps/web"), workspaceDirs("{\"workspaces\": [\"./apps/w*\", \"../out/*\"]}", folders))
    assertEquals(emptyList<String>(), workspaceDirs("{}", folders))
  }

  @Test
  fun `a specifier becomes a file`() {
    val files = setOf(
      "src/a/b.ts", "src/a/c.ts", "src/d/index.tsx", "src/x/y.ts", "packages/ui/src/index.ts", "packages/ui/package.json", "src/a/e.jsx", "src/a/types.d.ts",
      "lib/z.js", "node_modules/tiny/index.js", "node_modules/tiny/package.json", "src/a/node_modules/near/main.js", "src/a/node_modules/near/package.json", "src/a/f.mjs",
    )
    val texts = mapOf(
      "packages/ui/package.json" to "{\"name\": \"@acme/ui\", \"exports\": {\".\": {\"types\": \"./src/index.ts\"}}}",
      "node_modules/tiny/package.json" to "{\"main\": \"index.js\"}",
      "src/a/node_modules/near/package.json" to "{\"main\": \"../../../../outside.js\"}",
    )
    val config = TsPaths("", mapOf("@app/*" to listOf("src/*"), "exact" to listOf("lib/z.js")), null)
    val packages = mapOf("@acme/ui" to "packages/ui")
    fun file(specifier: String, from: String = "src/a/b.ts") = moduleFile(from, specifier, config, packages, { it in files }, { texts[it] })
    assertEquals("src/a/c.ts", file("./c"))
    assertEquals("src/a/c.ts", file("./c.js"))
    assertEquals("src/a/e.jsx", file("./e.js"))
    assertEquals("src/a/f.mjs", file("./f.mjs"))
    assertEquals("src/a/types.d.ts", file("./types"))
    assertEquals("src/d/index.tsx", file("../d"))
    assertEquals("src/x/y.ts", file("@app/x/y"))
    assertEquals("lib/z.js", file("exact"))
    assertEquals("lib/z.js", file("lib/z"), "through the base folder")
    assertEquals("packages/ui/src/index.ts", file("@acme/ui"))
    assertNull(file("@acme/ui/hidden"), "what a package does not export")
    assertEquals("node_modules/tiny/index.js", file("tiny"))
    assertNull(file("near"), "an entry that leaves the root")
    assertNull(file("react"))
    assertNull(file("../../../outside"))
    assertNull(file("/etc/passwd"))
    assertNull(file("./missing"))
    assertNull(file(""))
    assertEquals("src/a/c.ts", moduleFile("src/a/b.ts", "./c", null, emptyMap(), { it in files }))
  }

  @Test
  fun `a package's own imports and a folder's package json`() {
    val files = setOf(
      "src/use.ts", "node_modules/dep/index.d.ts", "src/node_modules/dep/index.d.ts", "fallback/feature/x.ts", "src/lib/index.ts", "src/lib/actual.d.ts",
      "src/ok/index.ts", "src/ok/real.d.ts", "sub/a.ts", "sub/inner.ts",
    )
    val many = (0 until 500).joinToString("") { "\"#unused$it\": null, " }
    val texts = mapOf(
      "package.json" to "{\"imports\": {\"#*\": \"./fallback/*.ts\", $many\"#feature/*\": null, \"#dep\": \"dep\"}}",
      "node_modules/dep/package.json" to "{\"types\": \"./index.d.ts\"}",
      "src/node_modules/dep/package.json" to "{\"types\": \"./index.d.ts\"}",
      "src/lib/package.json" to "{\"types\": \"./actual.d.ts\",",
      "src/ok/package.json" to "{\"types\": \"./real.d.ts\"}",
      "sub/package.json" to "{\"imports\": {\"#in\": \"./inner.ts\", \"#up\": \"../src/use.ts\", \"#loop\": \"#in\"}}",
    )
    fun file(specifier: String, from: String = "src/use.ts") = moduleFile(from, specifier, null, emptyMap(), { it in files }, { texts[it] })
    assertEquals("node_modules/dep/index.d.ts", file("#dep"), "a package an import maps to is looked for from the package that maps it")
    assertNull(file("#feature/x"), "past the patterns read nothing is certain")
    assertNull(file("./lib"), "a half-written package.json says nothing of its folder")
    assertEquals("src/ok/real.d.ts", file("./ok"))
    assertEquals("sub/inner.ts", file("#in", "sub/a.ts"), "the nearest package.json above the file")
    assertNull(file("#up", "sub/a.ts"), "an entry that leaves the package")
    assertNull(file("#loop", "sub/a.ts"), "an entry that is another # name")
    val nested = setOf("src/use.ts", "node_modules/dep/index.d.ts", "src/node_modules/dep/index.d.ts", "src/node_modules/dep/package.json", "node_modules/dep/package.json")
    val broken = mapOf("src/node_modules/dep/package.json" to "{\"types\":", "node_modules/dep/package.json" to "{\"types\": \"./index.d.ts\"}")
    assertNull(moduleFile("src/use.ts", "dep", null, emptyMap(), { it in nested }, { broken[it] }), "a half-written nearer package hides the outer one")
    // The nearer package.json is written meanwhile: whole at the first read, half at the next.
    var reads = 0
    val changing = { path: String ->
      if (path == "src/node_modules/dep/package.json") (if (reads++ == 0) "{\"types\": \"./local.d.ts\"}" else "{\"types\":") else broken[path]
    }
    assertEquals("src/node_modules/dep/index.d.ts", moduleFile("src/use.ts", "dep", null, emptyMap(), { it in nested }, changing),
                 "a package.json read once: the nearer package answers as that reading says, the outer one never")
  }
}
