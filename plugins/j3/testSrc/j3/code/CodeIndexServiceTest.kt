package j3.code

import j3.code.go.GoParser
import j3.code.go.GoRules
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class CodeIndexServiceTest {
  /** Runs what it is given only when told to: a build is seen before, during and after. */
  private class Manual : Executor {
    val queue = ArrayDeque<Runnable>()
    override fun execute(command: Runnable) {
      synchronized(queue) { queue += command }
    }

    fun run(): Int {
      var ran = 0
      while (true) {
        val next = synchronized(queue) { queue.removeFirstOrNull() } ?: return ran
        next.run()
        ran++
      }
    }

    fun waiting(): Int = synchronized(queue) { queue.size }

    fun runOne() {
      synchronized(queue) { queue.removeFirst() }.run()
    }
  }

  /** The disk as a git listing would give it: every file with the id of its content, and nothing dirty. Remembers which roots were listed. */
  private class Tracked(val dirty: (String) -> Set<String> = { emptySet() }) : RootFiles {
    val listed: MutableList<String> = Collections.synchronizedList(ArrayList())

    /** Git's id of a file where it is not that of what the file holds now (a dirty file keeps the id of what was committed). */
    val committed = HashMap<String, String>()

    /** Files (by their whole paths) that cannot be read just now. */
    val unreadable = HashSet<String>()

    /** What listing a root throws, once. */
    var failing: RuntimeException? = null

    override fun list(root: String): RootListing {
      listed += root
      failing?.let {
        failing = null
        throw it
      }
      val walked = listDisk(Path.of(root))
      val files = walked.files.map { if (it.link) it else it.copy(blob = committed["$root/${it.relative}"] ?: Files.readString(Path.of(root, it.relative)).hashCode().toString()) }
      return RootListing(files, walked.complete, dirty(root))
    }

    override fun reader(root: String, listed: List<String>, limits: IndexLimits): RootReader {
      val real = DiskFiles.reader(root, listed, limits)
      return object : RootReader by real {
        override fun read(relative: String): String? = if ("$root/$relative" in unreadable) null else real.read(relative)
      }
    }
  }

  private val now = AtomicLong(1_000_000)
  private val parsed: MutableList<String> = Collections.synchronizedList(ArrayList())
  private val counting: (String) -> LanguageParser? = { name ->
    parserFor(name)?.let { real -> LanguageParser { text, file -> parsed += file; real.parse(text, file) } }
  }

  private var stamp = 5_000L

  private fun write(root: Path, relative: String, text: String) {
    val file = root.resolve(relative)
    Files.createDirectories(file.parent)
    // Each version whole at once, by a move from beside the root: a reader never sees a file cut off midway, which
    // would be a version of its own (a truncated `main.go` has no call of `helper` to click).
    val next = root.resolveSibling(".writing-" + root.fileName)
    Files.writeString(next, text)
    Files.move(next, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    // Each writing a later time, so a change is seen whatever the clock of the disk.
    stamp += 2_000
    Files.setLastModifiedTime(file, FileTime.fromMillis(stamp))
  }

  private fun root(dir: Path, name: String): Path = Files.createDirectories(dir.resolve(name))

  private fun plain(vararg roots: Path): () -> List<CodeRoot> = { roots.map { CodeRoot(it.toString(), "/project", null, null) } }

  @Test
  fun `a root is read off the calling thread with its progress said, and answers when it is done`(@TempDir dir: Path) {
    val repo = root(dir, "repo")
    write(repo, "a.go", "package a\n\nfunc A() {}\n")
    write(repo, "b/b.go", "package b\n\nfunc B() {}\n")
    write(repo, "web/app.ts", "export function app() {}\n")
    write(repo, "notes.md", "func Notes() {}\n")
    val manual = Manual()
    val seen = ArrayList<String?>()
    lateinit var service: CodeIndexService
    val watching: (String) -> LanguageParser? = { name -> parserFor(name)?.let { real -> LanguageParser { text, file -> seen += indexingLine(service.status(repo.toString())); real.parse(text, file) } } }
    service = CodeIndexService(plain(repo), now::get, manual, parserOf = watching)
    val changes = AtomicInteger()
    service.onChange { changes.incrementAndGet() }

    assertEquals(IndexPhase.NONE, service.status(repo.toString()).phase)
    val ready = service.ready(repo.toString())
    assertFalse(ready.isDone, "nothing is read on the calling thread")
    assertNull(service.view(repo.toString()))
    assertEquals(IndexPhase.INDEXING, service.status(repo.toString()).phase)
    assertTrue(service.status(repo.toString()).first)
    assertEquals("Indexing code · 0 of 0 files", indexingLine(service.status(repo.toString())))
    assertTrue(service.busy())
    assertEquals(1, manual.run())

    assertEquals(listOf<String?>("Indexing code · 1 of 3 files", "Indexing code · 2 of 3 files", "Indexing code · 3 of 3 files"), seen)
    val view = ready.get(1, TimeUnit.SECONDS)
    assertEquals(repo.toString(), view.root)
    assertEquals(setOf("a.go", "b/b.go", "web/app.ts"), view.paths().toSet())
    assertEquals(1, view.named("A").size)
    assertTrue(view.named("Notes").isEmpty())
    val status = service.status(repo.toString())
    assertEquals(IndexPhase.READY, status.phase)
    assertEquals(mapOf(Lang.GO to 2, Lang.TS to 1), status.counts, "only the languages the root has files of")
    assertEquals("Go 2 · TypeScript 1", indexCounts(status))
    assertEquals("Code index · repo", indexTitle(status))
    assertEquals("kept in memory, rebuilt after a restart", indexFooter(status))
    assertNull(indexingLine(status), "once done nothing is shown")
    assertFalse(service.busy())
    assertTrue(changes.get() >= 2)
    assertTrue(service.ready(repo.toString()).isDone, "an index that is there answers at once")
    assertSame(view, service.view(repo.toString()))
  }

  private fun assertSame(a: Any?, b: Any?) = assertTrue(a === b)

  @Test
  fun `a changed file is read again at the next refresh, which comes no sooner than ten seconds unless it is forced`(@TempDir dir: Path) {
    val repo = root(dir, "repo")
    write(repo, "a.go", "package a\n\nfunc A() {}\n")
    write(repo, "b.go", "package a\n\nfunc B() {}\n")
    val manual = Manual()
    val service = CodeIndexService(plain(repo), now::get, manual, parserOf = counting)
    service.refresh(repo.toString())
    manual.run()
    assertEquals(listOf("a.go", "b.go"), parsed.sorted())
    parsed.clear()

    write(repo, "b.go", "package a\n\nfunc B2() {}\n")
    now.addAndGet(9_999)
    assertTrue(service.refresh(repo.toString()))
    assertEquals(0, manual.waiting(), "too soon: nothing is read")
    assertNotNull(service.ready(repo.toString()).getNow(null))
    assertEquals(0, manual.waiting())
    assertEquals(1, service.view(repo.toString())!!.named("B").size, "the index is as old as its last reading")

    now.addAndGet(1)
    service.refresh(repo.toString())
    assertEquals(1, manual.waiting())
    val before = service.view(repo.toString())!!
    assertEquals(IndexPhase.INDEXING, service.status(repo.toString()).phase)
    assertFalse(service.status(repo.toString()).first)
    assertNull(indexingLine(service.status(repo.toString())), "a later reading is not shown")
    manual.run()
    assertEquals(listOf("b.go"), parsed, "only what changed is parsed")
    assertEquals(1, service.view(repo.toString())!!.named("B2").size)
    assertTrue(service.view(repo.toString())!!.named("B").isEmpty())
    assertEquals(1, before.named("B").size, "an index a click already holds does not change under it")

    write(repo, "a.go", "package a\n\nfunc A2() {}\n")
    service.refresh(repo.toString(), force = true)
    assertEquals(1, manual.waiting(), "forced: at once, whatever the clock")
    service.refresh(repo.toString(), force = true)
    service.refresh(repo.toString())
    assertEquals(1, manual.waiting(), "one reading of a root at a time")
    assertEquals(1, manual.run() - 1, "what was forced while a reading waited runs once more after it, and only once")
    assertEquals(1, service.view(repo.toString())!!.named("A2").size)
  }

  @Test
  fun `a link out of the root is never read, a file too large is said in its own tab, the cap is said once`(@TempDir dir: Path) {
    val repo = root(dir, "repo")
    val outside = root(dir, "outside")
    write(outside, "secret.go", "package secret\n\nfunc OutsideMarker() {}\n")
    write(repo, "a.go", "package a\n\nfunc A() {}\n")
    write(repo, "big.go", "package a\n\n" + "// filler filler filler filler filler filler filler filler\n".repeat(40_000))
    write(repo, "gen.go", "// Code generated by a tool. DO NOT EDIT.\npackage a\n\nfunc Gen() {}\n")
    write(repo, "vendor/x/y.go", "package y\n\nfunc Vendored() {}\n")
    write(repo, "vendor/x/y.ts", "export function vendored() {}\n")
    write(repo, "big.php", "<?php\n" + "// filler filler filler filler filler filler filler filler\n".repeat(40_000))
    write(repo, "App.swift", "struct App {}\n")
    write(repo, "Main.kt", "fun main() {}\n")
    val linked = try {
      Files.createSymbolicLink(repo.resolve("link.go"), outside.resolve("secret.go"))
      Files.createSymbolicLink(repo.resolve("linked"), outside)
      true
    }
    catch (_: Exception) {
      false
    }
    assumeTrue(linked)
    val files = Tracked()
    val manual = Manual()
    val service = CodeIndexService(plain(repo), now::get, manual, files)
    service.refresh(repo.toString())
    manual.run()
    val view = service.view(repo.toString())!!
    assertEquals(setOf("a.go", "App.swift"), view.paths().toSet())
    assertEquals(mapOf(Lang.GO to 1, Lang.PHP to 0, Lang.SWIFT to 1), service.status(repo.toString()).counts, "a language whose every file was left out is there with none; a vendored folder's and one that is not indexed are not")
    assertEquals("Go 1 · PHP 0 · Swift 1", indexCounts(service.status(repo.toString())))
    assertTrue(view.named("OutsideMarker").isEmpty() && view.named("Gen").isEmpty() && view.named("Vendored").isEmpty())
    assertEquals(listOf(repo.toString()), files.listed, "only the root is listed")
    assertEquals(Skip.TOO_LARGE, service.skipOf(repo.toString(), "big.go"))
    assertEquals(Skip.LINK, service.skipOf(repo.toString(), "link.go"))
    assertEquals(Skip.GENERATED, service.skipOf(repo.toString(), "gen.go"))
    assertNull(service.skipOf(repo.toString(), "a.go"))
    assertEquals("This file is over 1 MB and is not indexed: names here are not followed.", fileNotIndexedLine(Skip.TOO_LARGE))
    val status = service.status(repo.toString())
    assertTrue(status.skipped >= 3)
    assertEquals("${status.skipped} files skipped · kept in memory, rebuilt after a restart", indexFooter(status))
    assertFalse(status.capped)
    assertNull(capMark(status))
    assertFalse(service.capNoticeDue(repo.toString()))

    val many = root(dir, "monorepo")
    for (i in 1..5) write(many, "f$i.go", "package m\n\nfunc F$i() {}\n")
    val small = CodeIndexService(plain(many), now::get, manual, limits = IndexLimits(maxFiles = 3))
    small.refresh(many.toString())
    manual.run()
    val capped = small.status(many.toString())
    assertTrue(capped.capped)
    assertEquals(3, small.view(many.toString())!!.paths().size)
    assertEquals("Code index: first 3 files", capMark(capped))
    assertEquals("Only the first 3 files of monorepo are indexed for navigation", capNoticeTitle(capped))
    assertEquals("Only the first 50,000 files of monorepo are indexed for navigation", capNoticeTitle(capped.copy(maxFiles = 50_000)))
    assertTrue(small.capNoticeDue(many.toString()))
    assertFalse(small.capNoticeDue(many.toString()), "once per root")
    small.refresh(many.toString(), force = true)
    manual.run()
    assertFalse(small.capNoticeDue(many.toString()))
  }

  @Test
  fun `a file that parses broken keeps its names for a minute`(@TempDir dir: Path) {
    val repo = root(dir, "repo")
    write(repo, "a.go", "package a\n\nfunc A() {}\n\nfunc B() {}\n")
    val manual = Manual()
    val service = CodeIndexService(plain(repo), now::get, manual)
    service.refresh(repo.toString())
    manual.run()
    write(repo, "a.go", "package a\n\nfunc A() {}\n\nfunc X() {\n")
    now.addAndGet(11_000)
    service.refresh(repo.toString())
    manual.run()
    val kept = service.view(repo.toString())!!
    assertEquals(1, kept.named("B").size, "half-written: the names of the last clean parse stay")
    assertEquals(1, kept.named("X").size)
    now.addAndGet(50_000)
    service.refresh(repo.toString())
    manual.run()
    assertTrue(service.view(repo.toString())!!.named("B").isEmpty(), "61 s after it was last clean they are gone")
    assertEquals(1, service.view(repo.toString())!!.named("A").size)
  }

  @Test
  fun `the least recently used root is dropped beyond the bound`(@TempDir dir: Path) {
    val roots = (1..4).map { root(dir, "r$it").also { folder -> write(folder, "a.go", "package a\n\nfunc F$it() {}\n") } }
    val manual = Manual()
    val service = CodeIndexService(plain(*roots.toTypedArray()), now::get, manual, maxRoots = 3)
    assertEquals(8, CodeIndexService.MAX_ROOTS)
    for (folder in roots.take(3)) service.refresh(folder.toString())
    manual.run()
    assertNotNull(service.view(roots[0].toString()))
    assertNotNull(service.view(roots[2].toString()))
    assertNotNull(service.view(roots[0].toString()))
    service.refresh(roots[3].toString())
    manual.run()
    assertNull(service.view(roots[1].toString()), "the one that was used longest ago")
    assertEquals(IndexPhase.NONE, service.status(roots[1].toString()).phase)
    assertNotNull(service.view(roots[0].toString()))
    assertNotNull(service.view(roots[2].toString()))
    assertNotNull(service.view(roots[3].toString()))
    val again = service.ready(roots[1].toString())
    manual.run()
    assertEquals(1, again.get(1, TimeUnit.SECONDS).named("F2").size, "asked for again it is read again")
  }

  @Test
  fun `a worktree takes what it shares from its main checkout and parses only its own files`(@TempDir dir: Path) {
    val main = root(dir, "api")
    val tree = root(dir, "worktrees/t1")
    for (i in 1..10) {
      write(main, "p/f$i.go", "package p\n\nfunc F$i() {}\n")
      write(tree, "p/f$i.go", if (i == 3) "package p\n\n// moved down\n\nfunc F3() {}\n" else "package p\n\nfunc F$i() {}\n")
    }
    write(main, "p/old.go", "package p\n\nfunc Old() {}\n")
    val all = { listOf(CodeRoot(main.toString(), "/project", null, null), CodeRoot(tree.toString(), "/project", "t1", main.toString())) }
    val manual = Manual()
    val files = Tracked()
    val service = CodeIndexService(all, now::get, manual, files, parserOf = counting)
    val ready = service.ready(tree.toString())
    manual.run()
    val view = ready.get(1, TimeUnit.SECONDS)
    assertEquals(12, parsed.size, "the main checkout's eleven files and the worktree's one")
    assertEquals(2, parsed.count { it == "p/f3.go" }, "the changed file is parsed for each of the two")
    assertEquals(tree.toString(), view.root)
    assertEquals(10, view.paths().size)
    assertTrue(view.named("F1").all { it.root == tree.toString() }, "what is shared is given in the worktree's own path")
    assertEquals(5, view.named("F3").single().decl.line, "the worktree's own text")
    assertEquals(3, service.view(main.toString())!!.named("F3").single().decl.line)
    assertTrue(view.named("Old").isEmpty(), "a file the worktree does not have is not found through the main checkout")
    assertEquals(mapOf(Lang.GO to 10), service.status(tree.toString()).counts)
    assertEquals(setOf(main.toString(), tree.toString()), files.listed.toSet())

    val views = service.readyViews(tree.toString()).get(1, TimeUnit.SECONDS)
    assertEquals(listOf(tree.toString()), views.map { it.root }, "a worktree never looks into its own main checkout")

    // A file dirty in the worktree is its own although git's id of it is the same.
    val dirty = CodeIndexService(all, now::get, manual, Tracked { root -> if (root == tree.toString()) setOf("p/f5.go") else emptySet() }, parserOf = counting)
    parsed.clear()
    dirty.ready(tree.toString())
    manual.run()
    assertEquals(13, parsed.size)
    // Without what git knows nothing is shared and the worktree is read whole.
    val walked = CodeIndexService(all, now::get, manual, DiskFiles, parserOf = counting)
    parsed.clear()
    walked.ready(tree.toString())
    manual.run()
    assertEquals(21, parsed.size)
  }

  @Test
  fun `a folder that is not among the roots is never listed or read`(@TempDir dir: Path) {
    val repo = root(dir, "repo")
    val other = root(dir, "elsewhere")
    write(repo, "a.go", "package a\n\nfunc A() {}\n")
    write(other, "x.go", "package x\n\nfunc X() {}\n")
    val manual = Manual()
    val files = Tracked()
    val service = CodeIndexService(plain(repo), now::get, manual, files)
    assertFalse(service.refresh(other.toString(), force = true))
    assertTrue(service.ready(other.toString()).isCompletedExceptionally)
    assertTrue(service.readyViews(other.toString()).isCompletedExceptionally)
    assertNull(service.view(other.toString()))
    assertEquals(0, manual.waiting())
    val views = service.readyViews(repo.toString())
    manual.run()
    assertEquals(listOf(repo.toString()), views.get(1, TimeUnit.SECONDS).map { it.root })
    assertEquals(listOf(repo.toString()), files.listed)
  }

  @Test
  fun `forgetting a root ends its reading and tells those who wait`(@TempDir dir: Path) {
    val repo = root(dir, "repo")
    write(repo, "a.go", "package a\n\nfunc A() {}\n")
    val manual = Manual()
    val gone = ArrayList<CodeRoot>()
    val current = ArrayList(plain(repo)())
    val service = CodeIndexService({ current.toList() }, now::get, manual, parserOf = counting)
    val waiting = service.ready(repo.toString())
    service.forget(repo.toString())
    assertTrue(waiting.isCompletedExceptionally)
    manual.run()
    assertNull(service.view(repo.toString()), "a reading that was no longer wanted leaves nothing")
    assertEquals(emptyList<String>(), parsed)
    assertFalse(service.busy())

    service.ready(repo.toString())
    manual.run()
    assertNotNull(service.view(repo.toString()))
    gone += current
    current.clear()
    service.prune()
    assertNull(service.view(repo.toString()), "a root that is no longer one is dropped")
  }

  @Test
  fun `clicks while refreshes run - one reading of a root at a time, every click on one whole state`(@TempDir dir: Path) {
    val repo = root(dir, "repo")
    val lib = root(dir, "lib")
    fun main(version: Int) = "package main\n\nfunc helper$version() int { return $version }\n\nfunc main() {\n\t_ = helper$version()\n}\n"
    write(repo, "cmd/main.go", main(0))
    for (i in 1..40) write(repo, "pkg$i/f.go", "package pkg$i\n\nfunc F$i() {}\n")
    write(lib, "x/x.go", "package x\n\nfunc Hello() {}\n")
    val pool = Executors.newFixedThreadPool(4)
    val callers = ConcurrentHashMap.newKeySet<Thread>()
    val running = ConcurrentHashMap<String, AtomicInteger>()
    val overlaps = AtomicInteger()
    val builds = AtomicInteger()
    val files = object : RootFiles {
      override fun list(root: String): RootListing {
        if (running.getOrPut(root) { AtomicInteger() }.incrementAndGet() > 1) overlaps.incrementAndGet()
        if (Thread.currentThread() in callers) overlaps.addAndGet(1_000)
        builds.incrementAndGet()
        try {
          Thread.sleep(1)
          return DiskFiles.list(root)
        }
        finally {
          running.getValue(root).decrementAndGet()
        }
      }

      override fun reader(root: String, listed: List<String>, limits: IndexLimits): RootReader = DiskFiles.reader(root, listed, limits)
    }
    // Within one reading files are parsed one after another: two parses of one root at a time are two readings of it.
    val parsing = ConcurrentHashMap<Boolean, AtomicInteger>()
    val watched: (String) -> LanguageParser? = { name ->
      parserFor(name)?.let { real ->
        LanguageParser { text, file ->
          val counter = parsing.getOrPut(file.startsWith("x/")) { AtomicInteger() }
          if (counter.incrementAndGet() > 1) overlaps.incrementAndGet()
          try {
            real.parse(text, file)
          }
          finally {
            counter.decrementAndGet()
          }
        }
      }
    }
    val service = CodeIndexService(plain(repo, lib), { System.currentTimeMillis() }, pool, files, parserOf = watched)
    val errors: MutableList<String> = Collections.synchronizedList(ArrayList())
    val clicks = AtomicInteger()
    try {
      val clickers = (1..8).map { worker ->
        Thread {
          try {
            callers += Thread.currentThread()
            repeat(150) {
              val views = service.readyViews(repo.toString()).get(20, TimeUnit.SECONDS)
              if (views.map { it.root } != listOf(repo.toString(), lib.toString())) errors += "views ${views.map { it.root }}"
              val view = views[0]
              // The state a click holds is one whole: the use and its declaration are of the same version of the file.
              val symbols = view.file("cmd/main.go") ?: error("no main.go")
              val use = symbols.uses.first { it.name.startsWith("helper") }
              val found = resolve(views, "cmd/main.go", symbols, use.start, GoRules, IndexLimits())
              if (found !is Resolution.Exact || found.target.decl.name != use.name) errors += "click $worker: $found"
              if (view.named("F7").size != 1) errors += "F7 ${view.named("F7").size}"
              service.status(repo.toString())
              if (it % 10 == worker % 10) service.refresh(repo.toString(), force = true)
              clicks.incrementAndGet()
            }
          }
          catch (e: Throwable) {
            errors += "clicker $worker: $e"
          }
        }
      }
      val writer = Thread {
        try {
          for (version in 1..60) {
            write(repo, "cmd/main.go", main(version))
            service.refresh(repo.toString(), force = true)
            service.refresh(lib.toString(), force = version % 7 == 0)
            Thread.sleep(2)
          }
        }
        catch (e: Throwable) {
          errors += "writer: $e"
        }
      }
      clickers.forEach { it.start() }
      writer.start()
      writer.join(60_000)
      clickers.forEach { it.join(60_000) }
      service.refresh(repo.toString(), force = true)
      val until = System.currentTimeMillis() + 20_000
      while (service.busy() && System.currentTimeMillis() < until) Thread.sleep(5)
      assertFalse(service.busy())
      assertEquals(emptyList<String>(), errors.take(5))
      assertEquals(0, overlaps.get(), "two readings of one root never run at the same time, and none on a thread that clicks")
      assertEquals(1_200, clicks.get())
      assertEquals(1, service.view(repo.toString())!!.named("helper60").size, "the last text written is the one indexed in the end")
      assertTrue(service.view(repo.toString())!!.named("helper59").isEmpty())
      println("j3 nav service: ${clicks.get()} clicks beside ${builds.get()} readings of 2 roots on 4 threads, ${overlaps.get()} overlapping, ${errors.size} errors")
    }
    finally {
      pool.shutdownNow()
    }
  }

  private fun tree(main: Path, tree: Path): () -> List<CodeRoot> =
    { listOf(CodeRoot(main.toString(), "/project", null, null), CodeRoot(tree.toString(), "/project", "t1", main.toString())) }

  @Test
  fun `a worktree asked for while its main checkout is being read is read after it, and not at all once it is forgotten`(@TempDir dir: Path) {
    val main = root(dir, "api")
    val worktree = root(dir, "worktrees/t1")
    write(main, "a.go", "package a\n\nfunc A() {}\n")
    write(worktree, "a.go", "package a\n\nfunc A() {}\n")
    val manual = Manual()
    val files = Tracked()
    val service = CodeIndexService(tree(main, worktree), now::get, manual, files, parserOf = counting)
    val waiting = service.ready(worktree.toString())
    service.refresh(main.toString())
    manual.run()
    assertEquals(worktree.toString(), waiting.get(1, TimeUnit.SECONDS).root)
    assertEquals(listOf("a.go"), parsed, "read once, by the main checkout; the worktree shares it")
    assertEquals(listOf(main.toString(), worktree.toString()), files.listed)

    val again = Tracked()
    val second = CodeIndexService(tree(main, worktree), now::get, manual, again)
    val lost = second.ready(worktree.toString())
    second.refresh(main.toString())
    second.forget(worktree.toString())
    assertTrue(lost.isCompletedExceptionally)
    manual.run()
    assertNull(second.view(worktree.toString()), "what was forgotten is not started again by the root it waited for")
    assertEquals(listOf(main.toString()), again.listed)
    assertNotNull(second.view(main.toString()))
  }

  @Test
  fun `a root that cannot be listed still answers, and a root taken away before its reading began is not read`(@TempDir dir: Path) {
    val repo = root(dir, "repo")
    write(repo, "a.go", "package a\n\nfunc A() {}\n")
    val manual = Manual()
    for (thrown in listOf(java.util.concurrent.CancellationException("stopped"), IllegalStateException("no disk"))) {
      val files = Tracked()
      files.failing = thrown
      val service = CodeIndexService(plain(repo), now::get, manual, files)
      val waiting = service.ready(repo.toString())
      manual.run()
      assertTrue(waiting.isDone && !waiting.isCompletedExceptionally, "those who wait are answered, with nothing: $thrown")
      assertTrue(waiting.get().paths().isEmpty())
      assertTrue(service.status(repo.toString()).failed)
      service.refresh(repo.toString(), force = true)
      manual.run()
      assertEquals(1, service.view(repo.toString())!!.named("A").size, "the next reading is a whole one")
      assertFalse(service.status(repo.toString()).failed)
    }

    val current = ArrayList(plain(repo)())
    val files = Tracked()
    val service = CodeIndexService({ current.toList() }, now::get, manual, files)
    val waiting = service.ready(repo.toString())
    current.clear()
    manual.run()
    assertEquals(emptyList<String>(), files.listed, "no longer a root when its turn came: not listed")
    assertTrue(waiting.isCompletedExceptionally)
    assertNull(service.view(repo.toString()))
  }

  @Test
  fun `ten seconds count from when a reading began, not from when it was asked for`(@TempDir dir: Path) {
    val repo = root(dir, "repo")
    write(repo, "a.go", "package a\n\nfunc A() {}\n")
    val manual = Manual()
    val service = CodeIndexService(plain(repo), now::get, manual)
    service.refresh(repo.toString())
    now.addAndGet(20_000)
    manual.run()
    now.addAndGet(1_000)
    service.refresh(repo.toString())
    assertEquals(0, manual.waiting(), "one second after a reading that began late")
    now.addAndGet(9_000)
    service.refresh(repo.toString())
    assertEquals(1, manual.waiting())
  }

  @Test
  fun `a file a worktree shared and then half wrote keeps its names, and a parse that is not of the committed text is not shared`(@TempDir dir: Path) {
    val main = root(dir, "api")
    val worktree = root(dir, "worktrees/t1")
    val clean = "package a\n\nfunc A() {}\n\nfunc B() {}\n"
    write(main, "a.go", clean)
    write(worktree, "a.go", clean)
    val manual = Manual()
    val dirty = HashSet<String>()
    val files = Tracked { root -> if (root == worktree.toString()) dirty.toSet() else emptySet() }
    val service = CodeIndexService(tree(main, worktree), now::get, manual, files, parserOf = counting)
    service.ready(worktree.toString())
    manual.run()
    assertEquals(1, parsed.size)
    write(worktree, "a.go", "package a\n\nfunc A() {}\n\nfunc X() {\n")
    dirty += "a.go"
    files.committed["$worktree/a.go"] = clean.hashCode().toString()
    now.addAndGet(11_000)
    service.refresh(worktree.toString())
    manual.run()
    val view = service.view(worktree.toString())!!
    assertEquals(1, view.named("X").size)
    assertEquals(1, view.named("B").size, "the names of the clean text it shared a moment ago stay for a minute")
    assertEquals(worktree.toString(), view.named("B").single().root)
    now.addAndGet(61_000)
    service.refresh(worktree.toString())
    manual.run()
    assertTrue(service.view(worktree.toString())!!.named("B").isEmpty())

    // The main checkout's file was parsed while it was changed, then put back, and could not be read again: its parse is not the committed text's.
    val base = root(dir, "base")
    val other = root(dir, "worktrees/t2")
    write(base, "a.go", "package a\n\nfunc Changed() {}\n")
    write(other, "a.go", clean)
    val baseDirty = HashSet<String>(listOf("a.go"))
    val tracked = Tracked { root -> if (root == base.toString()) baseDirty.toSet() else emptySet() }
    tracked.committed["$base/a.go"] = clean.hashCode().toString()
    val second = CodeIndexService(tree(base, other), now::get, manual, tracked)
    second.refresh(base.toString())
    manual.run()
    assertEquals(1, second.view(base.toString())!!.named("Changed").size)
    write(base, "a.go", clean)
    baseDirty.clear()
    tracked.unreadable += "$base/a.go"
    second.refresh(base.toString(), force = true)
    manual.run()
    assertEquals(1, second.view(base.toString())!!.named("Changed").size, "what could not be read stays as it was known")
    second.ready(other.toString())
    manual.run()
    val shared = second.view(other.toString())!!
    assertTrue(shared.named("Changed").isEmpty(), "the worktree's own text is read instead")
    assertEquals(1, shared.named("B").size)
  }

  @Test
  fun `names a main checkout keeps from before its file broke are not shared with a worktree`(@TempDir dir: Path) {
    val main = root(dir, "api")
    val worktree = root(dir, "worktrees/t1")
    val broken = "package a\n\nfunc B() {\n"
    write(main, "a.go", "package a\n\nfunc A() {}\n")
    write(worktree, "a.go", broken)
    val manual = Manual()
    val service = CodeIndexService(tree(main, worktree), now::get, manual, Tracked())
    service.refresh(main.toString())
    manual.run()
    write(main, "a.go", broken)
    now.addAndGet(5_000)
    service.refresh(main.toString(), force = true)
    manual.run()
    assertEquals(1, service.view(main.toString())!!.named("A").size, "the main checkout keeps the name for a while")
    service.ready(worktree.toString())
    manual.run()
    val view = service.view(worktree.toString())!!
    assertTrue(view.named("A").isEmpty(), "the worktree's file never held it")
    assertEquals(1, view.named("B").size)
  }

  @Test
  fun `a root forgotten while it is being asked for is not started again`(@TempDir dir: Path) {
    val repo = root(dir, "repo")
    write(repo, "a.go", "package a\n\nfunc A() {}\n")
    val manual = Manual()
    var asked = 0
    lateinit var service: CodeIndexService
    service = CodeIndexService({
      // The second asking is that of the start, after the waiter was put down: there the root is forgotten by another.
      if (++asked == 2) service.forget(repo.toString())
      listOf(CodeRoot(repo.toString(), "/project", null, null))
    }, now::get, manual)
    val waiting = service.ready(repo.toString())
    assertTrue(waiting.isCompletedExceptionally, "the one who asked is told")
    assertEquals(0, manual.waiting(), "and nothing is read for it")
    assertFalse(service.busy())
    assertNull(service.view(repo.toString()))
    // Asked for again, it is read as any root.
    val again = service.ready(repo.toString())
    manual.run()
    assertEquals(1, again.get(1, TimeUnit.SECONDS).named("A").size)
  }

  @Test
  fun `a worktree that waits for its main checkout is told when both are taken away, and a changed main checkout gives it no names it never had`(@TempDir dir: Path) {
    val main = root(dir, "api")
    val worktree = root(dir, "worktrees/t1")
    write(main, "a.go", "package a\n\nfunc A() {}\n")
    write(worktree, "a.go", "package a\n\nfunc A() {}\n")
    val manual = Manual()
    val current = ArrayList(tree(main, worktree)())
    val service = CodeIndexService({ current.toList() }, now::get, manual, Tracked())
    val waiting = service.ready(worktree.toString())
    service.refresh(main.toString())
    manual.runOne()
    assertFalse(waiting.isDone, "it stepped back for its main checkout")
    current.clear()
    manual.run()
    assertTrue(waiting.isCompletedExceptionally, "nobody is left waiting for what will never be read")
    assertFalse(service.busy())

    val dirty = HashSet<String>()
    val files = Tracked { root -> if (root == worktree.toString()) dirty.toSet() else emptySet() }
    val second = CodeIndexService(tree(main, worktree), now::get, manual, files)
    second.ready(worktree.toString())
    manual.run()
    assertEquals(1, second.view(worktree.toString())!!.named("A").size)
    write(main, "a.go", "package a\n\nfunc B() {}\n")
    second.refresh(main.toString(), force = true)
    manual.run()
    assertEquals(1, second.view(main.toString())!!.named("B").size)
    dirty += "a.go"
    files.unreadable += "$worktree/a.go"
    second.refresh(worktree.toString(), force = true)
    manual.run()
    val view = second.view(worktree.toString())!!
    assertTrue(view.named("B").isEmpty(), "what the main checkout has since become is not the worktree's")
    assertEquals(1, view.named("A").size, "what it shared a moment ago stays while its own file cannot be read")
  }
}
