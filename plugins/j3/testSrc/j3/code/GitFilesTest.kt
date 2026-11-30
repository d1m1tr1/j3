package j3.code

import j3.worktrees.git
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** A root's files through git: every repository here is made by the test in its own temporary folder. */
class GitFilesTest {
  private val a = "a".repeat(40)
  private val b = "b".repeat(40)

  private fun write(root: Path, relative: String, text: String) {
    val file = root.resolve(relative)
    Files.createDirectories(file.parent)
    Files.writeString(file, text)
  }

  /** A repository on `main` with what [files] holds committed. */
  private fun repo(dir: Path, files: Map<String, String>): Path {
    Files.createDirectories(dir)
    git(dir, "init", "-q", "-b", "main")
    for ((path, text) in files) write(dir, path, text)
    git(dir, "add", "-A")
    git(dir, "commit", "-q", "-m", "first")
    return dir.toRealPath()
  }

  private fun worktree(main: Path, name: String): Path {
    val at = main.resolveSibling(name)
    git(main, "worktree", "add", "-q", "-b", name, at.toString())
    return at.toRealPath()
  }

  private fun paths(listing: RootListing): List<String> = listing.files.map { it.relative }

  /** What git is asked, in order, beside its answers. */
  private class Asked(val inner: GitRead = J3Git) : GitRead {
    val commands: MutableList<String> = Collections.synchronizedList(ArrayList())

    override fun fields(dir: String, limit: Int, args: List<String>): List<String>? {
      commands += args.joinToString(" ")
      return inner.fields(dir, limit, args)
    }

    override fun answer(dir: String, args: List<String>): String? {
      commands += args.joinToString(" ")
      return inner.answer(dir, args)
    }
  }

  private object NoGit : GitRead {
    override fun fields(dir: String, limit: Int, args: List<String>): List<String>? = null
    override fun answer(dir: String, args: List<String>): String? = null
  }

  @Test
  fun `the index as git prints it`() {
    val entries = gitEntries(listOf(
      "H 100644 $a 0\tstore/store.go", "H 100755 $b 0\trun me.sh", "H 120000 $a 0\tlink.go", "H 160000 $b 0\tlibs/lib", "h 100644 $a 0\tassumed.go",
      "S 100644 $a 0\tsparse.go", "M 100644 $a 1\tboth.go", "M 100644 $b 2\tboth.go", "100644 $a 0\tno-tag.go", "garbage", "H 100644 short 0\tx.go", "H 100644 $a x\ty.go", "H 100644 $a 0\t",
    ))
    assertEquals(
      listOf(
        GitEntry("store/store.go", "100644", a, 0, 'H'), GitEntry("run me.sh", "100755", b, 0, 'H'), GitEntry("link.go", "120000", a, 0, 'H'), GitEntry("libs/lib", "160000", b, 0, 'H'),
        GitEntry("assumed.go", "100644", a, 0, 'h'), GitEntry("sparse.go", "100644", a, 0, 'S'), GitEntry("both.go", "100644", a, 1, 'M'), GitEntry("both.go", "100644", b, 2, 'M'),
        GitEntry("no-tag.go", "100644", a, 0, 'H'),
      ),
      entries,
    )
  }

  @Test
  fun `changed and untracked by their tags`() {
    val changes = gitChanges(listOf("C store/store.go", "? new.go", "? nested/", "R gone.go", "", "x", "?? odd"))
    assertEquals(setOf("store/store.go", "gone.go"), changes.changed)
    assertEquals(setOf("new.go", "nested/"), changes.untracked)
  }

