package j3.checkpoints

import j3.worktrees.git
import j3.worktrees.gitRepo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists

/** Putting a thread's folder back to a snapshot. Every repository here is a temporary one. */
@OptIn(ExperimentalPathApi::class)
class CheckpointsRestoreTest {
  private val id = "0b7f0c7e-thread"

  /** A repository with staged and unstaged edits, a new file with a space and one with a line break in its name, a link, a program, and ignored files. */
  private fun repo(home: Path): Path {
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    Files.writeString(repo.resolve(".gitignore"), "build/\n.env\n")
    Files.writeString(repo.resolve("tracked.txt"), "committed\n")
    Files.createDirectories(repo.resolve("src/deep"))
    Files.writeString(repo.resolve("src/deep/a.txt"), "a\n")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "second")
    Files.writeString(repo.resolve("tracked.txt"), "staged\n")
    git(repo, "add", "tracked.txt")
    Files.writeString(repo.resolve("tracked.txt"), "staged, then edited\n")
    Files.writeString(repo.resolve("new file.txt"), "untracked\n")
    Files.writeString(repo.resolve("two\nlines.txt"), "odd name\n")
    Files.createSymbolicLink(repo.resolve("link"), Path.of("README.md"))
    Files.writeString(repo.resolve("run.sh"), "#!/bin/sh\n")
    Files.setPosixFilePermissions(repo.resolve("run.sh"), PosixFilePermissions.fromString("rwxr-xr-x"))
    Files.createDirectories(repo.resolve("build"))
    Files.writeString(repo.resolve("build/out.bin"), "ignored\n")
    Files.writeString(repo.resolve(".env"), "SECRET=1\n")
    return repo
  }

  /** Every file and link of the folder outside `.git`, with what it holds: `x` marks a program, `->` a link. */
  private fun files(repo: Path): Map<String, String> = Files.walk(repo).use { all ->
    all.filter { it != repo && !repo.relativize(it).startsWith(".git") && !Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }.toList().associate { file ->
      repo.relativize(file).toString() to when {
        Files.isSymbolicLink(file) -> "-> ${Files.readSymbolicLink(file)}"
        else -> (if (Files.isExecutable(file)) "x " else "") + Files.readString(file)
      }
    }
  }

  @Test
  fun `a restore brings back every file the snapshot has and leaves what git ignores alone`() = checkpointTest { home ->
    val repo = repo(home)
    val checkpoints = Checkpoints(id, repo)
    val view = userView(repo)
    val then = files(repo)
    val target = checkpoints.snapshot("before turn 1")!!
    // What an agent may do in a turn: edit, delete, add, and change what is ignored.
    Files.writeString(repo.resolve("tracked.txt"), "rewritten\n")
    Files.delete(repo.resolve("new file.txt"))
    Files.delete(repo.resolve("two\nlines.txt"))
    repo.resolve("src").deleteRecursively()
    Files.createDirectories(repo.resolve("made/by/agent"))
    Files.writeString(repo.resolve("made/by/agent/x.txt"), "new\n")
    Files.writeString(repo.resolve("build/out.bin"), "rebuilt\n")
    Files.writeString(repo.resolve(".env"), "SECRET=2\n")
    Files.setPosixFilePermissions(repo.resolve("run.sh"), PosixFilePermissions.fromString("rw-r--r--"))
    Files.delete(repo.resolve("link"))
    Files.writeString(repo.resolve("link"), "a file now\n")
    val result = checkpoints.restore(target)!!
    assertEquals(then + mapOf("build/out.bin" to "rebuilt\n", ".env" to "SECRET=2\n"), files(repo))
    assertFalse(repo.resolve("made").exists(), "a folder left empty goes with its files")
    assertEquals(6, result.restored)
    assertEquals(1, result.deleted)
    assertTrue(result.skipped.isEmpty())
    assertNull(result.problem)
    // The index, the branch and the stash are as they were, so git says of the folder what it said before the turn.
    assertEquals(view, userView(repo))
    assertEquals("before restore", result.safety.label)
    assertEquals(listOf(target, result.safety), checkpoints.list())
  }

  @Test
  fun `restoring the snapshot taken before a restore undoes it`() = checkpointTest { home ->
    val repo = repo(home)
    val checkpoints = Checkpoints(id, repo)
    val target = checkpoints.snapshot("before turn 1")!!
    Files.writeString(repo.resolve("tracked.txt"), "rewritten\n")
    Files.delete(repo.resolve("new file.txt"))
    Files.writeString(repo.resolve("made.txt"), "new\n")
    val left = files(repo)
    val result = checkpoints.restore(target)!!
    assertFalse(repo.resolve("made.txt").exists())
    checkpoints.restore(result.safety)
    assertEquals(left, files(repo))
  }

  @Test
  fun `a file that became a folder, and a folder that became a file, go back`() = checkpointTest { home ->
    val repo = repo(home)
    val checkpoints = Checkpoints(id, repo)
    val then = files(repo)
    val target = checkpoints.snapshot("before turn 1")!!
    Files.delete(repo.resolve("tracked.txt"))
    Files.createDirectories(repo.resolve("tracked.txt/inner"))
    Files.writeString(repo.resolve("tracked.txt/inner/x"), "x\n")
    repo.resolve("src").deleteRecursively()
    Files.writeString(repo.resolve("src"), "a file now\n")
    val result = checkpoints.restore(target)!!
    assertEquals(then, files(repo))
    assertTrue(result.skipped.isEmpty())
  }

  @Test
  fun `links are put back as links and never written through`() = checkpointTest { home ->
    val repo = repo(home)
    val outside = Files.createDirectories(home.toRealPath().resolve("outside"))
    Files.writeString(outside.resolve("tracked.txt"), "not the thread's\n")
    Files.writeString(outside.resolve("a.txt"), "not the thread's\n")
    val checkpoints = Checkpoints(id, repo)
    val then = files(repo)
    val target = checkpoints.snapshot("before turn 1")!!
    // A file replaced by a link to a file outside, and a folder replaced by a link to a folder outside.
    Files.delete(repo.resolve("tracked.txt"))
    Files.createSymbolicLink(repo.resolve("tracked.txt"), outside.resolve("tracked.txt"))
    repo.resolve("src/deep").deleteRecursively()
    Files.createSymbolicLink(repo.resolve("src/deep"), outside)
    checkpoints.restore(target)!!
    assertEquals(then, files(repo))
    assertFalse(Files.isSymbolicLink(repo.resolve("src/deep")))
    assertEquals("not the thread's\n", Files.readString(outside.resolve("tracked.txt")))
    assertEquals("not the thread's\n", Files.readString(outside.resolve("a.txt")))
    assertEquals(setOf("tracked.txt", "a.txt"), Files.list(outside).use { all -> all.map { it.fileName.toString() }.toList().toSet() })
  }

  @Test
  fun `a folder that becomes a link while the files are put back is not written through or deleted in`() = checkpointTest { home ->
    val repo = repo(home)
    val outside = Files.createDirectories(home.toRealPath().resolve("outside"))
    Files.writeString(outside.resolve("a.txt"), "not the thread's\n")
    Files.writeString(outside.resolve("b.txt"), "not the thread's\n")
    val checkpoints = Checkpoints(id, repo)
    val target = checkpoints.snapshot("before turn 1")!!
    // One file to write back and one to delete, in the same folder.
    Files.writeString(repo.resolve("src/deep/a.txt"), "rewritten\n")
    Files.writeString(repo.resolve("src/deep/b.txt"), "made by the agent\n")
    val aside = home.toRealPath().resolve("aside")
    var swapped = false
    // In the moment after j3 looked at the path: the folder is moved away and a link to another place lies there.
    checkpoints.beforeChange = {
      if (!swapped) {
        swapped = true
        Files.move(repo.resolve("src/deep"), aside)
        Files.createSymbolicLink(repo.resolve("src/deep"), outside)
      }
    }
    val result = checkpoints.restore(target)!!
    assertTrue(swapped)
    assertEquals("not the thread's\n", Files.readString(outside.resolve("a.txt")))
    assertEquals("not the thread's\n", Files.readString(outside.resolve("b.txt")))
    assertEquals(setOf("a.txt", "b.txt"), Files.list(outside).use { all -> all.map { it.fileName.toString() }.toList().toSet() })
    // The restore says that it did not do everything.
    assertTrue(result.problem != null || result.skipped.isNotEmpty(), "nothing was said about the files that were not put back")
  }

  /** The names of what lies in [folder]. */
  private fun names(folder: Path): Set<String> = Files.list(folder).use { all -> HashSet(all.map { it.fileName.toString() }.toList()) }

  @Test
  fun `a work folder that becomes a link while the files are put back is not acted in`() = checkpointTest { home ->
    val repo = repo(home)
    val outside = Files.createDirectories(home.toRealPath().resolve("outside"))
    Files.writeString(outside.resolve("tracked.txt"), "not the thread's\n")
    Files.writeString(outside.resolve("made.txt"), "not the thread's\n")
    val checkpoints = Checkpoints(id, repo)
    val target = checkpoints.snapshot("before turn 1")!!
    // One file to write back and one to delete, at the top of the folder.
    Files.writeString(repo.resolve("tracked.txt"), "rewritten\n")
    Files.writeString(repo.resolve("made.txt"), "made by the agent\n")
    val aside = home.toRealPath().resolve("aside")
    var swapped = false
    checkpoints.beforeChange = {
      if (!swapped) {
        swapped = true
        Files.move(repo, aside)
        Files.createSymbolicLink(repo, outside)
      }
    }
    val result = checkpoints.restore(target)!!
    assertTrue(swapped)
    assertEquals("not the thread's\n", Files.readString(outside.resolve("tracked.txt")))
    assertEquals(setOf("tracked.txt", "made.txt"), names(outside))
    // git no longer finds the repository at the path: the restore says that it did not do everything.
    assertTrue(result.problem != null || result.skipped.isNotEmpty(), "nothing was said about the files that were not put back")
  }

  @Test
  fun `a work folder that is another folder by the time the files are put back is refused before any change`() = checkpointTest { home ->
    val repo = repo(home)
    val checkpoints = Checkpoints(id, repo)
    val target = checkpoints.snapshot("before turn 1")!!
    Files.writeString(repo.resolve("tracked.txt"), "rewritten\n")
    Files.writeString(repo.resolve("made.txt"), "made by the agent\n")
    val real = home.toRealPath()
    val copy = real.resolve("copy")
    val aside = real.resolve("aside")
    // After the snapshot of the folder as it is: the path names a copy of the repository, snapshots and all.
    val result = checkpoints.restore(target) {
      check(ProcessBuilder("cp", "-R", repo.toString(), copy.toString()).start().waitFor() == 0)
      Files.move(repo, aside)
      Files.createSymbolicLink(repo, copy)
    }!!
    for (folder in listOf(copy, aside)) {
      assertEquals("rewritten\n", Files.readString(folder.resolve("tracked.txt")), "$folder")
      assertEquals("made by the agent\n", Files.readString(folder.resolve("made.txt")), "$folder")
    }
    assertEquals(0, result.restored + result.deleted)
    assertTrue(result.problem != null)
  }

  /** A snapshot with a file in `src/deep` and a link in `src/links`, then both folders deleted while `src` stays. */
  private fun folderAndLinkToMake(repo: Path, checkpoints: Checkpoints): Checkpoint {
    Files.createDirectories(repo.resolve("src/links"))
    Files.createSymbolicLink(repo.resolve("src/links/ln"), Path.of("../deep/a.txt"))
    val target = checkpoints.snapshot("before turn 1")!!
    repo.resolve("src/deep").deleteRecursively()
    Files.delete(repo.resolve("src/links/ln"))
    return target
  }

  @Test
  fun `a folder is made in the opened folder, not where its path leads by then`() = checkpointTest { home ->
    val repo = repo(home)
    val outside = Files.createDirectories(home.toRealPath().resolve("outside"))
    val checkpoints = Checkpoints(id, repo)
    // The way of a system without the calls: the folder that is open is where the new one is moved to.
    checkpoints.onlyJdk = true
    val target = folderAndLinkToMake(repo, checkpoints)
    val aside = home.toRealPath().resolve("aside")
    var swapped = false
    // In the moment before the folder is made: the folder it goes into is moved away and a link to another place lies there.
    checkpoints.beforeMake = {
      if (!swapped) {
        swapped = true
        Files.move(repo.resolve("src"), aside)
        Files.createSymbolicLink(repo.resolve("src"), outside)
      }
    }
    checkpoints.restore(target)
    assertTrue(swapped)
    assertEquals(emptySet<String>(), names(outside))
    assertEquals("a\n", Files.readString(aside.resolve("deep/a.txt")))
  }

  @Test
  fun `a link is made in the opened folder, not where its path leads by then`() = checkpointTest { home ->
    val repo = repo(home)
    val outside = Files.createDirectories(home.toRealPath().resolve("outside"))
    val checkpoints = Checkpoints(id, repo)
    // The way of a system without the calls: the folder that is open is where the new one is moved to.
    checkpoints.onlyJdk = true
    Files.createDirectories(repo.resolve("src/links"))
    Files.createSymbolicLink(repo.resolve("src/links/ln"), Path.of("../deep/a.txt"))
    val target = checkpoints.snapshot("before turn 1")!!
    Files.delete(repo.resolve("src/links/ln"))
    val aside = home.toRealPath().resolve("aside")
    var swapped = false
    checkpoints.beforeMake = {
      if (!swapped) {
        swapped = true
        Files.move(repo.resolve("src/links"), aside)
        Files.createSymbolicLink(repo.resolve("src/links"), outside)
      }
    }
    checkpoints.restore(target)
    assertTrue(swapped)
    assertEquals(emptySet<String>(), names(outside))
    assertEquals("../deep/a.txt", Files.readSymbolicLink(aside.resolve("ln")).toString())
  }

  @Test
  fun `with the folder on another volume, a folder is not made where the path leads elsewhere`() = checkpointTest { home ->
    val repo = repo(home)
    val outside = Files.createDirectories(home.toRealPath().resolve("outside"))
    val checkpoints = Checkpoints(id, repo)
    checkpoints.onlyJdk = true
    checkpoints.otherVolume = true
    val target = folderAndLinkToMake(repo, checkpoints)
    val aside = home.toRealPath().resolve("aside")
    var swapped = false
    checkpoints.beforeMake = {
      if (!swapped) {
        swapped = true
        Files.move(repo.resolve("src"), aside)
        Files.createSymbolicLink(repo.resolve("src"), outside)
      }
    }
    val result = checkpoints.restore(target)!!
    assertTrue(swapped)
    assertEquals(emptySet<String>(), names(outside))
    assertTrue(result.problem != null)
  }

  @Test
  fun `with the folder on another volume, folders and links are still put back`() = checkpointTest { home ->
    val repo = repo(home)
    val checkpoints = Checkpoints(id, repo)
    checkpoints.onlyJdk = true
    checkpoints.otherVolume = true
    val then = files(repo) + ("src/links/ln" to "-> ../deep/a.txt")
    val target = folderAndLinkToMake(repo, checkpoints)
    val result = checkpoints.restore(target)!!
    assertNull(result.problem)
    assertEquals(then, files(repo))
  }

  @Test
  fun `a folder that is given to a link before the system opens it is not gone through`() = checkpointTest { home ->
    val repo = repo(home)
    val outside = Files.createDirectories(home.toRealPath().resolve("outside"))
    val checkpoints = Checkpoints(id, repo)
    val target = folderAndLinkToMake(repo, checkpoints)
    val aside = home.toRealPath().resolve("aside")
    var swapped = false
    checkpoints.beforeMake = {
      if (!swapped) {
        swapped = true
        Files.move(repo.resolve("src"), aside)
        Files.createSymbolicLink(repo.resolve("src"), outside)
      }
    }
    val result = checkpoints.restore(target)!!
    assertTrue(swapped)
    assertEquals(emptySet<String>(), names(outside))
    assertTrue(result.problem != null)
  }

  @Test
  fun `where the system's calls should be there and cannot be loaded, a restore changes nothing`() = checkpointTest { home ->
    val os = System.getProperty("os.name")
    if (!os.startsWith("Mac") && !os.startsWith("Linux")) return@checkpointTest
    val repo = repo(home)
    val checkpoints = Checkpoints(id, repo)
    val target = folderAndLinkToMake(repo, checkpoints)
    val before = files(repo)
    NativeFolders.notLoaded = true
    try {
      val result = checkpoints.restore(target)!!
      assertTrue(result.problem != null)
      assertEquals(0, result.restored)
      assertEquals(before, files(repo))
    }
    finally {
      NativeFolders.notLoaded = false
    }
  }

  @Test
  fun `folders and links with letters outside ASCII are put back under the names the snapshot has`() = checkpointTest { home ->
    val repo = repo(home)
    val checkpoints = Checkpoints(id, repo)
    Files.createDirectories(repo.resolve("días/größe"))
    Files.writeString(repo.resolve("días/größe/ñ.txt"), "x\n")
    Files.createSymbolicLink(repo.resolve("días/größe/señal"), Path.of("ñ.txt"))
    val then = files(repo)
    val target = checkpoints.snapshot("before turn 1")!!
    repo.resolve("días").deleteRecursively()
    val result = checkpoints.restore(target)!!
    assertNull(result.problem)
    assertEquals(then, files(repo))
    // The names are the ones the JDK gives a folder it makes itself: git sees nothing changed.
    assertEquals(emptyList<String>(), checkpoints.changedPaths(target, checkpoints.snapshot("again")!!))
  }

  @Test
  fun `this system makes folders and links through the folder it holds open`() {
    val os = System.getProperty("os.name")
    if (os.startsWith("Mac") || os.startsWith("Linux")) assertTrue(NativeFolders.supported)
  }

  @Test
  fun `without the system's own calls, folders and links are still put back, and not where a path leads by then`() = checkpointTest { home ->
    val repo = repo(home)
    val outside = Files.createDirectories(home.toRealPath().resolve("outside"))
    val checkpoints = Checkpoints(id, repo)
    checkpoints.onlyJdk = true
    val then = files(repo) + ("src/links/ln" to "-> ../deep/a.txt")
    val target = folderAndLinkToMake(repo, checkpoints)
    assertNull(checkpoints.restore(target)!!.problem)
    assertEquals(then, files(repo))
    // Again, and the folder that the new folder goes into is given to a link before the folder is made.
    Files.delete(repo.resolve("src/links/ln"))
    Files.delete(repo.resolve("src/links"))
    val aside = home.toRealPath().resolve("aside")
    var swapped = false
    checkpoints.beforeMake = {
      if (!swapped) {
        swapped = true
        Files.move(repo.resolve("src"), aside)
        Files.createSymbolicLink(repo.resolve("src"), outside)
      }
    }
    checkpoints.restore(target)
    assertTrue(swapped)
    assertEquals(emptySet<String>(), names(outside))
  }

  @Test
  fun `a folder whose place is given to a link at the last moment is made in the folder, on either volume`() {
    for (other in listOf(false, true)) checkpointTest { home ->
      val repo = repo(home)
      val outside = Files.createDirectories(home.toRealPath().resolve("outside"))
      val checkpoints = Checkpoints(id, repo)
      checkpoints.otherVolume = other
      val target = folderAndLinkToMake(repo, checkpoints)
      val aside = home.toRealPath().resolve("aside")
      var swapped = false
      // After every check, just before the folder is made: the folder it goes into is moved away, and a link to another place lies there.
      checkpoints.lastMoment = {
        if (!swapped) {
          swapped = true
          Files.move(repo.resolve("src"), aside)
          Files.createSymbolicLink(repo.resolve("src"), outside)
        }
      }
      checkpoints.restore(target)
      assertTrue(swapped)
      assertEquals(emptySet<String>(), names(outside), "other volume: $other")
      // Made in the folder that was open, which lies elsewhere by now.
      assertTrue(Files.isDirectory(aside.resolve("deep"), LinkOption.NOFOLLOW_LINKS))
    }
  }

  @Test
  fun `a link whose place is given to a link at the last moment is made in the folder, on either volume`() {
    for (other in listOf(false, true)) checkpointTest { home ->
      val repo = repo(home)
      val outside = Files.createDirectories(home.toRealPath().resolve("outside"))
      val checkpoints = Checkpoints(id, repo)
      checkpoints.otherVolume = other
      Files.createDirectories(repo.resolve("src/links"))
      Files.createSymbolicLink(repo.resolve("src/links/ln"), Path.of("../deep/a.txt"))
      val target = checkpoints.snapshot("before turn 1")!!
      Files.delete(repo.resolve("src/links/ln"))
      val aside = home.toRealPath().resolve("aside")
      var swapped = false
      checkpoints.lastMoment = {
        if (!swapped) {
          swapped = true
          Files.move(repo.resolve("src/links"), aside)
          Files.createSymbolicLink(repo.resolve("src/links"), outside)
        }
      }
      checkpoints.restore(target)
      assertTrue(swapped)
      assertEquals(emptySet<String>(), names(outside), "other volume: $other")
      assertEquals("../deep/a.txt", Files.readSymbolicLink(aside.resolve("ln")).toString())
    }
  }

  @Test
  fun `a file that comes to lie where a link or a folder is made at the last moment is not replaced`() {
    for (other in listOf(false, true)) checkpointTest { home ->
      val repo = repo(home)
      val checkpoints = Checkpoints(id, repo)
      checkpoints.otherVolume = other
      Files.createDirectories(repo.resolve("src/links"))
      Files.createSymbolicLink(repo.resolve("src/links/ln"), Path.of("../deep/a.txt"))
      val target = checkpoints.snapshot("before turn 1")!!
      // The link is taken away, and its folder with it: the restore makes the folder, then the link.
      Files.delete(repo.resolve("src/links/ln"))
      var appeared = false
      checkpoints.lastMoment = {
        if (Files.isDirectory(repo.resolve("src/links")) && !appeared) {
          appeared = true
          Files.writeString(repo.resolve("src/links/ln"), "the user's own\n")
        }
      }
      val result = checkpoints.restore(target)!!
      assertTrue(appeared)
      assertEquals("the user's own\n", Files.readString(repo.resolve("src/links/ln")), "other volume: $other")
      assertTrue(!Files.isSymbolicLink(repo.resolve("src/links/ln")))
      assertTrue(result.problem != null)
      // The same for a folder.
      Files.delete(repo.resolve("src/links/ln"))
      Files.delete(repo.resolve("src/links"))
      appeared = false
      checkpoints.lastMoment = {
        if (!appeared) {
          appeared = true
          Files.writeString(repo.resolve("src/links"), "a file of the user's\n")
        }
      }
      assertTrue(checkpoints.restore(target)!!.problem != null)
      assertTrue(appeared)
      assertEquals("a file of the user's\n", Files.readString(repo.resolve("src/links")), "other volume: $other")
    }
  }

  @Test
  fun `a file git ignores that lies where a snapshot's file goes is kept, and the restore says so`() = checkpointTest { home ->
    val repo = repo(home)
    val checkpoints = Checkpoints(id, repo)
    Files.writeString(repo.resolve("notes.log"), "as snapshotted\n")
    Files.createDirectories(repo.resolve("cache"))
    Files.writeString(repo.resolve("cache/kept.txt"), "as snapshotted\n")
    val target = checkpoints.snapshot("before turn 1")!!
    // Ignored from here on, without a change to a file of the folder: the snapshot no longer knows these files.
    Files.writeString(repo.resolve(".git/info/exclude"), "*.log\ncache\n")
    Files.writeString(repo.resolve("notes.log"), "the user's own now\n")
    repo.resolve("cache").deleteRecursively()
    Files.writeString(repo.resolve("cache"), "an ignored file where a folder was\n")
    Files.writeString(repo.resolve("tracked.txt"), "rewritten\n")
    val result = checkpoints.restore(target)!!
    assertEquals("the user's own now\n", Files.readString(repo.resolve("notes.log")))
    assertEquals("an ignored file where a folder was\n", Files.readString(repo.resolve("cache")))
    assertEquals("staged, then edited\n", Files.readString(repo.resolve("tracked.txt")))
    assertEquals(listOf("cache/kept.txt", "notes.log"), result.skipped.sorted())
    assertEquals(1, result.restored)
  }

  @Test
  fun `a restore starts no program the repository names and puts back the bytes that were on disk`() = checkpointTest { home ->
    val repo = repo(home)
    val real = home.toRealPath()
    val trap = real.resolve("trap.sh")
    val ran = real.resolve("ran")
    Files.writeString(trap, "#!/bin/sh\necho \"$1\" >> '$ran'\ncat\n")
    Files.setPosixFilePermissions(trap, PosixFilePermissions.fromString("rwxr-xr-x"))
    val hooks = Files.createDirectories(real.resolve("hooks"))
    for (hook in listOf("post-checkout", "reference-transaction", "post-index-change")) {
      Files.writeString(hooks.resolve(hook), "#!/bin/sh\necho $hook >> '$ran'\n")
      Files.setPosixFilePermissions(hooks.resolve(hook), PosixFilePermissions.fromString("rwxr-xr-x"))
    }
    git(repo, "config", "core.hooksPath", hooks.toString())
    git(repo, "config", "filter.big.clean", "$trap clean")
    git(repo, "config", "filter.big.smudge", "$trap smudge")
    git(repo, "config", "filter.big.process", "$trap process")
    git(repo, "config", "filter.big.required", "true")
    Files.writeString(repo.resolve(".gitattributes"), "*.big filter=big\n")
    Files.writeString(repo.resolve("data.big"), "the bytes on disk\n")
    val checkpoints = Checkpoints(id, repo)
    val target = checkpoints.snapshot("before turn 1")!!
    Files.writeString(repo.resolve("data.big"), "changed\n")
    checkpoints.restore(target)!!
    assertEquals("the bytes on disk\n", Files.readString(repo.resolve("data.big")))
    assertFalse(ran.exists(), "a program of the repository's ran: " + (if (ran.exists()) Files.readString(ran) else ""))
  }

  @Test
  fun `a snapshot that is not the thread's is not restored`() = checkpointTest { home ->
    val repo = repo(home)
    val other = Checkpoints("another-thread", repo).snapshot("before turn 1")!!
    Files.writeString(repo.resolve("tracked.txt"), "rewritten\n")
    val checkpoints = Checkpoints(id, repo)
    val head = Checkpoint(0, git(repo, "rev-parse", "HEAD"), "not a snapshot", 0)
    assertNull(checkpoints.restore(other))
    assertNull(checkpoints.restore(head))
    assertEquals("rewritten\n", Files.readString(repo.resolve("tracked.txt")))
    assertTrue(checkpoints.list().isEmpty())
  }

  @Test
  fun `the folder is snapshotted before the first file is written, so a restore that is cut off can be undone`() = checkpointTest { home ->
    val repo = repo(home)
    val checkpoints = Checkpoints(id, repo)
    val target = checkpoints.snapshot("before turn 1")!!
    Files.writeString(repo.resolve("tracked.txt"), "rewritten\n")
    val left = files(repo)
    var safety: Checkpoint? = null
    assertThrows(IllegalStateException::class.java) {
      checkpoints.restore(target) {
        safety = it
        // Nothing is written yet when the snapshot of what is being left exists.
        assertEquals(left, files(repo))
        error("cut off")
      }
    }
    assertEquals(left, files(repo))
    assertEquals(listOf(target, safety), checkpoints.list())
    assertEquals("rewritten", git(repo, "cat-file", "blob", "${safety!!.commit}:tracked.txt"))
  }

  @Test
  fun `a repository inside the folder is left as it is`() = checkpointTest { home ->
    val repo = repo(home)
    val nested = gitRepo(repo.resolve("vendor/lib"))
    val checkpoints = Checkpoints(id, repo)
    val target = checkpoints.snapshot("before turn 1")!!
    Files.writeString(nested.resolve("README.md"), "changed and committed\n")
    git(nested, "commit", "-q", "-am", "more")
    Files.writeString(repo.resolve("tracked.txt"), "rewritten\n")
    val result = checkpoints.restore(target)!!
    assertEquals("changed and committed\n", Files.readString(nested.resolve("README.md")))
    assertTrue(nested.resolve(".git").exists())
    assertEquals("staged, then edited\n", Files.readString(repo.resolve("tracked.txt")))
    // The repository inside is in neither snapshot: there is nothing to say about it.
    assertTrue(result.skipped.isEmpty(), result.skipped.toString())
    assertNull(result.problem)
  }

  @Test
  fun `a restore puts back the bytes that were on disk, whatever the attributes say`() = checkpointTest { home ->
    val repo = repo(home)
    Files.writeString(repo.resolve(".gitattributes"), "*.crlf text eol=crlf\n*.lf text eol=lf\n*.w16 text working-tree-encoding=UTF-16\n*.id ident\n")
    val files = mapOf(
      "a.crlf" to "one\ntwo\r\n".toByteArray(), "b.lf" to "one\r\ntwo\n".toByteArray(),
      "c.w16" to "text in two bytes each\n".toByteArray(Charsets.UTF_16), "d.id" to "\$Id\$ and \$Id: 0123 \$\n".toByteArray(),
    )
    for ((name, bytes) in files) Files.write(repo.resolve(name), bytes)
    val checkpoints = Checkpoints(id, repo)
    val target = checkpoints.snapshot("before turn 1")!!
    for (name in files.keys) Files.writeString(repo.resolve(name), "rewritten\n")
    val result = checkpoints.restore(target)!!
    assertNull(result.problem)
    assertEquals(4, result.restored)
    for ((name, bytes) in files) assertTrue(bytes.contentEquals(Files.readAllBytes(repo.resolve(name))), "$name did not come back as it was on disk")
  }

  @Test
  fun `a file with another name for the same bytes outside the folder is replaced, not written through`() = checkpointTest { home ->
    val repo = repo(home)
    val outside = Files.writeString(home.toRealPath().resolve("outside.txt"), "not the thread's\n")
    val checkpoints = Checkpoints(id, repo)
    val target = checkpoints.snapshot("before turn 1")!!
    Files.delete(repo.resolve("tracked.txt"))
    Files.createLink(repo.resolve("tracked.txt"), outside)
    Files.setPosixFilePermissions(repo.resolve("run.sh"), PosixFilePermissions.fromString("rw-------"))
    Files.writeString(repo.resolve("run.sh"), "changed\n")
    checkpoints.restore(target)!!
    assertEquals("staged, then edited\n", Files.readString(repo.resolve("tracked.txt")))
    assertEquals("not the thread's\n", Files.readString(outside))
    // A program is a program again, and what the user took away from others stays taken away.
    assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(repo.resolve("run.sh"))))
  }

  @Test
  fun `a file of the snapshot that would go into a repository inside the folder is not written`() = checkpointTest { home ->
    val repo = repo(home)
    Files.createDirectories(repo.resolve("vendor"))
    Files.writeString(repo.resolve("vendor/a.txt"), "a plain file of the folder\n")
    val checkpoints = Checkpoints(id, repo)
    val target = checkpoints.snapshot("before turn 1")!!
    // The folder became a repository of its own, and one more lies deeper.
    Files.delete(repo.resolve("vendor/a.txt"))
    val nested = gitRepo(repo.resolve("vendor"))
    Files.delete(repo.resolve("src/deep/a.txt"))
    gitRepo(repo.resolve("src/deep"))
    val inside = Files.list(nested).use { all -> all.map { it.fileName.toString() }.toList().toSet() }
    val result = checkpoints.restore(target)!!
    assertEquals(inside, Files.list(nested).use { all -> all.map { it.fileName.toString() }.toList().toSet() })
    assertFalse(repo.resolve("src/deep/a.txt").exists())
    assertTrue(result.skipped.containsAll(listOf("vendor/a.txt", "src/deep/a.txt")), result.skipped.toString())
  }

  /** Puts two files into the index of [repo] whose names differ in one byte that is no text, and gives the names as git writes them in a list. */
  private fun stageTwoNamesThatAreNoText(repo: Path): List<String> {
    val blob = git(repo, "rev-parse", "HEAD:README.md")
    fun entry(byte: Int) = "100644 $blob\tbad".toByteArray() + byte.toByte() + ".txt".toByteArray() + 0
    val added = j3.git.runGit(repo.toString(), "update-index", "-z", "--index-info", stdin = entry(0xff) + entry(0xfe), extraEnvironment = mapOf("GIT_CONFIG_GLOBAL" to "/dev/null"))
    assertTrue(added.ok, added.errors)
    return listOf("\"bad\\376.txt\"", "\"bad\\377.txt\"")
  }

  /** The names in the tree of [commit], as git writes them in a list: a name that is no text in quotes, its odd bytes as numbers. */
  private fun treeNames(repo: Path, commit: String): List<String> = git(repo, "ls-tree", "-r", "--name-only", commit).lines().filter { it.isNotEmpty() }

  @Test
  fun `a snapshot says how many files it does not have because their names are no text`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    stageTwoNamesThatAreNoText(repo)
    Files.writeString(repo.resolve("made.txt"), "made\n")
    // On this disk no file has such a name: git names the two, and they are not there. Nothing is missing from the snapshot.
    val here = Checkpoints(id, repo).take("here")!!
    assertEquals(0, here.unnamed)
    assertEquals(listOf("README.md", "made.txt"), treeNames(repo, here.snapshot.commit))
    // On a disk that holds them they are files of the folder, and the snapshot says that it does not have them.
    val checkpoints = Checkpoints(id, repo).also { it.holdsEveryName = true }
    val taken = checkpoints.take("there")!!
    assertEquals(2, taken.unnamed)
    assertEquals("2 files with names j3 cannot show are not in this snapshot.", notInSnapshot(taken.unnamed))
    assertEquals("1 file with a name j3 cannot show is not in this snapshot.", notInSnapshot(1))
    // No name was made into another name: the tree has the files that j3 can name, and nothing else.
    assertEquals(listOf("README.md", "made.txt"), treeNames(repo, taken.snapshot.commit))
    assertEquals(here.snapshot, taken.snapshot)
  }

  @Test
  fun `a restore neither writes nor removes a file whose name is no text`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    val names = stageTwoNamesThatAreNoText(repo)
    Files.writeString(repo.resolve("kept.txt"), "as the snapshot has it\n")
    git(repo, "add", "kept.txt")
    git(repo, "commit", "-q", "-m", "two names that are no text")
    // A snapshot as a session would have it had j3 taken such names: its tree has the two files.
    val commit = git(repo, "rev-parse", "HEAD")
    assertEquals(listOf("README.md") + names + "kept.txt", treeNames(repo, commit))
    git(repo, "update-ref", Checkpoints.refOf(id, 0)!!, commit)
    Files.writeString(repo.resolve("kept.txt"), "changed since\n")
    // What a name made into text would be: the name of another file, which is the user's.
    val other = repo.resolve("bad\uFFFD.txt")
    val before = files(repo)
    val checkpoints = Checkpoints(id, repo)
    val target = checkpoints.list().single()
    assertEquals(listOf("kept.txt"), checkpoints.changedPaths(checkpoints.snapshot("now")!!, target))
    val result = checkpoints.restore(target)!!
    assertNull(result.problem)
    assertEquals(1, result.restored)
    assertEquals(0, result.deleted)
    assertEquals(emptyList<String>(), result.skipped)
    assertEquals(2, result.unnamed)
    assertFalse(other.exists(), "a file was written under a name the snapshot does not have")
    assertEquals(before + ("kept.txt" to "as the snapshot has it\n"), files(repo))
  }

  @Test
  fun `a restore leaves a file of the folder whose name is no text, and says so`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    val checkpoints = Checkpoints(id, repo).also { it.holdsEveryName = true }
    val target = checkpoints.snapshot("first")!!
    stageTwoNamesThatAreNoText(repo)
    Files.writeString(repo.resolve("made.txt"), "made since\n")
    val result = checkpoints.restore(target)!!
    assertNull(result.problem)
    assertEquals(1, result.deleted)
    assertEquals(2, result.unnamed)
    assertEquals(mapOf("README.md" to "hello\n"), files(repo))
    // Neither snapshot has the two, so nothing was done about them: the index names them as before.
    assertEquals(2, j3.git.runGit(repo.toString(), "ls-files", "-z", "--cached").rawFields().count { j3.git.textOrNull(it) == null })
  }

  @Test
  fun `a restore does not make a link whose place is no text`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    // A snapshot whose tree has a link to a place with a byte that is no text, and a file beside it.
    val place = j3.git.runGit(repo.toString(), "hash-object", "-w", "--stdin", stdin = "tar".toByteArray() + 0xff.toByte() + "get".toByteArray()).output
    assertTrue(j3.git.runGit(repo.toString(), "update-index", "-z", "--index-info", stdin = "120000 $place\todd-link\u0000".toByteArray()).ok)
    Files.writeString(repo.resolve("kept.txt"), "as the snapshot has it\n")
    git(repo, "add", "kept.txt")
    git(repo, "commit", "-q", "-m", "a link to a place that is no text")
    git(repo, "update-ref", Checkpoints.refOf(id, 0)!!, git(repo, "rev-parse", "HEAD"))
    Files.writeString(repo.resolve("kept.txt"), "changed since\n")
    val checkpoints = Checkpoints(id, repo)
    val result = checkpoints.restore(checkpoints.list().single())!!
    assertNull(result.problem)
    assertEquals(1, result.restored)
    assertEquals(listOf("odd-link"), result.skipped)
    // As text the place would be another place.
    assertFalse(Files.exists(repo.resolve("odd-link"), LinkOption.NOFOLLOW_LINKS), "a link to another place was made")
    assertEquals("as the snapshot has it\n", Files.readString(repo.resolve("kept.txt")))
  }

  @Test
  fun `a link that a restore does not make keeps what lies under its path`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    // A snapshot whose tree has a link at `item` to a place that is no text, and one that is too long to be a link.
    val place = j3.git.runGit(repo.toString(), "hash-object", "-w", "--stdin", stdin = "tar".toByteArray() + 0xff.toByte() + "get".toByteArray()).output
    val long = j3.git.runGit(repo.toString(), "hash-object", "-w", "--stdin", stdin = ByteArray(5_000) { 'a'.code.toByte() }).output
    assertTrue(j3.git.runGit(repo.toString(), "update-index", "-z", "--index-info", stdin = "120000 $place\titem\u0000120000 $long\tlong/link\u0000".toByteArray()).ok)
    Files.writeString(repo.resolve("kept.txt"), "as the snapshot has it\n")
    git(repo, "add", "kept.txt")
    git(repo, "commit", "-q", "-m", "links that cannot be made")
    git(repo, "update-ref", Checkpoints.refOf(id, 0)!!, git(repo, "rev-parse", "HEAD"))
    // The folder as it is now: files where the links were.
    git(repo, "update-index", "--force-remove", "item", "long/link")
    Files.createDirectories(repo.resolve("item/deep"))
    Files.writeString(repo.resolve("item/file"), "made since\n")
    Files.writeString(repo.resolve("item/deep/file"), "made since\n")
    Files.createDirectories(repo.resolve("long/link"))
    Files.writeString(repo.resolve("long/link/file"), "made since\n")
    Files.writeString(repo.resolve("gone.txt"), "made since\n")
    Files.writeString(repo.resolve("kept.txt"), "changed since\n")
    val checkpoints = Checkpoints(id, repo)
    val result = checkpoints.restore(checkpoints.list().single())!!
    // What lies where a link is not made is still there.
    assertEquals(
      mapOf("README.md" to "hello\n", "kept.txt" to "as the snapshot has it\n", "item/file" to "made since\n", "item/deep/file" to "made since\n", "long/link/file" to "made since\n"),
      files(repo),
    )
    assertNull(result.problem)
    assertEquals(1, result.restored)
    assertEquals(1, result.deleted)
    assertEquals(setOf("item", "item/file", "item/deep/file", "long/link", "long/link/file"), result.skipped.toSet())
    assertEquals(5, result.skipped.size)
  }

  /** A snapshot of the thread whose tree has `kept.txt` and the [entries] (`<mode> <id>\t<path>`), and a folder that has none of them. */
  private fun snapshotWith(repo: Path, vararg entries: String) {
    assertTrue(j3.git.runGit(repo.toString(), "update-index", "-z", "--index-info", stdin = entries.joinToString("") { "$it\u0000" }.toByteArray()).ok)
    Files.writeString(repo.resolve("kept.txt"), "as the snapshot has it\n")
    git(repo, "add", "kept.txt")
    git(repo, "commit", "-q", "-m", "hand-made")
    git(repo, "update-ref", Checkpoints.refOf(id, 0)!!, git(repo, "rev-parse", "HEAD"))
    git(repo, "update-index", "--force-remove", *entries.map { it.substringAfter('\t') }.toTypedArray())
    Files.writeString(repo.resolve("kept.txt"), "changed since\n")
  }

  private fun blob(repo: Path, bytes: ByteArray): String = j3.git.runGit(repo.toString(), "hash-object", "-w", "--stdin", stdin = bytes).output

  private val noText = "tar".toByteArray() + 0xff.toByte() + "get".toByteArray()

  @Test
  fun `a file stays where the link that would take its place as a folder is not made`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    // The snapshot has a link inside `item` that cannot be made. The folder has a file at `item`.
    snapshotWith(repo, "120000 ${blob(repo, noText)}\titem/link")
    Files.writeString(repo.resolve("item"), "made since\n")
    Files.writeString(repo.resolve("gone.txt"), "made since\n")
    val checkpoints = Checkpoints(id, repo)
    val result = checkpoints.restore(checkpoints.list().single())!!
    assertEquals(mapOf("README.md" to "hello\n", "kept.txt" to "as the snapshot has it\n", "item" to "made since\n"), files(repo))
    assertNull(result.problem)
    assertEquals(listOf(1, 1), listOf(result.restored, result.deleted))
    assertEquals(listOf("item/link", "item"), result.skipped)
  }

  @Test
  fun `a file stays, and nothing is made in its place, where a part of what would take its place is not made`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    // The snapshot has a link inside `item` that cannot be made, and files beside it that can. A folder is not half made.
    val bytes = blob(repo, "x\n".toByteArray())
    snapshotWith(repo, "120000 ${blob(repo, noText)}\titem/deep/link", "100644 $bytes\titem/deep/y", "100644 $bytes\titem/z", "100644 $bytes\tother/z")
    Files.writeString(repo.resolve("item"), "made since\n")
    val checkpoints = Checkpoints(id, repo)
    val result = checkpoints.restore(checkpoints.list().single())!!
    assertEquals(mapOf("README.md" to "hello\n", "kept.txt" to "as the snapshot has it\n", "item" to "made since\n", "other/z" to "x\n"), files(repo))
    assertNull(result.problem)
    assertEquals(listOf(2, 0), listOf(result.restored, result.deleted))
    assertEquals(listOf("item/deep/link", "item", "item/deep/y", "item/z"), result.skipped)
  }

  @Test
  fun `a file stays where a name that would take its place as a folder is no text`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    // The snapshot has `item/deep/<a name that is no text>` and `item/z`. The folder has a file at `item`.
    val bytes = blob(repo, "x\n".toByteArray())
    val entries = "100644 $bytes\titem/deep/bad".toByteArray() + 0xff.toByte() + ".txt\u0000100644 $bytes\titem/z\u0000".toByteArray()
    assertTrue(j3.git.runGit(repo.toString(), "update-index", "-z", "--index-info", stdin = entries).ok)
    Files.writeString(repo.resolve("kept.txt"), "as the snapshot has it\n")
    git(repo, "add", "kept.txt")
    git(repo, "commit", "-q", "-m", "hand-made")
    git(repo, "update-ref", Checkpoints.refOf(id, 0)!!, git(repo, "rev-parse", "HEAD"))
    git(repo, "read-tree", "HEAD~1")
    Files.writeString(repo.resolve("kept.txt"), "changed since\n")
    Files.writeString(repo.resolve("item"), "made since\n")
    val checkpoints = Checkpoints(id, repo)
    val result = checkpoints.restore(checkpoints.list().single())!!
    assertEquals(mapOf("README.md" to "hello\n", "kept.txt" to "as the snapshot has it\n", "item" to "made since\n"), files(repo))
    assertNull(result.problem)
    assertEquals(listOf(1, 0), listOf(result.restored, result.deleted))
    assertEquals(listOf("item", "item/z"), result.skipped)
    assertEquals(1, result.unnamed)
  }

  @Test
  fun `a file stays where the names that would take its place as a folder are one entry on this disk`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    Files.writeString(repo.resolve("A"), "made since\n")
    assumeTrue(Files.exists(repo.resolve("a")), "this disk keeps A and a apart")
    // The snapshot has `a/x` and `a/X`, which are one entry here. The folder has the file `A`, which is `a` here.
    val bytes = blob(repo, "x\n".toByteArray())
    snapshotWith(repo, "100644 $bytes\ta/x", "100644 $bytes\ta/X")
    val checkpoints = Checkpoints(id, repo)
    val result = checkpoints.restore(checkpoints.list().single())!!
    assertEquals(mapOf("README.md" to "hello\n", "kept.txt" to "as the snapshot has it\n", "A" to "made since\n"), files(repo))
    assertEquals(listOf("A", "README.md", "kept.txt"), listed(repo))
    assertNull(result.problem)
    assertEquals(listOf(1, 0), listOf(result.restored, result.deleted))
    assertEquals(setOf("A", "a/x", "a/X"), result.skipped.toSet())
    assertEquals(3, result.skipped.size)
  }

  /** A snapshot of the thread whose tree has `kept.txt`, `item/<a name that is no text>` and the files [more] of `item`. The folder has none of them. */
  private fun snapshotWithNoTextIn(repo: Path, vararg more: String) {
    val bytes = blob(repo, "x\n".toByteArray())
    val entries = "100644 $bytes\titem/bad".toByteArray() + 0xff.toByte() + ".txt\u0000".toByteArray() + more.joinToString("") { "100644 $bytes\titem/$it\u0000" }.toByteArray()
    assertTrue(j3.git.runGit(repo.toString(), "update-index", "-z", "--index-info", stdin = entries).ok)
    Files.writeString(repo.resolve("kept.txt"), "as the snapshot has it\n")
    git(repo, "add", "kept.txt")
    git(repo, "commit", "-q", "-m", "hand-made")
    git(repo, "update-ref", Checkpoints.refOf(id, 0)!!, git(repo, "rev-parse", "HEAD"))
    git(repo, "read-tree", "HEAD~1")
    Files.writeString(repo.resolve("kept.txt"), "changed since\n")
  }

  @Test
  fun `a folder stays as it is where nothing of what the snapshot has in it is made`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    // The snapshot has only a name that is no text in `item`. The folder has `item/old` and `item/deep/old`.
    snapshotWithNoTextIn(repo)
    Files.createDirectories(repo.resolve("item/deep"))
    Files.writeString(repo.resolve("item/old"), "made since\n")
    Files.writeString(repo.resolve("item/deep/old"), "made since\n")
    Files.writeString(repo.resolve("gone.txt"), "made since\n")
    val checkpoints = Checkpoints(id, repo)
    val result = checkpoints.restore(checkpoints.list().single())!!
    assertEquals(
      mapOf("README.md" to "hello\n", "kept.txt" to "as the snapshot has it\n", "item/old" to "made since\n", "item/deep/old" to "made since\n"), files(repo),
    )
    assertNull(result.problem)
    assertEquals(listOf(1, 1), listOf(result.restored, result.deleted))
    assertEquals(setOf("item/old", "item/deep/old"), result.skipped.toSet())
    assertEquals(2, result.skipped.size)
    assertEquals(1, result.unnamed)
  }

  @Test
  fun `a folder is not removed where a part of what the snapshot has in it is not made`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    // The snapshot has `item/new` and a name that is no text in `item`. The folder has `item/old`.
    snapshotWithNoTextIn(repo, "new")
    val item = Files.createDirectories(repo.resolve("item"))
    Files.writeString(item.resolve("old"), "made since\n")
    val checkpoints = Checkpoints(id, repo)
    // The folder at each change: it is emptied on the way, and it must be there all the time.
    val there = ArrayList<Boolean>()
    checkpoints.beforeChange = { there += Files.isDirectory(item, LinkOption.NOFOLLOW_LINKS) }
    val result = checkpoints.restore(checkpoints.list().single())!!
    assertEquals(mapOf("README.md" to "hello\n", "kept.txt" to "as the snapshot has it\n", "item/new" to "x\n"), files(repo))
    assertNull(result.problem)
    assertEquals(listOf(2, 1), listOf(result.restored, result.deleted))
    assertEquals(emptyList<String>(), result.skipped)
    assertEquals(1, result.unnamed)
    assertEquals(listOf(true, true, true), there)
  }

  /** A folder with a snapshot, and since then a file in a new folder and a file that is changed. */
  private fun removalThenWrite(home: Path): Triple<Path, Checkpoints, Checkpoint> {
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    val checkpoints = Checkpoints(id, repo)
    val target = checkpoints.snapshot("first")!!
    Files.createDirectories(repo.resolve("gone/deep"))
    Files.writeString(repo.resolve("gone/deep/file"), "made since\n")
    Files.writeString(repo.resolve("README.md"), "changed since\n")
    return Triple(repo, checkpoints, target)
  }

  @Test
  fun `a folder that cannot be listed after its file was removed ends the restore with a result that has the snapshot of before`() = checkpointTest { home ->
    val (repo, checkpoints, target) = removalThenWrite(home)
    val before = files(repo)
    checkpoints.beforeListing = { throw java.nio.file.DirectoryIteratorException(java.io.IOException("the disk did not answer")) }
    var told: Checkpoint? = null
    val result = checkpoints.restore(target) { told = it }!!
    assertEquals("the disk did not answer.", result.problem)
    assertEquals(listOf(0, 1), listOf(result.restored, result.deleted))
    assertEquals(told, result.safety)
    assertEquals("before restore", result.safety.label)
    assertEquals(mapOf("README.md" to "changed since\n"), files(repo))
    // The snapshot it names has the folder as it was.
    checkpoints.beforeListing = null
    assertNull(checkpoints.restore(result.safety)!!.problem)
    assertEquals(before, files(repo))
  }

  @Test
  fun `git that cannot be started after files were removed ends the restore with a result that has the snapshot of before`() = checkpointTest { home ->
    val (repo, checkpoints, target) = removalThenWrite(home)
    checkpoints.beforeBytes = { throw j3.git.GitUnavailable() }
    val result = checkpoints.restore(target)
    assertTrue(result != null, "the restore removed a file and gave no result")
    assertEquals("git was not found.", result!!.problem)
    assertEquals(listOf(0, 1), listOf(result.restored, result.deleted))
    assertEquals("before restore", result.safety.label)
    assertEquals(mapOf("README.md" to "changed since\n"), files(repo))
  }

  @Test
  fun `a failure after the snapshot of before was taken and before any change ends the restore with a result too`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    val own = home.toRealPath().resolve("own-tmp")
    val checkpoints = Checkpoints(id, repo, tmp = own)
    val target = checkpoints.snapshot("first")!!
    Files.writeString(repo.resolve("README.md"), "changed since\n")
    // j3's own folder is a file by the time the restore needs it.
    val result = checkpoints.restore(target) {
      own.deleteRecursively()
      Files.writeString(own, "in the way")
    }
    assertTrue(result?.problem != null, "$result")
    assertEquals("before restore", result!!.safety.label)
    assertEquals(listOf(0, 0), listOf(result.restored, result.deleted))
    assertEquals(mapOf("README.md" to "changed since\n"), files(repo))
  }

  @Test
  fun `a failure after the last change keeps what the restore did in its result`() = checkpointTest { home ->
    val (repo, checkpoints, target) = removalThenWrite(home)
    // As a folder that fails when it is closed.
    checkpoints.afterChanges = { throw java.io.IOException("the folder did not close") }
    val result = checkpoints.restore(target)!!
    assertEquals("the folder did not close.", result.problem)
    assertEquals(listOf(1, 1), listOf(result.restored, result.deleted))
    assertEquals(mapOf("README.md" to "hello\n"), files(repo))
  }

  private fun tree(repo: Path, vararg entries: String): String {
    val made = j3.git.runGit(repo.toString(), "mktree", "-z", "--missing", stdin = entries.joinToString("") { "$it\u0000" }.toByteArray())
    assertTrue(made.ok, made.reason())
    return made.output
  }

  /** Makes snapshot 0 of the thread from a tree that has `README.md` and the [entries]: a ref that something else than j3 wrote. */
  private fun snapshotNotOfJ3(repo: Path, vararg entries: String): String {
    val top = tree(repo, "100644 blob ${git(repo, "rev-parse", "HEAD:README.md")}\tREADME.md", *entries)
    val commit = git(repo, "commit-tree", top, "-m", "not made by j3")
    git(repo, "update-ref", Checkpoints.refOf(id, 0)!!, commit)
    return commit
  }

  private fun assertRefusedWhole(repo: Path, entry: String) {
    val before = files(repo)
    val checkpoints = Checkpoints(id, repo)
    val target = checkpoints.list().single()
    assertTrue(entry in git(repo, "-c", "core.quotePath=false", "ls-tree", "-r", "-t", target.commit), "the snapshot does not have $entry")
    val result = checkpoints.restore(target)!!
    assertEquals(before, files(repo))
    assertEquals("This snapshot holds entries j3 never records, so nothing was changed.", result.problem)
    assertEquals(listOf(0, 0), listOf(result.restored, result.deleted))
    assertEquals(emptyList<String>(), result.skipped)
    assertEquals("before restore", result.safety.label)
  }

  @Test
  fun `a snapshot that holds a repository of its own is refused whole`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    snapshotNotOfJ3(repo, "160000 commit ${"1".repeat(40)}\tItem")
    Files.createDirectories(repo.resolve("item"))
    Files.writeString(repo.resolve("item/file"), "made since\n")
    Files.writeString(repo.resolve("README.md"), "changed since\n")
    assertRefusedWhole(repo, "160000 commit ${"1".repeat(40)}\tItem")
  }

  @Test
  fun `a snapshot that holds a path inside a git folder is refused whole`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    val bytes = blob(repo, "x\n".toByteArray())
    snapshotNotOfJ3(repo, "040000 tree ${tree(repo, "040000 tree ${tree(repo, "100644 blob $bytes\tconfig")}\t.Git")}\titem")
    Files.writeString(repo.resolve("item"), "made since\n")
    Files.writeString(repo.resolve("README.md"), "changed since\n")
    assertRefusedWhole(repo, "\titem/.Git/config")
  }

  @Test
  fun `a snapshot that holds a path that leaves its folder is refused whole`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    val bytes = blob(repo, "x\n".toByteArray())
    snapshotNotOfJ3(repo, "040000 tree ${tree(repo, "040000 tree ${tree(repo, "100644 blob $bytes\tfile")}\t..")}\titem")
    Files.writeString(repo.resolve("item"), "made since\n")
    Files.writeString(repo.resolve("README.md"), "changed since\n")
    assertRefusedWhole(repo, "\titem/../file")
  }

  @Test
  fun `a snapshot that holds a path inside a git folder in other letters is refused whole`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    val bytes = blob(repo, "x\n".toByteArray())
    // A dotless i is an i when case does not count.
    snapshotNotOfJ3(repo, "040000 tree ${tree(repo, "040000 tree ${tree(repo, "100644 blob $bytes\tconfig")}\t.g\u0131t")}\titem")
    Files.writeString(repo.resolve("item"), "made since\n")
    Files.writeString(repo.resolve("README.md"), "changed since\n")
    assertRefusedWhole(repo, "\titem/.g\u0131t/config")
  }

  @Test
  fun `a snapshot that holds a folder with nothing in it is refused whole`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    snapshotNotOfJ3(repo, "040000 tree ${tree(repo, "040000 tree ${tree(repo)}\t.git")}\titem", "040000 tree ${tree(repo)}\tlast")
    Files.writeString(repo.resolve("item"), "made since\n")
    Files.writeString(repo.resolve("README.md"), "changed since\n")
    assertRefusedWhole(repo, "\titem/.git")
  }

  @Test
  fun `a snapshot whose last entry is a folder with nothing in it is refused whole`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    snapshotNotOfJ3(repo, "040000 tree ${tree(repo)}\titem")
    Files.writeString(repo.resolve("item"), "made since\n")
    Files.writeString(repo.resolve("README.md"), "changed since\n")
    assertRefusedWhole(repo, "\titem")
  }

  @Test
  fun `a file that was written counts also when its folder fails to close`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    Files.createDirectories(repo.resolve("dir"))
    Files.writeString(repo.resolve("dir/file"), "as the snapshot has it\n")
    val checkpoints = Checkpoints(id, repo)
    val target = checkpoints.snapshot("first")!!
    Files.writeString(repo.resolve("dir/file"), "changed since\n")
    checkpoints.afterClose = { throw java.io.IOException("the folder did not close") }
    val result = checkpoints.restore(target)!!
    assertEquals("the folder did not close.", result.problem)
    assertEquals("as the snapshot has it\n", Files.readString(repo.resolve("dir/file")))
    assertEquals(listOf(1, 0), listOf(result.restored, result.deleted))
    assertEquals(emptyList<String>(), result.skipped)
  }

  /** The names the folder lists, as the disk has them. */
  private fun listed(folder: Path): List<String> = Files.list(folder).use { all -> all.map { it.fileName.toString() }.filter { it != ".git" }.sorted().toList() }

  @Test
  fun `two names of a snapshot that are one file on this disk are not removed one for the other`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    Files.writeString(repo.resolve("A"), "one file\n")
    assumeTrue(Files.exists(repo.resolve("a")), "this disk keeps A and a apart")
    assertEquals(true, foldsCase(repo))
    Files.writeString(repo.resolve("kept.txt"), "as the snapshot has it\n")
    git(repo, "add", "A", "kept.txt")
    git(repo, "commit", "-q", "-m", "one name")
    git(repo, "update-ref", Checkpoints.refOf(id, 0)!!, git(repo, "rev-parse", "HEAD"))
    // An index as a disk that keeps the two apart leaves it: both names. On this disk both are the one file.
    val blob = git(repo, "rev-parse", "HEAD:A")
    assertTrue(j3.git.runGit(repo.toString(), "update-index", "-z", "--index-info", stdin = "100644 $blob\ta\u0000".toByteArray()).ok)
    Files.writeString(repo.resolve("kept.txt"), "changed since\n")
    val checkpoints = Checkpoints(id, repo)
    val target = checkpoints.list().single()
    assertEquals(listOf("a", "kept.txt"), checkpoints.changedPaths(checkpoints.snapshot("now")!!, target).sorted())
    val result = checkpoints.restore(target)!!
    assertNull(result.problem)
    assertEquals(0, result.deleted)
    assertEquals(1, result.restored)
    assertEquals(listOf("A", "a"), result.skipped)
    assertEquals(listOf("A", "README.md", "kept.txt"), listed(repo))
    assertEquals("one file\n", Files.readString(repo.resolve("A")))
    assertEquals("as the snapshot has it\n", Files.readString(repo.resolve("kept.txt")))
  }

  @Test
  fun `two names of a snapshot that are one file on this disk are not written one over the other`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    Files.createDirectories(repo.resolve("Dir"))
    Files.writeString(repo.resolve("Dir/A"), "upper\n")
    assumeTrue(Files.exists(repo.resolve("dir/a")), "this disk keeps A and a apart")
    // A snapshot with both names, each with bytes of its own, and two more that are in no folder now.
    val lower = j3.git.runGit(repo.toString(), "hash-object", "-w", "--stdin", stdin = "lower\n".toByteArray()).output
    git(repo, "add", "Dir/A")
    assertTrue(j3.git.runGit(repo.toString(), "update-index", "-z", "--index-info", stdin = "100644 $lower\tdir/a\u0000100644 $lower\tNew\u0000100644 $lower\tnew\u0000".toByteArray()).ok)
    Files.writeString(repo.resolve("kept.txt"), "as the snapshot has it\n")
    git(repo, "add", "kept.txt")
    git(repo, "commit", "-q", "-m", "two names")
    git(repo, "update-ref", Checkpoints.refOf(id, 0)!!, git(repo, "rev-parse", "HEAD"))
    git(repo, "update-index", "--force-remove", "New", "new")
    Files.writeString(repo.resolve("kept.txt"), "changed since\n")
    val checkpoints = Checkpoints(id, repo)
    val result = checkpoints.restore(checkpoints.list().single())!!
    // The one file has the bytes and the name it had, and neither of the two new names was made.
    assertEquals("upper\n", Files.readString(repo.resolve("Dir/A")))
    assertEquals(listOf("A"), listed(repo.resolve("Dir")))
    assertEquals(listOf("Dir", "README.md", "kept.txt"), listed(repo))
    assertNull(result.problem)
    assertEquals(0, result.deleted)
    assertEquals(1, result.restored)
    assertEquals(listOf("Dir/A", "dir/a", "New", "new"), result.skipped)
    // The same restore once more finds the same and changes nothing.
    val again = checkpoints.restore(checkpoints.list().first())!!
    assertEquals(listOf(0, 0), listOf(again.restored, again.deleted))
    assertEquals("upper\n", Files.readString(repo.resolve("Dir/A")))
  }

  @Test
  fun `a file and a path inside it that are one entry on this disk are both left, with what lies there`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    Files.createDirectories(repo.resolve("a"))
    assumeTrue(Files.exists(repo.resolve("A")), "this disk keeps A and a apart")
    // A snapshot with the file `A` and the file `a/x`: on this disk `A` and `a` are one entry.
    val blob = j3.git.runGit(repo.toString(), "hash-object", "-w", "--stdin", stdin = "x\n".toByteArray()).output
    assertTrue(j3.git.runGit(repo.toString(), "update-index", "-z", "--index-info", stdin = "100644 $blob\tA\u0000100644 $blob\ta/x\u0000".toByteArray()).ok)
    Files.writeString(repo.resolve("kept.txt"), "as the snapshot has it\n")
    git(repo, "add", "kept.txt")
    git(repo, "commit", "-q", "-m", "a file and a path inside it")
    git(repo, "update-ref", Checkpoints.refOf(id, 0)!!, git(repo, "rev-parse", "HEAD"))
    git(repo, "update-index", "--force-remove", "A", "a/x")
    Files.writeString(repo.resolve("a/old"), "made since\n")
    Files.writeString(repo.resolve("kept.txt"), "changed since\n")
    val checkpoints = Checkpoints(id, repo)
    val result = checkpoints.restore(checkpoints.list().single())!!
    assertEquals(mapOf("README.md" to "hello\n", "kept.txt" to "as the snapshot has it\n", "a/old" to "made since\n"), files(repo))
    assertNull(result.problem)
    assertEquals(listOf(1, 0), listOf(result.restored, result.deleted))
    assertEquals(listOf("A", "a/x", "a/old"), result.skipped)
  }

  @Test
  fun `a file that was given another case since the snapshot gets its name back`() = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    Files.writeString(repo.resolve("File.txt"), "as the snapshot has it\n")
    assumeTrue(Files.exists(repo.resolve("file.txt")), "this disk keeps File and file apart")
    val checkpoints = Checkpoints(id, repo)
    val target = checkpoints.snapshot("first")!!
    // In two steps: the JDK takes a move to the same file for done.
    Files.move(repo.resolve("File.txt"), repo.resolve("moving.txt"))
    Files.move(repo.resolve("moving.txt"), repo.resolve("file.txt"))
    Files.writeString(repo.resolve("file.txt"), "changed since\n")
    assertEquals(listOf("README.md", "file.txt"), listed(repo))
    val result = checkpoints.restore(target)!!
    assertNull(result.problem)
    assertEquals(emptyList<String>(), result.skipped)
    assertEquals(listOf("File.txt", "README.md"), listed(repo))
    assertEquals("as the snapshot has it\n", Files.readString(repo.resolve("File.txt")))
  }
}
