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

  /** Folders on disk under a root, as `list` of [excludedFolders] sees them: (folders, links) right under each. */
  private val disk = mapOf(
    "" to (listOf("a", "b", "c", "node_modules") to listOf("out")),
    "a" to (listOf("junk") to emptyList()),
    "b" to (listOf("junk") to emptyList()),
    "c" to (listOf("d", "e") to emptyList()),
    "c/d" to (listOf("junk") to emptyList()),
  )
  private val looked = ArrayList<String>()
  private fun list(folder: String): Pair<List<String>, List<String>> = (disk[folder] ?: (emptyList<String>() to emptyList())).also { looked += folder }
  private val langFiles = listOf("a/x.py", "b/y.py", "c/d/z.py", "top.py")

  @Test
  fun `folders under a content root that hold no file of the language are left out, and every link`() {
    assertEquals(listOf("a/junk", "b/junk", "c/d/junk", "c/e", "git/link", "node_modules", "out"), excludedFolders("", langFiles, listOf("git/link"), 100, ::list))
    // A content root deeper down: only what lies under it.
    assertEquals(listOf("c/d/junk"), excludedFolders("c/d", langFiles, listOf("git/link"), 100, ::list))
    // Each kept folder is read once.
    looked.clear()
    excludedFolders("", langFiles, emptyList(), 100, ::list)
    assertEquals(listOf("", "a", "b", "c", "c/d"), looked)
  }

  @Test
  fun `Codex round 2 - past the cap of kept folders, the rest is left out whole, not let in unread`() {
    // Three kept folders: the root, a and b. c holds a file, but past the cap it is left out with all under it.
    assertEquals(listOf("a/junk", "b/junk", "c", "node_modules", "out"), excludedFolders("", langFiles, emptyList(), 3, ::list))
  }

  @Test
  fun `Codex round 2 - a tab's file in no source root, or in a folder left out, has its root read again`() {
    val content = listOf("/r/src" to listOf("/r/src/empty", "/r/src/node_modules"))
    assertEquals(false, readAgain("/r/src/shop/A.java", listOf("/r/src"), content))
    assertEquals(true, readAgain("/r/tools/B.java", listOf("/r/src"), content))
    // A folder that was left out while it held no file: an agent put one there since.
    assertEquals(true, readAgain("/r/src/empty/C.java", listOf("/r/src"), content))
    assertEquals(false, readAgain("/r/src/emptyish/C.java", listOf("/r/src"), content))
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
  fun `Codex round 2 - a module whose left-out folders changed is made again`() {
    val roots = listOf(CodeRoot("/p", "/p", null, null))
    val sources = mapOf("/p" to listOf("/p/src"))
    val before = pluginModules(roots, setOf("/p"), sources, mapOf("/p" to listOf("/p/src" to listOf("/p/src/empty"))))
    val after = pluginModules(roots, setOf("/p"), sources, mapOf("/p" to listOf("/p/src" to emptyList())))
    assertEquals(listOf("/p/src" to listOf("/p/src/empty")), before.single().content)
    assertEquals(ModuleChange(after, listOf(after.single().name)), moduleChange(after, mapOf(before.single().name to before.single())))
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