  @Test
  fun `only a file that is as the index says carries its blob`() {
    val entries = gitEntries(listOf(
      "H 100644 $a 0\tclean.go", "H 100644 $a 0\tchanged.go", "H 100644 $a 0\tgone.go", "H 120000 $a 0\tlink.go", "H 100644 $a 0\tnow-link.go", "H 160000 $b 0\tlibs/lib",
      "h 100644 $a 0\tassumed.go", "M 100644 $a 1\tboth.go", "M 100644 $b 2\tboth.go", "H 100644 $a 0\tnode_modules/x/i.js", "H 100644 $a 0\t../out.go", "H 100644 $a 0\t/etc/passwd", "H 100644 $a 0\tnew\nline.go", "H 100644 $a 0\ttab\u0007.go",
    ))
    val changes = GitChanges(setOf("changed.go", "gone.go"), setOf("new.go", "nested/", "nested/in.go", "vendor/v.go"))
    val asked = ArrayList<String>()
    val listing = gitListing(entries, changes, true) { path ->
      asked += path
      when (path) {
        "gone.go" -> null
        "link.go", "now-link.go" -> DiskStat(9, 5, true)
        else -> DiskStat(10, 7, false)
      }
    }
    assertEquals(
      listOf(
        Listed("assumed.go", 10, 7, false, null), Listed("both.go", 10, 7, false, null), Listed("changed.go", 10, 7, false, null), Listed("clean.go", 10, 7, false, a),
        Listed("link.go", 9, 5, true, null), Listed("nested/in.go", 10, 7, false, null), Listed("new.go", 10, 7, false, null), Listed("now-link.go", 9, 5, true, null),
      ),
      listing.files,
    )
    assertEquals(setOf("assumed.go", "both.go", "changed.go", "gone.go", "link.go", "nested/in.go", "new.go", "now-link.go"), listing.dirty)
    assertTrue(listing.complete)
    assertTrue(asked.none { it.startsWith("libs/") || it.startsWith("node_modules/") || it.startsWith("vendor/") || it.startsWith("..") || it.startsWith("/") || it.endsWith("/") || it.any { c -> c < ' ' } }, "never looked at: $asked")
    assertFalse(gitListing(entries, changes, false) { null }.complete)
  }

  @Test
  fun `a clean worktree shares everything with its main checkout, and a file changed in it is read again`(@TempDir dir: Path) {
    val main = repo(dir.resolve("api"), mapOf("store/store.go" to "package store\n\nfunc Save() {}\n", "cmd/main.go" to "package main\n\nfunc main() {}\n", "notes.md" to "notes\n"))
    val tree = worktree(main, "t1")
    val files = GitFiles()
    val ofMain = files.list(main.toString())
    val ofTree = files.list(tree.toString())
    assertEquals(listOf("cmd/main.go", "notes.md", "store/store.go"), paths(ofMain))
    assertEquals(paths(ofMain), paths(ofTree))
    assertEquals(ofMain.files.map { it.blob }, ofTree.files.map { it.blob }, "the same blobs in both")
    assertTrue(ofMain.files.all { it.blob?.length == 40 })
    assertEquals(emptySet<String>(), ofMain.dirty)
    assertEquals(emptySet<String>(), ofTree.dirty)
    assertTrue(ofMain.complete && ofTree.complete)

    val parsed: MutableList<String> = Collections.synchronizedList(ArrayList())
    val counting: (String) -> LanguageParser? = { name -> parserFor(name)?.let { real -> LanguageParser { text, file -> parsed += file; real.parse(text, file) } } }
    val roots = listOf(CodeRoot(main.toString(), "/project", null, null), CodeRoot(tree.toString(), "/project", "t1", main.toString()))
    val now = AtomicLong(1_000_000)
    val service = CodeIndexService({ roots }, now::get, Executor { it.run() }.let { direct -> Executor { command -> Thread { direct.execute(command) }.also { it.start() }.join() } }, files, counting)
    service.ready(main.toString()).get(30, TimeUnit.SECONDS)
    assertEquals(listOf("cmd/main.go", "store/store.go"), parsed.sorted())
    parsed.clear()
    val view = service.ready(tree.toString()).get(30, TimeUnit.SECONDS)
    assertEquals(emptyList<String>(), parsed, "a clean worktree parses nothing of its own")
    val save = view.named("Save").single()
    assertEquals(tree.toString(), save.root, "and what it answers is in the worktree")
    assertEquals("store/store.go", save.relative)

    // A file changed in the worktree, not committed, not even staged.
    write(tree, "store/store.go", "package store\n\nfunc Save() {}\n\nfunc Load() {}\n")
    val changed = files.list(tree.toString())
    assertEquals(setOf("store/store.go"), changed.dirty)
    assertNull(changed.files.single { it.relative == "store/store.go" }.blob, "what differs from the index is not the index's blob")
    assertNotNull(changed.files.single { it.relative == "cmd/main.go" }.blob)
    service.refresh(tree.toString(), force = true)
    service.ready(tree.toString()).get(30, TimeUnit.SECONDS)
    assertEquals(listOf("store/store.go"), parsed, "only the changed file is read")
    assertEquals(1, service.view(tree.toString())!!.named("Load").size)
    assertTrue(service.view(main.toString())!!.named("Load").isEmpty(), "the main checkout does not see it")

    // Staged, the index names another blob than the main checkout's: still not shared.
    git(tree, "add", "store/store.go")
    val staged = files.list(tree.toString())
    assertEquals(emptySet<String>(), staged.dirty)
    assertTrue(staged.files.single { it.relative == "store/store.go" }.blob != ofMain.files.single { it.relative == "store/store.go" }.blob)
    parsed.clear()
    service.refresh(tree.toString(), force = true)
    service.ready(tree.toString()).get(30, TimeUnit.SECONDS)
    assertEquals(1, service.view(tree.toString())!!.named("Load").size)

    // A file changed in the main checkout is no longer the worktree's.
    write(main, "cmd/main.go", "package main\n\nfunc main() {}\n\nfunc onlyMain() {}\n")
    assertEquals(setOf("cmd/main.go"), files.list(main.toString()).dirty)
    parsed.clear()
    service.refresh(main.toString(), force = true)
    service.ready(main.toString()).get(30, TimeUnit.SECONDS)
    service.refresh(tree.toString(), force = true)
    service.ready(tree.toString()).get(30, TimeUnit.SECONDS)
    Thread.sleep(50)
    assertTrue(service.view(tree.toString())!!.named("onlyMain").isEmpty(), "what the main checkout changed is not in the worktree")
    assertEquals(1, service.view(tree.toString())!!.named("main").size)
    assertTrue("cmd/main.go" in parsed, "the worktree reads its own")
  }

