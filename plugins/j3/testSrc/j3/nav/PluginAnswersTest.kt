package j3.nav

import j3.code.CodeRoot
import j3.code.Resolution
import j3.code.SymbolKind
import j3.code.ui.notFoundParts
import j3.code.ui.outsideParts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PluginAnswersTest {
  private val api = CodeRoot("/p/api", "/p", null, null)
  private val web = CodeRoot("/p/web", "/p", null, null)
  private val t1 = CodeRoot("/w/t1", "/p", "t1", "/p/api")
  private val roots = listOf(api, web, t1)

  private fun found(path: String, line: Int, name: String = "save", container: String? = null) =
    PluginFound(path, line, name, SymbolKind.METHOD, "Store", 0, "void $name(String id)", container)

  @Test
  fun `one place in the project opens, at its line`() {
    val answer = pluginAnswer("save", listOf(found("/p/api/src/shop/Store.java", 12)), api, roots)
    val open = answer as NavAnswer.Open
    assertEquals(listOf("/p/api", "src/shop/Store.java", 12, "void save(String id)"), listOf(open.target.root, open.target.relative, open.target.decl.line, open.target.decl.head))
  }

  @Test
  fun `several places are the counted list, in the order found`() {
    val answer = pluginAnswer("save", listOf(found("/p/api/src/A.java", 3), found("/p/web/src/B.java", 4)), api, roots) as NavAnswer.Choose
    assertEquals(Resolution.Candidates::class, answer.found::class)
    assertEquals(listOf("src/A.java", "src/B.java"), answer.found.targets.map { it.relative })
    assertEquals(2, answer.found.total)
    assertEquals("/p/api", answer.ownRoot)
  }

  @Test
  fun `a place outside every root is said, and nothing opens`() {
    val answer = pluginAnswer("println", listOf(found("/Library/Java/jdk/src.zip!/java/io/PrintStream.java", 800, "println", "java.io.PrintStream")), api, roots)
    assertEquals(NavAnswer.Say(outsideParts("java.io.PrintStream")), answer)
    // With no container known, the name is what is said.
    assertEquals(NavAnswer.Say(outsideParts("len")), pluginAnswer("len", listOf(found("/usr/lib/python/builtins.pyi", 1, "len")), api, roots))
  }

  @Test
  fun `nothing found is said so`() {
    assertEquals(NavAnswer.Say(notFoundParts()), pluginAnswer("x", emptyList(), api, roots))
  }

  @Test
  fun `a worktree's click never opens its main checkout's copy, and the list is cut at fifty`() {
    val answer = pluginAnswer("save", listOf(found("/p/api/src/A.java", 3), found("/w/t1/src/A.java", 3)), t1, roots)
    assertEquals("/w/t1", (answer as NavAnswer.Open).target.root)
    val many = (1..60).map { found("/p/api/src/F$it.java", it) }
    val list = pluginAnswer("save", many, api, roots) as NavAnswer.Choose
    assertEquals(50, list.found.targets.size)
    assertEquals(60, list.found.total)
    assertTrue(list.found.targets.all { it.root == "/p/api" })
  }

  @Test
  fun `the line of a place is found again in the text its tab holds`() {
    val target = j3.code.Target("/p/api", "src/A.java", j3.code.Decl("save", SymbolKind.METHOD, "A", 0, 3, null, true, "void save(String id) {"))
    assertEquals(3, pluginDeclLine(target, "class A {\n\n  void save(String id) {\n  }\n}\n"))
    // Two lines were written above it: the line that reads the same, nearest to the old one.
    assertEquals(5, pluginDeclLine(target, "class A {\n\n\n\n  void save(String id) {\n  }\n}\n"))
    // The line changed, the name is still on it.
    assertEquals(3, pluginDeclLine(target, "class A {\n\n  int save(long id) {\n  }\n}\n"))
    assertEquals(null, pluginDeclLine(target, "class A {\n}\n"))
  }

  @Test
  fun `the bar names the language being read, and a missing JDK`() {
    assertEquals("Reading Java sources · 38%", readingLine(j3.code.Lang.JAVA, 38))
    assertEquals("Reading Kotlin sources", readingLine(j3.code.Lang.KOTLIN, null))
    assertEquals("Reading Python sources · 99%", readingLine(j3.code.Lang.PYTHON, 100))
    assertEquals("Java: no JDK found · names of the JDK do not resolve", NO_JDK_LINE)
  }

  @Test
  fun `usages found by a plugin are grouped by file in the order of the roots and paths`() {
    val text = "class A {\n  void run() { save(1); save(2); }\n}\n"
    val first = text.indexOf("save")
    val hit = pluginHit("/p/api", "src/A.java", text, first, 4)
    assertEquals(listOf(2, 16, "void run() { save(1); save(2); }"), listOf(hit.line, hit.column, hit.text))
    assertEquals("save", hit.text.substring(hit.match.first, hit.match.last + 1))
    val second = pluginHit("/p/api", "src/A.java", text, text.indexOf("save", first + 1), 4)
    val other = pluginHit("/p/web", "B.java", "save();\n", 0, 4)
    val result = pluginUsages("save", "Store", listOf(other, second, hit), api, listOf(api, web))
    assertEquals(listOf("src/A.java", "B.java"), result.groups.map { it.relative })
    assertEquals(listOf(hit, second), result.groups.first().hits)
    assertEquals(listOf(3, 0, 2, false), listOf(result.certain, result.byName, result.files, result.cut))
  }

  @Test
  fun `Codex on 4085aa85d6 - usages from a worktree leave out its main checkout`() {
    val inMain = pluginHit("/p/api", "src/A.java", "save();\n", 0, 4)
    val inWorktree = pluginHit("/w/t1", "src/A.java", "save();\n", 0, 4)
    val inSibling = pluginHit("/p/web", "B.java", "save();\n", 0, 4)
    val result = pluginUsages("save", null, listOf(inMain, inWorktree, inSibling), t1, roots)
    assertEquals(listOf("/w/t1", "/p/web"), result.groups.map { it.root })
    assertEquals(2, result.certain)
  }
}
