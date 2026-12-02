package j3.nav

import j3.code.CodeIndexService
import j3.code.CodeRoot
import j3.code.DiskFiles
import j3.code.IndexPhase
import j3.code.Resolution
import j3.code.ui.Part
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

class NavEngineTest {
  /** Runs what it is given only when told to: a reading is seen before and after. */
  private class Manual : Executor {
    val queue = ArrayDeque<Runnable>()
    override fun execute(command: Runnable) { synchronized(queue) { queue += command } }
    fun run() { while (true) (synchronized(queue) { queue.removeFirstOrNull() } ?: return).run() }
  }

  private val store = "package store\n\ntype Store struct{}\n\nfunc (s *Store) Save(id string) error { return nil }\n\nfunc New() *Store { return &Store{} }\n"
  private val cache = "package store\n\ntype Cache struct{}\n\nfunc (c *Cache) Save(id string) error { return nil }\n"
  private val main = "package main\n\nimport (\n\t\"fmt\"\n\t\"example.com/shop/store\"\n)\n\nfunc pick() interface{ Save(string) error } { return nil }\n\nfunc main() {\n\ts := store.New()\n\tvar t store.Store\n\tt.Save(\"a\")\n\tp := pick()\n\tp.Save(\"b\")\n\tfmt.Println(s)\n}\n"

  private fun write(root: Path, files: Map<String, String>) {
    for ((path, text) in files) {
      Files.createDirectories(root.resolve(path).parent)
      Files.writeString(root.resolve(path), text)
    }
  }

  private fun fixture(root: Path) = write(root, mapOf("go.mod" to "module example.com/shop\n\ngo 1.23\n", "store/store.go" to store, "store/cache.go" to cache, "cmd/main.go" to main))

  private fun said(answer: Any?): String = when (answer) {
    is NavAnswer.Say -> answer.parts.joinToString("") { it.text }
    is UsagesAnswer.Say -> answer.parts.joinToString("") { it.text }
    else -> answer.toString()
  }

  private class Made(val engine: NavEngine, val index: CodeIndexService, val run: Manual)

  private fun made(roots: () -> List<CodeRoot>): Made {
    val run = Manual()
    val index = CodeIndexService(roots, System::currentTimeMillis, run, DiskFiles)
    return Made(NavEngine(index, roots), index, run)
  }

  @Test
  fun `a click never waits for a reading - it says the index is being read, and answers once it is there`(@TempDir tmp: Path) {
    val root = tmp.toRealPath().resolve("p").also(::fixture)
    val roots = listOf(CodeRoot(root.toString(), root.toString(), null, null))
    val m = made { roots }
    val file = root.resolve("cmd/main.go").toString()
    val at = main.indexOf("New()")
    // No index yet: the answer is at once, and a reading was asked for beside it.
    assertEquals("Still indexing · 0%", said(m.engine.definition(file, main, at)))
    assertEquals(IndexPhase.INDEXING, m.index.status(root.toString()).phase)
    m.run.run()
    // Read: the certain target opens at its line.
    val open = m.engine.definition(file, main, at) as NavAnswer.Open
    assertEquals(Triple(root.toString(), "store/store.go", 7), Triple(open.target.root, open.target.relative, open.target.decl.line))
    // A method on a value whose type the file says: exact. On a value of a type it does not say: a list, never a guess.
    val exact = m.engine.definition(file, main, main.indexOf("Save(\"a\")")) as NavAnswer.Open
    assertEquals("store/store.go" to 5, exact.target.relative to exact.target.decl.line)
    val list = m.engine.definition(file, main, main.indexOf("Save(\"b\")")) as NavAnswer.Choose
    assertEquals(setOf("store/store.go", "store/cache.go") to root.toString(), list.found.targets.map { it.relative }.toSet() to list.ownRoot)
    // A name of the standard library is outside the project, and a place with no name is nothing to follow.
    assertEquals("fmt is defined outside the project", said(m.engine.definition(file, main, main.indexOf("Println"))))
    assertNull(m.engine.definition(file, main, main.indexOf("\n\nfunc main")))
    // The name under the pointer, for the underline; and the hover line of a certain target only.
    assertEquals(at until at + 3, m.engine.nameAt(file, main, at + 1))
    assertNull(m.engine.nameAt(file, main, main.indexOf("\n\nfunc main")))
    assertEquals("func New() *Store · store/store.go:7", m.engine.hover(file, main, at)!!.joinToString("") { it.text })
    assertNull(m.engine.hover(file, main, main.indexOf("Save(\"b\")")))
  }