  @Test
  fun `an untracked file is listed and an ignored one is not`(@TempDir dir: Path) {
    val main = repo(dir.resolve("api"), mapOf("a.go" to "package a\n", ".gitignore" to "ignored.go\nout/\n"))
    write(main, "new.go", "package a\n\nfunc New() {}\n")
    write(main, "deep/er/new.go", "package er\n")
    write(main, "ignored.go", "package a\n\nfunc Ignored() {}\n")
    write(main, "out/gen.go", "package out\n")
    val listing = GitFiles().list(main.toString())
    assertEquals(listOf(".gitignore", "a.go", "deep/er/new.go", "new.go"), paths(listing))
    assertEquals(setOf("deep/er/new.go", "new.go"), listing.dirty)
    assertNull(listing.files.single { it.relative == "new.go" }.blob)
    assertNotNull(listing.files.single { it.relative == "a.go" }.blob)
    assertEquals("package a\n\nfunc New() {}\n".length.toLong(), listing.files.single { it.relative == "new.go" }.size)
    // A tracked file that was deleted is not there.
    Files.delete(main.resolve("a.go"))
    val after = GitFiles().list(main.toString())
    assertEquals(listOf(".gitignore", "deep/er/new.go", "new.go"), paths(after))
    assertTrue("a.go" in after.dirty!!)
  }

