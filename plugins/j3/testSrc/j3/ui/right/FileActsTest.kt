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
import java.nio.file.attribute.PosixFilePermissions

class FileActsTest {
  private val nofollow = LinkOption.NOFOLLOW_LINKS

  private fun target(folder: Path, path: String, kind: RowKind) = FileTarget(FilesRoot("k", null, "p", "work", folder.toString()), path, kind, ignored = false)

  private fun found(folder: Path, path: String, kind: RowKind): OnDisk = (lookAgain(target(folder, path, kind)) as Look.Found).at

  private fun refused(folder: Path, path: String, kind: RowKind): String = (lookAgain(target(folder, path, kind)) as Look.Refused).reason

  private fun into(folder: Path, base: String = ""): Into = (intoAgain(folder, base) as IntoLook.Found).into

  private fun work(dir: Path): Path {
    val folder = Files.createDirectories(dir.toRealPath().resolve("work"))
    Files.createDirectories(folder.resolve("src/deep"))
    Files.writeString(folder.resolve("src/a.kt"), "a")
    Files.writeString(folder.resolve("src/deep/b.kt"), "b")
    return folder
  }

  /** A Trash for tests: what it is given goes into [bin], under a number. */
  private class Bin(private val bin: Path) {
    val given = ArrayList<Path>()
    val trash: (Path) -> Unit = { path ->
      given.add(path)
      Files.move(path, bin.resolve("${given.size}-${path.fileName}"), LinkOption.NOFOLLOW_LINKS)
    }
  }

  private fun unix() = System.getProperty("os.name").let { it.startsWith("Mac") || it.startsWith("Linux") }

  // lookAgain

  @Test
  fun `a row that is still what the menu saw is found, with its real folder and its own name`(@TempDir dir: Path) {
    val folder = work(dir)
    val file = found(folder, "src/a.kt", RowKind.FILE)
    assertEquals(folder, file.root)
    assertEquals(folder.resolve("src"), file.parent)
    assertEquals("a.kt", file.name)
    assertEquals("src/a.kt", file.relative)
    assertEquals(RowKind.FOLDER, found(folder, "src/deep", RowKind.FOLDER).kind)
  }

  @Test
  fun `a row that is gone or is another kind now is refused`(@TempDir dir: Path) {
    val folder = work(dir)
    assertEquals("src/gone.kt: It is gone.", refused(folder, "src/gone.kt", RowKind.FILE))
    assertEquals("src/deep: It is another kind of file now.", refused(folder, "src/deep", RowKind.FILE))
    assertEquals("src/a.kt: It is another kind of file now.", refused(folder, "src/a.kt", RowKind.FOLDER))
    // A file that became a link.
    Files.delete(folder.resolve("src/a.kt"))
    Files.createSymbolicLink(folder.resolve("src/a.kt"), Path.of("deep/b.kt"))
    assertEquals("src/a.kt: It is a link now.", refused(folder, "src/a.kt", RowKind.FILE))
  }

  @Test
  fun `a folder on the way that became a link is refused, in and out of the project`(@TempDir dir: Path) {
    val folder = work(dir)
    val outside = Files.createDirectories(dir.toRealPath().resolve("outside"))
    Files.writeString(outside.resolve("b.kt"), "out")
    Files.move(folder.resolve("src/deep"), folder.resolve("deep2"))
    Files.createSymbolicLink(folder.resolve("src/deep"), Path.of("../deep2"))
    assertEquals("src/deep/b.kt is not inside the folder.", refused(folder, "src/deep/b.kt", RowKind.FILE))
    Files.delete(folder.resolve("src/deep"))
    Files.createSymbolicLink(folder.resolve("src/deep"), outside)
    assertEquals("src/deep/b.kt is not inside the folder.", refused(folder, "src/deep/b.kt", RowKind.FILE))
  }

