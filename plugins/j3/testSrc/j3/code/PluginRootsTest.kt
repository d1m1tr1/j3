package j3.code

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PluginRootsTest {
  @Test
  fun `the package of a Java or Kotlin file`() {
    assertEquals("com.acme.shop", packageOf("// c\npackage com.acme.shop;\nclass A {}"))
    assertNull(packageOf("/* package x; */ class A {}"))
    assertEquals("a.b", packageOf("package  a . b ;"))
    // Kotlin: no semicolon, and file annotations may stand before it.
    assertEquals("shop.store", packageOf("@file:JvmName(\"Store\")\n\npackage shop.store\n\nclass Store"))
    assertEquals("x", packageOf("/** doc */\n@Deprecated\npackage x;"))
    // A declaration before it: that is no package line of the file.
    assertNull(packageOf("class A {}\npackage b;"))
    assertNull(packageOf(""))
  }

  @Test
  fun `source roots from packages`() {
    val packages = mapOf(
      "svc/src/main/java/com/acme/A.java" to "com.acme", "svc/src/test/java/com/acme/AT.java" to "com.acme",
      "tools/Gen.java" to null, "x/com/other/B.java" to "wrong.b",
    )
    assertEquals(listOf("svc/src/main/java", "svc/src/test/java", "tools"), sourceRoots(packages.keys.toList(), strict = true) { packages[it] })
    // Kotlin lets a file's folder differ from its package: that file's own folder is a root then.
    assertEquals(listOf("svc/src/main/java", "svc/src/test/java", "tools", "x/com/other"), sourceRoots(packages.keys.toList(), strict = false) { packages[it] })
    // A file at the top with no package: the top is a root.
    assertEquals(listOf(""), sourceRoots(listOf("Main.java"), strict = true) { null })
  }

  @Test
  fun `Python roots`() {
    assertEquals(listOf("src"), pythonRoots(listOf("pyproject.toml", "src/shop/__init__.py", "src/shop/store.py", "tests/test_store.py")))
    assertEquals(listOf("", "tools/lint"), pythonRoots(listOf("setup.py", "shop/__init__.py", "tools/lint/setup.cfg", "tools/lint/lint.py")))
    // No project file: the top of the repository.
    assertEquals(listOf(""), pythonRoots(listOf("app.py", "lib/util.py")))
    assertEquals(emptyList<String>(), pythonRoots(listOf("README.md")))
  }

  @Test
  fun `content roots are the source roots that lie in no other one`() {
    assertEquals(listOf(""), contentRoots(listOf("src/gen", "", "a/b")))
    assertEquals(listOf("z"), contentRoots(listOf("z", "z/y")))
    assertEquals(listOf("svc/src/main/java", "tools"), contentRoots(listOf("tools", "svc/src/main/java", "svc/src/main/java/gen")))
  }

  @Test
  fun `folders under a content root that hold no file of the language are left out`() {
    val files = listOf("src/a.py", "lib/x/b.py", "setup.py")
    assertEquals(listOf("docs", "node_modules"), idleFolders("", listOf("docs", "lib", "node_modules", "src"), files))
    assertEquals(listOf("y"), idleFolders("lib", listOf("x", "y"), files))
  }

  @Test
  fun `a module only where a tab of the language was opened`() {
    val api = CodeRoot("/p/api", "/p", null, null)
    val web = CodeRoot("/p/web", "/p", null, null)
    val t1 = CodeRoot("/w/t1", "/p", "t1", "/p/api")
    val sources = mapOf("/p/api" to listOf("/p/api/src"), "/w/t1" to listOf("/w/t1/src"), "/p/web" to listOf("/p/web/src"))
    val plans = pluginModules(listOf(api, web, t1), setOf("/p/api", "/w/t1"), sources)
    assertEquals(listOf("/p/api", "/w/t1"), plans.map { it.root })
    // The worktree's module never depends on its main checkout's; the main checkout's has none for a root with no tab.
    assertEquals(emptyList<String>(), plans.first { it.root == "/w/t1" }.dependsOn)
    assertEquals(emptyList<String>(), plans.first { it.root == "/p/api" }.dependsOn)
    assertEquals(moduleName("/p/api"), plans.first().name)
    assertEquals(true, moduleName("/p/api").matches(Regex("j3-[0-9a-f]{12}")))
    // With a tab in the sibling too, each depends on the other.
    val both = pluginModules(listOf(api, web), setOf("/p/api", "/p/web"), sources)
    assertEquals(listOf(listOf(moduleName("/p/web")), listOf(moduleName("/p/api"))), both.map { it.dependsOn })
  }

  @Test
  fun `only j3's modules are removed, and a changed one is made again`() {
    val plan = PluginModulePlan("j3-0a1b2c3d4e5f", "/p", listOf("/p/src"), emptyList())
    assertEquals(ModuleChange(emptyList(), listOf("j3-0a1b2c3d4e5f")), moduleChange(emptyList(), mapOf("j3-0a1b2c3d4e5f" to plan, "other" to null)))
    assertEquals(ModuleChange(emptyList(), emptyList()), moduleChange(listOf(plan), mapOf("j3-0a1b2c3d4e5f" to plan)))
    val moved = plan.copy(sourceRoots = listOf("/p/src", "/p/gen"))
    assertEquals(ModuleChange(listOf(moved), listOf("j3-0a1b2c3d4e5f")), moduleChange(listOf(moved), mapOf("j3-0a1b2c3d4e5f" to plan)))
    assertEquals(ModuleChange(listOf(plan), emptyList()), moduleChange(listOf(plan), emptyMap()))
  }

  @Test
  fun `the feature release of a JDK`() {
    assertEquals(21, jdkFeature("21.0.4"))
    assertEquals(8, jdkFeature("1.8.0_402"))
    assertEquals(17, jdkFeature("java version \"17.0.2\""))
    assertNull(jdkFeature("none"))
    assertNull(jdkFeature(null))
  }
}
