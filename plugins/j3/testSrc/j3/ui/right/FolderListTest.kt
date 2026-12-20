package j3.ui.right

import j3.repos.Repo
import j3.repos.RepoKind
import j3.worktrees.git
import j3.worktrees.gitRepo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class FolderListTest {
  private fun write(root: Path, path: String) {
    val file = root.resolve(path)
    Files.createDirectories(file.parent)
    Files.writeString(file, "x\n")
  }

  private fun repo(dir: Path, vararg paths: String): Path {
    val repo = gitRepo(dir)
    for (path in paths) write(repo, path)
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "--allow-empty", "-m", "more")
    return repo
  }

  private fun listed(read: FolderRead): FolderList = (read as FolderRead.Listed).list

  @Test
  fun showFileInSecondRepositoryBeyondListingLimit(@TempDir dir: Path) {
    val top = repo(dir.toRealPath().resolve("shop"), "a.txt", "b.txt", "src/item.kt")
    val inner = repo(top.resolve("web"), "src/item.kt")
    val repos = listOf(
      Repo(top.toString(), top.toString(), "shop", RepoKind.SELF),
      Repo(inner.toString(), top.toString(), "web", RepoKind.SIBLING),
    )
    val list = listed(readFolderList(top.toString(), repos, limit = 3))
    val file = requireNotNull(locateFile(top, inner.resolve("src/item.kt").toString()))
    assertEquals("web/src/item.kt", file.relative)
    assertFalse(file.relative in list.paths)
    val shown = list.withLocatedFile(file.relative)
    val rows = fileTree(shown.paths, emptyList(), shown.ignored, shown.notes)
    val files = generateSequence(rows) { nodes -> nodes.flatMap { it.children }.takeIf { it.isNotEmpty() } }
      .flatten().filterNot { it.folder }.map { it.path }.toList()
    assertEquals(1, files.count { it == file.relative })
    assertEquals(shown, shown.withLocatedFile(file.relative))
    assertEquals(Known.UNKNOWN, trackedOf(list, file.relative, folder = false))
    assertNull(locateFile(top, inner.resolve(".git/HEAD").toString()))
    assertNull(locateFile(top, inner.resolve("gone").toString()))
    val outside = Files.writeString(dir.resolve("outside"), "outside")
    assertNull(locateFile(top, Files.createSymbolicLink(inner.resolve("escape"), outside).toString()))
  }

  @Test
  fun `a tracked file that is gone from the disk has no path`(@TempDir dir: Path) {
    val repo = repo(dir.toRealPath().resolve("repo"), "src/a.kt", "src/b.kt", "docs/c.md")
    Files.delete(repo.resolve("src/b.kt"))
    // The folder became a file: what was in it is gone, and the file is there.
    Files.delete(repo.resolve("docs/c.md"))
    Files.delete(repo.resolve("docs"))
    write(repo, "docs")
    val list = listed(readFolderList(repo.toString(), emptyList()))
    assertEquals(listOf("README.md", "docs", "src/a.kt"), list.paths)
    assertTrue(list.inRepository)
    assertNull(list.cutAt)
    assertEquals(repo.toString(), list.folder)
  }

  @Test
  fun `a file whose name is a folder now has no path, its files have`(@TempDir dir: Path) {
    val repo = repo(dir.toRealPath().resolve("repo"), "notes")
    Files.delete(repo.resolve("notes"))
    write(repo, "notes/a.md")
    assertEquals(listOf("README.md", "notes/a.md"), listed(readFolderList(repo.toString(), emptyList())).paths)
  }

  @Test
  fun `links, what git ignores and the folder that is no repository`(@TempDir dir: Path) {
    val top = dir.toRealPath()
    val repo = repo(top.resolve("repo"), "a.txt", ".gitignore")
    Files.writeString(repo.resolve(".gitignore"), "build/\n")
    write(repo, "build/out.bin")
    Files.createSymbolicLink(repo.resolve("near"), Path.of("a.txt"))
    Files.createSymbolicLink(repo.resolve("broken"), Path.of("nowhere"))
    Files.createSymbolicLink(repo.resolve("up"), top)
    val list = listed(readFolderList(repo.toString(), emptyList()))
    assertEquals(mapOf("near" to "a.txt", "broken" to "nowhere", "up" to top.toString()), list.links)
    assertEquals(listOf(".gitignore", "README.md", "a.txt", "broken", "near", "up"), list.paths)
    assertEquals(listOf("build/"), list.ignored)
    val plain = Files.createDirectories(top.resolve("plain"))
    write(plain, "b.txt")
    val walked = listed(readFolderList(plain.toString(), emptyList()))
    assertEquals(listOf("b.txt"), walked.paths)
    assertFalse(walked.inRepository)
  }

  @Test
  fun `#36 - the empty folders on the disk are listed, also those made outside j3`(@TempDir dir: Path) {
    val top = dir.toRealPath()
    val repo = repo(top.resolve("repo"), "src/a.kt", ".gitignore")
    Files.writeString(repo.resolve(".gitignore"), "build/\n")
    Files.createDirectories(repo.resolve("src/empty"))
    // A chain of empty folders: only the last one is empty.
    Files.createDirectories(repo.resolve("docs/new/inner"))
    // What git ignores, a link to an empty folder and a folder with a file that git does not list are no empty folder.
    Files.createDirectories(repo.resolve("build/x"))
    Files.createSymbolicLink(repo.resolve("lnk"), repo.resolve("src/empty"))
    val list = listed(readFolderList(repo.toString(), emptyList()))
    assertEquals(listOf("docs/new/inner", "src/empty"), list.empty)
    // A folder with no git is walked: its empty folders are listed too.
    val plain = Files.createDirectories(top.resolve("plain"))
    write(plain, "b.txt")
    Files.createDirectories(plain.resolve("e"))
    assertEquals(listOf("e"), listed(readFolderList(plain.toString(), emptyList())).empty)
  }

  @Test
  fun `#36 - a folder that holds only what is not listed is not shown as empty`(@TempDir dir: Path) {
    val top = dir.toRealPath()
    val repo = repo(top.resolve("repo"), "a.txt")
    // A repository inside that is not one of the place's: git names nothing of it.
    val inner = Files.createDirectories(repo.resolve("inner"))
    Files.createDirectories(inner.resolve(".git"))
    Files.createDirectories(repo.resolve("held/empty"))
    write(repo, "held/.git")
    assertEquals(emptyList<String>(), listed(readFolderList(repo.toString(), emptyList())).empty)
  }

  @Test
  fun `Codex on #36 - a folder that is a link now is not read, and a repository inside has its empty folders too`(@TempDir dir: Path) {
    val top = dir.toRealPath()
    val repo = repo(top.resolve("repo"), "src/a.kt")
    // Git still lists src/a.kt; src leads elsewhere now, to a folder with an empty folder in it.
    val elsewhere = Files.createDirectories(top.resolve("elsewhere"))
    Files.writeString(elsewhere.resolve("a.kt"), "x")
    Files.createDirectories(elsewhere.resolve("far"))
    Files.delete(repo.resolve("src/a.kt"))
    Files.delete(repo.resolve("src"))
    Files.createSymbolicLink(repo.resolve("src"), elsewhere)
    assertEquals(emptyList<String>(), emptyFolders(repo, listOf("src/a.kt"), emptyList()))
    val shop = repo(top.resolve("shop"), "a.txt")
    val inner = repo(shop.resolve("backend"), "b.txt")
    Files.createDirectories(inner.resolve("empty"))
    val repos = listOf(Repo(shop.toString(), shop.toString(), "shop", RepoKind.SELF), Repo(inner.toString(), shop.toString(), "backend", RepoKind.entries.first { it != RepoKind.SELF }))
    assertEquals(listOf("backend/empty"), listed(readFolderList(shop.toString(), repos)).empty)
  }

  @Test
  fun `Codex on #36 - a repository inside that has no file yet has its empty folders too`(@TempDir dir: Path) {
    val shop = repo(dir.toRealPath().resolve("shop"), "a.txt")
    val inner = gitRepo(shop.resolve("backend"))
    // Its one file is gone from the disk: the list names nothing in it.
    Files.delete(inner.resolve("README.md"))
    Files.createDirectories(inner.resolve("empty"))
    val repos = listOf(Repo(shop.toString(), shop.toString(), "shop", RepoKind.SELF), Repo(inner.toString(), shop.toString(), "backend", RepoKind.entries.first { it != RepoKind.SELF }))
    val list = listed(readFolderList(shop.toString(), repos))
    assertTrue(list.paths.none { it.startsWith("backend/") }, list.paths.toString())
    assertEquals(listOf("backend/empty"), list.empty)
  }

  @Test
  fun `Codex on #36 - the names of a folder are read only so far`(@TempDir dir: Path) {
    val plain = Files.createDirectories(dir.toRealPath().resolve("plain"))
    for (i in 0 until 50) Files.writeString(plain.resolve("f$i.txt"), "x")
    Files.createDirectories(plain.resolve("zz-empty"))
    // The listed files are known by their names and cost no look; the others count.
    assertEquals(listOf("zz-empty"), emptyFolders(plain, (0 until 50).map { "f$it.txt" }, emptyList(), names = 1))
    assertEquals(emptyList<String>(), emptyFolders(plain, emptyList(), emptyList(), names = 0))
  }

  @Test
  fun `the empty folders are looked for in at most so many folders`(@TempDir dir: Path) {
    val plain = Files.createDirectories(dir.toRealPath().resolve("plain"))
    for (i in 0 until 5) { write(plain, "f$i/a.txt"); Files.createDirectories(plain.resolve("f$i/e")) }
    assertEquals(5, emptyFolders(plain, (0 until 5).map { "f$it/a.txt" }, emptyList(), most = 100).size)
    assertTrue(emptyFolders(plain, (0 until 5).map { "f$it/a.txt" }, emptyList(), most = 3).size < 5)
  }

  @Test
  fun `git that fails is a failure, and the folder is not walked`(@TempDir dir: Path) {
    val repo = repo(dir.toRealPath().resolve("repo"), "a.txt")
    write(repo, "node_modules/x/y.js")
    Files.writeString(repo.resolve(".git/HEAD"), "this is no head\n")
    assertTrue(readFolderList(repo.toString(), emptyList()) is FolderRead.Failed)
  }

  @Test
  fun `git that fails for a repository inside is a failure too`(@TempDir dir: Path) {
    val top = repo(dir.toRealPath().resolve("shop"), "a.txt")
    val inner = repo(top.resolve("backend"), "b.txt")
    val repos = listOf(Repo(top.toString(), top.toString(), "shop", RepoKind.SELF), Repo(inner.toString(), top.toString(), "backend", RepoKind.entries.first { it != RepoKind.SELF }))
    assertEquals(listOf("README.md", "a.txt", "backend/README.md", "backend/b.txt"), listed(readFolderList(top.toString(), repos)).paths)
    Files.writeString(inner.resolve(".git/HEAD"), "this is no head\n")
    assertTrue(readFolderList(top.toString(), repos) is FolderRead.Failed)
  }

  @Test
  fun `a list says when it was cut, and at what count`(@TempDir dir: Path) {
    val repo = gitRepo(dir.toRealPath().resolve("repo"))
    write(repo, "a.txt")
    write(repo, "b.txt")
    val whole = listed(readFolderList(repo.toString(), emptyList(), limit = 3))
    assertEquals(3 to null, whole.paths.size to whole.cutAt)
    write(repo, "c.txt")
    val cut = listed(readFolderList(repo.toString(), emptyList(), limit = 3))
    assertEquals(3 to 3, cut.paths.size to cut.cutAt)
    // The same for a folder that is walked.
    val plain = Files.createDirectories(dir.toRealPath().resolve("plain"))
    for (name in listOf("a", "b", "c")) write(plain, name)
    assertNull(listed(readFolderList(plain.toString(), emptyList(), limit = 3)).cutAt)
    write(plain, "d")
    assertEquals(3, listed(readFolderList(plain.toString(), emptyList(), limit = 3)).cutAt)
  }

  @Test
  fun `a file that is gone does not take the place of one that is there when the list is cut`(@TempDir dir: Path) {
    val repo = repo(dir.toRealPath().resolve("repo"), "a.txt", "b.txt")
    Files.delete(repo.resolve("a.txt"))
    val list = listed(readFolderList(repo.toString(), emptyList(), limit = 3))
    assertEquals(listOf("README.md", "b.txt"), list.paths)
    assertNull(list.cutAt)
  }

  @Test
  fun `the line under the tree says what was just said, else that the list failed, else that it was cut`() {
    val failed = "The files could not be read. You see them as they were at 14:02."
    assertEquals("Copied.", filesLine("Copied.", failed, 20_000))
    assertEquals(failed, filesLine("", failed, 20_000))
    assertEquals("Showing the first 20,000 files.", filesLine("", null, 20_000))
    assertEquals("Showing the first 2,000 files of shop.", filesLine("", null, 2_000, of = "shop"))
    assertEquals("", filesLine("", null, null))
  }

  @Test
  fun `a list that failed says from when the rows are`() {
    val at = java.time.LocalDateTime.of(2026, 12, 11, 14, 2).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    assertEquals("The files could not be read. You see them as they were at 14:02.", failedLine(at))
    assertEquals("The files could not be read.", failedLine(null))
  }

  @Test
  fun `a home folder lists no files, also of the repositories in it`(@TempDir dir: Path) {
    // A temporary folder stands in for the home folder.
    val home = dir.toRealPath().resolve("me")
    val inner = repo(home.resolve("work"), "a.kt")
    write(inner, "new.kt")
    val repos = listOf(Repo(inner.toString(), home.toString(), "work", RepoKind.SIBLING))
    val list = listed(readFolderList(home.toString(), repos, home = home.toString()))
    assertEquals(emptyList<String>(), list.paths)
    assertEquals(emptyList<Pair<String, String>>(), list.repos)
    assertTrue("work/a.kt" in listed(readFolderList(home.toString(), repos, home = dir.resolve("other").toString())).paths)
  }

  @Test
  fun `issue 46 - the tracked state of a file and a folder, from the tagged list`(@TempDir dir: Path) {
    val repo = repo(dir.toRealPath().resolve("repo"), "src/a.kt", "mixed/old.md")
    Files.writeString(repo.resolve("src/a.kt"), "changed\n")
    write(repo, "mixed/new.md")
    write(repo, "fresh/one.md")
    write(repo, "fresh/two.md")
    val list = listed(readFolderList(repo.toString(), emptyList()))
    assertTrue(list.topRepository)
    assertEquals(Known.YES, trackedOf(list, "README.md", folder = false))
    assertEquals(Known.YES, trackedOf(list, "src/a.kt", folder = false))
    assertEquals(Known.NO, trackedOf(list, "mixed/new.md", folder = false))
    assertEquals(Known.YES, trackedOf(list, "mixed", folder = true))
    assertEquals(Known.NO, trackedOf(list, "fresh", folder = true))
    assertEquals(Known.YES, trackedOf(list, "src", folder = true))
    // A row the list does not name is not known.
    assertEquals(Known.UNKNOWN, trackedOf(list, "nowhere.md", folder = false))
    assertEquals(Known.UNKNOWN, trackedOf(null, "src/a.kt", folder = false))
  }

  @Test
  fun `issue 46 - a cut list never says that a folder or a file after the cut is not tracked`(@TempDir dir: Path) {
    val repo = repo(dir.toRealPath().resolve("repo"))
    for (name in listOf("a/1", "a/2", "b/3", "b/4", "b/5")) write(repo, name)
    val list = listed(readFolderList(repo.toString(), emptyList(), limit = 2))
    assertEquals(2, list.cutAt)
    for (path in listOf("b/3", "b/4", "b/5")) assertEquals(Known.UNKNOWN, trackedOf(list, path, folder = false), path)
    // All the listed files of a/ are new, but the list is cut: not known.
    assertEquals(Known.UNKNOWN, trackedOf(list, "a", folder = true))
    assertEquals(Known.UNKNOWN, trackedOf(list, "b", folder = true))
  }

  @Test
  fun `issue 46 - a walked folder knows nothing of tracking, and a plain folder of repositories is no repository at its top`(@TempDir dir: Path) {
    val plain = Files.createDirectories(dir.toRealPath().resolve("plain"))
    write(plain, "a.txt")
    val walked = listed(readFolderList(plain.toString(), emptyList()))
    assertFalse(walked.topRepository)
    assertEquals(Known.UNKNOWN, trackedOf(walked, "a.txt", folder = false))
    // A repository below: its new file is not tracked, by its path from the top; a file at the top is in no repository.
    val inner = repo(plain.resolve("backend"), "b.txt")
    write(inner, "c.txt")
    // Two repositories below: one alone is walked with the folder ([reposBelow]).
    val web = repo(plain.resolve("web"), "w.txt")
    val kind = RepoKind.entries.first { it != RepoKind.SELF }
    val repos = listOf(Repo(inner.toString(), plain.toString(), "backend", kind), Repo(web.toString(), plain.toString(), "web", kind))
    val list = listed(readFolderList(plain.toString(), repos))
    assertFalse(list.topRepository)
    assertEquals(Known.NO, trackedOf(list, "backend/c.txt", folder = false))
    assertEquals(Known.YES, trackedOf(list, "backend/b.txt", folder = false))
    assertEquals(Known.UNKNOWN, trackedOf(list, "a.txt", folder = false))
    assertEquals("backend", repositoryFor("backend/c.txt", list.repos.map { it.first }, list.topRepository))
    assertNull(repositoryFor("a.txt", list.repos.map { it.first }, list.topRepository))
  }

  @Test
  fun `issue 46 - a file in conflict is listed once, and tracked`(@TempDir dir: Path) {
    val repo = repo(dir.toRealPath().resolve("repo"), "c.txt")
    git(repo, "checkout", "-q", "-b", "other")
    Files.writeString(repo.resolve("c.txt"), "other\n")
    git(repo, "commit", "-q", "-am", "other")
    git(repo, "checkout", "-q", "main")
    Files.writeString(repo.resolve("c.txt"), "main\n")
    git(repo, "commit", "-q", "-am", "main")
    runCatching { git(repo, "merge", "-q", "other") }
    val list = listed(readFolderList(repo.toString(), emptyList()))
    assertEquals(1, list.paths.count { it == "c.txt" })
    assertEquals(Known.YES, trackedOf(list, "c.txt", folder = false))
  }

  @Test
  fun `Codex on issue 46 - a list whose last read failed knows nothing of tracking`(@TempDir dir: Path) {
    val repo = repo(dir.toRealPath().resolve("repo"))
    write(repo, "new.md")
    val list = listed(readFolderList(repo.toString(), emptyList()))
    assertEquals(Known.NO, trackedOf(list, "new.md", folder = false))
    assertEquals(Known.UNKNOWN, trackedOf(list, "new.md", folder = false, failed = true))
    assertEquals(Known.UNKNOWN, trackedOf(list, "README.md", folder = false, failed = true))
  }

  @Test
  fun `Codex on issue 46 - a folder whose tracked file is gone from the disk is still tracked`(@TempDir dir: Path) {
    val repo = repo(dir.toRealPath().resolve("repo"), "docs/old.md")
    Files.delete(repo.resolve("docs/old.md"))
    write(repo, "docs/new.md")
    val list = listed(readFolderList(repo.toString(), emptyList()))
    assertEquals(listOf("README.md", "docs/new.md"), list.paths)
    assertEquals(Known.YES, trackedOf(list, "docs", folder = true))
  }

  @Test
  fun `Codex on issue 46 - a file after the cut of a list of several repositories is not known`(@TempDir dir: Path) {
    val top = repo(dir.toRealPath().resolve("shop"))
    val inner = repo(top.resolve("backend"))
    write(inner, "b1")
    write(inner, "b2")
    val repos = listOf(Repo(top.toString(), top.toString(), "shop", RepoKind.SELF), Repo(inner.toString(), top.toString(), "backend", RepoKind.entries.first { it != RepoKind.SELF }))
    val list = listed(readFolderList(top.toString(), repos, limit = 3))
    assertEquals(3, list.cutAt)
    assertFalse("backend/b2" in list.paths, list.paths.toString())
    assertEquals(Known.UNKNOWN, trackedOf(list, "backend/b2", folder = false))
    assertFalse("backend/b2" in list.untracked)
  }

  @Test
  fun `Codex on issue 46 - an untracked file that went before the disk was looked at does not make its folder tracked`() {
    assertEquals(setOf("docs/old.md"), goneTracked(listOf("docs/old.md", "docs/new.md"), untracked = setOf("docs/new.md", "docs/other.md")))
    val list = FolderList("/w", listOf("docs/other.md"), emptyList(), emptyMap(), emptyMap(), emptyList(), inRepository = true, cutAt = null,
                          untracked = setOf("docs/other.md"), tagged = setOf(""), topRepository = true, gone = goneTracked(listOf("docs/new.md"), setOf("docs/new.md", "docs/other.md")))
    assertEquals(Known.NO, trackedOf(list, "docs", folder = true))
  }
}
