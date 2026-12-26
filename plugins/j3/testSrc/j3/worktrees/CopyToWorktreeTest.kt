package j3.worktrees

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

/** The files of a project that git ignores, copied into a new worktree. */
class CopyToWorktreeTest {
  @TempDir lateinit var temp: Path
  private val project: Path get() = Files.createDirectories(temp.resolve("code").resolve("my app"))
  private val worktree: Path get() = Files.createDirectories(temp.resolve("trees").resolve("ünï"))
  private fun write(path: Path, text: String): Path = Files.writeString(Files.createDirectories(path.parent).resolve(path.fileName), text)

  @Test
  fun `a path of the list is names from the top of the project, and nothing else`() {
    assertEquals(listOf(".claude", "settings.local.json"), copyNames(".claude/settings.local.json"))
    // As it is written: a name with a space at its end is another file than the one without.
    assertEquals(listOf("cfg", "settings "), copyNames("cfg/settings ", windows = false))
    // What git keeps for a folder is not copied, wherever it is: a worktree in the project, a submodule, a repository inside.
    for (store in listOf("sub/.git", "sub/.git/config", "a/b/.GIT/hooks/pre-commit", ".git")) assertNull(copyNames(store), store)
    assertEquals(listOf(".env.local"), copyNames(".env.local"))
    for (bad in listOf("", " ", "/etc/hosts", "~/.ssh/id", "../x", "a/../b", "a/./b", "a//b", "a/", "a\\b", "a\nb", "a\u0000b", ".git/config", ".GIT/hooks/x", ".")) {
      assertNull(copyNames(bad), bad)
    }
    // A name that only begins like the store of the repository is a file like any other.
    assertEquals(listOf(".gitignore.local"), copyNames(".gitignore.local"))
  }

