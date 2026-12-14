package j3.ui.chat

import j3.worktrees.git
import j3.worktrees.gitRepo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class FileIndexTest {
  private fun write(root: Path, path: String) {
    val file = root.resolve(path)
    Files.createDirectories(file.parent)
    Files.writeString(file, "x\n")
  }

  @Test
  fun `a repository is listed the way git sees it`(@TempDir dir: Path) {
    val repo = gitRepo(dir.resolve("repo"))
    write(repo, "src/share/ShareLink.kt")
    write(repo, ".gitignore")
    Files.writeString(repo.resolve(".gitignore"), "build/\n*.log\n")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "more")
    write(repo, "notes/new file.txt")
    write(repo, "build/out.bin")
    write(repo, "debug.log")
    assertEquals(listOf(".gitignore", "README.md", "notes/new file.txt", "src/share/ShareLink.kt"), listFiles(repo))
  }

  @Test
  fun `a plain folder is walked, without its git folder`(@TempDir dir: Path) {
    write(dir, "a.txt")
    write(dir, "sub/b.txt")
    write(dir, "sub/deep/c.txt")
    // Not the top of a checkout: a stray `.git` folder further down is skipped, not read.
    write(dir, "sub/.git/config")
    assertEquals(listOf("a.txt", "sub/b.txt", "sub/deep/c.txt"), listFiles(dir))
  }

  @Test
  fun `a folder inside someone else's repository is not listed as that repository`(@TempDir dir: Path) {
    val repo = gitRepo(dir.resolve("repo"))
    write(repo, "inner/only.txt")
    assertEquals(listOf("only.txt"), listFiles(repo.resolve("inner")))
  }

  @Test
  fun `a link that points out of the folder is not followed`(@TempDir dir: Path) {
    val outside = dir.resolve("outside")
    write(outside, "secret.txt")
    val folder = dir.resolve("folder")
    write(folder, "mine.txt")
    Files.createSymbolicLink(folder.resolve("link"), outside)
    Files.createSymbolicLink(folder.resolve("file-link.txt"), outside.resolve("secret.txt"))
    assertEquals(listOf("mine.txt"), listFiles(folder))
  }

  @Test
  fun `a link in a repository is not followed either`(@TempDir dir: Path) {
    val outside = dir.resolve("outside")
    write(outside, "secret.txt")
    val repo = gitRepo(dir.resolve("repo"))
    Files.createSymbolicLink(repo.resolve("link"), outside)
    assertFalse(listFiles(repo).any { it.contains("secret") })
  }

  @Test
  fun `listing stops at the cap`(@TempDir dir: Path) {
    for (i in 1..30) write(dir, "d${i % 3}/f$i.txt")
    assertEquals(10, listFiles(dir, limit = 10).size)
    val repo = gitRepo(dir.resolve("repo"))
    for (i in 1..30) write(repo, "f$i.txt")
    assertEquals(10, listFiles(repo, limit = 10).size)
  }

  @Test
  fun `a folder that is not there lists nothing`(@TempDir dir: Path) {
    assertEquals(emptyList<String>(), listFiles(dir.resolve("gone")))
  }

  @Test
  fun `matches in the file name come before matches in the folder, shorter paths first`() {
    val paths = listOf(
      "share/other/Main.kt", "src/share/ShareLinkTest.kt", "docs/sharing.md", "src/share/ShareLink.kt", "src/SomeHandlerA.kt", "README.md",
    )
    assertEquals(
      listOf("docs/sharing.md", "src/share/ShareLink.kt", "src/share/ShareLinkTest.kt", "src/SomeHandlerA.kt", "share/other/Main.kt"),
      matchFiles(paths, "Sha"),
    )
    // Every character in order, not necessarily side by side; case does not matter.
    assertEquals(listOf("src/share/ShareLink.kt", "src/share/ShareLinkTest.kt"), matchFiles(paths, "shlink"))
    assertEquals(listOf("src/share/ShareLink.kt", "src/share/ShareLinkTest.kt"), matchFiles(paths, "src/share"))
    assertEquals(emptyList<String>(), matchFiles(paths, "zzz"))
  }

  @Test
  fun `an empty query offers the first paths in order, and no more than the limit`() {
    val paths = (1..50).map { "f%02d.txt".format(it) }
    assertEquals(paths.take(20), matchFiles(paths, ""))
    assertEquals(paths.take(3), matchFiles(paths, "", limit = 3))
    assertEquals(listOf("f01.txt", "f10.txt", "f11.txt"), matchFiles(paths, "1", limit = 3))
  }

  @Test
  fun `a path is written into a message with an at sign, in backticks when it has a space`() {
    assertEquals("@src/a.kt", mention("src/a.kt"))
    assertEquals("@`notes/new file.txt`", mention("notes/new file.txt"))
  }

  @Test
  fun `a file row shows the name and its folder`() {
    assertEquals(MenuRow("ShareLink.kt", "src/share"), fileRow("src/share/ShareLink.kt"))
    assertEquals(MenuRow("README.md", ""), fileRow("README.md"))
  }

  @Test
  fun `the menu shows eight rows and keeps the selected one in sight`() {
    assertEquals(0..7, menuWindow(0, 20))
    assertEquals(0..7, menuWindow(7, 20))
    assertEquals(1..8, menuWindow(8, 20))
    assertEquals(12..19, menuWindow(19, 20))
    assertEquals(0..2, menuWindow(1, 3))
    assertTrue(menuWindow(0, 0).isEmpty())
  }

  @Test
  fun `ignored entries are git's, a folder once`(@TempDir dir: Path) {
    val repo = gitRepo(dir.resolve("repo"))
    Files.writeString(repo.resolve(".gitignore"), "build/\n*.log\n")
    write(repo, "src/kept.kt")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "more")
    write(repo, "build/out.bin")
    write(repo, "build/deep/more.bin")
    write(repo, "debug.log")
    write(repo, "src/trace.log")
    write(repo, "notes.txt")
    // A folder with nothing but ignored files in it is named once, as git names it, without what it holds.
    write(repo, "logs/a.log")
    assertEquals(listOf("build/", "debug.log", "logs/", "src/trace.log"), ignoredEntries(repo))
    assertEquals(1, ignoredEntries(repo, limit = 1).size)
    // Outside a checkout nothing is ignored.
    val plain = Files.createDirectories(dir.resolve("plain"))
    write(plain, "a.log")
    assertEquals(emptyList<String>(), ignoredEntries(plain))
    assertEquals(emptyList<String>(), ignoredEntries(dir.resolve("nowhere")))
  }

  @Test
  fun `the file that stands for git's folder in a submodule is not listed`(@TempDir dir: Path) {
    val plain = Files.createDirectories(dir.resolve("plain"))
    write(plain, "libs/proto/proto.txt")
    Files.writeString(plain.resolve("libs/proto/.git"), "gitdir: ../../.git/modules/proto\n")
    assertEquals(listOf("libs/proto/proto.txt"), listFiles(plain))
  }

  @Test
  fun `names are found, cut or failed, and a checkout whose git fails is not walked`(@TempDir dir: Path) {
    val repo = gitRepo(dir.resolve("repo"))
    write(repo, "a.txt")
    assertEquals(Names.Found(listOf("README.md", "a.txt"), cut = false), folderNames(repo, 2))
    assertEquals(true, (folderNames(repo, 1) as Names.Found).cut)
    assertEquals(1, (folderNames(repo, 1) as Names.Found).paths.size)
    Files.writeString(repo.resolve(".git/HEAD"), "this is no head\n")
    assertEquals(Names.Failed, folderNames(repo, 10))
    assertEquals(Names.Failed, ignoredNames(repo, 10))
    assertEquals(Names.Found(emptyList(), cut = false), folderNames(dir.resolve("nowhere"), 10))
  }

  @Test
  fun `a folder that cannot be read is a failure, and one below it is passed over`(@TempDir dir: Path) {
    val plain = Files.createDirectories(dir.resolve("plain"))
    write(plain, "a.txt")
    write(plain, "shut/b.txt")
    fun <T> shut(folder: Path, block: () -> T): T {
      val was = Files.getPosixFilePermissions(folder)
      Files.setPosixFilePermissions(folder, emptySet())
      try { return block() } finally { Files.setPosixFilePermissions(folder, was) }
    }
    assertEquals(Names.Found(listOf("a.txt"), cut = false), shut(plain.resolve("shut")) { folderNames(plain, 10) })
    assertEquals(Names.Failed, shut(plain) { folderNames(plain, 10) })
    // The folder above refuses: whether there is a folder is not known, and that is not "nothing in it".
    val above = Files.createDirectories(dir.resolve("above/in")).parent
    write(above, "in/c.txt")
    assertEquals(Names.Failed, shut(above) { folderNames(above.resolve("in"), 10) })
  }

  @Test
  fun `a home folder has no file index, and nothing in it is walked or asked of git`(@TempDir dir: Path) {
    // A temporary folder stands in for the home folder.
    val home = gitRepo(dir.toRealPath().resolve("me"))
    write(home, "notes.txt")
    assertEquals(emptyList<String>(), listFiles(home, home = home.toString()))
    assertEquals(Names.Found(emptyList(), cut = false), folderNames(home, 100, home = home.toString()))
    assertEquals(Names.Found(emptyList(), cut = false), ignoredNames(home, 100, home = home.toString()))
    assertTrue("notes.txt" in listFiles(home, home = dir.resolve("other").toString()))
  }

  @Test
  fun `the walk of a folder without git stops after its limit of folders`(@TempDir dir: Path) {
    // The stand-in home lies beside the folder: a folder that holds it would be a broad one.
    val folder = dir.resolve("walked")
    repeat(6) { write(folder, "d$it/f.txt") }
    val names = folderNames(folder, 100, maxFolders = 3, home = dir.resolve("other").toString())
    assertTrue(names is Names.Found && names.cut && names.paths.size < 6, names.toString())
  }

  @Test
  fun `a walk passes over a guarded folder below the folder it started in`(@TempDir dir: Path) {
    // A temporary folder stands in for the home folder; the project is its Library.
    val home = dir.toRealPath().resolve("me")
    write(home, "Library/Caches/a.txt")
    write(home, "Library/Mobile Documents/notes/b.txt")
    assertEquals(Names.Found(listOf("Caches/a.txt"), cut = false), folderNames(home.resolve("Library"), 100, home = home.toString()))
  }

  @Test
  fun `issue 46 - with tagged names git says which files it does not track, and a walk knows nothing of that`(@TempDir dir: Path) {
    val repo = gitRepo(dir.resolve("repo"))
    write(repo, "new.txt")
    write(repo, "docs/plan.md")
    val tagged = folderNames(repo, 10, tagged = true) as Names.Found
    assertEquals(listOf("README.md", "docs/plan.md", "new.txt"), tagged.paths)
    assertEquals(setOf("docs/plan.md", "new.txt"), tagged.untracked)
    // The chat's call is as before: no tags, nothing known of tracking.
    assertEquals(Names.Found(listOf("README.md", "docs/plan.md", "new.txt"), cut = false), folderNames(repo, 10))
    // A cut list keeps only what it names.
    val cut = folderNames(repo, 2, tagged = true) as Names.Found
    assertEquals(true, cut.cut)
    assertTrue(cut.paths.containsAll(cut.untracked!!), cut.toString())
    // A walk does not know.
    val plain = Files.createDirectories(dir.resolve("plain"))
    write(plain, "a.txt")
    assertEquals(null, (folderNames(plain, 10, tagged = true) as Names.Found).untracked)
  }
}