  @Test
  fun `dots, git and the top row are refused`(@TempDir dir: Path) {
    val folder = work(dir)
    Files.createDirectories(folder.resolve("a/.git"))
    Files.writeString(folder.resolve("a/.git/config"), "c")
    assertEquals("../work/src/a.kt is not inside the folder.", refused(folder, "../work/src/a.kt", RowKind.FILE))
    assertEquals("src/./a.kt is not inside the folder.", refused(folder, "src/./a.kt", RowKind.FILE))
    assertEquals(WHY_GIT, refused(folder, ".git", RowKind.FOLDER))
    assertEquals(WHY_GIT, refused(folder, ".GIT", RowKind.FOLDER))
    assertEquals(WHY_GIT, refused(folder, "a/.git/config", RowKind.FILE))
    assertEquals(WHY_TOP_STAYS, refused(folder, "", RowKind.TOP))
    assertEquals(WHY_TOP_STAYS, refused(folder, "", RowKind.FOLDER))
  }

  @Test
  fun `a link in the last place is found as a link, also one that leads out or nowhere`(@TempDir dir: Path) {
    val folder = work(dir)
    val outside = Files.createDirectories(dir.toRealPath().resolve("outside"))
    Files.createSymbolicLink(folder.resolve("out"), outside)
    Files.createSymbolicLink(folder.resolve("nowhere"), dir.resolve("no/such/file"))
    assertEquals(RowKind.LINK, found(folder, "out", RowKind.LINK).kind)
    assertEquals(folder, found(folder, "out", RowKind.LINK).parent)
    assertEquals(RowKind.LINK, found(folder, "nowhere", RowKind.LINK).kind)
    assertEquals("out: It is a link now.", refused(folder, "out", RowKind.FOLDER))
  }

  @Test
  fun `the folder something goes into is looked at with no link on the way`(@TempDir dir: Path) {
    val folder = work(dir)
    assertEquals(folder, into(folder).folder)
    assertEquals(folder.resolve("src/deep"), into(folder, "src/deep").folder)
    Files.createSymbolicLink(folder.resolve("ln"), folder.resolve("src"))
    assertTrue(intoAgain(folder, "ln") is IntoLook.Refused)
    assertTrue(intoAgain(folder, "src/a.kt") is IntoLook.Refused)
    assertTrue(intoAgain(folder, ".git") is IntoLook.Refused)
    assertTrue(intoAgain(folder, "gone") is IntoLook.Refused)
  }

  // Names

  @Test
  fun `the number goes before the last ending`() {
    assertEquals("plan 2.md", numbered("plan.md", folder = false, 2))
    assertEquals("a.tar 2.gz", numbered("a.tar.gz", folder = false, 2))
    assertEquals(".gitignore 2", numbered(".gitignore", folder = false, 2))
    assertEquals("docs 2", numbered("docs", folder = true, 2))
    assertEquals("my.app 3", numbered("my.app", folder = true, 3))
    assertEquals("Makefile 2", numbered("Makefile", folder = false, 2))
  }

  @Test
  fun `the names to try start with the name, then go on after its own number`() {
    assertEquals(listOf("plan.md", "plan 2.md", "plan 3.md"), namesToTry("plan.md", folder = false).take(3).toList())
    assertEquals(listOf("plan 2.md", "plan 3.md", "plan 4.md"), namesToTry("plan 2.md", folder = false).take(3).toList())
    assertEquals(listOf("docs", "docs 2"), namesToTry("docs", folder = true).take(2).toList())
    // A name of 255 bytes has no room for a number.
    val long = "a".repeat(252) + ".md"
    assertEquals(listOf(long), namesToTry(long, folder = false).toList())
  }

  // Move