  @Test
  fun `a submodule and a nested repository are not descended into unless they are roots themselves`(@TempDir dir: Path) {
    val main = repo(dir.resolve("api"), mapOf("a.go" to "package a\n"))
    val lib = repo(main.resolve("libs/lib"), mapOf("lib.go" to "package lib\n\nfunc Lib() {}\n"))
    // Added to the outer repository a repository becomes what a submodule is there: one entry that names a commit.
    git(main, "add", "libs/lib")
    git(main, "commit", "-q", "-m", "a repository inside")
    val nested = repo(main.resolve("tools/gen"), mapOf("gen.go" to "package gen\n"))
    write(main, "tools/readme.go", "package tools\n")
    val files = GitFiles()
    val listing = files.list(main.toString())
    assertEquals(listOf("a.go", "tools/readme.go"), paths(listing), "nothing of libs/lib nor of tools/gen")
    assertEquals(listOf("lib.go"), paths(files.list(lib.toString())), "a root itself, it is listed")
    assertEquals(listOf("gen.go"), paths(files.list(nested.toString())))
    assertNotNull(files.list(lib.toString()).files.single().blob)
  }

  @Test
  fun `a folder that is no repository, and a git that is missing, are walked`(@TempDir dir: Path) {
    val plain = Files.createDirectories(dir.resolve("plain")).toRealPath()
    write(plain, "a.go", "package a\n")
    write(plain, "b/b.go", "package b\n")
    val asked = Asked()
    val walked = GitFiles(asked).list(plain.toString())
    assertEquals(listOf("a.go", "b/b.go"), paths(walked))
    assertNull(walked.dirty, "nothing is known of what is changed: a worktree then shares nothing")
    assertTrue(walked.files.all { it.blob == null })
    assertEquals(emptyList<String>(), asked.commands, "git is not asked about a folder that is not the top of a checkout")

    val main = repo(dir.resolve("api"), mapOf("a.go" to "package a\n", "sub/s.go" to "package sub\n"))
    val missing = GitFiles(NoGit).list(main.toString())
    assertEquals(listOf("a.go", "sub/s.go"), paths(missing))
    assertNull(missing.dirty)
    assertTrue(missing.files.all { it.blob == null })

    // A folder inside a checkout is not its top: git would answer for the repository around it.
    val inner = GitFiles(asked).list(main.resolve("sub").toString())
    assertEquals(listOf("s.go"), paths(inner))
    assertNull(inner.dirty)
    assertEquals(emptyList<String>(), asked.commands)

    // Nor is a folder that only looks like one: an empty `.git` has git look further up.
    val fake = Files.createDirectories(main.resolve("fake/.git")).parent
    write(fake, "f.go", "package fake\n")
    val looked = GitFiles(asked).list(fake.toString())
    assertEquals(listOf("f.go"), paths(looked))
    assertNull(looked.dirty)
    assertEquals(emptyList<String>(), asked.commands, "git is not asked where `.git` is no repository: it would look for one further up")
    val half = Files.createDirectories(main.resolve("half/.git/objects")).parent.parent
    Files.writeString(half.resolve(".git/HEAD"), "ref: refs/heads/main\n")
    write(half, "h.go", "package half\n")
    assertNull(GitFiles(asked).list(half.toString()).dirty)
    assertEquals(emptyList<String>(), asked.commands)
    val gitfile = Files.createDirectories(main.resolve("filed"))
    Files.writeString(gitfile.resolve(".git"), "not a gitdir line\n")
    assertNull(GitFiles(asked).list(gitfile.toString()).dirty)
    assertEquals(emptyList<String>(), asked.commands)

    // What lies in a folder that has a `.git` of any kind is that folder's, not the root's: neither git's list nor the walk goes in.
    val outer = GitFiles().list(main.toString())
    assertEquals(listOf("a.go", "sub/s.go"), paths(outer), "nothing of fake, half or filed")
    assertEquals(listOf("a.go", "sub/s.go"), paths(DiskFiles.list(main.toString())))
  }

