package j3.checkpoints

import j3.disk.junction
import j3.worktrees.git
import j3.worktrees.gitRepo
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** Snapshots of a folder and their way back as Windows has them. Every repository here is a temporary one. */
class WindowsCheckpointsTest {
  private val id = "0b7f0c7e-thread"

  private fun tree(repo: Path, commit: String): Map<String, String> =
    git(repo, "ls-tree", "-r", "-z", commit).split('\u0000').filter { it.isNotBlank() }.associate { it.substringAfter('\t') to it.substringBefore(' ') }

  private fun asWindows(repo: Path) = Checkpoints(id, repo).also { it.windows = true }

  /** Makes the snapshot 0 of the thread: `kept.txt` and the [entries], each `<mode> <id>\t<path>`. The folder has none of the entries then. */
  private fun snapshotWith(repo: Path, vararg entries: String) {
    // As trees: the index of git on Windows takes no name with a colon or a backslash.
    fun tree(entries: List<Pair<String, List<String>>>): String {
      val lines = entries.groupBy { it.second.first() }.map { (name, below) ->
        val (what, path) = below.first()
        if (path.size == 1) "${what.substringBefore(' ')} blob ${what.substringAfter(' ')}\t$name\u0000" else "040000 tree ${tree(below.map { it.first to it.second.drop(1) })}\t$name\u0000"
      }
      return j3.git.runGit(repo.toString(), "mktree", "-z", stdin = lines.joinToString("").toByteArray()).also { assertTrue(it.ok, it.errors) }.output.trim()
    }
    val there = tree(repo, "HEAD").map { (path, mode) -> "$mode ${git(repo, "rev-parse", "HEAD:$path")}" to path.split('/') }
    val made = tree(there + (listOf("100644 ${blob(repo, "as the snapshot has it\n")}\tkept.txt") + entries).map { it.substringBefore('\t') to it.substringAfter('\t').split('/') })
    git(repo, "update-ref", Checkpoints.refOf(id, 0)!!, git(repo, "commit-tree", made, "-p", "HEAD", "-m", "hand-made"))
    Files.writeString(repo.resolve("kept.txt"), "changed since\n")
  }

  private fun blob(repo: Path, text: String): String = j3.git.runGit(repo.toString(), "hash-object", "-w", "--stdin", stdin = text.toByteArray()).output