  @Test
  fun `a file, a folder and a link are moved`(@TempDir dir: Path) {
    val folder = work(dir)
    val acts = FileActs(trash = { error("no Trash here") })
    Files.createSymbolicLink(folder.resolve("ln"), dir.resolve("nowhere"))
    val file = acts.move(found(folder, "src/a.kt", RowKind.FILE), into(folder), "a2.kt")
    assertEquals(ActEnd(listOf("src/a.kt"), emptyList(), null, "a2.kt"), file)
    assertEquals("a", Files.readString(folder.resolve("a2.kt")))
    assertEquals(null, acts.move(found(folder, "src/deep", RowKind.FOLDER), into(folder), "deep").reason)
    assertEquals("b", Files.readString(folder.resolve("deep/b.kt")))
    assertEquals(null, acts.move(found(folder, "ln", RowKind.LINK), into(folder, "src"), "ln").reason)
    assertTrue(Files.isSymbolicLink(folder.resolve("src/ln")))
  }

  @Test
  fun `a move onto a file that came after the look is refused, and both keep their bytes`(@TempDir dir: Path) {
    val folder = work(dir)
    val from = found(folder, "src/a.kt", RowKind.FILE)
    val to = into(folder)
    val acts = FileActs(trash = { error("no Trash here") }, rename = ExclusiveRename { a, b ->
      Files.writeString(b.folder.resolve(b.name), "came meanwhile")
      ExclusiveRename.System.move(a, b)
    })
    val end = acts.move(from, to, "a.kt")
    assertNotNull(end.reason)
    assertEquals(listOf("src/a.kt"), end.left)
    assertEquals("came meanwhile", Files.readString(folder.resolve("a.kt")))
    assertEquals("a", Files.readString(folder.resolve("src/a.kt")))
  }

  @Test
  fun `a move onto an empty folder is refused`(@TempDir dir: Path) {
    val folder = work(dir)
    Files.createDirectory(folder.resolve("empty"))
    val end = FileActs(trash = { error("no Trash here") }).move(found(folder, "src/a.kt", RowKind.FILE), into(folder), "empty")
    assertNotNull(end.reason)
    assertTrue(Files.isDirectory(folder.resolve("empty")))
    assertEquals("a", Files.readString(folder.resolve("src/a.kt")))
  }

  @Test
  fun `a folder is not moved into itself or below it`(@TempDir dir: Path) {
    val folder = work(dir)
    val acts = FileActs(trash = { error("no Trash here") })
    assertNotNull(acts.move(found(folder, "src", RowKind.FOLDER), into(folder, "src"), "src").reason)
    assertNotNull(acts.move(found(folder, "src", RowKind.FOLDER), into(folder, "src/deep"), "src").reason)
    assertTrue(Files.isDirectory(folder.resolve("src/deep")))
    assertFalse(Files.exists(folder.resolve("src/deep/src"), nofollow))
  }

  @Test
  fun `a repository, or a folder that holds one, is not moved`(@TempDir dir: Path) {
    val folder = work(dir)
    Files.createDirectories(folder.resolve("src/deep/inner/.git"))
    Files.createDirectories(folder.resolve("wt"))
    Files.writeString(folder.resolve("wt/.git"), "gitdir: elsewhere")
    val acts = FileActs(trash = { error("no Trash here") })
    assertNotNull(acts.move(found(folder, "src", RowKind.FOLDER), into(folder), "src2").reason)
    assertNotNull(acts.move(found(folder, "wt", RowKind.FOLDER), into(folder), "wt2").reason)
    assertTrue(Files.isDirectory(folder.resolve("src/deep/inner/.git")))
    assertTrue(Files.exists(folder.resolve("wt/.git")))
  }

  @Test
  fun `a move to another disk is a whole copy, and then the old one goes to the Trash`(@TempDir dir: Path) {
    val folder = work(dir)
    val bin = Bin(Files.createDirectories(dir.resolve("bin")))
    val acts = FileActs(trash = bin.trash, rename = { _, _ -> Moved.OTHER_DISK })
    Files.setPosixFilePermissions(folder.resolve("src/deep/b.kt"), PosixFilePermissions.fromString("rwxr-x---"))
    val end = acts.move(found(folder, "src/deep", RowKind.FOLDER), into(folder), "moved")
    assertNull(end.reason, end.toString())
    assertEquals("b", Files.readString(folder.resolve("moved/b.kt")))
    assertEquals("rwxr-x---", PosixFilePermissions.toString(Files.getPosixFilePermissions(folder.resolve("moved/b.kt"))))
    assertEquals(listOf(folder.resolve("src/deep")), bin.given)
    assertFalse(Files.exists(folder.resolve("src/deep"), nofollow))
  }