  @Test
  fun `a target is found again right before it opens - where it stands now, or said to be gone`(@TempDir tmp: Path) {
    val root = tmp.toRealPath().resolve("p").also(::fixture)
    val roots = listOf(CodeRoot(root.toString(), root.toString(), null, null))
    val m = made { roots }
    val file = root.resolve("cmd/main.go").toString()
    m.index.refresh(root.toString())
    m.run.run()
    val target = (m.engine.definition(file, main, main.indexOf("New()")) as NavAnswer.Open).target
    // In the text its tab holds, which may be newer than the disk: where it is declared there, or nowhere.
    assertEquals(7, m.engine.declLine(target, store))
    assertEquals(9, m.engine.declLine(target, store.replace("func New()", "// typed\n// in the tab\nfunc New()")))
    assertNull(m.engine.declLine(target, store.replace("func New()", "func Old()")))
    assertNull(m.engine.declLine(target, ""))
    // The file was changed since it was read: the declaration moved down by three lines.
    Files.writeString(root.resolve("store/store.go"), store.replace("func New()", "// one\n// two\n// three\nfunc New()"))
    assertEquals(10, (m.engine.reopen(target) as NavAnswer.Open).target.decl.line)
    // The declaration is gone, and then the file.
    Files.writeString(root.resolve("store/store.go"), store.replace("func New() *Store { return &Store{} }\n", ""))
    assertEquals("New is no longer in store.go", said(m.engine.reopen(target)))
    Files.delete(root.resolve("store/store.go"))
    assertEquals("New is no longer in store.go", said(m.engine.reopen(target)))
    // A target of a folder that is no root any more is not read at all.
    val gone = made { emptyList() }
    assertEquals("New is no longer in store.go", said(gone.engine.reopen(target)))
  }

  @Test
  fun `a thread in a worktree resolves inside its worktree, and a file of no root gets no answer`(@TempDir tmp: Path) {
    val base = tmp.toRealPath()
    val project = base.resolve("p").also(::fixture)
    val worktree = base.resolve("w/t1").also(::fixture)
    val outside = base.resolve("elsewhere").also(::fixture)
    // In the worktree the declaration stands two lines lower than in the main checkout.
    Files.writeString(worktree.resolve("store/store.go"), store.replace("func New()", "// moved\n// here\nfunc New()"))
    val roots = listOf(CodeRoot(project.toString(), project.toString(), null, null), CodeRoot(worktree.toString(), project.toString(), "t1", project.toString()))
    val m = made { roots }
    for (root in roots) m.index.refresh(root.root)
    m.run.run()
    val at = main.indexOf("New()")
    val inWorktree = (m.engine.definition(worktree.resolve("cmd/main.go").toString(), main, at) as NavAnswer.Open).target
    assertEquals(Triple(worktree.toString(), "store/store.go", 9), Triple(inWorktree.root, inWorktree.relative, inWorktree.decl.line))
    val inProject = (m.engine.definition(project.resolve("cmd/main.go").toString(), main, at) as NavAnswer.Open).target
    assertEquals(Triple(project.toString(), "store/store.go", 7), Triple(inProject.root, inProject.relative, inProject.decl.line))
    assertEquals(worktree.toString() to "cmd/main.go", m.engine.place(worktree.resolve("cmd/main.go").toString())!!.let { it.first.root to it.second })
    // A file outside every root: no answer, no status, and nothing of its folder is read.
    val stray = outside.resolve("cmd/main.go").toString()
    assertNull(m.engine.definition(stray, main, at))
    assertNull(m.engine.nameAt(stray, main, at))
    assertNull(m.engine.status(stray))
    assertNull(m.engine.place(stray))
    assertEquals(IndexPhase.NONE, m.index.status(outside.toString()).phase)
    // Codex: a text with a line no parser is given (a minified or generated file) is not parsed for a click, a name or its structure.
    val minified = "package main\n\nfunc a() { " + "x();".repeat(2_000) + " }\n"
    assertNull(m.engine.definition(project.resolve("cmd/min.go").toString(), minified, minified.indexOf("x()")))
    assertNull(m.engine.nameAt(project.resolve("cmd/min.go").toString(), minified, minified.indexOf("x()")))
    assertNull(m.engine.structure(project.resolve("cmd/min.go").toString(), minified))
    // A language with no parser is not followed, and has no structure.
    assertNull(m.engine.definition(project.resolve("notes.txt").toString(), "New()", 1))
    assertNull(m.engine.structure(project.resolve("notes.txt").toString(), "New()"))
  }

