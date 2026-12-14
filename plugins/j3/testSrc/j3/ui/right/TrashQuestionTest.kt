package j3.ui.right

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

class TrashQuestionTest {
  private fun folder(files: Int?, notInGit: List<String>? = emptyList(), more: Int = 0, repository: Boolean = true, busy: Boolean = false) =
    TrashFacts("docs", RowKind.FOLDER, files, notInGit, more, repository, busy)

  @Test
  fun `the words of the board`() {
    val asked = trashQuestion(folder(2, listOf("plan.md")))
    assertEquals("Move docs to the Trash?", asked.title)
    assertEquals("The folder and the 2 files in it. 1 of them is not in Git: plan.md. You can put them back from the Trash.", asked.body)
    assertEquals("Move to Trash", asked.button)
  }

  @Test
  fun `a file in Git, and one that is not`() {
    assertEquals("The file. You can put it back from the Trash.", trashQuestion(TrashFacts("feed.go", RowKind.FILE, 1, emptyList(), 0, true, false)).body)
    assertEquals("The file. It is not in Git. You can put it back from the Trash.", trashQuestion(TrashFacts("new.go", RowKind.FILE, 1, listOf("new.go"), 0, true, false)).body)
    assertEquals("Move feed.go to the Trash?", trashQuestion(TrashFacts("feed.go", RowKind.FILE, 1, emptyList(), 0, true, false)).title)
  }

  @Test
  fun `a folder with 0, 1 and 2 files`() {
    assertEquals("The folder. There is nothing in it. You can put it back from the Trash.", trashQuestion(folder(0)).body)
    assertEquals("The folder and the 1 file in it. You can put them back from the Trash.", trashQuestion(folder(1)).body)
    assertEquals("The folder and the 2 files in it. You can put them back from the Trash.", trashQuestion(folder(2)).body)
  }

  @Test
  fun `three names at most, then a count`() {
    assertEquals("The folder and the 5 files in it. 3 of them are not in Git: a, b and c. You can put them back from the Trash.", trashQuestion(folder(5, listOf("a", "b", "c"))).body)
    assertEquals("The folder and the 5 files in it. 4 of them are not in Git: a, b, c and 1 more. You can put them back from the Trash.", trashQuestion(folder(5, listOf("a", "b", "c"), 1)).body)
    assertEquals("The folder and the 20 files in it. 12 of them are not in Git: a, b, c and 9 more. You can put them back from the Trash.", trashQuestion(folder(20, listOf("a", "b", "c"), 9)).body)
  }

  @Test
  fun `many files, git that failed, no repository, a link, an agent at work`() {
    assertEquals("The folder and more than 10,000 files in it. You can put them back from the Trash.", trashQuestion(folder(null)).body)
    assertEquals("The folder and the 2 files in it. j3 could not tell which of them are in Git. You can put them back from the Trash.", trashQuestion(folder(2, null)).body)
    assertEquals("The folder and the 2 files in it. You can put them back from the Trash.", trashQuestion(folder(2, null, repository = false)).body)
    assertEquals("The link, not what it leads to. You can put it back from the Trash.", trashQuestion(TrashFacts("ln", RowKind.LINK, 1, emptyList(), 0, true, false)).body)
    assertEquals("The folder and the 2 files in it. An agent is working in this folder. You can put them back from the Trash.", trashQuestion(folder(2, busy = true)).body)
  }

  @Test
  fun `facts that are not there yet say what is not known`() {
    assertEquals("The folder. j3 could not count the files in it yet. j3 could not tell which of them are in Git. You can put them back from the Trash.", trashQuestion(unknownFacts("docs", RowKind.FOLDER, busy = false)).body)
    assertEquals("The file. j3 could not tell whether it is in Git. You can put it back from the Trash.", trashQuestion(unknownFacts("a.go", RowKind.FILE, busy = false)).body)
  }

  private fun work(dir: Path): Path {
    val folder = Files.createDirectories(dir.toRealPath().resolve("work"))
    Files.createDirectories(folder.resolve("docs/deep"))
    Files.writeString(folder.resolve("docs/plan.md"), "p")
    Files.writeString(folder.resolve("docs/deep/a.md"), "a")
    return folder
  }

  private fun found(folder: Path, path: String, kind: RowKind) = (lookAgain(FileTarget(FilesRoot("k", null, "p", "work", folder.toString()), path, kind, false)) as Look.Found).at

  @Test
  fun `the files of a folder are counted with no link entered`(@TempDir dir: Path) {
    val folder = work(dir)
    val outside = Files.createDirectories(dir.toRealPath().resolve("outside"))
    Files.writeString(outside.resolve("x"), "x")
    Files.createSymbolicLink(folder.resolve("docs/out"), outside)
    val facts = readTrashFacts(found(folder, "docs", RowKind.FOLDER), repository = null, busy = false)
    assertEquals(3, facts.files)
    assertFalse(facts.repository)
  }

