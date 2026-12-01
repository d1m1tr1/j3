package j3.code.rust

import j3.code.IndexLimits
import j3.code.Resolution
import j3.code.indexOfTexts
import j3.code.offsetOf
import j3.code.resolve
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RustRulesTest {
  private val files = setOf(
    "Cargo.toml", "src/lib.rs", "src/main.rs", "src/store.rs", "src/store/repo.rs", "src/net/mod.rs", "src/net/tcp.rs",
    "src/bin/tool.rs", "src/bin/big/main.rs", "src/bin/big/part.rs", "tests/it.rs",
  )
  private val exists: (String) -> Boolean = { it in files }

  @Test
  fun `a module becomes a file`() {
    assertEquals("src/store.rs", rustModuleFile("src/lib.rs", listOf("store"), exists), "mod x beside the crate's root")
    assertEquals("src/net/mod.rs", rustModuleFile("src/lib.rs", listOf("net"), exists), "x/mod.rs")
    assertEquals("src/store/repo.rs", rustModuleFile("src/store.rs", listOf("repo"), exists), "a child of a file that is not mod.rs is in its own folder")
    assertEquals("src/net/tcp.rs", rustModuleFile("src/net/mod.rs", listOf("tcp"), exists), "a child of mod.rs is beside it")
    assertEquals("src/net/tcp.rs", rustModuleFile("src/store/repo.rs", listOf("crate", "net", "tcp"), exists))
    assertEquals("src/store.rs", rustModuleFile("src/store/repo.rs", listOf("super"), exists))
    assertEquals("src/lib.rs", rustModuleFile("src/store/repo.rs", listOf("super", "super"), exists), "the crate's root, the library before the binary")
    assertEquals("src/store/repo.rs", rustModuleFile("src/store/repo.rs", listOf("self"), exists))
    assertEquals("src/net/tcp.rs", rustModuleFile("src/store/repo.rs", listOf("super", "super", "net", "tcp"), exists))
    assertEquals("src/bin/big/part.rs", rustModuleFile("src/bin/big/main.rs", listOf("part"), exists), "a binary in a folder has its own root")
    assertEquals("src/bin/big/main.rs", rustModuleFile("src/bin/big/part.rs", listOf("crate"), exists))
    assertEquals("src/bin/tool.rs", rustModuleFile("src/bin/tool.rs", listOf("crate"), exists), "a binary of one file is its own root")
    assertEquals("tests/it.rs", rustModuleFile("tests/it.rs", listOf("self"), exists))
    assertNull(rustModuleFile("src/lib.rs", listOf("super"), exists), "nothing is above the crate")
    assertNull(rustModuleFile("src/lib.rs", listOf("gone"), exists), "a module with no file")
    assertNull(rustModuleFile("src/lib.rs", listOf("crate", "store", ".."), exists))
    assertNull(rustModuleFile("other/x.rs", listOf("crate"), exists), "outside any package")
  }

  @Test
  fun `the members of a workspace`() {
    assertEquals(listOf("app", "crates/*", "tools/gen"),
                 cargoMembers("[workspace]\nmembers = [\n  \"app\", # the app\n  \"crates/*\",\n]\nexclude = [\"old\"]\n\n[workspace.package]\nmembers = [\"no\"]\n[workspace.members]\n" +
                              "\n[workspace]\nmembers = ['tools/gen']\n"))
    assertEquals(emptyList<String>(), cargoMembers("[package]\nname = \"a\"\nmembers = [\"x\"]\n"))
    assertEquals(listOf("a", "b"), cargoMembers("workspace.members = [\"a\", \"b\"]\n"))
    assertEquals(emptyList<String>(), cargoMembers("[workspace]\nmembers = [\"../out\", \"/abs\", \"ok/../../x\"]\n"), "a member that leaves the workspace's folder")
  }

  @Test
  fun `a package, its library and its dependencies`() {
    val toml = "[package]\nname = \"shop-store\"\n\n[lib]\nname = \"store\"\npath = \"src/store.rs\"\n\n[dependencies]\nserde = \"1\"\nlocal = { path = \"../local\", package = \"real-local\" }\n" +
               "shared = { workspace = true }\n\n[dependencies.other]\npath = \"../other\"\n\n[dev-dependencies]\nhelp.path = \"../help\"\n[target.'cfg(unix)'.dependencies]\nnix = \"0.1\"\n"
    val found = cargoPackage(toml)!!
    assertEquals("shop-store", found.name)
    assertEquals("store", found.libName)
    assertEquals("src/store.rs", found.libPath)
    assertEquals(
      mapOf(
        "serde" to CargoDep(null, false, "serde"),
        "local" to CargoDep("../local", false, "real-local"),
        "shared" to CargoDep(null, true, "shared"),
        "other" to CargoDep("../other", false, "other"),
        "help" to CargoDep("../help", false, "help"),
        "nix" to CargoDep(null, false, "nix"),
      ),
      found.deps,
    )
    assertNull(cargoPackage("[workspace]\nmembers = []\n"))
    assertEquals(mapOf("shop-store" to CargoDep("crates/store", false, "shop-store")),
                 cargoWorkspaceDeps("[workspace.dependencies]\nshop-store = { path = \"crates/store\" }\n"))
  }

  @Test
  fun `a name used in a block that imports by a glob is not taken for the module's`() {
    val texts = mapOf(
      "Cargo.toml" to "[package]\nname = \"a\"\n",
      "src/lib.rs" to "mod shapes;\npub fn Open() {}\nfn f() {\n    use shapes::Kind::*;\n    let _ = Open;\n}\nfn g() {\n    use outside::*;\n    let _ = Open;\n}\nfn h() { Open(); }\n",
      "src/shapes.rs" to "pub enum Kind { Open, Shut }\n",
    )
    val index = indexOfTexts("/r", texts) { RustParser }
    val text = texts.getValue("src/lib.rs")
    val symbols = RustParser.parse(text, "src/lib.rs")
    fun at(at: String, on: String) = resolve(listOf(index), "src/lib.rs", symbols, offsetOf(text, at, on), RustRules, IndexLimits())
    val first = at("Open;\n}\nfn g", "Open")
    assertTrue(first is Resolution.Exact && first.target.relative == "src/shapes.rs", "the block's glob wins: $first")
    val second = at("Open;\n}\nfn h", "Open")
    assertTrue(second !is Resolution.Exact, "a glob from outside may bring it: never certain: $second")
    val third = at("Open(); }", "Open")
    assertTrue(third is Resolution.Exact && third.target.relative == "src/lib.rs", "$third")
  }

  @Test
  fun `a named import beats a glob, two globs of one name are a list, a macro of an inline module stays in it`() {
    val text = "mod a { pub fn same() {} pub fn only_a() {} macro_rules! hidden { () => {} } fn inside() { hidden!(); } }\n" +
               "mod b { pub fn same() {} }\nmod c { pub fn same() {} }\n" +
               "mod pick {\n    use super::a::*;\n    use super::b::*;\n    use super::c::same;\n    fn f() { same(); only_a(); }\n}\n" +
               "mod both {\n    use super::a::*;\n    use super::b::*;\n    fn g() { same(); }\n}\n" +
               "fn h() { hidden!(); }\nuse a as alias;\nfn k() { alias::only_a(); }\n"
    val texts = mapOf("Cargo.toml" to "[package]\nname = \"a\"\n", "src/lib.rs" to text)
    val index = indexOfTexts("/r", texts) { RustParser }
    val symbols = RustParser.parse(text, "src/lib.rs")
    fun at(offset: Int) = resolve(listOf(index), "src/lib.rs", symbols, offset, RustRules, IndexLimits())
    fun line(found: Resolution) = (found as? Resolution.Exact)?.target?.decl?.line
    assertEquals(3, line(at(text.indexOf("same(); only_a"))), "the named import of c")
    assertEquals(1, line(at(text.indexOf("only_a(); }\n}"))), "through the glob of a")
    val both = at(text.indexOf("same(); }\n}\nfn h"))
    assertTrue(both is Resolution.Candidates && both.total == 2, "two globs bring it: $both")
    assertEquals(1, line(at(text.indexOf("hidden!(); } }"))), "inside its module")
    assertTrue(at(text.indexOf("hidden!(); }\nuse")) !is Resolution.Exact, "outside its module it is not certain")
    assertEquals(1, line(at(text.indexOf("only_a(); }\n", text.indexOf("alias::")))), "a module under another name")
  }

  @Test
  fun `an inline module does not see a name it neither declares nor imports`() {
    val texts = mapOf(
      "Cargo.toml" to "[package]\nname = \"a\"\n",
      "src/lib.rs" to "pub struct Shared;\nmod quiet {\n    use other::*;\n    fn f() -> Shared { todo!() }\n}\nmod open {\n    use super::*;\n    fn f() -> Shared { todo!() }\n}\n",
    )
    val index = indexOfTexts("/r", texts) { RustParser }
    val text = texts.getValue("src/lib.rs")
    val symbols = RustParser.parse(text, "src/lib.rs")
    val quiet = resolve(listOf(index), "src/lib.rs", symbols, offsetOf(text, "-> Shared { todo", "Shared"), RustRules, IndexLimits())
    assertTrue(quiet !is Resolution.Exact, "$quiet")
    val open = resolve(listOf(index), "src/lib.rs", symbols, text.lastIndexOf("Shared"), RustRules, IndexLimits())
    assertTrue(open is Resolution.Exact && open.target.decl.line == 1, "$open")
  }
}