  @Test
  fun `usages of the name at the caret, the structure of a file, and what the tab of a file that is not indexed says`(@TempDir tmp: Path) {
    val root = tmp.toRealPath().resolve("p").also(::fixture)
    Files.writeString(root.resolve("store/big.go"), "package store\n\n// " + "x".repeat(1_100_000) + "\n")
    val roots = listOf(CodeRoot(root.toString(), root.toString(), null, null))
    val m = made { roots }
    val file = root.resolve("cmd/main.go").toString()
    // A tab that comes in front has its root read.
    m.engine.tabShown(file)
    assertEquals(IndexPhase.INDEXING, m.engine.status(file)!!.phase)
    assertEquals("Still indexing · 0%", said(m.engine.usagesAt(file, main, main.indexOf("New()"))))
    m.run.run()
    assertEquals(IndexPhase.READY, m.engine.status(file)!!.phase)
    // From a use, and from the declaration itself.
    val fromUse = m.engine.usagesAt(file, main, main.indexOf("New()")) as UsagesAnswer.Found
    assertEquals(Triple("New", 1, root.toString()), Triple(fromUse.result.name, fromUse.result.total, fromUse.ownRoot))
    val fromDecl = m.engine.usagesAt(root.resolve("store/store.go").toString(), store, store.indexOf("Save(id")) as UsagesAnswer.Found
    assertEquals("Save" to "Store", fromDecl.result.name to fromDecl.result.owner)
    assertTrue(fromDecl.result.certain >= 1)
    // Codex: a row is found again before it opens: where its line stands now, or nowhere.
    val hit = fromUse.result.groups.single().hits.single()
    assertEquals(hit.line, m.engine.hitLine(hit))
    Files.writeString(root.resolve("cmd/main.go"), "// a line more\n" + main)
    assertEquals(hit.line + 1, m.engine.hitLine(hit))
    Files.writeString(root.resolve("cmd/main.go"), main.replace("s := store.New()", "s := store.Other()"))
    assertNull(m.engine.hitLine(hit))
    Files.writeString(root.resolve("cmd/main.go"), main)
    // A row of a long line shows a piece of the line, and is found by that piece.
    val long = "\ts := store.New() // " + "y".repeat(300)
    Files.writeString(root.resolve("cmd/main.go"), main.replace("\ts := store.New()", long))
    assertEquals(hit.line, m.engine.hitLine(hit.copy(text = long.trim().take(200))))
    Files.writeString(root.resolve("cmd/main.go"), main)
    // Several declarations: chosen first.
    assertTrue(m.engine.usagesAt(file, main, main.indexOf("Save(\"b\")")) is UsagesAnswer.Choose)
    assertEquals("fmt is defined outside the project", said(m.engine.usagesAt(file, main, main.indexOf("Println"))))
    assertNull(m.engine.usagesAt(file, main, main.indexOf("\n\nfunc main")))
    // The structure is of the text the tab holds.
    assertEquals(listOf("store" to 1, "Store" to 3, "Save" to 5, "New" to 7), m.engine.structure(root.resolve("store/store.go").toString(), store)!!.map { it.name to it.line })
    // A file over the cap says so in its own tab; a file that is indexed says nothing.
    assertEquals("This file is over 1 MB and is not indexed: names here are not followed.", m.engine.notIndexed(root.resolve("store/big.go").toString()))
    assertNull(m.engine.notIndexed(file))
  }

  @Test
  fun `a repository is read through git, with its sources in a folder below the top`(@TempDir tmp: Path) {
    val root = tmp.toRealPath().resolve("shop")
    write(root, mapOf("go/go.mod" to "module example.com/shop\n\ngo 1.23\n", "go/store/store.go" to store, "go/store/cache.go" to cache, "go/cmd/main.go" to main))
    fun git(vararg args: String) {
      val process = ProcessBuilder(listOf("git", "-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false") + args).directory(root.toFile()).redirectErrorStream(true).start()
      process.inputStream.readAllBytes()
      assertEquals(0, process.waitFor(), args.joinToString(" "))
    }
    git("init", "-q", "-b", "main"); git("add", "-A"); git("commit", "-q", "-m", "fixture")
    val roots = listOf(CodeRoot(root.toString(), root.toString(), null, null))
    val run = Manual()
    val index = CodeIndexService({ roots }, System::currentTimeMillis, run, j3.code.GitFiles())
    val engine = NavEngine(index, { roots })
    index.refresh(root.toString())
    run.run()
    assertEquals(mapOf(j3.code.Lang.GO to 3), index.status(root.toString()).counts.filterValues { it > 0 })
    val open = engine.definition(root.resolve("go/cmd/main.go").toString(), main, main.indexOf("New()")) as NavAnswer.Open
    assertEquals("go/store/store.go" to 7, open.target.relative to open.target.decl.line)
  }

  // --- Phase 9, A.7 ------------------------------------------------------------------------------------------------

  @Test
  fun `the symbols of a thread's folder are found once its index is there, and none for a folder that is no root`(@TempDir tmp: Path) {
    val root = tmp.toRealPath().resolve("p").also(::fixture)
    val roots = listOf(CodeRoot(root.toString(), root.toString(), null, null))
    val m = made { roots }
    // No index yet: nothing, at once, and a reading was asked for beside it.
    assertEquals(emptyList<j3.code.SymbolRow>(), m.engine.symbols(root.toString(), "sav", 5))
    assertEquals(IndexPhase.INDEXING, m.index.status(root.toString()).phase)
    m.run.run()
    val found = m.engine.symbols(root.toString() + "/", "sav", 5)
    assertEquals(setOf("Store.Save", "Cache.Save"), found.map { it.name }.toSet())
    assertEquals(listOf("func" to "p"), found.map { it.kind to it.repository }.distinct())
    assertTrue(found.any { it.place == "store/store.go:5" })
    assertEquals(1, m.engine.symbols(root.toString(), "sav", 1).size)
    assertEquals(emptyList<j3.code.SymbolRow>(), m.engine.symbols(root.toString(), "  ", 5))
    assertEquals(emptyList<j3.code.SymbolRow>(), m.engine.symbols(tmp.toString(), "sav", 5))
    assertEquals(emptyList<j3.code.SymbolRow>(), m.engine.symbols(root.resolve("store").toString(), "sav", 5))
  }
}