  @Test
  fun `a Trash that fails leaves both, and says so`(@TempDir dir: Path) {
    val folder = work(dir)
    val acts = FileActs(trash = { throw IOException("no Trash on this disk") }, rename = { _, _ -> Moved.NOT_HERE })
    val end = acts.move(found(folder, "src/a.kt", RowKind.FILE), into(folder), "a2.kt")
    assertNotNull(end.reason)
    assertEquals(listOf("src/a.kt"), end.left)
    assertEquals("a", Files.readString(folder.resolve("src/a.kt")))
    assertEquals("a", Files.readString(folder.resolve("a2.kt")))
  }

  @Test
  fun `a Trash that says nothing and does nothing leaves both, and says so`(@TempDir dir: Path) {
    val folder = work(dir)
    val acts = FileActs(trash = { }, rename = { _, _ -> Moved.OTHER_DISK })
    val end = acts.move(found(folder, "src/a.kt", RowKind.FILE), into(folder), "a2.kt")
    assertNotNull(end.reason)
    assertEquals(listOf("src/a.kt"), end.left)
    assertEquals("a", Files.readString(folder.resolve("src/a.kt")))
  }

  @Test
  fun `a file that changed while it was copied for a move keeps the old one`(@TempDir dir: Path) {
    val folder = work(dir)
    val bin = Bin(Files.createDirectories(dir.resolve("bin")))
    val acts = FileActs(trash = bin.trash, rename = { _, _ -> Moved.OTHER_DISK }, afterCopy = { file ->
      if (file.fileName.toString() == "b.kt") Files.writeString(file, "changed while it was copied")
    })
    val end = acts.move(found(folder, "src/deep", RowKind.FOLDER), into(folder), "moved")
    assertNotNull(end.reason)
    assertEquals(emptyList<Path>(), bin.given)
    assertEquals("changed while it was copied", Files.readString(folder.resolve("src/deep/b.kt")))
  }

  // Copy

  @Test
  fun `a copy takes the first free name and never writes over`(@TempDir dir: Path) {
    val folder = work(dir)
    val acts = FileActs(trash = { error("no Trash here") })
    val first = acts.copy(folder.resolve("src/a.kt"), RowKind.FILE, into(folder, "src"), namesToTry("a.kt", folder = false))
    assertEquals("src/a 2.kt", first.made)
    val second = acts.copy(folder.resolve("src/a.kt"), RowKind.FILE, into(folder, "src"), namesToTry("a.kt", folder = false))
    assertEquals("src/a 3.kt", second.made)
    assertEquals("a", Files.readString(folder.resolve("src/a 3.kt")))
    assertEquals("a", Files.readString(folder.resolve("src/a.kt")))
  }

  @Test
  fun `a copy with no free name ends with a reason`(@TempDir dir: Path) {
    val folder = work(dir)
    val long = "a".repeat(252) + ".md"
    Files.writeString(folder.resolve(long), "l")
    val end = FileActs(trash = { error("no Trash here") }).copy(folder.resolve(long), RowKind.FILE, into(folder), namesToTry(long, folder = false))
    assertNotNull(end.reason)
    assertNull(end.made)
  }