  @Test
  fun `what git does not know is named, in the repository that holds the row`(@TempDir dir: Path) {
    val folder = work(dir)
    fun git(vararg args: String) = assertEquals(0, ProcessBuilder(listOf("git", "-c", "user.email=t@t", "-c", "user.name=t") + args).directory(folder.toFile()).redirectErrorStream(true).start().waitFor())
    git("init", "-q")
    git("add", "docs/deep/a.md")
    git("commit", "-q", "-m", "one")
    val facts = readTrashFacts(found(folder, "docs", RowKind.FOLDER), repository = folder.toString(), busy = true)
    assertEquals(listOf("plan.md"), facts.notInGit)
    assertTrue(facts.repository)
    assertTrue(facts.busy)
  }

  private class Bin(private val bin: Path) {
    val given = ArrayList<Path>()
    val trash: (Path) -> Unit = { path ->
      given.add(path)
      Files.move(path, bin.resolve("${given.size}-${path.fileName}"), LinkOption.NOFOLLOW_LINKS)
    }
  }

  private fun target(folder: Path, path: String, kind: RowKind) = FileTarget(FilesRoot("k", null, "p", "work", folder.toString()), path, kind, false)

  @Test
  fun `a folder that is a file now when the answer comes is not moved`(@TempDir dir: Path) {
    val folder = work(dir)
    val bin = Bin(Files.createDirectories(dir.resolve("bin")))
    val asked = target(folder, "docs", RowKind.FOLDER)
    Files.move(folder.resolve("docs"), folder.resolve("docs-old"))
    Files.writeString(folder.resolve("docs"), "a file now")
    assertNotNull(moveToTrash(asked, bin.trash))
    assertEquals(emptyList<Path>(), bin.given)
    assertEquals("a file now", Files.readString(folder.resolve("docs")))
  }

  @Test
  fun `a link that leads nowhere goes to the Trash as a link`(@TempDir dir: Path) {
    val folder = work(dir)
    val bin = Bin(Files.createDirectories(dir.resolve("bin")))
    Files.createSymbolicLink(folder.resolve("ln"), dir.resolve("nowhere"))
    assertNull(moveToTrash(target(folder, "ln", RowKind.LINK), bin.trash))
    assertEquals(listOf(folder.resolve("ln")), bin.given)
    assertFalse(Files.exists(folder.resolve("ln"), LinkOption.NOFOLLOW_LINKS))
  }

  @Test
  fun `a Trash that says nothing and does nothing is told`(@TempDir dir: Path) {
    val folder = work(dir)
    assertEquals("docs could not be moved to the Trash. Nothing was done.", moveToTrash(target(folder, "docs", RowKind.FOLDER), trash = { }))
    assertTrue(Files.isDirectory(folder.resolve("docs")))
    assertEquals("docs could not be moved to the Trash. Nothing was done.", moveToTrash(target(folder, "docs", RowKind.FOLDER), trash = { throw IOException("no Trash") }))
  }

  @Test
  fun `git and a repository take no Trash`(@TempDir dir: Path) {
    val folder = work(dir)
    Files.createDirectories(folder.resolve(".git"))
    Files.createDirectories(folder.resolve("docs/inner/.git"))
    val bin = Bin(Files.createDirectories(dir.resolve("bin")))
    assertEquals(WHY_GIT, moveToTrash(target(folder, ".git", RowKind.FOLDER), bin.trash))
    assertNotNull(moveToTrash(target(folder, "docs", RowKind.FOLDER), bin.trash))
    assertEquals(emptyList<Path>(), bin.given)
  }

  @Test
  fun `the deepest repository that holds the row`() {
    assertEquals("vendor/lib", repositoryFor("vendor/lib/a.c", listOf("", "vendor/lib"), topIsRepository = true))
    assertEquals("", repositoryFor("vendor/libx", listOf("", "vendor/lib"), topIsRepository = true))
    assertEquals("", repositoryFor("a.c", emptyList(), topIsRepository = true))
    assertNull(repositoryFor("a.c", emptyList(), topIsRepository = false))
  }

  @Test
  fun `a bare repository is not moved to the Trash, nor the folder that holds one`(@TempDir dir: Path) {
    val folder = work(dir)
    val bare = Files.createDirectories(folder.resolve("docs/mirror.git"))
    Files.writeString(bare.resolve("HEAD"), "ref: refs/heads/main\n")
    Files.createDirectories(bare.resolve("objects"))
    Files.createDirectories(bare.resolve("refs"))
    val bin = Bin(Files.createDirectories(dir.resolve("bin")))
    assertNotNull(moveToTrash(target(folder, "docs/mirror.git", RowKind.FOLDER), bin.trash))
    assertNotNull(moveToTrash(target(folder, "docs", RowKind.FOLDER), bin.trash))
    assertEquals(emptyList<Path>(), bin.given)
  }