  @Test
  fun `only commands that read are run, a link is never looked through, and a list that is cut says so`(@TempDir dir: Path) {
    val outside = Files.createDirectories(dir.resolve("outside")).toRealPath()
    write(outside, "secret.go", "package secret\n\nfunc Marker() {}\n")
    val main = repo(dir.resolve("api"), mapOf("a.go" to "package a\n", "b.go" to "package a\n", "c.go" to "package a\n"))
    Files.createSymbolicLink(main.resolve("link.go"), outside.resolve("secret.go"))
    Files.createSymbolicLink(main.resolve("linked"), outside)
    git(main, "add", "-A")
    git(main, "commit", "-q", "-m", "links")
    val asked = Asked()
    val files = GitFiles(asked)
    val listing = files.list(main.toString())
    assertEquals(listOf("a.go", "b.go", "c.go", "link.go", "linked"), paths(listing))
    assertEquals(listOf("link.go", "linked"), listing.files.filter { it.link }.map { it.relative })
    assertTrue(listing.files.filter { it.link }.all { it.blob == null })
    assertTrue(asked.commands.isNotEmpty())
    assertTrue(asked.commands.all { it.startsWith("rev-parse ") || it.startsWith("ls-files ") }, "asked: ${asked.commands}")
    val reader = files.reader(main.toString(), paths(listing), IndexLimits())
    assertNull(reader.read("link.go"))
    assertNull(reader.read("linked/secret.go"))
    assertEquals("package a\n", reader.read("a.go"))

    // A tracked folder swapped for a link: what git still lists under it is not looked at.
    val swapped = repo(dir.resolve("swapped"), mapOf("in/x.go" to "package in\n", "top.go" to "package top\n"))
    write(outside, "x.go", "package secret\n")
    Files.delete(swapped.resolve("in/x.go"))
    Files.delete(swapped.resolve("in"))
    Files.createSymbolicLink(swapped.resolve("in"), outside)
    assertEquals(listOf("top.go"), paths(files.list(swapped.toString())).filter { it.endsWith(".go") })

    val cut = GitFiles(limit = 2).list(main.toString())
    assertFalse(cut.complete, "more than the limit: what is missing is not taken for deleted")
    assertNull(cut.dirty, "nor is anything of a list that was cut known to be unchanged: nothing of it is shared")
    assertTrue(cut.files.isNotEmpty() && cut.files.all { it.blob == null })
  }

  @Test
  fun `a file of the same blob whose bytes on disk are of another length is not shared`(@TempDir dir: Path) {
    // As with line ends converted on checkout in one of the two: git calls both unchanged, yet a parse of one has no place in the other.
    val main = Files.createDirectories(dir.resolve("api"))
    val tree = Files.createDirectories(dir.resolve("t1"))
    write(main, "a.go", "package a\n\nfunc A() {}\n")
    write(tree, "a.go", "package a\r\n\r\nfunc A() {}\r\n")
    write(main, "b.go", "package a\n\nfunc B() {}\n")
    write(tree, "b.go", "package a\n\nfunc B() {}\n")
    val sameBlobs = object : RootFiles {
      override fun list(root: String): RootListing {
        val walked = DiskFiles.list(root)
        return RootListing(walked.files.map { it.copy(blob = "blob-of-" + it.relative) }, walked.complete, emptySet())
      }

      override fun reader(root: String, listed: List<String>, limits: IndexLimits): RootReader = DiskFiles.reader(root, listed, limits)
    }
    val parsed: MutableList<String> = Collections.synchronizedList(ArrayList())
    val counting: (String) -> LanguageParser? = { name -> parserFor(name)?.let { real -> LanguageParser { text, file -> parsed += file; real.parse(text, file) } } }
    val roots = listOf(CodeRoot(main.toString(), "/project", null, null), CodeRoot(tree.toString(), "/project", "t1", main.toString()))
    val service = CodeIndexService({ roots }, { 1_000_000L }, Executor { command -> Thread(command).also { it.start() }.join() }, sameBlobs, counting)
    service.ready(main.toString()).get(30, TimeUnit.SECONDS)
    parsed.clear()
    val view = service.ready(tree.toString()).get(30, TimeUnit.SECONDS)
    assertEquals(listOf("a.go"), parsed, "the file of another length is read, the other is shared")
    assertEquals(3, view.named("A").single().decl.line)
    assertEquals("package a\r\n\r\nfunc ".length, view.named("A").single().decl.start, "its places are those of the worktree's own bytes")
  }
}