  @Test
  fun `a copy of a folder copies links as links and never enters them`(@TempDir dir: Path) {
    val folder = work(dir)
    val outside = Files.createDirectories(dir.toRealPath().resolve("outside"))
    Files.writeString(outside.resolve("secret.txt"), "s")
    Files.createSymbolicLink(folder.resolve("src/out"), outside)
    Files.createSymbolicLink(folder.resolve("src/c1"), Path.of("c2"))
    Files.createSymbolicLink(folder.resolve("src/c2"), Path.of("c1"))
    val end = FileActs(trash = { error("no Trash here") }).copy(folder.resolve("src"), RowKind.FOLDER, into(folder), namesToTry("src", folder = true))
    assertNull(end.reason, end.toString())
    assertEquals("src 2", end.made)
    assertTrue(Files.isSymbolicLink(folder.resolve("src 2/out")))
    assertEquals(outside, Files.readSymbolicLink(folder.resolve("src 2/out")))
    assertEquals(Path.of("c2"), Files.readSymbolicLink(folder.resolve("src 2/c1")))
    assertEquals("b", Files.readString(folder.resolve("src 2/deep/b.kt")))
    assertEquals(listOf("secret.txt"), Files.list(outside).use { s -> s.map { it.fileName.toString() }.toList() })
  }