  @Test
  fun `a count that could not read all of the folder says so`(@TempDir dir: Path) {
    val folder = work(dir)
    val locked = Files.createDirectories(folder.resolve("docs/locked"))
    Files.writeString(locked.resolve("x"), "x")
    Files.setPosixFilePermissions(locked, java.nio.file.attribute.PosixFilePermissions.fromString("---------"))
    try {
      val facts = readTrashFacts(found(folder, "docs", RowKind.FOLDER), repository = null, busy = false)
      assertTrue(facts.countFailed)
      assertEquals("The folder. j3 could not count all the files in it. You can put them back from the Trash.", trashQuestion(facts).body)
    }
    finally {
      Files.setPosixFilePermissions(locked, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"))
    }
  }

  @Test
  fun `what the question said is compared with what is there after the answer`() {
    val shown = TrashFacts("docs", RowKind.FOLDER, 2, listOf("plan.md"), 0, true, false)
    assertTrue(sameFacts(shown, shown.copy(busy = true)))
    assertFalse(sameFacts(shown, shown.copy(files = 3)))
    assertFalse(sameFacts(shown, shown.copy(notInGit = listOf("new.md", "plan.md"))))
    // What the question did not know is not compared.
    assertTrue(sameFacts(unknownFacts("docs", RowKind.FOLDER, false), shown))
  }

  @Test
  fun `a row that another file took the place of is not moved to the Trash`(@TempDir dir: Path) {
    val folder = work(dir)
    val bin = Bin(Files.createDirectories(dir.resolve("bin")))
    val seen = Files.readAttributes(folder.resolve("docs/plan.md"), java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).fileKey()
    Files.move(folder.resolve("docs/plan.md"), folder.resolve("docs/old.md"))
    Files.writeString(folder.resolve("docs/plan.md"), "another")
    assertNotNull(moveToTrash(target(folder, "docs/plan.md", RowKind.FILE), bin.trash, seen))
    assertEquals(emptyList<Path>(), bin.given)
  }

  @Test
  fun `#45 - a system with no Trash is told before the question, and the Trash of the platform is used`(@TempDir dir: Path) {
    assertEquals("This system has no Trash: nothing can be moved there.", trashRefusal(supported = false))
    assertNull(trashRefusal(supported = true))
    val file = Files.writeString(dir.resolve("a.txt"), "a")
    val none = runCatching { systemTrash(file, supported = { false }, move = { throw AssertionError("not asked") }) }.exceptionOrNull()
    assertTrue(none is IOException)
    var moved: Path? = null
    systemTrash(file, supported = { true }, move = { moved = it })
    assertEquals(file, moved)
  }

  @Test
  fun `#45 - a row that may be on another disk than the home folder is said in the question, as not known`(@TempDir dir: Path) {
    val folder = work(dir)
    assertFalse(readTrashFacts(found(folder, "docs", RowKind.FOLDER), repository = null, busy = false, sameDiskAsHome = { true }).otherDisk)
    val far = readTrashFacts(found(folder, "docs", RowKind.FOLDER), repository = null, busy = false, sameDiskAsHome = { false })
    assertTrue(far.otherDisk)
    assertEquals(
      "The folder and the 2 files in it. j3 could not tell that it is on the disk of your home folder: if its disk has no Trash, nothing is moved. You can put them back from the Trash.",
      trashQuestion(far).body,
    )
  }

  @Test
  fun `#45 - a Trash that failed after the row went says that j3 cannot tell, not that nothing was done`(@TempDir dir: Path) {
    val folder = work(dir)
    val said = moveToTrash(target(folder, "docs", RowKind.FOLDER), trash = { path -> path.toFile().deleteRecursively(); throw IOException("half") })
    assertEquals("j3 could not tell whether docs went to the Trash. It is not in its folder any more: look in the Trash.", said)
  }

  @Test
  fun `#26 - a folder that another takes the place of during the look for a repository is not moved to the Trash`(@TempDir dir: Path) {
    val folder = work(dir)
    val bin = Bin(Files.createDirectories(dir.resolve("bin")))
    var looks = 0
    betweenSteps = { step ->
      // The second look on the way comes after the long look for a repository: the folder was swapped by then. The
      // old one is kept, not deleted: a new folder could get its number at once.
      if (step == "docs" && ++looks == 2) {
        Files.move(folder.resolve("docs/deep"), folder.resolve("docs/deep-old"))
        Files.createDirectories(folder.resolve("docs/deep"))
        Files.writeString(folder.resolve("docs/deep/new.md"), "new")
      }
    }
    try {
      assertNotNull(moveToTrash(target(folder, "docs/deep", RowKind.FOLDER), bin.trash))
    }
    finally {
      betweenSteps = null
    }
    assertEquals(2, looks)
    assertEquals(emptyList<Path>(), bin.given)
    assertEquals("new", Files.readString(folder.resolve("docs/deep/new.md")))
  }
}