  @Test
  fun `a path that Windows cannot hold is left, and the rest is put back`(): Unit = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    val bytes = blob(repo, "x\n")
    val odd = listOf("aux.c", "dir./x", "a:b/c", "up\\..\\..\\x")
    snapshotWith(repo, *odd.map { "100644 $bytes\t$it" }.toTypedArray(), "100644 $bytes\tfine/x")
    val checkpoints = asWindows(repo)
    val result = checkpoints.restore(checkpoints.list().single())!!
    assertNull(result.problem)
    assertEquals(odd.toSet(), result.skipped.toSet())
    assertEquals(2, result.restored)
    assertEquals("as the snapshot has it\n", Files.readString(repo.resolve("kept.txt")))
    assertEquals("x\n", Files.readString(repo.resolve("fine/x")))
  }

  @Test
  fun `a snapshot with another spelling of the repository's own folder is refused whole`(): Unit = checkpointTest { home ->
    for ((n, path) in listOf("git~1/config", ".git./config").withIndex()) {
      val repo = gitRepo(home.toRealPath().resolve("repo$n"))
      snapshotWith(repo, "100644 ${blob(repo, "x\n")}\t$path")
      val checkpoints = asWindows(repo)
      val result = checkpoints.restore(checkpoints.list().single())!!
      assertEquals(0, result.restored, path)
      assertTrue(result.problem != null, path)
      assertEquals("changed since\n", Files.readString(repo.resolve("kept.txt")))
    }
  }

  @Test
  fun `no file is a program by its mode, and a mode alone changes no file`(): Unit = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    Files.writeString(repo.resolve("run.sh"), "#!/bin/sh\n")
    repo.resolve("run.sh").toFile().setExecutable(true)
    snapshotWith(repo, "100755 ${blob(repo, "#!/bin/sh\n")}\trun.sh")
    val checkpoints = asWindows(repo)
    val target = checkpoints.list().single()
    assertEquals("100644", tree(repo, checkpoints.snapshot("now")!!.commit)["run.sh"])
    val key = Files.getLastModifiedTime(repo.resolve("run.sh"))
    val result = checkpoints.restore(target)!!
    assertNull(result.problem)
    assertEquals(1, result.restored)
    assertEquals(key, Files.getLastModifiedTime(repo.resolve("run.sh")))
  }

  @Test
  fun `where no link can be made, what lies in its place stays and the link is named`(): Unit = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    snapshotWith(repo, "120000 ${blob(repo, "README.md")}\tlink", "120000 ${blob(repo, "README.md")}\tother")
    Files.writeString(repo.resolve("link"), "a file now\n")
    val checkpoints = Checkpoints(id, repo).also { it.makesLinks = { false } }
    val result = checkpoints.restore(checkpoints.list().single())!!
    assertNull(result.problem)
    assertEquals(listOf("link", "other"), result.skipped)
    assertEquals("a file now\n", Files.readString(repo.resolve("link")))
    assertFalse(Files.exists(repo.resolve("other"), LinkOption.NOFOLLOW_LINKS))
    assertEquals("as the snapshot has it\n", Files.readString(repo.resolve("kept.txt")))
  }

  @Test
  fun `a file that is put back has the bytes it had, whatever git makes of line ends`(): Unit = checkpointTest { home ->
    for ((n, setting) in listOf("true", "input", "false").withIndex()) {
      val repo = gitRepo(home.toRealPath().resolve("repo$n"))
      git(repo, "config", "core.autocrlf", setting)
      Files.writeString(repo.resolve(".gitattributes"), "* text=auto\n")
      val files = mapOf("lf.txt" to "a\nb\n", "crlf.txt" to "a\r\nb\r\n", "both.txt" to "a\r\nb\n").mapValues { it.value.toByteArray() }
      for ((name, bytes) in files) Files.write(repo.resolve(name), bytes)
      val checkpoints = Checkpoints(id, repo)
      val target = checkpoints.snapshot("before turn 1")!!
      for (name in files.keys) Files.writeString(repo.resolve(name), "changed\n")
      assertEquals(3, checkpoints.restore(target)!!.restored)
      for ((name, bytes) in files) assertArrayEquals(bytes, Files.readAllBytes(repo.resolve(name)), "$name with $setting")
    }
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `the folder goes back, and nothing behind a junction is read or changed`(): Unit = checkpointTest { home ->
    val top = home.toRealPath()
    val repo = gitRepo(top.resolve("repo"))
    Files.writeString(Files.createDirectories(repo.resolve("src/deep")).resolve("a.txt"), "a\r\n")
    Files.writeString(repo.resolve("tracked.txt"), "then\n")
    val outside = Files.createDirectories(top.resolve("outside"))
    Files.writeString(outside.resolve("mine.txt"), "mine\n")
    junction(repo.resolve("lead"), outside)
    val checkpoints = Checkpoints(id, repo)
    val target = checkpoints.snapshot("before turn 1")!!
    assertEquals(setOf("README.md", "src/deep/a.txt", "tracked.txt"), tree(repo, target.commit).keys)
    Files.writeString(repo.resolve("tracked.txt"), "since\n")
    Files.delete(repo.resolve("src/deep/a.txt"))
    Files.delete(repo.resolve("src/deep"))
    Files.delete(repo.resolve("src"))
    Files.writeString(Files.createDirectories(repo.resolve("made/by")).resolve("x.txt"), "new\n")
    val result = checkpoints.restore(target)!!
    assertNull(result.problem)
    assertEquals(listOf(2, 1), listOf(result.restored, result.deleted))
    assertEquals(emptyList<String>(), result.skipped)
    assertEquals("a\r\n", Files.readString(repo.resolve("src/deep/a.txt")))
    assertEquals("then\n", Files.readString(repo.resolve("tracked.txt")))
    assertFalse(Files.exists(repo.resolve("made")))
    assertEquals("mine\n", Files.readString(outside.resolve("mine.txt")))
  }
}