  @Test
  fun `a file that cannot be read and a pipe are left, and named, and the rest is copied`(@TempDir dir: Path) {
    if (!unix()) return
    val folder = work(dir)
    val locked = folder.resolve("src/locked.txt")
    Files.writeString(locked, "l")
    Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("---------"))
    val pipe = folder.resolve("src/pipe")
    assertEquals(0, ProcessBuilder("mkfifo", pipe.toString()).start().waitFor())
    Files.setPosixFilePermissions(folder.resolve("src/a.kt"), PosixFilePermissions.fromString("rwxr-xr-x"))
    try {
      val end = FileActs(trash = { error("no Trash here") }).copy(folder.resolve("src"), RowKind.FOLDER, into(folder), namesToTry("src", folder = true))
      assertEquals(listOf("src/locked.txt", "src/pipe"), end.left.sorted())
      assertNotNull(end.reason)
      assertEquals("b", Files.readString(folder.resolve("src 2/deep/b.kt")))
      assertEquals("rwxr-xr-x", PosixFilePermissions.toString(Files.getPosixFilePermissions(folder.resolve("src 2/a.kt"))))
      assertFalse(Files.exists(folder.resolve("src 2/pipe"), nofollow))
    }
    finally {
      Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rw-------"))
    }
  }

  @Test
  fun `a folder is not copied into itself or below it, also through another case of its name`(@TempDir dir: Path) {
    val folder = work(dir)
    val acts = FileActs(trash = { error("no Trash here") })
    assertNotNull(acts.copy(folder.resolve("src"), RowKind.FOLDER, into(folder, "src"), namesToTry("src", folder = true)).reason)
    assertNotNull(acts.copy(folder.resolve("src"), RowKind.FOLDER, into(folder, "src/deep"), namesToTry("src", folder = true)).reason)
    assertEquals(setOf("a.kt", "deep"), Files.list(folder.resolve("src")).use { s -> s.map { it.fileName.toString() }.toList().toSet() })
    assertEquals(setOf("b.kt"), Files.list(folder.resolve("src/deep")).use { s -> s.map { it.fileName.toString() }.toList().toSet() })
    // The disk is asked first whether it ignores case.
    if (Files.exists(folder.resolve("SRC"))) {
      assertNotNull(acts.copy(folder.resolve("SRC"), RowKind.FOLDER, into(folder, "src/deep"), namesToTry("SRC", folder = true)).reason)
      assertEquals(setOf("b.kt"), Files.list(folder.resolve("src/deep")).use { s -> s.map { it.fileName.toString() }.toList().toSet() })
    }
  }

  @Test
  fun `a copy refuses a source that is another kind than it was`(@TempDir dir: Path) {
    val folder = work(dir)
    val end = FileActs(trash = { error("no Trash here") }).copy(folder.resolve("src"), RowKind.FILE, into(folder), namesToTry("src", folder = false))
    assertNotNull(end.reason)
    assertNull(end.made)
  }

  // Codex on the engine

  @Test
  fun `a folder on the way that becomes a link while it is looked at is refused`(@TempDir dir: Path) {
    val folder = work(dir)
    val outside = Files.createDirectories(dir.toRealPath().resolve("outside/deep"))
    Files.writeString(outside.resolve("b.kt"), "out")
    betweenSteps = { step ->
      if (step == "src") {
        Files.move(folder.resolve("src"), folder.resolve("src-old"))
        Files.createSymbolicLink(folder.resolve("src"), outside.parent)
      }
    }
    try {
      assertTrue(lookAgain(target(folder, "src/deep/b.kt", RowKind.FILE)) is Look.Refused)
    }
    finally {
      betweenSteps = null
    }
    assertEquals("out", Files.readString(outside.resolve("b.kt")))
  }

  @Test
  fun `the folder of a move that became a link to another place after the copy keeps what is there`(@TempDir dir: Path) {
    val folder = work(dir)
    val outside = Files.createDirectories(dir.toRealPath().resolve("outside"))
    Files.writeString(outside.resolve("a.kt"), "not yours")
    val bin = Bin(Files.createDirectories(dir.resolve("bin")))
    val from = found(folder, "src/a.kt", RowKind.FILE)
    val acts = FileActs(trash = bin.trash, rename = { _, _ ->
      Files.move(folder.resolve("src"), folder.resolve("src-old"))
      Files.createSymbolicLink(folder.resolve("src"), outside)
      Moved.OTHER_DISK
    })
    val end = acts.move(from, into(folder), "a2.kt")
    assertNotNull(end.reason)
    assertEquals(emptyList<Path>(), bin.given)
    assertEquals("not yours", Files.readString(outside.resolve("a.kt")))
    assertEquals("a", Files.readString(folder.resolve("src-old/a.kt")))
  }

  @Test
  fun `a file copied early that changes while a later one is copied keeps the old folder`(@TempDir dir: Path) {
    val folder = work(dir)
    Files.writeString(folder.resolve("src/deep/a.kt"), "early")
    Files.writeString(folder.resolve("src/deep/z.kt"), "late")
    val bin = Bin(Files.createDirectories(dir.resolve("bin")))
    val acts = FileActs(trash = bin.trash, rename = { _, _ -> Moved.OTHER_DISK }, afterCopy = { file ->
      if (file.fileName.toString() == "z.kt") Files.writeString(file.resolveSibling("a.kt"), "changed later, and longer")
    })
    val end = acts.move(found(folder, "src/deep", RowKind.FOLDER), into(folder), "moved")
    assertNotNull(end.reason)
    assertEquals(emptyList<Path>(), bin.given)
    assertEquals("changed later, and longer", Files.readString(folder.resolve("src/deep/a.kt")))
  }

  @Test
  fun `a file that changed while it was copied is named in what a copy left`(@TempDir dir: Path) {
    val folder = work(dir)
    val acts = FileActs(trash = { error("no Trash here") }, afterCopy = { file -> if (file.fileName.toString() == "b.kt") Files.writeString(file, "changed meanwhile") })
    val end = acts.copy(folder.resolve("src"), RowKind.FOLDER, into(folder), namesToTry("src", folder = true))
    assertEquals(listOf("src/deep/b.kt"), end.left)
    assertNotNull(end.reason)
  }

  @Test
  fun `a move of a file that another took the place of after the look is refused`(@TempDir dir: Path) {
    val folder = work(dir)
    val from = found(folder, "src/a.kt", RowKind.FILE)
    val seen = Files.readAttributes(folder.resolve("src/a.kt"), java.nio.file.attribute.BasicFileAttributes::class.java, nofollow).fileKey()
    Files.move(folder.resolve("src/a.kt"), folder.resolve("src/old.kt"))
    Files.writeString(folder.resolve("src/a.kt"), "another")
    val end = FileActs(trash = { error("no Trash here") }).move(from, into(folder), "a.kt", seen)
    assertNotNull(end.reason)
    assertEquals("another", Files.readString(folder.resolve("src/a.kt")))
    assertFalse(Files.exists(folder.resolve("a.kt"), nofollow))
  }

  // #26

  @Test
  fun `#26 - a folder of a copy that becomes a link while it is copied is not followed`(@TempDir dir: Path) {
    val folder = work(dir)
    Files.writeString(folder.resolve("src/deep/c.kt"), "c")
    val outside = Files.createDirectories(dir.toRealPath().resolve("outside"))
    Files.writeString(outside.resolve("c.kt"), "out")
    val acts = FileActs(trash = { error("no Trash here") }, afterCopy = { file ->
      if (file.fileName.toString() == "b.kt") {
        // The old folder is kept, not deleted: a new folder could get its number at once.
        Files.move(folder.resolve("src/deep"), folder.resolve("src/deep-old"))
        Files.createSymbolicLink(folder.resolve("src/deep"), outside)
      }
    })
    val end = acts.copy(folder.resolve("src"), RowKind.FOLDER, into(folder), namesToTry("src", folder = true))
    assertEquals("src 2", end.made, end.toString())
    // What is copied of c.kt is the file of the folder that was being copied, never the one the link leads to.
    assertEquals("c", Files.readString(folder.resolve("src 2/deep/c.kt")))
    assertEquals("out", Files.readString(outside.resolve("c.kt")))
  }

  @Test
  fun `#26 - a copy keeps the whole mode of its files and folders`(@TempDir dir: Path) {
    if (!unix()) return
    val folder = work(dir)
    fun mode(path: Path) = (Files.getAttribute(path, "unix:mode", nofollow) as Int) and 0xfff
    fun chmod(mode: String, path: Path) = assertEquals(0, ProcessBuilder("chmod", mode, path.toString()).start().waitFor())
    chmod("1750", folder.resolve("src/deep"))
    chmod("4750", folder.resolve("src/a.kt"))
    chmod("0640", folder.resolve("src/deep/b.kt"))
    val end = FileActs(trash = { error("no Trash here") }).copy(folder.resolve("src"), RowKind.FOLDER, into(folder), namesToTry("src", folder = true))
    assertNull(end.reason, end.toString())
    assertEquals(mode(folder.resolve("src/deep")), mode(folder.resolve("src 2/deep")))
    assertEquals("1750".toInt(8), mode(folder.resolve("src 2/deep")))
    assertEquals("4750".toInt(8), mode(folder.resolve("src 2/a.kt")))
    assertEquals("0640".toInt(8), mode(folder.resolve("src 2/deep/b.kt")))
    // A file copied by itself too.
    val one = FileActs(trash = { error("no Trash here") }).copy(folder.resolve("src/a.kt"), RowKind.FILE, into(folder), namesToTry("a.kt", folder = false))
    assertNull(one.reason, one.toString())
    assertEquals("4750".toInt(8), mode(folder.resolve(one.made!!)))
  }

  @Test
  fun `#26 - a file that takes the name of a copied file before its mode is given keeps its own mode and time`(@TempDir dir: Path) {
    if (!unix()) return
    val folder = work(dir)
    fun mode(path: Path) = (Files.getAttribute(path, "unix:mode", nofollow) as Int) and 0xfff
    assertEquals(0, ProcessBuilder("chmod", "4750", folder.resolve("src/a.kt").toString()).start().waitFor())
    val acts = FileActs(trash = { error("no Trash here") }, afterCopy = { file ->
      if (file.fileName.toString() == "a.kt") {
        // The copy is kept aside, not deleted, so its number is not reused.
        Files.move(folder.resolve("src 2/a.kt"), folder.resolve("src 2/a-copy.kt"))
        Files.writeString(folder.resolve("src 2/a.kt"), "came meanwhile")
        Files.setPosixFilePermissions(folder.resolve("src 2/a.kt"), PosixFilePermissions.fromString("rw-------"))
      }
    })
    val before = Files.getLastModifiedTime(folder.resolve("src/a.kt"))
    acts.copy(folder.resolve("src"), RowKind.FOLDER, into(folder), namesToTry("src", folder = true))
    assertEquals("0600".toInt(8), mode(folder.resolve("src 2/a.kt")))
    assertTrue(Files.getLastModifiedTime(folder.resolve("src 2/a.kt")) != before)
  }
}