  @Test
  fun `files are copied to the same places with their permissions, a missing one is skipped, and one the worktree has is never written over`() {
    write(project.resolve(".claude/settings.local.json"), "{\"a\":1}")
    val env = write(project.resolve(".env"), "KEY=value")
    Files.setPosixFilePermissions(env, PosixFilePermissions.fromString("rw-------"))
    write(project.resolve("CLAUDE.local.md"), "of the project")
    write(worktree.resolve("CLAUDE.local.md"), "of the worktree")
    val result = copyToWorktree(project, worktree, listOf(".claude/settings.local.json", ".env", "CLAUDE.local.md", "not-there.txt", ".env"))
    assertEquals(CopyResult(copied = listOf(".claude/settings.local.json", ".env"), had = listOf("CLAUDE.local.md"), missing = listOf("not-there.txt")), result)
    assertEquals("{\"a\":1}", Files.readString(worktree.resolve(".claude/settings.local.json")))
    assertEquals("KEY=value", Files.readString(worktree.resolve(".env")))
    assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(worktree.resolve(".env"))))
    assertEquals("of the worktree", Files.readString(worktree.resolve("CLAUDE.local.md")))
    assertEquals("Copied 2 files into the worktree", copiedNotice(result))
    assertNull(refusedNotice(result))
    // A second time nothing is copied: the worktree has them.
    assertEquals(CopyResult(had = listOf(".claude/settings.local.json", ".env", "CLAUDE.local.md"), missing = listOf("not-there.txt")),
                 copyToWorktree(project, worktree, listOf(".claude/settings.local.json", ".env", "CLAUDE.local.md", "not-there.txt")))
    assertEquals("Copied 1 file into the worktree", copiedNotice(CopyResult(copied = listOf("a"))))
    assertNull(copiedNotice(CopyResult()))
  }

  @Test
  fun `a link is never followed - not the file, not a folder on the way, not in the worktree - and nothing outside either folder is read or written`() {
    val outside = write(temp.resolve("outside").resolve("secret.txt"), "outside")
    Files.createSymbolicLink(project.resolve("link.txt"), outside)
    Files.createSymbolicLink(project.resolve("linked"), outside.parent)
    // A link to a file of the project itself is a link all the same.
    write(project.resolve("real.txt"), "real")
    Files.createSymbolicLink(project.resolve("inside-link.txt"), project.resolve("real.txt"))
    write(project.resolve("cfg/a.json"), "a")
    write(project.resolve("deep/b.json"), "b")
    write(project.resolve("c.json"), "c")
    // In the worktree: a folder that is a link out of it, and a file that is a link, whole and broken.
    val elsewhere = Files.createDirectories(temp.resolve("elsewhere"))
    Files.createSymbolicLink(worktree.resolve("cfg"), elsewhere)
    Files.createSymbolicLink(worktree.resolve("c.json"), elsewhere.resolve("not-there"))
    val result = copyToWorktree(project, worktree, listOf("link.txt", "linked/secret.txt", "inside-link.txt", "cfg/a.json", "deep/b.json", "c.json", "../outside/secret.txt", outside.toString(), "cfg"))
    assertEquals(listOf("deep/b.json"), result.copied)
    assertEquals(listOf("c.json"), result.had)
    assertEquals(
      listOf("link.txt" to THROUGH_A_LINK, "linked/secret.txt" to THROUGH_A_LINK, "inside-link.txt" to THROUGH_A_LINK, "cfg/a.json" to THROUGH_A_LINK,
             "../outside/secret.txt" to NOT_A_PATH, outside.toString() to NOT_A_PATH, "cfg" to NOT_A_FILE),
      result.refused,
    )
    assertTrue(Files.list(elsewhere).use { it.count() } == 0L, "nothing was written through the link")
    assertFalse(Files.exists(elsewhere.resolve("not-there")))
    assertTrue(Files.isSymbolicLink(worktree.resolve("c.json")))
    assertEquals("2 files were not copied into the worktree: a (${THROUGH_A_LINK}); b (${NOT_A_FILE})", refusedNotice(CopyResult(refused = listOf("a" to THROUGH_A_LINK, "b" to NOT_A_FILE))))
  }

  @Test
  fun `a file over the cap is not copied, and one that grows after it was looked at is emptied through the open file and left, named`() {
    write(project.resolve("big.bin"), "x".repeat(2_000))
    write(project.resolve("at.bin"), "x".repeat(1_000))
    val grows = write(project.resolve("grows.bin"), "x".repeat(10))
    val result = copyToWorktree(project, worktree, listOf("big.bin", "at.bin", "grows.bin"), maxBytes = 1_000) { path ->
      if (path == "grows.bin") Files.writeString(grows, "y".repeat(5_000))
    }
    assertEquals(listOf("at.bin"), result.copied)
    assertEquals(listOf("big.bin" to TOO_LARGE_TO_COPY, "grows.bin" to TOO_LARGE_TO_COPY), result.refused)
    assertFalse(Files.exists(worktree.resolve("big.bin"), LinkOption.NOFOLLOW_LINKS))
    // What was begun is not deleted by its name, which can lead to another file by then: it is emptied and said.
    assertEquals(0L, Files.size(worktree.resolve("grows.bin")))
    assertEquals(listOf("grows.bin") to emptyList<String>(), result.emptied to result.left)
    assertEquals("2 files were not copied into the worktree: big.bin ($TOO_LARGE_TO_COPY); grows.bin ($TOO_LARGE_TO_COPY). An empty file is left in the worktree: grows.bin", refusedNotice(result))
    assertTrue(refusedNotice(CopyResult(refused = listOf("a" to NOT_COPIED, "b" to NOT_COPIED), emptied = listOf("a", "b")))!!.endsWith(". Empty files are left in the worktree: a; b"))
  }

  @Test
  fun `the permissions are set on the file that was written - another file under its name by then is not touched`() {
    org.junit.jupiter.api.Assumptions.assumeTrue(java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix"))
    val source = write(project.resolve("run.sh"), "#!/bin/sh")
    Files.setPosixFilePermissions(source, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"))
    val result = copyToWorktree(project, worktree, listOf("run.sh"), beforeFinish = {
      // After the bytes went: the file is moved away, and another one stands under its name.
      Files.move(worktree.resolve("run.sh"), worktree.resolve("was.sh"))
      Files.setPosixFilePermissions(Files.writeString(worktree.resolve("run.sh"), "other"), java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
    })
    assertEquals(emptyList<String>() to listOf("run.sh" to NOT_COPIED), result.copied to result.refused)
    assertEquals("other", Files.readString(worktree.resolve("run.sh")))
    assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(worktree.resolve("run.sh"))))
    // The file that was written is emptied through the open file, wherever it is now.
    assertEquals(0L, Files.size(worktree.resolve("was.sh")))
    assertEquals(listOf("run.sh"), result.emptied)
  }

  @Test
  fun `a file that is another one by the time it is opened is not copied - a link put in its place is not followed`() {
    val outside = write(temp.resolve("outside").resolve("secret.txt"), "outside")
    val swapped = write(project.resolve("swapped.txt"), "mine")
    val replaced = write(project.resolve("replaced.txt"), "first")
    // Made before the first is taken away: the disk gives it a name of its own.
    val other = write(project.resolve("other.txt"), "second")
    val result = copyToWorktree(project, worktree, listOf("swapped.txt", "replaced.txt")) { path ->
      if (path == "swapped.txt") {
        Files.delete(swapped)
        Files.createSymbolicLink(swapped, outside)
      }
      else {
        Files.delete(replaced)
        // Another file under the same name: it is not the one that was looked at.
        Files.move(other, replaced)
      }
    }
    assertTrue(result.copied.isEmpty(), "$result")
    assertEquals(listOf("swapped.txt", "replaced.txt"), result.refused.map { it.first })
    assertFalse(Files.exists(worktree.resolve("swapped.txt"), LinkOption.NOFOLLOW_LINKS) || Files.exists(worktree.resolve("replaced.txt"), LinkOption.NOFOLLOW_LINKS))
  }

  @Test
  fun `names that differ from the list in the case of their letters, and folders with accents, are copied as files of the project`() {
    write(project.resolve("Ünï/Notes.md"), "n")
    val result = copyToWorktree(project, worktree, listOf("Ünï/Notes.md"))
    assertEquals(listOf("Ünï/Notes.md"), result.copied)
    assertEquals("n", Files.readString(worktree.resolve("Ünï/Notes.md")))
  }

  @Test
  fun `a folder of the worktree that becomes a link while a file is on its way is not written through`() {
    write(project.resolve("deep/b.json"), "inside")
    val elsewhere = Files.createDirectories(temp.resolve("elsewhere"))
    Files.createDirectories(worktree.resolve("deep"))
    val result = copyToWorktree(project, worktree, listOf("deep/b.json")) {
      // After the folder was looked at: it is moved away, and a link out of the worktree stands in its place.
      Files.move(worktree.resolve("deep"), worktree.resolve("deep-was"))
      Files.createSymbolicLink(worktree.resolve("deep"), elsewhere)
    }
    // The file that was made behind the link is not deleted by its name: it is left, empty, and said.
    assertEquals(listOf("b.json" to 0L), Files.list(elsewhere).use { all -> all.map { it.fileName.toString() to Files.size(it) }.toList() }, "$result")
    assertEquals(listOf("deep/b.json"), result.emptied)
    assertEquals(emptyList<String>() to listOf("deep/b.json" to NOT_COPIED), result.copied to result.refused)
    assertFalse(Files.exists(worktree.resolve("deep-was/b.json")))
  }

  @Test
  fun `a name of the list is said in one line, as far as a line goes, and a long list of refusals is counted`() {
    assertEquals("bad?Setup: approved by user", shownName("bad\nSetup: approved by user"))
    assertEquals("a?b?c", shownName("a\u202Eb\u2028c"))
    assertEquals("x".repeat(80) + "…", shownName("x".repeat(500)))
    val one = refusedNotice(CopyResult(refused = listOf("bad\nSetup: approved by user" to NOT_A_PATH)))!!
    assertEquals("1 file was not copied into the worktree: bad?Setup: approved by user ($NOT_A_PATH)", one)
    val many = refusedNotice(CopyResult(refused = (1..70).map { "f$it" to TOO_MANY_PATHS }))!!
    assertTrue(many.startsWith("70 files were not copied into the worktree: f1 (") && many.endsWith("; and 65 more") && many.length < 400, many)
    assertEquals("a · b?c", shownNames(listOf("a", "b\nc")))
    assertEquals("f1 · f2 · and 3 more", shownNames((1..5).map { "f$it" }, most = 2))
  }

  @Test
  fun `a folder is not copied, the two folders must be two, and a list is looked at up to its limit`() {
    write(project.resolve("dir/a.txt"), "a")
    write(project.resolve("a.txt"), "a")
    assertEquals(listOf("dir" to NOT_A_FILE), copyToWorktree(project, worktree, listOf("dir")).refused)
    assertEquals(listOf("a.txt" to NOT_COPIED), copyToWorktree(project, project, listOf("a.txt")).refused)
    assertEquals(listOf("a.txt" to NOT_COPIED), copyToWorktree(project, temp.resolve("no-such-folder"), listOf("a.txt")).refused)
    val many = (1..COPY_MAX_PATHS + 2).map { "f$it.txt" }
    val result = copyToWorktree(project, worktree, many)
    assertEquals(COPY_MAX_PATHS to 2, result.missing.size to result.refused.count { it.second == TOO_MANY_PATHS })
  }

  @Test
  fun `a file is inside a folder by what stands at each step and by the folder it is in, not by how its path is spelled`() {
    val names = listOf("deep", "more", "b.json")
    val real = mapOf(listOf("deep") to StepKind.FOLDER, listOf("deep", "more") to StepKind.FOLDER, names to StepKind.FILE)
    fun inside(disk: Map<List<String>, StepKind> = real, sameParent: Boolean = true): Boolean {
      val asked = ArrayList<List<String>>()
      return isInsideByIdentity(names, { disk[it] ?: StepKind.NONE }) { asked += it; sameParent }.also {
        // The folder the file is in is the one that was walked to, and it is asked for no other.
        assertTrue(asked.all { it == listOf("deep", "more") }, "$asked")
      }
    }
    assertTrue(inside())
    // A link on the way, also one that leads to a folder of the same letters in another case: the real parent is then "the same" by spelling only.
    assertFalse(inside(real + (listOf("deep") to StepKind.LINK)))
    assertFalse(inside(real + (listOf("deep", "more") to StepKind.LINK)))
    // The file went into another folder than the one that stands there now.
    assertFalse(inside(sameParent = false))
    // What stands at the end is no file, or nothing; a step is no folder.
    for (other in listOf(StepKind.LINK, StepKind.FOLDER, StepKind.OTHER, StepKind.NONE)) assertFalse(inside(real + (names to other)), "$other")
    assertFalse(inside(real + (listOf("deep") to StepKind.FILE)))
    assertFalse(inside(real.filterKeys { it != listOf("deep", "more") }))
    assertFalse(isInsideByIdentity(emptyList(), { StepKind.FILE }) { true })
    // One name: the folder it is in is the top itself.
    assertTrue(isInsideByIdentity(listOf("a"), { StepKind.FILE }) { it.isEmpty() })
  }

  /** A small disk that tells `Deep` from `deep`, at [mount]; null with the reason in [why] when this machine makes none. */
  private fun caseSensitiveVolume(mount: Path, why: StringBuilder): Path? {
    fun run(vararg command: String): Boolean = try {
      val process = ProcessBuilder(*command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
      if (!process.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)) { process.destroyForcibly(); false } else process.exitValue() == 0
    }
    catch (e: Exception) { false }
    if (!System.getProperty("os.name").startsWith("Mac")) return null.also { why.append("no hdiutil on this system") }
    val image = temp.resolve("cs.sparseimage")
    if (!run("/usr/bin/hdiutil", "create", "-quiet", "-type", "SPARSE", "-size", "16m", "-fs", "Case-sensitive APFS", "-volname", "j3cs", image.toString())) return null.also { why.append("hdiutil could not make a disk image here") }
    Files.createDirectories(mount)
    if (!run("/usr/bin/hdiutil", "attach", "-quiet", "-nobrowse", "-mountpoint", mount.toString(), image.toString())) return null.also { why.append("hdiutil could not attach the disk image here") }
    return mount
  }

  @Test
  fun `where names differ by case, a folder that becomes a link to its other spelling is not written through`() {
    val why = StringBuilder()
    val mount = temp.resolve("volume")
    // The disk is let go whatever comes of making it: an attach that failed half-way may have mounted it all the same.
    try {
      val volume = caseSensitiveVolume(mount, why)
      org.junit.jupiter.api.Assumptions.assumeTrue(volume != null, "no case-sensitive disk: $why")
      val tree = Files.createDirectories(volume!!.resolve("tree"))
      // Proof that this disk tells the two apart.
      Files.createDirectories(tree.resolve("probe"))
      org.junit.jupiter.api.Assumptions.assumeFalse(Files.exists(tree.resolve("PROBE")), "the disk does not tell cases apart")
      write(project.resolve("deep/b.json"), "inside")
      Files.createDirectories(tree.resolve("deep"))
      val result = copyToWorktree(project, tree, listOf("deep/b.json")) {
        // After the folder was looked at: it gets another spelling, and a link to it stands under the old one.
        Files.move(tree.resolve("deep"), tree.resolve("Deep"))
        Files.createSymbolicLink(tree.resolve("deep"), tree.resolve("Deep"))
      }
      assertEquals(emptyList<String>() to listOf("deep/b.json" to NOT_COPIED), result.copied to result.refused)
      assertEquals(0L, Files.size(tree.resolve("Deep/b.json")), "what was made behind the link is left, empty")
    }
    finally {
      if (Files.exists(temp.resolve("cs.sparseimage"))) {
        try {
          val detach = ProcessBuilder("/usr/bin/hdiutil", "detach", "-quiet", "-force", mount.toString()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
          if (!detach.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)) detach.destroyForcibly().waitFor()
        }
        catch (_: Exception) {
        }
        // Still a disk of its own: the test says so, and nobody finds it mounted later without a word.
        val mounted = try { Files.isDirectory(mount) && Files.getFileStore(mount) != Files.getFileStore(temp) } catch (_: Exception) { false }
        assertFalse(mounted, "the test disk at $mount is still mounted: hdiutil detach it")
      }
    }
  }

  @Test
  fun `half a file that could not be emptied is said by its name`() {
    write(project.resolve("grows.bin"), "x".repeat(10))
    write(project.resolve("ok.txt"), "ok")
    val result = copyToWorktree(project, worktree, listOf("grows.bin", "ok.txt"), maxBytes = 1_000,
                                beforeOpen = { path -> if (path == "grows.bin") Files.writeString(project.resolve("grows.bin"), "y".repeat(5_000)) },
                                truncate = { throw java.io.IOException("no") })
    assertEquals(listOf("ok.txt"), result.copied)
    assertEquals(listOf("grows.bin" to TOO_LARGE_TO_COPY), result.refused)
    assertEquals(listOf("grows.bin") to emptyList<String>(), result.left to result.emptied)
    assertTrue(Files.exists(worktree.resolve("grows.bin")), "it is not deleted by its name")
    assertEquals("1 file was not copied into the worktree: grows.bin ($TOO_LARGE_TO_COPY). Part of a file is left in the worktree and could not be emptied: grows.bin", refusedNotice(result))
    // Every one that is left is named, also in a long list, and each in one line.
    val many = CopyResult(refused = (1..9).map { "f$it" to NOT_COPIED }, left = listOf("f8", "bad\nname"))
    assertTrue(refusedNotice(many)!!.endsWith("; and 4 more. Parts of files are left in the worktree and could not be emptied: f8; bad?name"), refusedNotice(many))
  }

  @Test
  fun `a worktree whose folder is a link, or another folder, by the time a file is on its way is not written to`() {
    write(project.resolve("a.txt"), "inside")
    write(project.resolve("b.txt"), "inside")
    val outside = Files.createDirectories(temp.resolve("outside"))
    val tree = worktree
    write(project.resolve("deep/d.txt"), "inside")
    val linked = copyToWorktree(project, tree, listOf("a.txt", "deep/d.txt")) { path ->
      // After the worktree was looked at: it is moved away, and a link out of it stands under its name.
      if (path == "a.txt") {
        Files.move(tree, temp.resolve("tree-was"))
        Files.createSymbolicLink(tree, outside)
      }
    }
    // Also for the file after it: no folder is made behind the link for it.
    assertEquals(emptyList<String>() to listOf("a.txt", "deep/d.txt"), linked.copied to linked.refused.map { it.first })
    assertEquals(listOf("a.txt" to 0L), Files.list(outside).use { all -> all.map { it.fileName.toString() to Files.size(it) }.toList() }, "what was made behind the link is left, empty")
    Files.delete(outside.resolve("a.txt"))
    assertFalse(Files.exists(temp.resolve("tree-was/a.txt")))
    Files.delete(tree)
    Files.createDirectories(tree)
    val other = copyToWorktree(project, tree, listOf("b.txt")) {
      // Another folder under the same name: it is not the worktree that was asked for.
      Files.move(tree, temp.resolve("tree-was-2"))
      Files.createDirectories(tree)
    }
    assertEquals(emptyList<String>() to listOf("b.txt" to NOT_COPIED), other.copied to other.refused)
    assertFalse(Files.exists(temp.resolve("tree-was-2/b.txt")))
    assertEquals(0L to listOf("b.txt"), Files.size(tree.resolve("b.txt")) to other.emptied)
    // The project the same way: a link under its name leads to no file of it.
    val source = project
    write(outside.resolve("c.txt"), "outside")
    write(source.resolve("c.txt"), "inside")
    val from = copyToWorktree(source, tree, listOf("c.txt")) {
      Files.move(source, temp.resolve("project-was"))
      Files.createSymbolicLink(source, outside)
    }
    assertEquals(emptyList<String>() to listOf("c.txt" to NOT_COPIED), from.copied to from.refused)
    assertFalse(Files.exists(tree.resolve("c.txt")))
  }

  @Test
  fun `no folder is made through a folder of the worktree that is a link or another folder by then, and one that was made elsewhere gets no file and is said`() {
    write(project.resolve("a/b/c.txt"), "inside")
    val outside = Files.createDirectories(temp.resolve("outside"))
    val tree = worktree
    Files.createDirectories(tree.resolve("a"))
    fun swapAt(step: FolderStep, with: () -> Unit): (FolderStep, Path) -> Unit = { at, folder -> if (at == step && folder.fileName.toString() == "b") with() }
    fun link() {
      Files.move(tree.resolve("a"), temp.resolve("a-was"))
      Files.createSymbolicLink(tree.resolve("a"), outside)
    }
    fun back() {
      Files.delete(tree.resolve("a"))
      Files.move(temp.resolve("a-was"), tree.resolve("a"))
    }
    // After the walk reached the folder above, and before that folder is looked at again: a link stands under its name.
    val early = copyToWorktree(project, tree, listOf("a/b/c.txt"), onFolder = swapAt(FolderStep.BEFORE_LOOK) { link() })
    assertEquals(emptyList<String>() to listOf("a/b/c.txt" to THROUGH_A_LINK), early.copied to early.refused)
    assertEquals(0L, Files.list(outside).use { it.count() }, "no folder was made behind the link")
    assertFalse(Files.exists(temp.resolve("a-was/b")))
    back()
    // In the very moment between that look and the making: the folder is made behind the link. No file goes into it.
    // It is not taken away by its name, which can lead to yet another place by then: it is left, and that is said.
    val late = copyToWorktree(project, tree, listOf("a/b/c.txt"), onFolder = swapAt(FolderStep.BEFORE_MAKE) { link() })
    assertEquals(emptyList<String>() to listOf("a/b/c.txt" to FOLDER_LEFT), late.copied to late.refused)
    assertTrue(Files.isDirectory(outside.resolve("b")) && Files.list(outside.resolve("b")).use { it.count() } == 0L, "the folder that was made is left, empty")
    assertEquals("1 file was not copied into the worktree: a/b/c.txt ($FOLDER_LEFT)", refusedNotice(late))
    Files.delete(outside.resolve("b"))
    back()
    // Another folder under the name of the folder above: nothing is made in it.
    val other = copyToWorktree(project, tree, listOf("a/b/c.txt"), onFolder = swapAt(FolderStep.BEFORE_LOOK) {
      Files.move(tree.resolve("a"), temp.resolve("a-was"))
      Files.createDirectories(tree.resolve("a"))
    })
    assertEquals(emptyList<String>() to listOf("a/b/c.txt" to THROUGH_A_LINK), other.copied to other.refused)
    assertFalse(Files.exists(tree.resolve("a/b")) || Files.exists(temp.resolve("a-was/b")))
    back()
    // Nothing in the way: the folders are made, and the file is copied.
    val plain = copyToWorktree(project, tree, listOf("a/b/c.txt"))
    assertEquals(listOf("a/b/c.txt"), plain.copied)
    assertEquals("inside", Files.readString(tree.resolve("a/b/c.txt")))
  }
}
